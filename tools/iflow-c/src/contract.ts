/**
 * C0 — frozen contract of the iFlow C compiler.
 *
 * This module is the machine-readable half of ADR-023. It records the target,
 * the accepted C11 subset, the explicit exclusions, the C ABI v3 and the
 * diagnostic/CLI contracts. The frontend and backend consume these constants;
 * they must not restate them.
 *
 * Nothing here emits code or parses C. C0 freezes the rules that C1–C5 must
 * obey.
 */

export const CONTRACT_VERSION = '1.0.0';

/** The only target accepted by the compiler. ISA v2 is out of scope. */
export const TARGET = Object.freeze({
  machine: 'iflow-32',
  isa: 'v3',
  endianness: 'little',
  pointerBits: 32,
  outputExtension: '.flowasm',
  romExtension: '.rom',
  romProducer: 'tools/iflow-compiler',
});

/** Ordered compilation pipeline from ADR-023 §2. */
export const PIPELINE = Object.freeze([
  'preprocess',
  'lex',
  'parse',
  'semantic-analysis',
  'typed-ast',
  'three-address-ir',
  'local-optimization',
  'target-lowering',
  'register-allocation',
  'emit-flowasm',
] as const);

export type DiagnosticPhase =
  | 'preprocess'
  | 'lex'
  | 'parse'
  | 'semantic'
  | 'lowering'
  | 'abi'
  | 'internal';

export type DiagnosticSeverity = 'error' | 'warning';

export interface SourceLocation {
  readonly file: string;
  readonly line: number;
  readonly column: number;
}

export interface Diagnostic extends SourceLocation {
  readonly severity: DiagnosticSeverity;
  readonly phase: DiagnosticPhase;
  readonly code: string;
  readonly message: string;
}

/**
 * Stable diagnostic identifiers. The numeric value is part of the CLI
 * contract: tests and editors may match it, so it never changes silently.
 */
export const DIAGNOSTIC_CODES = Object.freeze({
  UNSUPPORTED_FEATURE: 'IFC0001',
  PREPROCESSOR_ERROR: 'IFC0002',
  LEX_ERROR: 'IFC0003',
  PARSE_ERROR: 'IFC0004',
  TYPE_ERROR: 'IFC0005',
  SEMANTIC_ERROR: 'IFC0006',
  ABI_ERROR: 'IFC0007',
  LOWERING_ERROR: 'IFC0008',
  INTERNAL_ERROR: 'IFC0009',
  USAGE_ERROR: 'IFC0010',
});

/**
 * Builds a diagnostic and rejects locations that cannot point at source.
 * Unsupported constructs always produce one of these; the compiler never
 * accepts them silently or degrades them.
 */
export function diagnostic(
  code: string,
  phase: DiagnosticPhase,
  location: SourceLocation,
  message: string,
  severity: DiagnosticSeverity = 'error',
): Diagnostic {
  if (!code) {
    throw new TypeError('diagnostic code must not be empty');
  }
  if (!location.file) {
    throw new TypeError('diagnostic file must not be empty');
  }
  if (!Number.isInteger(location.line) || location.line < 1) {
    throw new RangeError('diagnostic line must be a positive integer');
  }
  if (!Number.isInteger(location.column) || location.column < 1) {
    throw new RangeError('diagnostic column must be a positive integer');
  }
  if (!message) {
    throw new TypeError('diagnostic message must not be empty');
  }
  return Object.freeze({
    severity,
    phase,
    code,
    file: location.file,
    line: location.line,
    column: location.column,
    message,
  });
}

/** Canonical one-line rendering used by the CLI. */
export function formatDiagnostic(diagnostic: Diagnostic): string {
  return `${diagnostic.file}:${diagnostic.line}:${diagnostic.column}: `
    + `${diagnostic.severity} ${diagnostic.code}: ${diagnostic.message}`;
}

/**
 * An unsupported construct is a hard error with its source location. This
 * helper exists so every frontend phase reports it the same way.
 */
export function unsupportedFeature(
  feature: string,
  location: SourceLocation,
): Diagnostic {
  return diagnostic(
    DIAGNOSTIC_CODES.UNSUPPORTED_FEATURE,
    'semantic',
    location,
    `unsupported C feature: ${feature}`,
  );
}

export interface CTypeLayout {
  readonly name: string;
  /** Size in bytes, or null for the incomplete `void` type. */
  readonly size: number | null;
  /** Natural alignment in bytes, or null for `void`. */
  readonly alignment: number | null;
  readonly signed: boolean | null;
  readonly kind: 'void' | 'integer' | 'floating' | 'pointer';
}

/**
 * Baseline scalar layouts. `char` is unsigned, `long` is 32 bits and
 * `long double` is binary64, exactly as ADR-023 §3/§6 require.
 */
export const C_TYPES: Readonly<Record<string, CTypeLayout>> = Object.freeze({
  void: { name: 'void', size: null, alignment: null, signed: null, kind: 'void' },
  _Bool: { name: '_Bool', size: 1, alignment: 1, signed: false, kind: 'integer' },
  char: { name: 'char', size: 1, alignment: 1, signed: false, kind: 'integer' },
  'signed char': {
    name: 'signed char', size: 1, alignment: 1, signed: true, kind: 'integer',
  },
  'unsigned char': {
    name: 'unsigned char', size: 1, alignment: 1, signed: false, kind: 'integer',
  },
  short: { name: 'short', size: 2, alignment: 2, signed: true, kind: 'integer' },
  'unsigned short': {
    name: 'unsigned short', size: 2, alignment: 2, signed: false, kind: 'integer',
  },
  int: { name: 'int', size: 4, alignment: 4, signed: true, kind: 'integer' },
  'unsigned int': {
    name: 'unsigned int', size: 4, alignment: 4, signed: false, kind: 'integer',
  },
  long: { name: 'long', size: 4, alignment: 4, signed: true, kind: 'integer' },
  'unsigned long': {
    name: 'unsigned long', size: 4, alignment: 4, signed: false, kind: 'integer',
  },
  'long long': {
    name: 'long long', size: 8, alignment: 8, signed: true, kind: 'integer',
  },
  'unsigned long long': {
    name: 'unsigned long long', size: 8, alignment: 8, signed: false, kind: 'integer',
  },
  float: { name: 'float', size: 4, alignment: 4, signed: true, kind: 'floating' },
  double: { name: 'double', size: 8, alignment: 8, signed: true, kind: 'floating' },
  'long double': {
    name: 'long double', size: 8, alignment: 8, signed: true, kind: 'floating',
  },
  pointer: {
    name: 'pointer', size: 4, alignment: 4, signed: false, kind: 'pointer',
  },
});

/** Layout of the C ABI frozen on ISA v3. */
export const C_ABI = Object.freeze({
  endianness: 'little',
  pointerBytes: 4,
  stack: Object.freeze({
    direction: 'full-descending',
    slotBytes: 4,
    alignmentBytes: 4,
    wideAlignmentBytes: 8,
    pushInstruction: 'PUSH',
    popInstruction: 'POP',
  }),
  arguments: Object.freeze({
    location: 'stack',
    order: 'right-to-left',
    cleanup: 'caller',
  }),
  returnValues: Object.freeze({
    integer32: 'R0',
    integer64: 'R1:R0',
    float: 'R0',
    double: 'R1:R0',
    aggregate: 'hidden-pointer',
  }),
  registers: Object.freeze({
    returnLow: 'R0',
    returnHigh: 'R1',
    general: Object.freeze([
      'R2', 'R3', 'R4', 'R5', 'R6', 'R7',
      'R8', 'R9', 'R10', 'R11', 'R12',
    ]),
    framePointer: 'R13',
    stackPointer: 'R14',
    linkRegister: 'R15',
    callerSaved: Object.freeze([
      'R0', 'R1', 'R2', 'R3', 'R4', 'R5', 'R6', 'R7',
      'R8', 'R9', 'R10', 'R11', 'R12', 'R15',
    ]),
    calleeSaved: Object.freeze(['R13', 'R14']),
  }),
  aggregates: Object.freeze({
    byValue: 'hidden-pointer',
    returnByValue: 'hidden-pointer',
  }),
  integers: Object.freeze({
    charSigned: false,
    intBytes: 4,
    longBytes: 4,
    longLongBytes: 8,
    sizeTBytes: 4,
    uintptrTBytes: 4,
    ptrdiffTBytes: 4,
  }),
  floatingPoint: Object.freeze({
    model: 'soft-float',
    floatFormat: 'binary32',
    doubleFormat: 'binary64',
    passedOnStack: true,
  }),
});

/** C11 constructs accepted by the compiler. */
export const SUPPORTED_FEATURES = Object.freeze({
  types: Object.freeze([
    'void', '_Bool', 'unsigned char', 'signed char', 'short', 'unsigned short',
    'int', 'unsigned int', 'long', 'unsigned long', 'long long',
    'unsigned long long', 'float', 'double', 'long double', '32-bit pointers',
    'arrays',
    'struct', 'union', 'enum', 'typedef', 'const', 'volatile',
    '_Atomic scalar and pointer',
  ]),
  controlFlow: Object.freeze([
    'if/else', 'switch', 'for', 'while', 'do-while', 'break', 'continue',
    'return', 'goto', 'labels',
  ]),
  functions: Object.freeze([
    'function definitions', 'function prototypes', 'static', 'extern',
    '_Static_assert',
  ]),
  preprocessor: Object.freeze([
    '#include with search paths', 'object macros', 'function macros', '# and ##',
    '#if', '#ifdef', '#ifndef', '#elif', '#else', '#endif', '#undef', '#error',
    '#pragma once',
  ]),
  inlineAssembly: Object.freeze([
    'asm', 'asm volatile', 'extended asm with r/m/i constraints',
  ]),
  atomics: Object.freeze([
    'load', 'store', 'exchange', 'compare-exchange', 'fetch-add', 'fetch-sub',
    'fetch-and', 'fetch-or', 'fetch-xor',
  ]),
  runtime: Object.freeze([
    'crt0', 'mem* routines', 'str* routines', '64-bit helpers',
    'IEEE-754 soft-float helpers', 'atomic helpers', 'explicit arena allocator',
  ]),
});

export interface Exclusion {
  readonly feature: string;
  readonly reason: string;
}

/** Constructs that must fail with a located diagnostic, never degrade. */
export const EXCLUDED_FEATURES: readonly Exclusion[] = Object.freeze([
  Object.freeze({
    feature: '_Complex',
    reason: 'not part of the C11 freestanding subset',
  }),
  Object.freeze({
    feature: 'threads',
    reason: 'no thread runtime is provided by libiflow',
  }),
  Object.freeze({
    feature: 'setjmp/longjmp',
    reason: 'non-local jumps are not part of the baseline runtime',
  }),
  Object.freeze({
    feature: 'VLA',
    reason: 'variable-length arrays are excluded from the subset',
  }),
  Object.freeze({
    feature: 'bitfields',
    reason: 'bitfield layout is excluded from the C ABI',
  }),
  Object.freeze({
    feature: 'wide characters',
    reason: 'only 8-bit characters are part of the subset',
  }),
  Object.freeze({
    feature: '_Generic',
    reason: 'generic selection is excluded from the subset',
  }),
  Object.freeze({
    feature: 'typeof',
    reason: 'typeof is excluded from the subset',
  }),
  Object.freeze({
    feature: 'asm goto',
    reason: 'only asm and asm volatile are accepted',
  }),
  Object.freeze({
    feature: 'variadic functions',
    reason: 'the C ABI has no variadic calling convention',
  }),
  Object.freeze({
    feature: '_Atomic aggregates',
    reason: 'only scalar and pointer atomics are supported',
  }),
  Object.freeze({
    feature: 'stdio/printf',
    reason: 'libiflow does not provide stdio until the kernel defines its ABI',
  }),
  Object.freeze({
    feature: 'malloc/free',
    reason: 'allocation is the explicit arena API, not the standard allocator',
  }),
  Object.freeze({
    feature: 'separate object format',
    reason: 'the baseline compiles the whole program in one invocation',
  }),
  Object.freeze({
    feature: 'separate linker',
    reason: 'no stable object format or object linker exists in the baseline',
  }),
  Object.freeze({
    feature: 'global constructors',
    reason: 'crt0 calls main; there are no global constructors',
  }),
  Object.freeze({
    feature: '-ffast-math',
    reason: 'IEEE-754 semantics are preserved by default',
  }),
]);

export type FeatureStatus = 'supported' | 'excluded';

const FEATURE_INDEX: ReadonlyMap<string, FeatureStatus> = (() => {
  const index = new Map<string, FeatureStatus>();
  for (const features of Object.values(SUPPORTED_FEATURES)) {
    for (const feature of features) {
      index.set(feature, 'supported');
    }
  }
  for (const exclusion of EXCLUDED_FEATURES) {
    index.set(exclusion.feature, 'excluded');
  }
  return index;
})();

/** Returns the contract status of a feature name, or undefined if unknown. */
export function featureStatus(feature: string): FeatureStatus | undefined {
  return FEATURE_INDEX.get(feature);
}

/** Program model from ADR-023 §8. */
export const PROGRAM_MODEL = Object.freeze({
  inputs: 'one or more .c files in the same invocation',
  output: 'one .flowasm v3 file',
  objectFormat: null,
  linker: null,
  dataInitialization: 'the loader initializes .data and zeroes .bss',
  entry: 'crt0 calls main',
  globalConstructors: false,
});

/** Optimization contract from ADR-023 §9. */
export const OPTIMIZATION = Object.freeze({
  defaultLevel: 'O0',
  levels: Object.freeze(['O0', 'O1']),
  o1Passes: Object.freeze([
    'constant-folding', 'local-propagation', 'dead-code-elimination', 'peephole',
  ]),
  preservesVolatile: true,
  reordersAtomics: false,
  fastMath: false,
  deterministic: true,
});

export interface CliOption {
  readonly flag: string;
  readonly argument: string | null;
  readonly description: string;
}

/** CLI contract implemented by C5. C0 only freezes it. */
export const CLI = Object.freeze({
  name: 'iflow-cc',
  usage: 'iflow-cc [options] <file.c...>',
  options: Object.freeze<CliOption[]>([
    Object.freeze({
      flag: '-o', argument: '<file>', description: 'output .flowasm path',
    }),
    Object.freeze({
      flag: '-I', argument: '<dir>', description: 'add an include search path',
    }),
    Object.freeze({
      flag: '-D', argument: '<name[=value]>', description: 'define a macro',
    }),
    Object.freeze({
      flag: '-U', argument: '<name>', description: 'undefine a macro',
    }),
    Object.freeze({
      flag: '-O0', argument: null, description: 'no optimization (default)',
    }),
    Object.freeze({
      flag: '-O1', argument: null, description: 'baseline local optimization',
    }),
    Object.freeze({
      flag: '--version', argument: null, description: 'print the contract version',
    }),
    Object.freeze({
      flag: '--help', argument: null, description: 'print usage',
    }),
  ]),
  exitCodes: Object.freeze({
    ok: 0,
    compileError: 1,
    usageError: 2,
  }),
});

/**
 * Validates the invariants that C1–C5 depend on. An empty list means the
 * contract is internally consistent and matches the frozen ADR values.
 */
export function checkContract(): readonly string[] {
  const problems: string[] = [];
  const equal = (label: string, actual: unknown, expected: unknown): void => {
    if (actual !== expected) {
      problems.push(`${label}: expected ${String(expected)}, got ${String(actual)}`);
    }
  };

  equal('target.machine', TARGET.machine, 'iflow-32');
  equal('target.isa', TARGET.isa, 'v3');
  equal('target.endianness', TARGET.endianness, 'little');
  equal('target.pointerBits', TARGET.pointerBits, 32);
  equal('target.outputExtension', TARGET.outputExtension, '.flowasm');

  equal('C_ABI.pointerBytes', C_ABI.pointerBytes, 4);
  equal('C_ABI.stack.slotBytes', C_ABI.stack.slotBytes, 4);
  equal('C_ABI.stack.alignmentBytes', C_ABI.stack.alignmentBytes, 4);
  equal('C_ABI.stack.wideAlignmentBytes', C_ABI.stack.wideAlignmentBytes, 8);
  equal('C_ABI.arguments.order', C_ABI.arguments.order, 'right-to-left');
  equal('C_ABI.arguments.cleanup', C_ABI.arguments.cleanup, 'caller');
  equal('C_ABI.returnValues.integer32', C_ABI.returnValues.integer32, 'R0');
  equal('C_ABI.returnValues.integer64', C_ABI.returnValues.integer64, 'R1:R0');
  equal('C_ABI.returnValues.float', C_ABI.returnValues.float, 'R0');
  equal('C_ABI.returnValues.double', C_ABI.returnValues.double, 'R1:R0');
  equal('C_ABI.registers.framePointer', C_ABI.registers.framePointer, 'R13');
  equal('C_ABI.registers.stackPointer', C_ABI.registers.stackPointer, 'R14');
  equal('C_ABI.registers.linkRegister', C_ABI.registers.linkRegister, 'R15');
  equal('C_ABI.integers.charSigned', C_ABI.integers.charSigned, false);
  equal('C_ABI.integers.sizeTBytes', C_ABI.integers.sizeTBytes, 4);
  equal('C_ABI.integers.uintptrTBytes', C_ABI.integers.uintptrTBytes, 4);
  equal('C_ABI.integers.ptrdiffTBytes', C_ABI.integers.ptrdiffTBytes, 4);
  equal('C_ABI.floatingPoint.model', C_ABI.floatingPoint.model, 'soft-float');
  equal('C_ABI.aggregates.byValue', C_ABI.aggregates.byValue, 'hidden-pointer');

  const scalarLayouts: ReadonlyArray<readonly [string, number, number]> = [
    ['_Bool', 1, 1],
    ['char', 1, 1],
    ['signed char', 1, 1],
    ['unsigned char', 1, 1],
    ['short', 2, 2],
    ['unsigned short', 2, 2],
    ['int', 4, 4],
    ['unsigned int', 4, 4],
    ['long', 4, 4],
    ['unsigned long', 4, 4],
    ['long long', 8, 8],
    ['unsigned long long', 8, 8],
    ['float', 4, 4],
    ['double', 8, 8],
    ['long double', 8, 8],
    ['pointer', 4, 4],
  ];
  for (const [name, size, alignment] of scalarLayouts) {
    const type = C_TYPES[name];
    if (!type) {
      problems.push(`C_TYPES.${name}: missing`);
      continue;
    }
    equal(`C_TYPES.${name}.size`, type.size, size);
    equal(`C_TYPES.${name}.alignment`, type.alignment, alignment);
  }
  equal('C_TYPES.char.signed', C_TYPES.char.signed, false);

  for (const feature of [
    '_Complex', 'threads', 'setjmp/longjmp', 'VLA', 'bitfields',
    'wide characters', '_Generic', 'typeof', 'asm goto', 'variadic functions',
    'stdio/printf', 'malloc/free', 'separate object format', 'separate linker',
    'global constructors', '-ffast-math',
  ]) {
    if (featureStatus(feature) !== 'excluded') {
      problems.push(`exclusion missing: ${feature}`);
    }
  }

  equal('OPTIMIZATION.defaultLevel', OPTIMIZATION.defaultLevel, 'O0');
  equal('OPTIMIZATION.fastMath', OPTIMIZATION.fastMath, false);
  equal('OPTIMIZATION.deterministic', OPTIMIZATION.deterministic, true);
  equal('CLI.exitCodes.ok', CLI.exitCodes.ok, 0);
  equal('CLI.exitCodes.compileError', CLI.exitCodes.compileError, 1);
  equal('CLI.exitCodes.usageError', CLI.exitCodes.usageError, 2);

  return Object.freeze(problems);
}

/** Complete frozen contract, useful for snapshots and diagnostics. */
export const CONTRACT = Object.freeze({
  version: CONTRACT_VERSION,
  target: TARGET,
  pipeline: PIPELINE,
  abi: C_ABI,
  types: C_TYPES,
  supported: SUPPORTED_FEATURES,
  excluded: EXCLUDED_FEATURES,
  programModel: PROGRAM_MODEL,
  optimization: OPTIMIZATION,
  cli: CLI,
  diagnostics: DIAGNOSTIC_CODES,
});
