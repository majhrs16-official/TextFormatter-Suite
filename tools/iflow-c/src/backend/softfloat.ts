import {
  isEnumType,
  isFloatingType,
  isIntegerType,
  valueType,
  type CType,
} from '../frontend/ctype';

/**
 * Soft-float helper symbols selected by the backend.
 *
 * The helpers live in `libiflow` and are compiled from `softfloat-source.ts`
 * with the same frontend and lowering pipeline as user code.
 */

function scalarKind(type: CType): 'f32' | 'f64' | 'i32' | 'u32' | 'i64' | 'u64' | null {
  const value = valueType(type);
  if (isFloatingType(value)) {
    if (value.size === 4) return 'f32';
    if (value.size === 8) return 'f64';
    return null;
  }
  if (!isIntegerType(value) && !isEnumType(value)) {
    return null;
  }
  const signed = isEnumType(value) || value.signed;
  const bits = value.size === 8 ? 64 : 32;
  if (bits === 64) {
    return signed ? 'i64' : 'u64';
  }
  return signed ? 'i32' : 'u32';
}

export function softfloatBinaryHelper(
  operator: string,
  type: CType,
): string | null {
  const kind = scalarKind(type);
  if (kind !== 'f32' && kind !== 'f64') {
    return null;
  }
  const suffix = kind === 'f32' ? '32' : '64';
  const name = operator === '+' ? 'add'
    : operator === '-' ? 'sub'
      : operator === '*' ? 'mul'
        : operator === '/' ? 'div'
          : null;
  return name === null ? null : `$iflow$sf_${name}${suffix}`;
}

export function softfloatConversionHelper(
  from: CType,
  to: CType,
): string | null {
  const source = scalarKind(from);
  const target = scalarKind(to);
  if (source === null || target === null || source === target) {
    return null;
  }
  return `$iflow$sf_${source}_to_${target}`;
}
