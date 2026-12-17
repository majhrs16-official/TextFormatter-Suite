/**
 * C4/C5 compilation pipeline.
 *
 * Runs the frozen PIPELINE order: preprocess, lex, parse, semantic analysis,
 * IR lowering, optional `-O1` local optimization, verification and `.flowasm`
 * v3 emission. Each input file is a separate C translation unit; their IR is
 * merged into one program, renaming internal and hidden symbols per unit and
 * rejecting duplicate external definitions. Failures are returned as located
 * diagnostics; unexpected backend exceptions become an `IFC0009` internal
 * diagnostic instead of crashing the CLI.
 */

import * as fs from 'fs';

import {
  CONTRACT_VERSION,
  DIAGNOSTIC_CODES,
  diagnostic,
  type Diagnostic,
  type SourceLocation,
} from './contract';
import { emitModule } from './backend';
import {
  analyze,
  parse,
  preprocess,
  type PredefinedMacro,
  type Symbol as TypedSymbol,
  type TypedTranslationUnit,
} from './frontend';
import {
  lowerTranslationUnit,
  optimizeModule,
  type OptimizationLevel,
} from './ir';
import type {
  IrFunction,
  IrInstruction,
  IrModule,
  IrTerminator,
  IrValue,
} from './ir/ir';

export interface CompileSource {
  /** Path used in diagnostics and `#include` resolution. */
  readonly file: string;
  readonly source: string;
}

export interface CompileOptions {
  readonly includePaths?: readonly string[];
  /** Ordered `-D`/`-U` operations applied to every source file. */
  readonly predefined?: readonly PredefinedMacro[];
  readonly optimization?: OptimizationLevel;
  readonly moduleName?: string;
  readonly sectionName?: string;
  readonly origin?: number;
  readonly readFile?: (file: string) => string | undefined;
  readonly maxIncludeDepth?: number;
}

export interface CompileResult {
  readonly success: boolean;
  /** Generated `.flowasm` v3 text, or null on any diagnostic. */
  readonly flowasm: string | null;
  /** Lowered (and at `-O1`, optimized) IR module, or null on failure. */
  readonly module: IrModule | null;
  readonly diagnostics: readonly Diagnostic[];
}

export function compileSources(
  sources: readonly CompileSource[],
  options: CompileOptions = {},
): CompileResult {
  const fallback: SourceLocation = {
    file: sources[0]?.file ?? '<command-line>',
    line: 1,
    column: 1,
  };
  if (sources.length === 0) {
    return {
      success: false,
      flowasm: null,
      module: null,
      diagnostics: [diagnostic(
        DIAGNOSTIC_CODES.USAGE_ERROR,
        'preprocess',
        fallback,
        'no input files',
      )],
    };
  }
  const optimization = options.optimization ?? 'O0';
  if (optimization !== 'O0' && optimization !== 'O1') {
    return {
      success: false,
      flowasm: null,
      module: null,
      diagnostics: [diagnostic(
        DIAGNOSTIC_CODES.USAGE_ERROR,
        'preprocess',
        fallback,
        `unsupported optimization level '${String(optimization)}'`,
      )],
    };
  }
  try {
    const diagnostics: Diagnostic[] = [];
    const compiledUnits: Array<{
      readonly module: IrModule;
      readonly unit: TypedTranslationUnit;
    }> = [];

    for (const source of sources) {
      const preprocessed = preprocess(source.source, source.file, {
        includePaths: options.includePaths,
        readFile: options.readFile,
        maxIncludeDepth: options.maxIncludeDepth,
        predefined: options.predefined,
      });
      diagnostics.push(...preprocessed.diagnostics);
      if (preprocessed.diagnostics.length > 0) {
        continue;
      }
      const parsed = parse(preprocessed.tokens);
      diagnostics.push(...parsed.diagnostics);
      if (parsed.diagnostics.length > 0) {
        continue;
      }
      const semantic = analyze(parsed.translationUnit);
      diagnostics.push(...semantic.diagnostics);
      if (semantic.diagnostics.length > 0) {
        continue;
      }
      const moduleName = sources.length === 1
        ? (options.moduleName ?? deriveModuleName(source.file))
        : `${options.moduleName ?? deriveModuleName(sources[0].file)}_${compiledUnits.length}`;
      const lowered = lowerTranslationUnit(semantic.unit, moduleName);
      diagnostics.push(...lowered.diagnostics);
      if (lowered.diagnostics.length > 0 || lowered.module === null) {
        if (lowered.diagnostics.length === 0) {
          diagnostics.push(diagnostic(
            DIAGNOSTIC_CODES.LOWERING_ERROR,
            'lowering',
            fallback,
            'lowering produced no module',
          ));
        }
        continue;
      }
      compiledUnits.push({ module: lowered.module, unit: semantic.unit });
    }

    if (diagnostics.length > 0) {
      return {
        success: false,
        flowasm: null,
        module: null,
        diagnostics,
      };
    }

    const moduleName = options.moduleName ?? deriveModuleName(sources[0].file);
    let loweredModule: IrModule;
    if (compiledUnits.length === 1) {
      loweredModule = {
        ...compiledUnits[0].module,
        name: moduleName,
      };
    } else {
      const merged = mergeTranslationUnits(compiledUnits, moduleName, fallback);
      diagnostics.push(...merged.diagnostics);
      if (merged.module === null) {
        return {
          success: false,
          flowasm: null,
          module: null,
          diagnostics,
        };
      }
      loweredModule = merged.module;
    }

    if (loweredModule.entry === null) {
      return {
        success: false,
        flowasm: null,
        module: loweredModule,
        diagnostics: [diagnostic(
          DIAGNOSTIC_CODES.LOWERING_ERROR,
          'lowering',
          fallback,
          "program has no 'main' function",
        )],
      };
    }

    const optimized = optimization === 'O1'
      ? optimizeModule(loweredModule, 'O1')
      : loweredModule;
    const flowasm = emitModule(optimized, {
      sectionName: options.sectionName,
      origin: options.origin,
    });
    return {
      success: true,
      flowasm,
      module: optimized,
      diagnostics: [],
    };
  } catch (error) {
    const message = error instanceof Error ? error.message : String(error);
    return {
      success: false,
      flowasm: null,
      module: null,
      diagnostics: [diagnostic(
        DIAGNOSTIC_CODES.INTERNAL_ERROR,
        'internal',
        fallback,
        `internal compiler error: ${message}`,
      )],
    };
  }
}

/** Reads input files and compiles them as one freestanding program. */
export function compileFiles(
  files: readonly string[],
  options: CompileOptions = {},
): CompileResult {
  const sources = files.map(file => ({
    file,
    source: fs.readFileSync(file, 'utf8'),
  }));
  return compileSources(sources, options);
}

interface CompiledUnit {
  readonly module: IrModule;
  readonly unit: TypedTranslationUnit;
}

function mergeTranslationUnits(
  units: readonly CompiledUnit[],
  moduleName: string,
  fallback: SourceLocation,
): { readonly module: IrModule | null; readonly diagnostics: readonly Diagnostic[] } {
  const functions: IrFunction[] = [];
  const globals: IrModule['globals'][number][] = [];
  const strings: IrModule['strings'][number][] = [];
  const defined = new Set<string>();
  let entry: string | null = null;
  const diagnostics: Diagnostic[] = [];

  for (let index = 0; index < units.length; index += 1) {
    const { module, unit } = units[index];
    const rename = new Map<string, string>();
    const prefix = `$iflow$u${index}$`;
    const renameHidden = (name: string): void => {
      if (name.startsWith('$iflow$')) {
        rename.set(name, `${prefix}${name.slice('$iflow$'.length)}`);
      }
    };
    for (const fn of module.functions) {
      renameHidden(fn.name);
    }
    for (const global of module.globals) {
      renameHidden(global.name);
    }
    for (const string of module.strings) {
      renameHidden(string.name);
    }
    for (const internal of collectInternalNames(unit)) {
      if (!rename.has(internal)) {
        rename.set(internal, `${prefix}${internal}`);
      }
    }

    const mappedFunctions = module.functions.map(fn => remapFunction(fn, rename));
    const mappedGlobals = module.globals.map(global => ({
      ...global,
      name: rename.get(global.name) ?? global.name,
      initializer: global.initializer === null
        ? null
        : {
          ...global.initializer,
          pieces: global.initializer.pieces.map(piece => {
            if (piece.word === undefined || piece.word.symbol === undefined) {
              return piece;
            }
            const mapped = rename.get(piece.word.symbol) ?? piece.word.symbol;
            if (mapped === piece.word.symbol) {
              return piece;
            }
            return {
              ...piece,
              word: { ...piece.word, symbol: mapped },
            };
          }),
        },
    }));
    const mappedStrings = module.strings.map(string => ({
      ...string,
      name: rename.get(string.name) ?? string.name,
    }));

    for (const fn of mappedFunctions) {
      if (defined.has(fn.name)) {
        diagnostics.push(duplicateDefinitionDiagnostic(fn.name, fallback));
      } else {
        defined.add(fn.name);
        functions.push(fn);
      }
      if (fn.name === 'main') {
        if (entry === 'main') {
          // Already reported as a duplicate definition.
        } else {
          entry = 'main';
        }
      }
    }
    for (const global of mappedGlobals) {
      if (defined.has(global.name)) {
        diagnostics.push(duplicateDefinitionDiagnostic(global.name, fallback));
      } else {
        defined.add(global.name);
        globals.push(global);
      }
    }
    strings.push(...mappedStrings);
  }

  if (diagnostics.length > 0) {
    return { module: null, diagnostics };
  }
  return {
    module: {
      name: moduleName,
      entry,
      functions,
      globals,
      strings,
    },
    diagnostics: [],
  };
}

function collectInternalNames(unit: TypedTranslationUnit): readonly string[] {
  const names = new Set<string>();
  const add = (symbol: TypedSymbol | null | undefined): void => {
    if (symbol !== undefined && symbol !== null
      && symbol.linkage === 'internal') {
      names.add(symbol.name);
    }
  };
  for (const declaration of unit.declarations) {
    if (declaration.kind === 'function-definition') {
      add(declaration.symbol);
      continue;
    }
    if (declaration.kind !== 'declaration') {
      continue;
    }
    for (const declarator of declaration.declarators) {
      add(declarator.declarator.symbol);
    }
  }
  return [...names];
}

function duplicateDefinitionDiagnostic(
  name: string,
  location: SourceLocation,
): Diagnostic {
  return diagnostic(
    DIAGNOSTIC_CODES.LOWERING_ERROR,
    'lowering',
    location,
    `duplicate external definition '${name}' across translation units`,
  );
}

function remapFunction(
  fn: IrFunction,
  rename: ReadonlyMap<string, string>,
): IrFunction {
  return {
    ...fn,
    name: rename.get(fn.name) ?? fn.name,
    blocks: fn.blocks.map(block => ({
      ...block,
      instructions: block.instructions.map(instruction => (
        remapInstruction(instruction, rename)
      )),
      terminator: block.terminator === null
        ? null
        : remapTerminator(block.terminator, rename),
    })),
  };
}

function remapTerminator(
  terminator: IrTerminator,
  rename: ReadonlyMap<string, string>,
): IrTerminator {
  if (terminator.kind === 'branch') {
    return { ...terminator, condition: remapValue(terminator.condition, rename) };
  }
  if (terminator.kind === 'return' && terminator.value !== null) {
    return { ...terminator, value: remapValue(terminator.value, rename) };
  }
  return terminator;
}

function remapInstruction(
  instruction: IrInstruction,
  rename: ReadonlyMap<string, string>,
): IrInstruction {
  switch (instruction.kind) {
    case 'alloca':
    case 'param':
      return instruction;
    case 'copy':
      return { ...instruction, source: remapValue(instruction.source, rename) };
    case 'unary':
      return { ...instruction, operand: remapValue(instruction.operand, rename) };
    case 'binary':
      return {
        ...instruction,
        left: remapValue(instruction.left, rename),
        right: remapValue(instruction.right, rename),
      };
    case 'compare':
      return {
        ...instruction,
        left: remapValue(instruction.left, rename),
        right: remapValue(instruction.right, rename),
      };
    case 'cast':
      return { ...instruction, source: remapValue(instruction.source, rename) };
    case 'load':
      return { ...instruction, address: remapValue(instruction.address, rename) };
    case 'store':
      return {
        ...instruction,
        address: remapValue(instruction.address, rename),
        value: remapValue(instruction.value, rename),
      };
    case 'atomic-load':
      return { ...instruction, address: remapValue(instruction.address, rename) };
    case 'atomic-store':
      return {
        ...instruction,
        address: remapValue(instruction.address, rename),
        value: remapValue(instruction.value, rename),
      };
    case 'atomic-rmw':
      return {
        ...instruction,
        address: remapValue(instruction.address, rename),
        operand: remapValue(instruction.operand, rename),
      };
    case 'atomic-exchange':
      return {
        ...instruction,
        address: remapValue(instruction.address, rename),
        value: remapValue(instruction.value, rename),
      };
    case 'atomic-compare-exchange':
      return {
        ...instruction,
        address: remapValue(instruction.address, rename),
        expected: remapValue(instruction.expected, rename),
        desired: remapValue(instruction.desired, rename),
      };
    case 'memcpy':
      return {
        ...instruction,
        dest: remapValue(instruction.dest, rename),
        source: remapValue(instruction.source, rename),
      };
    case 'memzero':
      return { ...instruction, dest: remapValue(instruction.dest, rename) };
    case 'call':
      return {
        ...instruction,
        callee: remapValue(instruction.callee, rename),
        arguments: instruction.arguments.map(argument => (
          remapValue(argument, rename)
        )),
      };
    case 'asm':
      return {
        ...instruction,
        outputs: instruction.outputs.map(operand => ({
          ...operand,
          value: remapValue(operand.value, rename),
          address: operand.address === null
            ? null
            : remapValue(operand.address, rename),
        })),
        inputs: instruction.inputs.map(operand => ({
          ...operand,
          value: remapValue(operand.value, rename),
          address: operand.address === null
            ? null
            : remapValue(operand.address, rename),
        })),
      };
  }
}

function remapValue(
  value: IrValue,
  rename: ReadonlyMap<string, string>,
): IrValue {
  if (value.kind === 'symbol') {
    const mapped = rename.get(value.name);
    return mapped === undefined || mapped === value.name
      ? value
      : { ...value, name: mapped };
  }
  if (value.kind === 'aggregate') {
    const address = remapValue(value.address, rename);
    return address === value.address ? value : { ...value, address };
  }
  return value;
}

function deriveModuleName(file: string): string {
  if (file === '-' || file === '<stdin>') {
    return 'iflow_c';
  }
  const base = file.replace(/\\/g, '/').split('/').pop() ?? '';
  const stem = base.replace(/\.[^.]*$/, '');
  const sanitized = stem.replace(/[^A-Za-z0-9_]/g, '_');
  return sanitized.length > 0 ? sanitized : 'iflow_c';
}

/** Re-exported so callers can display the compiler identity consistently. */
export { CONTRACT_VERSION };
