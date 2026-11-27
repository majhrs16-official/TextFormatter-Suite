#!/usr/bin/env node
/**
 * C11 parser tests.
 *
 * The tests run the real preprocessor and lexer, then inspect the syntactic AST.
 * Semantic analysis is a separate phase; these tests only assert that valid C11
 * constructs parse without diagnostics and that excluded or malformed constructs
 * fail with an explicit message.
 */
'use strict';

const assert = require('assert');
const { preprocess, parse } = require('../../../dist');

let passed = 0;
let failed = 0;

function test(name, fn) {
  try {
    fn();
    passed += 1;
    console.log(`PASS ${name}`);
  } catch (error) {
    failed += 1;
    console.error(`FAIL ${name}`);
    console.error(`  ${error.message}`);
    if (error.stack) {
      console.error(error.stack.split('\n').slice(1, 4).join('\n'));
    }
  }
}

function parseSource(source) {
  const preprocessed = preprocess(source, 'test.c');
  const parsed = parse(preprocessed.tokens);
  return {
    translationUnit: parsed.translationUnit,
    diagnostics: [...preprocessed.diagnostics, ...parsed.diagnostics],
  };
}

function ast(source) {
  const result = parseSource(source);
  assert.deepStrictEqual(
    result.diagnostics.map(item => item.message),
    [],
  );
  return result.translationUnit;
}

function messages(source) {
  return parseSource(source).diagnostics.map(item => item.message);
}

function declaration(source, index = 0) {
  const unit = ast(source);
  const item = unit.declarations[index];
  assert.ok(item, `missing declaration ${index}`);
  return item;
}

function firstDeclarator(source) {
  const item = declaration(source);
  assert.strictEqual(item.kind, 'declaration');
  assert.ok(item.declarators.length > 0);
  return item.declarators[0].declarator;
}

function firstType(source) {
  return firstDeclarator(source).type;
}

function functionDefinition(source) {
  const item = declaration(source);
  assert.strictEqual(item.kind, 'function-definition');
  return item;
}

function typeShape(type) {
  if (type.kind === 'pointer') {
    return `pointer(${typeShape(type.target)})`;
  }
  if (type.kind === 'array') {
    return `array(${typeShape(type.element)})`;
  }
  if (type.kind === 'function') {
    return `function(${typeShape(type.result)};${type.parameters.length})`;
  }
  if (type.kind === 'primitive') {
    return type.name;
  }
  if (type.kind === 'named') {
    return `named(${type.name})`;
  }
  if (type.kind === 'struct') {
    return type.isUnion ? 'union' : 'struct';
  }
  if (type.kind === 'enum') {
    return 'enum';
  }
  if (type.kind === 'atomic') {
    return `atomic(${typeShape(type.target)})`;
  }
  return type.kind;
}

test('parses scalar declarations and qualifiers', () => {
  const unit = ast(`
    int x;
    const unsigned long long *p;
    int * const q;
    int _Atomic a;
    _Atomic(int) b;
    long double value;
    unsigned char byte;
  `);
  assert.strictEqual(unit.declarations.length, 7);
  assert.strictEqual(typeShape(firstType('int x;')), 'int');
  assert.strictEqual(
    typeShape(firstType('const unsigned long long *p;')),
    'pointer(unsigned long long)',
  );
  assert.strictEqual(typeShape(firstType('int * const q;')), 'pointer(int)');
  assert.strictEqual(typeShape(firstType('int _Atomic a;')), 'atomic(int)');
  assert.strictEqual(typeShape(firstType('_Atomic(int) b;')), 'atomic(int)');
  assert.strictEqual(typeShape(firstType('long double value;')), 'long double');
  assert.strictEqual(typeShape(firstType('unsigned char byte;')), 'unsigned char');
});

test('resolves declarator precedence', () => {
  assert.strictEqual(
    typeShape(firstType('int *a[3];')),
    'array(pointer(int))',
  );
  assert.strictEqual(
    typeShape(firstType('int (*a)[3];')),
    'pointer(array(int))',
  );
  assert.strictEqual(
    typeShape(firstType('int (*fp)(int);')),
    'pointer(function(int;1))',
  );
  assert.strictEqual(
    typeShape(firstType('int *f(void);')),
    'function(pointer(int);0)',
  );
  assert.strictEqual(
    typeShape(firstType('int (*f(void))(int);')),
    'function(pointer(function(int;1));0)',
  );
  assert.strictEqual(
    typeShape(firstType('int (*f[3])(void);')),
    'array(pointer(function(int;0)))',
  );
});

test('parses function definitions and parameters', () => {
  const definition = functionDefinition(
    'int add(int a, int b) { return a + b; }',
  );
  assert.strictEqual(definition.declarator.name, 'add');
  assert.strictEqual(definition.body.items.length, 1);
  const statement = definition.body.items[0];
  assert.strictEqual(statement.kind, 'return-statement');
  assert.strictEqual(statement.expression.kind, 'binary');
  assert.strictEqual(statement.expression.operator, '+');
  assert.strictEqual(statement.expression.left.name, 'a');
  assert.strictEqual(statement.expression.right.name, 'b');

  const prototype = firstDeclarator('void f(void);');
  assert.strictEqual(typeShape(prototype.type), 'function(void;0)');
  const abstract = firstDeclarator('int f(int (*)(int));');
  assert.strictEqual(typeShape(abstract.type), 'function(int;1)');
  assert.strictEqual(
    abstract.type.parameters[0].declarator.name,
    null,
  );
});

test('keeps typedef names scoped and shadowable', () => {
  assert.deepStrictEqual(messages(`
    typedef int T;
    T f(T x) { T y = x; return y; }
    void g(void) { int T; T = 1; }
    void h(void) { T T; T = 1; }
  `), []);
  assert.ok(messages(`
    typedef int T;
    void f(void) { int T; T x; }
  `).length > 0);
});

test('scopes parameter names across the parameter list', () => {
  assert.deepStrictEqual(messages(`
    typedef int T;
    void f(T x, T y);
  `), []);
  assert.ok(messages(`
    typedef int T;
    void f(int T, T x);
  `).length > 0);
});

test('registers a declarator before parsing its initializer', () => {
  const unit = ast('typedef int T; int T = sizeof(T);');
  const expression = unit.declarations[1]
    .declarators[0].initializer.expression;
  assert.strictEqual(expression.kind, 'sizeof');
  assert.strictEqual(expression.operandType, null);
  assert.strictEqual(expression.expression.kind, 'identifier');
});

test('accepts labels that shadow typedef names', () => {
  assert.deepStrictEqual(messages(`
    typedef int T;
    void f(void) { T: ; }
  `), []);
});

test('parses structs, unions, enums and anonymous members', () => {
  const unit = ast(`
    struct S { int x; union { int y; float z; }; _Static_assert(1, "ok"); };
    union U { int i; float f; };
    enum E { A, B = 2, C };
    typedef struct S S;
    S value;
  `);
  const structType = unit.declarations[0].specifiers.type;
  assert.strictEqual(structType.kind, 'struct');
  assert.strictEqual(structType.members.length, 3);
  assert.strictEqual(structType.members[0].kind, 'field-declaration');
  assert.strictEqual(structType.members[1].declarators.length, 0);
  assert.strictEqual(structType.members[2].kind, 'static-assert');

  const unionType = unit.declarations[1].specifiers.type;
  assert.strictEqual(unionType.isUnion, true);
  assert.strictEqual(unionType.members.length, 2);

  const enumType = unit.declarations[2].specifiers.type;
  assert.strictEqual(enumType.kind, 'enum');
  assert.deepStrictEqual(enumType.enumerators.map(item => item.name), ['A', 'B', 'C']);
  assert.strictEqual(enumType.enumerators[1].value.kind, 'number-literal');

  assert.strictEqual(
    typeShape(unit.declarations[4].declarators[0].declarator.type),
    'named(S)',
  );
});

test('parses initializers and designators', () => {
  const unit = ast(`
    int a[3] = { 1, 2, 3 };
    int b[3] = { [0] = 1, [2] = 3 };
    struct P { int x; int y; };
    struct P p = { .x = 1, .y = 2 };
    char text[] = "hello";
  `);
  assert.strictEqual(unit.declarations[0].declarators[0].initializer.kind, 'list-initializer');
  assert.strictEqual(unit.declarations[0].declarators[0].initializer.items.length, 3);
  const designed = unit.declarations[1].declarators[0].initializer.items;
  assert.strictEqual(designed[0].designators[0].kind, 'array-designator');
  assert.strictEqual(designed[1].designators[0].index.text, '2');
  const structInit = unit.declarations[3].declarators[0].initializer.items;
  assert.strictEqual(structInit[0].designators[0].kind, 'field-designator');
  assert.strictEqual(structInit[0].designators[0].name, 'x');
  assert.strictEqual(
    unit.declarations[4].declarators[0].initializer.expression.kind,
    'string-literal',
  );
});

test('applies C expression precedence and associativity', () => {
  const plus = declaration('int x = 1 + 2 * 3;')
    .declarators[0].initializer.expression;
  assert.strictEqual(plus.operator, '+');
  assert.strictEqual(plus.right.operator, '*');

  const logical = declaration('int x = a || b && c;')
    .declarators[0].initializer.expression;
  assert.strictEqual(logical.operator, '||');
  assert.strictEqual(logical.right.operator, '&&');

  const conditional = declaration('int x = a ? b : c ? d : e;')
    .declarators[0].initializer.expression;
  assert.strictEqual(conditional.kind, 'conditional');
  assert.strictEqual(conditional.whenFalse.kind, 'conditional');

  const assignment = declaration('int x = a = b = c;')
    .declarators[0].initializer.expression;
  assert.strictEqual(assignment.kind, 'assignment');
  assert.strictEqual(assignment.right.kind, 'assignment');

  const comma = declaration('int x = (a, b);')
    .declarators[0].initializer.expression;
  assert.strictEqual(comma.kind, 'comma');

  const postfix = declaration('int x = p->x + s.x + a[i] + f(a, b);')
    .declarators[0].initializer.expression;
  assert.strictEqual(postfix.operator, '+');
  assert.strictEqual(postfix.right.kind, 'call');
  assert.strictEqual(postfix.left.right.kind, 'subscript');
  assert.strictEqual(postfix.left.left.right.kind, 'member');
  assert.strictEqual(postfix.left.left.left.kind, 'member');
  assert.strictEqual(postfix.left.left.left.arrow, true);
});

test('parses control-flow statements and labels', () => {
  const body = functionDefinition(`
    int f(int x) {
      if (x) return 1; else if (x < 0) return -1; else return 0;
      switch (x) { case 1: break; default: return 2; }
      for (int i = 0; i < 3; i++) { continue; }
      while (x) { break; }
      do { x--; } while (x);
      goto done;
      done: ;
      return x;
    }
  `).body;
  assert.strictEqual(body.items[0].kind, 'if-statement');
  assert.strictEqual(body.items[0].elseBranch.kind, 'if-statement');
  assert.strictEqual(body.items[1].kind, 'switch-statement');
  assert.strictEqual(body.items[1].body.items[0].kind, 'case-statement');
  assert.strictEqual(body.items[1].body.items[1].kind, 'default-statement');
  assert.strictEqual(body.items[2].kind, 'for-statement');
  assert.strictEqual(body.items[2].init.kind, 'declaration');
  assert.strictEqual(body.items[3].kind, 'while-statement');
  assert.strictEqual(body.items[4].kind, 'do-while-statement');
  assert.strictEqual(body.items[5].kind, 'goto-statement');
  assert.strictEqual(body.items[6].kind, 'labeled-statement');
  assert.strictEqual(body.items[6].label, 'done');
});

test('parses sizeof, alignof, casts and compound literals', () => {
  const unit = ast(`
    int a = sizeof x;
    int b = sizeof(int);
    int c = _Alignof(int);
    int d = (int)1.5;
    int e = (int){1};
  `);
  assert.strictEqual(unit.declarations[0].declarators[0].initializer.expression.kind, 'sizeof');
  assert.strictEqual(unit.declarations[1].declarators[0].initializer.expression.operandType.kind, 'primitive');
  assert.strictEqual(unit.declarations[2].declarators[0].initializer.expression.kind, 'alignof');
  assert.strictEqual(unit.declarations[3].declarators[0].initializer.expression.kind, 'cast');
  assert.strictEqual(unit.declarations[4].declarators[0].initializer.expression.kind, 'compound-literal');
});

test('parses inline assembly and file-scope asm', () => {
  const body = functionDefinition(`
    void f(void) {
      asm volatile("nop" : "=r"(x) : "r"(y) : "memory");
    }
  `).body;
  const asm = body.items[0];
  assert.strictEqual(asm.kind, 'asm-statement');
  assert.strictEqual(asm.volatile, true);
  assert.strictEqual(asm.outputs.length, 1);
  assert.strictEqual(asm.inputs.length, 1);
  assert.deepStrictEqual(asm.clobbers, ['"memory"']);
  assert.strictEqual(asm.outputs[0].expression.name, 'x');

  const external = declaration('asm("nop");');
  assert.strictEqual(external.kind, 'asm-statement');
});

test('parses _Static_assert at file, block and struct scope', () => {
  const unit = ast(`
    _Static_assert(1, "file");
    struct S { _Static_assert(1, "member"); int x; };
    void f(void) { _Static_assert(1, "block"); }
  `);
  assert.strictEqual(unit.declarations[0].kind, 'static-assert');
  assert.strictEqual(unit.declarations[1].specifiers.type.members[0].kind, 'static-assert');
  assert.strictEqual(
    unit.declarations[2].body.items[0].kind,
    'static-assert',
  );
});

test('concatenates adjacent string literals', () => {
  const expression = declaration('char *s = "a" "b";')
    .declarators[0].initializer.expression;
  assert.strictEqual(expression.kind, 'string-literal');
  assert.strictEqual(expression.parts.length, 2);
  assert.deepStrictEqual(expression.parts.map(item => item.text), ['"a"', '"b"']);
});

test('integrates preprocessing before parsing', () => {
  const unit = ast(`
    #define N 3
    #define ADD(a, b) ((a) + (b))
    int a[N];
    int b = ADD(1, 2);
  `);
  assert.strictEqual(
    unit.declarations[0].declarators[0].declarator.type.length.text,
    '3',
  );
  assert.strictEqual(
    unit.declarations[1].declarators[0].initializer.expression.kind,
    'binary',
  );
});

test('rejects excluded features with explicit diagnostics', () => {
  assert.ok(messages('double _Complex x;').includes('unsupported C feature: _Complex'));
  assert.ok(messages('int x = _Generic(a, int: 1, default: 0);')
    .includes('unsupported C feature: _Generic'));
  assert.ok(messages('typeof(x) y;').includes('unsupported C feature: typeof'));
  assert.ok(messages('void f(void) { asm goto("jmp %l0" ::: : done); done: ; }')
    .includes('unsupported C feature: asm goto'));
  assert.ok(messages('int f(int a, ...);').includes('unsupported C feature: variadic functions'));
  assert.ok(messages('struct S { int x : 3; };').includes('unsupported C feature: bitfields'));
  assert.ok(messages('int a[*];').includes('unsupported C feature: VLA'));
  assert.ok(messages('void f(void) { L"wide"; }').includes('unsupported C feature: wide characters'));
  assert.ok(messages('_Alignas(16) int x;').includes('unsupported C feature: _Alignas'));
  assert.ok(messages('_Thread_local int x;').includes('unsupported C feature: threads'));
  assert.ok(messages('void f(void) { int x = ({ 1; }); }')
    .includes('unsupported C feature: statement expressions'));
  assert.ok(messages('void f(void) { goto *p; }')
    .includes('unsupported C feature: computed goto'));
  assert.ok(messages('int f(a) int a; { return a; }')
    .includes('unsupported C feature: old-style function definitions and declarations'));
});

test('requires declarators and non-empty aggregates', () => {
  assert.ok(messages('int;').includes('expected a declarator'));
  assert.ok(messages('int (*);').includes('expected a declarator'));
  assert.ok(messages('int a, ;').includes('expected a declarator'));
  assert.ok(messages('struct S { int; };').includes('expected a field declarator'));
  assert.ok(messages('struct S { struct T; };').includes('expected a field declarator'));
  assert.ok(messages('struct S {};')
    .includes('a struct or union must declare at least one member'));
  assert.ok(messages('enum E {};')
    .includes('an enum must declare at least one enumerator'));
  assert.deepStrictEqual(messages('struct S { struct { int x; }; };'), []);
  assert.ok(messages('void f(void) { asm("nop" ::: : done); done: ; }')
    .includes('asm labels require asm goto'));
});

test('reports malformed declarations and expressions', () => {
  assert.ok(messages('int x').some(item => item.includes("expected ';'")));
  assert.ok(messages('int x = ;').some(item => item.includes('expected an expression')));
  assert.ok(messages('struct S { int x } ;').some(item => item.includes("expected ';'")));
  assert.ok(messages('enum E { A = };').some(item => item.includes('expected an expression')));
  assert.ok(messages('int x = sizeof(int y);').includes('a type name cannot declare an identifier'));
  assert.ok(messages('void f(void) { 1 + ; }').some(item => item.includes('expected an expression')));
  assert.ok(messages('asm();').includes('expected an asm template string'));
  assert.ok(messages('void f(void) { int x; int y }').some(item => item.includes("expected ';'")));
});

console.log(`\n${passed} passed, ${failed} failed`);
if (failed > 0) {
  process.exit(1);
}
