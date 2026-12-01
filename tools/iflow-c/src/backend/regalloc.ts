/**
 * Baseline frame allocation for the spill-all backend.
 *
 * Every virtual register receives a 4-byte slot and every `alloca` receives a
 * naturally aligned region. No virtual register is kept in a physical register
 * across instructions: the emitter always reloads from the frame, which keeps
 * calls, branches and loops trivially correct at `-O0`.
 */

import type { IrFunction, IrInstruction } from '../ir/ir';

export interface FrameLayout {
  /** Total frame size in bytes, aligned to 8. */
  readonly frameSize: number;
  /** Register id -> positive distance below FP. */
  readonly slots: ReadonlyMap<number, number>;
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
  const allocas = new Map<number, number>();

  const allocateSlot = (id: number): void => {
    if (!slots.has(id)) {
      slots.set(id, allocator.allocate(4, 4));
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
        allocateSlot(instruction.dest.id);
        continue;
      }
      const dest = destinationOf(instruction);
      if (dest !== null) {
        allocateSlot(dest.id);
      }
    }
  }

  return {
    frameSize: allocator.finish(),
    slots,
    allocas,
  };
}

function destinationOf(instruction: IrInstruction): { id: number } | null {
  switch (instruction.kind) {
    case 'store':
    case 'memcpy':
    case 'memzero':
      return null;
    default:
      return instruction.dest;
  }
}

function alignUp(value: number, alignment: number): number {
  return Math.ceil(value / alignment) * alignment;
}
