/**
 * IR builder with block and temporary-register bookkeeping.
 *
 * The builder never guesses a terminator: a block is closed exactly once and
 * emitting into a closed block is an internal error.
 */

import type { SourceLocation } from '../contract';
import type { CType } from '../frontend/ctype';
import type {
  IrBlock,
  IrFunction,
  IrInstruction,
  IrRegister,
  IrTerminator,
} from './ir';

export class IrBuilder {
  private readonly blocks: IrBlock[] = [];
  private readonly labels = new Set<string>();
  private nextRegister = 1;
  private nextBlock = 1;
  private current: IrBlock;
  private readonly entryLabel: string;

  constructor(
    readonly functionName: string,
    private readonly functionType: IrFunction['type'],
    readonly parameters: IrFunction['parameters'],
    readonly location: SourceLocation,
  ) {
    this.entryLabel = this.uniqueLabel('entry');
    this.current = this.addBlock(this.entryLabel);
  }

  get entry(): string {
    return this.entryLabel;
  }

  get currentBlock(): IrBlock {
    return this.current;
  }

  get currentLabel(): string {
    return this.current.label;
  }

  get isTerminated(): boolean {
    return this.current.terminator !== null;
  }

  temp(type: CType): IrRegister {
    const register: IrRegister = {
      kind: 'register',
      id: this.nextRegister,
      type,
    };
    this.nextRegister += 1;
    return register;
  }

  emit(instruction: IrInstruction): void {
    if (this.current.terminator !== null) {
      throw new Error(
        `cannot emit ${instruction.kind} after terminator in ${this.current.label}`,
      );
    }
    this.current.instructions.push(instruction);
  }

  terminate(terminator: IrTerminator): void {
    if (this.current.terminator !== null) {
      throw new Error(`block ${this.current.label} already has a terminator`);
    }
    this.current.terminator = terminator;
  }

  newBlock(prefix = 'block'): string {
    return this.createBlock(prefix);
  }

  startBlock(label: string): void {
    if (!this.labels.has(label)) {
      throw new Error(`unknown IR block '${label}'`);
    }
    const block = this.blocks.find(candidate => candidate.label === label);
    if (!block) {
      throw new Error(`unknown IR block '${label}'`);
    }
    this.current = block;
  }

  ensureBlock(label: string, prefix = 'block'): string {
    if (!this.labels.has(label)) {
      this.addBlock(label);
    }
    return label;
  }

  createBlock(prefix = 'block'): string {
    const label = this.uniqueLabel(prefix);
    this.addBlock(label);
    return label;
  }

  finish(): IrFunction {
    if (this.current.terminator === null) {
      throw new Error(`block ${this.current.label} has no terminator`);
    }
    for (const block of this.blocks) {
      if (block.terminator === null) {
        throw new Error(`block ${block.label} has no terminator`);
      }
    }
    return {
      name: this.functionName,
      type: this.functionType,
      parameters: this.parameters,
      blocks: this.blocks,
      entry: this.entryLabel,
    };
  }

  private uniqueLabel(prefix: string): string {
    const base = prefix.replace(/[^A-Za-z0-9_]/g, '_');
    let label = base;
    while (this.labels.has(label)) {
      label = `${base}_${this.nextBlock}`;
      this.nextBlock += 1;
    }
    this.labels.add(label);
    return label;
  }

  private addBlock(label: string): IrBlock {
    this.labels.add(label);
    const block: IrBlock = {
      label,
      instructions: [],
      terminator: null,
    };
    this.blocks.push(block);
    return block;
  }
}
