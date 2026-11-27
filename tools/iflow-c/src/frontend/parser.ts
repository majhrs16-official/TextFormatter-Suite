/**
 * C11 parser.
 *
 * Consumes the preprocessing-token stream produced by the lexer/preprocessor
 * and builds the syntactic AST. It resolves typedef names and ordinary
 * identifiers enough to parse C declarators, but it does not compute layouts,
 * expression types or constant values. Semantic analysis owns those decisions.
 *
 * Unsupported constructs are diagnosed here when the parser can recognize
 * them without semantic information. Everything else is rejected later; the
 * parser never silently drops a construct.
 */

import {
  DIAGNOSTIC_CODES,
  diagnostic,
  type Diagnostic,
  type SourceLocation,
} from '../contract';
import type * as ast from './ast';
import type { Token } from './token';

type TypeBuilder = (base: ast.TypeNode) => ast.TypeNode;

interface ParsedDeclarator {
  readonly name: string | null;
  readonly build: TypeBuilder;
  readonly location: SourceLocation;
}

interface Scope {
  readonly typedefs: Set<string>;
  readonly ordinary: Set<string>;
}

export interface ParseResult {
  readonly translationUnit: ast.TranslationUnit;
  readonly diagnostics: readonly Diagnostic[];
}

const STORAGE_CLASSES = new Set([
  'typedef', 'extern', 'static', 'auto', 'register',
]);

const TYPE_QUALIFIERS = new Set([
  'const', 'volatile', 'restrict', '_Atomic',
]);

const PRIMITIVE_WORDS = new Set([
  'void', '_Bool', 'char', 'short', 'int', 'long', 'float', 'double',
  'signed', 'unsigned',
]);

const TYPE_NAME_START = new Set([
  ...PRIMITIVE_WORDS,
  ...TYPE_QUALIFIERS,
  'struct', 'union', 'enum', '_Complex', '_Imaginary', 'typeof',
]);

const RESERVED_WORDS = new Set([
  'auto', 'break', 'case', 'char', 'const', 'continue', 'default', 'do',
  'double', 'else', 'enum', 'extern', 'float', 'for', 'goto', 'if', 'inline',
  'int', 'long', 'register', 'restrict', 'return', 'short', 'signed',
  'sizeof', 'static', 'struct', 'switch', 'typedef', 'union', 'unsigned',
  'void', 'volatile', 'while',
  '_Alignas', '_Alignof', '_Atomic', '_Bool', '_Complex', '_Generic',
  '_Imaginary', '_Noreturn', '_Static_assert', '_Thread_local',
  'asm', 'typeof',
]);

const ASSIGNMENT_OPERATORS = new Set([
  '=', '*=', '/=', '%=', '+=', '-=', '<<=', '>>=', '&=', '^=', '|=',
]);

const BINARY_PRECEDENCE: Readonly<Record<string, number>> = Object.freeze({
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

const BINARY_OPERATORS = new Set(Object.keys(BINARY_PRECEDENCE));

function syntheticEof(tokens: readonly Token[]): Token {
  const last = tokens[tokens.length - 1];
  return {
    kind: 'eof',
    text: '',
    file: last?.file ?? '<input>',
    line: last?.line ?? 1,
    column: last ? last.column + Math.max(last.text.length, 1) : 1,
    spaceBefore: false,
    startOfLine: false,
  };
}

class Parser {
  private readonly tokens: readonly Token[];
  private readonly diagnostics: Diagnostic[] = [];
  private index = 0;
  private readonly scopes: Scope[] = [{ typedefs: new Set(), ordinary: new Set() }];
  private oldStyleReported = false;

  constructor(tokens: readonly Token[]) {
    const filtered = tokens.filter(
      token => token.kind !== 'newline' && token.kind !== 'eof',
    );
    this.tokens = [...filtered, syntheticEof(filtered)];
  }

  parse(): ParseResult {
    const start = this.token();
    const declarations: ast.ExternalDeclaration[] = [];
    while (!this.atEof()) {
      if (this.at('_Static_assert')) {
        declarations.push(this.parseStaticAssert());
        continue;
      }
      if (this.at('asm') || this.at('__asm__')) {
        declarations.push(this.parseAsmStatement());
        continue;
      }
      if (this.isDeclarationStart()) {
        const declaration = this.parseDeclaration(true);
        if (declaration) {
          declarations.push(declaration);
        }
        continue;
      }
      this.error(`expected declaration, got '${this.text()}'`);
      this.advance();
    }
    return {
      translationUnit: {
        kind: 'translation-unit',
        declarations,
        location: this.loc(start),
      },
      diagnostics: this.diagnostics,
    };
  }

  // ------------------------------------------------------------------ tokens

  private token(offset = 0): Token {
    const position = Math.min(this.index + offset, this.tokens.length - 1);
    return this.tokens[position];
  }

  private text(token: Token = this.token()): string {
    return token.normalized ?? token.text;
  }

  private at(value: string): boolean {
    return this.text() === value;
  }

  private atEof(): boolean {
    return this.token().kind === 'eof';
  }

  private advance(): Token {
    const token = this.token();
    if (this.index < this.tokens.length - 1) {
      this.index += 1;
    }
    return token;
  }

  private consume(value: string): Token | null {
    if (this.at(value)) {
      return this.advance();
    }
    return null;
  }

  private expect(value: string): Token | null {
    if (this.at(value)) {
      return this.advance();
    }
    this.error(`expected '${value}', got '${this.text()}'`);
    return null;
  }

  private loc(token: Token | SourceLocation): SourceLocation {
    return { file: token.file, line: token.line, column: token.column };
  }

  private error(
    message: string,
    at: Token | SourceLocation = this.token(),
  ): void {
    this.diagnostics.push(diagnostic(
      DIAGNOSTIC_CODES.PARSE_ERROR,
      'parse',
      this.loc(at),
      message,
    ));
  }

  private unsupported(token: Token, feature: string): void {
    this.diagnostics.push(diagnostic(
      DIAGNOSTIC_CODES.UNSUPPORTED_FEATURE,
      'parse',
      this.loc(token),
      `unsupported C feature: ${feature}`,
    ));
  }

  private isIdentifier(token: Token = this.token()): boolean {
    return token.kind === 'identifier'
      && !RESERVED_WORDS.has(token.normalized ?? token.text);
  }

  // ------------------------------------------------------------------ scopes

  private pushScope(): void {
    this.scopes.push({ typedefs: new Set(), ordinary: new Set() });
  }

  private popScope(): void {
    if (this.scopes.length > 1) {
      this.scopes.pop();
    }
  }

  private isTypedefName(name: string): boolean {
    for (let index = this.scopes.length - 1; index >= 0; index -= 1) {
      const scope = this.scopes[index];
      if (scope.ordinary.has(name)) {
        return false;
      }
      if (scope.typedefs.has(name)) {
        return true;
      }
    }
    return false;
  }

  private declareTypedef(name: string): void {
    const scope = this.scopes[this.scopes.length - 1];
    scope.ordinary.delete(name);
    scope.typedefs.add(name);
  }

  private declareOrdinary(name: string): void {
    const scope = this.scopes[this.scopes.length - 1];
    scope.typedefs.delete(name);
    scope.ordinary.add(name);
  }

  // ------------------------------------------------------------- declarations

  private isDeclarationStart(): boolean {
    const text = this.text();
    if (text === '_Static_assert') {
      return true;
    }
    if (STORAGE_CLASSES.has(text) || TYPE_QUALIFIERS.has(text)) {
      return true;
    }
    if (PRIMITIVE_WORDS.has(text)) {
      return true;
    }
    if (text === 'struct' || text === 'union' || text === 'enum') {
      return true;
    }
    if (text === 'inline' || text === '_Noreturn') {
      return true;
    }
    if (text === '_Complex' || text === '_Imaginary' || text === 'typeof'
      || text === '_Thread_local' || text === '_Alignas') {
      return true;
    }
    return this.token().kind === 'identifier' && this.isTypedefName(text);
  }

  private parseDeclaration(
    allowFunctionDefinition: boolean,
  ): ast.Declaration | ast.FunctionDefinition | null {
    const start = this.token();
    this.oldStyleReported = false;
    const specifiers = this.parseDeclarationSpecifiers();
    if (this.consume(';')) {
      if (specifiers.type.kind !== 'struct' && specifiers.type.kind !== 'enum') {
        this.error('expected a declarator', start);
      }
      const declaration: ast.Declaration = {
        kind: 'declaration',
        specifiers,
        declarators: [],
        location: this.loc(start),
      };
      return declaration;
    }

    const firstParsed = this.parseDeclarator(false);
    if (firstParsed === null) {
      this.synchronizeDeclaration();
      return null;
    }
    const first = this.applyDeclarator(specifiers, firstParsed);
    if (first.name === null) {
      this.error('expected a declarator', first.location);
    } else if (!specifiers.storage.includes('typedef')) {
      this.declareOrdinary(first.name);
    }
    const firstInitializer = this.consume('=')
      ? this.parseInitializer()
      : null;

    if (allowFunctionDefinition && firstInitializer === null
      && first.type.kind === 'function') {
      if (this.at('{')) {
        return this.parseFunctionDefinition(specifiers, first, start);
      }
      if (this.isDeclarationStart()) {
        if (!this.oldStyleReported) {
          this.unsupported(
            this.token(),
            'old-style function definitions and declarations',
          );
        }
        this.oldStyleReported = false;
        if (this.oldStyleDefinitionAhead()) {
          while (!this.at('{') && !this.atEof()) {
            this.advance();
          }
          if (this.at('{')) {
            return this.parseFunctionDefinition(specifiers, first, start);
          }
        }
        this.synchronizeDeclaration();
        return null;
      }
    }

    const declarators: ast.InitDeclarator[] = [{
      kind: 'init-declarator',
      declarator: first,
      initializer: firstInitializer,
      location: first.location,
    }];

    while (this.consume(',')) {
      const parsed = this.parseDeclarator(false);
      if (parsed === null) {
        this.synchronizeDeclaration();
        break;
      }
      const declarator = this.applyDeclarator(specifiers, parsed);
      if (declarator.name === null) {
        this.error('expected a declarator', declarator.location);
      } else if (!specifiers.storage.includes('typedef')) {
        this.declareOrdinary(declarator.name);
      }
      const initializer = this.consume('=')
        ? this.parseInitializer()
        : null;
      declarators.push({
        kind: 'init-declarator',
        declarator,
        initializer,
        location: declarator.location,
      });
    }

    if (!this.expect(';')) {
      this.synchronizeDeclaration();
    }
    this.registerDeclaration(specifiers, declarators);
    return {
      kind: 'declaration',
      specifiers,
      declarators,
      location: this.loc(start),
    };
  }

  private parseFunctionDefinition(
    specifiers: ast.DeclarationSpecifiers,
    declarator: ast.Declarator,
    start: Token,
  ): ast.FunctionDefinition {
    if (declarator.name === null) {
      this.error('a function definition requires a name', declarator.location);
    } else {
      this.declareOrdinary(declarator.name);
    }
    this.pushScope();
    if (declarator.type.kind === 'function') {
      for (const parameter of declarator.type.parameters) {
        const name = parameter.declarator?.name;
        if (name) {
          this.declareOrdinary(name);
        }
      }
    }
    const body = this.parseCompoundStatement();
    this.popScope();
    return {
      kind: 'function-definition',
      specifiers,
      declarator,
      body,
      location: this.loc(start),
    };
  }

  private registerDeclaration(
    specifiers: ast.DeclarationSpecifiers,
    declarators: readonly ast.InitDeclarator[],
  ): void {
    const isTypedef = specifiers.storage.includes('typedef');
    for (const item of declarators) {
      const name = item.declarator.name;
      if (name === null) {
        continue;
      }
      if (isTypedef) {
        this.declareTypedef(name);
      } else {
        this.declareOrdinary(name);
      }
    }
  }

  private synchronizeDeclaration(): void {
    while (!this.atEof() && !this.at(';') && !this.at('}')) {
      this.advance();
    }
    this.consume(';');
  }

  /**
   * Distinguishes `int f(a) int a; { ... }` from the old-style declaration
   * `int f(a);`. The definition has a `{` after the parameter declarations;
   * the declaration ends before the next declaration.
   */
  private oldStyleDefinitionAhead(): boolean {
    let look = this.index;
    while (look < this.tokens.length) {
      const token = this.tokens[look];
      const text = token.normalized ?? token.text;
      if (token.kind === 'eof') {
        return false;
      }
      if (text === '{') {
        return true;
      }
      if (text === ';') {
        const next = this.tokens[look + 1];
        const nextText = next?.normalized ?? next?.text ?? '';
        if (nextText === '{') {
          return true;
        }
        if (next?.kind !== 'identifier' || !this.isTypedefName(nextText)) {
          if (!this.isDeclarationStartAt(look + 1)) {
            return false;
          }
        }
      }
      look += 1;
    }
    return false;
  }

  private isDeclarationStartAt(index: number): boolean {
    const token = this.tokens[Math.min(index, this.tokens.length - 1)];
    const text = token.normalized ?? token.text;
    if (text === '_Static_assert' || STORAGE_CLASSES.has(text)
      || TYPE_QUALIFIERS.has(text) || PRIMITIVE_WORDS.has(text)
      || text === 'struct' || text === 'union' || text === 'enum'
      || text === 'inline' || text === '_Noreturn' || text === '_Complex'
      || text === '_Imaginary' || text === 'typeof' || text === '_Thread_local'
      || text === '_Alignas') {
      return true;
    }
    return token.kind === 'identifier' && this.isTypedefName(text);
  }

  private parseDeclarationSpecifiers(): ast.DeclarationSpecifiers {
    const start = this.token();
    const storage: ast.StorageClass[] = [];
    const qualifiers: ast.TypeQualifier[] = [];
    const primitive: string[] = [];
    let inline = false;
    let noreturn = false;
    let type: ast.TypeNode | null = null;
    let sawComplex = false;
    let sawAtomic = false;

    while (!this.atEof()) {
      const token = this.token();
      const text = this.text(token);

      if (STORAGE_CLASSES.has(text) && type === null && primitive.length === 0) {
        storage.push(text as ast.StorageClass);
        this.advance();
        continue;
      }
      if (text === 'inline') {
        inline = true;
        this.advance();
        continue;
      }
      if (text === '_Noreturn') {
        noreturn = true;
        this.advance();
        continue;
      }
      if (text === 'const' || text === 'volatile' || text === 'restrict') {
        qualifiers.push(text);
        this.advance();
        continue;
      }
      if (text === '_Atomic') {
        this.advance();
        if (this.at('(')) {
          if (type !== null || primitive.length > 0) {
            this.error('conflicting type specifiers', token);
          }
          this.advance();
          const inner = this.parseTypeName();
          this.expect(')');
          type = {
            kind: 'atomic',
            target: inner,
            qualifiers: [],
            location: this.loc(token),
          };
          sawAtomic = true;
        } else {
          qualifiers.push('_Atomic');
        }
        continue;
      }
      if (text === '_Thread_local') {
        this.unsupported(token, 'threads');
        this.advance();
        continue;
      }
      if (text === '_Alignas') {
        this.unsupported(token, '_Alignas');
        this.advance();
        if (this.at('(')) {
          this.skipBalanced('(', ')');
        }
        continue;
      }
      if (text === 'typeof') {
        this.unsupported(token, 'typeof');
        this.advance();
        if (this.at('(')) {
          this.skipBalanced('(', ')');
        }
        type = { kind: 'invalid', qualifiers: [], location: this.loc(token) };
        continue;
      }
      if (text === 'struct' || text === 'union') {
        if (type !== null || primitive.length > 0) {
          this.error('conflicting type specifiers', token);
        }
        type = this.parseStructOrUnion(text === 'union');
        continue;
      }
      if (text === 'enum') {
        if (type !== null || primitive.length > 0) {
          this.error('conflicting type specifiers', token);
        }
        type = this.parseEnum();
        continue;
      }
      if (PRIMITIVE_WORDS.has(text)) {
        if (type !== null) {
          this.error('conflicting type specifiers', token);
          this.advance();
          continue;
        }
        primitive.push(text);
        this.advance();
        continue;
      }
      if (text === '_Complex' || text === '_Imaginary') {
        this.unsupported(token, text);
        sawComplex = true;
        this.advance();
        continue;
      }
      if (type === null && primitive.length === 0
        && token.kind === 'identifier' && this.isTypedefName(text)) {
        type = {
          kind: 'named',
          name: text,
          qualifiers: [],
          location: this.loc(token),
        };
        this.advance();
        continue;
      }
      break;
    }

    if (type === null && primitive.length > 0) {
      type = this.buildPrimitiveType(primitive, start, sawComplex);
    }
    if (type === null) {
      if (!sawComplex) {
        this.error('expected a type specifier', start);
      }
      type = { kind: 'invalid', qualifiers: [], location: this.loc(start) };
    }

    if (qualifiers.includes('_Atomic')) {
      const filtered = qualifiers.filter(item => item !== '_Atomic');
      qualifiers.length = 0;
      qualifiers.push(...filtered);
      if (!sawAtomic) {
        type = {
          kind: 'atomic',
          target: type,
          qualifiers: [],
          location: this.loc(start),
        };
      }
    }
    if (qualifiers.length > 0) {
      type = this.withQualifiers(type, qualifiers);
    }

    return {
      kind: 'declaration-specifiers',
      storage,
      qualifiers,
      inline,
      noreturn,
      type,
      location: this.loc(start),
    };
  }

  private buildPrimitiveType(
    words: readonly string[],
    start: Token,
    sawComplex: boolean,
  ): ast.TypeNode {
    const has = (word: string): boolean => words.includes(word);
    const longs = words.filter(word => word === 'long').length;
    const signed = has('signed');
    const unsigned = has('unsigned');
    const fail = (message: string): ast.TypeNode => {
      this.error(message, start);
      return { kind: 'invalid', qualifiers: [], location: this.loc(start) };
    };

    if (sawComplex) {
      // The unsupported diagnostic was already emitted; keep a concrete base
      // type so later phases do not cascade on a second failure.
    }
    if (signed && unsigned) {
      return fail('a type cannot be both signed and unsigned');
    }
    if (has('void')) {
      if (words.length !== 1) {
        return fail("'void' cannot be combined with other type specifiers");
      }
      return { kind: 'primitive', name: 'void', qualifiers: [], location: this.loc(start) };
    }
    if (has('_Bool')) {
      if (words.length !== 1) {
        return fail("'_Bool' cannot be combined with other type specifiers");
      }
      return { kind: 'primitive', name: '_Bool', qualifiers: [], location: this.loc(start) };
    }
    if (has('float')) {
      if (words.length !== 1) {
        return fail("'float' cannot be combined with other type specifiers");
      }
      return { kind: 'primitive', name: 'float', qualifiers: [], location: this.loc(start) };
    }
    if (has('double')) {
      if (longs > 1 || has('short') || has('char') || has('int')
        || signed || unsigned) {
        return fail('invalid floating-point type specifiers');
      }
      const name: ast.PrimitiveTypeName = longs === 1 ? 'long double' : 'double';
      return { kind: 'primitive', name, qualifiers: [], location: this.loc(start) };
    }
    if (has('char')) {
      if (longs > 0 || has('short') || has('int') || has('double') || has('float')) {
        return fail('invalid character type specifiers');
      }
      const name: ast.PrimitiveTypeName = signed
        ? 'signed char'
        : unsigned
          ? 'unsigned char'
          : 'char';
      return { kind: 'primitive', name, qualifiers: [], location: this.loc(start) };
    }
    if (has('short')) {
      if (longs > 0) {
        return fail("'short' cannot be combined with 'long'");
      }
      const name: ast.PrimitiveTypeName = unsigned ? 'unsigned short' : 'short';
      return { kind: 'primitive', name, qualifiers: [], location: this.loc(start) };
    }
    if (longs > 0) {
      if (longs > 2) {
        return fail("too many 'long' specifiers");
      }
      const name: ast.PrimitiveTypeName = longs === 2
        ? unsigned ? 'unsigned long long' : 'long long'
        : unsigned ? 'unsigned long' : 'long';
      return { kind: 'primitive', name, qualifiers: [], location: this.loc(start) };
    }
    if (has('int') || words.length === 0 || words.every(
      word => word === 'signed' || word === 'unsigned',
    )) {
      const name: ast.PrimitiveTypeName = unsigned ? 'unsigned int' : 'int';
      return { kind: 'primitive', name, qualifiers: [], location: this.loc(start) };
    }
    return fail(`invalid type specifiers: ${words.join(' ')}`);
  }

  private withQualifiers(
    type: ast.TypeNode,
    qualifiers: readonly ast.TypeQualifier[],
  ): ast.TypeNode {
    return {
      ...type,
      qualifiers: [...type.qualifiers, ...qualifiers],
    } as ast.TypeNode;
  }

  private parseStructOrUnion(isUnion: boolean): ast.TypeNode {
    const start = this.advance();
    let tag: string | null = null;
    if (this.isIdentifier()) {
      tag = this.text();
      this.advance();
    }
    let members: ast.StructMember[] | null = null;
    if (this.consume('{')) {
      const list: ast.StructMember[] = [];
      while (!this.at('}') && !this.atEof()) {
        if (this.at('_Static_assert')) {
          list.push(this.parseStaticAssert());
          continue;
        }
        const memberStart = this.token();
        const specifiers = this.parseDeclarationSpecifiers();
        if (this.consume(';')) {
          const anonymous = specifiers.type.kind === 'struct'
            && specifiers.type.tag === null
            && specifiers.type.members !== null;
          if (!anonymous) {
            this.error('expected a field declarator', memberStart);
          }
          list.push({
            kind: 'field-declaration',
            specifiers,
            declarators: [],
            location: this.loc(memberStart),
          });
          continue;
        }
        const declarators: ast.Declarator[] = [];
        while (!this.atEof()) {
          if (this.at(':')) {
            this.unsupported(this.token(), 'bitfields');
            this.advance();
            this.parseAssignmentExpression();
            break;
          }
          const parsed = this.parseDeclarator(false);
          if (parsed === null) {
            break;
          }
          const declarator = this.applyDeclarator(specifiers, parsed);
          if (declarator.name === null) {
            this.error('expected a field name', declarator.location);
          }
          declarators.push(declarator);
          if (this.consume(':')) {
            this.unsupported(this.token(), 'bitfields');
            this.parseAssignmentExpression();
          }
          if (!this.consume(',')) {
            break;
          }
        }
        if (!this.expect(';')) {
          this.synchronizeDeclaration();
        }
        list.push({
          kind: 'field-declaration',
          specifiers,
          declarators,
          location: this.loc(memberStart),
        });
      }
      this.expect('}');
      if (list.length === 0) {
        this.error('a struct or union must declare at least one member', start);
      }
      members = list;
    }
    if (tag === null && members === null) {
      this.error(`${isUnion ? 'union' : 'struct'} requires a tag or a body`, start);
    }
    return {
      kind: 'struct',
      tag,
      isUnion,
      members,
      qualifiers: [],
      location: this.loc(start),
    };
  }

  private parseEnum(): ast.TypeNode {
    const start = this.advance();
    let tag: string | null = null;
    if (this.isIdentifier()) {
      tag = this.text();
      this.advance();
    }
    let enumerators: ast.Enumerator[] | null = null;
    if (this.consume('{')) {
      const list: ast.Enumerator[] = [];
      while (!this.at('}') && !this.atEof()) {
        if (!this.isIdentifier()) {
          this.error('expected an enumerator name');
          this.advance();
          continue;
        }
        const nameToken = this.token();
        const name = this.text();
        this.advance();
        let value: ast.Expression | null = null;
        if (this.consume('=')) {
          value = this.parseConditionalExpression();
        }
        list.push({
          kind: 'enumerator',
          name,
          value,
          location: this.loc(nameToken),
        });
        this.declareOrdinary(name);
        if (!this.consume(',')) {
          break;
        }
      }
      this.expect('}');
      if (list.length === 0) {
        this.error('an enum must declare at least one enumerator', start);
      }
      enumerators = list;
    }
    if (tag === null && enumerators === null) {
      this.error('enum requires a tag or a body', start);
    }
    return {
      kind: 'enum',
      tag,
      enumerators,
      qualifiers: [],
      location: this.loc(start),
    };
  }

  // --------------------------------------------------------------- declarators

  private parseDeclarator(allowAbstract: boolean): ParsedDeclarator | null {
    const start = this.token();
    const pointers: Array<{
      readonly qualifiers: ast.TypeQualifier[];
      readonly location: SourceLocation;
    }> = [];
    while (this.at('*')) {
      const token = this.advance();
      pointers.push({
        qualifiers: this.parsePointerQualifiers(),
        location: this.loc(token),
      });
    }
    const direct = this.parseDirectDeclarator(allowAbstract);
    return {
      name: direct.name,
      location: this.loc(start),
      build: (base: ast.TypeNode): ast.TypeNode => {
        let type = base;
        for (let index = pointers.length - 1; index >= 0; index -= 1) {
          type = {
            kind: 'pointer',
            target: type,
            qualifiers: pointers[index].qualifiers,
            location: pointers[index].location,
          };
        }
        return direct.build(type);
      },
    };
  }

  private parsePointerQualifiers(): ast.TypeQualifier[] {
    const qualifiers: ast.TypeQualifier[] = [];
    while (this.at('const') || this.at('volatile') || this.at('restrict')
      || this.at('_Atomic')) {
      qualifiers.push(this.text() as ast.TypeQualifier);
      this.advance();
    }
    return qualifiers;
  }

  private parseDirectDeclarator(allowAbstract: boolean): {
    readonly name: string | null;
    readonly build: TypeBuilder;
  } {
    let name: string | null = null;
    let build: TypeBuilder = base => base;

    if (this.at('(') && this.shouldGroupDeclarator(allowAbstract)) {
      this.advance();
      const inner = this.parseDeclarator(allowAbstract);
      this.expect(')');
      if (inner) {
        name = inner.name;
        build = inner.build;
      }
    } else if (this.isIdentifier()) {
      name = this.text();
      this.advance();
    }

    while (!this.atEof()) {
      if (this.at('[')) {
        build = this.parseArraySuffix(build);
        continue;
      }
      if (this.at('(')) {
        build = this.parseFunctionSuffix(build);
        continue;
      }
      break;
    }
    return { name, build };
  }

  private shouldGroupDeclarator(allowAbstract: boolean): boolean {
    if (!this.at('(')) {
      return false;
    }
    if (!allowAbstract) {
      return true;
    }
    const next = this.token(1);
    if (next.kind === 'eof' || this.text(next) === ')') {
      return false;
    }
    return !this.isTypeNameStart(next);
  }

  private isTypeNameStart(token: Token): boolean {
    const text = token.normalized ?? token.text;
    if (TYPE_NAME_START.has(text)) {
      return true;
    }
    return token.kind === 'identifier' && this.isTypedefName(text);
  }

  private parseArraySuffix(previous: TypeBuilder): TypeBuilder {
    const start = this.advance();
    const qualifiers: ast.TypeQualifier[] = [];
    let parameterStatic = false;
    while (this.at('const') || this.at('volatile') || this.at('restrict')
      || this.at('_Atomic') || this.at('static')) {
      if (this.at('static')) {
        parameterStatic = true;
      } else {
        qualifiers.push(this.text() as ast.TypeQualifier);
      }
      this.advance();
    }
    let length: ast.Expression | null = null;
    if (this.at('*')) {
      this.unsupported(this.token(), 'VLA');
      this.advance();
    } else if (!this.at(']')) {
      length = this.parseAssignmentExpression();
    }
    this.expect(']');
    return (base: ast.TypeNode): ast.TypeNode => previous({
      kind: 'array',
      element: base,
      length,
      qualifiers,
      parameterStatic,
      location: this.loc(start),
    });
  }

  private parseFunctionSuffix(previous: TypeBuilder): TypeBuilder {
    const start = this.advance();
    const parameters: ast.ParameterDeclaration[] = [];
    let variadic = false;
    this.pushScope();

    if (!this.at(')') && !this.atEof()) {
      if (this.at('void') && this.text(this.token(1)) === ')') {
        this.advance();
      } else if (this.isIdentifier()
        && !this.isTypeNameStart(this.token())
        && this.text(this.token(1)) !== ':') {
        // K&R identifier list. It is recognized here so the diagnostic is
        // precise instead of cascading into a missing type specifier.
        this.unsupported(this.token(), 'old-style function definitions and declarations');
        this.oldStyleReported = true;
        while (!this.at(')') && !this.atEof()) {
          this.advance();
        }
      } else {
        while (!this.atEof()) {
          if (this.at('...')) {
            this.unsupported(this.token(), 'variadic functions');
            this.advance();
            variadic = true;
            break;
          }
          const parameterStart = this.token();
          const specifiers = this.parseDeclarationSpecifiers();
          const before = this.index;
          const parsed = this.parseDeclarator(true);
          const hasDeclarator = this.index > before;
          const declarator = hasDeclarator && parsed
            ? this.applyDeclarator(specifiers, parsed)
            : null;
          if (declarator?.name) {
            this.declareOrdinary(declarator.name);
          }
          parameters.push({
            kind: 'parameter',
            specifiers,
            declarator,
            location: this.loc(parameterStart),
          });
          if (!this.consume(',')) {
            break;
          }
        }
      }
    }
    this.expect(')');
    this.popScope();
    return (base: ast.TypeNode): ast.TypeNode => previous({
      kind: 'function',
      result: base,
      parameters,
      variadic,
      qualifiers: [],
      location: this.loc(start),
    });
  }

  private applyDeclarator(
    specifiers: ast.DeclarationSpecifiers,
    parsed: ParsedDeclarator,
  ): ast.Declarator {
    return {
      kind: 'declarator',
      name: parsed.name,
      type: parsed.build(specifiers.type),
      location: parsed.location,
    };
  }

  private parseTypeName(): ast.TypeNode {
    const start = this.token();
    const specifiers = this.parseDeclarationSpecifiers();
    if (specifiers.storage.length > 0 || specifiers.inline || specifiers.noreturn) {
      this.error('storage class or function specifier is not allowed in a type name', start);
    }
    const before = this.index;
    const parsed = this.parseDeclarator(true);
    if (this.index === before || parsed === null) {
      return specifiers.type;
    }
    if (parsed.name !== null) {
      this.error('a type name cannot declare an identifier', this.token());
    }
    return parsed.build(specifiers.type);
  }

  // --------------------------------------------------------------- initializers

  private parseInitializer(): ast.Initializer {
    const start = this.token();
    if (this.at('{')) {
      this.advance();
      const items: ast.Initializer[] = [];
      if (this.at('}')) {
        this.error('empty initializer is not valid C11', start);
      }
      while (!this.at('}') && !this.atEof()) {
        const designators = this.parseDesignators();
        const item = this.parseInitializer();
        items.push(this.withDesignators(item, designators));
        if (!this.consume(',')) {
          break;
        }
      }
      this.expect('}');
      return {
        kind: 'list-initializer',
        designators: [],
        items,
        location: this.loc(start),
      };
    }
    return {
      kind: 'expression-initializer',
      designators: [],
      expression: this.parseAssignmentExpression(),
      location: this.loc(start),
    };
  }

  private parseDesignators(): ast.Designator[] {
    const designators: ast.Designator[] = [];
    while (true) {
      if (this.at('.')) {
        const start = this.advance();
        if (!this.isIdentifier()) {
          this.error('expected a field name after designator');
          break;
        }
        designators.push({
          kind: 'field-designator',
          name: this.text(),
          location: this.loc(start),
        });
        this.advance();
        continue;
      }
      if (this.at('[')) {
        const start = this.advance();
        const index = this.parseConditionalExpression();
        this.expect(']');
        designators.push({
          kind: 'array-designator',
          index,
          location: this.loc(start),
        });
        continue;
      }
      break;
    }
    if (designators.length > 0) {
      this.expect('=');
    }
    return designators;
  }

  private withDesignators(
    initializer: ast.Initializer,
    designators: readonly ast.Designator[],
  ): ast.Initializer {
    if (designators.length === 0) {
      return initializer;
    }
    return { ...initializer, designators } as ast.Initializer;
  }

  // ---------------------------------------------------------------- statements

  private parseCompoundStatement(): ast.CompoundStatement {
    const start = this.token();
    this.expect('{');
    this.pushScope();
    const items: ast.Statement[] = [];
    while (!this.at('}') && !this.atEof()) {
      const before = this.index;
      if (this.at('_Static_assert')) {
        items.push(this.parseStaticAssert());
        continue;
      }
      if (this.isIdentifier() && this.text(this.token(1)) === ':') {
        items.push(this.parseStatement());
        continue;
      }
      if (this.isDeclarationStart()) {
        const declaration = this.parseDeclaration(false);
        if (declaration) {
          if (declaration.kind === 'declaration') {
            items.push(declaration);
          } else {
            this.error('a function definition is not allowed here', this.token());
          }
        }
        if (this.index === before) {
          this.advance();
        }
        continue;
      }
      const statement = this.parseStatement();
      items.push(statement);
      if (this.index === before) {
        this.advance();
      }
    }
    this.expect('}');
    this.popScope();
    return {
      kind: 'compound-statement',
      items,
      location: this.loc(start),
    };
  }

  private parseStatement(): ast.Statement {
    const start = this.token();
    const text = this.text();

    if (text === '{') {
      return this.parseCompoundStatement();
    }
    if (text === 'if') {
      return this.parseIfStatement();
    }
    if (text === 'switch') {
      return this.parseSwitchStatement();
    }
    if (text === 'while') {
      return this.parseWhileStatement();
    }
    if (text === 'do') {
      return this.parseDoWhileStatement();
    }
    if (text === 'for') {
      return this.parseForStatement();
    }
    if (text === 'goto') {
      this.advance();
      if (this.at('*')) {
        this.unsupported(this.token(), 'computed goto');
        while (!this.at(';') && !this.atEof()) {
          this.advance();
        }
        this.expect(';');
        return { kind: 'goto-statement', label: '', location: this.loc(start) };
      }
      if (!this.isIdentifier()) {
        this.error('expected a label after goto');
        this.expect(';');
        return { kind: 'goto-statement', label: '', location: this.loc(start) };
      }
      const label = this.text();
      this.advance();
      this.expect(';');
      return { kind: 'goto-statement', label, location: this.loc(start) };
    }
    if (text === 'continue') {
      this.advance();
      this.expect(';');
      return { kind: 'continue-statement', location: this.loc(start) };
    }
    if (text === 'break') {
      this.advance();
      this.expect(';');
      return { kind: 'break-statement', location: this.loc(start) };
    }
    if (text === 'return') {
      this.advance();
      const expression = this.at(';') ? null : this.parseExpression();
      this.expect(';');
      return {
        kind: 'return-statement',
        expression,
        location: this.loc(start),
      };
    }
    if (text === 'case') {
      this.advance();
      const expression = this.parseConditionalExpression();
      this.expect(':');
      const statement = this.parseStatement();
      return {
        kind: 'case-statement',
        expression,
        statement,
        location: this.loc(start),
      };
    }
    if (text === 'default') {
      this.advance();
      this.expect(':');
      const statement = this.parseStatement();
      return {
        kind: 'default-statement',
        statement,
        location: this.loc(start),
      };
    }
    if (text === 'asm' || text === '__asm__') {
      return this.parseAsmStatement();
    }
    if (text === '_Static_assert') {
      return this.parseStaticAssert();
    }
    if (text === ';') {
      this.advance();
      return { kind: 'empty-statement', location: this.loc(start) };
    }
    if (this.isIdentifier() && this.text(this.token(1)) === ':') {
      const label = this.text();
      this.advance();
      this.advance();
      const statement = this.parseStatement();
      return {
        kind: 'labeled-statement',
        label,
        statement,
        location: this.loc(start),
      };
    }
    if (this.isDeclarationStart()) {
      this.error('a declaration is not a statement in C11');
      const declaration = this.parseDeclaration(false);
      if (declaration && declaration.kind === 'declaration') {
        return declaration;
      }
      return { kind: 'empty-statement', location: this.loc(start) };
    }

    const expression = this.parseExpression();
    this.expect(';');
    return {
      kind: 'expression-statement',
      expression,
      location: this.loc(start),
    };
  }

  private parseIfStatement(): ast.Statement {
    const start = this.advance();
    this.expect('(');
    const condition = this.parseExpression();
    this.expect(')');
    const thenBranch = this.parseStatement();
    const elseBranch = this.consume('else') ? this.parseStatement() : null;
    return {
      kind: 'if-statement',
      condition,
      thenBranch,
      elseBranch,
      location: this.loc(start),
    };
  }

  private parseSwitchStatement(): ast.Statement {
    const start = this.advance();
    this.expect('(');
    const expression = this.parseExpression();
    this.expect(')');
    const body = this.parseStatement();
    return {
      kind: 'switch-statement',
      expression,
      body,
      location: this.loc(start),
    };
  }

  private parseWhileStatement(): ast.Statement {
    const start = this.advance();
    this.expect('(');
    const condition = this.parseExpression();
    this.expect(')');
    const body = this.parseStatement();
    return {
      kind: 'while-statement',
      condition,
      body,
      location: this.loc(start),
    };
  }

  private parseDoWhileStatement(): ast.Statement {
    const start = this.advance();
    const body = this.parseStatement();
    this.expect('while');
    this.expect('(');
    const condition = this.parseExpression();
    this.expect(')');
    this.expect(';');
    return {
      kind: 'do-while-statement',
      body,
      condition,
      location: this.loc(start),
    };
  }

  private parseForStatement(): ast.Statement {
    const start = this.advance();
    this.expect('(');
    this.pushScope();
    let init: ast.Declaration | ast.Expression | null = null;
    if (this.at(';')) {
      this.advance();
    } else if (this.isDeclarationStart()) {
      const declaration = this.parseDeclaration(false);
      if (declaration && declaration.kind === 'declaration') {
        init = declaration;
      } else {
        this.synchronizeDeclaration();
      }
    } else {
      init = this.parseExpression();
      this.expect(';');
    }

    const condition = this.at(';') ? null : this.parseExpression();
    this.expect(';');
    const post = this.at(')') ? null : this.parseExpression();
    this.expect(')');
    const body = this.parseStatement();
    this.popScope();
    return {
      kind: 'for-statement',
      init,
      condition,
      post,
      body,
      location: this.loc(start),
    };
  }

  private parseAsmStatement(): ast.AsmStatement {
    const start = this.advance();
    let volatile = false;
    let inline = false;
    let sawGoto = false;
    while (!this.atEof()) {
      if (this.at('volatile') || this.at('__volatile__')) {
        volatile = true;
        this.advance();
        continue;
      }
      if (this.at('inline')) {
        inline = true;
        this.unsupported(this.token(), 'asm inline');
        this.advance();
        continue;
      }
      if (this.at('goto')) {
        sawGoto = true;
        this.unsupported(this.token(), 'asm goto');
        this.advance();
        continue;
      }
      break;
    }
    this.expect('(');
    const templateParts = this.parseStringParts();
    if (templateParts.length === 0) {
      this.error('expected an asm template string');
    }
    const template = templateParts.join('');
    const outputs: ast.AsmOperand[] = [];
    const inputs: ast.AsmOperand[] = [];
    const clobbers: string[] = [];
    const gotoLabels: string[] = [];

    if (this.consume(':')) {
      while (!this.at(':') && !this.at(')') && !this.atEof()) {
        outputs.push(this.parseAsmOperand());
        if (!this.consume(',')) {
          break;
        }
      }
    }
    if (this.consume(':')) {
      while (!this.at(':') && !this.at(')') && !this.atEof()) {
        inputs.push(this.parseAsmOperand());
        if (!this.consume(',')) {
          break;
        }
      }
    }
    if (this.consume(':')) {
      while (!this.at(':') && !this.at(')') && !this.atEof()) {
        const parts = this.parseStringParts();
        if (parts.length === 0) {
          this.error('expected a clobber string');
          break;
        }
        clobbers.push(parts.join(''));
        if (!this.consume(',')) {
          break;
        }
      }
    }
    if (this.consume(':')) {
      while (!this.at(')') && !this.atEof()) {
        if (!this.isIdentifier()) {
          this.error('expected a goto label');
          break;
        }
        gotoLabels.push(this.text());
        this.advance();
        if (!this.consume(',')) {
          break;
        }
      }
      if (gotoLabels.length > 0 && !sawGoto) {
        this.error('asm labels require asm goto', start);
      }
    }
    this.expect(')');
    this.expect(';');
    return {
      kind: 'asm-statement',
      volatile,
      inline,
      template,
      outputs,
      inputs,
      clobbers,
      gotoLabels,
      location: this.loc(start),
    };
  }

  private parseAsmOperand(): ast.AsmOperand {
    const start = this.token();
    let name: string | null = null;
    if (this.consume('[')) {
      if (this.isIdentifier()) {
        name = this.text();
        this.advance();
      } else {
        this.error('expected an asm operand name');
      }
      this.expect(']');
    }
    const constraintParts = this.parseStringParts();
    if (constraintParts.length === 0) {
      this.error('expected an asm constraint string');
    }
    let expression: ast.Expression | null = null;
    if (this.consume('(')) {
      expression = this.parseAssignmentExpression();
      this.expect(')');
    } else {
      this.error('expected an asm operand expression');
    }
    return {
      kind: 'asm-operand',
      name,
      constraint: constraintParts.join(''),
      expression,
      location: this.loc(start),
    };
  }

  private parseStringParts(): string[] {
    const parts: string[] = [];
    while (this.token().kind === 'string-literal') {
      const token = this.advance();
      if (token.encoding === 'L' || token.encoding === 'u' || token.encoding === 'U') {
        this.unsupported(token, 'wide characters');
      }
      parts.push(token.text);
    }
    return parts;
  }

  private parseStaticAssert(): ast.StaticAssertDeclaration {
    const start = this.advance();
    this.expect('(');
    const expression = this.parseConditionalExpression();
    this.expect(',');
    const parts = this.parseStringParts();
    if (parts.length === 0) {
      this.error('expected a message string in _Static_assert');
    }
    this.expect(')');
    this.expect(';');
    return {
      kind: 'static-assert',
      expression,
      message: parts.join(''),
      location: this.loc(start),
    };
  }

  // --------------------------------------------------------------- expressions

  private parseExpression(): ast.Expression {
    let expression = this.parseAssignmentExpression();
    while (this.consume(',')) {
      const start = expression.location;
      const right = this.parseAssignmentExpression();
      expression = {
        kind: 'comma',
        left: expression,
        right,
        location: start,
      };
    }
    return expression;
  }

  private parseAssignmentExpression(): ast.Expression {
    const left = this.parseConditionalExpression();
    const operator = this.text();
    if (ASSIGNMENT_OPERATORS.has(operator)) {
      this.advance();
      const right = this.parseAssignmentExpression();
      return {
        kind: 'assignment',
        operator: operator as ast.AssignmentOperator,
        left,
        right,
        location: left.location,
      };
    }
    return left;
  }

  private parseConditionalExpression(): ast.Expression {
    const condition = this.parseBinaryExpression(1);
    if (!this.consume('?')) {
      return condition;
    }
    const whenTrue = this.parseExpression();
    this.expect(':');
    const whenFalse = this.parseConditionalExpression();
    return {
      kind: 'conditional',
      condition,
      whenTrue,
      whenFalse,
      location: condition.location,
    };
  }

  private parseBinaryExpression(minimumPrecedence: number): ast.Expression {
    let left = this.parseUnaryExpression();
    while (!this.atEof()) {
      const operator = this.text();
      if (!BINARY_OPERATORS.has(operator)) {
        break;
      }
      const precedence = BINARY_PRECEDENCE[operator];
      if (precedence < minimumPrecedence) {
        break;
      }
      this.advance();
      const right = this.parseBinaryExpression(precedence + 1);
      left = {
        kind: 'binary',
        operator: operator as ast.BinaryOperator,
        left,
        right,
        location: left.location,
      };
    }
    return left;
  }

  private parseUnaryExpression(): ast.Expression {
    const start = this.token();
    const text = this.text();

    if (text === '++' || text === '--' || text === '&' || text === '*'
      || text === '+' || text === '-' || text === '~' || text === '!') {
      this.advance();
      const operand = this.parseUnaryExpression();
      return {
        kind: 'unary',
        operator: text as ast.UnaryOperator,
        operand,
        location: this.loc(start),
      };
    }
    if (text === 'sizeof') {
      this.advance();
      if (this.at('(') && this.isTypeNameStart(this.token(1))) {
        this.advance();
        const type = this.parseTypeName();
        this.expect(')');
        return {
          kind: 'sizeof',
          operandType: type,
          expression: null,
          location: this.loc(start),
        };
      }
      return {
        kind: 'sizeof',
        operandType: null,
        expression: this.parseUnaryExpression(),
        location: this.loc(start),
      };
    }
    if (text === '_Alignof') {
      this.advance();
      this.expect('(');
      const type = this.parseTypeName();
      this.expect(')');
      return { kind: 'alignof', type, location: this.loc(start) };
    }
    if (text === '_Generic') {
      this.unsupported(start, '_Generic');
      this.advance();
      if (this.at('(')) {
        this.skipBalanced('(', ')');
      }
      return { kind: 'invalid', location: this.loc(start) };
    }
    if (text === 'typeof') {
      this.unsupported(start, 'typeof');
      this.advance();
      if (this.at('(')) {
        this.skipBalanced('(', ')');
      }
      return { kind: 'invalid', location: this.loc(start) };
    }
    if (this.at('(') && this.text(this.token(1)) === '{') {
      this.unsupported(start, 'statement expressions');
      this.skipBalanced('(', ')');
      return { kind: 'invalid', location: this.loc(start) };
    }
    if (this.at('(') && this.isTypeNameStart(this.token(1))) {
      this.advance();
      const type = this.parseTypeName();
      this.expect(')');
      if (this.at('{')) {
        const initializer = this.parseInitializer();
        return {
          kind: 'compound-literal',
          type,
          initializer,
          location: this.loc(start),
        };
      }
      const expression = this.parseUnaryExpression();
      return {
        kind: 'cast',
        type,
        expression,
        location: this.loc(start),
      };
    }
    return this.parsePostfixExpression();
  }

  private parsePostfixExpression(): ast.Expression {
    let expression = this.parsePrimaryExpression();
    while (!this.atEof()) {
      if (this.consume('[')) {
        const index = this.parseExpression();
        this.expect(']');
        expression = {
          kind: 'subscript',
          object: expression,
          index,
          location: expression.location,
        };
        continue;
      }
      if (this.consume('(')) {
        const args: ast.Expression[] = [];
        if (!this.at(')')) {
          while (!this.atEof()) {
            args.push(this.parseAssignmentExpression());
            if (!this.consume(',')) {
              break;
            }
          }
        }
        this.expect(')');
        expression = {
          kind: 'call',
          callee: expression,
          arguments: args,
          location: expression.location,
        };
        continue;
      }
      if (this.at('.') || this.at('->')) {
        const arrow = this.at('->');
        this.advance();
        if (!this.isIdentifier()) {
          this.error('expected a member name');
          break;
        }
        const name = this.text();
        this.advance();
        expression = {
          kind: 'member',
          object: expression,
          name,
          arrow,
          location: expression.location,
        };
        continue;
      }
      if (this.at('++') || this.at('--')) {
        const operator = this.text() as ast.PostfixOperator;
        this.advance();
        expression = {
          kind: 'postfix',
          operator,
          operand: expression,
          location: expression.location,
        };
        continue;
      }
      break;
    }
    return expression;
  }

  private parsePrimaryExpression(): ast.Expression {
    const token = this.token();
    const start = this.loc(token);

    if (this.isIdentifier()) {
      const name = this.text();
      this.advance();
      return { kind: 'identifier', name, location: start };
    }
    if (token.kind === 'pp-number') {
      this.advance();
      return { kind: 'number-literal', text: token.text, location: start };
    }
    if (token.kind === 'character-constant') {
      this.advance();
      if (token.encoding === 'L' || token.encoding === 'u' || token.encoding === 'U') {
        this.unsupported(token, 'wide characters');
      } else if (token.encoding === 'u8') {
        this.unsupported(token, 'u8 character constants');
      }
      return {
        kind: 'character-literal',
        text: token.text,
        encoding: token.encoding ?? 'none',
        location: start,
      };
    }
    if (token.kind === 'string-literal') {
      const parts: ast.StringLiteralPart[] = [];
      while (this.token().kind === 'string-literal') {
        const part = this.advance();
        if (part.encoding === 'L' || part.encoding === 'u' || part.encoding === 'U') {
          this.unsupported(part, 'wide characters');
        }
        parts.push({ text: part.text, encoding: part.encoding ?? 'none' });
      }
      return { kind: 'string-literal', parts, location: start };
    }
    if (this.consume('(')) {
      const expression = this.parseExpression();
      this.expect(')');
      return expression;
    }

    this.error(`expected an expression, got '${this.text(token)}'`, token);
    if (token.kind !== 'eof' && ![';', ',', ')', ']', '}', ':'].includes(this.text(token))) {
      this.advance();
    }
    return { kind: 'invalid', location: start };
  }

  private skipBalanced(open: string, close: string): void {
    if (!this.at(open)) {
      return;
    }
    let depth = 0;
    while (!this.atEof()) {
      if (this.at(open)) {
        depth += 1;
      } else if (this.at(close)) {
        depth -= 1;
        if (depth === 0) {
          this.advance();
          return;
        }
      }
      this.advance();
    }
    this.error(`unterminated '${open}'`);
  }
}

/** Parses a preprocessing-token stream into the syntactic C11 AST. */
export function parse(tokens: readonly Token[]): ParseResult {
  return new Parser(tokens).parse();
}
