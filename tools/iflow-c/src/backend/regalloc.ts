/**
 * Baseline frame allocation for the spill-all backend.
 *
 * Every virtual register receives a naturally sized slot (4 bytes for the
 * 32-bit scalar slice, 8 bytes for 64-bit integers and floating values) and
 * every `alloca`
 * receives a naturally aligned region. No virtual register is kept in a
 * physical register across instructions: the emitter always reloads from the
 * frame, which keeps calls, branches and loops trivially correct at `-O0`.
 */

import type { IrFunction, IrInstruction, IrRegister } from '../ir/ir';

export interface FrameLayout {
  /** Total frame size in bytes, aligned to 8. */
  readonly frameSize: number;
  /** Register id -> positive distance below FP. */
  readonly slots: ReadonlyMap<number, number>;
  /** Register id -> slot size in bytes. */
  readonly slotSizes: ReadonlyMap<number, number>;
  /** Alloca register id -> positive distance below FP of the region start. */
  readonly allocas: ReadonlyMap<number, number>;
}

class FrameAllocator {
  private offset = 0;

  allocate(size: number, alignment: number): number {
    const safeSize = Math.max(1, size);
    const safeAlignment = Math.max(1, alignment);
    this.offset = alignUp(this.offset, safeAlignment);
    this.offset += safeSize;
    return this.offset;
  }

  finish(): number {
    return alignUp(this.offset, 8);
  }
}

export function allocateFrame(fn: IrFunction): FrameLayout {
  const allocator = new FrameAllocator();
  const slots = new Map<number, number>();
  const slotSizes = new Map<number, number>();
  const allocas = new Map<number, number>();

  const allocateSlot = (register: IrRegister): void => {
    if (!slots.has(register.id)) {
      const size = register.type.size ?? 4;
      const slotSize = Math.max(4, size);
      const alignment = slotSize > 4 ? 8 : 4;
      slots.set(register.id, allocator.allocate(slotSize, alignment));
      slotSizes.set(register.id, slotSize);
    }
  };

  for (const block of fn.blocks) {
    for (const instruction of block.instructions) {
      if (instruction.kind === 'alloca') {
        const region = allocator.allocate(
          instruction.size,
          instruction.alignment,
        );
        allocas.set(instruction.dest.id, region);
        allocateSlot(instruction.dest);
        continue;
      }
      const dest = destinationOf(instruction);
      if (dest !== null) {
        allocateSlot(dest);
      }
    }
  }

  return {
    frameSize: allocator.finish(),
    slots,
    slotSizes,
    allocas,
  };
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

function alignUp(value: number, alignment: number): number {
  return Math.ceil(value / alignment) * alignment;
}
