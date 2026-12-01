/**
 * Typed AST → three-address IR.
 *
 * This is the first C2 slice. It lowers every scalar integer, pointer, enum,
 * control-flow, call and global/string construct. Aggregates are addressable
 * and can be loaded/stored field by field, but aggregate copies, floating
 * point, 64-bit values, atomics and inline assembly fail with a located
 * lowering diagnostic instead of being miscompiled.
 */

import {
  DIAGNOSTIC_CODES,
  diagnostic,
  type Diagnostic,
  type SourceLocation,
} from '../contract';
import type * as typed from '../frontend/typed-ast';
import {
  createPointerType,
  createPrimitiveType,
  formatCType,
  hasQualifier,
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
  type CFunctionType,
  type CType,
} from '../frontend/ctype';
import { IrBuilder } from './builder';
import type {
  IrFunction,
  IrGlobal,
  IrGlobalInitializer,
  IrIntegerConstant,
  IrModule,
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
  readonly address: IrRegister;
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
  private nextString = 1;
  private builder: IrBuilder | null = null;
  private functionType: CFunctionType | null = null;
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
    this.builder = new IrBuilder(
      definition.symbol.name,
      definition.type,
      definition.parameters.map((parameter, index) => ({
        name: parameter.name,
        type: parameter.type,
        symbol: `${definition.symbol.name}_p${index}`,
      })),
      definition.location,
    );

    for (let index = 0; index < definition.parameters.length; index += 1) {
      const parameter = definition.parameters[index];
      const incoming = this.builder.temp(parameter.type);
      this.builder.emit({
        kind: 'param',
        dest: incoming,
        index,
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

    this.collectLabels(definition.body);
    this.lowerStatement(definition.body);
    if (!this.builder.isTerminated) {
      if (isVoidType(this.functionType.result)) {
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
        this.unsupported(statement.location, 'inline assembly');
        break;
    }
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
        this.unsupported(
          init.location,
          'block-scope static storage',
        );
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

  private lowerLocalInitializer(
    address: IrRegister,
    type: CType,
    initializer: typed.TypedInitializer,
  ): void {
    const target = valueType(type);
    if (initializer.kind === 'list-initializer') {
      if (initializer.items.length !== 1
        || initializer.items[0].kind !== 'expression-initializer') {
        this.unsupported(
          initializer.location,
          `initializer for '${formatCType(type)}'`,
        );
        return;
      }
      this.lowerLocalInitializer(address, type, initializer.items[0]);
      return;
    }
    if (!this.isScalarValueType(target)) {
      this.unsupported(
        initializer.location,
        `initializer for '${formatCType(type)}'`,
      );
      return;
    }
    const value = this.lowerExpression(initializer.expression);
    const converted = this.convert(value, initializer.expression.type, target,
      initializer.location);
    this.requireBuilder().emit({
      kind: 'store',
      address,
      value: converted,
      type: target,
      volatile: hasQualifier(type, 'volatile'),
      location: initializer.location,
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
    const supported = this.ensureScalar32(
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
        this.unsupported(expression.location, 'compound literal');
        return this.voidValue();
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
      const supported = this.ensureScalar32(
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
      this.ensureScalar32(expression.type, expression.location);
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
      if (!this.ensureScalar32(operationType, location)) {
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

  private lowerBinary(expression: typed.TypedBinaryExpression): IrValue {
    if (expression.operator === '&&' || expression.operator === '||') {
      return this.lowerLogical(expression);
    }
    const leftType = valueType(expression.left.type);
    const rightType = valueType(expression.right.type);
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

  private lowerArithmetic(expression: typed.TypedBinaryExpression): IrValue {
    const builder = this.requireBuilder();
    const leftType = valueType(expression.left.type);
    const rightType = valueType(expression.right.type);
    const operationType = expression.operator === '<<' || expression.operator === '>>'
      ? valueType(expression.type)
      : usualArithmeticType(leftType, rightType);
    this.ensureScalar32(operationType, expression.location);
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
    this.ensureScalar32(operandType, expression.location);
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
    if (expression.operator === '=') {
      const value = this.lowerExpression(expression.right);
      const converted = this.convert(
        value,
        expression.right.type,
        targetType,
        expression.location,
      );
      this.storeAddress(lvalue.address, converted, targetType, lvalue.volatile,
        expression.location);
      return converted;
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
      if (!this.ensureScalar32(operationType, expression.location)) {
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
    const args: IrValue[] = [];
    for (let index = 0; index < expression.arguments.length; index += 1) {
      const argument = expression.arguments[index];
      const parameter = expression.functionType.parameters[index];
      const value = this.lowerExpression(argument);
      args.push(this.convert(
        value,
        argument.type,
        parameter.type,
        argument.location,
      ));
    }
    const resultType = valueType(expression.type);
    const dest = isVoidType(resultType) ? null : builder.temp(resultType);
    builder.emit({
      kind: 'call',
      dest,
      callee,
      arguments: args,
      functionType: expression.functionType,
      location: expression.location,
    });
    return dest ?? this.voidValue();
  }

  private loadLValue(expression: typed.TypedExpression): IrValue {
    const lvalue = this.lowerLValue(expression);
    if (isArrayType(lvalue.type) || isFunctionType(lvalue.type)) {
      return this.withType(lvalue.address, this.decay(lvalue.type, expression.location));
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
          : this.lowerLValue(expression.object).address;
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
      case 'compound-literal':
        this.unsupported(expression.location, 'compound literal lvalue');
        return this.invalidLValue(expression.location);
      default:
        break;
    }
    this.error(expression.location, 'expression is not an lvalue');
    return this.invalidLValue(expression.location);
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
    this.rejectUnsupportedValue(type, location);
    if (!this.isScalarValueType(target)) {
      this.unsupported(location, `load of '${formatCType(type)}'`);
      return this.voidValue();
    }
    const builder = this.requireBuilder();
    const dest = builder.temp(target);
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
    this.rejectUnsupportedValue(type, location);
    if (!this.isScalarValueType(target)) {
      this.unsupported(location, `store of '${formatCType(type)}'`);
      return;
    }
    this.requireBuilder().emit({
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
    this.ensureScalar32(to, location);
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
    if (!this.ensureScalar32(expression.type, expression.location)) {
      return this.integerConstant(0n, INT_TYPE);
    }
    return value;
  }

  private lowerConditionBool(
    expression: typed.TypedExpression,
  ): IrValue {
    const value = this.lowerExpression(expression);
    if (!this.ensureScalar32(expression.type, expression.location)) {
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
        && !isFloatingType(valueType(type.result))) {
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
        && !isFloatingType(valueType(parameter.type))) {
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
  ): IrGlobalInitializer | null {
    this.rejectUnsupportedValue(type, initializer.location);
    const target = valueType(type);
    if (initializer.kind === 'list-initializer') {
      if (initializer.items.length === 1
        && initializer.items[0].kind === 'expression-initializer') {
        return this.lowerGlobalInitializer(initializer.items[0], type);
      }
      this.unsupported(
        initializer.location,
        `aggregate global initializer for '${formatCType(type)}'`,
      );
      return null;
    }
    if (!this.isScalarValueType(target)) {
      this.unsupported(
        initializer.location,
        `global initializer for '${formatCType(type)}'`,
      );
      return null;
    }
    const beforeExpression = this.diagnostics.length;
    this.rejectUnsupportedValue(
      initializer.expression.type,
      initializer.location,
    );
    if (this.diagnostics.length !== beforeExpression) {
      return null;
    }
    const size = this.typeSize(target, initializer.location);
    if (isPointerType(target)) {
      if (initializer.expression.kind === 'string-literal') {
        const string = this.stringAddress(initializer.expression);
        return {
          size,
          pieces: [{
            offset: 0,
            word: { symbol: (string as IrSymbolConstant).name },
          }],
        };
      }
      if (initializer.expression.kind === 'unary'
        && initializer.expression.operator === '&'
        && initializer.expression.operand.kind === 'identifier') {
        return {
          size,
          pieces: [{
            offset: 0,
            word: { symbol: initializer.expression.operand.symbol.name },
          }],
        };
      }
      if (initializer.expression.kind === 'identifier'
        && initializer.expression.symbol.kind === 'variable'
        && isArrayType(valueType(initializer.expression.symbol.type))) {
        return {
          size,
          pieces: [{
            offset: 0,
            word: { symbol: initializer.expression.symbol.name },
          }],
        };
      }
      if (initializer.expression.kind === 'identifier'
        && initializer.expression.symbol.kind === 'function') {
        return {
          size,
          pieces: [{
            offset: 0,
            word: { symbol: initializer.expression.symbol.name },
          }],
        };
      }
    }
    const constant = initializer.expression.constant;
    if (!constant) {
      this.unsupported(
        initializer.location,
        `non-constant global initializer for '${formatCType(type)}'`,
      );
      return null;
    }
    if (constant.kind !== 'integer') {
      this.unsupported(
        initializer.location,
        'floating-point global initializer',
      );
      return null;
    }
    const normalized = sameCType(target, createPrimitiveType('_Bool'))
      ? (constant.value === 0n ? 0n : 1n)
      : constant.value;
    return {
      size,
      pieces: [{
        offset: 0,
        bytes: this.integerBytes(normalized, size),
      }],
    };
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

  private allocateLocal(symbol: typed.Symbol, type: CType): IrRegister {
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
    const value = valueType(type);
    if (value.size === null) {
      this.error(location, `type '${formatCType(type)}' has no size`);
      return 4;
    }
    return value.size;
  }

  private isScalarValueType(type: CType): boolean {
    const value = valueType(type);
    return isIntegerType(value)
      || isEnumType(value)
      || isPointerType(value);
  }

  private ensureScalar32(type: CType, location: SourceLocation): boolean {
    const value = valueType(type);
    if (isFloatingType(value)) {
      this.unsupported(location, 'floating-point lowering');
      return false;
    }
    if (value.size === 8) {
      this.unsupported(location, '64-bit integer lowering');
      return false;
    }
    if (!this.isScalarValueType(value)) {
      this.unsupported(location, `scalar lowering for '${formatCType(type)}'`);
      return false;
    }
    return true;
  }

  private rejectUnsupportedValue(type: CType, location: SourceLocation): void {
    if (isAtomicType(type)) {
      this.unsupported(location, 'atomic access');
      return;
    }
    const value = valueType(type);
    if (isFloatingType(value)) {
      this.unsupported(location, 'floating-point value');
      return;
    }
    if (isIntegerType(value) && value.size === 8) {
      this.unsupported(location, '64-bit integer value');
    }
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
    void location;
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
