/**
 * C11 literal decoding.
 *
 * The lexer keeps literal spelling; this module classifies preprocessing
 * numbers, decodes character constants and produces the byte sequence of a
 * string literal. Semantic analysis decides the final C type and diagnostics.
 */

import type { LiteralEncoding } from './token';
import type { PrimitiveTypeName } from './ast';

export type ParsedNumber =
  | {
      readonly kind: 'integer';
      readonly value: bigint;
      readonly typeName: PrimitiveTypeName;
    }
  | {
      readonly kind: 'floating';
      readonly value: number;
      readonly typeName: 'float' | 'double' | 'long double';
    };

export interface LiteralError {
  readonly error: string;
}

const INT_MAX = (1n << 31n) - 1n;
const INT_MIN = -(1n << 31n);
const UINT_MAX = (1n << 32n) - 1n;
const LONG_MAX = INT_MAX;
const LONG_MIN = INT_MIN;
const ULONG_MAX = UINT_MAX;
const LLONG_MAX = (1n << 63n) - 1n;
const LLONG_MIN = -(1n << 63n);
const ULLONG_MAX = (1n << 64n) - 1n;

function fits(value: bigint, typeName: PrimitiveTypeName): boolean {
  switch (typeName) {
    case 'int':
      return value >= INT_MIN && value <= INT_MAX;
    case 'unsigned int':
      return value >= 0n && value <= UINT_MAX;
    case 'long':
      return value >= LONG_MIN && value <= LONG_MAX;
    case 'unsigned long':
      return value >= 0n && value <= ULONG_MAX;
    case 'long long':
      return value >= LLONG_MIN && value <= LLONG_MAX;
    case 'unsigned long long':
      return value >= 0n && value <= ULLONG_MAX;
    default:
      return false;
  }
}

function chooseIntegerType(
  value: bigint,
  decimal: boolean,
  unsigned: boolean,
  longCount: number,
): PrimitiveTypeName | null {
  if (value < 0n || value > ULLONG_MAX) {
    return null;
  }
  let candidates: PrimitiveTypeName[];
  if (decimal) {
    if (longCount === 2) {
      candidates = unsigned
        ? ['unsigned long long']
        : ['long long'];
    } else if (longCount === 1) {
      candidates = unsigned
        ? ['unsigned long', 'unsigned long long']
        : ['long', 'long long'];
    } else {
      candidates = unsigned
        ? ['unsigned int', 'unsigned long', 'unsigned long long']
        : ['int', 'long', 'long long'];
    }
  } else if (longCount === 2) {
    candidates = unsigned
      ? ['unsigned long long']
      : ['long long', 'unsigned long long'];
  } else if (longCount === 1) {
    candidates = unsigned
      ? ['unsigned long', 'unsigned long long']
      : ['long', 'unsigned long', 'long long', 'unsigned long long'];
  } else {
    candidates = unsigned
      ? ['unsigned int', 'unsigned long', 'unsigned long long']
      : ['int', 'unsigned int', 'long', 'unsigned long',
        'long long', 'unsigned long long'];
  }
  return candidates.find(candidate => fits(value, candidate)) ?? null;
}

export function parseNumberLiteral(text: string): ParsedNumber | LiteralError {
  if (text.length === 0) {
    return { error: 'empty numeric literal' };
  }
  const lower = text.toLowerCase();
  const suffixMatch = /([uUlL]+)$/.exec(text);
  const suffix = suffixMatch ? suffixMatch[1] : '';
  const digits = suffix.length > 0 ? text.slice(0, -suffix.length) : text;
  if (digits.length === 0) {
    return { error: 'numeric literal has no digits' };
  }
  const normalizedSuffix = suffix.toLowerCase();
  const uCount = (normalizedSuffix.match(/u/g) ?? []).length;
  const lCount = (normalizedSuffix.match(/l/g) ?? []).length;
  if (uCount > 1 || lCount > 2 || normalizedSuffix.replace(/[ul]/g, '') !== '') {
    return { error: `invalid integer suffix '${suffix}'` };
  }
  if (normalizedSuffix.length > 0
    && !/^(?:u(?:ll?|l)?|(?:ll?|l)u?)$/.test(normalizedSuffix)) {
    return { error: `invalid integer suffix '${suffix}'` };
  }

  const lowerDigits = digits.toLowerCase();
  const isHex = lowerDigits.startsWith('0x');
  const isBinary = lowerDigits.startsWith('0b');
  const isOctal = !isHex && !isBinary && digits.length > 1 && digits.startsWith('0');
  const hasFloatMarker = lowerDigits.includes('.')
    || (!isHex && lowerDigits.includes('e'))
    || (isHex && lowerDigits.includes('p'));

  if (hasFloatMarker) {
    return parseFloatingLiteral(text);
  }
  if (isBinary) {
    return { error: 'binary integer constants are not C11' };
  }
  if (isHex && digits.length === 2) {
    return { error: 'hexadecimal literal has no digits' };
  }
  if (isOctal && !/^[0-7]+$/.test(digits.slice(1))) {
    return { error: `invalid octal literal '${digits}'` };
  }
  const base = isHex ? 16 : isOctal ? 8 : 10;
  const body = isHex ? digits.slice(2) : isOctal ? digits.slice(1) : digits;
  if (body.length === 0 || !/^[0-9a-fA-F]+$/.test(body)) {
    return { error: `invalid integer literal '${digits}'` };
  }
  let value: bigint;
  try {
    value = BigInt(base === 16 ? `0x${body}` : base === 8 ? `0o${body}` : body);
  } catch {
    return { error: `invalid integer literal '${digits}'` };
  }
  const typeName = chooseIntegerType(value, base === 10, uCount > 0, lCount);
  if (typeName === null) {
    return { error: `integer constant '${text}' is too large` };
  }
  return { kind: 'integer', value, typeName };
}

function parseFloatingLiteral(text: string): ParsedNumber | LiteralError {
  const suffixMatch = /([fFlL])$/.exec(text);
  const suffix = suffixMatch ? suffixMatch[1] : '';
  const body = suffix.length > 0 ? text.slice(0, -suffix.length) : text;
  const typeName: 'float' | 'double' | 'long double' = suffix.toLowerCase() === 'f'
    ? 'float'
    : suffix.toLowerCase() === 'l'
      ? 'long double'
      : 'double';
  let value: number;
  if (/^0[xX]/.test(body)) {
    const parsed = parseHexFloat(body);
    if (parsed === null) {
      return { error: `invalid hexadecimal floating literal '${text}'` };
    }
    value = parsed;
  } else {
    if (!/^(?:\d+\.\d*|\.\d+|\d+)(?:[eE][+-]?\d+)?$/.test(body)) {
      return { error: `invalid floating literal '${text}'` };
    }
    value = Number(body);
  }
  if (!Number.isFinite(value)) {
    return { error: `floating constant '${text}' is out of range` };
  }
  if (typeName === 'float') {
    value = Math.fround(value);
    if (!Number.isFinite(value)) {
      return { error: `floating constant '${text}' is out of range for float` };
    }
  }
  return { kind: 'floating', value, typeName };
}

function parseHexFloat(text: string): number | null {
  const match = /^0[xX]([0-9a-fA-F]*)(?:\.([0-9a-fA-F]*))?[pP]([+-]?\d+)$/.exec(text);
  if (!match) {
    return null;
  }
  const whole = match[1] ?? '';
  const fraction = match[2] ?? '';
  if (whole.length === 0 && fraction.length === 0) {
    return null;
  }
  const exponent = match[3] ? Number(match[3]) : 0;
  let mantissa = 0;
  for (const digit of whole) {
    mantissa = mantissa * 16 + parseInt(digit, 16);
  }
  let scale = 1 / 16;
  for (const digit of fraction) {
    mantissa += parseInt(digit, 16) * scale;
    scale /= 16;
  }
  return mantissa * 2 ** exponent;
}

export function decodeEscape(
  source: string,
  index: number,
): { readonly value: number; readonly next: number } | LiteralError {
  if (source[index] !== '\\') {
    return { error: 'internal escape decoder error' };
  }
  const next = index + 1;
  if (next >= source.length) {
    return { error: 'unterminated escape sequence' };
  }
  const marker = source[next];
  const simple: Readonly<Record<string, number>> = {
    "'": 0x27,
    '"': 0x22,
    '?': 0x3F,
    '\\': 0x5C,
    a: 0x07,
    b: 0x08,
    f: 0x0C,
    n: 0x0A,
    r: 0x0D,
    t: 0x09,
    v: 0x0B,
  };
  if (marker in simple) {
    return { value: simple[marker], next: next + 1 };
  }
  if (marker === 'x') {
    let cursor = next + 1;
    let value = 0;
    let digits = 0;
    while (cursor < source.length && /[0-9a-fA-F]/.test(source[cursor])) {
      value = value * 16 + parseInt(source[cursor], 16);
      cursor += 1;
      digits += 1;
    }
    if (digits === 0) {
      return { error: 'hex escape sequence requires at least one digit' };
    }
    return { value, next: cursor };
  }
  if (marker >= '0' && marker <= '7') {
    let cursor = next;
    let value = 0;
    let digits = 0;
    while (cursor < source.length && digits < 3
      && source[cursor] >= '0' && source[cursor] <= '7') {
      value = value * 8 + parseInt(source[cursor], 8);
      cursor += 1;
      digits += 1;
    }
    return { value, next: cursor };
  }
  if (marker === 'u' || marker === 'U') {
    const count = marker === 'u' ? 4 : 8;
    const digits = source.slice(next + 1, next + 1 + count);
    if (digits.length !== count || !/^[0-9a-fA-F]+$/.test(digits)) {
      return { error: 'invalid universal character name' };
    }
    const value = parseInt(digits, 16);
    if (value > 0x10FFFF) {
      return { error: 'universal character name is out of range' };
    }
    return { value, next: next + 1 + count };
  }
  return { error: `unknown escape sequence '\\${marker}'` };
}

function encodeCodePoint(value: number): number[] {
  if (value <= 0x7F) {
    return [value];
  }
  if (value <= 0x7FF) {
    return [
      0xC0 | (value >> 6),
      0x80 | (value & 0x3F),
    ];
  }
  if (value <= 0xFFFF) {
    return [
      0xE0 | (value >> 12),
      0x80 | ((value >> 6) & 0x3F),
      0x80 | (value & 0x3F),
    ];
  }
  return [
    0xF0 | (value >> 18),
    0x80 | ((value >> 12) & 0x3F),
    0x80 | ((value >> 6) & 0x3F),
    0x80 | (value & 0x3F),
  ];
}

function stripLiteralPrefix(
  text: string,
  kind: 'character' | 'string',
): { body: string; encoding: LiteralEncoding } | LiteralError {
  const quote = kind === 'character' ? "'" : '"';
  const match = /^(u8|u|U|L)?([\s\S]*)$/.exec(text);
  if (!match) {
    return { error: 'invalid literal' };
  }
  const encoding = (match[1] ?? 'none') as LiteralEncoding;
  const rest = match[2];
  if (!rest.startsWith(quote) || !rest.endsWith(quote) || rest.length < 2) {
    return { error: 'unterminated literal' };
  }
  return { body: rest.slice(1, -1), encoding };
}

export function decodeCharacterConstant(
  text: string,
  declaredEncoding: LiteralEncoding,
): { readonly value: number; readonly encoding: LiteralEncoding } | LiteralError {
  const stripped = stripLiteralPrefix(text, 'character');
  if ('error' in stripped) {
    return stripped;
  }
  if (stripped.encoding !== declaredEncoding && declaredEncoding !== 'none') {
    return { error: 'character literal encoding mismatch' };
  }
  const bytes: number[] = [];
  let index = 0;
  while (index < stripped.body.length) {
    if (stripped.body[index] === '\\') {
      const decoded = decodeEscape(stripped.body, index);
      if ('error' in decoded) {
        return decoded;
      }
      if (decoded.value > 0xFF) {
        bytes.push(...encodeCodePoint(decoded.value));
      } else {
        bytes.push(decoded.value);
      }
      index = decoded.next;
      continue;
    }
    const codePoint = stripped.body.codePointAt(index);
    if (codePoint === undefined) {
      return { error: 'invalid character constant' };
    }
    bytes.push(...encodeCodePoint(codePoint));
    index += codePoint > 0xFFFF ? 2 : 1;
  }
  if (bytes.length === 0) {
    return { error: 'empty character constant' };
  }
  let value = 0;
  for (const byte of bytes) {
    value = value * 256 + byte;
  }
  if (value > 0xFFFFFFFF) {
    return { error: 'character constant is too large' };
  }
  return { value, encoding: stripped.encoding };
}

export function decodeStringLiteral(
  text: string,
  declaredEncoding: LiteralEncoding,
): { readonly bytes: readonly number[]; readonly encoding: LiteralEncoding } | LiteralError {
  const stripped = stripLiteralPrefix(text, 'string');
  if ('error' in stripped) {
    return stripped;
  }
  if (stripped.encoding !== declaredEncoding && declaredEncoding !== 'none') {
    return { error: 'string literal encoding mismatch' };
  }
  const bytes: number[] = [];
  let index = 0;
  while (index < stripped.body.length) {
    if (stripped.body[index] === '\\') {
      const decoded = decodeEscape(stripped.body, index);
      if ('error' in decoded) {
        return decoded;
      }
      if (decoded.value > 0xFF) {
        bytes.push(...encodeCodePoint(decoded.value));
      } else {
        bytes.push(decoded.value);
      }
      index = decoded.next;
      continue;
    }
    const codePoint = stripped.body.codePointAt(index);
    if (codePoint === undefined) {
      return { error: 'invalid string literal' };
    }
    bytes.push(...encodeCodePoint(codePoint));
    index += codePoint > 0xFFFF ? 2 : 1;
  }
  return { bytes, encoding: stripped.encoding };
}

export function bytesToDisplayString(bytes: readonly number[]): string {
  return String.fromCharCode(...bytes);
}
