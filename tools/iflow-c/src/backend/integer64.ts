/**
 * Private 64-bit integer helpers emitted into the program image.
 *
 * The ISA provides only 32-bit `MUL`/`DIV`/`MOD`, so the backend emits small
 * shift-add and restoring-division routines for `long long`. They are ordinary
 * C ABI v3 functions with private `$iflow$` names and are emitted only when a
 * module actually uses the corresponding operator. C3 may consolidate them
 * into `libiflow`; the language and IR contracts do not change.
 */

import type { IrModule } from '../ir/ir';
import { isIntegerType, valueType } from '../frontend/ctype';

export const INTEGER64_HELPERS = Object.freeze({
  multiply: '$iflow$mul64',
  unsignedDivide: '$iflow$udiv64',
  unsignedRemainder: '$iflow$umod64',
  divide: '$iflow$div64',
  remainder: '$iflow$mod64',
});

export type Integer64Helper = keyof typeof INTEGER64_HELPERS;

/**
 * Collects the helpers required by a module and closes over their
 * dependencies: the unsigned remainder calls the unsigned divide and the
 * multiply helpers, and the signed wrappers call their unsigned counterparts.
 */
export function collectInteger64Helpers(
  module: IrModule,
): ReadonlySet<Integer64Helper> {
  const helpers = new Set<Integer64Helper>();
  for (const fn of module.functions) {
    for (const block of fn.blocks) {
      for (const instruction of block.instructions) {
        if (instruction.kind !== 'binary') {
          continue;
        }
        const operandType = valueType(instruction.operandType);
        if (!isIntegerType(operandType) || operandType.size !== 8) {
          continue;
        }
        switch (instruction.operator) {
          case '*':
            helpers.add('multiply');
            break;
          case '/':
            helpers.add(operandType.signed ? 'divide' : 'unsignedDivide');
            break;
          case '%':
            helpers.add(
              operandType.signed ? 'remainder' : 'unsignedRemainder',
            );
            break;
          default:
            break;
        }
      }
    }
  }
  if (helpers.has('divide')) {
    helpers.add('unsignedDivide');
  }
  if (helpers.has('remainder')) {
    helpers.add('unsignedRemainder');
  }
  if (helpers.has('unsignedRemainder')) {
    helpers.add('unsignedDivide');
    helpers.add('multiply');
  }
  return helpers;
}

export function emitInteger64Helpers(
  lines: string[],
  helpers: ReadonlySet<Integer64Helper>,
): void {
  if (helpers.has('multiply')) {
    emitMultiply(lines);
  }
  if (helpers.has('unsignedDivide')) {
    emitUnsignedDivide(lines);
  }
  if (helpers.has('unsignedRemainder')) {
    emitUnsignedRemainder(lines);
  }
  if (helpers.has('divide')) {
    emitSignedDivide(lines);
  }
  if (helpers.has('remainder')) {
    emitSignedRemainder(lines);
  }
}

/**
 * Low 64 bits of `a * b` by shift-add. It never needs the high half of a
 * 32-bit product, so the 32-bit `MUL` restriction is irrelevant.
 */
function emitMultiply(lines: string[]): void {
  lines.push(
    '',
    '; internal 64-bit multiply (low 64 bits)',
    '.align 4',
    `${INTEGER64_HELPERS.multiply}:`,
    'PUSH LR',
    'PUSH FP',
    'MOV FP, SP',
    'SUB SP, 32',
    'MOV R0, [FP + 8]',
    'MOV [FP - 4], R0',
    'MOV R0, [FP + 12]',
    'MOV [FP - 8], R0',
    'MOV R0, [FP + 16]',
    'MOV [FP - 12], R0',
    'MOV R0, [FP + 20]',
    'MOV [FP - 16], R0',
    'MOV R0, 0',
    'MOV [FP - 20], R0',
    'MOV [FP - 24], R0',
    'MOV R0, 64',
    'MOV [FP - 28], R0',
    `${INTEGER64_HELPERS.multiply}_loop:`,
    'MOV R0, [FP - 12]',
    'AND R0, 1',
    'CMP R0, 0',
    `JZ ${INTEGER64_HELPERS.multiply}_skip`,
    'MOV R0, [FP - 20]',
    'MOV R1, [FP - 24]',
    'MOV R2, [FP - 4]',
    'MOV R3, [FP - 8]',
    'ADD R0, R2',
    'ADC R1, R3',
    'MOV [FP - 20], R0',
    'MOV [FP - 24], R1',
    `${INTEGER64_HELPERS.multiply}_skip:`,
    'MOV R0, [FP - 4]',
    'MOV R1, [FP - 8]',
    'MOV R2, R0',
    'SHR R2, 31',
    'SHL R0, 1',
    'SHL R1, 1',
    'OR R1, R2',
    'MOV [FP - 4], R0',
    'MOV [FP - 8], R1',
    'MOV R0, [FP - 12]',
    'MOV R1, [FP - 16]',
    'MOV R2, R1',
    'SHR R2, 31',
    'SHR R0, 1',
    'SHL R2, 31',
    'OR R0, R2',
    'SHR R1, 1',
    'MOV [FP - 12], R0',
    'MOV [FP - 16], R1',
    'MOV R0, [FP - 28]',
    'SUB R0, 1',
    'MOV [FP - 28], R0',
    'CMP R0, 0',
    `JNZ ${INTEGER64_HELPERS.multiply}_loop`,
    'MOV R0, [FP - 20]',
    'MOV R1, [FP - 24]',
    'MOV SP, FP',
    'POP FP',
    'POP LR',
    'RET',
  );
}

/**
 * Unsigned 64/64 restoring division. A zero divisor executes a native
 * `DIVU` with a zero divisor, so the program traps with `DIVIDE_BY_ZERO`
 * exactly like the 32-bit instruction instead of inventing a result.
 */
function emitUnsignedDivide(lines: string[]): void {
  lines.push(
    '',
    '; internal unsigned 64-bit divide',
    '.align 4',
    `${INTEGER64_HELPERS.unsignedDivide}:`,
    'PUSH LR',
    'PUSH FP',
    'MOV FP, SP',
    'SUB SP, 40',
    'MOV R0, [FP + 8]',
    'MOV [FP - 4], R0',
    'MOV R0, [FP + 12]',
    'MOV [FP - 8], R0',
    'MOV R0, [FP + 16]',
    'MOV [FP - 12], R0',
    'MOV R0, [FP + 20]',
    'MOV [FP - 16], R0',
    'MOV R0, [FP - 12]',
    'MOV R1, [FP - 16]',
    'OR R0, R1',
    'CMP R0, 0',
    `JNZ ${INTEGER64_HELPERS.unsignedDivide}_nonzero`,
    'MOV R2, 0',
    'DIVU R3, R2',
    `${INTEGER64_HELPERS.unsignedDivide}_nonzero:`,
    'MOV R0, 0',
    'MOV [FP - 20], R0',
    'MOV [FP - 24], R0',
    'MOV [FP - 28], R0',
    'MOV [FP - 32], R0',
    'MOV R0, 64',
    'MOV [FP - 36], R0',
    `${INTEGER64_HELPERS.unsignedDivide}_loop:`,
    'MOV R0, [FP - 4]',
    'MOV R1, [FP - 8]',
    'MOV R4, R1',
    'SHR R4, 31',
    'MOV R2, R0',
    'SHR R2, 31',
    'SHL R0, 1',
    'SHL R1, 1',
    'OR R1, R2',
    'MOV [FP - 4], R0',
    'MOV [FP - 8], R1',
    'MOV R0, [FP - 20]',
    'MOV R1, [FP - 24]',
    'MOV R2, R1',
    'SHR R2, 31',
    'SHL R0, 1',
    'OR R0, R2',
    'SHL R1, 1',
    'OR R1, R4',
    'MOV [FP - 20], R0',
    'MOV [FP - 24], R1',
    'MOV R2, [FP - 12]',
    'MOV R3, [FP - 16]',
    'CMP R1, R3',
    `JB ${INTEGER64_HELPERS.unsignedDivide}_shift`,
    `JHI ${INTEGER64_HELPERS.unsignedDivide}_subtract`,
    'CMP R0, R2',
    `JB ${INTEGER64_HELPERS.unsignedDivide}_shift`,
    `${INTEGER64_HELPERS.unsignedDivide}_subtract:`,
    'SUB R0, R2',
    'MOV R4, 0',
    'ADC R4, 0xFFFFFFFF',
    'SUB R1, R3',
    'ADD R1, R4',
    'MOV [FP - 20], R0',
    'MOV [FP - 24], R1',
    'MOV R0, [FP - 28]',
    'MOV R1, [FP - 32]',
    'MOV R2, R1',
    'SHR R2, 31',
    'SHL R0, 1',
    'OR R0, R2',
    'SHL R1, 1',
    'OR R1, 1',
    'MOV [FP - 28], R0',
    'MOV [FP - 32], R1',
    `JMP ${INTEGER64_HELPERS.unsignedDivide}_next`,
    `${INTEGER64_HELPERS.unsignedDivide}_shift:`,
    'MOV R0, [FP - 28]',
    'MOV R1, [FP - 32]',
    'MOV R2, R1',
    'SHR R2, 31',
    'SHL R0, 1',
    'OR R0, R2',
    'SHL R1, 1',
    'MOV [FP - 28], R0',
    'MOV [FP - 32], R1',
    `${INTEGER64_HELPERS.unsignedDivide}_next:`,
    'MOV R0, [FP - 36]',
    'SUB R0, 1',
    'MOV [FP - 36], R0',
    'CMP R0, 0',
    `JNZ ${INTEGER64_HELPERS.unsignedDivide}_loop`,
    'MOV R0, [FP - 28]',
    'MOV R1, [FP - 32]',
    'MOV SP, FP',
    'POP FP',
    'POP LR',
    'RET',
  );
}

/**
 * Unsigned remainder computed as `a - (a / b) * b`, reusing the divide and
 * multiply helpers instead of duplicating the restoring loop.
 */
function emitUnsignedRemainder(lines: string[]): void {
  lines.push(
    '',
    '; internal unsigned 64-bit remainder',
    '.align 4',
    `${INTEGER64_HELPERS.unsignedRemainder}:`,
    'PUSH LR',
    'PUSH FP',
    'MOV FP, SP',
    'SUB SP, 32',
    'MOV R0, [FP + 8]',
    'MOV [FP - 4], R0',
    'MOV R0, [FP + 12]',
    'MOV [FP - 8], R0',
    'MOV R0, [FP + 16]',
    'MOV [FP - 12], R0',
    'MOV R0, [FP + 20]',
    'MOV [FP - 16], R0',
    'MOV R0, [FP - 12]',
    'MOV R1, [FP - 16]',
    'PUSH R1',
    'PUSH R0',
    'MOV R0, [FP - 4]',
    'MOV R1, [FP - 8]',
    'PUSH R1',
    'PUSH R0',
    `CALL ${INTEGER64_HELPERS.unsignedDivide}`,
    'ADD SP, 16',
    'MOV [FP - 20], R0',
    'MOV [FP - 24], R1',
    'MOV R0, [FP - 12]',
    'MOV R1, [FP - 16]',
    'PUSH R1',
    'PUSH R0',
    'MOV R0, [FP - 20]',
    'MOV R1, [FP - 24]',
    'PUSH R1',
    'PUSH R0',
    `CALL ${INTEGER64_HELPERS.multiply}`,
    'ADD SP, 16',
    'MOV R2, R0',
    'MOV R3, R1',
    'MOV R0, [FP - 4]',
    'MOV R1, [FP - 8]',
    'SUB R0, R2',
    'MOV R4, 0',
    'ADC R4, 0xFFFFFFFF',
    'SUB R1, R3',
    'ADD R1, R4',
    'MOV SP, FP',
    'POP FP',
    'POP LR',
    'RET',
  );
}

/** Signed divide: absolute values, unsigned divide, sign of the quotient. */
function emitSignedDivide(lines: string[]): void {
  lines.push(
    '',
    '; internal signed 64-bit divide (truncates toward zero)',
    '.align 4',
    `${INTEGER64_HELPERS.divide}:`,
    'PUSH LR',
    'PUSH FP',
    'MOV FP, SP',
    'SUB SP, 24',
    'MOV R0, [FP + 8]',
    'MOV R1, [FP + 12]',
    'MOV R2, [FP + 16]',
    'MOV R3, [FP + 20]',
    'MOV R4, R1',
    'SAR R4, 31',
    'MOV [FP - 4], R4',
    'MOV R4, R3',
    'SAR R4, 31',
    'MOV [FP - 8], R4',
    'MOV R4, [FP - 4]',
    'XOR R0, R4',
    'XOR R1, R4',
    'MOV R2, 0',
    'SUB R2, R0',
    'MOV R3, 0',
    'ADC R3, 0xFFFFFFFF',
    'MOV R0, R2',
    'MOV R2, 0',
    'SUB R2, R1',
    'ADD R2, R3',
    'MOV R1, R2',
    'MOV [FP - 12], R0',
    'MOV [FP - 16], R1',
    'MOV R2, [FP + 16]',
    'MOV R3, [FP + 20]',
    'MOV R4, [FP - 8]',
    'XOR R2, R4',
    'XOR R3, R4',
    'MOV R0, 0',
    'SUB R0, R2',
    'MOV R1, 0',
    'ADC R1, 0xFFFFFFFF',
    'MOV R2, R0',
    'MOV R0, 0',
    'SUB R0, R3',
    'ADD R0, R1',
    'MOV R3, R0',
    'MOV [FP - 20], R2',
    'MOV [FP - 24], R3',
    'MOV R0, [FP - 20]',
    'MOV R1, [FP - 24]',
    'PUSH R1',
    'PUSH R0',
    'MOV R0, [FP - 12]',
    'MOV R1, [FP - 16]',
    'PUSH R1',
    'PUSH R0',
    `CALL ${INTEGER64_HELPERS.unsignedDivide}`,
    'ADD SP, 16',
    'MOV R2, [FP - 4]',
    'MOV R3, [FP - 8]',
    'XOR R2, R3',
    'CMP R2, 0',
    `JZ ${INTEGER64_HELPERS.divide}_done`,
    'MOV R2, 0',
    'SUB R2, R0',
    'MOV R3, 0',
    'ADC R3, 0xFFFFFFFF',
    'MOV R0, R2',
    'MOV R2, 0',
    'SUB R2, R1',
    'ADD R2, R3',
    'MOV R1, R2',
    `${INTEGER64_HELPERS.divide}_done:`,
    'MOV SP, FP',
    'POP FP',
    'POP LR',
    'RET',
  );
}

/** Signed remainder: sign follows the dividend, as C requires. */
function emitSignedRemainder(lines: string[]): void {
  lines.push(
    '',
    '; internal signed 64-bit remainder',
    '.align 4',
    `${INTEGER64_HELPERS.remainder}:`,
    'PUSH LR',
    'PUSH FP',
    'MOV FP, SP',
    'SUB SP, 24',
    'MOV R0, [FP + 8]',
    'MOV R1, [FP + 12]',
    'MOV R2, [FP + 16]',
    'MOV R3, [FP + 20]',
    'MOV R4, R1',
    'SAR R4, 31',
    'MOV [FP - 4], R4',
    'MOV R4, R3',
    'SAR R4, 31',
    'MOV [FP - 8], R4',
    'MOV R4, [FP - 4]',
    'XOR R0, R4',
    'XOR R1, R4',
    'MOV R2, 0',
    'SUB R2, R0',
    'MOV R3, 0',
    'ADC R3, 0xFFFFFFFF',
    'MOV R0, R2',
    'MOV R2, 0',
    'SUB R2, R1',
    'ADD R2, R3',
    'MOV R1, R2',
    'MOV [FP - 12], R0',
    'MOV [FP - 16], R1',
    'MOV R2, [FP + 16]',
    'MOV R3, [FP + 20]',
    'MOV R4, [FP - 8]',
    'XOR R2, R4',
    'XOR R3, R4',
    'MOV R0, 0',
    'SUB R0, R2',
    'MOV R1, 0',
    'ADC R1, 0xFFFFFFFF',
    'MOV R2, R0',
    'MOV R0, 0',
    'SUB R0, R3',
    'ADD R0, R1',
    'MOV R3, R0',
    'MOV [FP - 20], R2',
    'MOV [FP - 24], R3',
    'MOV R0, [FP - 20]',
    'MOV R1, [FP - 24]',
    'PUSH R1',
    'PUSH R0',
    'MOV R0, [FP - 12]',
    'MOV R1, [FP - 16]',
    'PUSH R1',
    'PUSH R0',
    `CALL ${INTEGER64_HELPERS.unsignedRemainder}`,
    'ADD SP, 16',
    'MOV R2, [FP - 4]',
    'CMP R2, 0',
    `JZ ${INTEGER64_HELPERS.remainder}_done`,
    'MOV R2, 0',
    'SUB R2, R0',
    'MOV R3, 0',
    'ADC R3, 0xFFFFFFFF',
    'MOV R0, R2',
    'MOV R2, 0',
    'SUB R2, R1',
    'ADD R2, R3',
    'MOV R1, R2',
    `${INTEGER64_HELPERS.remainder}_done:`,
    'MOV SP, FP',
    'POP FP',
    'POP LR',
    'RET',
  );
}
