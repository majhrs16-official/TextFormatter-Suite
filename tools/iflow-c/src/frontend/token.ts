/** Tokens produced by the C preprocessing lexer. */

import type { SourceLocation } from '../contract';

export type TokenKind =
  | 'identifier'
  | 'pp-number'
  | 'character-constant'
  | 'string-literal'
  | 'punctuator'
  | 'newline'
  | 'eof';

export type LiteralEncoding = 'none' | 'u8' | 'u' | 'U' | 'L';

export interface Token extends SourceLocation {
  readonly kind: TokenKind;
  /** Original spelling, including quotes or prefixes. */
  readonly text: string;
  /**
   * Canonical spelling for identifiers with universal character names and for
   * digraph punctuators. Parsers use this value; stringification uses `text`.
   */
  readonly normalized?: string;
  /** Encoding prefix of a string/character literal. */
  readonly encoding?: LiteralEncoding;
  /** True when whitespace or a comment precedes this token. */
  readonly spaceBefore: boolean;
  /** True when this is the first token of a logical source line. */
  readonly startOfLine: boolean;
}

export interface LexResult {
  readonly tokens: readonly Token[];
  readonly diagnostics: readonly import('../contract').Diagnostic[];
}
