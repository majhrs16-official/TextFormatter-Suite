/** C11 frontend public surface. */
export { lex } from './lexer';
export { parse } from './parser';
export { evaluateExpression } from './pp-expression';
export { preprocess } from './preprocessor';
export { analyze } from './semantic';
export { mapSource } from './source';
export type { MappedChar, SourceMapResult } from './source';
export type { SemanticResult } from './semantic';
export * from './ctype';
export type * from './typed-ast';
export type {
  LexResult,
  LiteralEncoding,
  Token,
  TokenKind,
} from './token';
export type { ParseResult } from './parser';
export type { PreprocessOptions, PreprocessResult, PredefinedMacro } from './preprocessor';
export type * from './ast';
