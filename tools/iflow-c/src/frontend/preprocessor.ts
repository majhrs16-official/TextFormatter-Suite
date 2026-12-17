/**
 * C11 preprocessor.
 *
 * Handles object/function macros, `#`/`##`, includes, conditional inclusion,
 * `#undef`, `#error` and `#pragma once`. Unsupported directives and constructs
 * produce located diagnostics; they are never ignored.
 */

import * as fs from 'fs';
import * as path from 'path';

import {
  DIAGNOSTIC_CODES,
  diagnostic,
  type Diagnostic,
  type SourceLocation,
} from '../contract';
import { lex } from './lexer';
import { evaluateExpression } from './pp-expression';
import type { Token } from './token';

export interface PredefinedMacro {
  readonly name: string;
  /** Replacement tokens; defaults to `1` for a command-line define. */
  readonly value?: string;
  /** When true, removes a predefined macro instead of defining it. */
  readonly undefine?: boolean;
}

export interface PreprocessOptions {
  readonly includePaths?: readonly string[];
  /** Returns undefined when the file does not exist. Defaults to `fs`. */
  readonly readFile?: (file: string) => string | undefined;
  readonly maxIncludeDepth?: number;
  /** Ordered command-line -D/-U operations applied before the source. */
  readonly predefined?: readonly PredefinedMacro[];
}

export interface PreprocessResult {
  readonly tokens: readonly Token[];
  readonly diagnostics: readonly Diagnostic[];
}

interface Macro {
  readonly name: string;
  readonly functionLike: boolean;
  readonly params: readonly string[];
  readonly body: readonly Token[];
  readonly location: SourceLocation;
}

interface ConditionalFrame {
  readonly parentActive: boolean;
  active: boolean;
  taken: boolean;
  seenElse: boolean;
  readonly location: SourceLocation;
}

function tokenText(token: Token | undefined): string {
  return token ? token.normalized ?? token.text : '';
}

function isPunct(token: Token | undefined, text: string): boolean {
  return token !== undefined && tokenText(token) === text;
}

function joinTokens(tokens: readonly Token[]): string {
  let text = '';
  for (const token of tokens) {
    if (text && token.spaceBefore) {
      text += ' ';
    }
    text += token.text;
  }
  return text;
}

function withLocation(token: Token, location: SourceLocation, spaceBefore?: boolean): Token {
  return {
    ...token,
    file: location.file,
    line: location.line,
    column: location.column,
    spaceBefore: spaceBefore ?? token.spaceBefore,
    startOfLine: false,
  };
}

class Preprocessor {
  private readonly macros = new Map<string, Macro>();
  private readonly onceFiles = new Set<string>();
  private readonly output: Token[] = [];
  private readonly diagnostics: Diagnostic[] = [];
  private readonly includePaths: readonly string[];
  private readonly readFile: (file: string) => string | undefined;
  private readonly maxIncludeDepth: number;

  constructor(options: PreprocessOptions) {
    this.includePaths = options.includePaths ?? [];
    this.readFile = options.readFile ?? ((file: string) => {
      try {
        return fs.readFileSync(file, 'utf8');
      } catch {
        return undefined;
      }
    });
    this.maxIncludeDepth = options.maxIncludeDepth ?? 32;
    for (const entry of options.predefined ?? []) {
      this.applyPredefined(entry);
    }
  }

  private applyPredefined(entry: PredefinedMacro): void {
    const location: SourceLocation = {
      file: '<command-line>',
      line: 1,
      column: 1,
    };
    if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(entry.name)) {
      this.error(location, `invalid macro name '${entry.name}'`);
      return;
    }
    if (entry.undefine === true) {
      this.macros.delete(entry.name);
      return;
    }
    const value = entry.value ?? '1';
    const lexed = lex(value, '<command-line>');
    if (lexed.diagnostics.length > 0) {
      this.diagnostics.push(...lexed.diagnostics);
      return;
    }
    const body: Token[] = [];
    for (const token of lexed.tokens) {
      if (token.kind === 'newline' || token.kind === 'eof') {
        continue;
      }
      body.push({
        ...token,
        file: '<command-line>',
        line: 1,
        column: 1,
        startOfLine: false,
      });
    }
    this.macros.set(entry.name, {
      name: entry.name,
      functionLike: false,
      params: [],
      body,
      location,
    });
  }

  run(source: string, file: string): PreprocessResult {
    this.processSource(source, file, 0);
    return { tokens: this.output, diagnostics: this.diagnostics };
  }

  private processSource(
    source: string,
    file: string,
    depth: number,
    includedAt?: SourceLocation,
  ): void {
    if (depth > this.maxIncludeDepth) {
      this.error(
        includedAt ?? { file, line: 1, column: 1 },
        `include depth exceeds ${this.maxIncludeDepth}`,
      );
      return;
    }
    const lexed = lex(source, file);
    this.diagnostics.push(...lexed.diagnostics);
    const conditionals: ConditionalFrame[] = [];
    const pending: Token[] = [];

    const flush = (): void => {
      if (pending.length > 0 && this.active(conditionals)) {
        this.output.push(...this.expandTokens(pending, new Set(), 0));
      }
      pending.length = 0;
    };

    for (const line of splitLines(lexed.tokens)) {
      if (line.length === 0) {
        continue;
      }
      if (this.isDirective(line)) {
        flush();
        this.processDirective(line, file, depth, conditionals);
        continue;
      }
      if (this.active(conditionals)) {
        pending.push(...line);
      }
    }
    flush();

    for (const frame of conditionals) {
      this.error(frame.location, 'unterminated conditional directive');
    }
  }

  private isDirective(line: readonly Token[]): boolean {
    const first = line[0];
    return first !== undefined
      && first.startOfLine
      && tokenText(first) === '#';
  }

  private active(conditionals: readonly ConditionalFrame[]): boolean {
    return conditionals.every(frame => frame.active);
  }

  private processDirective(
    line: readonly Token[],
    file: string,
    depth: number,
    conditionals: ConditionalFrame[],
  ): void {
    const rest = line.slice(1);
    if (rest.length === 0) {
      return;
    }
    const nameToken = rest[0];
    if (nameToken.kind !== 'identifier') {
      this.error(nameToken, `expected a preprocessor directive name, got '${nameToken.text}'`);
      return;
    }
    const name = tokenText(nameToken);
    const argumentsList = rest.slice(1);

    switch (name) {
      case 'if': {
        const parentActive = this.active(conditionals);
        const condition = parentActive && this.evaluateCondition(argumentsList, file);
        conditionals.push({
          parentActive,
          active: parentActive && condition,
          taken: condition,
          seenElse: false,
          location: nameToken,
        });
        return;
      }
      case 'ifdef':
      case 'ifndef': {
        const parentActive = this.active(conditionals);
        const macroName = argumentsList[0];
        if (!macroName || macroName.kind !== 'identifier') {
          this.error(nameToken, `#${name} expects a macro name`);
        }
        const defined = macroName !== undefined
          && macroName.kind === 'identifier'
          && this.macros.has(tokenText(macroName));
        const condition = name === 'ifdef' ? defined : !defined;
        conditionals.push({
          parentActive,
          active: parentActive && condition,
          taken: condition,
          seenElse: false,
          location: nameToken,
        });
        return;
      }
      case 'elif': {
        const frame = conditionals[conditionals.length - 1];
        if (!frame) {
          this.error(nameToken, '#elif without #if');
          return;
        }
        if (frame.seenElse) {
          this.error(nameToken, '#elif after #else');
          return;
        }
        if (frame.parentActive && !frame.taken) {
          const condition = this.evaluateCondition(argumentsList, file);
          frame.active = condition;
          frame.taken = condition;
        } else {
          frame.active = false;
        }
        return;
      }
      case 'else': {
        const frame = conditionals[conditionals.length - 1];
        if (!frame) {
          this.error(nameToken, '#else without #if');
          return;
        }
        if (frame.seenElse) {
          this.error(nameToken, 'duplicate #else');
          return;
        }
        frame.active = frame.parentActive && !frame.taken;
        frame.taken = true;
        frame.seenElse = true;
        return;
      }
      case 'endif': {
        if (conditionals.length === 0) {
          this.error(nameToken, '#endif without #if');
          return;
        }
        conditionals.pop();
        return;
      }
      default:
        break;
    }

    if (!this.active(conditionals)) {
      return;
    }

    switch (name) {
      case 'define':
        this.defineMacro(argumentsList, nameToken);
        return;
      case 'undef':
        this.undefMacro(argumentsList, nameToken);
        return;
      case 'include':
        this.include(argumentsList, file, depth, nameToken);
        return;
      case 'error':
        this.error(nameToken, argumentsList.length === 0
          ? '#error'
          : `#error ${joinTokens(argumentsList)}`);
        return;
      case 'pragma':
        this.pragma(argumentsList, file, nameToken);
        return;
      default:
        this.error(nameToken, `unsupported preprocessor directive: #${name}`);
    }
  }

  private defineMacro(tokens: readonly Token[], nameToken: Token): void {
    const macroNameToken = tokens[0];
    if (!macroNameToken || macroNameToken.kind !== 'identifier') {
      this.error(nameToken, '#define expects a macro name');
      return;
    }
    const name = tokenText(macroNameToken);
    const functionLike = isPunct(tokens[1], '(') && tokens[1].spaceBefore === false;
    let index = 1;
    const params: string[] = [];

    if (functionLike) {
      index = 2;
      if (isPunct(tokens[index], ')')) {
        index += 1;
      } else {
        while (true) {
          const param = tokens[index];
          if (isPunct(param, '...')) {
            this.unsupported(param, 'variadic macros');
            return;
          }
          if (!param || param.kind !== 'identifier') {
            this.error(param ?? nameToken, 'expected a macro parameter name');
            return;
          }
          const paramName = tokenText(param);
          if (params.includes(paramName)) {
            this.error(param, `duplicate macro parameter: ${paramName}`);
            return;
          }
          params.push(paramName);
          index += 1;
          if (isPunct(tokens[index], ',')) {
            index += 1;
            continue;
          }
          if (isPunct(tokens[index], ')')) {
            index += 1;
            break;
          }
          this.error(tokens[index] ?? nameToken, "expected ',' or ')' in macro parameter list");
          return;
        }
      }
    }

    const body = tokens.slice(index);
    if (!this.validateReplacementList(body, functionLike, params, macroNameToken)) {
      return;
    }

    const macro: Macro = {
      name,
      functionLike,
      params,
      body,
      location: macroNameToken,
    };
    const previous = this.macros.get(name);
    if (previous && this.signature(previous) !== this.signature(macro)) {
      this.warning(macroNameToken, `macro redefinition: ${name}`);
    }
    this.macros.set(name, macro);
  }

  private validateReplacementList(
    body: readonly Token[],
    functionLike: boolean,
    params: readonly string[],
    nameToken: Token,
  ): boolean {
    let valid = true;
    for (let index = 0; index < body.length; index += 1) {
      const token = body[index];
      if (isPunct(token, '##')) {
        if (index === 0 || index === body.length - 1) {
          this.error(token, "'##' cannot appear at the edge of a macro replacement list");
          valid = false;
        }
      }
      if (functionLike && isPunct(token, '#')) {
        const next = body[index + 1];
        if (!next || next.kind !== 'identifier'
            || !params.includes(tokenText(next))) {
          this.error(token, "'#' must be followed by a macro parameter");
          valid = false;
        }
      }
    }
    return valid;
  }

  private signature(macro: Macro): string {
    return JSON.stringify({
      functionLike: macro.functionLike,
      params: macro.params,
      body: macro.body.map(token => token.text),
    });
  }

  private undefMacro(tokens: readonly Token[], nameToken: Token): void {
    const macroName = tokens[0];
    if (!macroName || macroName.kind !== 'identifier') {
      this.error(nameToken, '#undef expects a macro name');
      return;
    }
    this.macros.delete(tokenText(macroName));
  }

  private include(
    tokens: readonly Token[],
    file: string,
    depth: number,
    nameToken: Token,
  ): void {
    if (depth >= this.maxIncludeDepth) {
      this.error(nameToken, `include depth exceeds ${this.maxIncludeDepth}`);
      return;
    }
    const expanded = this.expandTokens(tokens, new Set(), 0);
    const header = this.parseHeaderName(expanded, nameToken);
    if (!header) {
      return;
    }
    const resolved = this.resolveInclude(header.name, header.quoted, file);
    if (!resolved) {
      this.error(nameToken, `include file not found: ${header.name}`);
      return;
    }
    if (this.onceFiles.has(resolved.canonical)) {
      return;
    }
    this.processSource(resolved.source, resolved.path, depth + 1, nameToken);
  }

  private parseHeaderName(
    tokens: readonly Token[],
    nameToken: Token,
  ): { name: string; quoted: boolean } | null {
    const first = tokens[0];
    if (!first) {
      this.error(nameToken, '#include expects a header name');
      return null;
    }
    if (first.kind === 'string-literal') {
      if (first.encoding !== 'none') {
        this.error(first, 'header names cannot use a literal encoding prefix');
        return null;
      }
      const name = first.text.slice(1, -1);
      if (!name) {
        this.error(first, 'empty header name');
        return null;
      }
      return { name, quoted: true };
    }
    if (isPunct(first, '<')) {
      let name = '';
      for (let index = 1; index < tokens.length; index += 1) {
        if (isPunct(tokens[index], '>')) {
          if (!name) {
            this.error(first, 'empty header name');
            return null;
          }
          return { name, quoted: false };
        }
        name += tokens[index].text;
      }
      this.error(first, "unterminated header name; expected '>'");
      return null;
    }
    this.error(first, 'expected "file" or <file> after #include');
    return null;
  }

  private resolveInclude(
    name: string,
    quoted: boolean,
    currentFile: string,
  ): { path: string; canonical: string; source: string } | null {
    const candidates: string[] = [];
    if (quoted) {
      candidates.push(path.resolve(path.dirname(currentFile), name));
    }
    for (const includePath of this.includePaths) {
      candidates.push(path.resolve(includePath, name));
    }
    for (const candidate of candidates) {
      const source = this.readFile(candidate);
      if (source !== undefined) {
        return { path: candidate, canonical: candidate, source };
      }
    }
    return null;
  }

  private pragma(tokens: readonly Token[], file: string, nameToken: Token): void {
    const first = tokens[0];
    if (first && first.kind === 'identifier' && tokenText(first) === 'once') {
      if (tokens.length > 1) {
        this.error(tokens[1], "unexpected tokens after '#pragma once'");
        return;
      }
      this.onceFiles.add(path.resolve(file));
      return;
    }
    this.error(nameToken, `unsupported #pragma: ${joinTokens(tokens)}`);
  }

  private evaluateCondition(tokens: readonly Token[], file: string): boolean {
    const defined = this.replaceDefined(tokens);
    const expanded = this.expandTokens(defined, new Set(), 0);
    return evaluateExpression(expanded, file, this.diagnostics) !== 0n;
  }

  private replaceDefined(tokens: readonly Token[]): Token[] {
    const result: Token[] = [];
    for (let index = 0; index < tokens.length; index += 1) {
      const token = tokens[index];
      if (token.kind !== 'identifier' || tokenText(token) !== 'defined') {
        result.push(token);
        continue;
      }
      let cursor = index + 1;
      let parenthesized = false;
      if (isPunct(tokens[cursor], '(')) {
        parenthesized = true;
        cursor += 1;
      }
      const nameToken = tokens[cursor];
      if (!nameToken || nameToken.kind !== 'identifier') {
        this.error(token, 'defined expects a macro name');
        result.push(token);
        continue;
      }
      cursor += 1;
      if (parenthesized) {
        if (!isPunct(tokens[cursor], ')')) {
          this.error(token, "defined expects ')'");
          result.push(token);
          continue;
        }
        cursor += 1;
      }
      result.push({
        kind: 'pp-number',
        text: this.macros.has(tokenText(nameToken)) ? '1' : '0',
        file: token.file,
        line: token.line,
        column: token.column,
        spaceBefore: token.spaceBefore,
        startOfLine: false,
      });
      index = cursor - 1;
    }
    return result;
  }

  private expandTokens(
    tokens: readonly Token[],
    disabled: ReadonlySet<string>,
    depth: number,
  ): Token[] {
    if (depth > 256) {
      const first = tokens[0];
      this.error(first ?? { file: '<macro>', line: 1, column: 1 }, 'macro expansion depth exceeded');
      return [...tokens];
    }
    const result: Token[] = [];
    for (let index = 0; index < tokens.length; index += 1) {
      const token = tokens[index];
      if (token.kind !== 'identifier') {
        result.push(token);
        continue;
      }
      const name = tokenText(token);
      const macro = this.macros.get(name);
      if (!macro || disabled.has(name)) {
        result.push(token);
        continue;
      }
      if (macro.functionLike) {
        const next = tokens[index + 1];
        if (!isPunct(next, '(') || next.spaceBefore) {
          result.push(token);
          continue;
        }
        const parsed = this.parseMacroArguments(tokens, index + 1, token);
        if (!parsed) {
          result.push(token);
          continue;
        }
        index = parsed.next - 1;
        const args = macro.params.length === 0
          && parsed.args.length === 1
          && parsed.args[0].length === 0
          ? []
          : parsed.args;
        const replacement = this.substitute(
          macro, args, token, disabled, depth + 1);
        result.push(...this.expandTokens(
          replacement, new Set(disabled).add(name), depth + 1));
        continue;
      }
      const replacement = this.substitute(macro, [], token, disabled, depth + 1);
      result.push(...this.expandTokens(
        replacement, new Set(disabled).add(name), depth + 1));
    }
    return result;
  }

  private parseMacroArguments(
    tokens: readonly Token[],
    openIndex: number,
    invocation: Token,
  ): { args: Token[][]; next: number } | null {
    const args: Token[][] = [];
    let current: Token[] = [];
    let nesting = 1;
    for (let index = openIndex + 1; index < tokens.length; index += 1) {
      const token = tokens[index];
      if (isPunct(token, '(')) {
        nesting += 1;
        current.push(token);
        continue;
      }
      if (isPunct(token, ')')) {
        nesting -= 1;
        if (nesting === 0) {
          args.push(current);
          return { args, next: index + 1 };
        }
        current.push(token);
        continue;
      }
      if (isPunct(token, ',') && nesting === 1) {
        args.push(current);
        current = [];
        continue;
      }
      current.push(token);
    }
    this.error(invocation, 'unterminated macro argument list');
    return null;
  }

  private substitute(
    macro: Macro,
    args: readonly Token[][],
    invocation: Token,
    disabled: ReadonlySet<string>,
    depth: number,
  ): Token[] {
    const raw = new Map<string, readonly Token[]>();
    const expanded = new Map<string, readonly Token[]>();
    if (macro.functionLike) {
      if (args.length !== macro.params.length) {
        this.error(
          invocation,
          `macro ${macro.name} expects ${macro.params.length} argument(s), got ${args.length}`,
        );
      }
      for (let index = 0; index < macro.params.length; index += 1) {
        const param = macro.params[index];
        const value = args[index] ?? [];
        raw.set(param, value);
        expanded.set(param, this.expandTokens(
          value, new Set(disabled).add(macro.name), depth + 1));
      }
    }

    const result: Token[] = [];
    for (let index = 0; index < macro.body.length; index += 1) {
      const token = macro.body[index];
      if (macro.functionLike && isPunct(token, '#')) {
        const paramToken = macro.body[index + 1];
        if (paramToken && paramToken.kind === 'identifier'
            && macro.params.includes(tokenText(paramToken))) {
          result.push(this.stringify(raw.get(tokenText(paramToken)) ?? [], invocation));
          index += 1;
          continue;
        }
      }
      if (isPunct(token, '##')) {
        const rightToken = macro.body[index + 1];
        const left = result.pop();
        if (!left || !rightToken || index + 1 >= macro.body.length) {
          this.error(token, "'##' requires a token on each side");
          if (left) {
            result.push(left);
          }
          continue;
        }
        const right = rightToken.kind === 'identifier' && macro.params.includes(tokenText(rightToken))
          ? raw.get(tokenText(rightToken)) ?? []
          : [rightToken];
        if (right.length === 0) {
          this.error(rightToken, "empty argument to '##'");
          result.push(left);
          index += 1;
          continue;
        }
        const pasted = this.paste(left, right[0], invocation);
        result.push(pasted);
        for (let rest = 1; rest < right.length; rest += 1) {
          result.push(withLocation(right[rest], invocation));
        }
        index += 1;
        continue;
      }
      if (macro.functionLike && token.kind === 'identifier'
          && macro.params.includes(tokenText(token))) {
        const adjacentToPaste = isPunct(macro.body[index + 1], '##')
          || isPunct(macro.body[index - 1], '##');
        const values = adjacentToPaste
          ? raw.get(tokenText(token)) ?? []
          : expanded.get(tokenText(token)) ?? [];
        for (let valueIndex = 0; valueIndex < values.length; valueIndex += 1) {
          result.push(withLocation(
            values[valueIndex],
            invocation,
            valueIndex === 0 ? token.spaceBefore : values[valueIndex].spaceBefore,
          ));
        }
        continue;
      }
      result.push(withLocation(token, invocation));
    }
    if (result.length > 0) {
      result[0] = { ...result[0], spaceBefore: invocation.spaceBefore };
    }
    return result;
  }

  private stringify(tokens: readonly Token[], invocation: Token): Token {
    let text = '';
    for (let index = 0; index < tokens.length; index += 1) {
      if (index > 0 && tokens[index].spaceBefore) {
        text += ' ';
      }
      text += tokens[index].text;
    }
    const escaped = text.replace(/\\/g, '\\\\').replace(/"/g, '\\"');
    return {
      kind: 'string-literal',
      text: `"${escaped}"`,
      encoding: 'none',
      file: invocation.file,
      line: invocation.line,
      column: invocation.column,
      spaceBefore: invocation.spaceBefore,
      startOfLine: false,
    };
  }

  private paste(left: Token, right: Token, invocation: Token): Token {
    const text = left.text + right.text;
    const lexed = lex(text, invocation.file);
    this.diagnostics.push(...lexed.diagnostics);
    const tokens = lexed.tokens.filter(
      token => token.kind !== 'newline' && token.kind !== 'eof',
    );
    if (tokens.length !== 1) {
      this.error(invocation, `token paste does not form a single token: ${text}`);
      return left;
    }
    return withLocation(tokens[0], invocation, left.spaceBefore);
  }

  private unsupported(token: Token, feature: string): void {
    this.error(token, `unsupported C feature: ${feature}`);
  }

  private error(location: SourceLocation, message: string): void {
    this.diagnostics.push(diagnostic(
      DIAGNOSTIC_CODES.PREPROCESSOR_ERROR,
      'preprocess',
      location,
      message,
    ));
  }

  private warning(location: SourceLocation, message: string): void {
    this.diagnostics.push(diagnostic(
      DIAGNOSTIC_CODES.PREPROCESSOR_ERROR,
      'preprocess',
      location,
      message,
      'warning',
    ));
  }
}

function splitLines(tokens: readonly Token[]): Token[][] {
  const lines: Token[][] = [];
  let current: Token[] = [];
  for (const token of tokens) {
    if (token.kind === 'eof') {
      break;
    }
    if (token.kind === 'newline') {
      lines.push(current);
      current = [];
      continue;
    }
    current.push(token);
  }
  if (current.length > 0) {
    lines.push(current);
  }
  return lines;
}

/** Preprocesses one translation unit. */
export function preprocess(
  source: string,
  file: string,
  options: PreprocessOptions = {},
): PreprocessResult {
  return new Preprocessor(options).run(source, file);
}
