/** C11 frontend public surface. */
export { lex } from './lexer';
export { mapSource } from './source';
export type { MappedChar, SourceMapResult } from './source';
export type {
  LexResult,
  LiteralEncoding,
  Token,
  TokenKind,
} from './token';
