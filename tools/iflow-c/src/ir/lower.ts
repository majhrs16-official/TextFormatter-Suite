/**
 * Typed AST → three-address IR.
 *
 * This is the C2 scalar, aggregate and 64-bit slice. It lowers every scalar
 * integer (32- and 64-bit), pointer, enum, control-flow, call and
 * global/string construct, plus aggregate initialization, assignment,
 * conditional values, byte copies, block-scope static storage, compound
 * literals, inline assembly and `struct`/`union` parameters and returns by
 * value. Floating values are stored, passed, returned, negated, compared and
 * operated on; integer↔floating and `float`↔`double` conversions lower to
 * explicit casts that the backend resolves to `$iflow$sf_*` helpers. Atomic
 * objects are limited to 32-bit scalars and lower to explicit atomic load,
 * store and read-modify-write IR. Aggregate arguments are copied by the caller
 * and passed through the ABI hidden pointer; an aggregate return uses the
 * caller-provided hidden result
 * pointer as the first argument.
 */

import {
  DIAGNOSTIC_CODES,
  diagnostic,
  type Diagnostic,
  type SourceLocation,
} from '../contract';
import type * as typed from '../frontend/typed-ast';
import { findAtomicBuiltin } from '../frontend/atomic-builtins';
import { encodeFloatBytes } from '../floating';
import {
  createPointerType,
  createPrimitiveType,
  formatCType,
  hasQualifier,
  isAggregateType,
  isArrayType,
  isAtomicType,
  isEnumType,
  isFloatingType,
  isFunctionType,
  isIntegerType,
  isPointerType,
  isStructType,
  isVoidType,
  promoteInteger,
  sameCType,
  usualArithmeticType,
  valueType,
  VOID_TYPE,
  type CArrayType,
  type CFunctionType,
  type CType,
} from '../frontend/ctype';
import { IrBuilder } from './builder';
import type {
  IrAggregateValue,
  IrAsmOperand,
  IrDataPiece,
  IrFunction,
  IrGlobal,
  IrFloatingConstant,
  IrGlobalInitializer,
  IrIntegerConstant,
  IrModule,
  IrParameter,
  IrRegister,
  IrStringConstant,
  IrSymbolConstant,
  IrValue,
} from './ir';

export interface LowerResult {
  readonly module: IrModule | null;
  readonly diagnostics: readonly Diagnostic[];
}

interface LocalStorage {
  readonly address: IrValue;
  readonly type: CType;
}

interface AggregateAddress {
  readonly address: IrValue;
  readonly volatile: boolean;
}

interface InitializerTarget {
  readonly offset: number;
  readonly type: CType;
}

interface SwitchContext {
  readonly cases: ReadonlyMap<typed.TypedCaseStatement, string>;
  readonly defaultBlock: string | null;
  readonly breakTarget: string;
}

const INT_TYPE = createPrimitiveType('int');
const LONG_TYPE = createPrimitiveType('long');
const UNSIGNED_LONG_TYPE = createPrimitiveType('unsigned long');
const BOOL_TYPE = createPrimitiveType('_Bool');

export function lowerTranslationUnit(
  unit: typed.TypedTranslationUnit,
  moduleName = 'iflow_c',
): LowerResult {
  return new Lowerer(unit, moduleName).lower();
}

class Lowerer {
  private readonly diagnostics: Diagnostic[] = [];
  private readonly functions: IrFunction[] = [];
  private readonly globals: IrGlobal[] = [];
  private readonly strings: IrStringConstant[] = [];
  private readonly emittedGlobals = new Set<typed.Symbol>();
  private readonly emittedGlobalNames = new Set<string>();
  private readonly definedFunctions = new Set<string>();
  private readonly symbolNames = new Map<typed.Symbol, string>();
  private nextString = 1;
  private nextStatic = 1;
  private nextLiteral = 1;
  private builder: IrBuilder | null = null;
  private functionType: CFunctionType | null = null;
  private aggregateResultAddress: IrValue | null = null;
  private locals = new Map<typed.Symbol, LocalStorage>();
  private labels = new Map<string, string>();
  private breakTargets: string[] = [];
  private continueTargets: string[] = [];
  private switches: SwitchContext[] = [];
  private entry: string | null = null;

  constructor(
    private readonly unit: typed.TypedTranslationUnit,
    private readonly moduleName: string,
  ) {}

  lower(): LowerResult {
    this.collectGlobals();
    this.collectFunctions();
    return {
      module: {
        name: this.moduleName,
        entry: this.entry,
        functions: this.functions,
        globals: this.globals,
        strings: this.strings,
      },
      diagnostics: this.diagnostics,
    };
  }

  private collectGlobals(): void {
    for (const declaration of this.unit.declarations) {
      if (declaration.kind === 'asm-statement') {
        this.unsupported(declaration.location, 'file-scope inline assembly');
        continue;
      }
      if (declaration.kind === 'function-definition'
        || declaration.kind === 'static-assert') {
        continue;
      }
      if (declaration.kind !== 'declaration') {
        continue;
      }
      const storage = declaration.specifiers.storage;
      for (const init of declaration.declarators) {
        const symbol = init.declarator.symbol;
        if (!symbol || symbol.kind !== 'variable') {
          continue;
        }
        if (this.emittedGlobals.has(symbol)) {
          continue;
        }
        const before = this.diagnostics.length;
        this.rejectUnsupportedValue(symbol.type, symbol.location);
        if (this.diagnostics.length !== before) {
          this.emittedGlobals.add(symbol);
          continue;
        }
        const isExtern = storage.includes('extern');
        if (isExtern && init.initializer === null) {
          continue;
        }
        if (this.emittedGlobalNames.has(symbol.name)) {
          this.emittedGlobals.add(symbol);
          continue;
        }
        const initializer = init.initializer === null
          ? null
          : this.lowerGlobalInitializer(init.initializer, symbol.type);
        if (init.initializer !== null && initializer === null) {
          this.emittedGlobals.add(symbol);
          continue;
        }
        this.globals.push({
          name: symbol.name,
          type: symbol.type,
          linkage: symbol.linkage === 'internal' ? 'internal' : 'external',
          initializer,
        });
        this.symbolNames.set(symbol, symbol.name);
        this.emittedGlobals.add(symbol);
        this.emittedGlobalNames.add(symbol.name);
      }
    }
  }

  private collectFunctions(): void {
    for (const declaration of this.unit.declarations) {
      if (declaration.kind !== 'function-definition') {
        continue;
      }
      if (this.definedFunctions.has(declaration.symbol.name)) {
        continue;
      }
      this.definedFunctions.add(declaration.symbol.name);
      if (declaration.symbol.name === 'main') {
        this.entry = 'main';
      }
      this.functions.push(this.lowerFunction(declaration));
    }
  }

  private lowerFunction(definition: typed.TypedFunctionDefinition): IrFunction {
    this.functionType = definition.type;
    this.validateFunctionSignature(definition.type, definition.location);
    this.locals = new Map();
    this.labels = new Map();
    this.breakTargets = [];
    this.continueTargets = [];
    this.switches = [];
    this.aggregateResultAddress = null;

    const resultType = valueType(definition.type.result);
    const returnsAggregate = isStructType(resultType);
    const abiParameters: IrParameter[] = [];
    if (returnsAggregate) {
      abiParameters.push({
        name: null,
        type: createPointerType(resultType),
        symbol: `${definition.symbol.name}_result`,
      });
    }
    for (let index = 0; index < definition.parameters.length; index += 1) {
      const parameter = definition.parameters[index];
      const declared = valueType(parameter.type);
      abiParameters.push({
        name: parameter.name,
        type: isStructType(declared)
          ? createPointerType(declared)
          : parameter.type,
        symbol: `${definition.symbol.name}_p${index}`,
      });
    }

    this.builder = new IrBuilder(
      definition.symbol.name,
      definition.type,
      abiParameters,
      definition.location,
    );

    let abiIndex = 0;
    if (returnsAggregate) {
      const incoming = this.builder.temp(createPointerType(resultType));
      this.builder.emit({
        kind: 'param',
        dest: incoming,
        index: abiIndex,
        parameterType: createPointerType(resultType),
        location: definition.location,
      });
      this.aggregateResultAddress = incoming;
      abiIndex += 1;
    }

    for (let index = 0; index < definition.parameters.length; index += 1) {
      const parameter = definition.parameters[index];
      const declared = valueType(parameter.type);
      if (isStructType(declared)) {
        const pointerType = createPointerType(declared);
        const incoming = this.builder.temp(pointerType);
        this.builder.emit({
          kind: 'param',
          dest: incoming,
          index: abiIndex,
          parameterType: pointerType,
          location: definition.location,
        });
        this.locals.set(parameter, {
          address: incoming,
          type: parameter.type,
        });
      } else {
        const incoming = this.builder.temp(parameter.type);
        this.builder.emit({
          kind: 'param',
          dest: incoming,
          index: abiIndex,
          parameterType: parameter.type,
          location: definition.location,
        });
        const address = this.allocateLocal(parameter, parameter.type);
        this.builder.emit({
          kind: 'store',
          address,
          value: incoming,
          type: parameter.type,
          volatile: hasQualifier(parameter.type, 'volatile'),
          location: definition.location,
        });
      }
      abiIndex += 1;
    }

    this.collectLabels(definition.body);
    this.lowerStatement(definition.body);
    if (!this.builder.isTerminated) {
      if (returnsAggregate) {
        if (this.aggregateResultAddress === null) {
          this.error(
            definition.location,
            'aggregate return without a hidden result pointer',
          );
        } else {
          this.zeroAddress(
            this.aggregateResultAddress,
            resultType,
            false,
            definition.location,
          );
        }
        this.builder.terminate({ kind: 'return', value: null });
      } else if (isVoidType(this.functionType.result)) {
        this.builder.terminate({ kind: 'return', value: null });
      } else {
        this.builder.terminate({
          kind: 'return',
          value: this.integerConstant(0n, this.functionType.result),
        });
      }
    }
    const fn = this.builder.finish();
    this.builder = null;
    this.functionType = null;
    this.aggregateResultAddress = null;
    return fn;
  }

  private collectLabels(statement: typed.TypedStatement): void {
    switch (statement.kind) {
      case 'labeled-statement':
        this.labels.set(statement.label, this.builder!.newBlock('label'));
        this.collectLabels(statement.statement);
        break;
      case 'compound-statement':
        for (const item of statement.items) {
          this.collectLabels(item);
        }
        break;
      case 'if-statement':
        this.collectLabels(statement.thenBranch);
        if (statement.elseBranch) {
          this.collectLabels(statement.elseBranch);
        }
        break;
      case 'switch-statement':
      case 'while-statement':
      case 'do-while-statement':
        this.collectLabels(statement.body);
        break;
      case 'for-statement':
        this.collectLabels(statement.body);
        break;
      case 'case-statement':
      case 'default-statement':
        this.collectLabels(statement.statement);
        break;
      default:
        break;
    }
  }

  private containsJumpTarget(statement: typed.TypedStatement): boolean {
    switch (statement.kind) {
      case 'labeled-statement':
      case 'case-statement':
      case 'default-statement':
        return true;
      case 'compound-statement':
        return statement.items.some(item => this.containsJumpTarget(item));
      case 'if-statement':
        return this.containsJumpTarget(statement.thenBranch)
          || (statement.elseBranch !== null
            && this.containsJumpTarget(statement.elseBranch));
      case 'switch-statement':
      case 'while-statement':
      case 'do-while-statement':
      case 'for-statement':
        return this.containsJumpTarget(statement.body);
      default:
        return false;
    }
  }

  private lowerStatement(statement: typed.TypedStatement): void {
    const builder = this.requireBuilder();
    if (builder.isTerminated) {
      if (statement.kind === 'compound-statement') {
        for (const item of statement.items) {
          this.lowerStatement(item);
        }
        return;
      }
      if (statement.kind === 'labeled-statement'
        || statement.kind === 'case-statement'
        || statement.kind === 'default-statement') {
        // The label or case block is started below.
      } else if (this.containsJumpTarget(statement)) {
        // A goto or switch dispatch can enter a label hidden inside this
        // otherwise unreachable construct. Materialize it in a dead block so
        // the target block exists and is still reachable from its jump.
        builder.startBlock(builder.newBlock('unreachable'));
      } else {
        return;
      }
    }

    switch (statement.kind) {
      case 'compound-statement':
        for (const item of statement.items) {
          this.lowerStatement(item);
        }
        break;
      case 'expression-statement':
        this.lowerExpression(statement.expression);
        break;
      case 'empty-statement':
      case 'static-assert':
        break;
      case 'declaration':
        this.lowerDeclaration(statement);
        break;
      case 'if-statement':
        this.lowerIf(statement);
        break;
      case 'switch-statement':
        this.lowerSwitch(statement);
        break;
      case 'while-statement':
        this.lowerWhile(statement);
        break;
      case 'do-while-statement':
        this.lowerDoWhile(statement);
        break;
      case 'for-statement':
        this.lowerFor(statement);
        break;
      case 'goto-statement': {
        const target = this.labels.get(statement.label);
        if (!target) {
          this.error(statement.location, `unknown label '${statement.label}'`);
          break;
        }
        this.terminateJump(target);
        break;
      }
      case 'continue-statement': {
        const target = this.continueTargets[this.continueTargets.length - 1];
        if (!target) {
          this.error(statement.location, 'continue outside a loop');
          break;
        }
        this.terminateJump(target);
        break;
      }
      case 'break-statement': {
        const target = this.breakTargets[this.breakTargets.length - 1];
        if (!target) {
          this.error(statement.location, 'break outside a loop or switch');
          break;
        }
        this.terminateJump(target);
        break;
      }
      case 'return-statement':
        this.lowerReturn(statement);
        break;
      case 'labeled-statement': {
        const target = this.labels.get(statement.label);
        if (!target) {
          this.error(statement.location, `unknown label '${statement.label}'`);
          break;
        }
        if (!builder.isTerminated && builder.currentLabel !== target) {
          this.terminateJump(target);
        }
        builder.startBlock(target);
        this.lowerStatement(statement.statement);
        break;
      }
      case 'case-statement':
        this.lowerCase(statement);
        break;
      case 'default-statement':
        this.lowerDefault(statement);
        break;
      case 'asm-statement':
        this.lowerAsm(statement);
        break;
    }
  }

  /**
   * Inline asm keeps the operand order of the source: outputs first, then
   * inputs. `%0`..`%N` address that list. The backend assigns registers and
   * writes `r` outputs back to their lvalue after the template.
   */
  private lowerAsm(statement: typed.TypedAsmStatement): void {
    const builder = this.requireBuilder();
    const outputs: IrAsmOperand[] = [];
    const inputs: IrAsmOperand[] = [];
    for (const operand of statement.outputs) {
      this.rejectUnsupportedValue(operand.expression?.type ?? VOID_TYPE, operand.location);
      const lowered = this.lowerAsmOutput(operand);
      if (lowered !== null) {
        outputs.push(lowered);
      }
    }
    for (const operand of statement.inputs) {
      this.rejectUnsupportedValue(operand.expression?.type ?? VOID_TYPE, operand.location);
      const lowered = this.lowerAsmInput(operand);
      if (lowered !== null) {
        inputs.push(lowered);
      }
    }
    builder.emit({
      kind: 'asm',
      template: statement.template,
      volatile: statement.volatile,
      outputs,
      inputs,
      clobbers: statement.clobbers,
      location: statement.location,
    });
  }

  private lowerAsmOutput(operand: typed.TypedAsmOperand): IrAsmOperand | null {
    const expression = operand.expression;
    if (expression === null) {
      this.error(operand.location, 'asm output requires an expression');
      return null;
    }
    if (isAtomicType(expression.type)) {
      this.unsupported(
        operand.location,
        'atomic operand in inline assembly',
      );
      return null;
    }
    const constraint = operand.constraint.replace(/^[=+]/, '');
    if (constraint !== 'r' && constraint !== 'm') {
      this.unsupported(operand.location, `asm output constraint '${constraint}'`);
      return null;
    }
    const lvalue = this.lowerLValue(expression);
    const valueType_ = valueType(lvalue.type);
    if (constraint === 'r' && valueType_.size !== 4 && valueType_.size !== 2
      && valueType_.size !== 1) {
      this.unsupported(
        operand.location,
        `asm ${valueType_.size ?? 0}-byte register output`,
      );
      return null;
    }
    const initialize = operand.constraint.startsWith('+');
    const value = constraint === 'm'
      ? lvalue.address
      : initialize
        ? this.loadAddress(
          lvalue.address,
          lvalue.type,
          lvalue.volatile,
          operand.location,
        )
        : this.integerConstant(0n, valueType(lvalue.type));
    return {
      role: 'output',
      constraint,
      value,
      address: lvalue.address,
      type: lvalue.type,
      initialize,
    };
  }

  private lowerAsmInput(operand: typed.TypedAsmOperand): IrAsmOperand | null {
    const expression = operand.expression;
    if (expression === null) {
      this.error(operand.location, 'asm input requires an expression');
      return null;
    }
    if (isAtomicType(expression.type)) {
      this.unsupported(
        operand.location,
        'atomic operand in inline assembly',
      );
      return null;
    }
    const constraint = operand.constraint;
    if (constraint !== 'r' && constraint !== 'm' && constraint !== 'i') {
      this.unsupported(operand.location, `asm input constraint '${constraint}'`);
      return null;
    }
    if (constraint === 'i') {
      const constant = expression.constant;
      if (constant === null || constant.kind !== 'integer') {
        this.error(operand.location, 'asm immediate input requires an integer constant');
        return null;
      }
      return {
        role: 'input',
        constraint,
        value: this.integerConstant(constant.value, expression.type),
        address: null,
        type: expression.type,
        initialize: false,
      };
    }
    if (constraint === 'm') {
      const lvalue = this.lowerLValue(expression);
      return {
        role: 'input',
        constraint,
        value: lvalue.address,
        address: lvalue.address,
        type: lvalue.type,
        initialize: false,
      };
    }
    const lowered = this.lowerExpression(expression);
    const value = valueType(expression.type);
    if (value.size !== 4 && value.size !== 2 && value.size !== 1) {
      this.unsupported(
        operand.location,
        `asm ${value.size ?? 0}-byte register input`,
      );
      return null;
    }
    return {
      role: 'input',
      constraint,
      value: lowered,
      address: null,
      type: expression.type,
      initialize: false,
    };
  }

  private lowerDeclaration(declaration: typed.TypedDeclaration): void {
    const builder = this.requireBuilder();
    const storage = declaration.specifiers.storage;
    for (const init of declaration.declarators) {
      const symbol = init.declarator.symbol;
      if (!symbol || symbol.kind !== 'variable') {
        continue;
      }
      if (storage.includes('static')) {
        const address = this.lowerStaticLocal(
          symbol,
          init.initializer,
          init.location,
        );
        this.locals.set(symbol, { address, type: symbol.type });
        continue;
      }
      if (storage.includes('extern')) {
        if (init.initializer !== null) {
          this.unsupported(
            init.location,
            'initializer on block-scope extern declaration',
          );
        }
        continue;
      }
      const address = this.allocateLocal(symbol, symbol.type);
      if (init.initializer !== null) {
        this.lowerLocalInitializer(address, symbol.type, init.initializer);
      }
    }
    void builder;
  }

  /**
   * Block-scope static storage lives in a hidden module global. The symbol is
   * emitted once, so every execution of the declaration observes the same
   * object and the initializer runs at load time, not per entry.
   */
  private lowerStaticLocal(
    symbol: typed.Symbol,
    initializer: typed.TypedInitializer | null,
    location: SourceLocation,
  ): IrValue {
    const before = this.diagnostics.length;
    this.rejectUnsupportedValue(symbol.type, location);
    if (this.diagnostics.length !== before) {
      return this.invalidLValue(location).address;
    }
    const name = `$iflow$static_${this.nextStatic}`;
    this.nextStatic += 1;
    this.symbolNames.set(symbol, name);
    const lowered = initializer === null
      ? null
      : this.lowerGlobalInitializer(initializer, symbol.type, false);
    this.globals.push({
      name,
      type: symbol.type,
      linkage: 'internal',
      initializer: lowered,
    });
    return this.symbolConstant(name, createPointerType(symbol.type));
  }

  private lowerLocalInitializer(
    address: IrValue,
    type: CType,
    initializer: typed.TypedInitializer,
  ): void {
    const target = valueType(type);
    const volatile = hasQualifier(type, 'volatile');
    if (initializer.kind === 'expression-initializer'
      && isArrayType(target)
      && this.isCharacterArray(target)
      && initializer.expression.kind === 'string-literal') {
      this.zeroAddress(address, target, volatile, initializer.location);
      this.copyStringInitializer(
        address,
        target,
        initializer.expression,
        volatile,
        initializer.location,
      );
      return;
    }
    if (isAggregateType(target)) {
      if (initializer.kind === 'list-initializer') {
        this.zeroAddress(address, target, volatile, initializer.location);
        this.lowerLocalAggregateList(address, target, initializer);
        return;
      }
      if (isStructType(target)
        && sameCType(valueType(initializer.expression.type), target)) {
        const value = this.lowerExpression(initializer.expression);
        if (value.kind !== 'aggregate') {
          this.unsupported(
            initializer.location,
            `initializer for '${formatCType(type)}'`,
          );
          return;
        }
        this.copyAggregate(
          address,
          value.address,
          target,
          volatile || value.volatile,
          initializer.location,
        );
        return;
      }
      this.unsupported(
        initializer.location,
        `initializer for '${formatCType(type)}'`,
      );
      return;
    }
    if (initializer.kind === 'list-initializer') {
      if (initializer.items.length !== 1
        || initializer.items[0].kind !== 'expression-initializer') {
        this.unsupported(
          initializer.location,
          `initializer for '${formatCType(type)}'`,
        );
        return;
      }
      this.lowerLocalInitializerAt(
        address,
        type,
        initializer.items[0],
        initializer.location,
      );
      return;
    }
    this.lowerLocalInitializerAt(address, type, initializer, initializer.location);
  }

  /**
   * Writes one initializer into an already zeroed aggregate. Nested brace
   * groups do not zero again: the root object is cleared once before the walk.
   */
  private lowerLocalInitializerAt(
    address: IrValue,
    type: CType,
    initializer: typed.TypedInitializer,
    location: SourceLocation,
  ): void {
    const target = valueType(type);
    const volatile = hasQualifier(type, 'volatile');
    if (initializer.kind === 'expression-initializer'
      && isArrayType(target)
      && this.isCharacterArray(target)
      && initializer.expression.kind === 'string-literal') {
      this.copyStringInitializer(
        address,
        target,
        initializer.expression,
        volatile,
        location,
      );
      return;
    }
    if (isAggregateType(target)) {
      if (initializer.kind === 'list-initializer') {
        this.lowerLocalAggregateList(address, target, initializer);
        return;
      }
      if (isStructType(target)
        && sameCType(valueType(initializer.expression.type), target)) {
        const value = this.lowerExpression(initializer.expression);
        if (value.kind !== 'aggregate') {
          this.unsupported(location, `initializer for '${formatCType(type)}'`);
          return;
        }
        this.copyAggregate(
          address,
          value.address,
          target,
          volatile || value.volatile,
          location,
        );
        return;
      }
      this.unsupported(location, `initializer for '${formatCType(type)}'`);
      return;
    }
    if (initializer.kind === 'list-initializer') {
      if (initializer.items.length !== 1
        || initializer.items[0].kind !== 'expression-initializer') {
        this.unsupported(location, `initializer for '${formatCType(type)}'`);
        return;
      }
      this.lowerLocalInitializerAt(
        address,
        type,
        initializer.items[0],
        location,
      );
      return;
    }
    const value = this.lowerExpression(initializer.expression);
    const converted = this.convert(
      value,
      initializer.expression.type,
      target,
      location,
    );
    this.storeAddress(address, converted, target, volatile, location);
  }

  private lowerLocalAggregateList(
    address: IrValue,
    target: CType,
    initializer: typed.TypedListInitializer,
  ): void {
    let cursor = 0;
    for (const item of initializer.items) {
      let child: InitializerTarget | null;
      if (item.designators.length > 0) {
        child = this.resolveInitializerDesignators(
          target,
          item.designators,
          item.location,
        );
        if (child === null) {
          continue;
        }
        const next = this.nextInitializerCursor(target, item.designators[0]);
        if (next !== null) {
          cursor = next;
        }
      } else {
        child = this.sequentialInitializerTarget(target, cursor, item.location);
        if (child === null) {
          this.error(item.location, 'excess elements in aggregate initializer');
          continue;
        }
        cursor += 1;
      }
      const childAddress = this.addByteOffset(
        address,
        child.offset,
        item.location,
      );
      this.lowerLocalInitializerAt(
        childAddress,
        child.type,
        item,
        item.location,
      );
    }
  }

  private sequentialInitializerTarget(
    target: CType,
    cursor: number,
    location: SourceLocation,
  ): InitializerTarget | null {
    if (isArrayType(target)) {
      if (target.length !== null && cursor >= target.length) {
        return null;
      }
      return {
        offset: cursor * this.typeSize(target.element, location),
        type: target.element,
      };
    }
    if (isStructType(target)) {
      if (cursor >= target.members.length) {
        return null;
      }
      const member = target.members[cursor];
      return { offset: member.offset, type: member.type };
    }
    return null;
  }

  private resolveInitializerDesignators(
    target: CType,
    designators: readonly typed.TypedDesignator[],
    location: SourceLocation,
  ): InitializerTarget | null {
    let type = valueType(target);
    let offset = 0;
    for (const designator of designators) {
      if (designator.kind === 'field') {
        if (!isStructType(type)) {
          this.error(designator.location, 'field designator requires an aggregate');
          return null;
        }
        offset += designator.field.offset;
        type = valueType(designator.field.type);
        continue;
      }
      if (!isArrayType(type)) {
        this.error(designator.location, 'array designator requires an array');
        return null;
      }
      const index = Number(designator.index);
      if (!Number.isSafeInteger(index) || index < 0) {
        this.error(designator.location, 'array designator is out of range');
        return null;
      }
      if (type.length !== null && index >= type.length) {
        this.error(designator.location, 'array designator exceeds the array bound');
        return null;
      }
      offset += index * this.typeSize(type.element, location);
      type = valueType(type.element);
    }
    return { offset, type };
  }

  private nextInitializerCursor(
    target: CType,
    first: typed.TypedDesignator,
  ): number | null {
    if (isArrayType(target) && first.kind === 'array') {
      const index = Number(first.index);
      return Number.isSafeInteger(index) && index >= 0 ? index + 1 : null;
    }
    if (isStructType(target) && first.kind === 'field') {
      let index = target.members.findIndex(
        member => member.name === first.field.name,
      );
      if (index < 0) {
        index = target.members.findIndex(member => (
          member.anonymous
          && first.field.offset >= member.offset
          && first.field.offset < member.offset + (member.type.size ?? 0)
        ));
      }
      return index >= 0 ? index + 1 : null;
    }
    return null;
  }

  private copyStringInitializer(
    address: IrValue,
    target: CArrayType,
    expression: typed.TypedStringLiteralExpression,
    volatile: boolean,
    location: SourceLocation,
  ): void {
    if (target.length === null) {
      this.error(location, 'string initializer target has no array bound');
      return;
    }
    const size = Math.min(target.length, expression.bytes.length + 1);
    if (size <= 0) {
      return;
    }
    const source = this.stringAddress(expression);
    this.emitMemoryCopy(address, source, size, volatile, location);
  }

  private copyAggregate(
    dest: IrValue,
    source: IrValue,
    type: CType,
    volatile: boolean,
    location: SourceLocation,
  ): void {
    const size = this.typeSize(type, location);
    if (size <= 0) {
      this.error(location, `aggregate '${formatCType(type)}' has no positive size`);
      return;
    }
    this.emitMemoryCopy(dest, source, size, volatile, location);
  }

  private zeroAddress(
    address: IrValue,
    type: CType,
    volatile: boolean,
    location: SourceLocation,
  ): void {
    const size = this.typeSize(type, location);
    if (size <= 0) {
      this.error(location, `aggregate '${formatCType(type)}' has no positive size`);
      return;
    }
    this.requireBuilder().emit({
      kind: 'memzero',
      dest: address,
      size,
      volatile,
      location,
    });
  }

  private emitMemoryCopy(
    dest: IrValue,
    source: IrValue,
    size: number,
    volatile: boolean,
    location: SourceLocation,
  ): void {
    if (size <= 0) {
      return;
    }
    this.requireBuilder().emit({
      kind: 'memcpy',
      dest,
      source,
      size,
      volatile,
      location,
    });
  }

  private lowerIf(statement: typed.TypedIfStatement): void {
    const builder = this.requireBuilder();
    const thenLabel = builder.newBlock('if.then');
    const elseLabel = builder.newBlock('if.else');
    const endLabel = builder.newBlock('if.end');
    const condition = this.lowerConditionValue(statement.condition);
    builder.terminate({
      kind: 'branch',
      condition,
      whenTrue: thenLabel,
      whenFalse: elseLabel,
    });
    builder.startBlock(thenLabel);
    this.lowerStatement(statement.thenBranch);
    if (!builder.isTerminated) {
      this.terminateJump(endLabel);
    }
    builder.startBlock(elseLabel);
    if (statement.elseBranch) {
      this.lowerStatement(statement.elseBranch);
    }
    if (!builder.isTerminated) {
      this.terminateJump(endLabel);
    }
    builder.startBlock(endLabel);
  }

  private lowerWhile(statement: typed.TypedWhileStatement): void {
    const builder = this.requireBuilder();
    const conditionLabel = builder.newBlock('while.cond');
    const bodyLabel = builder.newBlock('while.body');
    const endLabel = builder.newBlock('while.end');
    this.terminateJump(conditionLabel);
    builder.startBlock(conditionLabel);
    const condition = this.lowerConditionValue(statement.condition);
    builder.terminate({
      kind: 'branch',
      condition,
      whenTrue: bodyLabel,
      whenFalse: endLabel,
    });
    this.breakTargets.push(endLabel);
    this.continueTargets.push(conditionLabel);
    builder.startBlock(bodyLabel);
    this.lowerStatement(statement.body);
    this.breakTargets.pop();
    this.continueTargets.pop();
    if (!builder.isTerminated) {
      this.terminateJump(conditionLabel);
    }
    builder.startBlock(endLabel);
  }

  private lowerDoWhile(statement: typed.TypedDoWhileStatement): void {
    const builder = this.requireBuilder();
    const bodyLabel = builder.newBlock('do.body');
    const conditionLabel = builder.newBlock('do.cond');
    const endLabel = builder.newBlock('do.end');
    this.terminateJump(bodyLabel);
    this.breakTargets.push(endLabel);
    this.continueTargets.push(conditionLabel);
    builder.startBlock(bodyLabel);
    this.lowerStatement(statement.body);
    this.breakTargets.pop();
    this.continueTargets.pop();
    if (!builder.isTerminated) {
      this.terminateJump(conditionLabel);
    }
    builder.startBlock(conditionLabel);
    const condition = this.lowerConditionValue(statement.condition);
    builder.terminate({
      kind: 'branch',
      condition,
      whenTrue: bodyLabel,
      whenFalse: endLabel,
    });
    builder.startBlock(endLabel);
  }

  private lowerFor(statement: typed.TypedForStatement): void {
    const builder = this.requireBuilder();
    if (statement.init?.kind === 'declaration') {
      this.lowerDeclaration(statement.init);
    } else if (statement.init) {
      this.lowerExpression(statement.init);
    }
    const conditionLabel = builder.newBlock('for.cond');
    const bodyLabel = builder.newBlock('for.body');
    const postLabel = builder.newBlock('for.post');
    const endLabel = builder.newBlock('for.end');
    this.terminateJump(conditionLabel);
    builder.startBlock(conditionLabel);
    if (statement.condition) {
      const condition = this.lowerConditionValue(statement.condition);
      builder.terminate({
        kind: 'branch',
        condition,
        whenTrue: bodyLabel,
        whenFalse: endLabel,
      });
    } else {
      this.terminateJump(bodyLabel);
    }
    this.breakTargets.push(endLabel);
    this.continueTargets.push(postLabel);
    builder.startBlock(bodyLabel);
    this.lowerStatement(statement.body);
    this.breakTargets.pop();
    this.continueTargets.pop();
    if (!builder.isTerminated) {
      this.terminateJump(postLabel);
    }
    builder.startBlock(postLabel);
    if (statement.post) {
      this.lowerExpression(statement.post);
    }
    this.terminateJump(conditionLabel);
    builder.startBlock(endLabel);
  }

  private lowerSwitch(statement: typed.TypedSwitchStatement): void {
    const builder = this.requireBuilder();
    const endLabel = builder.newBlock('switch.end');
    const cases = new Map<typed.TypedCaseStatement, string>();
    const defaults: typed.TypedDefaultStatement[] = [];
    this.collectCases(statement.body, cases, defaults);
    const defaultBlock = defaults.length === 0
      ? null
      : builder.newBlock('switch.default');
    for (const label of cases.values()) {
      builder.ensureBlock(label);
    }
    if (defaultBlock) {
      builder.ensureBlock(defaultBlock);
    }
    const loweredExpression = this.lowerExpression(statement.expression);
    const switchType = valueType(statement.expression.type);
    const supported = this.ensureScalar(
      switchType,
      statement.expression.location,
    );
    const comparisonType = supported ? switchType : INT_TYPE;
    const expression = supported
      ? loweredExpression
      : this.integerConstant(0n, comparisonType);
    const entries = [...cases.entries()];
    for (let index = 0; index < entries.length; index += 1) {
      const [caseStatement, target] = entries[index];
      const next = builder.newBlock('switch.test');
      const value = this.integerConstant(
        caseStatement.value,
        comparisonType,
      );
      const comparison = this.emitCompare(
        '==',
        expression,
        value,
        comparisonType,
        statement.expression.location,
      );
      builder.terminate({
        kind: 'branch',
        condition: comparison,
        whenTrue: target,
        whenFalse: next,
      });
      builder.startBlock(next);
    }
    this.terminateJump(defaultBlock ?? endLabel);

    const bodyLabel = builder.newBlock('switch.body');
    builder.startBlock(bodyLabel);
    this.terminateJump(endLabel);
    const context: SwitchContext = {
      cases,
      defaultBlock,
      breakTarget: endLabel,
    };
    this.switches.push(context);
    this.breakTargets.push(endLabel);
    this.lowerStatement(statement.body);
    this.breakTargets.pop();
    this.switches.pop();
    if (!builder.isTerminated) {
      this.terminateJump(endLabel);
    }
    builder.startBlock(endLabel);
  }

  private collectCases(
    statement: typed.TypedStatement,
    cases: Map<typed.TypedCaseStatement, string>,
    defaults: typed.TypedDefaultStatement[],
  ): void {
    const builder = this.requireBuilder();
    switch (statement.kind) {
      case 'case-statement':
        cases.set(statement, builder.newBlock('switch.case'));
        this.collectCases(statement.statement, cases, defaults);
        break;
      case 'default-statement':
        defaults.push(statement);
        this.collectCases(statement.statement, cases, defaults);
        break;
      case 'compound-statement':
        for (const item of statement.items) {
          this.collectCases(item, cases, defaults);
        }
        break;
      case 'if-statement':
        this.collectCases(statement.thenBranch, cases, defaults);
        if (statement.elseBranch) {
          this.collectCases(statement.elseBranch, cases, defaults);
        }
        break;
      case 'while-statement':
      case 'do-while-statement':
      case 'for-statement':
        this.collectCases(statement.body, cases, defaults);
        break;
      case 'labeled-statement':
        this.collectCases(statement.statement, cases, defaults);
        break;
      case 'switch-statement':
        break;
      default:
        break;
    }
  }

  private lowerCase(statement: typed.TypedCaseStatement): void {
    const context = this.switches[this.switches.length - 1];
    const target = context?.cases.get(statement);
    if (!context || !target) {
      this.error(statement.location, 'case outside its switch');
      return;
    }
    const builder = this.requireBuilder();
    if (!builder.isTerminated && builder.currentLabel !== target) {
      this.terminateJump(target);
    }
    builder.startBlock(target);
    this.lowerStatement(statement.statement);
  }

  private lowerDefault(statement: typed.TypedDefaultStatement): void {
    const context = this.switches[this.switches.length - 1];
    const target = context?.defaultBlock;
    if (!context || !target) {
      this.error(statement.location, 'default outside its switch');
      return;
    }
    const builder = this.requireBuilder();
    if (!builder.isTerminated && builder.currentLabel !== target) {
      this.terminateJump(target);
    }
    builder.startBlock(target);
    this.lowerStatement(statement.statement);
  }

  private lowerReturn(statement: typed.TypedReturnStatement): void {
    const builder = this.requireBuilder();
    const functionType = this.functionType;
    if (!functionType) {
      this.error(statement.location, 'return outside a function');
      return;
    }
    if (statement.expression === null) {
      if (!isVoidType(functionType.result)) {
        this.error(statement.location, 'non-void function must return a value');
      }
      builder.terminate({ kind: 'return', value: null });
      return;
    }
    const resultType = valueType(functionType.result);
    if (isStructType(resultType)) {
      const value = this.lowerExpression(statement.expression);
      if (value.kind !== 'aggregate') {
        this.unsupported(
          statement.location,
          `aggregate return value of '${formatCType(resultType)}'`,
        );
        builder.terminate({ kind: 'return', value: null });
        return;
      }
      if (this.aggregateResultAddress === null) {
        this.error(
          statement.location,
          'aggregate return without a hidden result pointer',
        );
      } else {
        this.copyAggregate(
          this.aggregateResultAddress,
          value.address,
          resultType,
          value.volatile,
          statement.location,
        );
      }
      builder.terminate({ kind: 'return', value: null });
      return;
    }
    const value = this.lowerExpression(statement.expression);
    const converted = this.convert(
      value,
      statement.expression.type,
      functionType.result,
      statement.location,
    );
    builder.terminate({ kind: 'return', value: converted });
  }

  private lowerExpression(expression: typed.TypedExpression): IrValue {
    const builder = this.requireBuilder();
    switch (expression.kind) {
      case 'identifier':
        if (expression.symbol.kind === 'enum-constant') {
          return this.integerConstant(expression.symbol.value ?? 0n, expression.type);
        }
        if (expression.symbol.kind === 'function') {
          return this.symbolConstant(
            expression.symbol.name,
            this.decay(expression.type, expression.location),
          );
        }
        return this.loadLValue(expression);
      case 'number-literal':
        if (typeof expression.value === 'bigint') {
          return this.integerConstant(expression.value, expression.type);
        }
        return {
          kind: 'floating',
          value: expression.value,
          type: expression.type,
        };
      case 'string-literal':
        return this.stringAddress(expression);
      case 'character-literal':
        return this.integerConstant(BigInt(expression.value), expression.type);
      case 'unary':
        return this.lowerUnary(expression);
      case 'postfix':
        return this.lowerPostfix(expression);
      case 'binary':
        return this.lowerBinary(expression);
      case 'assignment':
        return this.lowerAssignment(expression);
      case 'conditional':
        return this.lowerConditional(expression);
      case 'call':
        return this.lowerCall(expression);
      case 'builtin-call':
        return this.lowerAtomicBuiltin(expression);
      case 'member':
      case 'subscript':
        return this.loadLValue(expression);
      case 'cast': {
        const value = this.lowerExpression(expression.expression);
        if (isVoidType(expression.targetType)) {
          return this.voidValue();
        }
        return this.convert(
          value,
          expression.expression.type,
          expression.targetType,
          expression.location,
        );
      }
      case 'sizeof':
        return this.integerConstant(BigInt(expression.value), expression.type);
      case 'alignof':
        return this.integerConstant(BigInt(expression.value), expression.type);
      case 'compound-literal':
        return this.loadLValue(expression);
      case 'comma':
        this.lowerExpression(expression.left);
        return this.lowerExpression(expression.right);
      case 'invalid':
        return this.voidValue();
    }
    void builder;
  }

  private lowerUnary(expression: typed.TypedUnaryExpression): IrValue {
    if (expression.operator === '++' || expression.operator === '--') {
      return this.lowerIncrement(
        expression.operator,
        expression.operand,
        expression.location,
        false,
      );
    }
    if (expression.operator === '&') {
      if (expression.operand.kind === 'identifier'
        && expression.operand.symbol.kind === 'function') {
        return this.symbolConstant(
          expression.operand.symbol.name,
          expression.type,
        );
      }
      return this.lowerLValue(expression.operand).address;
    }
    if (expression.operator === '*') {
      return this.loadLValue(expression);
    }
    const builder = this.requireBuilder();
    const operand = this.lowerExpression(expression.operand);
    if (expression.operator === '+') {
      return operand;
    }
    if (expression.operator === '!') {
      const supported = this.ensureScalar(
        expression.operand.type,
        expression.location,
      );
      const condition = supported
        ? this.toBoolean(operand, expression.operand.type, expression.location)
        : this.integerConstant(0n, INT_TYPE);
      const dest = builder.temp(expression.type);
      const comparison = this.emitCompare(
        '==',
        condition,
        this.integerConstant(0n, INT_TYPE),
        INT_TYPE,
        expression.location,
      );
      builder.emit({
        kind: 'copy',
        dest,
        source: comparison,
        location: expression.location,
      });
      return dest;
    }
    if (expression.operator === '-' || expression.operator === '~') {
      this.ensureScalar(expression.type, expression.location);
      const dest = builder.temp(expression.type);
      builder.emit({
        kind: 'unary',
        operator: expression.operator,
        dest,
        operand,
        type: expression.type,
        location: expression.location,
      });
      return dest;
    }
    this.unsupported(expression.location, `unary operator '${expression.operator}'`);
    return this.voidValue();
  }

  private lowerPostfix(expression: typed.TypedPostfixExpression): IrValue {
    return this.lowerIncrement(
      expression.operator,
      expression.operand,
      expression.location,
      true,
    );
  }

  private lowerIncrement(
    operator: '++' | '--',
    operandExpression: typed.TypedExpression,
    location: SourceLocation,
    postfix: boolean,
  ): IrValue {
    const builder = this.requireBuilder();
    const lvalue = this.lowerLValue(operandExpression);
    if (isAtomicType(lvalue.type)) {
      return this.lowerAtomicIncrement(
        operator,
        lvalue,
        location,
        postfix,
      );
    }
    const targetType = valueType(lvalue.type);
    const current = this.loadAddress(
      lvalue.address,
      lvalue.type,
      lvalue.volatile,
      location,
    );
    let operationType: CType;
    let convertedCurrent = current;
    let convertedDelta: IrValue;
    if (isPointerType(targetType)) {
      const size = this.typeSize(targetType.target, location);
      operationType = targetType;
      convertedDelta = this.scaleIndex(
        this.integerConstant(1n, INT_TYPE),
        size,
        location,
      );
    } else {
      operationType = usualArithmeticType(targetType, INT_TYPE);
      if (!this.ensureScalar(operationType, location)) {
        return current;
      }
      convertedCurrent = this.convert(
        current,
        targetType,
        operationType,
        location,
      );
      convertedDelta = this.convert(
        this.integerConstant(1n, INT_TYPE),
        INT_TYPE,
        operationType,
        location,
      );
    }
    const result = builder.temp(operationType);
    builder.emit({
      kind: 'binary',
      operator: operator === '++' ? '+' : '-',
      dest: result,
      left: convertedCurrent,
      right: convertedDelta,
      operandType: operationType,
      type: operationType,
      location,
    });
    const convertedResult = this.convert(
      result,
      operationType,
      targetType,
      location,
    );
    this.storeAddress(
      lvalue.address,
      convertedResult,
      targetType,
      lvalue.volatile,
      location,
    );
    return postfix ? current : convertedResult;
  }

  private lowerAtomicIncrement(
    operator: '++' | '--',
    lvalue: {
      readonly address: IrValue;
      readonly type: CType;
      readonly volatile: boolean;
    },
    location: SourceLocation,
    postfix: boolean,
  ): IrValue {
    if (!this.requireSupportedAtomic(lvalue.type, location)) {
      return this.voidValue();
    }
    const targetType = valueType(lvalue.type);
    let operationType: CType;
    let delta: IrValue;
    if (isPointerType(targetType)) {
      operationType = targetType;
      delta = this.scaleIndex(
        this.integerConstant(1n, INT_TYPE),
        this.typeSize(targetType.target, location),
        location,
      );
    } else {
      operationType = usualArithmeticType(targetType, INT_TYPE);
      if (!this.ensureScalar(operationType, location)) {
        return this.voidValue();
      }
      const operationSize = valueType(operationType).size;
      if (operationSize !== 4
        && !(operationSize === 8 && targetType.size === 8)) {
        this.unsupported(
          location,
          `atomic operation on '${formatCType(operationType)}'`,
        );
        return this.voidValue();
      }
      delta = this.convert(
        this.integerConstant(1n, INT_TYPE),
        INT_TYPE,
        operationType,
        location,
      );
    }
    const builder = this.requireBuilder();
    const dest = builder.temp(targetType);
    builder.emit({
      kind: 'atomic-rmw',
      operator: operator === '++' ? '+' : '-',
      dest,
      address: lvalue.address,
      operand: delta,
      type: targetType,
      operandType: operationType,
      location,
    });
    if (!postfix) {
      return dest;
    }
    const previous = builder.temp(targetType);
    builder.emit({
      kind: 'binary',
      operator: operator === '++' ? '-' : '+',
      dest: previous,
      left: dest,
      right: delta,
      operandType: isPointerType(targetType) ? UNSIGNED_LONG_TYPE : operationType,
      type: targetType,
      location,
    });
    return previous;
  }

  private lowerBinary(expression: typed.TypedBinaryExpression): IrValue {
    if (expression.operator === '&&' || expression.operator === '||') {
      return this.lowerLogical(expression);
    }
    const leftType = this.decay(
      valueType(expression.left.type),
      expression.location,
    );
    const rightType = this.decay(
      valueType(expression.right.type),
      expression.location,
    );
    if (expression.operator === '+' || expression.operator === '-') {
      if (isPointerType(leftType) && isIntegerType(rightType)) {
        return this.lowerPointerArithmetic(expression, leftType, rightType);
      }
      if (expression.operator === '+' && isIntegerType(leftType)
        && isPointerType(rightType)) {
        return this.lowerPointerArithmetic(expression, rightType, leftType);
      }
      if (expression.operator === '-' && isPointerType(leftType)
        && isPointerType(rightType)) {
        return this.lowerPointerDifference(expression, leftType, rightType);
      }
    }
    if (this.isComparison(expression.operator)) {
      return this.lowerComparison(expression);
    }
    return this.lowerArithmetic(expression);
  }

  private lowerLogical(expression: typed.TypedBinaryExpression): IrValue {
    const builder = this.requireBuilder();
    const address = this.allocateMemory(INT_TYPE, expression.location);
    const initial = expression.operator === '&&' ? 0n : 1n;
    this.storeAddress(
      address,
      this.integerConstant(initial, INT_TYPE),
      INT_TYPE,
      false,
      expression.location,
    );
    const left = this.lowerConditionValue(expression.left);
    const rightLabel = builder.newBlock('logical.right');
    const endLabel = builder.newBlock('logical.end');
    if (expression.operator === '&&') {
      builder.terminate({
        kind: 'branch',
        condition: left,
        whenTrue: rightLabel,
        whenFalse: endLabel,
      });
    } else {
      builder.terminate({
        kind: 'branch',
        condition: left,
        whenTrue: endLabel,
        whenFalse: rightLabel,
      });
    }
    builder.startBlock(rightLabel);
    const right = this.lowerConditionBool(expression.right);
    this.storeAddress(address, right, INT_TYPE, false, expression.location);
    if (!builder.isTerminated) {
      this.terminateJump(endLabel);
    }
    builder.startBlock(endLabel);
    return this.loadAddress(address, INT_TYPE, false, expression.location);
  }

  private lowerConditional(expression: typed.TypedConditionalExpression): IrValue {
    const builder = this.requireBuilder();
    const resultType = valueType(expression.type);
    if (isStructType(resultType)) {
      return this.lowerAggregateConditional(expression, resultType);
    }
    const address = isVoidType(resultType)
      ? null
      : this.allocateMemory(resultType, expression.location);
    const thenLabel = builder.newBlock('cond.then');
    const elseLabel = builder.newBlock('cond.else');
    const endLabel = builder.newBlock('cond.end');
    const condition = this.lowerConditionValue(expression.condition);
    builder.terminate({
      kind: 'branch',
      condition,
      whenTrue: thenLabel,
      whenFalse: elseLabel,
    });
    builder.startBlock(thenLabel);
    const whenTrue = this.lowerExpression(expression.whenTrue);
    if (address) {
      const converted = this.convert(
        whenTrue,
        expression.whenTrue.type,
        resultType,
        expression.location,
      );
      this.storeAddress(address, converted, resultType, false, expression.location);
    }
    if (!builder.isTerminated) {
      this.terminateJump(endLabel);
    }
    builder.startBlock(elseLabel);
    const whenFalse = this.lowerExpression(expression.whenFalse);
    if (address) {
      const converted = this.convert(
        whenFalse,
        expression.whenFalse.type,
        resultType,
        expression.location,
      );
      this.storeAddress(address, converted, resultType, false, expression.location);
    }
    if (!builder.isTerminated) {
      this.terminateJump(endLabel);
    }
    builder.startBlock(endLabel);
    return address
      ? this.loadAddress(address, resultType, false, expression.location)
      : this.voidValue();
  }

  private lowerAggregateConditional(
    expression: typed.TypedConditionalExpression,
    resultType: CType,
  ): IrAggregateValue {
    const builder = this.requireBuilder();
    const address = this.allocateMemory(resultType, expression.location);
    const thenLabel = builder.newBlock('cond.agg.then');
    const elseLabel = builder.newBlock('cond.agg.else');
    const endLabel = builder.newBlock('cond.agg.end');
    const condition = this.lowerConditionValue(expression.condition);
    builder.terminate({
      kind: 'branch',
      condition,
      whenTrue: thenLabel,
      whenFalse: elseLabel,
    });
    builder.startBlock(thenLabel);
    this.copyAggregateExpression(
      address,
      resultType,
      expression.whenTrue,
      expression.location,
    );
    if (!builder.isTerminated) {
      this.terminateJump(endLabel);
    }
    builder.startBlock(elseLabel);
    this.copyAggregateExpression(
      address,
      resultType,
      expression.whenFalse,
      expression.location,
    );
    if (!builder.isTerminated) {
      this.terminateJump(endLabel);
    }
    builder.startBlock(endLabel);
    return {
      kind: 'aggregate',
      address,
      type: resultType,
      volatile: false,
    };
  }

  private copyAggregateExpression(
    dest: IrValue,
    type: CType,
    expression: typed.TypedExpression,
    location: SourceLocation,
  ): void {
    const value = this.lowerExpression(expression);
    if (value.kind !== 'aggregate') {
      this.unsupported(location, `aggregate value of '${formatCType(type)}'`);
      return;
    }
    this.copyAggregate(
      dest,
      value.address,
      type,
      value.volatile,
      location,
    );
  }

  private lowerArithmetic(expression: typed.TypedBinaryExpression): IrValue {
    const builder = this.requireBuilder();
    const leftType = valueType(expression.left.type);
    const rightType = valueType(expression.right.type);
    const operationType = expression.operator === '<<' || expression.operator === '>>'
      ? valueType(expression.type)
      : usualArithmeticType(leftType, rightType);
    this.ensureScalar(operationType, expression.location);
    const left = this.convert(
      this.lowerExpression(expression.left),
      expression.left.type,
      operationType,
      expression.location,
    );
    const right = this.convert(
      this.lowerExpression(expression.right),
      expression.right.type,
      operationType,
      expression.location,
    );
    const dest = builder.temp(valueType(expression.type));
    builder.emit({
      kind: 'binary',
      operator: expression.operator as
        | '+' | '-' | '*' | '/' | '%' | '&' | '|' | '^' | '<<' | '>>',
      dest,
      left,
      right,
      operandType: operationType,
      type: valueType(expression.type),
      location: expression.location,
    });
    return dest;
  }

  private lowerComparison(expression: typed.TypedBinaryExpression): IrValue {
    const leftType = valueType(expression.left.type);
    const rightType = valueType(expression.right.type);
    let operandType: CType;
    if (isPointerType(leftType) && isPointerType(rightType)) {
      operandType = leftType;
    } else if (isPointerType(leftType) && this.isNullConstant(expression.right)) {
      operandType = leftType;
    } else if (isPointerType(rightType) && this.isNullConstant(expression.left)) {
      operandType = rightType;
    } else {
      operandType = usualArithmeticType(leftType, rightType);
    }
    this.ensureScalar(operandType, expression.location);
    const left = this.convert(
      this.lowerExpression(expression.left),
      expression.left.type,
      operandType,
      expression.location,
    );
    const right = this.convert(
      this.lowerExpression(expression.right),
      expression.right.type,
      operandType,
      expression.location,
    );
    return this.emitCompare(
      expression.operator as '==' | '!=' | '<' | '>' | '<=' | '>=',
      left,
      right,
      operandType,
      expression.location,
    );
  }

  private emitCompare(
    operator: '==' | '!=' | '<' | '>' | '<=' | '>=',
    left: IrValue,
    right: IrValue,
    operandType: CType,
    location: SourceLocation,
  ): IrRegister {
    const builder = this.requireBuilder();
    const dest = builder.temp(INT_TYPE);
    const signed = isIntegerType(operandType)
      ? operandType.signed
      : false;
    builder.emit({
      kind: 'compare',
      operator,
      dest,
      left,
      right,
      operandType,
      signed,
      location,
    });
    return dest;
  }

  private lowerPointerArithmetic(
    expression: typed.TypedBinaryExpression,
    pointerType: CType,
    integerType: CType,
  ): IrValue {
    const builder = this.requireBuilder();
    if (!isPointerType(pointerType)) {
      return this.voidValue();
    }
    const size = this.typeSize(pointerType.target, expression.location);
    const pointer = isPointerType(valueType(expression.left.type))
      ? this.lowerExpression(expression.left)
      : this.lowerExpression(expression.right);
    const index = isPointerType(valueType(expression.left.type))
      ? this.lowerExpression(expression.right)
      : this.lowerExpression(expression.left);
    const scaled = this.scaleIndex(index, size, expression.location);
    const dest = builder.temp(pointerType);
    builder.emit({
      kind: 'binary',
      operator: expression.operator as '+' | '-',
      dest,
      left: pointer,
      right: scaled,
      operandType: UNSIGNED_LONG_TYPE,
      type: pointerType,
      location: expression.location,
    });
    return dest;
  }

  private lowerPointerDifference(
    expression: typed.TypedBinaryExpression,
    leftType: CType,
    _rightType: CType,
  ): IrValue {
    const builder = this.requireBuilder();
    if (!isPointerType(leftType)) {
      return this.voidValue();
    }
    const size = this.typeSize(leftType.target, expression.location);
    const left = this.lowerExpression(expression.left);
    const right = this.lowerExpression(expression.right);
    const difference = builder.temp(LONG_TYPE);
    builder.emit({
      kind: 'binary',
      operator: '-',
      dest: difference,
      left,
      right,
      operandType: leftType,
      type: LONG_TYPE,
      location: expression.location,
    });
    if (size === 1) {
      return difference;
    }
    const divisor = this.integerConstant(BigInt(size), LONG_TYPE);
    const result = builder.temp(LONG_TYPE);
    builder.emit({
      kind: 'binary',
      operator: '/',
      dest: result,
      left: difference,
      right: divisor,
      operandType: LONG_TYPE,
      type: LONG_TYPE,
      location: expression.location,
    });
    return result;
  }

  private scaleIndex(
    index: IrValue,
    size: number,
    location: SourceLocation,
  ): IrValue {
    if (size === 1) {
      return index;
    }
    const builder = this.requireBuilder();
    const converted = this.convert(index, index.type, UNSIGNED_LONG_TYPE, location);
    const factor = this.integerConstant(BigInt(size), UNSIGNED_LONG_TYPE);
    const dest = builder.temp(UNSIGNED_LONG_TYPE);
    builder.emit({
      kind: 'binary',
      operator: '*',
      dest,
      left: converted,
      right: factor,
      operandType: UNSIGNED_LONG_TYPE,
      type: UNSIGNED_LONG_TYPE,
      location,
    });
    return dest;
  }

  private lowerAssignment(expression: typed.TypedAssignmentExpression): IrValue {
    const builder = this.requireBuilder();
    const lvalue = this.lowerLValue(expression.left);
    const targetType = valueType(lvalue.type);
    if (expression.operator === '=' && isStructType(targetType)) {
      const value = this.lowerExpression(expression.right);
      if (value.kind !== 'aggregate') {
        this.unsupported(
          expression.location,
          `aggregate assignment to '${formatCType(targetType)}'`,
        );
        return this.voidValue();
      }
      this.copyAggregate(
        lvalue.address,
        value.address,
        targetType,
        lvalue.volatile || value.volatile,
        expression.location,
      );
      return {
        kind: 'aggregate',
        address: lvalue.address,
        type: targetType,
        volatile: lvalue.volatile,
      };
    }
    if (expression.operator === '=') {
      const value = this.lowerExpression(expression.right);
      const converted = this.convert(
        value,
        expression.right.type,
        targetType,
        expression.location,
      );
      this.storeAddress(lvalue.address, converted, lvalue.type, lvalue.volatile,
        expression.location);
      return converted;
    }
    if (isAtomicType(lvalue.type)) {
      return this.lowerAtomicCompoundAssignment(expression, lvalue);
    }
    const operator = expression.operator.slice(0, -1) as
      | '+' | '-' | '*' | '/' | '%' | '&' | '|' | '^' | '<<' | '>>';
    const current = this.loadAddress(
      lvalue.address,
      targetType,
      lvalue.volatile,
      expression.location,
    );
    const right = this.lowerExpression(expression.right);
    const rightType = valueType(expression.right.type);
    let operationType: CType;
    let convertedRight: IrValue;
    let convertedCurrent = current;
    if (isPointerType(targetType)
      && isIntegerType(rightType)
      && (operator === '+' || operator === '-')) {
      const elementSize = this.typeSize(targetType.target, expression.location);
      operationType = targetType;
      convertedRight = this.scaleIndex(
        right,
        elementSize,
        expression.location,
      );
    } else {
      operationType = operator === '<<' || operator === '>>'
        ? promoteInteger(targetType)
        : usualArithmeticType(targetType, rightType);
      if (!this.ensureScalar(operationType, expression.location)) {
        return current;
      }
      convertedRight = this.convert(
        right,
        expression.right.type,
        operationType,
        expression.location,
      );
      convertedCurrent = this.convert(
        current,
        targetType,
        operationType,
        expression.location,
      );
    }
    const result = builder.temp(operationType);
    builder.emit({
      kind: 'binary',
      operator,
      dest: result,
      left: convertedCurrent,
      right: convertedRight,
      operandType: operationType,
      type: operationType,
      location: expression.location,
    });
    const convertedResult = this.convert(
      result,
      operationType,
      targetType,
      expression.location,
    );
    this.storeAddress(lvalue.address, convertedResult, targetType,
      lvalue.volatile, expression.location);
    return convertedResult;
  }

  private lowerAtomicCompoundAssignment(
    expression: typed.TypedAssignmentExpression,
    lvalue: {
      readonly address: IrValue;
      readonly type: CType;
      readonly volatile: boolean;
    },
  ): IrValue {
    const location = expression.location;
    if (!this.requireSupportedAtomic(lvalue.type, location)) {
      return this.voidValue();
    }
    const targetType = valueType(lvalue.type);
    const operator = expression.operator.slice(0, -1) as
      | '+' | '-' | '*' | '/' | '%' | '&' | '|' | '^' | '<<' | '>>';
    const right = this.lowerExpression(expression.right);
    const rightType = valueType(expression.right.type);
    let operationType: CType;
    let operand: IrValue;
    if (isPointerType(targetType)
      && isIntegerType(rightType)
      && (operator === '+' || operator === '-')) {
      operationType = targetType;
      operand = this.scaleIndex(
        right,
        this.typeSize(targetType.target, location),
        location,
      );
    } else {
      if (!isIntegerType(targetType) && !isEnumType(targetType)) {
        this.unsupported(
          location,
          `atomic compound assignment on '${formatCType(targetType)}'`,
        );
        return this.voidValue();
      }
      if (operator === '<<' || operator === '>>') {
        operationType = promoteInteger(targetType);
        operand = this.convert(
          right,
          expression.right.type,
          operationType,
          location,
        );
      } else {
        operationType = usualArithmeticType(targetType, rightType);
        if (!this.ensureScalar(operationType, location)) {
          return this.voidValue();
        }
        const operationSize = valueType(operationType).size;
        if (operationSize !== 4
          && !(operationSize === 8 && targetType.size === 8)) {
          this.unsupported(
            location,
            `atomic operation on '${formatCType(operationType)}'`,
          );
          return this.voidValue();
        }
        operand = this.convert(
          right,
          expression.right.type,
          operationType,
          location,
        );
      }
    }
    const builder = this.requireBuilder();
    const dest = builder.temp(targetType);
    builder.emit({
      kind: 'atomic-rmw',
      operator,
      dest,
      address: lvalue.address,
      operand,
      type: targetType,
      operandType: operationType,
      location,
    });
    return dest;
  }

  private lowerAtomicBuiltin(
    expression: typed.TypedBuiltinCallExpression,
  ): IrValue {
    const builtin = findAtomicBuiltin(expression.builtin);
    if (builtin === undefined) {
      this.error(expression.location, `unknown compiler builtin '${expression.builtin}'`);
      return this.voidValue();
    }
    if (expression.arguments.length !== builtin.arity) {
      this.error(
        expression.location,
        `${builtin.identifier} expects ${builtin.arity} argument(s)`,
      );
      return this.voidValue();
    }
    const builder = this.requireBuilder();
    if (builtin.operation === 'fence') {
      this.lowerExpression(expression.arguments[0]);
      builder.emit({
        kind: 'asm',
        template: 'FENCE',
        volatile: true,
        outputs: [],
        inputs: [],
        clobbers: [],
        location: expression.location,
      });
      return this.voidValue();
    }
    const argumentTypes = expression.arguments.map(argument => argument.type);
    const pointerType = valueType(argumentTypes[0]);
    if (!isPointerType(pointerType) || !isAtomicType(pointerType.target)) {
      this.error(
        expression.location,
        `${builtin.identifier} requires a pointer to an atomic object`,
      );
      return this.voidValue();
    }
    const objectType = pointerType.target;
    if (!this.requireSupportedAtomic(objectType, expression.location)) {
      return this.voidValue();
    }
    const targetType = valueType(objectType);
    const discardOrders = (first: number): void => {
      if (!builtin.explicitOrder) {
        return;
      }
      for (let index = first; index < expression.arguments.length; index += 1) {
        this.lowerExpression(expression.arguments[index]);
      }
    };
    const address = this.lowerExpression(expression.arguments[0]);
    switch (builtin.operation) {
      case 'load': {
        discardOrders(1);
        const dest = builder.temp(targetType);
        builder.emit({
          kind: 'atomic-load',
          dest,
          address,
          type: targetType,
          location: expression.location,
        });
        return dest;
      }
      case 'is-lock-free': {
        const dest = builder.temp(BOOL_TYPE);
        builder.emit({
          kind: 'copy',
          dest,
          source: this.integerConstant(1n, BOOL_TYPE),
          location: expression.location,
        });
        return dest;
      }
      case 'store': {
        const raw = this.lowerExpression(expression.arguments[1]);
        const value = this.convert(
          raw,
          argumentTypes[1],
          targetType,
          expression.location,
        );
        discardOrders(2);
        builder.emit({
          kind: 'atomic-store',
          address,
          value,
          type: targetType,
          location: expression.location,
        });
        return this.voidValue();
      }
      case 'exchange': {
        const raw = this.lowerExpression(expression.arguments[1]);
        const value = this.convert(
          raw,
          argumentTypes[1],
          targetType,
          expression.location,
        );
        discardOrders(2);
        const dest = builder.temp(targetType);
        builder.emit({
          kind: 'atomic-exchange',
          dest,
          address,
          value,
          type: targetType,
          location: expression.location,
        });
        return dest;
      }
      case 'compare-exchange': {
        const expected = this.lowerExpression(expression.arguments[1]);
        const raw = this.lowerExpression(expression.arguments[2]);
        const desired = this.convert(
          raw,
          argumentTypes[2],
          targetType,
          expression.location,
        );
        discardOrders(3);
        const dest = builder.temp(BOOL_TYPE);
        builder.emit({
          kind: 'atomic-compare-exchange',
          dest,
          address,
          expected,
          desired,
          type: targetType,
          location: expression.location,
        });
        return dest;
      }
      case 'fetch-add':
      case 'fetch-sub':
      case 'fetch-and':
      case 'fetch-or':
      case 'fetch-xor': {
        const operator = builtin.operation === 'fetch-add' ? '+'
          : builtin.operation === 'fetch-sub' ? '-'
            : builtin.operation === 'fetch-and' ? '&'
              : builtin.operation === 'fetch-or' ? '|' : '^';
        const raw = this.lowerExpression(expression.arguments[1]);
        let operationType: CType;
        let operand: IrValue;
        if (isPointerType(targetType)) {
          if (operator !== '+' && operator !== '-') {
            this.unsupported(
              expression.location,
              `${builtin.identifier} on '${formatCType(targetType)}'`,
            );
            return this.voidValue();
          }
          operationType = targetType;
          operand = this.scaleIndex(
            raw,
            this.typeSize(targetType.target, expression.location),
            expression.location,
          );
        } else {
          if (!isIntegerType(targetType) && !isEnumType(targetType)) {
            this.unsupported(
              expression.location,
              `${builtin.identifier} on '${formatCType(targetType)}'`,
            );
            return this.voidValue();
          }
          operationType = usualArithmeticType(targetType, argumentTypes[1]);
          if (!this.ensureScalar(operationType, expression.location)) {
            return this.voidValue();
          }
          const operationSize = valueType(operationType).size;
          if (operationSize !== 4
            && !(operationSize === 8 && targetType.size === 8)) {
            this.unsupported(
              expression.location,
              `atomic operation on '${formatCType(operationType)}'`,
            );
            return this.voidValue();
          }
          operand = this.convert(
            raw,
            argumentTypes[1],
            operationType,
            expression.location,
          );
        }
        discardOrders(2);
        const dest = builder.temp(targetType);
        builder.emit({
          kind: 'atomic-rmw',
          operator,
          dest,
          address,
          operand,
          type: targetType,
          operandType: operationType,
          returnPrevious: true,
          location: expression.location,
        });
        return dest;
      }
    }
    return this.voidValue();
  }

  private lowerCall(expression: typed.TypedCallExpression): IrValue {
    const builder = this.requireBuilder();
    if (!this.validateFunctionSignature(
      expression.functionType,
      expression.location,
    )) {
      return this.voidValue();
    }
    if (expression.arguments.length !== expression.functionType.parameters.length) {
      this.error(expression.location, 'argument count does not match prototype');
      return this.voidValue();
    }
    const callee = this.lowerExpression(expression.callee);
    const resultType = valueType(expression.type);
    const returnsAggregate = isStructType(resultType);
    const resultAddress = returnsAggregate
      ? this.allocateMemory(resultType, expression.location)
      : null;
    const args: IrValue[] = [];
    if (resultAddress !== null) {
      args.push(resultAddress);
    }
    for (let index = 0; index < expression.arguments.length; index += 1) {
      const argument = expression.arguments[index];
      const parameter = expression.functionType.parameters[index];
      const parameterType = valueType(parameter.type);
      const value = this.lowerExpression(argument);
      if (isStructType(parameterType)) {
        if (value.kind !== 'aggregate') {
          this.unsupported(
            argument.location,
            `aggregate argument of '${formatCType(parameterType)}'`,
          );
          args.push(this.integerConstant(
            0n,
            createPointerType(parameterType),
          ));
        } else {
          const copy = this.allocateMemory(
            parameterType,
            argument.location,
          );
          this.copyAggregate(
            copy,
            value.address,
            parameterType,
            value.volatile,
            argument.location,
          );
          args.push(copy);
        }
        continue;
      }
      args.push(this.convert(
        value,
        argument.type,
        parameter.type,
        argument.location,
      ));
    }
    const dest = resultAddress === null && !isVoidType(resultType)
      ? builder.temp(resultType)
      : null;
    builder.emit({
      kind: 'call',
      dest,
      callee,
      arguments: args,
      functionType: expression.functionType,
      location: expression.location,
    });
    if (resultAddress !== null) {
      return {
        kind: 'aggregate',
        address: resultAddress,
        type: resultType,
        volatile: false,
      };
    }
    return dest ?? this.voidValue();
  }

  private loadLValue(expression: typed.TypedExpression): IrValue {
    const lvalue = this.lowerLValue(expression);
    if (isArrayType(lvalue.type) || isFunctionType(lvalue.type)) {
      return this.withType(lvalue.address, this.decay(lvalue.type, expression.location));
    }
    if (isStructType(valueType(lvalue.type))) {
      return {
        kind: 'aggregate',
        address: lvalue.address,
        type: lvalue.type,
        volatile: lvalue.volatile,
      };
    }
    return this.loadAddress(lvalue.address, lvalue.type, lvalue.volatile,
      expression.location);
  }

  private lowerLValue(expression: typed.TypedExpression): {
    readonly address: IrValue;
    readonly type: CType;
    readonly volatile: boolean;
  } {
    switch (expression.kind) {
      case 'identifier': {
        const symbol = expression.symbol;
        if (symbol.kind === 'enum-constant' || symbol.kind === 'typedef') {
          this.error(expression.location, `'${symbol.name}' is not an object`);
          return this.invalidLValue(expression.location);
        }
        if (symbol.kind === 'function') {
          this.error(expression.location, `function '${symbol.name}' is not an lvalue`);
          return this.invalidLValue(expression.location);
        }
        const local = this.locals.get(symbol);
        if (local) {
          return {
            address: local.address,
            type: local.type,
            volatile: hasQualifier(local.type, 'volatile'),
          };
        }
        if (symbol.linkage !== 'none') {
          return {
            address: this.symbolConstant(
              symbol.name,
              createPointerType(symbol.type),
            ),
            type: symbol.type,
            volatile: hasQualifier(symbol.type, 'volatile'),
          };
        }
        this.error(expression.location, `'${symbol.name}' has no storage`);
        return this.invalidLValue(expression.location);
      }
      case 'unary':
        if (expression.operator === '*') {
          const pointer = valueType(expression.operand.type);
          if (!isPointerType(pointer)) {
            this.error(expression.location, 'dereference of a non-pointer');
            return this.invalidLValue(expression.location);
          }
          const address = this.lowerExpression(expression.operand);
          return {
            address,
            type: pointer.target,
            volatile: hasQualifier(pointer.target, 'volatile'),
          };
        }
        break;
      case 'member': {
        const base = expression.arrow
          ? this.lowerExpression(expression.object)
          : this.lowerObjectAddress(expression.object).address;
        const declaredObjectType = valueType(expression.object.type);
        const objectType = expression.arrow && isPointerType(declaredObjectType)
          ? declaredObjectType.target
          : declaredObjectType;
        if (!isStructType(objectType)) {
          this.error(expression.location, 'member access on a non-aggregate');
          return this.invalidLValue(expression.location);
        }
        const address = this.addByteOffset(base, expression.field.offset,
          expression.location);
        return {
          address,
          type: expression.field.type,
          volatile: hasQualifier(expression.field.type, 'volatile')
            || hasQualifier(objectType, 'volatile'),
        };
      }
      case 'subscript': {
        const object = this.lowerExpression(expression.object);
        const objectType = valueType(expression.object.type);
        const elementType = isArrayType(objectType)
          ? objectType.element
          : isPointerType(objectType)
            ? objectType.target
            : null;
        if (!elementType) {
          this.error(expression.location, 'subscript of a non-array object');
          return this.invalidLValue(expression.location);
        }
        const size = this.typeSize(elementType, expression.location);
        const index = this.lowerExpression(expression.index);
        const scaled = this.scaleIndex(index, size, expression.location);
        const builder = this.requireBuilder();
        const address = builder.temp(createPointerType(elementType));
        builder.emit({
          kind: 'binary',
          operator: '+',
          dest: address,
          left: object,
          right: scaled,
          operandType: UNSIGNED_LONG_TYPE,
          type: createPointerType(elementType),
          location: expression.location,
        });
        return {
          address,
          type: elementType,
          volatile: hasQualifier(elementType, 'volatile'),
        };
      }
      case 'string-literal':
        return {
          address: this.stringAddress(expression),
          type: expression.type,
          volatile: false,
        };
      case 'compound-literal': {
        const type = expression.literalType;
        const address = this.allocateMemory(type, expression.location);
        this.lowerLocalInitializer(address, type, expression.initializer);
        return {
          address,
          type,
          volatile: hasQualifier(type, 'volatile'),
        };
      }
      default:
        break;
    }
    this.error(expression.location, 'expression is not an lvalue');
    return this.invalidLValue(expression.location);
  }

  /**
   * Dot access needs the storage of its object even when the object is an
   * aggregate rvalue such as an assignment or a conditional.
   */
  private lowerObjectAddress(
    expression: typed.TypedExpression,
  ): AggregateAddress {
    if (isStructType(valueType(expression.type))) {
      const value = this.lowerExpression(expression);
      if (value.kind === 'aggregate') {
        return { address: value.address, volatile: value.volatile };
      }
      this.error(expression.location, 'aggregate object has no storage');
      return { address: this.invalidLValue(expression.location).address, volatile: false };
    }
    const lvalue = this.lowerLValue(expression);
    return { address: lvalue.address, volatile: lvalue.volatile };
  }

  private invalidLValue(location: SourceLocation): {
    readonly address: IrValue;
    readonly type: CType;
    readonly volatile: boolean;
  } {
    return {
      address: this.symbolConstant('$iflow$invalid_lvalue', createPointerType(VOID_TYPE)),
      type: VOID_TYPE,
      volatile: false,
    };
  }

  private loadAddress(
    address: IrValue,
    type: CType,
    volatile: boolean,
    location: SourceLocation,
  ): IrValue {
    const target = valueType(type);
    const before = this.diagnostics.length;
    this.rejectUnsupportedValue(type, location);
    if (this.diagnostics.length !== before) {
      return this.voidValue();
    }
    if (!this.isScalarValueType(target)) {
      this.unsupported(location, `load of '${formatCType(type)}'`);
      return this.voidValue();
    }
    const builder = this.requireBuilder();
    const dest = builder.temp(target);
    if (isAtomicType(type)) {
      builder.emit({
        kind: 'atomic-load',
        dest,
        address,
        type: target,
        location,
      });
      return dest;
    }
    builder.emit({
      kind: 'load',
      dest,
      address,
      type: target,
      volatile,
      location,
    });
    return dest;
  }

  private storeAddress(
    address: IrValue,
    value: IrValue,
    type: CType,
    volatile: boolean,
    location: SourceLocation,
  ): void {
    const target = valueType(type);
    const before = this.diagnostics.length;
    this.rejectUnsupportedValue(type, location);
    if (this.diagnostics.length !== before) {
      return;
    }
    if (!this.isScalarValueType(target)) {
      this.unsupported(location, `store of '${formatCType(type)}'`);
      return;
    }
    const builder = this.requireBuilder();
    if (isAtomicType(type)) {
      builder.emit({
        kind: 'atomic-store',
        address,
        value,
        type: target,
        location,
      });
      return;
    }
    builder.emit({
      kind: 'store',
      address,
      value,
      type: target,
      volatile,
      location,
    });
  }

  private convert(
    value: IrValue,
    fromType: CType,
    toType: CType,
    location: SourceLocation,
  ): IrValue {
    const from = valueType(fromType);
    const to = valueType(toType);
    this.rejectUnsupportedValue(fromType, location);
    this.rejectUnsupportedValue(toType, location);
    if (isVoidType(to)) {
      return this.voidValue();
    }
    if (sameCType(from, to)) {
      return value;
    }
    if (isArrayType(from) || isFunctionType(from)) {
      if (isPointerType(to)) {
        return this.withType(value, to);
      }
    }
    if (!this.isScalarValueType(from) || !this.isScalarValueType(to)) {
      this.unsupported(
        location,
        `conversion from '${formatCType(fromType)}' to '${formatCType(toType)}'`,
      );
      return value;
    }
    if (isFloatingType(from) || isFloatingType(to)) {
      if (sameCType(to, BOOL_TYPE)) {
        if (value.kind === 'floating' || value.kind === 'integer') {
          const truth = value.kind === 'floating'
            ? value.value !== 0
            : value.value !== 0n;
          return this.integerConstant(truth ? 1n : 0n, BOOL_TYPE);
        }
        if (!isFloatingType(from)) {
          this.unsupported(
            location,
            `conversion from '${formatCType(fromType)}' to '${formatCType(toType)}'`,
          );
          return value;
        }
        return this.withType(
          this.emitCompare(
            '!=',
            value,
            { kind: 'floating', value: 0, type: from },
            from,
            location,
          ),
          BOOL_TYPE,
        );
      }
      if (value.kind === 'floating' || value.kind === 'integer') {
        return this.convertFloatingConstant(value, to, location);
      }
      this.ensureScalar(to, location);
      const builder = this.requireBuilder();
      const dest = builder.temp(to);
      builder.emit({
        kind: 'cast',
        dest,
        source: value,
        from,
        to,
        location,
      });
      return dest;
    }
    this.ensureScalar(to, location);
    const builder = this.requireBuilder();
    const dest = builder.temp(to);
    builder.emit({
      kind: 'cast',
      dest,
      source: value,
      from,
      to,
      location,
    });
    return dest;
  }

  /**
   * Constant numeric conversions are folded in the lowering layer so a literal
   * such as `float x = 1;` never needs a runtime int-to-soft-float helper.
   * Non-constant conversions lower to `cast` and are resolved by the backend.
   */
  private convertFloatingConstant(
    value: IrIntegerConstant | IrFloatingConstant,
    to: CType,
    location: SourceLocation,
  ): IrValue {
    const numeric = value.kind === 'integer'
      ? Number(value.value)
      : value.value;
    if (isFloatingType(to)) {
      const converted = to.name === 'float' ? Math.fround(numeric) : numeric;
      return { kind: 'floating', value: converted, type: to };
    }
    if (!isIntegerType(to)) {
      this.unsupported(
        location,
        `conversion from '${formatCType(value.type)}' to '${formatCType(to)}'`,
      );
      return this.integerConstant(0n, INT_TYPE);
    }
    if (!Number.isFinite(numeric)) {
      this.unsupported(
        location,
        `non-finite floating constant converted to '${formatCType(to)}'`,
      );
      return this.integerConstant(0n, to);
    }
    if (to.name === '_Bool') {
      return this.integerConstant(numeric === 0 ? 0n : 1n, to);
    }
    const bits = (to.size ?? 4) * 8;
    const modulus = 1n << BigInt(bits);
    let integer = BigInt(Math.trunc(numeric));
    integer = ((integer % modulus) + modulus) % modulus;
    if (to.signed && integer >= (1n << BigInt(bits - 1))) {
      integer -= modulus;
    }
    return this.integerConstant(integer, to);
  }

  private toBoolean(
    value: IrValue,
    fromType: CType,
    location: SourceLocation,
  ): IrValue {
    const boolType = createPrimitiveType('_Bool');
    if (sameCType(valueType(fromType), boolType)) {
      return value;
    }
    return this.convert(value, fromType, boolType, location);
  }

  private lowerConditionValue(
    expression: typed.TypedExpression,
  ): IrValue {
    const value = this.lowerExpression(expression);
    if (!this.ensureScalar(expression.type, expression.location)) {
      return this.integerConstant(0n, INT_TYPE);
    }
    if (isFloatingType(valueType(expression.type))) {
      return this.toBoolean(value, expression.type, expression.location);
    }
    return value;
  }

  private lowerConditionBool(
    expression: typed.TypedExpression,
  ): IrValue {
    const value = this.lowerExpression(expression);
    if (!this.ensureScalar(expression.type, expression.location)) {
      return this.integerConstant(0n, INT_TYPE);
    }
    return this.toBoolean(value, expression.type, expression.location);
  }

  private validateFunctionSignature(
    type: CFunctionType,
    location: SourceLocation,
  ): boolean {
    let supported = true;
    if (type.variadic) {
      this.unsupported(location, 'variadic function');
      supported = false;
    }
    if (!isVoidType(valueType(type.result))) {
      if (!this.isScalarValueType(type.result)
        && !isFloatingType(valueType(type.result))
        && !isStructType(valueType(type.result))) {
        this.unsupported(
          location,
          `aggregate return type '${formatCType(type.result)}'`,
        );
        supported = false;
      } else {
        const before = this.diagnostics.length;
        this.rejectUnsupportedValue(type.result, location);
        if (this.diagnostics.length !== before) {
          supported = false;
        }
      }
    }
    for (const parameter of type.parameters) {
      if (!this.isScalarValueType(parameter.type)
        && !isFloatingType(valueType(parameter.type))
        && !isStructType(valueType(parameter.type))) {
        this.unsupported(
          location,
          `aggregate parameter type '${formatCType(parameter.type)}'`,
        );
        supported = false;
        continue;
      }
      const before = this.diagnostics.length;
      this.rejectUnsupportedValue(parameter.type, location);
      if (this.diagnostics.length !== before) {
        supported = false;
      }
    }
    return supported;
  }

  private lowerGlobalInitializer(
    initializer: typed.TypedInitializer,
    type: CType,
    compoundLiteralsAllowed = true,
  ): IrGlobalInitializer | null {
    const before = this.diagnostics.length;
    this.rejectUnsupportedValue(type, initializer.location);
    if (this.diagnostics.length !== before) {
      return null;
    }
    const target = valueType(type);
    const size = this.typeSize(target, initializer.location);
    if (size <= 0) {
      this.error(
        initializer.location,
        `global initializer target '${formatCType(type)}' has no positive size`,
      );
      return null;
    }
    const pieces: IrDataPiece[] = [];
    this.lowerGlobalInitializerAt(
      initializer,
      target,
      0,
      pieces,
      compoundLiteralsAllowed,
    );
    if (this.diagnostics.length !== before) {
      return null;
    }
    return { size, pieces };
  }

  private lowerGlobalInitializerAt(
    initializer: typed.TypedInitializer,
    type: CType,
    offset: number,
    pieces: IrDataPiece[],
    compoundLiteralsAllowed: boolean,
  ): void {
    const target = valueType(type);
    if (initializer.kind === 'list-initializer') {
      if (isAggregateType(target)) {
        this.lowerGlobalAggregateList(
          initializer,
          target,
          offset,
          pieces,
          compoundLiteralsAllowed,
        );
        return;
      }
      if (initializer.items.length !== 1
        || initializer.items[0].kind !== 'expression-initializer') {
        this.unsupported(
          initializer.location,
          `global initializer for '${formatCType(type)}'`,
        );
        return;
      }
      this.lowerGlobalInitializerAt(
        initializer.items[0],
        type,
        offset,
        pieces,
        compoundLiteralsAllowed,
      );
      return;
    }
    if (isArrayType(target)
      && this.isCharacterArray(target)
      && initializer.expression.kind === 'string-literal') {
      this.copyGlobalString(target, initializer.expression, offset, pieces);
      return;
    }
    if (isAggregateType(target)) {
      this.unsupported(
        initializer.location,
        `aggregate global initializer for '${formatCType(type)}'`,
      );
      return;
    }
    const piece = this.lowerGlobalScalarPiece(
      initializer.expression,
      target,
      offset,
      initializer.location,
      compoundLiteralsAllowed,
    );
    if (piece !== null) {
      this.appendGlobalPiece(pieces, piece, initializer.location);
    }
  }

  private lowerGlobalAggregateList(
    initializer: typed.TypedListInitializer,
    target: CType,
    baseOffset: number,
    pieces: IrDataPiece[],
    compoundLiteralsAllowed: boolean,
  ): void {
    let cursor = 0;
    for (const item of initializer.items) {
      let child: InitializerTarget | null;
      if (item.designators.length > 0) {
        child = this.resolveInitializerDesignators(
          target,
          item.designators,
          item.location,
        );
        if (child === null) {
          continue;
        }
        const next = this.nextInitializerCursor(target, item.designators[0]);
        if (next !== null) {
          cursor = next;
        }
      } else {
        child = this.sequentialInitializerTarget(target, cursor, item.location);
        if (child === null) {
          this.error(item.location, 'excess elements in aggregate initializer');
          continue;
        }
        cursor += 1;
      }
      this.lowerGlobalInitializerAt(
        item,
        child.type,
        baseOffset + child.offset,
        pieces,
        compoundLiteralsAllowed,
      );
    }
  }

  private copyGlobalString(
    target: CArrayType,
    expression: typed.TypedStringLiteralExpression,
    offset: number,
    pieces: IrDataPiece[],
  ): void {
    if (target.length === null) {
      this.error(expression.location, 'string initializer target has no array bound');
      return;
    }
    const size = Math.min(target.length, expression.bytes.length + 1);
    if (size <= 0) {
      return;
    }
    const bytes = expression.bytes.slice(0, size);
    if (bytes.length < size) {
      bytes.push(0);
    }
    this.appendGlobalPiece(pieces, { offset, bytes }, expression.location);
  }

  private lowerGlobalScalarPiece(
    expression: typed.TypedExpression,
    target: CType,
    offset: number,
    location: SourceLocation,
    compoundLiteralsAllowed: boolean,
  ): IrDataPiece | null {
    const before = this.diagnostics.length;
    this.rejectUnsupportedValue(target, location);
    this.rejectUnsupportedValue(expression.type, location);
    if (this.diagnostics.length !== before) {
      return null;
    }
    const size = this.typeSize(target, location);
    if (isPointerType(target)) {
      if (expression.kind === 'string-literal') {
        const string = this.stringAddress(expression);
        return {
          offset,
          word: { symbol: (string as IrSymbolConstant).name },
        };
      }
      if (expression.kind === 'compound-literal') {
        if (!compoundLiteralsAllowed) {
          this.unsupported(
            location,
            'compound literal in a static initializer is not a constant expression',
          );
          return null;
        }
        const literal = this.lowerFileScopeCompoundLiteral(expression);
        if (literal === null) {
          return null;
        }
        return { offset, word: { symbol: literal.name } };
      }
      if (expression.kind === 'unary'
        && expression.operator === '&'
        && expression.operand.kind === 'compound-literal') {
        if (!compoundLiteralsAllowed) {
          this.unsupported(
            location,
            'compound literal in a static initializer is not a constant expression',
          );
          return null;
        }
        const literal = this.lowerFileScopeCompoundLiteral(expression.operand);
        if (literal === null) {
          return null;
        }
        return { offset, word: { symbol: literal.name } };
      }
      if (expression.kind === 'unary'
        && expression.operator === '&'
        && expression.operand.kind === 'identifier') {
        if (!this.isStaticAddressSymbol(expression.operand.symbol)) {
          this.unsupported(
            location,
            `address of automatic object '${expression.operand.symbol.name}' in a static initializer`,
          );
          return null;
        }
        return {
          offset,
          word: { symbol: this.symbolName(expression.operand.symbol) },
        };
      }
      if (expression.kind === 'identifier'
        && expression.symbol.kind === 'variable'
        && isArrayType(valueType(expression.symbol.type))) {
        if (!this.isStaticAddressSymbol(expression.symbol)) {
          this.unsupported(
            location,
            `address of automatic object '${expression.symbol.name}' in a static initializer`,
          );
          return null;
        }
        return {
          offset,
          word: { symbol: this.symbolName(expression.symbol) },
        };
      }
      if (expression.kind === 'identifier'
        && expression.symbol.kind === 'function') {
        return {
          offset,
          word: { symbol: this.symbolName(expression.symbol) },
        };
      }
    }
    const constant = expression.constant;
    if (!constant) {
      this.unsupported(
        location,
        `non-constant global initializer for '${formatCType(target)}'`,
      );
      return null;
    }
    if (isFloatingType(target)) {
      const numeric = constant.kind === 'floating'
        ? constant.value
        : Number(constant.value);
      return {
        offset,
        bytes: encodeFloatBytes(
          target.name === 'float' ? Math.fround(numeric) : numeric,
          size === 8 ? 8 : 4,
        ),
      };
    }
    if (constant.kind !== 'integer') {
      this.unsupported(location, 'floating-point global initializer');
      return null;
    }
    const normalized = sameCType(target, createPrimitiveType('_Bool'))
      ? (constant.value === 0n ? 0n : 1n)
      : constant.value;
    return {
      offset,
      bytes: this.integerBytes(normalized, size),
    };
  }

  /**
   * A file-scope compound literal has static storage duration. It is emitted
   * as a hidden global and the pointer piece references that symbol.
   */
  private lowerFileScopeCompoundLiteral(
    expression: typed.TypedCompoundLiteralExpression,
  ): IrSymbolConstant | null {
    const name = `$iflow$literal_${this.nextLiteral}`;
    this.nextLiteral += 1;
    const initializer = this.lowerGlobalInitializer(
      expression.initializer,
      expression.literalType,
      true,
    );
    if (initializer === null) {
      return null;
    }
    this.globals.push({
      name,
      type: expression.literalType,
      linkage: 'internal',
      initializer,
    });
    return this.symbolConstant(name, createPointerType(expression.literalType));
  }

  private symbolName(symbol: typed.Symbol): string {
    return this.symbolNames.get(symbol) ?? symbol.name;
  }

  private isStaticAddressSymbol(symbol: typed.Symbol): boolean {
    return symbol.kind === 'function' || symbol.storageDuration === 'static';
  }

  private appendGlobalPiece(
    pieces: IrDataPiece[],
    piece: IrDataPiece,
    location: SourceLocation,
  ): void {
    const length = piece.bytes !== undefined ? piece.bytes.length : 4;
    if (length === 0) {
      return;
    }
    for (let index = 0; index < pieces.length; index += 1) {
      const existing = pieces[index];
      const existingLength = existing.bytes !== undefined
        ? existing.bytes.length
        : 4;
      if (piece.offset === existing.offset && length === existingLength) {
        pieces[index] = piece;
        return;
      }
      if (piece.offset < existing.offset + existingLength
        && existing.offset < piece.offset + length) {
        this.unsupported(location, 'overlapping global initializer designators');
        return;
      }
    }
    pieces.push(piece);
  }

  private integerBytes(value: bigint, size: number): readonly number[] {
    const bytes: number[] = [];
    let remaining = BigInt.asUintN(size * 8, value);
    for (let index = 0; index < size; index += 1) {
      bytes.push(Number(remaining & 0xffn));
      remaining >>= 8n;
    }
    return bytes;
  }

  private stringAddress(
    expression: typed.TypedStringLiteralExpression,
  ): IrSymbolConstant {
    const name = `$iflow$str_${this.nextString}`;
    this.nextString += 1;
    this.strings.push({ name, bytes: expression.bytes });
    return this.symbolConstant(name, createPointerType(createPrimitiveType('char')));
  }

  private allocateLocal(symbol: typed.Symbol, type: CType): IrValue {
    const existing = this.locals.get(symbol);
    if (existing) {
      return existing.address;
    }
    const address = this.allocateMemory(type, symbol.location);
    this.locals.set(symbol, { address, type });
    return address;
  }

  private allocateMemory(type: CType, location: SourceLocation): IrRegister {
    this.rejectUnsupportedValue(type, location);
    const builder = this.requireBuilder();
    const size = this.typeSize(type, location);
    const alignment = Math.max(1, type.alignment ?? 1);
    const address = builder.temp(createPointerType(type));
    builder.emit({
      kind: 'alloca',
      dest: address,
      allocatedType: type,
      size,
      alignment,
      location,
    });
    return address;
  }

  private addByteOffset(
    base: IrValue,
    offset: number,
    location: SourceLocation,
  ): IrValue {
    if (offset === 0) {
      return base;
    }
    const builder = this.requireBuilder();
    const dest = builder.temp(createPointerType(VOID_TYPE));
    builder.emit({
      kind: 'binary',
      operator: '+',
      dest,
      left: base,
      right: this.integerConstant(BigInt(offset), UNSIGNED_LONG_TYPE),
      operandType: UNSIGNED_LONG_TYPE,
      type: createPointerType(VOID_TYPE),
      location,
    });
    return dest;
  }

  private typeSize(type: CType, location: SourceLocation): number {
    if (type.size === null) {
      this.error(location, `type '${formatCType(type)}' has no size`);
      return 4;
    }
    return type.size;
  }

  private isCharacterArray(type: CArrayType): boolean {
    const element = valueType(type.element);
    return isIntegerType(element)
      && (element.name === 'char'
        || element.name === 'signed char'
        || element.name === 'unsigned char');
  }

  private isScalarValueType(type: CType): boolean {
    const value = valueType(type);
    return isIntegerType(value)
      || isEnumType(value)
      || isPointerType(value)
      || isFloatingType(value);
  }

  private ensureScalar(type: CType, location: SourceLocation): boolean {
    if (!this.isScalarValueType(valueType(type))) {
      this.unsupported(location, `scalar lowering for '${formatCType(type)}'`);
      return false;
    }
    return true;
  }

  private rejectUnsupportedValue(type: CType, location: SourceLocation): void {
    if (isAtomicType(type)) {
      this.requireSupportedAtomic(type, location);
      return;
    }
  }

  /**
   * The ISA implements every atomic width through a 32-bit word. Atomic
   * objects of 1 and 2 bytes are widened to 4 bytes by the type system, so a
   * word access never crosses the object. Eight-byte atomics need the wide
   * LR.D/SC.D extension and are still rejected here.
   */
  private requireSupportedAtomic(
    type: CType,
    location: SourceLocation,
  ): boolean {
    const target = valueType(type);
    if (!this.isScalarValueType(target) || isFloatingType(target)) {
      this.unsupported(location, `atomic object of '${formatCType(type)}'`);
      return false;
    }
    if (target.size !== 1 && target.size !== 2
      && target.size !== 4 && target.size !== 8) {
      this.unsupported(
        location,
        `atomic access of ${target.size ?? 0}-byte '${formatCType(target)}'`,
      );
      return false;
    }
    return true;
  }

  private decay(type: CType, location: SourceLocation): CType {
    if (isArrayType(type)) {
      return createPointerType(type.element);
    }
    if (isFunctionType(type)) {
      return createPointerType(type);
    }
    if (isAtomicType(type)) {
      return valueType(type);
    }

    return type;
  }

  private withType(value: IrValue, type: CType): IrValue {
    if (value.kind === 'register') {
      return { ...value, type };
    }
    return { ...value, type };
  }

  private symbolConstant(name: string, type: CType): IrSymbolConstant {
    return { kind: 'symbol', name, type };
  }

  private integerConstant(value: bigint, type: CType): IrIntegerConstant {
    return { kind: 'integer', value, type };
  }

  private voidValue(): IrIntegerConstant {
    return this.integerConstant(0n, VOID_TYPE);
  }

  private isNullConstant(expression: typed.TypedExpression): boolean {
    return expression.constant?.kind === 'integer'
      && expression.constant.value === 0n;
  }

  private isComparison(operator: string): boolean {
    return operator === '==' || operator === '!='
      || operator === '<' || operator === '>' || operator === '<='
      || operator === '>=';
  }

  private terminateJump(target: string): void {
    const builder = this.requireBuilder();
    if (!builder.isTerminated) {
      builder.terminate({ kind: 'jump', target });
    }
  }

  private requireBuilder(): IrBuilder {
    if (!this.builder) {
      throw new Error('IR builder is not active');
    }
    return this.builder;
  }

  private error(location: SourceLocation, message: string): void {
    this.diagnostics.push(diagnostic(
      DIAGNOSTIC_CODES.LOWERING_ERROR,
      'lowering',
      location,
      message,
    ));
  }

  private unsupported(location: SourceLocation, feature: string): void {
    this.error(location, `lowering does not support ${feature} yet`);
  }
}
