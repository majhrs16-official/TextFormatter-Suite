/**
 * C4 — deterministic local optimization.
 *
 * `-O0` is the identity. `-O1` runs a bounded fixed-point of local constant
 * propagation, integer constant folding, identity peepholes, dead pure-code
 * elimination and control-flow pruning on the three-address IR. Every pass is
 * deterministic (source order and stable maps) and conservative:
 *
 * - volatile loads/stores, inline assembly and atomic operations are never
 *   removed or reordered;
 * - floating-point arithmetic and comparisons are not folded, preserving
 *   IEEE-754 behavior including NaN and signed zero;
 * - integer division and remainder by a non-constant or zero divisor are not
 *   folded or deleted, preserving the runtime trap;
 * - scalar locals whose address never escapes may forward a stored value to a
 *   direct non-volatile load in the same block.
 */

import type { SourceLocation } from '../contract';
import {
  formatCType,
  isEnumType,
  isFloatingType,
  isIntegerType,
  isPointerType,
  sameCType,
  valueType,
  type CType,
} from '../frontend/ctype';
import type {
  IrBlock,
  IrBinaryInstruction,
  IrCompareInstruction,
  IrCopyInstruction,
  IrFunction,
  IrInstruction,
  IrIntegerConstant,
  IrModule,
  IrRegister,
  IrTerminator,
  IrUnaryInstruction,
  IrValue,
} from './ir';
import { verifyModule } from './verify';

export type OptimizationLevel = 'O0' | 'O1';

const MAX_ITERATIONS = 32;

/** Optimizes a module without mutating it. `-O0` returns the input as-is. */
export function optimizeModule(
  module: IrModule,
  level: OptimizationLevel = 'O1',
): IrModule {
  if (level === 'O0') {
    return module;
  }
  if (level !== 'O1') {
    throw new Error(`unsupported optimization level '${String(level)}'`);
  }
  const optimized: IrModule = {
    ...module,
    functions: module.functions.map(optimizeFunction),
  };
  const problems = verifyModule(optimized);
  if (problems.length > 0) {
    throw new Error(
      `optimizer produced invalid IR:\n${problems.map(p => `  ${p}`).join('\n')}`,
    );
  }
  return optimized;
}

function serializeFunction(fn: IrFunction): string {
  return JSON.stringify(fn, (_key, value: unknown) => (
    typeof value === 'bigint' ? `${value.toString()}n` : value
  ));
}

function optimizeFunction(fn: IrFunction): IrFunction {
  let current = fn;
  for (let iteration = 0; iteration < MAX_ITERATIONS; iteration += 1) {
    const before = serializeFunction(current);
    const nonEscaping = findNonEscapingAllocas(current);
    current = propagateAndFold(current, nonEscaping);
    current = pruneControlFlow(current);
    current = eliminateDeadLocalStores(current, nonEscaping);
    current = eliminateDeadCode(current);
    if (serializeFunction(current) === before) {
      return current;
    }
  }
  return current;
}

function isScalarObjectType(type: CType): boolean {
  const value = valueType(type);
  return isIntegerType(value) || isPointerType(value)
    || isEnumType(value) || isFloatingType(value);
}

/**
 * An alloca is non-escaping when every use of its address register is the
 * direct, non-volatile address operand of a scalar load or store. Passing the
 * address anywhere else (call, pointer arithmetic, memcpy, asm, cast) marks
 * it as escaping and disables all local memory assumptions.
 */
function findNonEscapingAllocas(fn: IrFunction): ReadonlySet<number> {
  const allocas = new Set<number>();
  for (const block of fn.blocks) {
    for (const instruction of block.instructions) {
      if (instruction.kind === 'alloca') {
        allocas.add(instruction.dest.id);
      }
    }
  }
  const escaping = new Set<number>();
  const inspectValue = (value: IrValue, allowed: number | null): void => {
    switch (value.kind) {
      case 'register':
        if (allocas.has(value.id) && value.id !== allowed) {
          escaping.add(value.id);
        }
        return;
      case 'aggregate':
        inspectValue(value.address, null);
        return;
      default:
        return;
    }
  };
  for (const block of fn.blocks) {
    for (const instruction of block.instructions) {
      switch (instruction.kind) {
        case 'load': {
          if (!instruction.volatile && isScalarObjectType(instruction.type)
            && instruction.address.kind === 'register') {
            inspectValue(instruction.address, instruction.address.id);
          } else {
            inspectValue(instruction.address, null);
          }
          break;
        }
        case 'store': {
          inspectValue(instruction.value, null);
          if (!instruction.volatile && isScalarObjectType(instruction.type)
            && instruction.address.kind === 'register') {
            inspectValue(instruction.address, instruction.address.id);
          } else {
            inspectValue(instruction.address, null);
          }
          break;
        }
        default:
          for (const use of usesOf(instruction)) {
            inspectValue(use, null);
          }
          break;
      }
    }
    if (block.terminator !== null) {
      for (const use of terminatorUses(block.terminator)) {
        inspectValue(use, null);
      }
    }
  }
  const result = new Set<number>();
  for (const id of allocas) {
    if (!escaping.has(id)) {
      result.add(id);
    }
  }
  return result;
}

function propagateAndFold(
  fn: IrFunction,
  nonEscaping: ReadonlySet<number>,
): IrFunction {
  const blocks: IrBlock[] = [];
  for (const block of fn.blocks) {
    const env = new Map<number, IrValue>();
    const localMemory = new Map<number, {
      readonly value: IrValue;
      readonly type: CType;
    }>();
    const instructions: IrInstruction[] = [];

    const resolve = (value: IrValue): IrValue => {
      if (value.kind === 'register') {
        return env.get(value.id) ?? value;
      }
      if (value.kind === 'aggregate') {
        const address = resolve(value.address);
        if (address === value.address) {
          return value;
        }
        return { ...value, address };
      }
      return value;
    };

    for (const original of block.instructions) {
      let instruction = rewriteInstruction(original, resolve);
      let replacement: IrValue | null = null;

      switch (instruction.kind) {
        case 'copy': {
          const source = retagConstant(instruction.source, instruction.dest.type);
          instruction = { ...instruction, source };
          if (canCarryReplacement(instruction.dest, source)) {
            replacement = source;
          }
          break;
        }
        case 'unary': {
          const folded = foldUnary(instruction);
          if (folded !== null) {
            instruction = makeCopy(instruction.dest, folded, instruction.location);
            replacement = folded;
          }
          break;
        }
        case 'binary': {
          const simplified = simplifyBinary(instruction, instruction.dest);
          if (simplified.kind === 'copy') {
            instruction = simplified;
            if (canCarryReplacement(instruction.dest, simplified.source)) {
              replacement = simplified.source;
            }
          } else {
            instruction = simplified;
          }
          break;
        }
        case 'compare': {
          const folded = foldCompare(instruction);
          if (folded !== null) {
            instruction = makeCopy(instruction.dest, folded, instruction.location);
            replacement = folded;
          } else {
            const simplified = simplifyCompareWithSelf(instruction);
            if (simplified !== null) {
              instruction = makeCopy(instruction.dest, simplified, instruction.location);
              replacement = simplified;
            }
          }
          break;
        }
        case 'cast': {
          const folded = foldCast(instruction);
          if (folded !== null) {
            instruction = makeCopy(instruction.dest, folded, instruction.location);
            replacement = folded;
          }
          break;
        }
        case 'load': {
          if (!instruction.volatile && instruction.address.kind === 'register'
            && nonEscaping.has(instruction.address.id)) {
            const forwarded = localMemory.get(instruction.address.id);
            if (forwarded !== undefined
              && sameCType(valueType(forwarded.type), valueType(instruction.type))) {
              const source = retagConstant(forwarded.value, instruction.dest.type);
              instruction = makeCopy(instruction.dest, source, instruction.location);
              if (canCarryReplacement(instruction.dest, source)) {
                replacement = source;
              }
            }
          }
          break;
        }
        case 'store': {
          if (!instruction.volatile && instruction.address.kind === 'register'
            && nonEscaping.has(instruction.address.id)) {
            localMemory.set(instruction.address.id, {
              value: instruction.value,
              type: instruction.type,
            });
          }
          break;
        }
        case 'memcpy':
        case 'memzero':
          // Non-escaping analysis excludes allocas used here; nothing to do.
          break;
        default:
          break;
      }

      instructions.push(instruction);
      if (replacement !== null && instruction.kind === 'copy') {
        env.set(instruction.dest.id, replacement);
      }
    }

    let terminator = block.terminator;
    if (terminator !== null) {
      terminator = rewriteTerminator(terminator, resolve);
    }
    blocks.push({ label: block.label, instructions, terminator });
  }
  return { ...fn, blocks };
}

function rewriteInstruction(
  instruction: IrInstruction,
  resolve: (value: IrValue) => IrValue,
): IrInstruction {
  switch (instruction.kind) {
    case 'alloca':
    case 'param':
      return instruction;
    case 'copy':
      return { ...instruction, source: resolve(instruction.source) };
    case 'unary':
      return { ...instruction, operand: resolve(instruction.operand) };
    case 'binary':
      return {
        ...instruction,
        left: resolve(instruction.left),
        right: resolve(instruction.right),
      };
    case 'compare':
      return {
        ...instruction,
        left: resolve(instruction.left),
        right: resolve(instruction.right),
      };
    case 'cast':
      return { ...instruction, source: resolve(instruction.source) };
    case 'load':
      return { ...instruction, address: resolve(instruction.address) };
    case 'store':
      return {
        ...instruction,
        address: resolve(instruction.address),
        value: resolve(instruction.value),
      };
    case 'atomic-load':
      return { ...instruction, address: resolve(instruction.address) };
    case 'atomic-store':
      return {
        ...instruction,
        address: resolve(instruction.address),
        value: resolve(instruction.value),
      };
    case 'atomic-rmw':
      return {
        ...instruction,
        address: resolve(instruction.address),
        operand: resolve(instruction.operand),
      };
    case 'atomic-exchange':
      return {
        ...instruction,
        address: resolve(instruction.address),
        value: resolve(instruction.value),
      };
    case 'atomic-compare-exchange':
      return {
        ...instruction,
        address: resolve(instruction.address),
        expected: resolve(instruction.expected),
        desired: resolve(instruction.desired),
      };
    case 'memcpy':
      return {
        ...instruction,
        dest: resolve(instruction.dest),
        source: resolve(instruction.source),
      };
    case 'memzero':
      return { ...instruction, dest: resolve(instruction.dest) };
    case 'call':
      return {
        ...instruction,
        callee: resolve(instruction.callee),
        arguments: instruction.arguments.map(argument => resolve(argument)),
      };
    case 'asm':
      return {
        ...instruction,
        outputs: instruction.outputs.map(operand => ({
          ...operand,
          value: resolve(operand.value),
          address: operand.address === null ? null : resolve(operand.address),
        })),
        inputs: instruction.inputs.map(operand => ({
          ...operand,
          value: resolve(operand.value),
          address: operand.address === null ? null : resolve(operand.address),
        })),
      };
  }
}

function rewriteTerminator(
  terminator: IrTerminator,
  resolve: (value: IrValue) => IrValue,
): IrTerminator {
  if (terminator.kind === 'branch') {
    return { ...terminator, condition: resolve(terminator.condition) };
  }
  if (terminator.kind === 'return' && terminator.value !== null) {
    return { ...terminator, value: resolve(terminator.value) };
  }
  return terminator;
}

function canCarryReplacement(dest: IrRegister, value: IrValue): boolean {
  if (value.kind === 'integer') {
    return (isIntegerType(valueType(dest.type))
      || isPointerType(valueType(dest.type))) && isIntegerType(valueType(value.type));
  }
  if (value.kind === 'floating') {
    return isFloatingType(valueType(dest.type))
      && isFloatingType(valueType(value.type))
      && value.type.size === dest.type.size;
  }
  if (value.kind === 'register') {
    return sameCType(valueType(dest.type), valueType(value.type));
  }
  return false;
}

function retagConstant(value: IrValue, destType: CType): IrValue {
  if (value.kind === 'integer') {
    if (isIntegerType(valueType(destType)) || isPointerType(valueType(destType))) {
      if (value.type === destType) {
        return value;
      }
      return makeIntegerConstant(value.value, destType);
    }
    return value;
  }
  if (value.kind === 'floating') {
    if (isFloatingType(valueType(destType))
      && value.type.size === destType.size) {
      if (value.type === destType) {
        return value;
      }
      return { ...value, type: destType };
    }
  }
  return value;
}

function makeCopy(
  dest: IrRegister,
  source: IrValue,
  location: SourceLocation,
): IrCopyInstruction {
  return { kind: 'copy', dest, source, location };
}

type SimplifiedBinary = IrBinaryInstruction | IrCopyInstruction;

function simplifyBinary(
  instruction: IrBinaryInstruction,
  dest: IrRegister,
): SimplifiedBinary {
  const operandType = valueType(instruction.operandType);
  if (!isIntegerType(operandType) || !isIntegerType(valueType(instruction.type))) {
    return instruction;
  }
  if (instruction.left.kind === 'integer'
    && instruction.right.kind === 'integer') {
    const folded = foldBinary(instruction);
    if (folded !== null) {
      return makeCopy(dest, folded, instruction.location);
    }
    return instruction;
  }

  const width = integerWidth(operandType);
  const allOnes = (1n << BigInt(width)) - 1n;
  const { operator, left, right } = instruction;
  const leftConstant = left.kind === 'integer' ? normalizeToType(left.value, operandType) : null;
  const rightConstant = right.kind === 'integer' ? normalizeToType(right.value, operandType) : null;

  const zero = (): SimplifiedBinary => makeCopy(
    dest,
    makeIntegerConstant(0n, dest.type),
    instruction.location,
  );
  const identity = (value: IrValue): SimplifiedBinary => {
    if (sameCType(valueType(dest.type), valueType(value.type))) {
      return makeCopy(dest, value, instruction.location);
    }
    return instruction;
  };

  switch (operator) {
    case '+':
      if (rightConstant === 0n) {
        return identity(left);
      }
      if (leftConstant === 0n) {
        return identity(right);
      }
      break;
    case '-':
      if (rightConstant === 0n) {
        return identity(left);
      }
      if (left.kind === 'register' && right.kind === 'register'
        && left.id === right.id) {
        return zero();
      }
      break;
    case '*':
      if (leftConstant === 0n || rightConstant === 0n) {
        return zero();
      }
      if (rightConstant === 1n) {
        return identity(left);
      }
      if (leftConstant === 1n) {
        return identity(right);
      }
      break;
    case '/':
      if (rightConstant === 1n) {
        return identity(left);
      }
      break;
    case '%':
      if (rightConstant === 1n) {
        return zero();
      }
      break;
    case '&':
      if (leftConstant === 0n || rightConstant === 0n) {
        return zero();
      }
      if (leftConstant !== null && BigInt.asUintN(width, leftConstant) === allOnes) {
        return identity(right);
      }
      if (rightConstant !== null && BigInt.asUintN(width, rightConstant) === allOnes) {
        return identity(left);
      }
      if (left.kind === 'register' && right.kind === 'register'
        && left.id === right.id) {
        return identity(left);
      }
      break;
    case '|':
      if (rightConstant === 0n) {
        return identity(left);
      }
      if (leftConstant === 0n) {
        return identity(right);
      }
      if (left.kind === 'register' && right.kind === 'register'
        && left.id === right.id) {
        return identity(left);
      }
      if (leftConstant !== null && BigInt.asUintN(width, leftConstant) === allOnes) {
        return makeCopy(dest, makeIntegerConstant(-1n, dest.type), instruction.location);
      }
      if (rightConstant !== null && BigInt.asUintN(width, rightConstant) === allOnes) {
        return makeCopy(dest, makeIntegerConstant(-1n, dest.type), instruction.location);
      }
      if (leftConstant === 0n) {
        return identity(right);
      }
      break;
    case '^':
      if (rightConstant === 0n) {
        return identity(left);
      }
      if (leftConstant === 0n) {
        return identity(right);
      }
      if (left.kind === 'register' && right.kind === 'register'
        && left.id === right.id) {
        return zero();
      }
      break;
    case '<<':
    case '>>':
      if (rightConstant === 0n) {
        return identity(left);
      }
      break;
    default:
      break;
  }
  return instruction;
}

function simplifyCompareWithSelf(
  instruction: IrCompareInstruction,
): IrIntegerConstant | null {
  if (instruction.left.kind !== 'register'
    || instruction.right.kind !== 'register'
    || instruction.left.id !== instruction.right.id) {
    return null;
  }
  const operandType = valueType(instruction.operandType);
  if (!isIntegerType(operandType) && !isPointerType(operandType)) {
    return null;
  }
  let result: boolean;
  switch (instruction.operator) {
    case '==':
    case '<=':
    case '>=':
      result = true;
      break;
    case '!=':
    case '<':
    case '>':
      result = false;
      break;
  }
  return makeIntegerConstant(result ? 1n : 0n, instruction.dest.type);
}

function foldUnary(instruction: IrUnaryInstruction): IrIntegerConstant | null {
  if (instruction.operand.kind !== 'integer') {
    return null;
  }
  const resultType = valueType(instruction.type);
  if (!isIntegerType(resultType)) {
    return null;
  }
  const operandType = valueType(instruction.operand.type);
  if (!isIntegerType(operandType)) {
    return null;
  }
  const width = integerWidth(instruction.type);
  const value = instruction.operand.value;
  switch (instruction.operator) {
    case '-':
      return makeIntegerConstant(-value, instruction.type);
    case '~':
      return makeIntegerConstant(
        ~BigInt.asUintN(width, normalizeToType(value, instruction.type)),
        instruction.type,
      );
    case '!':
      return makeIntegerConstant(value === 0n ? 1n : 0n, instruction.type);
  }
}

function foldBinary(instruction: IrBinaryInstruction): IrIntegerConstant | null {
  if (instruction.left.kind !== 'integer'
    || instruction.right.kind !== 'integer') {
    return null;
  }
  const operandType = valueType(instruction.operandType);
  const resultType = valueType(instruction.type);
  if (!isIntegerType(operandType) || !isIntegerType(resultType)) {
    return null;
  }
  const width = integerWidth(operandType);
  const unsignedLeft = BigInt.asUintN(width, instruction.left.value);
  const unsignedRight = BigInt.asUintN(width, instruction.right.value);
  const signed = operandType.signed;
  const left = signed ? BigInt.asIntN(width, unsignedLeft) : unsignedLeft;
  const right = signed ? BigInt.asIntN(width, unsignedRight) : unsignedRight;
  let result: bigint;
  switch (instruction.operator) {
    case '+':
      result = left + right;
      break;
    case '-':
      result = left - right;
      break;
    case '*':
      result = left * right;
      break;
    case '&':
      result = unsignedLeft & unsignedRight;
      break;
    case '|':
      result = unsignedLeft | unsignedRight;
      break;
    case '^':
      result = unsignedLeft ^ unsignedRight;
      break;
    case '/':
      if (right === 0n) {
        return null;
      }
      if (signed && left === -(1n << BigInt(width - 1)) && right === -1n) {
        return null;
      }
      result = left / right;
      break;
    case '%':
      if (right === 0n) {
        return null;
      }
      if (signed && left === -(1n << BigInt(width - 1)) && right === -1n) {
        return null;
      }
      result = left % right;
      break;
    case '<<':
      if (right < 0n || right >= BigInt(width)) {
        return null;
      }
      result = BigInt.asUintN(width, unsignedLeft) << right;
      break;
    case '>>':
      if (right < 0n || right >= BigInt(width)) {
        return null;
      }
      result = signed ? left >> right : unsignedLeft >> right;
      break;
  }
  return makeIntegerConstant(result, instruction.type);
}

function foldCompare(
  instruction: IrCompareInstruction,
): IrIntegerConstant | null {
  if (instruction.left.kind !== 'integer'
    || instruction.right.kind !== 'integer') {
    return null;
  }
  const operandType = valueType(instruction.operandType);
  if (isFloatingType(operandType)) {
    return null;
  }
  if (!isIntegerType(operandType) && !isPointerType(operandType)) {
    return null;
  }
  const size = operandType.size;
  if (size === null || size <= 0 || size > 8) {
    return null;
  }
  const width = size * 8;
  const unsignedLeft = BigInt.asUintN(width, instruction.left.value);
  const unsignedRight = BigInt.asUintN(width, instruction.right.value);
  const signed = instruction.signed && isIntegerType(operandType);
  const left = signed ? BigInt.asIntN(width, unsignedLeft) : unsignedLeft;
  const right = signed ? BigInt.asIntN(width, unsignedRight) : unsignedRight;
  let result: boolean;
  switch (instruction.operator) {
    case '==':
      result = unsignedLeft === unsignedRight;
      break;
    case '!=':
      result = unsignedLeft !== unsignedRight;
      break;
    case '<':
      result = left < right;
      break;
    case '>':
      result = left > right;
      break;
    case '<=':
      result = left <= right;
      break;
    case '>=':
      result = left >= right;
      break;
  }
  return makeIntegerConstant(result ? 1n : 0n, instruction.dest.type);
}

function foldCast(
  instruction: Extract<IrInstruction, { kind: 'cast' }>,
): IrIntegerConstant | null {
  if (instruction.source.kind !== 'integer') {
    return null;
  }
  const from = valueType(instruction.from);
  const to = valueType(instruction.to);
  if (isFloatingType(from) || isFloatingType(to)) {
    return null;
  }
  if (!isIntegerType(from) && !isPointerType(from)) {
    return null;
  }
  if (!isIntegerType(to) && !isPointerType(to)) {
    return null;
  }
  return makeIntegerConstant(instruction.source.value, instruction.to);
}

function pruneControlFlow(fn: IrFunction): IrFunction {
  const blocks = fn.blocks.map(block => {
    const terminator = block.terminator;
    if (terminator === null || terminator.kind !== 'branch') {
      return block;
    }
    const condition = terminator.condition;
    if (condition.kind === 'integer') {
      const target = condition.value !== 0n
        ? terminator.whenTrue
        : terminator.whenFalse;
      return {
        ...block,
        terminator: { kind: 'jump' as const, target },
      };
    }
    return block;
  });
  const byLabel = new Map(blocks.map(block => [block.label, block]));
  const reachable = new Set<string>();
  const queue = [fn.entry];
  while (queue.length > 0) {
    const label = queue.pop() as string;
    if (reachable.has(label)) {
      continue;
    }
    const block = byLabel.get(label);
    if (block === undefined) {
      continue;
    }
    reachable.add(label);
    for (const target of targetsOfTerminator(block.terminator)) {
      if (!reachable.has(target)) {
        queue.push(target);
      }
    }
  }
  return {
    ...fn,
    blocks: blocks.filter(block => reachable.has(block.label)),
  };
}

function eliminateDeadLocalStores(
  fn: IrFunction,
  nonEscaping: ReadonlySet<number>,
): IrFunction {
  const loaded = new Set<number>();
  for (const block of fn.blocks) {
    for (const instruction of block.instructions) {
      if (instruction.kind === 'load' && instruction.address.kind === 'register') {
        loaded.add(instruction.address.id);
      }
    }
  }
  const dead = new Set<number>();
  for (const id of nonEscaping) {
    if (!loaded.has(id)) {
      dead.add(id);
    }
  }
  if (dead.size === 0) {
    return fn;
  }
  const blocks = fn.blocks.map(block => ({
    ...block,
    instructions: block.instructions.filter(instruction => {
      if (instruction.kind !== 'store'
        || instruction.volatile
        || instruction.address.kind !== 'register') {
        return true;
      }
      return !dead.has(instruction.address.id);
    }),
  }));
  return { ...fn, blocks };
}

function eliminateDeadCode(fn: IrFunction): IrFunction {
  let blocks = fn.blocks;
  for (let iteration = 0; iteration < MAX_ITERATIONS; iteration += 1) {
    const uses = new Map<number, number>();
    const addUse = (value: IrValue): void => {
      for (const register of registersInValue(value)) {
        uses.set(register, (uses.get(register) ?? 0) + 1);
      }
    };
    for (const block of blocks) {
      for (const instruction of block.instructions) {
        for (const value of usesOf(instruction)) {
          addUse(value);
        }
      }
      if (block.terminator !== null) {
        for (const value of terminatorUses(block.terminator)) {
          addUse(value);
        }
      }
    }
    let changed = false;
    blocks = blocks.map(block => ({
      ...block,
      instructions: block.instructions.filter(instruction => {
        const dest = destinationOf(instruction);
        if (dest === null || (uses.get(dest.id) ?? 0) > 0) {
          return true;
        }
        if (!isPureRemovable(instruction)) {
          return true;
        }
        changed = true;
        return false;
      }),
    }));
    if (!changed) {
      return { ...fn, blocks };
    }
  }
  return { ...fn, blocks };
}

function isPureRemovable(instruction: IrInstruction): boolean {
  switch (instruction.kind) {
    case 'alloca':
    case 'param':
    case 'copy':
    case 'unary':
    case 'compare':
    case 'cast':
      return true;
    case 'binary': {
      const result = valueType(instruction.type);
      if (isFloatingType(result)) {
        return true;
      }
      if (instruction.operator === '/' || instruction.operator === '%') {
        if (instruction.right.kind !== 'integer') {
          return false;
        }
        const operandType = valueType(instruction.operandType);
        if (instruction.right.value === 0n) {
          return false;
        }
        if (isIntegerType(operandType) && operandType.signed
          && normalizeToType(instruction.right.value, operandType) === -1n) {
          return false;
        }
      }
      return true;
    }
    case 'load':
      return !instruction.volatile;
    default:
      return false;
  }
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
            : [operand.value, operand.address]
        )),
        ...instruction.inputs.map(operand => operand.value),
      ];
  }
}

function terminatorUses(terminator: IrTerminator): readonly IrValue[] {
  if (terminator.kind === 'branch') {
    return [terminator.condition];
  }
  if (terminator.kind === 'return' && terminator.value !== null) {
    return [terminator.value];
  }
  return [];
}

function registersInValue(value: IrValue): readonly number[] {
  if (value.kind === 'register') {
    return [value.id];
  }
  if (value.kind === 'aggregate') {
    return registersInValue(value.address);
  }
  return [];
}

function targetsOfTerminator(terminator: IrTerminator | null): readonly string[] {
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

function integerWidth(type: CType): number {
  const value = valueType(type);
  const size = value.size;
  if (size === null || size <= 0 || size > 8) {
    throw new Error(`type '${formatCType(type)}' is not an integer width`);
  }
  return size * 8;
}

function isBooleanType(type: CType): boolean {
  const value = valueType(type);
  return isIntegerType(value) && value.name === '_Bool';
}

function makeIntegerConstant(value: bigint, type: CType): IrIntegerConstant {
  return {
    kind: 'integer',
    value: normalizeToType(value, type),
    type,
  };
}

function normalizeToType(value: bigint, type: CType): bigint {
  const target = valueType(type);
  if (isBooleanType(target)) {
    return value === 0n ? 0n : 1n;
  }
  if (!isIntegerType(target) && !isPointerType(target) && !isEnumType(target)) {
    return value;
  }
  const size = target.size;
  if (size === null || size <= 0 || size > 8) {
    return value;
  }
  const bits = BigInt(size * 8);
  const modulus = 1n << bits;
  let normalized = ((value % modulus) + modulus) % modulus;
  const signed = isIntegerType(target) && target.signed;
  if (signed && normalized >= (1n << (bits - 1n))) {
    normalized -= modulus;
  }
  return normalized;
}
