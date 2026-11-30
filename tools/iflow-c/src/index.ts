/**
 * Public API of the iFlow C compiler.
 *
 * C0 exposes the frozen contract only. C1 adds the frontend on top of these
 * constants without changing them.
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
