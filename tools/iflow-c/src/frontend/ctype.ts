/**
 * Canonical C types for the iFlow C ABI.
 *
 * The parser keeps syntactic `TypeNode` values because typedef names, tags and
 * array bounds are not resolved there. Semantic analysis turns every
 * `TypeNode` into one of these canonical types. Layouts come from the frozen
 * C0 contract; structs and unions add their own natural-alignment layout.
 */

import {
  C_TYPES,
  type SourceLocation,
} from '../contract';
import type {
  PrimitiveTypeName,
  TypeQualifier,
} from './ast';

export type CTypeKind =
  | 'void'
  | 'integer'
  | 'floating'
  | 'pointer'
  | 'array'
  | 'function'
  | 'struct'
  | 'union'
  | 'enum'
  | 'atomic'
  | 'invalid';

export interface CTypeBase {
  readonly kind: CTypeKind;
  /** Size in bytes, or null for void, incomplete or function types. */
  size: number | null;
  /** Natural alignment in bytes, or null when the type has no layout. */
  alignment: number | null;
  readonly qualifiers: readonly TypeQualifier[];
}

export interface CVoidType extends CTypeBase {
  readonly kind: 'void';
}

export interface CIntegerType extends CTypeBase {
  readonly kind: 'integer';
  readonly name: PrimitiveTypeName;
  readonly signed: boolean;
  readonly rank: number;
}

export interface CFloatType extends CTypeBase {
  readonly kind: 'floating';
  readonly name: 'float' | 'double' | 'long double';
}

export interface CPointerType extends CTypeBase {
  readonly kind: 'pointer';
  readonly target: CType;
}

export interface CArrayType extends CTypeBase {
  readonly kind: 'array';
  readonly element: CType;
  /** Number of elements, or null for an incomplete array. */
  readonly length: number | null;
  /** C11 flexible array member: incomplete and last in its struct. */
  readonly flexible: boolean;
}

export interface CParameter {
  readonly name: string | null;
  readonly type: CType;
}

export interface CFunctionType extends CTypeBase {
  readonly kind: 'function';
  readonly result: CType;
  readonly parameters: readonly CParameter[];
  readonly variadic: boolean;
  /** False for an old-style `()` parameter list; the parser rejects those. */
  readonly prototype: boolean;
}

export interface CField {
  readonly name: string | null;
  readonly type: CType;
  /** Byte offset from the start of the aggregate. */
  readonly offset: number;
  /** True for a C11 anonymous struct/union member. */
  readonly anonymous: boolean;
  readonly location: SourceLocation;
}

export interface CStructType extends CTypeBase {
  readonly kind: 'struct';
  readonly tag: string | null;
  readonly isUnion: boolean;
  readonly id: number;
  members: readonly CField[];
  complete: boolean;
}

export interface CEnumerator {
  readonly name: string;
  readonly value: bigint;
  readonly location: SourceLocation;
}

export interface CEnumType extends CTypeBase {
  readonly kind: 'enum';
  readonly tag: string | null;
  readonly id: number;
  enumerators: readonly CEnumerator[];
  complete: boolean;
}

export interface CAtomicType extends CTypeBase {
  readonly kind: 'atomic';
  readonly target: CType;
}

export interface CInvalidType extends CTypeBase {
  readonly kind: 'invalid';
}

export type CType =
  | CVoidType
  | CIntegerType
  | CFloatType
  | CPointerType
  | CArrayType
  | CFunctionType
  | CStructType
  | CEnumType
  | CAtomicType
  | CInvalidType;

const PRIMITIVE_RANK: Readonly<Record<PrimitiveTypeName, number>> = Object.freeze({
  void: 0,
  _Bool: 0,
  char: 1,
  'signed char': 1,
  'unsigned char': 1,
  short: 2,
  'unsigned short': 2,
  int: 3,
  'unsigned int': 3,
  long: 4,
  'unsigned long': 4,
  'long long': 5,
  'unsigned long long': 5,
  float: 6,
  double: 7,
  'long double': 8,
});

let nextTypeId = 1;

function allocateTypeId(): number {
  const id = nextTypeId;
  nextTypeId += 1;
  return id;
}

export const VOID_TYPE: CVoidType = Object.freeze({
  kind: 'void',
  size: null,
  alignment: null,
  qualifiers: Object.freeze([]),
});

export const INVALID_TYPE: CInvalidType = Object.freeze({
  kind: 'invalid',
  size: null,
  alignment: null,
  qualifiers: Object.freeze([]),
});

export function createPrimitiveType(
  name: PrimitiveTypeName,
  qualifiers: readonly TypeQualifier[] = [],
): CType {
  const layout = C_TYPES[name];
  if (!layout) {
    return INVALID_TYPE;
  }
  const merged = mergeQualifiers([], qualifiers);
  if (layout.kind === 'void') {
    return { ...VOID_TYPE, qualifiers: merged };
  }
  if (layout.kind === 'floating') {
    return {
      kind: 'floating',
      name: name as CFloatType['name'],
      size: layout.size,
      alignment: layout.alignment,
      qualifiers: merged,
    };
  }
  return {
    kind: 'integer',
    name,
    signed: layout.signed === true,
    rank: PRIMITIVE_RANK[name],
    size: layout.size,
    alignment: layout.alignment,
    qualifiers: merged,
  };
}

export function createPointerType(
  target: CType,
  qualifiers: readonly TypeQualifier[] = [],
): CPointerType {
  return {
    kind: 'pointer',
    target,
    size: C_TYPES.pointer.size,
    alignment: C_TYPES.pointer.alignment,
    qualifiers: mergeQualifiers([], qualifiers),
  };
}

export function createArrayType(
  element: CType,
  length: number | null,
  qualifiers: readonly TypeQualifier[] = [],
  flexible = false,
): CArrayType {
  const complete = length !== null && isCompleteType(element);
  return {
    kind: 'array',
    element,
    length,
    flexible,
    size: complete ? length * (element.size as number) : null,
    alignment: element.alignment,
    qualifiers: mergeQualifiers([], qualifiers),
  };
}

export function createFunctionType(
  result: CType,
  parameters: readonly CParameter[],
  variadic = false,
  prototype = true,
  qualifiers: readonly TypeQualifier[] = [],
): CFunctionType {
  return {
    kind: 'function',
    result,
    parameters,
    variadic,
    prototype,
    size: null,
    alignment: null,
    qualifiers: mergeQualifiers([], qualifiers),
  };
}

export function createStructType(
  tag: string | null,
  isUnion: boolean,
  qualifiers: readonly TypeQualifier[] = [],
): CStructType {
  return {
    kind: 'struct',
    tag,
    isUnion,
    id: allocateTypeId(),
    members: [],
    complete: false,
    size: null,
    alignment: null,
    qualifiers: mergeQualifiers([], qualifiers),
  };
}

export function createEnumType(
  tag: string | null,
  qualifiers: readonly TypeQualifier[] = [],
): CEnumType {
  return {
    kind: 'enum',
    tag,
    id: allocateTypeId(),
    enumerators: [],
    complete: false,
    size: 4,
    alignment: 4,
    qualifiers: mergeQualifiers([], qualifiers),
  };
}

export function createAtomicType(
  target: CType,
  qualifiers: readonly TypeQualifier[] = [],
): CAtomicType {
  // The ISA implements every atomic width through a 32-bit word. Narrow
  // atomics grow to 4 bytes so a word access never crosses the object or an
  // unmapped page; 8-byte atomics keep their natural width and alignment.
  const size = target.size === null ? null : Math.max(target.size, 4);
  const alignment = target.alignment === null || size === null
    ? target.alignment
    : Math.max(target.alignment, Math.min(size, 4));
  return {
    kind: 'atomic',
    target,
    size,
    alignment,
    qualifiers: mergeQualifiers([], qualifiers),
  };
}

export function mergeQualifiers(
  base: readonly TypeQualifier[],
  extra: readonly TypeQualifier[],
): readonly TypeQualifier[] {
  const merged: TypeQualifier[] = [];
  for (const qualifier of [...base, ...extra]) {
    if (qualifier === '_Atomic') {
      continue;
    }
    if (!merged.includes(qualifier)) {
      merged.push(qualifier);
    }
  }
  return Object.freeze(merged);
}

export function withQualifiers(
  type: CType,
  qualifiers: readonly TypeQualifier[],
): CType {
  if (qualifiers.length === 0) {
    return type;
  }
  if (type.kind === 'array') {
    return createArrayType(
      withQualifiers(type.element, qualifiers),
      type.length,
      [],
      type.flexible,
    );
  }
  if (type.kind === 'function') {
    return type;
  }
  return {
    ...type,
    qualifiers: mergeQualifiers(type.qualifiers, qualifiers),
  } as CType;
}

export function withoutQualifiers(type: CType): CType {
  if (type.qualifiers.length === 0) {
    return type;
  }
  return { ...type, qualifiers: Object.freeze([]) } as CType;
}

export function hasQualifier(
  type: CType,
  qualifier: TypeQualifier,
): boolean {
  if (type.qualifiers.includes(qualifier)) {
    return true;
  }
  return type.kind === 'array' && hasQualifier(type.element, qualifier);
}

export function isConstType(type: CType): boolean {
  return hasQualifier(type, 'const');
}

export function isVolatileType(type: CType): boolean {
  return hasQualifier(type, 'volatile');
}

export function isVoidType(type: CType): type is CVoidType {
  return type.kind === 'void';
}

export function isIntegerType(type: CType): type is CIntegerType {
  return type.kind === 'integer';
}

export function isFloatingType(type: CType): type is CFloatType {
  return type.kind === 'floating';
}

export function isArithmeticType(type: CType): boolean {
  return type.kind === 'integer' || type.kind === 'floating' || type.kind === 'enum';
}

export function isPointerType(type: CType): type is CPointerType {
  return type.kind === 'pointer';
}

export function isArrayType(type: CType): type is CArrayType {
  return type.kind === 'array';
}

export function isFunctionType(type: CType): type is CFunctionType {
  return type.kind === 'function';
}

export function isStructType(type: CType): type is CStructType {
  return type.kind === 'struct';
}

export function isEnumType(type: CType): type is CEnumType {
  return type.kind === 'enum';
}

export function isAtomicType(type: CType): type is CAtomicType {
  return type.kind === 'atomic';
}

export function isScalarType(type: CType): boolean {
  return isArithmeticType(type) || isPointerType(type);
}

export function isAggregateType(type: CType): boolean {
  return type.kind === 'array' || type.kind === 'struct';
}

export function isObjectType(type: CType): boolean {
  return type.kind !== 'void'
    && type.kind !== 'function'
    && type.kind !== 'invalid';
}

export function isCompleteType(type: CType): boolean {
  switch (type.kind) {
    case 'void':
    case 'function':
    case 'invalid':
      return false;
    case 'array':
      return type.length !== null && isCompleteType(type.element);
    case 'struct':
      return type.complete;
    case 'enum':
      return type.complete;
    case 'atomic':
      return isCompleteType(type.target);
    default:
      return true;
  }
}

/** Value type after lvalue conversion: atomic objects read as their target. */
export function valueType(type: CType): CType {
  return type.kind === 'atomic' ? type.target : type;
}

/** Array-to-pointer and function-to-pointer conversion. */
export function decayType(type: CType): CType {
  if (type.kind === 'array') {
    return createPointerType(type.element);
  }
  if (type.kind === 'function') {
    return createPointerType(type);
  }
  return type;
}

function hasConstSubobject(type: CType): boolean {
  if (hasQualifier(type, 'const')) {
    return true;
  }
  switch (type.kind) {
    case 'array':
      return hasConstSubobject(type.element);
    case 'struct':
      return type.members.some(member => hasConstSubobject(member.type));
    case 'atomic':
      return hasConstSubobject(type.target);
    default:
      return false;
  }
}

export function isModifiableLvalue(type: CType): boolean {
  if (!isObjectType(type) || isConstType(type)) {
    return false;
  }
  if (type.kind === 'array' || type.kind === 'function') {
    return false;
  }
  if (!isCompleteType(type)) {
    return false;
  }
  if (type.kind === 'struct') {
    return !hasConstSubobject(type);
  }
  return true;
}

/**
 * Structural type identity. Qualifiers are ignored by default because most C
 * compatibility checks compare unqualified types; callers that need the
 * qualified identity pass `includeQualifiers`.
 */
export function sameCType(
  left: CType,
  right: CType,
  includeQualifiers = false,
): boolean {
  if (left === right) {
    return true;
  }
  if (left.kind !== right.kind) {
    return false;
  }
  if (includeQualifiers && !sameQualifierSet(left.qualifiers, right.qualifiers)) {
    return false;
  }
  switch (left.kind) {
    case 'void':
    case 'invalid':
      return true;
    case 'integer':
      return right.kind === 'integer' && left.name === right.name;
    case 'floating':
      return right.kind === 'floating' && left.name === right.name;
    case 'pointer':
      return right.kind === 'pointer'
        && sameCType(left.target, right.target, includeQualifiers);
    case 'array':
      return right.kind === 'array'
        && left.length === right.length
        && sameCType(left.element, right.element, includeQualifiers);
    case 'function':
      if (right.kind !== 'function'
        || left.variadic !== right.variadic
        || left.parameters.length !== right.parameters.length
        || !sameCType(left.result, right.result, includeQualifiers)) {
        return false;
      }
      return left.parameters.every((parameter, index) => (
        sameCType(parameter.type, right.parameters[index].type, includeQualifiers)
      ));
    case 'struct':
      return right.kind === 'struct' && left.id === right.id;
    case 'enum':
      return right.kind === 'enum' && left.id === right.id;
    case 'atomic':
      return right.kind === 'atomic'
        && sameCType(left.target, right.target, includeQualifiers);
    default:
      return false;
  }
}

export function sameQualifierSet(
  left: readonly TypeQualifier[],
  right: readonly TypeQualifier[],
): boolean {
  return left.length === right.length
    && left.every(qualifier => right.includes(qualifier));
}

function qualifierSubset(
  source: readonly TypeQualifier[],
  target: readonly TypeQualifier[],
): boolean {
  return source.every(qualifier => target.includes(qualifier));
}

/**
 * Compares the types pointed to by two pointers. The top-level qualifiers may
 * differ when `requireTargetQualifiers` is true; nested pointer and array
 * levels must be identical because C only allows adding qualifiers at the
 * immediate pointed-to type.
 */
function samePointedToType(
  target: CType,
  source: CType,
  requireTargetQualifiers: boolean,
): boolean {
  if (!sameCType(withoutQualifiers(target), withoutQualifiers(source), false)) {
    return false;
  }
  if (requireTargetQualifiers
    && !qualifierSubset(source.qualifiers, target.qualifiers)) {
    return false;
  }
  if (target.kind === 'pointer' || source.kind === 'pointer') {
    if (target.kind !== 'pointer' || source.kind !== 'pointer') {
      return false;
    }
    return sameCType(target.target, source.target, true);
  }
  if (target.kind === 'array' || source.kind === 'array') {
    if (target.kind !== 'array' || source.kind !== 'array') {
      return false;
    }
    return sameCType(target.element, source.element, true);
  }
  return true;
}

/** C assignment conversion between two pointer types (6.5.16.1). */
export function pointerAssignmentCompatible(
  target: CPointerType,
  source: CPointerType,
): boolean {
  const targetType = target.target;
  const sourceType = source.target;
  if (isVoidType(targetType) || isVoidType(sourceType)) {
    if (isVoidType(targetType) && isVoidType(sourceType)) {
      return samePointedToType(targetType, sourceType, true);
    }
    const other = isVoidType(targetType) ? sourceType : targetType;
    if (!isObjectType(other)) {
      return false;
    }
    return qualifierSubset(sourceType.qualifiers, targetType.qualifiers);
  }
  return samePointedToType(targetType, sourceType, true);
}

/** C equality comparison between two pointer types (6.5.9). */
export function pointerEqualityCompatible(
  left: CPointerType,
  right: CPointerType,
): boolean {
  const leftType = left.target;
  const rightType = right.target;
  if (isVoidType(leftType) || isVoidType(rightType)) {
    if (isVoidType(leftType) && isVoidType(rightType)) {
      return true;
    }
    return isObjectType(isVoidType(leftType) ? rightType : leftType);
  }
  return samePointedToType(leftType, rightType, false);
}

/** C relational comparison between two pointer types (6.5.8). */
export function pointerRelationalCompatible(
  left: CPointerType,
  right: CPointerType,
): boolean {
  const leftType = left.target;
  const rightType = right.target;
  if (!isObjectType(leftType) || !isObjectType(rightType)
    || !isCompleteType(leftType) || !isCompleteType(rightType)) {
    return false;
  }
  return samePointedToType(leftType, rightType, false);
}

export function formatCType(type: CType): string {
  const qualifiers = type.qualifiers.length > 0
    ? `${type.qualifiers.join(' ')} `
    : '';
  switch (type.kind) {
    case 'void':
      return `${qualifiers}void`;
    case 'integer':
    case 'floating':
      return `${qualifiers}${type.name}`;
    case 'pointer':
      return `${qualifiers}${formatCType(type.target)} *`;
    case 'array':
      return `${formatCType(type.element)}[${type.length ?? ''}]`;
    case 'function': {
      const parameters = type.parameters
        .map(parameter => formatCType(parameter.type))
        .join(', ');
      return `${formatCType(type.result)} (${parameters})`;
    }
    case 'struct':
      return `${qualifiers}${type.isUnion ? 'union' : 'struct'} ${type.tag ?? '<anonymous>'}`;
    case 'enum':
      return `${qualifiers}enum ${type.tag ?? '<anonymous>'}`;
    case 'atomic':
      return `${qualifiers}_Atomic(${formatCType(type.target)})`;
    case 'invalid':
      return '<invalid>';
    default:
      return '<type>';
  }
}

/** C integer promotion. `_Bool`, char, short and enums promote to int. */
export function promoteInteger(type: CType): CIntegerType {
  if (type.kind === 'enum') {
    return createPrimitiveType('int') as CIntegerType;
  }
  if (type.kind !== 'integer') {
    return createPrimitiveType('int') as CIntegerType;
  }
  if (type.rank < 3) {
    return createPrimitiveType('int') as CIntegerType;
  }
  return type;
}

/** Usual arithmetic conversion for two arithmetic types. */
export function usualArithmeticType(left: CType, right: CType): CType {
  const normalize = (type: CType): CType => (
    type.kind === 'enum' ? createPrimitiveType('int') : valueType(type)
  );
  const l = normalize(left);
  const r = normalize(right);
  if (l.kind === 'floating' || r.kind === 'floating') {
    if (l.kind === 'floating' && l.name === 'long double') return l;
    if (r.kind === 'floating' && r.name === 'long double') return r;
    if (l.kind === 'floating' && l.name === 'double') return l;
    if (r.kind === 'floating' && r.name === 'double') return r;
    if (l.kind === 'floating') return l;
    return r;
  }
  if (l.kind !== 'integer' || r.kind !== 'integer') {
    return INVALID_TYPE;
  }
  const a = promoteInteger(l);
  const b = promoteInteger(r);
  if (a.name === b.name) {
    return a;
  }
  if (a.signed === b.signed) {
    return a.rank >= b.rank ? a : b;
  }
  const unsignedType = a.signed ? b : a;
  const signedType = a.signed ? a : b;
  if (unsignedType.rank >= signedType.rank) {
    return unsignedType;
  }
  if (signedType.size !== null && unsignedType.size !== null
    && signedType.size > unsignedType.size) {
    return signedType;
  }
  return createPrimitiveType(
    `unsigned ${signedType.name}` as PrimitiveTypeName,
  ) as CIntegerType;
}

export function findField(
  type: CStructType,
  name: string,
): CField | null {
  for (const field of type.members) {
    if (field.name === name) {
      return field;
    }
    if (field.anonymous && field.type.kind === 'struct') {
      const nested = findField(field.type, name);
      if (nested) {
        return {
          ...nested,
          type: withQualifiers(nested.type, field.type.qualifiers),
          offset: field.offset + nested.offset,
        };
      }
    }
  }
  return null;
}

export function findFields(
  type: CStructType,
  name: string,
): readonly CField[] {
  const found: CField[] = [];
  for (const field of type.members) {
    if (field.name === name) {
      found.push(field);
      continue;
    }
    if (field.anonymous && field.type.kind === 'struct') {
      for (const nested of findFields(field.type, name)) {
        found.push({
          ...nested,
          type: withQualifiers(nested.type, field.type.qualifiers),
          offset: field.offset + nested.offset,
        });
      }
    }
  }
  return found;
}
