/**
 * C11 preprocessing lexer.
 *
 * Produces preprocessing tokens with original spelling, canonical identifier
 * text (universal character names decoded), line/column locations and the two
 * flags the preprocessor needs: `startOfLine` for directives and `spaceBefore`
 * for function-like macro invocation.
 */

import {
  DIAGNOSTIC_CODES,
  diagnostic,
  type Diagnostic,
  type SourceLocation,
} from '../contract';
import { mapSource, type MappedChar } from './source';
import type {
  LexResult,
  LiteralEncoding,
  Token,
  TokenKind,
} from './token';

const PUNCTUATORS: readonly string[] = Object.freeze([
  '%:%:',
  '...',
  '<<=', '>>=',
  '->', '++', '--', '<<', '>>', '<=', '>=', '==', '!=', '&&', '||',
  '*=', '/=', '%=', '+=', '-=', '&=', '^=', '|=', '##',
  '<:', ':>', '<%', '%>', '%:',
  '[', ']', '(', ')', '{', '}', '.', '&', '*', '+', '-', '~', '!', '/',
  '%', '<', '>', '^', '|', '?', ':', ';', '=', ',', '#',
]);

const DIGRAPHS: Readonly<Record<string, string>> = Object.freeze({
  '<:': '[',
  ':>': ']',
  '<%': '{',
  '%>': '}',
  '%:': '#',
  '%:%:': '##',
});

const WHITESPACE = new Set([' ', '\t', '\v', '\f']);

function isAsciiLetter(ch: string | undefined): boolean {
  return ch !== undefined && /^[A-Za-z]$/.test(ch);
}

function isDigit(ch: string | undefined): boolean {
  return ch !== undefined && ch >= '0' && ch <= '9';
}

function isAsciiIdentStart(ch: string | undefined): boolean {
  return ch === '_' || isAsciiLetter(ch);
}

function isAsciiIdentPart(ch: string | undefined): boolean {
  return isAsciiIdentStart(ch) || isDigit(ch);
}

class Lexer {
  private readonly chars: readonly MappedChar[];
  private readonly diagnostics: Diagnostic[];
  private readonly tokens: Token[] = [];
  private index = 0;
  private atLineStart = true;
  private spaceBefore = false;
  private lastLine = 1;
  private lastColumn = 0;

  constructor(
    chars: readonly MappedChar[],
    diagnostics: Diagnostic[],
    private readonly file: string,
  ) {
    this.chars = chars;
    this.diagnostics = diagnostics;
    if (chars.length > 0) {
      const last = chars[chars.length - 1];
      this.lastLine = last.line;
      this.lastColumn = last.column;
    }
  }

  tokenize(): LexResult {
    while (true) {
      const ch = this.peek();
      if (ch === undefined) {
        this.push('eof', '', this.location());
        break;
      }
      if (WHITESPACE.has(ch)) {
        this.advance();
        this.spaceBefore = true;
        continue;
      }
      if (ch === '\n') {
        const location = this.location();
        this.advance();
        this.tokens.push({
          kind: 'newline',
          text: '\n',
          ...location,
          spaceBefore: false,
          startOfLine: this.atLineStart,
        });
        this.atLineStart = true;
        this.spaceBefore = true;
        continue;
      }
      if (ch === '/' && this.peek(1) === '/') {
        this.skipLineComment();
        this.spaceBefore = true;
        continue;
      }
      if (ch === '/' && this.peek(1) === '*') {
        this.skipBlockComment();
        this.spaceBefore = true;
        continue;
      }

      const start = this.location();
      const prefix = this.literalPrefix();
      if (prefix) {
        this.readQuoted(prefix, start);
        continue;
      }
      if (this.startsIdentifier()) {
        this.readIdentifier(start);
        continue;
      }
      if (isDigit(ch) || (ch === '.' && isDigit(this.peek(1)))) {
        this.readPpNumber(start);
        continue;
      }
      if (ch === '"') {
        this.readQuoted({ encoding: 'none', length: 0, text: '' }, start);
        continue;
      }
      if (ch === "'") {
        this.readQuoted({ encoding: 'none', length: 0, text: '' }, start);
        continue;
      }
      if (this.readPunctuator(start)) {
        continue;
      }

      this.error(start, `unexpected character '${ch}'`);
      this.advance();
    }

    return { tokens: this.tokens, diagnostics: this.diagnostics };
  }

  private startsIdentifier(): boolean {
    const ch = this.peek();
    return isAsciiIdentStart(ch)
      || (ch === '\\' && (this.peek(1) === 'u' || this.peek(1) === 'U'));
  }

  private readIdentifier(start: SourceLocation): void {
    let text = '';
    let normalized = '';
    let decoded = true;
    while (true) {
      const ch = this.peek();
      if (isAsciiIdentPart(ch)) {
        text += ch;
        normalized += ch;
        this.advance();
        continue;
      }
      if (ch === '\\' && (this.peek(1) === 'u' || this.peek(1) === 'U')) {
        const ucn = this.readUcn();
        text += ucn.raw;
        if (ucn.value === null) {
          decoded = false;
        } else {
          normalized += ucn.value;
        }
        continue;
      }
      if (ch !== undefined && ch.charCodeAt(0) >= 0x80) {
        this.error(
          this.location(),
          'non-ASCII character outside a literal; use a universal character name',
        );
        text += ch;
        normalized += ch;
        this.advance();
        continue;
      }
      break;
    }
    this.push('identifier', text, start, {
      normalized: decoded && normalized !== text ? normalized : undefined,
    });
  }

  private readUcn(): { raw: string; value: string | null } {
    const start = this.location();
    let raw = '\\';
    this.advance();
    const marker = this.peek();
    raw += marker;
    this.advance();
    const digits = marker === 'u' ? 4 : 8;
    let hex = '';
    for (let i = 0; i < digits; i += 1) {
      const ch = this.peek();
      if (ch === undefined || !/^[0-9a-fA-F]$/.test(ch)) {
        break;
      }
      hex += ch;
      raw += ch;
      this.advance();
    }
    if (hex.length !== digits) {
      this.error(start, 'incomplete universal character name');
      return { raw, value: null };
    }
    const codePoint = Number.parseInt(hex, 16);
    if (codePoint > 0x10FFFF || (codePoint >= 0xD800 && codePoint <= 0xDFFF)) {
      this.error(start, `invalid universal character name \\${marker}${hex}`);
      return { raw, value: null };
    }
    if (codePoint < 0xA0 && !['$', '@', '`'].includes(String.fromCodePoint(codePoint))) {
      this.error(
        start,
        `universal character name \\${marker}${hex} is below 00A0 and not allowed`,
      );
      return { raw, value: null };
    }
    return { raw, value: String.fromCodePoint(codePoint) };
  }

  private readPpNumber(start: SourceLocation): void {
    let text = '';
    let previous = '';
    while (true) {
      const ch = this.peek();
      if (ch !== undefined && (isAsciiIdentPart(ch) || ch === '.')) {
        text += ch;
        previous = ch;
        this.advance();
        continue;
      }
      if ((ch === '+' || ch === '-') && /^[eEpP]$/.test(previous)) {
        text += ch;
        previous = ch;
        this.advance();
        continue;
      }
      break;
    }
    this.push('pp-number', text, start);
  }

  private literalPrefix(): { encoding: LiteralEncoding; length: number; text: string } | null {
    const ch = this.peek();
    if ((ch === 'u' || ch === 'U' || ch === 'L')
        && (this.peek(1) === '"' || this.peek(1) === "'")) {
      return { encoding: ch, length: 1, text: ch };
    }
    if (ch === 'u' && this.peek(1) === '8' && this.peek(2) === '"') {
      return { encoding: 'u8', length: 2, text: 'u8' };
    }
    return null;
  }

  private readQuoted(
    prefix: { encoding: LiteralEncoding; length: number; text: string },
    start: SourceLocation,
  ): void {
    const quote = this.peek(prefix.length);
    const kind: TokenKind = quote === '"' ? 'string-literal' : 'character-constant';
    let text = prefix.text;
    for (let i = 0; i < prefix.length; i += 1) {
      this.advance();
    }
    text += quote;
    this.advance();
    let closed = false;
    while (true) {
      const ch = this.peek();
      if (ch === undefined) {
        break;
      }
      if (ch === quote) {
        text += ch;
        this.advance();
        closed = true;
        break;
      }
      if (ch === '\n') {
        break;
      }
      if (ch === '\\') {
        text += ch;
        this.advance();
        const escaped = this.peek();
        if (escaped === undefined || escaped === '\n') {
          break;
        }
        text += escaped;
        this.advance();
        continue;
      }
      text += ch;
      this.advance();
    }
    if (!closed) {
      this.error(start, `unterminated ${kind === 'string-literal' ? 'string' : 'character'} literal`);
    }
    this.push(kind, text, start, { encoding: prefix.encoding });
  }

  private readPunctuator(start: SourceLocation): boolean {
    for (const punctuator of PUNCTUATORS) {
      if (this.matches(punctuator)) {
        for (let i = 0; i < punctuator.length; i += 1) {
          this.advance();
        }
        const normalized = DIGRAPHS[punctuator];
        this.push('punctuator', punctuator, start, {
          normalized: normalized && normalized !== punctuator ? normalized : undefined,
        });
        return true;
      }
    }
    return false;
  }

  private skipLineComment(): void {
    this.advance();
    this.advance();
    while (this.peek() !== undefined && this.peek() !== '\n') {
      this.advance();
    }
  }

  private skipBlockComment(): void {
    const start = this.location();
    this.advance();
    this.advance();
    while (true) {
      const ch = this.peek();
      if (ch === undefined) {
        this.error(start, 'unterminated block comment');
        return;
      }
      if (ch === '*' && this.peek(1) === '/') {
        this.advance();
        this.advance();
        return;
      }
      if (ch === '\n') {
        const location = this.location();
        this.advance();
        this.tokens.push({
          kind: 'newline',
          text: '\n',
          ...location,
          spaceBefore: false,
          startOfLine: this.atLineStart,
        });
        this.atLineStart = true;
        this.spaceBefore = true;
        continue;
      }
      this.advance();
    }
  }

  private push(
    kind: TokenKind,
    text: string,
    start: SourceLocation,
    extra: { normalized?: string; encoding?: LiteralEncoding } = {},
  ): void {
    this.tokens.push({
      kind,
      text,
      ...start,
      ...extra,
      spaceBefore: this.spaceBefore,
      startOfLine: this.atLineStart,
    });
    this.atLineStart = false;
    this.spaceBefore = false;
  }

  private matches(text: string): boolean {
    for (let i = 0; i < text.length; i += 1) {
      if (this.peek(i) !== text[i]) {
        return false;
      }
    }
    return true;
  }

  private peek(offset = 0): string | undefined {
    return this.chars[this.index + offset]?.ch;
  }

  private advance(): void {
    const char = this.chars[this.index];
    if (!char) {
      return;
    }
    this.index += 1;
    this.lastLine = char.line;
    this.lastColumn = char.column;
  }

  private location(): SourceLocation {
    const char = this.chars[this.index];
    if (char) {
      return { file: this.file, line: char.line, column: char.column };
    }
    return { file: this.file, line: this.lastLine, column: this.lastColumn + 1 };
  }

  private error(location: SourceLocation, message: string): void {
    this.diagnostics.push(diagnostic(
      DIAGNOSTIC_CODES.LEX_ERROR,
      'lex',
      location,
      message,
    ));
  }
}

/** Lexes C source after trigraph and line-splice translation. */
export function lex(source: string, file: string): LexResult {
  const mapped = mapSource(source, file);
  const diagnostics = [...mapped.diagnostics];
  return new Lexer(mapped.chars, diagnostics, file).tokenize();
}
