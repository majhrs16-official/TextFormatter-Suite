/**
 * Target-independent three-address IR.
 *
 * C1 produces a typed AST; this layer removes syntax, makes every evaluation
 * order explicit and keeps memory operations visible. The backend consumes
 * only this representation and never re-resolves C types.
 */

import type { SourceLocation } from '../contract';
import type { CFunctionType, CType } from '../frontend/ctype';

export interface IrRegister {
  readonly kind: 'register';
  readonly id: number;
  readonly type: CType;
}

export interface IrIntegerConstant {
  readonly kind: 'integer';
  readonly value: bigint;
  readonly type: CType;
}

export interface IrFloatingConstant {
  readonly kind: 'floating';
  readonly value: number;
  readonly type: CType;
}

/** Address of a global, function or string literal. */
export interface IrSymbolConstant {
  readonly kind: 'symbol';
  readonly name: string;
  readonly type: CType;
}

/**
 * Aggregate rvalue represented by the address of its storage.
 *
 * C aggregate values have no scalar register representation. The baseline
 * backend only consumes them through `memcpy`; a scalar instruction that
 * receives one fails explicitly instead of loading the first field.
 */
export interface IrAggregateValue {
  readonly kind: 'aggregate';
  readonly address: IrValue;
  readonly type: CType;
  readonly volatile: boolean;
}

export type IrValue =
  | IrRegister
  | IrIntegerConstant
  | IrFloatingConstant
  | IrSymbolConstant
  | IrAggregateValue;

export type IrUnaryOperator = '-' | '~' | '!';

export type IrBinaryOperator =
  | '+'
  | '-'
  | '*'
  | '/'
  | '%'
  | '&'
  | '|'
  | '^'
  | '<<'
  | '>>';

export type IrCompareOperator = '==' | '!=' | '<' | '>' | '<=' | '>=';

export interface IrInstructionBase {
  readonly location: SourceLocation;
}

export interface IrAllocaInstruction extends IrInstructionBase {
  readonly kind: 'alloca';
  readonly dest: IrRegister;
  readonly allocatedType: CType;
  readonly size: number;
  readonly alignment: number;
}

/** Loads an incoming ABI argument into a register. */
export interface IrParamInstruction extends IrInstructionBase {
  readonly kind: 'param';
  readonly dest: IrRegister;
  readonly index: number;
  readonly parameterType: CType;
}

export interface IrCopyInstruction extends IrInstructionBase {
  readonly kind: 'copy';
  readonly dest: IrRegister;
  readonly source: IrValue;
}

export interface IrUnaryInstruction extends IrInstructionBase {
  readonly kind: 'unary';
  readonly operator: IrUnaryOperator;
  readonly dest: IrRegister;
  readonly operand: IrValue;
  readonly type: CType;
}

export interface IrBinaryInstruction extends IrInstructionBase {
  readonly kind: 'binary';
  readonly operator: IrBinaryOperator;
  readonly dest: IrRegister;
  readonly left: IrValue;
  readonly right: IrValue;
  /** Type used for the operation after the usual arithmetic conversions. */
  readonly operandType: CType;
  readonly type: CType;
}

export interface IrCompareInstruction extends IrInstructionBase {
  readonly kind: 'compare';
  readonly operator: IrCompareOperator;
  readonly dest: IrRegister;
  readonly left: IrValue;
  readonly right: IrValue;
  readonly operandType: CType;
  readonly signed: boolean;
}

export interface IrCastInstruction extends IrInstructionBase {
  readonly kind: 'cast';
  readonly dest: IrRegister;
  readonly source: IrValue;
  readonly from: CType;
  readonly to: CType;
}

export interface IrLoadInstruction extends IrInstructionBase {
  readonly kind: 'load';
  readonly dest: IrRegister;
  readonly address: IrValue;
  readonly type: CType;
  readonly volatile: boolean;
}

export interface IrStoreInstruction extends IrInstructionBase {
  readonly kind: 'store';
  readonly address: IrValue;
  readonly value: IrValue;
  readonly type: CType;
  readonly volatile: boolean;
}

/** Sequentially consistent atomic load of a scalar (1, 2, 4 or 8 bytes). */
export interface IrAtomicLoadInstruction extends IrInstructionBase {
  readonly kind: 'atomic-load';
  readonly dest: IrRegister;
  readonly address: IrValue;
  readonly type: CType;
}

/** Sequentially consistent atomic store of a scalar (1, 2, 4 or 8 bytes). */
export interface IrAtomicStoreInstruction extends IrInstructionBase {
  readonly kind: 'atomic-store';
  readonly address: IrValue;
  readonly value: IrValue;
  readonly type: CType;
}

/**
 * Atomic read-modify-write of a scalar (1, 2, 4 or 8 bytes). `dest` receives
 * the value after the operation unless `returnPrevious` is set, in which case
 * it receives the value read before the update, as required by `atomic_fetch_*`.
 * `operandType` controls signedness for division and shifts.
 */
export interface IrAtomicRmwInstruction extends IrInstructionBase {
  readonly kind: 'atomic-rmw';
  readonly operator: IrBinaryOperator;
  readonly dest: IrRegister;
  readonly address: IrValue;
  readonly operand: IrValue;
  readonly type: CType;
  readonly operandType: CType;
  readonly returnPrevious?: boolean;
}

/** Atomic exchange of a scalar; `dest` receives the previous value. */
export interface IrAtomicExchangeInstruction extends IrInstructionBase {
  readonly kind: 'atomic-exchange';
  readonly dest: IrRegister;
  readonly address: IrValue;
  readonly value: IrValue;
  readonly type: CType;
}

/**
 * Atomic compare-exchange of a scalar. `expected` is a pointer to a non-atomic
 * object; `dest` receives a boolean success result and `expected` is updated
 * with the observed value when the comparison fails.
 */
export interface IrAtomicCompareExchangeInstruction extends IrInstructionBase {
  readonly kind: 'atomic-compare-exchange';
  readonly dest: IrRegister;
  readonly address: IrValue;
  readonly expected: IrValue;
  readonly desired: IrValue;
  readonly type: CType;
}

/** Byte copy between two aggregate storage regions. */
export interface IrMemcpyInstruction extends IrInstructionBase {
  readonly kind: 'memcpy';
  readonly dest: IrValue;
  readonly source: IrValue;
  readonly size: number;
  readonly volatile: boolean;
}

/** Zero-fill of an aggregate storage region. */
export interface IrMemzeroInstruction extends IrInstructionBase {
  readonly kind: 'memzero';
  readonly dest: IrValue;
  readonly size: number;
  readonly volatile: boolean;
}

export interface IrCallInstruction extends IrInstructionBase {
  readonly kind: 'call';
  readonly dest: IrRegister | null;
  readonly callee: IrValue;
  readonly arguments: readonly IrValue[];
  readonly functionType: CFunctionType;
}

/**
 * One operand of an inline asm statement.
 *
 * Outputs that use `r` are written back from the assigned register to
 * `address` after the template runs. `m` operands carry a storage address and
 * are substituted as a memory reference. `i` operands carry an integer
 * constant and are substituted literally.
 */
export interface IrAsmOperand {
  readonly role: 'output' | 'input';
  readonly constraint: 'r' | 'm' | 'i';
  readonly value: IrValue;
  readonly address: IrValue | null;
  readonly type: CType;
  /** True for `+` outputs that must preload the current lvalue value. */
  readonly initialize: boolean;
}

/** Inline asm with GNU-style `%N` operand substitution. */
export interface IrAsmInstruction extends IrInstructionBase {
  readonly kind: 'asm';
  readonly template: string;
  readonly volatile: boolean;
  readonly outputs: readonly IrAsmOperand[];
  readonly inputs: readonly IrAsmOperand[];
  /**
   * Declared clobbers. The baseline backend spills every virtual register and
   * never keeps a value in R5–R12 across the template, so the declaration
   * needs no extra register save; it is kept for traceability and validation.
   */
  readonly clobbers: readonly string[];
}

export type IrInstruction =
  | IrAllocaInstruction
  | IrParamInstruction
  | IrCopyInstruction
  | IrUnaryInstruction
  | IrBinaryInstruction
  | IrCompareInstruction
  | IrCastInstruction
  | IrLoadInstruction
  | IrStoreInstruction
  | IrAtomicLoadInstruction
  | IrAtomicStoreInstruction
  | IrAtomicRmwInstruction
  | IrAtomicExchangeInstruction
  | IrAtomicCompareExchangeInstruction
  | IrMemcpyInstruction
  | IrMemzeroInstruction
  | IrCallInstruction
  | IrAsmInstruction;

export interface IrJumpTerminator {
  readonly kind: 'jump';
  readonly target: string;
}

export interface IrBranchTerminator {
  readonly kind: 'branch';
  readonly condition: IrValue;
  readonly whenTrue: string;
  readonly whenFalse: string;
}

export interface IrReturnTerminator {
  readonly kind: 'return';
  readonly value: IrValue | null;
}

export interface IrUnreachableTerminator {
  readonly kind: 'unreachable';
}

export type IrTerminator =
  | IrJumpTerminator
  | IrBranchTerminator
  | IrReturnTerminator
  | IrUnreachableTerminator;

export interface IrBlock {
  readonly label: string;
  readonly instructions: IrInstruction[];
  terminator: IrTerminator | null;
}

export interface IrParameter {
  readonly name: string | null;
  readonly type: CType;
  readonly symbol: string;
}

export interface IrFunction {
  readonly name: string;
  /** Source-level function type; ABI details live in `parameters`. */
  readonly type: CFunctionType;
  /**
   * Parameters in ABI order. An aggregate return adds a hidden result pointer
   * first; every aggregate by-value parameter is represented by a pointer.
   */
  readonly parameters: readonly IrParameter[];
  readonly blocks: IrBlock[];
  readonly entry: string;
}

export interface IrDataPiece {
  readonly offset: number;
  readonly bytes?: readonly number[];
  readonly word?: {
    readonly symbol?: string;
    readonly value?: bigint;
  };
}

export interface IrGlobalInitializer {
  readonly size: number;
  readonly pieces: readonly IrDataPiece[];
}

export interface IrGlobal {
  readonly name: string;
  readonly type: CType;
  readonly linkage: 'external' | 'internal';
  readonly initializer: IrGlobalInitializer | null;
}

export interface IrStringConstant {
  readonly name: string;
  readonly bytes: readonly number[];
}

export interface IrModule {
  readonly name: string;
  readonly entry: string | null;
  readonly functions: readonly IrFunction[];
  readonly globals: readonly IrGlobal[];
  readonly strings: readonly IrStringConstant[];
}
