/**
 * Integer constant expressions for `#if` / `#elif`.
 *
 * The preprocessor uses 64-bit `intmax_t` arithmetic. Evaluation short-circuits
 * `&&` and `||`, so a division by zero in an unchosen branch is not an error.
 */

import { DIAGNOSTIC_CODES, diagnostic, type Diagnostic, type SourceLocation } from '../contract';
import type { Token } from './token';

type Node =
  | { readonly kind: 'number'; readonly value: bigint }
  | { readonly kind: 'unary'; readonly operator: string; readonly operand: Node }
  | {
      readonly kind: 'binary';
      readonly operator: string;
      readonly left: Node;
      readonly right: Node;
    }
  | {
      readonly kind: 'conditional';
      readonly condition: Node;
      readonly whenTrue: Node;
      readonly whenFalse: Node;
    };

const PRECEDENCE: Readonly<Record<string, number>> = Object.freeze({
  '||': 1,
  '&&': 2,
  '|': 3,
  '^': 4,
  '&': 5,
  '==': 6,
  '!=': 6,
  '<': 7,
  '>': 7,
  '<=': 7,
  '>=': 7,
  '<<': 8,
  '>>': 8,
  '+': 9,
  '-': 9,
  '*': 10,
  '/': 10,
  '%': 10,
});

function wrap(value: bigint): bigint {
  return BigInt.asIntN(64, value);
}

function textOf(token: Token | undefined): string {
  return token ? token.normalized ?? token.text : '';
}

class ExpressionParser {
  private index = 0;

  constructor(
    private readonly tokens: readonly Token[],
    private readonly file: string,
    private readonly diagnostics: Diagnostic[],
  ) {}

  parse(): bigint {
    if (this.tokens.length === 0) {
      this.error(this.location(), 'empty preprocessor expression');
      return 0n;
    }
    const node = this.parseConditional();
    if (this.index < this.tokens.length) {
      this.error(this.location(), `unexpected token in preprocessor expression: ${this.tokens[this.index].text}`);
    }
    return this.evaluate(node);
  }

  private parseConditional(): Node {
    const condition = this.parseBinary(1);
    if (!this.match('?')) {
      return condition;
    }
    const whenTrue = this.parseConditional();
    this.expect(':');
    const whenFalse = this.parseConditional();
    return { kind: 'conditional', condition, whenTrue, whenFalse };
  }

  private parseBinary(minimum: number): Node {
    let left = this.parseUnary();
    while (true) {
      const operator = textOf(this.peek());
      const precedence = PRECEDENCE[operator];
      if (precedence === undefined || precedence < minimum) {
        return left;
      }
      this.index += 1;
      const right = this.parseBinary(precedence + 1);
      left = { kind: 'binary', operator, left, right };
    }
  }

  private parseUnary(): Node {
    const operator = textOf(this.peek());
    if (operator === '+' || operator === '-' || operator === '!' || operator === '~') {
      this.index += 1;
      return { kind: 'unary', operator, operand: this.parseUnary() };
    }
    return this.parsePrimary();
  }

  private parsePrimary(): Node {
    const token = this.peek();
    if (!token) {
      this.error(this.location(), 'unexpected end of preprocessor expression');
      return { kind: 'number', value: 0n };
    }
    if (token.text === '(') {
      this.index += 1;
      const node = this.parseConditional();
      this.expect(')');
      return node;
    }
    this.index += 1;
    if (token.kind === 'pp-number') {
      return { kind: 'number', value: this.parseInteger(token) };
    }
    if (token.kind === 'character-constant') {
      return { kind: 'number', value: this.parseCharacter(token) };
    }
    if (token.kind === 'identifier') {
      return { kind: 'number', value: 0n };
    }
    this.error(token, `unexpected token in preprocessor expression: ${token.text}`);
    return { kind: 'number', value: 0n };
  }

  private parseInteger(token: Token): bigint {
    let text = token.text;
    const hexadecimal = /^0[xX]/.test(text);
    const floating = hexadecimal ? /[.pP]/.test(text) : /[.eE]/.test(text);
    if (floating) {
      this.error(token, `floating constant in preprocessor expression: ${text}`);
      return 0n;
    }
    text = text.replace(/[uUlL]+$/, '');
    if (/^0[bB]/.test(text)) {
      this.error(token, 'binary integer literals are not C11');
      return 0n;
    }
    let value: bigint;
    try {
      if (/^0[xX][0-9a-fA-F]+$/.test(text)) {
        value = BigInt(text);
      } else if (/^0[0-7]*$/.test(text)) {
        value = BigInt(text);
      } else if (/^[1-9][0-9]*$/.test(text)) {
        value = BigInt(text);
      } else {
        this.error(token, `invalid integer constant: ${token.text}`);
        return 0n;
      }
    } catch {
      this.error(token, `invalid integer constant: ${token.text}`);
      return 0n;
    }
    return wrap(value);
  }

  private parseCharacter(token: Token): bigint {
    let text = token.text;
    const prefix = text.startsWith('u8') ? 'u8'
      : text.startsWith('u') || text.startsWith('U') || text.startsWith('L')
        ? text[0] : 'none';
    if (prefix !== 'none') {
      this.error(token, 'wide character constants are not supported');
      return 0n;
    }
    const start = text.indexOf("'");
    const end = text.lastIndexOf("'");
    if (start < 0 || end <= start) {
      this.error(token, `invalid character constant: ${token.text}`);
      return 0n;
    }
    const body = text.slice(start + 1, end);
    const values = this.decodeCharacterBody(body, token);
    if (values.length !== 1) {
      this.error(token, 'multi-character character constants are not supported');
      return 0n;
    }
    return wrap(BigInt(values[0]));
  }

  private decodeCharacterBody(body: string, token: Token): number[] {
    const values: number[] = [];
    let index = 0;
    while (index < body.length) {
      const ch = body[index];
      if (ch !== '\\') {
        values.push(ch.codePointAt(0) ?? 0);
        index += 1;
        continue;
      }
      index += 1;
      const escaped = body[index];
      if (escaped === undefined) {
        this.error(token, 'incomplete escape sequence in character constant');
        break;
      }
      index += 1;
      switch (escaped) {
        case "'": values.push(39); break;
        case '"': values.push(34); break;
        case '?': values.push(63); break;
        case '\\': values.push(92); break;
        case 'a': values.push(7); break;
        case 'b': values.push(8); break;
        case 'f': values.push(12); break;
        case 'n': values.push(10); break;
        case 'r': values.push(13); break;
        case 't': values.push(9); break;
        case 'v': values.push(11); break;
        case 'x': {
          let hex = '';
          while (index < body.length && /^[0-9a-fA-F]$/.test(body[index])) {
            hex += body[index];
            index += 1;
          }
          if (!hex) {
            this.error(token, 'empty hexadecimal escape');
          } else {
            values.push(Number.parseInt(hex, 16));
          }
          break;
        }
        default: {
          if (escaped >= '0' && escaped <= '7') {
            let octal = escaped;
            for (let count = 0; count < 2 && index < body.length; count += 1) {
              if (body[index] < '0' || body[index] > '7') {
                break;
              }
              octal += body[index];
              index += 1;
            }
            values.push(Number.parseInt(octal, 8));
          } else {
            this.error(token, `invalid escape sequence: \\${escaped}`);
            values.push(escaped.codePointAt(0) ?? 0);
          }
        }
      }
    }
    return values;
  }

  private evaluate(node: Node): bigint {
    switch (node.kind) {
      case 'number':
        return node.value;
      case 'unary': {
        const value = this.evaluate(node.operand);
        switch (node.operator) {
          case '+': return value;
          case '-': return wrap(-value);
          case '!': return value === 0n ? 1n : 0n;
          case '~': return wrap(~value);
          default: return 0n;
        }
      }
      case 'binary':
        return this.evaluateBinary(node.operator, node.left, node.right);
      case 'conditional':
        return this.evaluate(node.condition) !== 0n
          ? this.evaluate(node.whenTrue)
          : this.evaluate(node.whenFalse);
      default:
        return 0n;
    }
  }

  private evaluateBinary(operator: string, leftNode: Node, rightNode: Node): bigint {
    if (operator === '&&') {
      return this.evaluate(leftNode) !== 0n && this.evaluate(rightNode) !== 0n ? 1n : 0n;
    }
    if (operator === '||') {
      return this.evaluate(leftNode) !== 0n || this.evaluate(rightNode) !== 0n ? 1n : 0n;
    }
    const left = this.evaluate(leftNode);
    const right = this.evaluate(rightNode);
    switch (operator) {
      case '|': return wrap(left | right);
      case '^': return wrap(left ^ right);
      case '&': return wrap(left & right);
      case '==': return left === right ? 1n : 0n;
      case '!=': return left !== right ? 1n : 0n;
      case '<': return left < right ? 1n : 0n;
      case '>': return left > right ? 1n : 0n;
      case '<=': return left <= right ? 1n : 0n;
      case '>=': return left >= right ? 1n : 0n;
      case '<<': return this.shift(left, right, false);
      case '>>': return this.shift(left, right, true);
      case '+': return wrap(left + right);
      case '-': return wrap(left - right);
      case '*': return wrap(left * right);
      case '/':
        if (right === 0n) {
          this.error(this.location(), 'division by zero in preprocessor expression');
          return 0n;
        }
        return wrap(left / right);
      case '%':
        if (right === 0n) {
          this.error(this.location(), 'division by zero in preprocessor expression');
          return 0n;
        }
        return wrap(left % right);
      default:
        return 0n;
    }
  }

  private shift(left: bigint, right: bigint, arithmetic: boolean): bigint {
    if (right < 0n || right >= 64n) {
      this.error(this.location(), 'shift count out of range in preprocessor expression');
      return 0n;
    }
    const amount = Number(right);
    return arithmetic ? wrap(left >> BigInt(amount)) : wrap(left << BigInt(amount));
  }

  private match(text: string): boolean {
    if (textOf(this.peek()) === text) {
      this.index += 1;
      return true;
    }
    return false;
  }

  private expect(text: string): void {
    if (!this.match(text)) {
      this.error(this.location(), `expected '${text}' in preprocessor expression`);
    }
  }

  private peek(): Token | undefined {
    return this.tokens[this.index];
  }

  private location(): SourceLocation {
    const token = this.peek() ?? this.tokens[this.tokens.length - 1];
    if (!token) {
      return { file: this.file, line: 1, column: 1 };
    }
    return { file: token.file, line: token.line, column: token.column };
  }

  private error(location: SourceLocation, message: string): void {
    this.diagnostics.push(diagnostic(
      DIAGNOSTIC_CODES.PREPROCESSOR_ERROR,
      'preprocess',
      location,
      message,
    ));
  }
}

/** Evaluates an already macro-expanded preprocessor expression. */
export function evaluateExpression(
  tokens: readonly Token[],
  file: string,
  diagnostics: Diagnostic[],
): bigint {
  return new ExpressionParser(tokens, file, diagnostics).parse();
}
