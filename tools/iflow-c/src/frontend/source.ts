/**
 * Translation phases 1–2 for C source.
 *
 * The compiler works on a logical character stream: trigraphs are replaced,
 * physical newlines are normalized and backslash-newline splices are removed.
 * Every logical character keeps the physical line/column it came from, so all
 * later diagnostics point at the original source.
 */

import { DIAGNOSTIC_CODES, diagnostic, type Diagnostic } from '../contract';

export interface MappedChar {
  readonly ch: string;
  readonly line: number;
  readonly column: number;
}

export interface SourceMapResult {
  readonly chars: readonly MappedChar[];
  readonly diagnostics: readonly Diagnostic[];
}

const TRIGRAPHS: Readonly<Record<string, string>> = Object.freeze({
  '??=': '#',
  '??(': '[',
  '??/': '\\',
  '??)': ']',
  "??'": '^',
  '??<': '{',
  '??!': '|',
  '??>': '}',
  '??-': '~',
});

function newlineLengthAt(source: string, index: number): number {
  if (source[index] === '\r') {
    return source[index + 1] === '\n' ? 2 : 1;
  }
  return source[index] === '\n' ? 1 : 0;
}

/**
 * Applies trigraph replacement, line splicing and newline normalization.
 * A malformed trigraph is left as literal `?` characters; it is not silently
 * rewritten.
 */
export function mapSource(source: string, file: string): SourceMapResult {
  const chars: MappedChar[] = [];
  const diagnostics: Diagnostic[] = [];
  let index = source.startsWith('\uFEFF') ? 1 : 0;
  let line = 1;
  let column = 1;

  while (index < source.length) {
    let ch = source[index];
    let consumed = 1;

    const trigraph = source.slice(index, index + 3);
    if (ch === '?' && Object.prototype.hasOwnProperty.call(TRIGRAPHS, trigraph)) {
      ch = TRIGRAPHS[trigraph];
      consumed = 3;
    }

    if (ch === '\\') {
      const newline = newlineLengthAt(source, index + consumed);
      if (newline > 0) {
        index += consumed + newline;
        line += 1;
        column = 1;
        continue;
      }
    }

    if (ch === '\r' || ch === '\n') {
      const newline = newlineLengthAt(source, index);
      chars.push({ ch: '\n', line, column });
      index += newline;
      line += 1;
      column = 1;
      continue;
    }

    chars.push({ ch, line, column });
    index += consumed;
    column += consumed;
  }

  if (chars.some(char => char.ch === '\0')) {
    const first = chars.find(char => char.ch === '\0');
    if (first) {
      diagnostics.push(diagnostic(
        DIAGNOSTIC_CODES.LEX_ERROR,
        'lex',
        { file, line: first.line, column: first.column },
        'NUL character in source',
      ));
    }
  }

  return { chars, diagnostics };
}
