/** C11 frontend public surface. */
export { lex } from './lexer';
export { evaluateExpression } from './pp-expression';
export { preprocess } from './preprocessor';
export { mapSource } from './source';
export type { MappedChar, SourceMapResult } from './source';
export type {
  LexResult,
  LiteralEncoding,
  Token,
  TokenKind,
} from './token';
export type { PreprocessOptions, PreprocessResult } from './preprocessor';
