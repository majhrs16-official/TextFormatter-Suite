/** C11 frontend public surface. */
export { lex } from './lexer';
export { parse } from './parser';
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
export type { ParseResult } from './parser';
export type { PreprocessOptions, PreprocessResult } from './preprocessor';
export type * from './ast';
