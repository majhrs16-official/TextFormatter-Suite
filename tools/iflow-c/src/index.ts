/**
 * Public API of the iFlow C compiler.
 *
 * C0 exposes the frozen contract, C1 adds the frontend and C2 adds the
 * three-address IR plus the baseline scalar `.flowasm` backend.
 */
export {
  C_ABI,
  CLI,
  CONTRACT,
  CONTRACT_VERSION,
  C_TYPES,
  DIAGNOSTIC_CODES,
  EXCLUDED_FEATURES,
  OPTIMIZATION,
  PIPELINE,
  PROGRAM_MODEL,
  SUPPORTED_FEATURES,
  TARGET,
  checkContract,
  diagnostic,
  featureStatus,
  formatDiagnostic,
  unsupportedFeature,
} from './contract';

export type {
  CTypeLayout,
  CliOption,
  Diagnostic,
  DiagnosticPhase,
  DiagnosticSeverity,
  Exclusion,
  FeatureStatus,
  SourceLocation,
} from './contract';

export { analyze, evaluateExpression, lex, mapSource, parse, preprocess } from './frontend';
export type * from './frontend';
export type {
  LexResult,
  LiteralEncoding,
  MappedChar,
  PreprocessOptions,
  PreprocessResult,
  SourceMapResult,
  Token,
  TokenKind,
} from './frontend';

export {
  IrBuilder,
  lowerTranslationUnit,
  optimizeModule,
  verifyModule,
} from './ir';
export type * from './ir';
export type { LowerResult, OptimizationLevel } from './ir';

export {
  compileFiles,
  compileSources,
  type CompileOptions,
  type CompileResult,
  type CompileSource,
} from './compile';

export { allocateFrame, emitModule } from './backend';
export type { EmitOptions, FrameLayout } from './backend';
