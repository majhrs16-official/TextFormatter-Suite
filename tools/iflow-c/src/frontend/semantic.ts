/**
 * C11 semantic analysis.
 *
 * Resolves syntactic types and scopes into the canonical types of `ctype.ts`,
 * computes struct/union/enum layouts, checks expressions and statements, and
 * produces the typed AST consumed by the IR/backend. Unsupported constructs
 * fail with a located diagnostic; nothing is silently accepted or degraded.
 */

import {
  DIAGNOSTIC_CODES,
  diagnostic,
  unsupportedFeature,
  type Diagnostic,
  type SourceLocation,
} from '../contract';
import type * as ast from './ast';
import {
  INVALID_TYPE,
  createArrayType,
  createAtomicType,
  createEnumType,
  createFunctionType,
  createPointerType,
  createPrimitiveType,
  createStructType,
  decayType,
  findField,
  findFields,
  formatCType,
  hasQualifier,
  isArithmeticType,
  isArrayType,
  isAtomicType,
  isCompleteType,
  isConstType,
  isEnumType,
  isFloatingType,
  isFunctionType,
  isIntegerType,
  isModifiableLvalue,
  isObjectType,
  isPointerType,
  isScalarType,
  isStructType,
  isVoidType,
  mergeQualifiers,
  pointerAssignmentCompatible,
  pointerEqualityCompatible,
  pointerRelationalCompatible,
  sameCType,
  usualArithmeticType,
  valueType,
  withQualifiers,
  type CArrayType,
  type CEnumType,
  type CField,
  type CFunctionType,
  type CIntegerType,
  type CParameter,
  type CStructType,
  type CType,
} from './ctype';
import type { TypeQualifier } from './ast';
import {
  findAtomicBuiltin,
  type AtomicBuiltinSpec,
} from './atomic-builtins';
import {
  bytesToDisplayString,
  decodeCharacterConstant,
  decodeStringLiteral,
  parseNumberLiteral,
} from './literals';
import type * as typed from './typed-ast';

export interface SemanticResult {
  readonly unit: typed.TypedTranslationUnit;
  readonly diagnostics: readonly Diagnostic[];
}

interface Scope {
  readonly parent: Scope | null;
  readonly depth: number;
  readonly symbols: Map<string, typed.Symbol>;
  readonly tags: Map<string, CStructType | CEnumType>;
}

interface FunctionContext {
  readonly symbol: typed.Symbol;
  readonly returnType: CType;
  readonly labels: Map<string, SourceLocation>;
  readonly gotos: Array<{ readonly name: string; readonly location: SourceLocation }>;
  breakable: number;
  continuable: number;
}

interface SwitchContext {
  readonly expressionType: CType;
  readonly cases: Map<string, SourceLocation>;
  defaultSeen: boolean;
}

interface DeclarationSpecifiersResult {
  readonly type: CType;
  readonly storage: readonly ast.StorageClass[];
  readonly qualifiers: readonly TypeQualifier[];
  readonly inline: boolean;
  readonly noreturn: boolean;
}

interface ResolvedInitializer {
  readonly initializer: typed.TypedInitializer;
  readonly type: CType;
}

function isIntegerLike(type: CType): boolean {
  return type.kind === 'integer' || type.kind === 'enum';
}

function integerLikeAsInt(type: CType): CIntegerType | null {
  if (type.kind === 'integer') {
    return type;
  }
  if (type.kind === 'enum') {
    return createPrimitiveType('int') as CIntegerType;
  }
  return null;
}

function isNullPointerConstant(expression: ast.Expression): boolean {
  if (expression.kind === 'number-literal') {
    const parsed = parseNumberLiteral(expression.text);
    return !('error' in parsed) && parsed.kind === 'integer' && parsed.value === 0n;
  }
  if (expression.kind === 'character-literal') {
    return false;
  }
  if (expression.kind === 'cast') {
    if (expression.type.kind === 'primitive' && expression.type.name === 'void') {
      return false;
    }
    return isNullPointerConstant(expression.expression);
  }
  if (expression.kind === 'unary' && expression.operator === '+') {
    return isNullPointerConstant(expression.operand);
  }
  return false;
}

export function analyze(unit: ast.TranslationUnit): SemanticResult {
  return new SemanticAnalyzer().analyzeTranslationUnit(unit);
}

class SemanticAnalyzer {
  private readonly diagnostics: Diagnostic[] = [];
  private readonly fileSymbols: typed.Symbol[] = [];
  private readonly fileScope: Scope;
  private scope: Scope;
  private currentFunction: FunctionContext | null = null;
  private readonly switchStack: SwitchContext[] = [];
  private readonly resolvedTagNodes = new WeakMap<ast.TypeNode, CType>();
  private readonly analyzedExpressions = new WeakMap<ast.Expression, typed.TypedExpression>();

  constructor() {
    this.fileScope = {
      parent: null,
      depth: 0,
      symbols: new Map(),
      tags: new Map(),
    };
    this.scope = this.fileScope;
  }

  analyzeTranslationUnit(unit: ast.TranslationUnit): SemanticResult {
    const declarations: typed.TypedExternalDeclaration[] = [];
    for (const declaration of unit.declarations) {
      const analyzed = this.analyzeExternalDeclaration(declaration);
      if (analyzed !== null) {
        declarations.push(analyzed);
      }
    }
    return {
      unit: {
        kind: 'translation-unit',
        declarations,
        symbols: [...this.fileSymbols],
        location: unit.location,
      },
      diagnostics: this.diagnostics,
    };
  }

  // --------------------------------------------------------------- diagnostics

  private error(location: SourceLocation, message: string): void {
    this.diagnostics.push(diagnostic(
      DIAGNOSTIC_CODES.TYPE_ERROR,
      'semantic',
      location,
      message,
    ));
  }

  private semanticError(location: SourceLocation, message: string): void {
    this.diagnostics.push(diagnostic(
      DIAGNOSTIC_CODES.SEMANTIC_ERROR,
      'semantic',
      location,
      message,
    ));
  }

  private unsupported(location: SourceLocation, feature: string): void {
    this.diagnostics.push(unsupportedFeature(feature, location));
  }

  // ------------------------------------------------------------------- scopes

  private pushScope(): void {
    this.scope = {
      parent: this.scope,
      depth: this.scope.depth + 1,
      symbols: new Map(),
      tags: new Map(),
    };
  }

  private popScope(): void {
    if (this.scope.parent !== null) {
      this.scope = this.scope.parent;
    }
  }

  private lookupSymbol(name: string): typed.Symbol | null {
    for (let scope: Scope | null = this.scope; scope !== null; scope = scope.parent) {
      const symbol = scope.symbols.get(name);
      if (symbol) {
        return symbol;
      }
    }
    return null;
  }

  private lookupOuterSymbol(name: string): typed.Symbol | null {
    for (let scope: Scope | null = this.scope.parent; scope !== null; scope = scope.parent) {
      const symbol = scope.symbols.get(name);
      if (symbol) {
        return symbol;
      }
    }
    return null;
  }

  private lookupTag(name: string): CStructType | CEnumType | null {
    for (let scope: Scope | null = this.scope; scope !== null; scope = scope.parent) {
      const tag = scope.tags.get(name);
      if (tag) {
        return tag;
      }
    }
    return null;
  }

  private currentTag(name: string): CStructType | CEnumType | null {
    return this.scope.tags.get(name) ?? null;
  }

  private declareSymbol(
    name: string,
    kind: typed.SymbolKind,
    type: CType,
    location: SourceLocation,
    storage: ast.StorageClass | null,
    linkage: typed.Linkage,
    storageDuration: typed.StorageDuration,
  ): typed.Symbol {
    const symbol: typed.Symbol = {
      name,
      kind,
      type,
      location,
      scopeDepth: this.scope.depth,
      storage,
      linkage,
      storageDuration,
      defined: false,
    };
    this.scope.symbols.set(name, symbol);
    if (this.scope === this.fileScope) {
      this.fileSymbols.push(symbol);
    }
    return symbol;
  }

  private declareEnumConstant(
    name: string,
    value: bigint,
    location: SourceLocation,
  ): typed.Symbol {
    const existing = this.scope.symbols.get(name);
    if (existing) {
      this.error(location, `redefinition of '${name}'`);
      return existing;
    }
    const symbol = this.declareSymbol(
      name,
      'enum-constant',
      createPrimitiveType('int'),
      location,
      null,
      'none',
      'none',
    );
    symbol.value = value;
    return symbol;
  }

  // ------------------------------------------------------------------ types

  private resolveType(node: ast.TypeNode, inParameter = false): CType {
    const cacheable = node.kind === 'struct' || node.kind === 'enum';
    if (cacheable) {
      const cached = this.resolvedTagNodes.get(node);
      if (cached !== undefined) {
        return cached;
      }
    }
    let result: CType;
    switch (node.kind) {
      case 'primitive':
        result = this.resolvePrimitive(node);
        break;
      case 'named':
        result = this.resolveNamed(node);
        break;
      case 'pointer':
        result = this.resolvePointer(node);
        break;
      case 'array':
        result = this.resolveArray(node, inParameter);
        break;
      case 'function':
        result = this.resolveFunction(node);
        break;
      case 'struct':
        result = this.resolveStruct(node);
        break;
      case 'enum':
        result = this.resolveEnum(node);
        break;
      case 'atomic':
        result = this.resolveAtomic(node);
        break;
      case 'invalid':
        result = INVALID_TYPE;
        break;
      default:
        result = INVALID_TYPE;
        break;
    }
    if (cacheable) {
      this.resolvedTagNodes.set(node, result);
    }
    return result;
  }

  private resolvePrimitive(node: ast.PrimitiveTypeNode): CType {
    const qualifiers = node.qualifiers.filter(qualifier => qualifier !== '_Atomic');
    if (node.qualifiers.includes('restrict')) {
      this.error(node.location, "'restrict' requires a pointer type");
    }
    return createPrimitiveType(node.name, qualifiers);
  }

  private resolveNamed(node: ast.NamedTypeNode): CType {
    const symbol = this.lookupSymbol(node.name);
    if (!symbol || symbol.kind !== 'typedef') {
      this.error(node.location, `unknown type name '${node.name}'`);
      return INVALID_TYPE;
    }
    if (node.qualifiers.includes('restrict')) {
      this.error(node.location, "'restrict' requires a pointer type");
    }
    const qualifiers = node.qualifiers.filter(qualifier => qualifier !== '_Atomic');
    return withQualifiers(symbol.type, qualifiers);
  }

  private resolvePointer(node: ast.PointerTypeNode): CType {
    const target = this.resolveType(node.target);
    const atomic = node.qualifiers.includes('_Atomic');
    const qualifiers = node.qualifiers.filter(qualifier => qualifier !== '_Atomic');
    if (node.qualifiers.includes('restrict') && !isObjectType(target)) {
      this.error(node.location, "'restrict' requires a pointer to an object type");
    }
    const pointer = createPointerType(target, qualifiers);
    return atomic ? createAtomicType(pointer) : pointer;
  }

  private resolveArray(node: ast.ArrayTypeNode, inParameter: boolean): CType {
    const element = this.resolveType(node.element);
    if (isFunctionType(element) || isVoidType(element)) {
      this.error(node.location, 'array element type must be a complete object type');
      return INVALID_TYPE;
    }
    if (!isCompleteType(element)) {
      this.error(node.location, 'array element type must be complete');
      return INVALID_TYPE;
    }
    let length: number | null = null;
    if (node.length !== null) {
      const constant = this.evaluateIntegerConstant(node.length);
      if (constant === null) {
        this.error(node.location, 'array bound must be an integer constant expression');
      } else if (constant <= 0n) {
        this.error(node.location, 'array bound must be greater than zero');
      } else if (constant > BigInt(Number.MAX_SAFE_INTEGER)) {
        this.error(node.location, 'array bound is too large');
      } else {
        length = Number(constant);
      }
    }
    if (inParameter && node.parameterStatic) {
      // C11 permits `static` only in parameter arrays; it has no layout effect.
    }
    return createArrayType(element, length);
  }

  private resolveFunction(node: ast.FunctionTypeNode): CType {
    const result = this.resolveType(node.result);
    if (isArrayType(result) || isFunctionType(result)) {
      this.error(node.location, 'function return type must not be an array or function');
    } else if (!isVoidType(result) && !isCompleteType(result)) {
      this.error(node.location, 'function return type must be complete');
    }
    if (node.qualifiers.length > 0) {
      this.error(node.location, 'function types cannot be qualified');
    }
    if (node.variadic) {
      this.unsupported(node.location, 'variadic functions');
    }
    const parameters: CParameter[] = [];
    const names = new Set<string>();
    for (const parameter of node.parameters) {
      const specifiers = this.resolveDeclarationSpecifiers(parameter.specifiers, false);
      let type = specifiers.type;
      if (parameter.declarator !== null) {
        type = this.resolveType(parameter.declarator.type, true);
      }
      if (isArrayType(type)) {
        type = createPointerType(type.element);
      } else if (isFunctionType(type)) {
        type = createPointerType(type);
      }
      if (isVoidType(type)) {
        this.error(parameter.location, "parameter has incomplete type 'void'");
      } else if (!isCompleteType(type)) {
        this.error(parameter.location, 'parameter has incomplete type');
      }
      const name = parameter.declarator?.name ?? null;
      if (name !== null) {
        if (names.has(name)) {
          this.error(parameter.location, `duplicate parameter name '${name}'`);
        }
        names.add(name);
      }
      parameters.push({ name, type });
    }
    return createFunctionType(result, parameters, node.variadic);
  }

  private resolveAtomic(node: ast.AtomicTypeNode): CType {
    const target = this.resolveType(node.target);
    if (!isScalarType(target)) {
      this.error(node.location, '_Atomic supports only scalar and pointer types');
      return INVALID_TYPE;
    }
    const qualifiers = node.qualifiers.filter(qualifier => qualifier !== '_Atomic');
    return createAtomicType(target, qualifiers);
  }

  // ------------------------------------------------------------------- tags

  private resolveStruct(node: ast.StructTypeNode): CType {
    let type: CStructType;
    if (node.tag === null) {
      type = createStructType(null, node.isUnion);
      if (node.members === null) {
        this.error(node.location, 'anonymous aggregate requires a body');
        return INVALID_TYPE;
      }
      this.layoutStruct(type, node);
    } else {
      const current = this.currentTag(node.tag);
      const visible = current ?? this.lookupTag(node.tag);
      if (node.members !== null) {
        if (current && current.kind === 'struct') {
          if (current.isUnion !== node.isUnion) {
            this.error(node.location, `tag '${node.tag}' was declared with a different kind`);
            return INVALID_TYPE;
          }
          if (current.complete) {
            this.error(node.location, `redefinition of '${node.isUnion ? 'union' : 'struct'} ${node.tag}'`);
            return current;
          }
          type = current;
        } else {
          if (current && current.kind === 'enum') {
            this.error(node.location, `tag '${node.tag}' was declared as an enum`);
            return INVALID_TYPE;
          }
          type = createStructType(node.tag, node.isUnion);
          this.scope.tags.set(node.tag, type);
        }
        this.layoutStruct(type, node);
      } else {
        if (visible && visible.kind === 'struct') {
          if (visible.isUnion !== node.isUnion) {
            this.error(node.location, `tag '${node.tag}' was declared with a different kind`);
            return INVALID_TYPE;
          }
          type = visible;
        } else if (visible && visible.kind === 'enum') {
          this.error(node.location, `tag '${node.tag}' was declared as an enum`);
          return INVALID_TYPE;
        } else {
          type = createStructType(node.tag, node.isUnion);
          this.scope.tags.set(node.tag, type);
        }
      }
    }
    const qualifiers = node.qualifiers.filter(qualifier => qualifier !== '_Atomic');
    if (node.qualifiers.includes('restrict')) {
      this.error(node.location, "'restrict' requires a pointer type");
    }
    return withQualifiers(type, qualifiers);
  }

  private layoutStruct(type: CStructType, node: ast.StructTypeNode): void {
    const members: CField[] = [];
    let offset = 0;
    let alignment = 1;
    let maxSize = 0;
    let sawFlexible = false;
    let flexibleIndex = -1;
    let namedMembers = 0;

    for (const member of node.members ?? []) {
      if (member.kind === 'static-assert') {
        this.analyzeStaticAssert(member);
        continue;
      }
      const specifiers = this.resolveDeclarationSpecifiers(member.specifiers, false);
      if (specifiers.storage.length > 0) {
        this.error(member.location, 'struct members cannot have storage classes');
      }
      if (member.declarators.length === 0) {
        const type = specifiers.type;
        if (type.kind === 'struct' && type.tag === null) {
          const memberOffset = this.alignOffset(offset, type.alignment ?? 1);
          members.push({
            name: null,
            type,
            offset: memberOffset,
            anonymous: true,
            location: member.location,
          });
          offset = memberOffset + (type.size ?? 0);
          maxSize = Math.max(maxSize, offset);
          alignment = Math.max(alignment, type.alignment ?? 1);
          continue;
        }
        this.error(member.location, 'expected a field declarator');
        continue;
      }
      for (const declarator of member.declarators) {
        let fieldType = this.resolveType(declarator.type);
        if (isVoidType(fieldType) || isFunctionType(fieldType)) {
          this.error(declarator.location, 'field has an invalid type');
          continue;
        }
        let flexible = false;
        if (isArrayType(fieldType) && fieldType.length === null) {
          flexible = true;
          fieldType = createArrayType(fieldType.element, null, [], true);
          if (type.isUnion) {
            this.error(declarator.location, 'a union cannot contain a flexible array member');
            continue;
          }
        }
        if (!isCompleteType(fieldType) && !flexible) {
          this.error(declarator.location, 'field has incomplete type');
          continue;
        }
        if (flexible) {
          if (sawFlexible) {
            this.error(declarator.location, 'only one flexible array member is allowed');
          }
          sawFlexible = true;
          flexibleIndex = members.length;
        } else {
          namedMembers += 1;
        }
        const fieldAlignment = fieldType.alignment ?? 1;
        const fieldOffset = type.isUnion ? 0 : this.alignOffset(offset, fieldAlignment);
        members.push({
          name: declarator.name,
          type: fieldType,
          offset: fieldOffset,
          anonymous: false,
          location: declarator.location,
        });
        if (type.isUnion) {
          maxSize = Math.max(maxSize, fieldType.size ?? 0);
        } else {
          offset = fieldOffset + (fieldType.size ?? 0);
          maxSize = Math.max(maxSize, offset);
        }
        alignment = Math.max(alignment, fieldAlignment);
      }
    }

    if (sawFlexible && namedMembers === 0) {
      this.error(node.location, 'a flexible array member requires another named member');
    }
    if (flexibleIndex >= 0 && flexibleIndex !== members.length - 1) {
      this.error(node.location, 'a flexible array member must be the last member');
    }
    const finalSize = type.isUnion
      ? this.alignOffset(maxSize, alignment)
      : this.alignOffset(offset, alignment);
    if (finalSize > 0xFFFFFFFF) {
      this.error(node.location, 'aggregate is too large');
    }
    type.members = members;
    type.size = finalSize;
    type.alignment = alignment;
    type.complete = true;

    const seen = new Set<string>();
    for (const field of members) {
      if (field.name !== null) {
        if (seen.has(field.name)) {
          this.error(field.location, `duplicate field name '${field.name}'`);
        }
        seen.add(field.name);
      }
    }
    const promotedNames = new Set<string>();
    const collectNames = (aggregate: CStructType): void => {
      for (const field of aggregate.members) {
        if (field.name !== null) {
          promotedNames.add(field.name);
        }
        if (field.anonymous && field.type.kind === 'struct') {
          collectNames(field.type);
        }
      }
    };
    collectNames(type);
    for (const name of promotedNames) {
      if (!seen.has(name) && findFields(type, name).length > 1) {
        this.error(node.location, `ambiguous promoted field name '${name}'`);
      }
    }
  }

  private resolveEnum(node: ast.EnumTypeNode): CType {
    let type: CEnumType;
    if (node.tag === null) {
      type = createEnumType(null);
      if (node.enumerators === null) {
        this.error(node.location, 'anonymous enum requires a body');
        return INVALID_TYPE;
      }
    } else {
      const current = this.currentTag(node.tag);
      const visible = current ?? this.lookupTag(node.tag);
      if (node.enumerators !== null) {
        if (current && current.kind === 'enum') {
          if (current.complete) {
            this.error(node.location, `redefinition of 'enum ${node.tag}'`);
            return current;
          }
          type = current;
        } else {
          if (current && current.kind === 'struct') {
            this.error(node.location, `tag '${node.tag}' was declared as a struct or union`);
            return INVALID_TYPE;
          }
          type = createEnumType(node.tag);
          this.scope.tags.set(node.tag, type);
        }
        this.layoutEnum(type, node);
      } else {
        if (visible && visible.kind === 'enum') {
          if (!visible.complete) {
            this.error(node.location, `enum '${node.tag}' is incomplete`);
            return INVALID_TYPE;
          }
          type = visible;
        } else if (visible && visible.kind === 'struct') {
          this.error(node.location, `tag '${node.tag}' was declared as a struct or union`);
          return INVALID_TYPE;
        } else {
          this.error(node.location, `enum '${node.tag}' requires a definition`);
          return INVALID_TYPE;
        }
      }
    }
    const qualifiers = node.qualifiers.filter(qualifier => qualifier !== '_Atomic');
    if (node.qualifiers.includes('restrict')) {
      this.error(node.location, "'restrict' requires a pointer type");
    }
    return withQualifiers(type, qualifiers);
  }

  private layoutEnum(type: CEnumType, node: ast.EnumTypeNode): void {
    const enumerators: typed.Symbol[] = [];
    let nextValue = 0n;
    for (const enumerator of node.enumerators ?? []) {
      let value = nextValue;
      if (enumerator.value !== null) {
        const constant = this.evaluateIntegerConstant(enumerator.value);
        if (constant === null) {
          this.error(enumerator.location, 'enumerator value must be an integer constant expression');
        } else {
          value = constant;
        }
      }
      if (value < -2147483648n || value > 2147483647n) {
        this.error(enumerator.location, 'enumerator value does not fit in int');
      }
      const symbol = this.declareEnumConstant(enumerator.name, value, enumerator.location);
      enumerators.push(symbol);
      nextValue = value + 1n;
    }
    type.enumerators = enumerators.map(symbol => ({
      name: symbol.name,
      value: symbol.value ?? 0n,
      location: symbol.location,
    }));
    type.complete = true;
    type.size = 4;
    type.alignment = 4;
  }

  private alignOffset(offset: number, alignment: number): number {
    if (alignment <= 1) {
      return offset;
    }
    return Math.ceil(offset / alignment) * alignment;
  }

  // ------------------------------------------------------ declaration specifiers

  private resolveDeclarationSpecifiers(
    specifiers: ast.DeclarationSpecifiers,
    isBlock: boolean,
  ): DeclarationSpecifiersResult {
    const type = this.resolveType(specifiers.type);
    const storage = specifiers.storage;
    if (storage.length > 1) {
      this.error(specifiers.location, 'multiple storage classes in one declaration');
    }
    if (!isBlock) {
      for (const item of storage) {
        if (item === 'auto' || item === 'register') {
          this.error(specifiers.location, `'${item}' is only valid at block scope`);
        }
      }
    }
    return {
      type,
      storage,
      qualifiers: specifiers.qualifiers,
      inline: specifiers.inline,
      noreturn: specifiers.noreturn,
    };
  }

  private storageClass(
    storage: readonly ast.StorageClass[],
    kind: 'typedef' | 'extern' | 'static' | 'auto' | 'register',
  ): boolean {
    return storage.includes(kind);
  }

  private linkageFor(
    storage: readonly ast.StorageClass[],
    isFileScope: boolean,
  ): typed.Linkage {
    if (this.storageClass(storage, 'typedef')) {
      return 'none';
    }
    if (this.storageClass(storage, 'static')) {
      return isFileScope ? 'internal' : 'none';
    }
    if (this.storageClass(storage, 'extern')) {
      return 'external';
    }
    return isFileScope ? 'external' : 'none';
  }

  private storageDurationFor(
    storage: readonly ast.StorageClass[],
    isFileScope: boolean,
  ): typed.StorageDuration {
    if (this.storageClass(storage, 'typedef')) {
      return 'none';
    }
    if (isFileScope || this.storageClass(storage, 'static')
      || this.storageClass(storage, 'extern')) {
      return 'static';
    }
    return 'automatic';
  }

  // ------------------------------------------------------------- declarations

  private analyzeExternalDeclaration(
    declaration: ast.ExternalDeclaration,
  ): typed.TypedExternalDeclaration | null {
    switch (declaration.kind) {
      case 'function-definition':
        return this.analyzeFunctionDefinition(declaration);
      case 'declaration':
        return this.analyzeDeclaration(declaration, false);
      case 'static-assert':
        return this.analyzeStaticAssert(declaration);
      case 'asm-statement':
        return this.analyzeAsmStatement(declaration);
      default:
        return null;
    }
  }

  private analyzeDeclaration(
    declaration: ast.Declaration,
    isBlock: boolean,
  ): typed.TypedDeclaration | null {
    const specifiers = this.resolveDeclarationSpecifiers(declaration.specifiers, isBlock);
    const typedDeclarators: typed.TypedInitDeclarator[] = [];
    const isTypedef = this.storageClass(specifiers.storage, 'typedef');

    for (const initDeclarator of declaration.declarators) {
      const name = initDeclarator.declarator.name;
      if (name === null) {
        continue;
      }
      let type = this.resolveType(initDeclarator.declarator.type);
      if (isTypedef) {
        if (initDeclarator.initializer !== null) {
          this.error(initDeclarator.location, 'a typedef cannot have an initializer');
        }
        const symbol = this.declareTypedef(name, type, initDeclarator.location);
        typedDeclarators.push({
          declarator: {
            name,
            type,
            symbol,
            location: initDeclarator.declarator.location,
          },
          initializer: null,
          location: initDeclarator.location,
        });
        continue;
      }

      if (isFunctionType(type)) {
        if (initDeclarator.initializer !== null) {
          this.error(initDeclarator.location, 'a function cannot have an initializer');
        }
        if (this.storageClass(specifiers.storage, 'auto')
          || this.storageClass(specifiers.storage, 'register')) {
          this.error(initDeclarator.location, 'a function cannot have automatic storage');
        }
        if (isBlock && this.storageClass(specifiers.storage, 'static')) {
          this.error(initDeclarator.location, 'a block-scope function cannot be static');
        }
        const symbol = this.declareFunction(
          name,
          type,
          specifiers.storage,
          initDeclarator.location,
          false,
          isBlock,
        );
        typedDeclarators.push({
          declarator: {
            name,
            type: symbol.type,
            symbol,
            location: initDeclarator.declarator.location,
          },
          initializer: null,
          location: initDeclarator.location,
        });
        continue;
      }

      const voidObject = isVoidType(type);
      if (voidObject) {
        this.error(initDeclarator.location, "object has incomplete type 'void'");
      }
      if (specifiers.inline) {
        this.error(initDeclarator.location, 'inline is only valid on functions');
      }
      if (specifiers.noreturn) {
        this.error(initDeclarator.location, '_Noreturn is only valid on functions');
      }
      if (this.storageClass(specifiers.storage, 'auto')
        && isFunctionType(type)) {
        this.error(initDeclarator.location, 'a function cannot have automatic storage');
      }
      const symbol = this.declareVariable(
        name,
        type,
        specifiers.storage,
        initDeclarator.location,
        isBlock,
      );
      type = symbol.type;
      let initializer: typed.TypedInitializer | null = null;
      if (initDeclarator.initializer !== null) {
        const blockExtern = this.storageClass(specifiers.storage, 'extern') && isBlock;
        if (blockExtern) {
          this.error(initDeclarator.location, 'block-scope extern declaration cannot have an initializer');
        }
        if (symbol.defined && !isBlock) {
          this.error(initDeclarator.location, `redefinition of '${name}'`);
        }
        const resolved = this.analyzeInitializer(initDeclarator.initializer, type);
        initializer = resolved.initializer;
        type = resolved.type;
        if (!blockExtern) {
          symbol.type = type;
          symbol.defined = true;
        }
      }
      if (isArrayType(type) && type.length === null
        && !this.storageClass(specifiers.storage, 'extern')) {
        this.error(initDeclarator.location, 'array has incomplete type and no initializer');
      } else if (!voidObject && !isCompleteType(type)
        && !this.storageClass(specifiers.storage, 'extern')) {
        this.error(initDeclarator.location, 'object has incomplete type');
      }
      typedDeclarators.push({
        declarator: {
          name,
          type,
          symbol,
          location: initDeclarator.declarator.location,
        },
        initializer,
        location: initDeclarator.location,
      });
    }

    return {
      kind: 'declaration',
      specifiers: {
        type: specifiers.type,
        storage: specifiers.storage,
        qualifiers: specifiers.qualifiers,
        inline: specifiers.inline,
        noreturn: specifiers.noreturn,
      },
      declarators: typedDeclarators,
      location: declaration.location,
    };
  }

  private declareTypedef(
    name: string,
    type: CType,
    location: SourceLocation,
  ): typed.Symbol {
    const existing = this.scope.symbols.get(name);
    if (existing) {
      if (existing.kind === 'typedef' && sameCType(existing.type, type, true)) {
        return existing;
      }
      this.error(location, `redefinition of '${name}' as a different kind of symbol`);
      return existing;
    }
    return this.declareSymbol(name, 'typedef', type, location, 'typedef', 'none', 'none');
  }

  private declareFunction(
    name: string,
    type: CType,
    storage: readonly ast.StorageClass[],
    location: SourceLocation,
    definition: boolean,
    isBlock: boolean,
  ): typed.Symbol {
    if (!isFunctionType(type)) {
      this.error(location, 'internal function declaration error');
      return this.declareSymbol(
        name, 'function', type, location, null, 'none', 'none',
      );
    }
    const current = this.scope.symbols.get(name);
    const outer = current === undefined && isBlock
      ? this.lookupOuterSymbol(name)
      : null;
    const existing = current ?? (outer !== null && outer.linkage !== 'none' ? outer : null);
    const reusedOuter = existing !== null && current === undefined;
    const linkage = this.linkageFor(storage, !isBlock);
    if (existing) {
      if (existing.kind !== 'function') {
        this.error(location, `redefinition of '${name}' as a different kind of symbol`);
        return existing;
      }
      if (!sameCType(existing.type, type)) {
        this.error(location, `conflicting types for '${name}'`);
        return existing;
      }
      if (!reusedOuter && existing.linkage !== 'none' && linkage !== 'none'
        && existing.linkage !== linkage
        && !(existing.linkage === 'internal'
          && !this.storageClass(storage, 'static'))) {
        this.error(location, `conflicting linkage for '${name}'`);
      }
      existing.type = type;
      if (definition) {
        if (existing.defined) {
          this.error(location, `redefinition of function '${name}'`);
        } else {
          existing.defined = true;
        }
      }
      return existing;
    }
    const symbol = this.declareSymbol(
      name,
      'function',
      type,
      location,
      storage[0] ?? null,
      linkage,
      'static',
    );
    symbol.defined = definition;
    return symbol;
  }

  private declareVariable(
    name: string,
    type: CType,
    storage: readonly ast.StorageClass[],
    location: SourceLocation,
    isBlock: boolean,
  ): typed.Symbol {
    const current = this.scope.symbols.get(name);
    const outer = current === undefined && isBlock
      && this.storageClass(storage, 'extern')
      ? this.lookupOuterSymbol(name)
      : null;
    const existing = current ?? (outer !== null && outer.linkage !== 'none' ? outer : null);
    const reusedOuter = existing !== null && current === undefined;
    const linkage = this.linkageFor(storage, !isBlock);
    if (existing) {
      if (existing.kind !== 'variable') {
        this.error(location, `redefinition of '${name}' as a different kind of symbol`);
        return existing;
      }
      if (!reusedOuter && isBlock && !this.storageClass(storage, 'extern')) {
        this.error(location, `redefinition of '${name}'`);
        return existing;
      }
      if (!sameCType(existing.type, type)) {
        if (isArrayType(existing.type) && isArrayType(type)
          && existing.type.length === null
          && sameCType(existing.type.element, type.element)) {
          existing.type = type;
          return existing;
        }
        this.error(location, `conflicting types for '${name}'`);
      }
      if (!reusedOuter && existing.linkage !== 'none' && linkage !== 'none'
        && existing.linkage !== linkage
        && !(existing.linkage === 'internal'
          && this.storageClass(storage, 'extern'))) {
        this.error(location, `conflicting linkage for '${name}'`);
      }
      return existing;
    }
    return this.declareSymbol(
      name,
      'variable',
      type,
      location,
      storage[0] ?? null,
      linkage,
      this.storageDurationFor(storage, !isBlock),
    );
  }

  private analyzeFunctionDefinition(
    definition: ast.FunctionDefinition,
  ): typed.TypedFunctionDefinition | null {
    const specifiers = this.resolveDeclarationSpecifiers(definition.specifiers, false);
    if (this.storageClass(specifiers.storage, 'typedef')) {
      this.error(definition.location, 'a function definition cannot be a typedef');
    }
    if (this.storageClass(specifiers.storage, 'auto')
      || this.storageClass(specifiers.storage, 'register')) {
      this.error(definition.location, 'invalid storage class for a function definition');
    }
    const type = this.resolveType(definition.declarator.type);
    if (!isFunctionType(type)) {
      this.error(definition.location, 'function definition does not declare a function');
      return null;
    }
    const name = definition.declarator.name;
    if (name === null) {
      this.error(definition.location, 'function definition requires a name');
      return null;
    }
    const symbol = this.declareFunction(
      name,
      type,
      specifiers.storage,
      definition.location,
      true,
      false,
    );
    const functionType = type as CFunctionType;
    symbol.type = functionType;

    this.pushScope();
    const parameters: typed.Symbol[] = [];
    for (const parameter of functionType.parameters) {
      if (parameter.name === null) {
        continue;
      }
      const existing = this.scope.symbols.get(parameter.name);
      if (existing) {
        this.error(definition.location, `duplicate parameter name '${parameter.name}'`);
        continue;
      }
      const parameterSymbol = this.declareSymbol(
        parameter.name,
        'parameter',
        parameter.type,
        definition.location,
        null,
        'none',
        'automatic',
      );
      parameterSymbol.defined = true;
      parameters.push(parameterSymbol);
    }
    const previousFunction = this.currentFunction;
    this.currentFunction = {
      symbol,
      returnType: functionType.result,
      labels: new Map(),
      gotos: [],
      breakable: 0,
      continuable: 0,
    };
    const body = this.analyzeCompound(definition.body, false);
    const functionContext = this.currentFunction;
    if (functionContext !== null) {
      for (const pending of functionContext.gotos) {
        if (!functionContext.labels.has(pending.name)) {
          this.error(pending.location, `label '${pending.name}' is not defined`);
        }
      }
    }
    this.currentFunction = previousFunction;
    this.popScope();
    return {
      kind: 'function-definition',
      symbol,
      type: functionType,
      parameters,
      body,
      location: definition.location,
    };
  }

  private analyzeStaticAssert(
    declaration: ast.StaticAssertDeclaration,
  ): typed.TypedStaticAssertDeclaration {
    const expression = this.analyzeExpression(declaration.expression);
    const value = this.integerConstantFromTyped(expression, declaration.location);
    if (value === 0n) {
      this.error(declaration.location, `static assertion failed: ${declaration.message}`);
    }
    return {
      kind: 'static-assert',
      expression,
      message: declaration.message,
      value: value ?? 0n,
      location: declaration.location,
    };
  }

  private integerConstantFromTyped(
    expression: typed.TypedExpression,
    location: SourceLocation,
  ): bigint | null {
    if (expression.constant?.kind === 'integer') {
      return expression.constant.value;
    }
    this.error(location, 'expression is not an integer constant expression');
    return null;
  }

  private evaluateIntegerConstant(expression: ast.Expression): bigint | null {
    if (!this.isIntegerConstantExpression(expression)) {
      return null;
    }
    const typedExpression = this.analyzeExpression(expression);
    if (typedExpression.constant?.kind === 'integer') {
      return typedExpression.constant.value;
    }
    return null;
  }

  private isIntegerConstantExpression(expression: ast.Expression): boolean {
    switch (expression.kind) {
      case 'number-literal': {
        const parsed = parseNumberLiteral(expression.text);
        return !('error' in parsed) && parsed.kind === 'integer';
      }
      case 'character-literal':
        return true;
      case 'identifier': {
        const symbol = this.lookupSymbol(expression.name);
        return symbol?.kind === 'enum-constant';
      }
      case 'unary':
        return (expression.operator === '+' || expression.operator === '-'
          || expression.operator === '~' || expression.operator === '!')
          && this.isIntegerConstantExpression(expression.operand);
      case 'binary':
        return this.isIntegerConstantExpression(expression.left)
          && this.isIntegerConstantExpression(expression.right);
      case 'conditional':
        return this.isIntegerConstantExpression(expression.condition)
          && this.isIntegerConstantExpression(expression.whenTrue)
          && this.isIntegerConstantExpression(expression.whenFalse);
      case 'cast':
        return this.typeNodeIsInteger(expression.type)
          && (this.isIntegerConstantExpression(expression.expression)
            || this.isFloatingLiteral(expression.expression));
      case 'sizeof':
      case 'alignof':
        return true;
      default:
        return false;
    }
  }

  private isFloatingLiteral(expression: ast.Expression): boolean {
    if (expression.kind !== 'number-literal') {
      return false;
    }
    const parsed = parseNumberLiteral(expression.text);
    return !('error' in parsed) && parsed.kind === 'floating';
  }

  private typeNodeIsInteger(type: ast.TypeNode): boolean {
    switch (type.kind) {
      case 'primitive':
        return type.name !== 'void'
          && type.name !== 'float'
          && type.name !== 'double'
          && type.name !== 'long double';
      case 'named': {
        const symbol = this.lookupSymbol(type.name);
        return symbol?.kind === 'typedef' && isIntegerLike(valueType(symbol.type));
      }
      case 'enum':
        return true;
      default:
        return false;
    }
  }

  // -------------------------------------------------------------- expressions

  private invalidExpression(location: SourceLocation): typed.TypedInvalidExpression {
    return {
      kind: 'invalid',
      type: INVALID_TYPE,
      lvalue: false,
      constant: null,
      location,
    };
  }

  private integerConstant(value: bigint, type: CType): typed.ConstantValue {
    return { kind: 'integer', value, type };
  }

  private floatingConstant(value: number, type: CType): typed.ConstantValue {
    return { kind: 'floating', value, type };
  }

  private expressionValueType(expression: typed.TypedExpression): CType {
    return decayType(valueType(expression.type));
  }

  private promoteNumeric(type: CType): CType {
    if (type.kind === 'enum') {
      return createPrimitiveType('int');
    }
    if (type.kind === 'integer') {
      return type.rank < 3 ? createPrimitiveType('int') : type;
    }
    return type;
  }

  private truncateInteger(value: bigint, type: CType): bigint {
    const integer = integerLikeAsInt(valueType(type));
    if (integer === null) {
      return value;
    }
    if (integer.name === '_Bool') {
      return value === 0n ? 0n : 1n;
    }
    const bits = (integer.size ?? 4) * 8;
    const modulus = 1n << BigInt(bits);
    let result = ((value % modulus) + modulus) % modulus;
    if (integer.signed && result >= (1n << BigInt(bits - 1))) {
      result -= modulus;
    }
    return result;
  }

  private constantIsTrue(constant: typed.ConstantValue): boolean {
    return constant.kind === 'integer'
      ? constant.value !== 0n
      : constant.value !== 0;
  }

  private analyzeExpression(expression: ast.Expression): typed.TypedExpression {
    const cached = this.analyzedExpressions.get(expression);
    if (cached !== undefined) {
      return cached;
    }
    let result: typed.TypedExpression;
    switch (expression.kind) {
      case 'identifier':
        result = this.analyzeIdentifierExpression(expression);
        break;
      case 'number-literal':
        result = this.analyzeNumberExpression(expression);
        break;
      case 'string-literal':
        result = this.analyzeStringExpression(expression);
        break;
      case 'character-literal':
        result = this.analyzeCharacterExpression(expression);
        break;
      case 'unary':
        result = this.analyzeUnaryExpression(expression);
        break;
      case 'postfix':
        result = this.analyzePostfixExpression(expression);
        break;
      case 'binary':
        result = this.analyzeBinaryExpression(expression);
        break;
      case 'assignment':
        result = this.analyzeAssignmentExpression(expression);
        break;
      case 'conditional':
        result = this.analyzeConditionalExpression(expression);
        break;
      case 'call':
        result = this.analyzeCallExpression(expression);
        break;
      case 'member':
        result = this.analyzeMemberExpression(expression);
        break;
      case 'subscript':
        result = this.analyzeSubscriptExpression(expression);
        break;
      case 'cast':
        result = this.analyzeCastExpression(expression);
        break;
      case 'sizeof':
        result = this.analyzeSizeofExpression(expression);
        break;
      case 'alignof':
        result = this.analyzeAlignofExpression(expression);
        break;
      case 'compound-literal':
        result = this.analyzeCompoundLiteralExpression(expression);
        break;
      case 'comma':
        result = this.analyzeCommaExpression(expression);
        break;
      case 'invalid':
        result = this.invalidExpression(expression.location);
        break;
    }
    this.analyzedExpressions.set(expression, result);
    return result;
  }

  private analyzeIdentifierExpression(
    expression: ast.IdentifierExpression,
  ): typed.TypedExpression {
    const symbol = this.lookupSymbol(expression.name);
    if (!symbol) {
      this.error(expression.location, `use of undeclared identifier '${expression.name}'`);
      return this.invalidExpression(expression.location);
    }
    if (symbol.kind === 'typedef') {
      this.error(expression.location, `typedef name '${expression.name}' used as an expression`);
      return this.invalidExpression(expression.location);
    }
    if (symbol.kind === 'enum-constant') {
      const value = symbol.value ?? 0n;
      return {
        kind: 'identifier',
        symbol,
        type: createPrimitiveType('int'),
        lvalue: false,
        constant: this.integerConstant(value, createPrimitiveType('int')),
        location: expression.location,
      };
    }
    return {
      kind: 'identifier',
      symbol,
      type: symbol.type,
      lvalue: symbol.kind === 'variable' || symbol.kind === 'parameter',
      constant: null,
      location: expression.location,
    };
  }

  private analyzeNumberExpression(
    expression: ast.NumberLiteralExpression,
  ): typed.TypedExpression {
    const parsed = parseNumberLiteral(expression.text);
    if ('error' in parsed) {
      this.error(expression.location, parsed.error);
      return this.invalidExpression(expression.location);
    }
    const type = createPrimitiveType(parsed.typeName);
    if (parsed.kind === 'integer') {
      return {
        kind: 'number-literal',
        text: expression.text,
        value: parsed.value,
        type,
        lvalue: false,
        constant: this.integerConstant(parsed.value, type),
        location: expression.location,
      };
    }
    return {
      kind: 'number-literal',
      text: expression.text,
      value: parsed.value,
      type,
      lvalue: false,
      constant: this.floatingConstant(parsed.value, type),
      location: expression.location,
    };
  }

  private analyzeStringExpression(
    expression: ast.StringLiteralExpression,
  ): typed.TypedExpression {
    const bytes: number[] = [];
    for (const part of expression.parts) {
      if (part.encoding === 'L' || part.encoding === 'u' || part.encoding === 'U') {
        this.unsupported(expression.location, 'wide characters');
      }
      const decoded = decodeStringLiteral(part.text, part.encoding);
      if ('error' in decoded) {
        this.error(expression.location, decoded.error);
        return this.invalidExpression(expression.location);
      }
      bytes.push(...decoded.bytes);
    }
    const type = createArrayType(createPrimitiveType('char'), bytes.length + 1);
    return {
      kind: 'string-literal',
      value: bytesToDisplayString(bytes),
      bytes,
      type,
      lvalue: true,
      constant: null,
      location: expression.location,
    };
  }

  private analyzeCharacterExpression(
    expression: ast.CharacterLiteralExpression,
  ): typed.TypedExpression {
    if (expression.encoding !== 'none') {
      this.unsupported(expression.location, 'wide characters');
    }
    const decoded = decodeCharacterConstant(expression.text, expression.encoding);
    if ('error' in decoded) {
      this.error(expression.location, decoded.error);
      return this.invalidExpression(expression.location);
    }
    const type = createPrimitiveType('int');
    const value = this.truncateInteger(BigInt(decoded.value), type);
    return {
      kind: 'character-literal',
      value: Number(value),
      type,
      lvalue: false,
      constant: this.integerConstant(value, type),
      location: expression.location,
    };
  }

  private analyzeUnaryExpression(
    expression: ast.UnaryExpression,
  ): typed.TypedExpression {
    const operand = this.analyzeExpression(expression.operand);
    const operator = expression.operator;
    if (operator === '&') {
      if (!operand.lvalue && !isFunctionType(operand.type)) {
        this.error(expression.location, 'cannot take the address of an rvalue');
      }
      if (expression.operand.kind === 'identifier') {
        const symbol = this.lookupSymbol(expression.operand.name);
        if (symbol?.storage === 'register') {
          this.error(expression.location, 'cannot take the address of a register variable');
        }
      }
      if (isVoidType(operand.type) || operand.type.kind === 'invalid') {
        return this.invalidExpression(expression.location);
      }
      return {
        kind: 'unary',
        operator,
        operand,
        type: createPointerType(operand.type),
        lvalue: false,
        constant: null,
        location: expression.location,
      };
    }
    if (operator === '*') {
      const operandType = this.expressionValueType(operand);
      if (!isPointerType(operandType)) {
        this.error(expression.location, 'indirection requires a pointer operand');
        return this.invalidExpression(expression.location);
      }
      if (isVoidType(operandType.target)) {
        this.error(expression.location, 'cannot dereference a void pointer');
        return this.invalidExpression(expression.location);
      }
      return {
        kind: 'unary',
        operator,
        operand,
        type: operandType.target,
        lvalue: !isFunctionType(operandType.target),
        constant: null,
        location: expression.location,
      };
    }
    if (operator === '+' || operator === '-') {
      if (!isArithmeticType(this.expressionValueType(operand))) {
        this.error(expression.location, `unary '${operator}' requires an arithmetic operand`);
        return this.invalidExpression(expression.location);
      }
      const type = this.promoteNumeric(this.expressionValueType(operand));
      let constant: typed.ConstantValue | null = null;
      if (operand.constant !== null) {
        if (operand.constant.kind === 'integer') {
          const value = operator === '-' ? -operand.constant.value : operand.constant.value;
          constant = this.integerConstant(this.truncateInteger(value, type), type);
        } else {
          constant = this.floatingConstant(
            operator === '-' ? -operand.constant.value : operand.constant.value,
            type,
          );
        }
      }
      return {
        kind: 'unary',
        operator,
        operand,
        type,
        lvalue: false,
        constant,
        location: expression.location,
      };
    }
    if (operator === '~') {
      const operandType = this.expressionValueType(operand);
      if (!isIntegerLike(operandType)) {
        this.error(expression.location, "operator '~' requires an integer operand");
        return this.invalidExpression(expression.location);
      }
      const type = this.promoteNumeric(operandType);
      const constant = operand.constant?.kind === 'integer'
        ? this.integerConstant(
          this.truncateInteger(~operand.constant.value, type),
          type,
        )
        : null;
      return {
        kind: 'unary',
        operator,
        operand,
        type,
        lvalue: false,
        constant,
        location: expression.location,
      };
    }
    if (operator === '!') {
      if (!isScalarType(this.expressionValueType(operand))) {
        this.error(expression.location, "operator '!' requires a scalar operand");
        return this.invalidExpression(expression.location);
      }
      const type = createPrimitiveType('int');
      const constant = operand.constant === null
        ? null
        : this.integerConstant(
          this.constantIsTrue(operand.constant) ? 0n : 1n,
          type,
        );
      return {
        kind: 'unary',
        operator,
        operand,
        type,
        lvalue: false,
        constant,
        location: expression.location,
      };
    }
    return this.analyzeIncDec(expression.location, operator, operand, false);
  }

  private analyzePostfixExpression(
    expression: ast.PostfixExpression,
  ): typed.TypedExpression {
    const operand = this.analyzeExpression(expression.operand);
    return this.analyzeIncDec(expression.location, expression.operator, operand, true);
  }

  private analyzeIncDec(
    location: SourceLocation,
    operator: '++' | '--',
    operand: typed.TypedExpression,
    postfix: boolean,
  ): typed.TypedExpression {
    if (!operand.lvalue || !isModifiableLvalue(operand.type)) {
      this.error(location, `operator '${operator}' requires a modifiable lvalue`);
      return this.invalidExpression(location);
    }
    const type = this.expressionValueType(operand);
    if (!isScalarType(type)) {
      this.error(location, `operator '${operator}' requires a scalar operand`);
      return this.invalidExpression(location);
    }
    return {
      kind: postfix ? 'postfix' : 'unary',
      operator,
      operand,
      type: valueType(operand.type),
      lvalue: false,
      constant: null,
      location,
    } as typed.TypedUnaryExpression | typed.TypedPostfixExpression;
  }

  private analyzeBinaryExpression(
    expression: ast.BinaryExpression,
  ): typed.TypedExpression {
    const left = this.analyzeExpression(expression.left);
    const right = this.analyzeExpression(expression.right);
    const operator = expression.operator;
    const leftType = this.expressionValueType(left);
    const rightType = this.expressionValueType(right);

    if (operator === '&&' || operator === '||') {
      if (!isScalarType(leftType) || !isScalarType(rightType)) {
        this.error(expression.location, `operator '${operator}' requires scalar operands`);
        return this.invalidExpression(expression.location);
      }
      const type = createPrimitiveType('int');
      let constant: typed.ConstantValue | null = null;
      if (left.constant !== null) {
        const leftTrue = this.constantIsTrue(left.constant);
        if (operator === '&&' && !leftTrue) {
          constant = this.integerConstant(0n, type);
        } else if (operator === '||' && leftTrue) {
          constant = this.integerConstant(1n, type);
        } else if (right.constant !== null) {
          constant = this.integerConstant(
            this.constantIsTrue(right.constant) ? 1n : 0n,
            type,
          );
        }
      }
      return {
        kind: 'binary',
        operator,
        left,
        right,
        type,
        lvalue: false,
        constant,
        location: expression.location,
      };
    }

    if (operator === '+' || operator === '-') {
      if (isArithmeticType(leftType) && isArithmeticType(rightType)) {
        const type = usualArithmeticType(leftType, rightType);
        return {
          kind: 'binary',
          operator,
          left,
          right,
          type,
          lvalue: false,
          constant: this.foldBinary(
            operator,
            left.constant,
            right.constant,
            type,
            leftType,
            rightType,
          ),
          location: expression.location,
        };
      }
      const leftPointer = isPointerType(leftType) ? leftType : null;
      const rightPointer = isPointerType(rightType) ? rightType : null;
      if (operator === '+' && (leftPointer !== null || rightPointer !== null)) {
        const pointer = leftPointer ?? rightPointer;
        const integer = leftPointer !== null ? rightType : leftType;
        if (pointer === null) {
          return this.invalidExpression(expression.location);
        }
        if (!isIntegerLike(integer)) {
          this.error(expression.location, 'pointer addition requires an integer operand');
          return this.invalidExpression(expression.location);
        }
        if (isFunctionType(pointer.target) || isVoidType(pointer.target)
          || !isCompleteType(pointer.target)) {
          this.error(expression.location, 'pointer arithmetic requires a complete object type');
          return this.invalidExpression(expression.location);
        }
        return {
          kind: 'binary',
          operator,
          left,
          right,
          type: pointer,
          lvalue: false,
          constant: null,
          location: expression.location,
        };
      }
      if (operator === '-' && leftPointer !== null) {
        if (rightPointer !== null) {
          if (!pointerRelationalCompatible(leftPointer, rightPointer)) {
            this.error(
              expression.location,
              'pointer subtraction requires compatible complete object pointers',
            );
            return this.invalidExpression(expression.location);
          }
          return {
            kind: 'binary',
            operator,
            left,
            right,
            type: createPrimitiveType('long'),
            lvalue: false,
            constant: null,
            location: expression.location,
          };
        }
        if (!isIntegerLike(rightType)) {
          this.error(expression.location, 'pointer subtraction requires an integer operand');
          return this.invalidExpression(expression.location);
        }
        if (isFunctionType(leftPointer.target) || isVoidType(leftPointer.target)
          || !isCompleteType(leftPointer.target)) {
          this.error(expression.location, 'pointer arithmetic requires a complete object type');
          return this.invalidExpression(expression.location);
        }
        return {
          kind: 'binary',
          operator,
          left,
          right,
          type: leftPointer,
          lvalue: false,
          constant: null,
          location: expression.location,
        };
      }
      this.error(expression.location, `invalid operands to binary '${operator}'`);
      return this.invalidExpression(expression.location);
    }

    if (operator === '*' || operator === '/' || operator === '%') {
      if (!isArithmeticType(leftType) || !isArithmeticType(rightType)) {
        this.error(expression.location, `binary '${operator}' requires arithmetic operands`);
        return this.invalidExpression(expression.location);
      }
      if (operator === '%' && (!isIntegerLike(leftType) || !isIntegerLike(rightType))) {
        this.error(expression.location, "operator '%' requires integer operands");
        return this.invalidExpression(expression.location);
      }
      const type = usualArithmeticType(leftType, rightType);
      return {
        kind: 'binary',
        operator,
        left,
        right,
        type,
        lvalue: false,
        constant: this.foldBinary(
          operator,
          left.constant,
          right.constant,
          type,
          leftType,
          rightType,
        ),
        location: expression.location,
      };
    }

    if (operator === '<<' || operator === '>>') {
      if (!isIntegerLike(leftType) || !isIntegerLike(rightType)) {
        this.error(expression.location, `binary '${operator}' requires integer operands`);
        return this.invalidExpression(expression.location);
      }
      const type = this.promoteNumeric(leftType);
      return {
        kind: 'binary',
        operator,
        left,
        right,
        type,
        lvalue: false,
        constant: this.foldBinary(
          operator,
          left.constant,
          right.constant,
          type,
          leftType,
          rightType,
        ),
        location: expression.location,
      };
    }

    if (operator === '<' || operator === '>' || operator === '<='
      || operator === '>=' || operator === '==' || operator === '!=') {
      if (isArithmeticType(leftType) && isArithmeticType(rightType)) {
        const type = createPrimitiveType('int');
        return {
          kind: 'binary',
          operator,
          left,
          right,
          type,
          lvalue: false,
          constant: this.foldBinary(
            operator,
            left.constant,
            right.constant,
            type,
            leftType,
            rightType,
          ),
          location: expression.location,
        };
      }
      if (isPointerType(leftType) && isPointerType(rightType)) {
        const equality = operator === '==' || operator === '!=';
        const compatible = equality
          ? pointerEqualityCompatible(leftType, rightType)
          : pointerRelationalCompatible(leftType, rightType);
        if (!compatible) {
          this.error(
            expression.location,
            equality
              ? 'comparison of incompatible pointer types'
              : 'relational comparison requires compatible complete object pointers',
          );
          return this.invalidExpression(expression.location);
        }
        return {
          kind: 'binary',
          operator,
          left,
          right,
          type: createPrimitiveType('int'),
          lvalue: false,
          constant: null,
          location: expression.location,
        };
      }
      if (operator === '==' || operator === '!=') {
        const leftNull = this.isNullPointerExpression(left);
        const rightNull = this.isNullPointerExpression(right);
        if ((isPointerType(leftType) && rightNull)
          || (isPointerType(rightType) && leftNull)) {
          return {
            kind: 'binary',
            operator,
            left,
            right,
            type: createPrimitiveType('int'),
            lvalue: false,
            constant: null,
            location: expression.location,
          };
        }
      }
      this.error(expression.location, `invalid operands to comparison '${operator}'`);
      return this.invalidExpression(expression.location);
    }

    if (operator === '&' || operator === '^' || operator === '|') {
      if (!isIntegerLike(leftType) || !isIntegerLike(rightType)) {
        this.error(expression.location, `binary '${operator}' requires integer operands`);
        return this.invalidExpression(expression.location);
      }
      const type = usualArithmeticType(leftType, rightType);
      return {
        kind: 'binary',
        operator,
        left,
        right,
        type,
        lvalue: false,
        constant: this.foldBinary(
          operator,
          left.constant,
          right.constant,
          type,
          leftType,
          rightType,
        ),
        location: expression.location,
      };
    }

    return this.invalidExpression(expression.location);
  }

  private isNullPointerExpression(expression: typed.TypedExpression): boolean {
    return expression.constant?.kind === 'integer' && expression.constant.value === 0n;
  }

  private convertConstant(
    constant: typed.ConstantValue,
    targetType: CType,
  ): typed.ConstantValue | null {
    const target = valueType(targetType);
    if (isIntegerLike(target)) {
      let value: bigint;
      if (constant.kind === 'integer') {
        value = constant.value;
      } else {
        if (!Number.isFinite(constant.value)) {
          return null;
        }
        value = BigInt(Math.trunc(constant.value));
      }
      return this.integerConstant(this.truncateInteger(value, target), target);
    }
    if (target.kind === 'floating') {
      const value = constant.kind === 'integer'
        ? Number(constant.value)
        : constant.value;
      return this.floatingConstant(
        target.name === 'float' ? Math.fround(value) : value,
        target,
      );
    }
    if (isPointerType(target) && constant.kind === 'integer') {
      return this.integerConstant(BigInt.asUintN(32, constant.value), target);
    }
    return null;
  }

  private foldBinary(
    operator: string,
    left: typed.ConstantValue | null,
    right: typed.ConstantValue | null,
    resultType: CType,
    leftType: CType,
    rightType: CType,
  ): typed.ConstantValue | null {
    if (left === null || right === null) {
      return null;
    }
    const comparison = operator === '==' || operator === '!='
      || operator === '<' || operator === '>' || operator === '<='
      || operator === '>=';
    const shift = operator === '<<' || operator === '>>';
    const operationType = shift
      ? this.promoteNumeric(leftType)
      : usualArithmeticType(leftType, rightType);
    const rightOperationType = shift
      ? this.promoteNumeric(rightType)
      : operationType;
    if (operationType.kind === 'invalid' || rightOperationType.kind === 'invalid') {
      return null;
    }
    const leftValue = this.convertConstant(left, operationType);
    const rightValue = this.convertConstant(right, rightOperationType);
    if (leftValue === null || rightValue === null) {
      return null;
    }
    if (comparison) {
      let result: boolean | null;
      if (leftValue.kind === 'integer' && rightValue.kind === 'integer') {
        result = this.compareInteger(operator, leftValue.value, rightValue.value);
      } else if (leftValue.kind === 'floating' || rightValue.kind === 'floating') {
        result = this.compareNumber(
          operator,
          leftValue.kind === 'integer' ? Number(leftValue.value) : leftValue.value,
          rightValue.kind === 'integer' ? Number(rightValue.value) : rightValue.value,
        );
      } else {
        result = null;
      }
      return result === null
        ? null
        : this.integerConstant(result ? 1n : 0n, resultType);
    }
    if (shift) {
      if (leftValue.kind !== 'integer' || rightValue.kind !== 'integer') {
        return null;
      }
      const bits = BigInt((operationType.size ?? 4) * 8);
      if (rightValue.value < 0n || rightValue.value >= bits) {
        return null;
      }
      const value = operator === '<<'
        ? leftValue.value << rightValue.value
        : leftValue.value >> rightValue.value;
      return this.integerConstant(this.truncateInteger(value, resultType), resultType);
    }
    if (operator === '&' || operator === '^' || operator === '|' || operator === '%') {
      if (leftValue.kind !== 'integer' || rightValue.kind !== 'integer') {
        return null;
      }
      if (operator === '%' && rightValue.value === 0n) {
        return null;
      }
      let value: bigint;
      if (operator === '&') value = leftValue.value & rightValue.value;
      else if (operator === '^') value = leftValue.value ^ rightValue.value;
      else if (operator === '|') value = leftValue.value | rightValue.value;
      else value = leftValue.value % rightValue.value;
      return this.integerConstant(this.truncateInteger(value, resultType), resultType);
    }
    if (leftValue.kind === 'integer' && rightValue.kind === 'integer') {
      let value: bigint;
      if (operator === '+') value = leftValue.value + rightValue.value;
      else if (operator === '-') value = leftValue.value - rightValue.value;
      else if (operator === '*') value = leftValue.value * rightValue.value;
      else if (operator === '/') {
        if (rightValue.value === 0n) return null;
        value = leftValue.value / rightValue.value;
      } else {
        return null;
      }
      return this.integerConstant(this.truncateInteger(value, resultType), resultType);
    }
    const l = leftValue.kind === 'integer' ? Number(leftValue.value) : leftValue.value;
    const r = rightValue.kind === 'integer' ? Number(rightValue.value) : rightValue.value;
    let value: number;
    if (operator === '+') value = l + r;
    else if (operator === '-') value = l - r;
    else if (operator === '*') value = l * r;
    else if (operator === '/') {
      if (r === 0) return null;
      value = l / r;
    } else {
      return null;
    }
    return this.convertConstant(this.floatingConstant(value, operationType), resultType);
  }

  private compareInteger(
    operator: string,
    left: bigint,
    right: bigint,
  ): boolean | null {
    switch (operator) {
      case '==': return left === right;
      case '!=': return left !== right;
      case '<': return left < right;
      case '>': return left > right;
      case '<=': return left <= right;
      case '>=': return left >= right;
      default: return null;
    }
  }

  private compareNumber(
    operator: string,
    left: number,
    right: number,
  ): boolean | null {
    switch (operator) {
      case '==': return left === right;
      case '!=': return left !== right;
      case '<': return left < right;
      case '>': return left > right;
      case '<=': return left <= right;
      case '>=': return left >= right;
      default: return null;
    }
  }

  private analyzeAssignmentExpression(
    expression: ast.AssignmentExpression,
  ): typed.TypedExpression {
    const left = this.analyzeExpression(expression.left);
    const right = this.analyzeExpression(expression.right);
    if (!left.lvalue || !isModifiableLvalue(left.type)) {
      this.error(expression.location, 'left operand of assignment is not a modifiable lvalue');
      return this.invalidExpression(expression.location);
    }
    const target = valueType(left.type);
    if (expression.operator === '=') {
      if (!this.canAssign(target, right)) {
        this.error(
          expression.location,
          `cannot assign '${formatCType(this.expressionValueType(right))}' to '${formatCType(target)}'`,
        );
      }
      return {
        kind: 'assignment',
        operator: expression.operator,
        left,
        right,
        type: target,
        lvalue: false,
        constant: null,
        location: expression.location,
      };
    }
    const operator = expression.operator.slice(0, -1);
    if (operator === '+' || operator === '-') {
      if (isPointerType(target)) {
        if (!isIntegerLike(this.expressionValueType(right))) {
          this.error(expression.location, 'pointer arithmetic requires an integer operand');
        }
        if (isFunctionType(target.target) || isVoidType(target.target)
          || !isCompleteType(target.target)) {
          this.error(
            expression.location,
            'pointer arithmetic requires a complete object type',
          );
        }
      } else if (!isArithmeticType(target)
        || !isArithmeticType(this.expressionValueType(right))) {
        this.error(expression.location, `invalid operands to '${expression.operator}'`);
      }
    } else if (operator === '%' || operator === '&' || operator === '^'
      || operator === '|' || operator === '<<' || operator === '>>') {
      if (!isIntegerLike(target) || !isIntegerLike(this.expressionValueType(right))) {
        this.error(expression.location, `operator '${expression.operator}' requires integer operands`);
      }
    } else if (!isArithmeticType(target)
      || !isArithmeticType(this.expressionValueType(right))) {
      this.error(expression.location, `invalid operands to '${expression.operator}'`);
    }
    return {
      kind: 'assignment',
      operator: expression.operator,
      left,
      right,
      type: target,
      lvalue: false,
      constant: null,
      location: expression.location,
    };
  }

  private canAssign(target: CType, source: typed.TypedExpression): boolean {
    const sourceType = this.expressionValueType(source);
    const normalizedTarget = target.kind === 'atomic' ? target.target : target;
    if (isVoidType(normalizedTarget) || isArrayType(normalizedTarget)
      || isFunctionType(normalizedTarget) || isVoidType(sourceType)) {
      return false;
    }
    if (isIntegerType(normalizedTarget) && normalizedTarget.name === '_Bool'
      && isScalarType(sourceType)) {
      return true;
    }
    if (isArithmeticType(normalizedTarget) && isArithmeticType(sourceType)) {
      return true;
    }
    if (isPointerType(normalizedTarget)) {
      if (isPointerType(sourceType)) {
        return pointerAssignmentCompatible(normalizedTarget, sourceType);
      }
      return this.isNullPointerExpression(source);
    }
    if (sameCType(normalizedTarget, sourceType)) {
      return true;
    }
    if (isStructType(normalizedTarget)) {
      return sameCType(normalizedTarget, sourceType);
    }
    return false;
  }

  private analyzeConditionalExpression(
    expression: ast.ConditionalExpression,
  ): typed.TypedExpression {
    const condition = this.analyzeExpression(expression.condition);
    if (!isScalarType(this.expressionValueType(condition))) {
      this.error(expression.location, 'conditional expression requires a scalar condition');
    }
    const whenTrue = this.analyzeExpression(expression.whenTrue);
    const whenFalse = this.analyzeExpression(expression.whenFalse);
    const trueType = this.expressionValueType(whenTrue);
    const falseType = this.expressionValueType(whenFalse);
    let resultType: CType = INVALID_TYPE;
    if (isArithmeticType(trueType) && isArithmeticType(falseType)) {
      resultType = usualArithmeticType(trueType, falseType);
    } else if (isVoidType(trueType) && isVoidType(falseType)) {
      resultType = createPrimitiveType('void');
    } else if (isStructType(trueType) && isStructType(falseType)
      && sameCType(trueType, falseType)) {
      resultType = trueType;
    } else if (isPointerType(trueType) && isPointerType(falseType)
      && pointerEqualityCompatible(trueType, falseType)) {
      const qualifiers = mergeQualifiers(
        trueType.target.qualifiers,
        falseType.target.qualifiers,
      );
      const target = isVoidType(trueType.target) || isVoidType(falseType.target)
        ? withQualifiers(createPrimitiveType('void'), qualifiers)
        : withQualifiers(trueType.target, qualifiers);
      resultType = createPointerType(target);
    } else if (isPointerType(trueType) && this.isNullPointerExpression(whenFalse)) {
      resultType = trueType;
    } else if (isPointerType(falseType) && this.isNullPointerExpression(whenTrue)) {
      resultType = falseType;
    } else {
      this.error(expression.location, 'incompatible operand types in conditional expression');
    }
    let constant: typed.ConstantValue | null = null;
    if (condition.constant !== null) {
      const selected = this.constantIsTrue(condition.constant) ? whenTrue : whenFalse;
      if (selected.constant !== null) {
        constant = this.convertConstant(selected.constant, resultType);
      }
    }
    return {
      kind: 'conditional',
      condition,
      whenTrue,
      whenFalse,
      type: resultType,
      lvalue: false,
      constant,
      location: expression.location,
    };
  }

  private analyzeCallExpression(
    expression: ast.CallExpression,
  ): typed.TypedExpression {
    if (expression.callee.kind === 'identifier') {
      const builtin = findAtomicBuiltin(expression.callee.name);
      if (builtin !== undefined) {
        return this.analyzeAtomicBuiltinCall(expression, builtin);
      }
    }
    const callee = this.analyzeExpression(expression.callee);
    let functionType: CFunctionType | null = null;
    const calleeType = valueType(callee.type);
    if (isFunctionType(calleeType)) {
      functionType = calleeType;
    } else if (isPointerType(calleeType) && isFunctionType(calleeType.target)) {
      functionType = calleeType.target;
    }
    if (functionType === null) {
      this.error(expression.location, 'called object is not a function');
      return this.invalidExpression(expression.location);
    }
    if (functionType.variadic) {
      this.unsupported(expression.location, 'variadic functions');
    }
    const arguments_ = expression.arguments.map(argument => this.analyzeExpression(argument));
    if (arguments_.length !== functionType.parameters.length) {
      this.error(
        expression.location,
        `function expects ${functionType.parameters.length} argument(s), got ${arguments_.length}`,
      );
    }
    const count = Math.min(arguments_.length, functionType.parameters.length);
    for (let index = 0; index < count; index += 1) {
      if (!this.canAssign(functionType.parameters[index].type, arguments_[index])) {
        this.error(
          arguments_[index].location,
          `cannot convert argument ${index + 1} to '${formatCType(functionType.parameters[index].type)}'`,
        );
      }
    }
    return {
      kind: 'call',
      callee,
      arguments: arguments_,
      functionType,
      type: functionType.result,
      lvalue: false,
      constant: null,
      location: expression.location,
    };
  }

  private analyzeAtomicBuiltinCall(
    expression: ast.CallExpression,
    builtin: AtomicBuiltinSpec,
  ): typed.TypedExpression {
    const arguments_ = expression.arguments.map(argument => (
      this.analyzeExpression(argument)
    ));
    if (arguments_.length !== builtin.arity) {
      this.error(
        expression.location,
        `${builtin.identifier} expects ${builtin.arity} argument(s), `
        + `got ${arguments_.length}`,
      );
      return this.invalidExpression(expression.location);
    }
    const voidType = createPrimitiveType('void');
    const boolType = createPrimitiveType('_Bool');
    if (builtin.operation === 'fence') {
      this.requireMemoryOrderArgument(builtin, arguments_[0]);
      return {
        kind: 'builtin-call',
        builtin: builtin.identifier,
        arguments: arguments_,
        type: voidType,
        lvalue: false,
        constant: null,
        location: expression.location,
      };
    }
    const atomic = this.atomicObjectArgument(builtin, arguments_[0]);
    if (atomic === null) {
      return this.invalidExpression(expression.location);
    }
    const { targetType } = atomic;
    switch (builtin.operation) {
      case 'load':
      case 'is-lock-free':
        this.validateExplicitOrderArguments(builtin, arguments_, 1);
        return {
          kind: 'builtin-call',
          builtin: builtin.identifier,
          arguments: arguments_,
          type: builtin.operation === 'load' ? targetType : boolType,
          lvalue: false,
          constant: null,
          location: expression.location,
        };
      case 'store':
        this.requireAssignableAtomicValue(
          builtin,
          targetType,
          arguments_[1],
          1,
        );
        this.validateExplicitOrderArguments(builtin, arguments_, 2);
        return {
          kind: 'builtin-call',
          builtin: builtin.identifier,
          arguments: arguments_,
          type: voidType,
          lvalue: false,
          constant: null,
          location: expression.location,
        };
      case 'exchange':
        this.requireAssignableAtomicValue(
          builtin,
          targetType,
          arguments_[1],
          1,
        );
        this.validateExplicitOrderArguments(builtin, arguments_, 2);
        return {
          kind: 'builtin-call',
          builtin: builtin.identifier,
          arguments: arguments_,
          type: targetType,
          lvalue: false,
          constant: null,
          location: expression.location,
        };
      case 'compare-exchange': {
        this.requireAssignableAtomicValue(
          builtin,
          targetType,
          arguments_[2],
          2,
        );
        const expectedType = this.expressionValueType(arguments_[1]);
        if (!isPointerType(expectedType)
          || isAtomicType(expectedType.target)
          || isConstType(expectedType.target)
          || !sameCType(valueType(expectedType.target), targetType)) {
          this.error(
            arguments_[1].location,
            `${builtin.identifier} expects a modifiable pointer to `
            + `'${formatCType(targetType)}' as expected value`,
          );
        }
        this.validateExplicitOrderArguments(builtin, arguments_, 3);
        return {
          kind: 'builtin-call',
          builtin: builtin.identifier,
          arguments: arguments_,
          type: boolType,
          lvalue: false,
          constant: null,
          location: expression.location,
        };
      }
      case 'fetch-add':
      case 'fetch-sub':
      case 'fetch-and':
      case 'fetch-or':
      case 'fetch-xor': {
        if (isPointerType(targetType)) {
          if (builtin.operation !== 'fetch-add'
            && builtin.operation !== 'fetch-sub') {
            this.error(
              arguments_[0].location,
              `${builtin.identifier} requires an atomic integer object`,
            );
          } else if (!this.isIntegerExpression(arguments_[1])) {
            this.error(
              arguments_[1].location,
              `${builtin.identifier} on an atomic pointer requires an integer operand`,
            );
          }
        } else {
          this.requireAssignableAtomicValue(
            builtin,
            targetType,
            arguments_[1],
            1,
          );
        }
        this.validateExplicitOrderArguments(builtin, arguments_, 2);
        return {
          kind: 'builtin-call',
          builtin: builtin.identifier,
          arguments: arguments_,
          type: targetType,
          lvalue: false,
          constant: null,
          location: expression.location,
        };
      }
    }
    return this.invalidExpression(expression.location);
  }

  private atomicObjectArgument(
    builtin: AtomicBuiltinSpec,
    argument: typed.TypedExpression,
  ): { readonly targetType: CType } | null {
    const pointerType = this.expressionValueType(argument);
    if (!isPointerType(pointerType) || !isAtomicType(pointerType.target)) {
      this.error(
        argument.location,
        `${builtin.identifier} requires a pointer to an atomic object`,
      );
      return null;
    }
    const targetType = valueType(pointerType.target);
    if (!isScalarType(targetType) || isFloatingType(targetType)
      || (targetType.size !== 1 && targetType.size !== 2
        && targetType.size !== 4 && targetType.size !== 8)) {
      this.unsupported(
        argument.location,
        `atomic operation on '${formatCType(pointerType.target)}'`,
      );
      return null;
    }
    return { targetType };
  }

  private requireAssignableAtomicValue(
    builtin: AtomicBuiltinSpec,
    targetType: CType,
    argument: typed.TypedExpression,
    index: number,
  ): void {
    if (!this.canAssign(targetType, argument)) {
      this.error(
        argument.location,
        `cannot convert argument ${index + 1} of '${builtin.identifier}' `
        + `to '${formatCType(targetType)}'`,
      );
    }
  }

  private validateExplicitOrderArguments(
    builtin: AtomicBuiltinSpec,
    arguments_: readonly typed.TypedExpression[],
    firstOrderIndex: number,
  ): void {
    if (!builtin.explicitOrder) {
      return;
    }
    for (let index = firstOrderIndex; index < arguments_.length; index += 1) {
      if (!this.isIntegerExpression(arguments_[index])) {
        this.error(
          arguments_[index].location,
          `${builtin.identifier} expects a memory_order argument`,
        );
      }
    }
  }

  private requireMemoryOrderArgument(
    builtin: AtomicBuiltinSpec,
    argument: typed.TypedExpression,
  ): void {
    if (!this.isIntegerExpression(argument)) {
      this.error(
        argument.location,
        `${builtin.identifier} expects a memory_order argument`,
      );
    }
  }

  private isIntegerExpression(expression: typed.TypedExpression): boolean {
    const type = this.expressionValueType(expression);
    return isIntegerType(type) || isEnumType(type);
  }

  private analyzeMemberExpression(
    expression: ast.MemberExpression,
  ): typed.TypedExpression {
    const object = this.analyzeExpression(expression.object);
    let aggregate: CStructType | null = null;
    if (expression.arrow) {
      const objectType = this.expressionValueType(object);
      if (!isPointerType(objectType)) {
        this.error(expression.location, "'->' requires a pointer to a struct or union");
        return this.invalidExpression(expression.location);
      }
      if (isStructType(objectType.target)) {
        aggregate = objectType.target;
      } else {
        this.error(expression.location, "'->' requires a pointer to a struct or union");
        return this.invalidExpression(expression.location);
      }
    } else {
      const objectType = valueType(object.type);
      if (isStructType(objectType)) {
        aggregate = objectType;
      } else {
        this.error(expression.location, "'.' requires a struct or union operand");
        return this.invalidExpression(expression.location);
      }
    }
    if (!aggregate.complete) {
      this.error(expression.location, 'member access on an incomplete type');
      return this.invalidExpression(expression.location);
    }
    const fields = findFields(aggregate, expression.name);
    if (fields.length === 0) {
      this.error(expression.location, `no member named '${expression.name}'`);
      return this.invalidExpression(expression.location);
    }
    if (fields.length > 1) {
      this.error(expression.location, `member '${expression.name}' is ambiguous`);
      return this.invalidExpression(expression.location);
    }
    const field = fields[0];
    const fieldType = withQualifiers(field.type, aggregate.qualifiers);
    return {
      kind: 'member',
      object,
      field: { ...field, type: fieldType },
      arrow: expression.arrow,
      type: fieldType,
      lvalue: expression.arrow || object.lvalue,
      constant: null,
      location: expression.location,
    };
  }

  private analyzeSubscriptExpression(
    expression: ast.SubscriptExpression,
  ): typed.TypedExpression {
    const left = this.analyzeExpression(expression.object);
    const right = this.analyzeExpression(expression.index);
    let pointer = this.expressionValueType(left);
    let index = this.expressionValueType(right);
    if (!isPointerType(pointer) && isPointerType(index)) {
      const swap = pointer;
      pointer = index;
      index = swap;
    }
    if (!isPointerType(pointer) || !isIntegerLike(index)) {
      this.error(expression.location, 'subscript requires a pointer and an integer');
      return this.invalidExpression(expression.location);
    }
    if (isVoidType(pointer.target) || isFunctionType(pointer.target)
      || !isCompleteType(pointer.target)) {
      this.error(expression.location, 'subscript requires a pointer to a complete object type');
      return this.invalidExpression(expression.location);
    }
    return {
      kind: 'subscript',
      object: left,
      index: right,
      type: pointer.target,
      lvalue: true,
      constant: null,
      location: expression.location,
    };
  }

  private analyzeCastExpression(
    expression: ast.CastExpression,
  ): typed.TypedExpression {
    const targetType = this.resolveType(expression.type);
    const operand = this.analyzeExpression(expression.expression);
    const sourceType = this.expressionValueType(operand);
    if (isVoidType(targetType)) {
      return {
        kind: 'cast',
        targetType,
        expression: operand,
        type: targetType,
        lvalue: false,
        constant: null,
        location: expression.location,
      };
    }
    if (isAtomicType(targetType)) {
      this.error(expression.location, 'cannot cast to an atomic type');
      return this.invalidExpression(expression.location);
    }
    if (isArrayType(targetType) || isFunctionType(targetType)
      || isStructType(targetType)) {
      this.error(expression.location, 'cast target must be a scalar or void type');
      return this.invalidExpression(expression.location);
    }
    if (!isScalarType(sourceType)) {
      this.error(expression.location, 'cast operand must have scalar type');
      return this.invalidExpression(expression.location);
    }
    if (isPointerType(targetType) && isPointerType(sourceType)) {
      if (isFunctionType(targetType.target) !== isFunctionType(sourceType.target)) {
        this.error(expression.location, 'cannot convert between function and object pointers');
        return this.invalidExpression(expression.location);
      }
    } else if (isPointerType(targetType) && !isIntegerLike(sourceType)) {
      this.error(expression.location, 'pointer cast requires an integer or pointer operand');
      return this.invalidExpression(expression.location);
    } else if (isPointerType(sourceType) && !isIntegerLike(targetType)) {
      this.error(expression.location, 'pointer can only be cast to an integer or pointer');
      return this.invalidExpression(expression.location);
    } else if (!isArithmeticType(targetType) && !isPointerType(targetType)) {
      this.error(expression.location, 'invalid cast target');
      return this.invalidExpression(expression.location);
    }
    const constant = operand.constant === null
      ? null
      : this.convertConstant(operand.constant, targetType);
    return {
      kind: 'cast',
      targetType,
      expression: operand,
      type: targetType,
      lvalue: false,
      constant,
      location: expression.location,
    };
  }

  private analyzeSizeofExpression(
    expression: ast.SizeofExpression,
  ): typed.TypedExpression {
    let operandType: CType;
    let operandExpression: typed.TypedExpression | null = null;
    if (expression.operandType !== null) {
      operandType = this.resolveType(expression.operandType);
    } else if (expression.expression !== null) {
      operandExpression = this.analyzeExpression(expression.expression);
      operandType = operandExpression.type;
    } else {
      this.error(expression.location, 'sizeof requires an operand');
      return this.invalidExpression(expression.location);
    }
    if (isFunctionType(operandType) || isVoidType(operandType)) {
      this.error(expression.location, 'sizeof operand must be a complete object type');
      return this.invalidExpression(expression.location);
    }
    if (!isCompleteType(operandType)) {
      this.error(expression.location, 'sizeof operand has incomplete type');
      return this.invalidExpression(expression.location);
    }
    const size = operandType.size;
    if (size === null) {
      this.error(expression.location, 'sizeof operand has no size');
      return this.invalidExpression(expression.location);
    }
    const type = createPrimitiveType('unsigned long');
    return {
      kind: 'sizeof',
      value: size,
      operandType: expression.operandType !== null ? operandType : null,
      expression: operandExpression,
      type,
      lvalue: false,
      constant: this.integerConstant(BigInt(size), type),
      location: expression.location,
    };
  }

  private analyzeAlignofExpression(
    expression: ast.AlignofExpression,
  ): typed.TypedExpression {
    const operandType = this.resolveType(expression.type);
    if (isFunctionType(operandType) || isVoidType(operandType)
      || !isCompleteType(operandType)) {
      this.error(expression.location, '_Alignof requires a complete object type');
      return this.invalidExpression(expression.location);
    }
    const alignment = operandType.alignment;
    if (alignment === null) {
      this.error(expression.location, '_Alignof operand has no alignment');
      return this.invalidExpression(expression.location);
    }
    const type = createPrimitiveType('unsigned long');
    return {
      kind: 'alignof',
      value: alignment,
      operandType,
      type,
      lvalue: false,
      constant: this.integerConstant(BigInt(alignment), type),
      location: expression.location,
    };
  }

  private analyzeCompoundLiteralExpression(
    expression: ast.CompoundLiteralExpression,
  ): typed.TypedExpression {
    let literalType = this.resolveType(expression.type);
    if (isVoidType(literalType) || isFunctionType(literalType)) {
      this.error(expression.location, 'compound literal requires an object type');
      return this.invalidExpression(expression.location);
    }
    const resolved = this.analyzeInitializer(expression.initializer, literalType);
    literalType = resolved.type;
    if (!isCompleteType(literalType)) {
      this.error(expression.location, 'compound literal has incomplete type');
      return this.invalidExpression(expression.location);
    }
    return {
      kind: 'compound-literal',
      literalType,
      initializer: resolved.initializer,
      type: literalType,
      lvalue: true,
      constant: null,
      location: expression.location,
    };
  }

  private analyzeCommaExpression(
    expression: ast.CommaExpression,
  ): typed.TypedExpression {
    const left = this.analyzeExpression(expression.left);
    const right = this.analyzeExpression(expression.right);
    return {
      kind: 'comma',
      left,
      right,
      type: this.expressionValueType(right),
      lvalue: false,
      constant: null,
      location: expression.location,
    };
  }

  // --------------------------------------------------------------- statements

  private analyzeCompound(
    statement: ast.CompoundStatement,
    pushScope = true,
  ): typed.TypedCompoundStatement {
    if (pushScope) {
      this.pushScope();
    }
    const items: typed.TypedStatement[] = [];
    for (const item of statement.items) {
      items.push(this.analyzeStatement(item));
    }
    if (pushScope) {
      this.popScope();
    }
    return {
      kind: 'compound-statement',
      items,
      location: statement.location,
    };
  }

  private analyzeStatement(statement: ast.Statement): typed.TypedStatement {
    switch (statement.kind) {
      case 'compound-statement':
        return this.analyzeCompound(statement);
      case 'expression-statement':
        return {
          kind: 'expression-statement',
          expression: this.analyzeExpression(statement.expression),
          location: statement.location,
        };
      case 'empty-statement':
        return { kind: 'empty-statement', location: statement.location };
      case 'if-statement': {
        const condition = this.analyzeExpression(statement.condition);
        if (!isScalarType(this.expressionValueType(condition))) {
          this.error(statement.condition.location, 'if condition must have scalar type');
        }
        return {
          kind: 'if-statement',
          condition,
          thenBranch: this.analyzeStatement(statement.thenBranch),
          elseBranch: statement.elseBranch === null
            ? null
            : this.analyzeStatement(statement.elseBranch),
          location: statement.location,
        };
      }
      case 'switch-statement': {
        const expression = this.analyzeExpression(statement.expression);
        const expressionType = this.expressionValueType(expression);
        if (!isIntegerLike(expressionType)) {
          this.error(statement.expression.location, 'switch expression must have integer type');
        }
        const context: SwitchContext = {
          expressionType: this.promoteNumeric(expressionType),
          cases: new Map(),
          defaultSeen: false,
        };
        this.switchStack.push(context);
        if (this.currentFunction !== null) {
          this.currentFunction.breakable += 1;
        }
        const body = this.analyzeStatement(statement.body);
        if (this.currentFunction !== null) {
          this.currentFunction.breakable -= 1;
        }
        this.switchStack.pop();
        return {
          kind: 'switch-statement',
          expression,
          body,
          location: statement.location,
        };
      }
      case 'while-statement': {
        const condition = this.analyzeExpression(statement.condition);
        if (!isScalarType(this.expressionValueType(condition))) {
          this.error(statement.condition.location, 'while condition must have scalar type');
        }
        if (this.currentFunction !== null) {
          this.currentFunction.breakable += 1;
          this.currentFunction.continuable += 1;
        }
        const body = this.analyzeStatement(statement.body);
        if (this.currentFunction !== null) {
          this.currentFunction.breakable -= 1;
          this.currentFunction.continuable -= 1;
        }
        return {
          kind: 'while-statement',
          condition,
          body,
          location: statement.location,
        };
      }
      case 'do-while-statement': {
        if (this.currentFunction !== null) {
          this.currentFunction.breakable += 1;
          this.currentFunction.continuable += 1;
        }
        const body = this.analyzeStatement(statement.body);
        if (this.currentFunction !== null) {
          this.currentFunction.breakable -= 1;
          this.currentFunction.continuable -= 1;
        }
        const condition = this.analyzeExpression(statement.condition);
        if (!isScalarType(this.expressionValueType(condition))) {
          this.error(statement.condition.location, 'do-while condition must have scalar type');
        }
        return {
          kind: 'do-while-statement',
          body,
          condition,
          location: statement.location,
        };
      }
      case 'for-statement': {
        this.pushScope();
        let init: typed.TypedDeclaration | typed.TypedExpression | null = null;
        if (statement.init !== null) {
          if (statement.init.kind === 'declaration') {
            for (const storage of statement.init.specifiers.storage) {
              if (storage === 'static' || storage === 'extern' || storage === 'typedef') {
                this.error(
                  statement.init.location,
                  `'${storage}' is not valid in a for declaration`,
                );
              }
            }
            init = this.analyzeDeclaration(statement.init, true);
          } else {
            init = this.analyzeExpression(statement.init);
          }
        }
        let condition: typed.TypedExpression | null = null;
        if (statement.condition !== null) {
          condition = this.analyzeExpression(statement.condition);
          if (!isScalarType(this.expressionValueType(condition))) {
            this.error(statement.condition.location, 'for condition must have scalar type');
          }
        }
        const post = statement.post === null
          ? null
          : this.analyzeExpression(statement.post);
        if (this.currentFunction !== null) {
          this.currentFunction.breakable += 1;
          this.currentFunction.continuable += 1;
        }
        const body = this.analyzeStatement(statement.body);
        if (this.currentFunction !== null) {
          this.currentFunction.breakable -= 1;
          this.currentFunction.continuable -= 1;
        }
        this.popScope();
        return {
          kind: 'for-statement',
          init,
          condition,
          post,
          body,
          location: statement.location,
        };
      }
      case 'goto-statement': {
        if (this.currentFunction === null) {
          this.error(statement.location, 'goto is only valid inside a function');
        } else {
          this.currentFunction.gotos.push({
            name: statement.label,
            location: statement.location,
          });
        }
        return {
          kind: 'goto-statement',
          label: statement.label,
          location: statement.location,
        };
      }
      case 'continue-statement':
        if (this.currentFunction === null || this.currentFunction.continuable === 0) {
          this.error(statement.location, 'continue statement not within a loop');
        }
        return { kind: 'continue-statement', location: statement.location };
      case 'break-statement':
        if (this.currentFunction === null || this.currentFunction.breakable === 0) {
          this.error(statement.location, 'break statement not within a loop or switch');
        }
        return { kind: 'break-statement', location: statement.location };
      case 'return-statement':
        return this.analyzeReturnStatement(statement);
      case 'labeled-statement': {
        if (this.currentFunction === null) {
          this.error(statement.location, 'label is only valid inside a function');
        } else if (this.currentFunction.labels.has(statement.label)) {
          this.error(statement.location, `duplicate label '${statement.label}'`);
        } else {
          this.currentFunction.labels.set(statement.label, statement.location);
        }
        return {
          kind: 'labeled-statement',
          label: statement.label,
          statement: this.analyzeStatement(statement.statement),
          location: statement.location,
        };
      }
      case 'case-statement': {
        const context = this.switchStack[this.switchStack.length - 1] ?? null;
        if (context === null) {
          this.error(statement.location, 'case label is only valid inside a switch');
        }
        const value = this.evaluateIntegerConstant(statement.expression);
        let converted = 0n;
        if (value === null) {
          this.error(statement.expression.location, 'case value must be an integer constant expression');
        } else if (context !== null) {
          converted = this.truncateInteger(value, context.expressionType);
          const key = converted.toString();
          if (context.cases.has(key)) {
            this.error(statement.location, `duplicate case value '${converted.toString()}'`);
          } else {
            context.cases.set(key, statement.location);
          }
        }
        return {
          kind: 'case-statement',
          expression: this.analyzeExpression(statement.expression),
          value: converted,
          statement: this.analyzeStatement(statement.statement),
          location: statement.location,
        };
      }
      case 'default-statement': {
        const context = this.switchStack[this.switchStack.length - 1] ?? null;
        if (context === null) {
          this.error(statement.location, 'default label is only valid inside a switch');
        } else if (context.defaultSeen) {
          this.error(statement.location, 'multiple default labels in one switch');
        } else {
          context.defaultSeen = true;
        }
        return {
          kind: 'default-statement',
          statement: this.analyzeStatement(statement.statement),
          location: statement.location,
        };
      }
      case 'asm-statement':
        return this.analyzeAsmStatement(statement);
      case 'static-assert':
        return this.analyzeStaticAssert(statement);
      case 'declaration': {
        const declaration = this.analyzeDeclaration(statement, true);
        if (declaration !== null) {
          return declaration;
        }
        return { kind: 'empty-statement', location: statement.location };
      }
    }
  }

  private analyzeReturnStatement(
    statement: ast.ReturnStatement,
  ): typed.TypedReturnStatement {
    const expression = statement.expression === null
      ? null
      : this.analyzeExpression(statement.expression);
    const functionContext = this.currentFunction;
    if (functionContext === null) {
      this.error(statement.location, 'return statement outside a function');
      return {
        kind: 'return-statement',
        expression,
        location: statement.location,
      };
    }
    if (expression === null) {
      if (!isVoidType(functionContext.returnType)) {
        this.error(statement.location, 'non-void function must return a value');
      }
    } else if (isVoidType(functionContext.returnType)) {
      this.error(statement.location, 'void function must not return a value');
    } else if (!this.canAssign(functionContext.returnType, expression)) {
      this.error(
        statement.location,
        `cannot return '${formatCType(this.expressionValueType(expression))}' from a function returning '${formatCType(functionContext.returnType)}'`,
      );
    }
    return {
      kind: 'return-statement',
      expression,
      location: statement.location,
    };
  }

  // ---------------------------------------------------------------- inline asm

  private decodeAsmString(text: string, location: SourceLocation): string | null {
    const decoded = decodeStringLiteral(text, 'none');
    if ('error' in decoded) {
      this.error(location, decoded.error);
      return null;
    }
    return bytesToDisplayString(decoded.bytes);
  }

  private analyzeAsmOperand(
    operand: ast.AsmOperand,
    output: boolean,
  ): typed.TypedAsmOperand | null {
    if (operand.expression === null) {
      this.error(operand.location, 'asm operand requires an expression');
      return null;
    }
    const expression = this.analyzeExpression(operand.expression);
    const constraintText = this.decodeAsmString(operand.constraint, operand.location);
    if (constraintText === null) {
      return null;
    }
    let constraint = constraintText;
    let modifier = '';
    if (constraint.startsWith('=') || constraint.startsWith('+')) {
      modifier = constraint[0];
      constraint = constraint.slice(1);
    }
    if (!output && modifier !== '') {
      this.error(operand.location, 'input operands cannot use an output modifier');
    }
    if (constraint !== 'r' && constraint !== 'm' && constraint !== 'i') {
      this.error(operand.location, `unsupported asm constraint '${constraintText}'`);
      return null;
    }
    if (output) {
      if (constraint === 'i') {
        this.error(operand.location, 'output operands cannot use the immediate constraint');
      }
      if (!expression.lvalue || !isModifiableLvalue(expression.type)) {
        this.error(operand.location, 'asm output must be a modifiable lvalue');
      }
      if (constraint === 'r' && !isScalarType(this.expressionValueType(expression))) {
        this.error(operand.location, 'asm register output must be scalar');
      }
    } else if (constraint === 'i') {
      if (operand.expression === null
        || !this.isIntegerConstantExpression(operand.expression)
        || expression.constant?.kind !== 'integer') {
        this.error(operand.location, 'asm immediate input requires an integer constant expression');
      }
    } else if (constraint === 'm') {
      if (!expression.lvalue) {
        this.error(operand.location, 'asm memory input requires an lvalue');
      }
    } else if (!isScalarType(this.expressionValueType(expression))) {
      this.error(operand.location, 'asm register input must be scalar');
    }
    return {
      kind: 'asm-operand',
      name: operand.name,
      constraint: `${modifier}${constraint}`,
      expression,
      location: operand.location,
    };
  }

  private analyzeAsmStatement(statement: ast.AsmStatement): typed.TypedAsmStatement {
    if (statement.inline) {
      this.unsupported(statement.location, 'asm inline');
    }
    if (statement.gotoLabels.length > 0) {
      this.unsupported(statement.location, 'asm goto');
    }
    const template = this.decodeAsmString(statement.template, statement.location);
    const outputs: typed.TypedAsmOperand[] = [];
    for (const operand of statement.outputs) {
      const analyzed = this.analyzeAsmOperand(operand, true);
      if (analyzed !== null) {
        outputs.push(analyzed);
      }
    }
    const inputs: typed.TypedAsmOperand[] = [];
    for (const operand of statement.inputs) {
      const analyzed = this.analyzeAsmOperand(operand, false);
      if (analyzed !== null) {
        inputs.push(analyzed);
      }
    }
    const clobbers: string[] = [];
    for (const clobber of statement.clobbers) {
      const decoded = this.decodeAsmString(clobber, statement.location);
      if (decoded !== null) {
        clobbers.push(decoded);
      }
    }
    return {
      kind: 'asm-statement',
      volatile: statement.volatile,
      inline: statement.inline,
      template: template ?? '',
      outputs,
      inputs,
      clobbers,
      gotoLabels: statement.gotoLabels,
      location: statement.location,
    };
  }

  // -------------------------------------------------------------- initializers

  private analyzeInitializer(
    initializer: ast.Initializer,
    targetType: CType,
  ): ResolvedInitializer {
    const targetObject = valueType(targetType);
    if (isArrayType(targetObject) && targetObject.flexible) {
      this.error(initializer.location, 'flexible array member cannot be initialized');
      return {
        initializer: {
          kind: 'expression-initializer',
          designators: [],
          targetType,
          expression: this.invalidExpression(initializer.location),
          location: initializer.location,
        },
        type: targetType,
      };
    }
    if (initializer.designators.length > 0) {
      return this.analyzeDesignatedInitializer(
        initializer,
        targetType,
        initializer.designators,
      );
    }
    if (initializer.kind === 'expression-initializer') {
      if (isArrayType(targetType)
        && initializer.expression.kind === 'string-literal'
        && this.isCharacterArray(targetType)) {
        return this.analyzeStringInitializer(initializer, targetType);
      }
      const expression = this.analyzeExpression(initializer.expression);
      if (!this.canAssignInitializer(targetType, expression)) {
        this.error(
          initializer.location,
          `cannot initialize '${formatCType(targetType)}' with '${formatCType(this.expressionValueType(expression))}'`,
        );
      }
      return {
        initializer: {
          kind: 'expression-initializer',
          designators: [],
          targetType,
          expression,
          location: initializer.location,
        },
        type: targetType,
      };
    }
    return this.analyzeBracedInitializer(initializer, targetType);
  }

  private canAssignInitializer(
    targetType: CType,
    expression: typed.TypedExpression,
  ): boolean {
    if (isArrayType(targetType)) {
      return false;
    }
    return this.canAssign(targetType, expression);
  }

  private isCharacterArray(type: CArrayType): boolean {
    const element = valueType(type.element);
    return isIntegerType(element)
      && (element.name === 'char'
        || element.name === 'signed char'
        || element.name === 'unsigned char');
  }

  /**
   * True when one initializer expression already represents the whole target
   * aggregate, so brace elision must not descend into its first subobject.
   */
  private isDirectAggregateInitializer(
    expression: ast.Expression,
    targetType: CType,
  ): boolean {
    const sourceType = valueType(this.analyzeExpression(expression).type);
    if (isArrayType(targetType) && expression.kind === 'string-literal'
      && this.isCharacterArray(targetType)) {
      return true;
    }
    if (isStructType(targetType) && isStructType(sourceType)) {
      return sameCType(sourceType, targetType);
    }
    if (isArrayType(targetType) && isArrayType(sourceType)) {
      return sameCType(sourceType, targetType);
    }
    return false;
  }

  /**
   * Counts the initializer items consumed by one brace-elided aggregate. The
   * count is not the number of fields: a string literal initializes a whole
   * character array, a compatible aggregate expression initializes a whole
   * aggregate, and nested aggregates consume their own items recursively.
   */
  private elidedItemCount(
    list: ast.ListInitializer,
    start: number,
    targetType: CType,
  ): number | null {
    if (start >= list.items.length) {
      return null;
    }
    const item = list.items[start];
    if (item.designators.length > 0) {
      return null;
    }
    if (item.kind === 'list-initializer') {
      return 1;
    }
    const target = valueType(targetType);
    if (!isArrayType(target) && !isStructType(target)) {
      return 1;
    }
    if (this.isDirectAggregateInitializer(item.expression, target)) {
      return 1;
    }
    if (isArrayType(target)) {
      if (target.length === null) {
        return null;
      }
      let count = 0;
      for (let index = 0; index < target.length; index += 1) {
        const child = this.elidedItemCount(list, start + count, target.element);
        if (child === null || child <= 0) {
          break;
        }
        count += child;
        if (start + count >= list.items.length) {
          break;
        }
      }
      return count > 0 ? count : null;
    }
    if (target.isUnion) {
      if (target.members.length === 0) {
        return null;
      }
      return this.elidedItemCount(list, start, target.members[0].type);
    }
    let count = 0;
    for (const member of target.members) {
      if (isArrayType(member.type) && member.type.length === null) {
        continue;
      }
      const child = this.elidedItemCount(list, start + count, member.type);
      if (child === null || child <= 0) {
        break;
      }
      count += child;
      if (start + count >= list.items.length) {
        break;
      }
    }
    return count > 0 ? count : null;
  }

  /**
   * C11 brace elision: when an aggregate subobject is initialized without
   * braces, consume as many following initializer items as that subobject
   * needs. A nested brace group still counts as a single item.
   */
  private gatherElidedInitializer(
    list: ast.ListInitializer,
    start: number,
    targetType: CType,
  ): { readonly initializer: ast.ListInitializer; readonly next: number } | null {
    const count = this.elidedItemCount(list, start, targetType);
    if (count === null || count <= 0) {
      return null;
    }
    const items = list.items.slice(start, start + count);
    return {
      initializer: {
        kind: 'list-initializer',
        designators: [],
        items,
        location: items[0].location,
      },
      next: start + count,
    };
  }

  private analyzeStringInitializer(
    initializer: ast.ExpressionInitializer,
    targetType: CArrayType,
  ): ResolvedInitializer {
    const expression = this.analyzeExpression(initializer.expression);
    const length = expression.kind === 'string-literal' ? expression.bytes.length : 0;
    let finalType: CArrayType = targetType;
    if (targetType.length === null) {
      finalType = createArrayType(targetType.element, length + 1);
    } else if (targetType.length < length) {
      this.error(
        initializer.location,
        `string literal is too long for '${formatCType(targetType)}'`,
      );
    }
    return {
      initializer: {
        kind: 'expression-initializer',
        designators: [],
        targetType: finalType,
        expression,
        location: initializer.location,
      },
      type: finalType,
    };
  }

  private analyzeBracedInitializer(
    initializer: ast.ListInitializer,
    targetType: CType,
  ): ResolvedInitializer {
    if (isArrayType(targetType)) {
      return this.analyzeArrayInitializer(initializer, targetType);
    }
    if (isStructType(targetType)) {
      return targetType.isUnion
        ? this.analyzeUnionInitializer(initializer, targetType)
        : this.analyzeStructInitializer(initializer, targetType);
    }
    if (isVoidType(targetType) || isFunctionType(targetType) || !isObjectType(targetType)) {
      this.error(initializer.location, 'initializer target is not an object type');
      return {
        initializer: {
          kind: 'list-initializer',
          designators: [],
          targetType,
          items: [],
          location: initializer.location,
        },
        type: targetType,
      };
    }
    if (initializer.items.length === 0) {
      this.error(initializer.location, 'scalar initializer must have one element');
    } else if (initializer.items.length !== 1) {
      this.error(initializer.location, 'scalar initializer must have exactly one element');
    }
    const items: typed.TypedInitializer[] = [];
    if (initializer.items.length > 0) {
      const item = initializer.items[0];
      if (item.designators.length > 0) {
        this.error(item.location, 'scalar initializer cannot use designators');
      } else if (item.kind === 'list-initializer') {
        this.error(item.location, 'scalar initializer cannot contain a nested list');
      } else {
        const resolved = this.analyzeInitializer(item, targetType);
        items.push(resolved.initializer);
      }
    }
    return {
      initializer: {
        kind: 'list-initializer',
        designators: [],
        targetType,
        items,
        location: initializer.location,
      },
      type: targetType,
    };
  }

  private analyzeArrayInitializer(
    initializer: ast.ListInitializer,
    targetType: CArrayType,
  ): ResolvedInitializer {
    if (initializer.items.length === 0) {
      this.error(initializer.location, 'array initializer has no elements');
    }
    if (initializer.items.length === 1
      && initializer.items[0].designators.length === 0
      && initializer.items[0].kind === 'expression-initializer'
      && initializer.items[0].expression.kind === 'string-literal'
      && this.isCharacterArray(targetType)) {
      return this.analyzeStringInitializer(initializer.items[0], targetType);
    }
    const items: typed.TypedInitializer[] = [];
    let index = 0;
    let maxIndex = -1;
    for (let sourceIndex = 0; sourceIndex < initializer.items.length; sourceIndex += 1) {
      const source = initializer.items[sourceIndex];
      if (source.designators.length > 0) {
        const first = source.designators[0];
        if (first.kind !== 'array-designator') {
          this.error(first.location, 'array initializer requires an array designator');
          continue;
        }
        const constant = this.evaluateIntegerConstant(first.index);
        if (constant === null) {
          this.error(first.location, 'array designator requires an integer constant expression');
          continue;
        }
        if (constant < 0n || constant > BigInt(Number.MAX_SAFE_INTEGER)) {
          this.error(first.location, 'array designator is out of range');
          continue;
        }
        const value = Number(constant);
        if (targetType.length !== null && value >= targetType.length) {
          this.error(first.location, 'array designator exceeds the array bound');
        }
        const rest = source.designators.slice(1);
        const resolved = this.analyzeDesignatedInitializer(
          { ...source, designators: [] },
          targetType.element,
          rest,
        );
        items.push({
          ...resolved.initializer,
          designators: [
            { kind: 'array', index: constant, location: first.location },
            ...resolved.initializer.designators,
          ],
        });
        index = value + 1;
        maxIndex = Math.max(maxIndex, value);
        continue;
      }
      if (targetType.length !== null && index >= targetType.length) {
        this.error(source.location, 'excess elements in array initializer');
        break;
      }
      const elementType = targetType.element;
      if (source.kind === 'expression-initializer'
        && (isArrayType(elementType) || isStructType(elementType))
        && !this.isDirectAggregateInitializer(source.expression, elementType)) {
        const gathered = this.gatherElidedInitializer(
          initializer,
          sourceIndex,
          elementType,
        );
        if (gathered !== null) {
          const resolved = this.analyzeInitializer(gathered.initializer, elementType);
          items.push(resolved.initializer);
          maxIndex = Math.max(maxIndex, index);
          index += 1;
          sourceIndex = gathered.next - 1;
          continue;
        }
      }
      const resolved = this.analyzeInitializer(source, targetType.element);
      items.push(resolved.initializer);
      maxIndex = Math.max(maxIndex, index);
      index += 1;
    }
    const finalType = targetType.length === null
      ? createArrayType(targetType.element, maxIndex + 1)
      : targetType;
    return {
      initializer: {
        kind: 'list-initializer',
        designators: [],
        targetType: finalType,
        items,
        location: initializer.location,
      },
      type: finalType,
    };
  }

  private analyzeStructInitializer(
    initializer: ast.ListInitializer,
    targetType: CStructType,
  ): ResolvedInitializer {
    if (initializer.items.length === 0) {
      this.error(initializer.location, 'struct initializer has no elements');
    }
    const items: typed.TypedInitializer[] = [];
    let index = 0;
    for (let sourceIndex = 0; sourceIndex < initializer.items.length; sourceIndex += 1) {
      const source = initializer.items[sourceIndex];
      if (source.designators.length > 0) {
        const first = source.designators[0];
        if (first.kind !== 'field-designator') {
          this.error(first.location, 'struct initializer requires a field designator');
          continue;
        }
        const fields = findFields(targetType, first.name);
        if (fields.length === 0) {
          this.error(first.location, `no member named '${first.name}'`);
          continue;
        }
        if (fields.length > 1) {
          this.error(first.location, `member '${first.name}' is ambiguous`);
          continue;
        }
        const field = fields[0];
        const rest = source.designators.slice(1);
        const resolved = this.analyzeDesignatedInitializer(
          { ...source, designators: [] },
          field.type,
          rest,
        );
        items.push({
          ...resolved.initializer,
          designators: [
            { kind: 'field', field, location: first.location },
            ...resolved.initializer.designators,
          ],
        });
        let containingIndex = targetType.members.findIndex(
          member => member.name === first.name,
        );
        if (containingIndex < 0) {
          containingIndex = targetType.members.findIndex(member => (
            member.anonymous
            && field.offset >= member.offset
            && field.offset < member.offset + (member.type.size ?? 0)
          ));
        }
        if (containingIndex >= 0) {
          index = containingIndex + 1;
        }
        continue;
      }
      if (index >= targetType.members.length) {
        this.error(source.location, 'excess elements in struct initializer');
        break;
      }
      const field = targetType.members[index];
      if (source.kind === 'expression-initializer'
        && (isArrayType(field.type) || isStructType(field.type))
        && !this.isDirectAggregateInitializer(source.expression, field.type)) {
        const gathered = this.gatherElidedInitializer(
          initializer,
          sourceIndex,
          field.type,
        );
        if (gathered !== null) {
          const resolved = this.analyzeInitializer(gathered.initializer, field.type);
          items.push(resolved.initializer);
          index += 1;
          sourceIndex = gathered.next - 1;
          continue;
        }
      }
      const resolved = this.analyzeInitializer(source, field.type);
      items.push(resolved.initializer);
      index += 1;
    }
    return {
      initializer: {
        kind: 'list-initializer',
        designators: [],
        targetType,
        items,
        location: initializer.location,
      },
      type: targetType,
    };
  }

  private analyzeUnionInitializer(
    initializer: ast.ListInitializer,
    targetType: CStructType,
  ): ResolvedInitializer {
    const items: typed.TypedInitializer[] = [];
    const source = initializer.items[0];
    if (source === undefined) {
      this.error(initializer.location, 'union initializer has no elements');
    } else if (source.designators.length > 0) {
      if (initializer.items.length > 1) {
        this.error(initializer.items[1].location, 'excess elements in union initializer');
      }
      const first = source.designators[0];
      if (first.kind !== 'field-designator') {
        this.error(first.location, 'union initializer requires a field designator');
      } else {
        const fields = findFields(targetType, first.name);
        if (fields.length === 0) {
          this.error(first.location, `no member named '${first.name}'`);
        } else if (fields.length > 1) {
          this.error(first.location, `member '${first.name}' is ambiguous`);
        } else {
          const field = fields[0];
          const rest = source.designators.slice(1);
          const resolved = this.analyzeDesignatedInitializer(
            { ...source, designators: [] },
            field.type,
            rest,
          );
          items.push({
            ...resolved.initializer,
            designators: [
              { kind: 'field', field, location: first.location },
              ...resolved.initializer.designators,
            ],
          });
        }
      }
    } else if (targetType.members.length > 0) {
      const field = targetType.members[0];
      if (source.kind === 'expression-initializer'
        && (isArrayType(field.type) || isStructType(field.type))
        && !this.isDirectAggregateInitializer(source.expression, field.type)) {
        const gathered = this.gatherElidedInitializer(initializer, 0, field.type);
        if (gathered !== null) {
          const resolved = this.analyzeInitializer(gathered.initializer, field.type);
          items.push(resolved.initializer);
          if (gathered.next < initializer.items.length) {
            this.error(
              initializer.items[gathered.next].location,
              'excess elements in union initializer',
            );
          }
          return {
            initializer: {
              kind: 'list-initializer',
              designators: [],
              targetType,
              items,
              location: initializer.location,
            },
            type: targetType,
          };
        }
      }
      if (initializer.items.length > 1) {
        this.error(initializer.items[1].location, 'excess elements in union initializer');
      }
      const resolved = this.analyzeInitializer(source, field.type);
      items.push(resolved.initializer);
    } else {
      this.error(initializer.location, 'union has no members');
    }
    return {
      initializer: {
        kind: 'list-initializer',
        designators: [],
        targetType,
        items,
        location: initializer.location,
      },
      type: targetType,
    };
  }

  private analyzeDesignatedInitializer(
    initializer: ast.Initializer,
    targetType: CType,
    designators: readonly ast.Designator[],
  ): ResolvedInitializer {
    if (designators.length === 0) {
      return this.analyzeInitializer(
        { ...initializer, designators: [] },
        targetType,
      );
    }
    const first = designators[0];
    const rest = designators.slice(1);
    if (first.kind === 'array-designator') {
      if (!isArrayType(targetType)) {
        this.error(first.location, 'array designator requires an array target');
        return this.analyzeInitializer({ ...initializer, designators: [] }, targetType);
      }
      const constant = this.evaluateIntegerConstant(first.index);
      if (constant === null) {
        this.error(first.location, 'array designator requires an integer constant expression');
        return this.analyzeInitializer({ ...initializer, designators: [] }, targetType);
      }
      if (constant < 0n || constant > BigInt(Number.MAX_SAFE_INTEGER)) {
        this.error(first.location, 'array designator is out of range');
        return this.analyzeInitializer({ ...initializer, designators: [] }, targetType);
      }
      if (targetType.length !== null && constant >= BigInt(targetType.length)) {
        this.error(first.location, 'array designator exceeds the array bound');
      }
      const resolved = this.analyzeDesignatedInitializer(
        { ...initializer, designators: [] },
        targetType.element,
        rest,
      );
      const finalType = targetType.length === null
        ? createArrayType(targetType.element, Number(constant) + 1)
        : targetType;
      return {
        initializer: {
          ...resolved.initializer,
          designators: [
            { kind: 'array', index: constant, location: first.location },
            ...resolved.initializer.designators,
          ],
        },
        type: finalType,
      };
    }
    if (!isStructType(targetType)) {
      this.error(first.location, 'field designator requires a struct or union target');
      return this.analyzeInitializer({ ...initializer, designators: [] }, targetType);
    }
    const fields = findFields(targetType, first.name);
    if (fields.length === 0) {
      this.error(first.location, `no member named '${first.name}'`);
      return this.analyzeInitializer({ ...initializer, designators: [] }, targetType);
    }
    if (fields.length > 1) {
      this.error(first.location, `member '${first.name}' is ambiguous`);
      return this.analyzeInitializer({ ...initializer, designators: [] }, targetType);
    }
    const field = fields[0];
    const resolved = this.analyzeDesignatedInitializer(
      { ...initializer, designators: [] },
      field.type,
      rest,
    );
    return {
      initializer: {
        ...resolved.initializer,
        designators: [
          { kind: 'field', field, location: first.location },
          ...resolved.initializer.designators,
        ],
      },
      type: targetType,
    };
  }
}
