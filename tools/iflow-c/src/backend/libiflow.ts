/**
 * On-demand linking of the baseline libiflow `mem*`/`str*` routines.
 *
 * libiflow is compiled once through the normal frontend, lowering and
 * verifier. The emitter includes only the routines referenced by undefined
 * symbols in the user module, closes over calls between runtime routines and
 * never shadows a function or object the user already defines.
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
import { LIBIFLOW_SOURCE } from './libiflow-source';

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
] as const);

let cachedModule: IrModule | null = null;

export function buildLibiflowModule(): IrModule {
  if (cachedModule !== null) {
    return cachedModule;
  }
  const preprocessed = preprocess(LIBIFLOW_SOURCE, '$libiflow.c');
  const parsed = parse(preprocessed.tokens);
  const semantic = analyze(parsed.translationUnit);
  const lowered = lowerTranslationUnit(semantic.unit, '$libiflow');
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
  cachedModule = lowered.module;
  return cachedModule;
}

/**
 * Returns runtime functions to emit, in runtime source order.
 */
export function collectLibiflowFunctions(
  module: IrModule,
): readonly IrFunction[] {
  const runtime = buildLibiflowModule();
  const runtimeByName = new Map(runtime.functions.map(fn => [fn.name, fn]));
  const provided = new Set([
    ...module.functions.map(fn => fn.name),
    ...module.globals.map(global => global.name),
    ...module.strings.map(string => string.name),
  ]);
  const required = new Set<string>();
  const referenced = collectModuleSymbols(module);
  const queue = [...referenced].filter(
    name => runtimeByName.has(name) && !provided.has(name),
  );
  while (queue.length > 0) {
    const name = queue.pop()!;
    if (required.has(name)) {
      continue;
    }
    required.add(name);
    const fn = runtimeByName.get(name);
    if (fn === undefined) {
      continue;
    }
    for (const dependency of collectFunctionSymbols(fn)) {
      if (runtimeByName.has(dependency)
        && !required.has(dependency)
        && !provided.has(dependency)) {
        queue.push(dependency);
      }
    }
  }
  return runtime.functions.filter(fn => required.has(fn.name));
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
