/**
 * On-demand linking of the baseline `libiflow` runtime.
 *
 * The runtime is split into freestanding C sources compiled once through the
 * normal frontend, lowering and verifier: `mem*`/`str*` plus the explicit
 * arena, the private 64-bit integer helpers and the private IEEE-754
 * soft-float helpers. The emitter includes only functions required by the
 * user module (direct symbols, 64-bit operators and floating operators),
 * closes over calls between runtime functions and never shadows a function or
 * object the user already defines.
 */

import type {
  IrFunction,
  IrInstruction,
  IrModule,
  IrValue,
} from '../ir/ir';
import { verifyModule } from '../ir/verify';
import { lowerTranslationUnit } from '../ir/lower';
import { analyze, parse, preprocess } from '../frontend';
import {
  isFloatingType,
  isIntegerType,
  valueType,
  type CType,
} from '../frontend/ctype';
import { INTEGER64_HELPERS } from './integer64';
import { INTEGER64_SOURCE } from './integer64-source';
import { LIBIFLOW_SOURCE } from './libiflow-source';
import {
  softfloatBinaryHelper,
  softfloatConversionHelper,
} from './softfloat';
import { SOFTFLOAT_SOURCE } from './softfloat-source';

export const LIBIFLOW_FUNCTIONS = Object.freeze([
  'memcpy',
  'memmove',
  'memset',
  'memcmp',
  'memchr',
  'strlen',
  'strcmp',
  'strncmp',
  'strcpy',
  'strncpy',
  'strcat',
  'strncat',
  'strchr',
  'strrchr',
  'strstr',
  'iflow_arena_init',
  'iflow_arena_alloc',
  'iflow_arena_reset',
  'iflow_arena_used',
  'iflow_arena_remaining',
] as const);

export interface LibiflowFunction {
  readonly function: IrFunction;
  /** Symbol name emitted in `.flowasm`. */
  readonly name: string;
  /** True when the internal `__iflow_` prefix is rewritten to `$iflow$`. */
  readonly rewritePrivate: boolean;
}

interface RuntimeSpec {
  readonly filename: string;
  readonly moduleName: string;
  readonly source: string;
}

interface RuntimeEntry extends LibiflowFunction {
  readonly module: IrModule;
}

const RUNTIME_SPECS: readonly RuntimeSpec[] = Object.freeze([
  Object.freeze({
    filename: '$libiflow.c',
    moduleName: '$libiflow',
    source: LIBIFLOW_SOURCE,
  }),
  Object.freeze({
    filename: '$integer64.c',
    moduleName: '$integer64',
    source: INTEGER64_SOURCE,
  }),
  Object.freeze({
    filename: '$softfloat.c',
    moduleName: '$softfloat',
    source: SOFTFLOAT_SOURCE,
  }),
]);

let cachedEntries: readonly RuntimeEntry[] | null = null;

function buildRuntimeModule(spec: RuntimeSpec): IrModule {
  const preprocessed = preprocess(spec.source, spec.filename);
  const parsed = parse(preprocessed.tokens);
  const semantic = analyze(parsed.translationUnit);
  const lowered = lowerTranslationUnit(semantic.unit, spec.moduleName);
  const diagnostics = [
    ...preprocessed.diagnostics,
    ...parsed.diagnostics,
    ...semantic.diagnostics,
    ...lowered.diagnostics,
  ];
  if (lowered.module === null || diagnostics.length > 0
    || lowered.module.functions.length === 0) {
    const detail = diagnostics
      .map(item => `${item.line}:${item.column} ${item.message}`)
      .join('; ');
    throw new Error(
      `cannot build libiflow runtime${detail ? `: ${detail}` : ''}`,
    );
  }
  const problems = verifyModule(lowered.module);
  if (problems.length > 0) {
    throw new Error(
      'cannot build libiflow runtime:\n'
      + problems.map(problem => `  ${problem}`).join('\n'),
    );
  }
  return lowered.module;
}

function emittedRuntimeName(name: string): string {
  return name.startsWith('__iflow_')
    ? `$iflow$${name.slice('__iflow_'.length)}`
    : name;
}

function runtimeEntries(): readonly RuntimeEntry[] {
  if (cachedEntries !== null) {
    return cachedEntries;
  }
  const entries: RuntimeEntry[] = [];
  for (const spec of RUNTIME_SPECS) {
    const module = buildRuntimeModule(spec);
    for (const fn of module.functions) {
      entries.push({
        module,
        function: fn,
        name: emittedRuntimeName(fn.name),
        rewritePrivate: fn.name.startsWith('__iflow_'),
      });
    }
  }
  cachedEntries = entries;
  return entries;
}

/** Builds the baseline module once; kept for callers and tests. */
export function buildLibiflowModule(): IrModule {
  return buildRuntimeModule(RUNTIME_SPECS[0]!);
}

/**
 * Returns runtime functions to emit, in stable runtime source order.
 */
export function collectLibiflowFunctions(
  module: IrModule,
): readonly LibiflowFunction[] {
  const entries = runtimeEntries();
  const byName = new Map(entries.map(entry => [entry.name, entry]));
  const provided = new Set([
    ...module.functions.map(fn => fn.name),
    ...module.globals.map(global => global.name),
    ...module.strings.map(string => string.name),
  ]);
  const required = new Set<string>();
  const queued = new Set<string>();
  const queue: string[] = [];
  const enqueue = (rawName: string): void => {
    const name = emittedRuntimeName(rawName);
    if (byName.has(name) && !provided.has(name)
      && !required.has(name) && !queued.has(name)) {
      queued.add(name);
      queue.push(name);
    }
  };

  for (const symbol of collectModuleSymbols(module)) {
    enqueue(symbol);
  }
  for (const helper of requiredHelpers(module.functions)) {
    enqueue(helper);
  }
  while (queue.length > 0) {
    const name = queue.pop()!;
    const entry = byName.get(name);
    if (entry === undefined || required.has(name)) {
      continue;
    }
    required.add(name);
    for (const symbol of collectFunctionSymbols(entry.function)) {
      enqueue(symbol);
    }
    for (const helper of requiredHelpers([entry.function])) {
      enqueue(helper);
    }
  }
  return entries
    .filter(entry => required.has(entry.name))
    .map(({ module: _module, ...entry }) => entry);
}

function requiredHelpers(
  functions: readonly IrFunction[],
): ReadonlySet<string> {
  const helpers = new Set<string>();
  const addInteger64 = (operator: string, type: CType): void => {
    const value = valueType(type);
    if (!isIntegerType(value) || value.size !== 8) {
      return;
    }
    switch (operator) {
      case '*':
        helpers.add(INTEGER64_HELPERS.multiply);
        break;
      case '/':
        helpers.add(
          value.signed
            ? INTEGER64_HELPERS.divide
            : INTEGER64_HELPERS.unsignedDivide,
        );
        break;
      case '%':
        helpers.add(
          value.signed
            ? INTEGER64_HELPERS.remainder
            : INTEGER64_HELPERS.unsignedRemainder,
        );
        break;
      default:
        break;
    }
  };
  for (const fn of functions) {
    for (const block of fn.blocks) {
      for (const instruction of block.instructions) {
        if (instruction.kind === 'binary') {
          const type = valueType(instruction.operandType);
          if (isFloatingType(type)) {
            const helper = softfloatBinaryHelper(
              instruction.operator,
              instruction.operandType,
            );
            if (helper !== null) {
              helpers.add(helper);
            }
          } else {
            addInteger64(instruction.operator, instruction.operandType);
          }
        } else if (instruction.kind === 'cast') {
          if (isFloatingType(valueType(instruction.from))
            || isFloatingType(valueType(instruction.to))) {
            const helper = softfloatConversionHelper(
              instruction.from,
              instruction.to,
            );
            if (helper !== null) {
              helpers.add(helper);
            }
          }
        } else if (instruction.kind === 'atomic-rmw'
          && valueType(instruction.type).size === 8) {
          addInteger64(instruction.operator, instruction.operandType);
        }
      }
    }
  }
  return helpers;
}

function collectModuleSymbols(module: IrModule): ReadonlySet<string> {
  const symbols = new Set<string>();
  for (const fn of module.functions) {
    for (const symbol of collectFunctionSymbols(fn)) {
      symbols.add(symbol);
    }
  }
  for (const global of module.globals) {
    const initializer = global.initializer;
    if (initializer === null) {
      continue;
    }
    for (const piece of initializer.pieces) {
      if (piece.word !== undefined && piece.word.symbol !== undefined) {
        symbols.add(piece.word.symbol);
      }
    }
  }
  return symbols;
}

function collectFunctionSymbols(fn: IrFunction): ReadonlySet<string> {
  const symbols = new Set<string>();
  const addValue = (value: IrValue): void => {
    if (value.kind === 'symbol') {
      symbols.add(value.name);
    } else if (value.kind === 'aggregate') {
      addValue(value.address);
    }
  };
  for (const block of fn.blocks) {
    for (const instruction of block.instructions) {
      for (const value of instructionValues(instruction)) {
        addValue(value);
      }
      if (instruction.kind === 'call') {
        addValue(instruction.callee);
      }
      if (instruction.kind === 'asm') {
        for (const operand of instruction.outputs) {
          addValue(operand.value);
          if (operand.address !== null) {
            addValue(operand.address);
          }
        }
        for (const operand of instruction.inputs) {
          addValue(operand.value);
        }
      }
    }
    const terminator = block.terminator;
    if (terminator?.kind === 'branch') {
      addValue(terminator.condition);
    } else if (terminator?.kind === 'return' && terminator.value !== null) {
      addValue(terminator.value);
    }
  }
  return symbols;
}

function instructionValues(
  instruction: IrInstruction,
): readonly IrValue[] {
  switch (instruction.kind) {
    case 'alloca':
    case 'param':
      return [];
    case 'copy':
      return [instruction.source];
    case 'unary':
      return [instruction.operand];
    case 'binary':
    case 'compare':
      return [instruction.left, instruction.right];
    case 'cast':
      return [instruction.source];
    case 'load':
      return [instruction.address];
    case 'store':
      return [instruction.address, instruction.value];
    case 'atomic-load':
      return [instruction.address];
    case 'atomic-store':
      return [instruction.address, instruction.value];
    case 'atomic-rmw':
      return [instruction.address, instruction.operand];
    case 'atomic-exchange':
      return [instruction.address, instruction.value];
    case 'atomic-compare-exchange':
      return [
        instruction.address,
        instruction.expected,
        instruction.desired,
      ];
    case 'memcpy':
      return [instruction.dest, instruction.source];
    case 'memzero':
      return [instruction.dest];
    case 'call':
      return instruction.arguments;
    case 'asm':
      return [];
  }
}
