/**
 * Structural verifier for the three-address IR.
 *
 * It catches malformed builders before lowering: duplicate registers, missing
 * definitions, unknown blocks and unterminated blocks. Dominance is not
 * required because the baseline backend spills every virtual register to a
 * frame slot and never relies on SSA form.
 */

import type {
  IrBlock,
  IrFunction,
  IrInstruction,
  IrModule,
  IrRegister,
  IrValue,
} from './ir';

export function verifyModule(module: IrModule): readonly string[] {
  const problems: string[] = [];
  const functionNames = new Set<string>();
  for (const fn of module.functions) {
    if (functionNames.has(fn.name)) {
      problems.push(`duplicate function '${fn.name}'`);
    }
    functionNames.add(fn.name);
    problems.push(...verifyFunction(fn));
  }
  const globalNames = new Set<string>();
  for (const global of module.globals) {
    if (globalNames.has(global.name)) {
      problems.push(`duplicate global '${global.name}'`);
    }
    globalNames.add(global.name);
  }
  const stringNames = new Set<string>();
  for (const string of module.strings) {
    if (stringNames.has(string.name)) {
      problems.push(`duplicate string '${string.name}'`);
    }
    stringNames.add(string.name);
  }
  return problems;
}

function verifyFunction(fn: IrFunction): readonly string[] {
  const problems: string[] = [];
  const labels = new Set<string>();
  for (const block of fn.blocks) {
    if (labels.has(block.label)) {
      problems.push(`duplicate block '${block.label}' in '${fn.name}'`);
    }
    labels.add(block.label);
  }
  if (!labels.has(fn.entry)) {
    problems.push(`entry block '${fn.entry}' missing in '${fn.name}'`);
  }

  const defined = new Set<number>();
  for (const block of fn.blocks) {
    for (const instruction of block.instructions) {
      const dest = destinationOf(instruction);
      if (dest !== null) {
        if (defined.has(dest.id)) {
          problems.push(
            `register %${dest.id} defined twice in '${fn.name}'`,
          );
        }
        defined.add(dest.id);
      }
    }
  }

  for (const block of fn.blocks) {
    if (block.terminator === null) {
      problems.push(`block '${block.label}' has no terminator`);
    } else {
      for (const target of targetsOf(block)) {
        if (!labels.has(target)) {
          problems.push(
            `block '${block.label}' jumps to unknown '${target}'`,
          );
        }
      }
    }
    for (const instruction of block.instructions) {
      for (const value of usesOf(instruction)) {
        for (const register of registersIn(value)) {
          if (!defined.has(register.id)) {
            problems.push(
              `register %${register.id} used before definition in '${block.label}'`,
            );
          }
        }
      }
    }
    if (block.terminator?.kind === 'branch') {
      for (const register of registersIn(block.terminator.condition)) {
        if (!defined.has(register.id)) {
          problems.push(
            `branch register %${register.id} used before definition`,
          );
        }
      }
    }
    if (block.terminator?.kind === 'return'
      && block.terminator.value !== null) {
      for (const register of registersIn(block.terminator.value)) {
        if (!defined.has(register.id)) {
          problems.push(
            `return register %${register.id} used before definition`,
          );
        }
      }
    }
  }
  return problems;
}

function destinationOf(instruction: IrInstruction): IrRegister | null {
  switch (instruction.kind) {
    case 'store':
    case 'atomic-store':
    case 'memcpy':
    case 'memzero':
    case 'asm':
      return null;
    default:
      return instruction.dest;
  }
}

function usesOf(instruction: IrInstruction): readonly IrValue[] {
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
      return [instruction.callee, ...instruction.arguments];
    case 'asm':
      return [
        ...instruction.outputs.flatMap(operand => (
          operand.address === null
            ? [operand.value]
            : [operand.address]
        )),
        ...instruction.inputs.map(operand => operand.value),
      ];
  }
}

function registersIn(value: IrValue): readonly IrRegister[] {
  if (value.kind === 'register') {
    return [value];
  }
  if (value.kind === 'aggregate') {
    return registersIn(value.address);
  }
  return [];
}

function targetsOf(block: IrBlock): readonly string[] {
  const terminator = block.terminator;
  if (terminator === null) {
    return [];
  }
  if (terminator.kind === 'jump') {
    return [terminator.target];
  }
  if (terminator.kind === 'branch') {
    return [terminator.whenTrue, terminator.whenFalse];
  }
  return [];
}
