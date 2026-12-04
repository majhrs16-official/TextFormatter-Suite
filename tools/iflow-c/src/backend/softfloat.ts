import type { IrModule } from '../ir/ir';
import { verifyModule } from '../ir/verify';
import { lowerTranslationUnit } from '../ir/lower';
import { analyze, parse, preprocess } from '../frontend';
import { SOFTFLOAT_SOURCE } from './softfloat-source';

let cachedModule: IrModule | null = null;

/**
 * Compiles the integer-only soft-float runtime with the same frontend and
 * lowering pipeline as user code. The resulting IR is only a source of helper
 * functions; its 64-bit operators are avoided by construction, so the helper
 * assembly has no dependency on the integer64 runtime.
 */
export function buildSoftfloatModule(): IrModule {
  if (cachedModule !== null) {
    return cachedModule;
  }
  const preprocessed = preprocess(SOFTFLOAT_SOURCE, '$softfloat.c');
  const parsed = parse(preprocessed.tokens);
  const semantic = analyze(parsed.translationUnit);
  const lowered = lowerTranslationUnit(semantic.unit, '$softfloat');
  const diagnostics = [
    ...preprocessed.diagnostics,
    ...parsed.diagnostics,
    ...semantic.diagnostics,
    ...lowered.diagnostics,
  ];
  if (lowered.module === null || diagnostics.length > 0 || lowered.module.functions.length === 0) {
    const detail = diagnostics
      .map(item => `${item.line}:${item.column} ${item.message}`)
      .join('; ');
    throw new Error(`cannot build soft-float runtime${detail ? `: ${detail}` : ''}`);
  }
  const problems = verifyModule(lowered.module);
  if (problems.length > 0) {
    throw new Error(
      `cannot build soft-float runtime:\n${problems.map(problem => `  ${problem}`).join('\n')}`,
    );
  }
  cachedModule = lowered.module;
  return cachedModule;
}

import {
  isEnumType,
  isFloatingType,
  isIntegerType,
  valueType,
  type CType,
} from '../frontend/ctype';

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
