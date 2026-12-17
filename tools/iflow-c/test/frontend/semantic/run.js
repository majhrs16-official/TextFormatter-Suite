#!/usr/bin/env node
/**
 * C11 semantic analysis tests.
 *
 * These tests run the real preprocessor, parser and semantic analyzer, then
 * inspect the typed AST. They cover layouts, scopes, expressions, statements,
 * initializers, inline asm and the located diagnostics required by ADR-023.
 */
'use strict';

const assert = require('assert');
const path = require('path');
const { analyze, parse, preprocess } = require('../../../dist');

const includeDir = path.resolve(__dirname, '../../../include');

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

function analyzeSource(source, preprocessOptions = {}) {
  const preprocessed = preprocess(source, 'test.c', preprocessOptions);
  const parsed = parse(preprocessed.tokens);
  const semantic = analyze(parsed.translationUnit);
  return {
    unit: semantic.unit,
    semantic,
    diagnostics: [
      ...preprocessed.diagnostics,
      ...parsed.diagnostics,
      ...semantic.diagnostics,
    ],
  };
}

function valid(source) {
  const result = analyzeSource(source);
  assert.deepStrictEqual(
    result.diagnostics.map(item => item.message),
    [],
  );
  return result.unit;
}

function messages(source) {
  return analyzeSource(source).diagnostics.map(item => item.message);
}

function declarationWith(unit, name) {
  for (const declaration of unit.declarations) {
    if (declaration.kind !== 'declaration') {
      continue;
    }
    for (const item of declaration.declarators) {
      if (item.declarator.name === name) {
        return { declaration, item };
      }
    }
  }
  return null;
}

function declarator(unit, name) {
  const found = declarationWith(unit, name);
  assert.ok(found, `missing declaration for ${name}`);
  return found.item.declarator;
}

function symbol(unit, name) {
  const found = unit.symbols.find(item => item.name === name);
  assert.ok(found, `missing symbol ${name}`);
  return found;
}

function tagType(unit, tag) {
  for (const declaration of unit.declarations) {
    if (declaration.kind !== 'declaration') {
      continue;
    }
    const type = declaration.specifiers.type;
    if ((type.kind === 'struct' || type.kind === 'enum') && type.tag === tag) {
      return type;
    }
  }
  assert.fail(`missing tag ${tag}`);
}

function functionDefinition(unit, name) {
  const found = unit.declarations.find(item => (
    item.kind === 'function-definition' && item.symbol.name === name
  ));
  assert.ok(found, `missing function definition ${name}`);
  return found;
}

function bodyDeclaration(unit, functionName, name) {
  const body = functionDefinition(unit, functionName).body;
  const found = body.items.find(item => (
    item.kind === 'declaration'
    && item.declarators.some(entry => entry.declarator.name === name)
  ));
  assert.ok(found, `missing local declaration ${name}`);
  return found.declarators.find(entry => entry.declarator.name === name);
}

function assertType(type, kind, name) {
  assert.strictEqual(type.kind, kind);
  if (name !== undefined) {
    assert.strictEqual(type.name, name);
  }
}

test('resolves scalar types, typedefs and qualifiers', () => {
  const unit = valid(`
    typedef unsigned long size_t;
    const size_t x = 1;
    char c;
    signed char sc;
    short s;
    long l;
    long long ll;
    float f;
    double d;
    _Bool b;
  `);

  const sizeType = symbol(unit, 'size_t');
  assert.strictEqual(sizeType.kind, 'typedef');
  assertType(sizeType.type, 'integer', 'unsigned long');
  assert.strictEqual(sizeType.type.size, 4);

  const x = symbol(unit, 'x');
  assert.deepStrictEqual(x.type.qualifiers, ['const']);
  assert.strictEqual(x.type.size, 4);

  assertType(symbol(unit, 'c').type, 'integer', 'char');
  assert.strictEqual(symbol(unit, 'c').type.signed, false);
  assert.strictEqual(symbol(unit, 'sc').type.signed, true);
  assert.strictEqual(symbol(unit, 's').type.size, 2);
  assert.strictEqual(symbol(unit, 'l').type.size, 4);
  assert.strictEqual(symbol(unit, 'll').type.size, 8);
  assert.strictEqual(symbol(unit, 'll').type.alignment, 8);
  assert.strictEqual(symbol(unit, 'f').type.size, 4);
  assert.strictEqual(symbol(unit, 'd').type.size, 8);
  assert.strictEqual(symbol(unit, 'b').type.size, 1);
});

test('computes struct, union, anonymous and flexible layouts', () => {
  const unit = valid(`
    struct S { char a; int b; short c; };
    union U { char a; int b; short c; };
    struct N { int x; union { int y; char z; }; };
    struct F { int n; char data[]; };
    enum E { A = 2, B, C = 10 };
  `);

  const s = tagType(unit, 'S');
  assert.strictEqual(s.size, 12);
  assert.strictEqual(s.alignment, 4);
  assert.deepStrictEqual(s.members.map(field => field.offset), [0, 4, 8]);
  assert.strictEqual(s.members[1].type.size, 4);

  const u = tagType(unit, 'U');
  assert.strictEqual(u.size, 4);
  assert.strictEqual(u.alignment, 4);

  const n = tagType(unit, 'N');
  assert.strictEqual(n.size, 8);
  assert.strictEqual(n.members[1].anonymous, true);
  assert.strictEqual(n.members[1].type.isUnion, true);
  assert.strictEqual(n.members[1].offset, 4);

  const f = tagType(unit, 'F');
  assert.strictEqual(f.size, 4);
  assert.strictEqual(f.members[1].type.kind, 'array');
  assert.strictEqual(f.members[1].type.length, null);
  assert.strictEqual(f.members[1].type.flexible, true);

  const e = tagType(unit, 'E');
  assert.strictEqual(e.size, 4);
  assert.deepStrictEqual(e.enumerators.map(item => [item.name, item.value]), [
    ['A', 2n],
    ['B', 3n],
    ['C', 10n],
  ]);
  assert.strictEqual(symbol(unit, 'A').value, 2n);
  assert.strictEqual(symbol(unit, 'B').value, 3n);
});

test('resolves pointers, arrays, atomics and functions', () => {
  const unit = valid(`
    int *p;
    int a[3];
    const int *q;
    _Atomic(int) atom;
    int f(int x, long y);
  `);

  const p = declarator(unit, 'p');
  assert.strictEqual(p.type.kind, 'pointer');
  assertType(p.type.target, 'integer', 'int');
  assert.strictEqual(p.type.size, 4);

  const a = declarator(unit, 'a');
  assert.strictEqual(a.type.kind, 'array');
  assert.strictEqual(a.type.length, 3);
  assert.strictEqual(a.type.size, 12);
  assert.strictEqual(a.type.alignment, 4);

  const q = declarator(unit, 'q');
  assert.strictEqual(q.type.kind, 'pointer');
  assert.deepStrictEqual(q.type.target.qualifiers, ['const']);

  const atom = declarator(unit, 'atom');
  assert.strictEqual(atom.type.kind, 'atomic');
  assertType(atom.type.target, 'integer', 'int');
  assert.strictEqual(atom.type.size, 4);

  const f = declarator(unit, 'f');
  assert.strictEqual(f.type.kind, 'function');
  assertType(f.type.result, 'integer', 'int');
  assert.deepStrictEqual(f.type.parameters.map(item => item.name), ['x', 'y']);
  assert.strictEqual(f.type.variadic, false);
  assert.strictEqual(f.type.prototype, true);
});

test('widens narrow atomics to a 32-bit aligned object', () => {
  const unit = valid(`
    _Atomic char narrow;
    _Atomic short half;
    _Atomic long long wide;
    char after;
  `);
  const narrow = declarator(unit, 'narrow').type;
  assert.strictEqual(narrow.size, 4);
  assert.strictEqual(narrow.alignment, 4);
  assert.strictEqual(narrow.target.size, 1);
  const half = declarator(unit, 'half').type;
  assert.strictEqual(half.size, 4);
  assert.strictEqual(half.alignment, 4);
  assert.strictEqual(half.target.size, 2);
  const wide = declarator(unit, 'wide').type;
  assert.strictEqual(wide.size, 8);
  assert.strictEqual(wide.alignment, 8);
  assert.strictEqual(wide.target.size, 8);
  const after = declarator(unit, 'after').type;
  assert.strictEqual(after.kind, 'integer');
});

test('types expressions, casts and integer constants', () => {
  const unit = valid(`
    int main(void) {
      int a = 1 + 2 * 3;
      int b = (int)4.5;
      int c = 1 ? 2 : 3;
      int d = (1, 2);
      int e = (int)(1.0 / 0.0);
      int ch = '\\xFF';
      return sizeof(a) + _Alignof(long long);
    }
  `);

  const a = bodyDeclaration(unit, 'main', 'a').initializer.expression;
  assert.strictEqual(a.kind, 'binary');
  assert.strictEqual(a.constant.kind, 'integer');
  assert.strictEqual(a.constant.value, 7n);
  assertType(a.type, 'integer', 'int');

  const b = bodyDeclaration(unit, 'main', 'b').initializer.expression;
  assert.strictEqual(b.kind, 'cast');
  assert.strictEqual(b.constant.value, 4n);

  const c = bodyDeclaration(unit, 'main', 'c').initializer.expression;
  assert.strictEqual(c.kind, 'conditional');
  assert.strictEqual(c.constant.value, 2n);

  const d = bodyDeclaration(unit, 'main', 'd').initializer.expression;
  assert.strictEqual(d.kind, 'comma');
  assert.strictEqual(d.constant, null);
  assertType(d.type, 'integer', 'int');

  const e = bodyDeclaration(unit, 'main', 'e').initializer.expression;
  assert.strictEqual(e.kind, 'cast');
  assert.strictEqual(e.constant, null);

  const ch = bodyDeclaration(unit, 'main', 'ch').initializer.expression;
  assert.strictEqual(ch.kind, 'character-literal');
  assert.strictEqual(ch.constant.value, 255n);

  const body = functionDefinition(unit, 'main').body;
  const ret = body.items[body.items.length - 1];
  assert.strictEqual(ret.kind, 'return-statement');
  assert.strictEqual(ret.expression.kind, 'binary');
  assert.strictEqual(ret.expression.constant.value, 12n);
  assertType(ret.expression.type, 'integer', 'unsigned long');
  assert.strictEqual(ret.expression.left.kind, 'sizeof');
  assert.strictEqual(ret.expression.left.value, 4);
  assert.strictEqual(ret.expression.right.kind, 'alignof');
  assert.strictEqual(ret.expression.right.value, 8);
});

test('types control flow, labels and switch cases', () => {
  const unit = valid(`
    int main(void) {
      int x = 0;
      for (int i = 0; i < 3; i++) { if (i == 1) continue; x += i; }
      while (x < 10) { x++; if (x == 5) break; }
      do { x--; } while (x > 0);
      switch (x) { case 1: x = 2; break; default: x = 3; }
      goto done;
    done:
      return x;
    }
  `);

  const body = functionDefinition(unit, 'main').body;
  assert.deepStrictEqual(body.items.map(item => item.kind), [
    'declaration',
    'for-statement',
    'while-statement',
    'do-while-statement',
    'switch-statement',
    'goto-statement',
    'labeled-statement',
  ]);

  const forStatement = body.items[1];
  assert.strictEqual(forStatement.init.kind, 'declaration');
  assert.strictEqual(forStatement.condition.kind, 'binary');
  assert.strictEqual(forStatement.post.kind, 'postfix');
  assert.strictEqual(forStatement.body.kind, 'compound-statement');

  const switchStatement = body.items[4];
  assert.strictEqual(switchStatement.body.kind, 'compound-statement');
  const caseStatement = switchStatement.body.items[0];
  assert.strictEqual(caseStatement.kind, 'case-statement');
  assert.strictEqual(caseStatement.value, 1n);
  assert.strictEqual(switchStatement.body.items[2].kind, 'default-statement');

  assert.strictEqual(body.items[5].label, 'done');
  assert.strictEqual(body.items[6].label, 'done');
  assert.strictEqual(body.items[6].statement.kind, 'return-statement');
});

test('types aggregate initializers, designators and brace elision', () => {
  const unit = valid(`
    struct S { int x; int y; };
    int main(void) {
      int a[2][2] = {1, 2, 3, 4};
      struct S s = {.y = 4};
      union U { int a[2]; int b; } u = {1, 2};
      char text[] = "hi";
      return a[1][0] + s.y + u.a[1] + text[0];
    }
  `);

  const a = bodyDeclaration(unit, 'main', 'a');
  assert.strictEqual(a.declarator.type.length, 2);
  assert.strictEqual(a.initializer.kind, 'list-initializer');
  assert.strictEqual(a.initializer.items.length, 2);
  assert.strictEqual(a.initializer.items[0].kind, 'list-initializer');
  assert.strictEqual(a.initializer.items[0].items.length, 2);
  assert.strictEqual(a.initializer.items[1].items.length, 2);

  const s = bodyDeclaration(unit, 'main', 's');
  assert.strictEqual(s.initializer.items[0].designators.length, 1);
  assert.strictEqual(s.initializer.items[0].designators[0].kind, 'field');
  assert.strictEqual(s.initializer.items[0].designators[0].field.name, 'y');
  assert.strictEqual(s.initializer.items[0].designators[0].field.offset, 4);

  const u = bodyDeclaration(unit, 'main', 'u');
  assert.strictEqual(u.initializer.items.length, 1);
  assert.strictEqual(u.initializer.items[0].kind, 'list-initializer');
  assert.strictEqual(u.initializer.items[0].items.length, 2);

  const text = bodyDeclaration(unit, 'main', 'text');
  assert.strictEqual(text.declarator.type.length, 3);
  assert.strictEqual(text.initializer.kind, 'expression-initializer');
  assert.strictEqual(text.initializer.expression.kind, 'string-literal');
  assert.strictEqual(text.initializer.expression.value, 'hi');
  assert.deepStrictEqual(text.initializer.expression.bytes, [104, 105]);
});

test('elides nested aggregates and continues after promoted designators', () => {
  const unit = valid(`
    struct S { char name[4]; int x; };
    struct S arr[2] = {"abc", 1, "def", 2};
    struct T { int a; int b; };
    struct T flat[2] = {1, 2, 3, 4};
    struct N { union { int y; int z; }; int x; };
    struct N n = {.y = 1, 2};
    int main(void) { return arr[1].x + flat[1].b + n.x; }
  `);

  const arr = declarationWith(unit, 'arr').item;
  assert.strictEqual(arr.initializer.items.length, 2);
  assert.strictEqual(arr.initializer.items[0].kind, 'list-initializer');
  assert.strictEqual(arr.initializer.items[0].items.length, 2);
  assert.strictEqual(
    arr.initializer.items[0].items[0].expression.kind,
    'string-literal',
  );

  const n = declarationWith(unit, 'n').item;
  assert.strictEqual(n.initializer.items.length, 2);
  assert.strictEqual(n.initializer.items[0].designators.length, 1);
  assert.strictEqual(n.initializer.items[1].targetType.kind, 'integer');

  assert.ok(messages(
    'struct N { int x; union { int y; int z; }; }; '
    + 'struct N n = {.y = 1, 2};',
  ).includes('excess elements in struct initializer'));
});

test('propagates anonymous qualifiers and rejects ambiguous promotion', () => {
  assert.deepStrictEqual(messages(
    'struct S { const union { int x; }; }; '
    + 'int main(void) { struct S s; s.x = 1; return 0; }',
  ), ['left operand of assignment is not a modifiable lvalue']);
  assert.ok(messages(
    'struct S { struct { int x; }; struct { int x; }; };',
  ).includes("ambiguous promoted field name 'x'"));
});

test('types function definitions, calls and function pointers', () => {
  const unit = valid(`
    int add(int a, int b) { return a + b; }
    int f(int);
    int main(void) {
      int (*p)(int) = f;
      return add(1, 2) + p(3);
    }
  `);

  const add = functionDefinition(unit, 'add');
  assert.strictEqual(add.symbol.defined, true);
  assert.deepStrictEqual(add.parameters.map(item => item.name), ['a', 'b']);
  assertType(add.type.result, 'integer', 'int');

  const body = functionDefinition(unit, 'main').body;
  const ret = body.items[body.items.length - 1];
  const call = ret.expression.left;
  assert.strictEqual(call.kind, 'call');
  assertType(call.functionType.result, 'integer', 'int');
  assert.strictEqual(call.arguments.length, 2);

  const p = bodyDeclaration(unit, 'main', 'p');
  assert.strictEqual(p.declarator.type.kind, 'pointer');
  assert.strictEqual(p.declarator.type.target.kind, 'function');
  assert.strictEqual(ret.expression.right.kind, 'call');
  assert.strictEqual(ret.expression.right.callee.kind, 'identifier');
});

test('types static assertions and inline asm', () => {
  const unit = valid(`
    _Static_assert(sizeof(int) == 4, "int is 32 bits");
    int main(void) {
      int x = 1;
      asm volatile("nop" : "=r"(x) : "r"(x) : "memory");
      return x;
    }
  `);

  const assertion = unit.declarations[0];
  assert.strictEqual(assertion.kind, 'static-assert');
  assert.strictEqual(assertion.value, 1n);
  assert.strictEqual(assertion.message, '"int is 32 bits"');

  const body = functionDefinition(unit, 'main').body;
  const asmStatement = body.items[1];
  assert.strictEqual(asmStatement.kind, 'asm-statement');
  assert.strictEqual(asmStatement.volatile, true);
  assert.strictEqual(asmStatement.inline, false);
  assert.strictEqual(asmStatement.template, 'nop');
  assert.strictEqual(asmStatement.outputs.length, 1);
  assert.strictEqual(asmStatement.outputs[0].constraint, '=r');
  assert.strictEqual(asmStatement.outputs[0].expression.kind, 'identifier');
  assert.strictEqual(asmStatement.inputs.length, 1);
  assert.strictEqual(asmStatement.inputs[0].constraint, 'r');
  assert.deepStrictEqual(asmStatement.clobbers, ['memory']);
});

test('folds unsigned constants and accepts casted floating ICEs', () => {
  const unit = valid(`
    _Static_assert(1u - 2 > 0, "unsigned subtraction");
    _Static_assert(!(-1 < 1u), "unsigned comparison");
    _Static_assert((int)1.5 == 1, "casted floating constant");
    int a[(int)2.5];
    int main(void) { return a[0]; }
  `);

  assert.strictEqual(declarationWith(unit, 'a').item.declarator.type.length, 2);
  assert.ok(messages(
    'int a[(int)(1.5 + 2.5)]; int main(void) { return a[0]; }',
  ).includes('array bound must be an integer constant expression'));
  assert.deepStrictEqual(messages('_Static_assert(1.5, "bad");'), [
    'expression is not an integer constant expression',
  ]);
});

test('completes incomplete arrays and applies storage linkage', () => {
  const unit = valid(`
    static int s;
    extern int e;
    int a[] = {1, 2, 3};
    int f(void) { static int x; return x; }
  `);

  assert.strictEqual(symbol(unit, 's').linkage, 'internal');
  assert.strictEqual(symbol(unit, 'e').linkage, 'external');
  assert.strictEqual(symbol(unit, 'a').type.length, 3);
  assert.strictEqual(symbol(unit, 'a').type.size, 12);

  const x = bodyDeclaration(unit, 'f', 'x').declarator.symbol;
  assert.strictEqual(x.storageDuration, 'static');
  assert.strictEqual(x.linkage, 'none');
});

test('inherits internal linkage and reuses block-scope declarations', () => {
  const unit = valid(`
    static int f(void);
    int f(void) { return 0; }
    static int x;
    extern int x;
    int main(void) {
      extern int x;
      int f(void);
      return f() + x;
    }
  `);

  assert.strictEqual(symbol(unit, 'f').linkage, 'internal');
  assert.strictEqual(symbol(unit, 'x').linkage, 'internal');
  assert.strictEqual(
    bodyDeclaration(unit, 'main', 'x').declarator.symbol,
    symbol(unit, 'x'),
  );
  assert.strictEqual(
    bodyDeclaration(unit, 'main', 'f').declarator.symbol,
    symbol(unit, 'f'),
  );
  assert.ok(messages('int f(void); static int f(void);')
    .includes("conflicting linkage for 'f'"));
});

test('honors typedef shadowing across scopes', () => {
  const unit = valid(`
    typedef int T;
    int main(void) {
      int T = 3;
      { typedef long T; T x = 4; }
      return T;
    }
  `);

  const localT = bodyDeclaration(unit, 'main', 'T');
  assertType(localT.declarator.type, 'integer', 'int');
  const inner = functionDefinition(unit, 'main').body.items[1];
  assert.strictEqual(inner.kind, 'compound-statement');
  const innerT = inner.items[0].declarators[0];
  assertType(innerT.declarator.type, 'integer', 'long');
});

test('accepts atomics, restrict and enum arithmetic', () => {
  const unit = valid(`
    enum E { A = 1 };
    _Atomic(int) global = 0;
    int main(void) {
      int value = 1;
      int *restrict p = &value;
      enum E e = A;
      _Atomic(int) local = 2;
      return e + *p + local;
    }
  `);

  const global = symbol(unit, 'global');
  assert.strictEqual(global.type.kind, 'atomic');
  assert.strictEqual(global.type.target.kind, 'integer');
  assert.strictEqual(global.type.size, 4);
});

test('types C11 stdatomic.h macros and private atomic builtins', () => {
  const result = analyzeSource(`
    #include <stdatomic.h>
    int main(void) {
      atomic_int value = 1;
      atomic_llong wide = 2;
      atomic_flag flag = ATOMIC_FLAG_INIT;
      int expected = 1;
      atomic_init(&value, 7);
      atomic_store_explicit(&value, 8, memory_order_release);
      int loaded = atomic_load_explicit(&value, memory_order_acquire);
      int old = atomic_exchange_explicit(&value, 9, memory_order_acq_rel);
      int ok = atomic_compare_exchange_weak_explicit(
        &value, &expected, 10, memory_order_seq_cst, memory_order_relaxed);
      int fetched = atomic_fetch_add_explicit(&value, 2, memory_order_relaxed);
      long long swapped = atomic_fetch_xor(&wide, 1);
      if (atomic_flag_test_and_set_explicit(&flag, memory_order_seq_cst)) {
        atomic_flag_clear_explicit(&flag, memory_order_release);
      }
      atomic_thread_fence(memory_order_seq_cst);
      atomic_signal_fence(memory_order_acquire);
      return loaded + old + ok + fetched + (int)swapped
        + kill_dependency(1) + atomic_is_lock_free(&value);
    }
  `, { includePaths: [includeDir] });
  assert.deepStrictEqual(result.diagnostics.map(item => item.message), []);
  const builtins = [];
  const visit = value => {
    if (value === null || typeof value !== 'object') {
      return;
    }
    if (value.kind === 'builtin-call') {
      builtins.push(value);
    }
    for (const child of Object.values(value)) {
      if (Array.isArray(child)) {
        child.forEach(visit);
      } else {
        visit(child);
      }
    }
  };
  visit(result.unit);
  for (const name of [
    '__iflow_atomic_exchange',
    '__iflow_atomic_compare_exchange',
    '__iflow_atomic_fetch_add',
    '__iflow_atomic_fetch_xor',
    '__iflow_atomic_load',
    '__iflow_atomic_store',
    '__iflow_atomic_fence',
    '__iflow_atomic_is_lock_free',
  ]) {
    assert.ok(builtins.some(item => item.builtin.includes(name)), `missing ${name}`);
  }
});

test('validates atomic builtin objects, operands and orders', () => {
  const messageList = (source, preprocessOptions = {}) => (
    analyzeSource(source, preprocessOptions).diagnostics
  );
  const nonAtomic = messageList(
    'int main(void) { int plain = 1; return __iflow_atomic_load(&plain); }',
  );
  assert.ok(nonAtomic.some(
    item => item.message.includes('requires a pointer to an atomic object'),
  ));
  const atomicFloat = messageList(
    '_Atomic float f; int main(void) { return __iflow_atomic_load(&f); }',
  );
  assert.ok(atomicFloat.some(
    item => item.message.includes("atomic operation on '_Atomic(float)'"),
  ));
  const constExpected = messageList(`
    _Atomic int value;
    int main(void) {
      const int expected = 1;
      return __iflow_atomic_compare_exchange_strong(&value, &expected, 2);
    }
  `);
  assert.ok(constExpected.some(
    item => item.message.includes('modifiable pointer'),
  ));
  const pointerBitwise = messageList(`
    _Atomic(int *) cursor;
    int main(void) { return __iflow_atomic_fetch_or(&cursor, 1); }
  `);
  assert.ok(pointerBitwise.some(
    item => item.message.includes('requires an atomic integer object'),
  ));
  const badOrder = messageList(`
    _Atomic int value;
    int main(void) {
      return __iflow_atomic_load_explicit(&value, (int *)0);
    }
  `);
  assert.ok(badOrder.some(item => item.message.includes('memory_order')));
  const badArity = messageList(
    '_Atomic int value; int main(void) { __iflow_atomic_store(&value); return 0; }',
  );
  assert.ok(badArity.some(
    item => item.message.includes('expects 2 argument(s), got 1'),
  ));
});

test('reports declaration and type errors', () => {
  assert.ok(messages('int main(void) { return nope; }')
    .includes("use of undeclared identifier 'nope'"));
  assert.ok(messages('int x = 1; int x = 2;')
    .includes("redefinition of 'x'"));
  assert.deepStrictEqual(messages('int main(void) { int x = 1; int x = 2; }'), [
    "redefinition of 'x'",
  ]);
  assert.ok(messages('int x; long x;')
    .includes("conflicting types for 'x'"));
  assert.ok(messages('int main(void) { const int x = 1; x = 2; return x; }')
    .includes('left operand of assignment is not a modifiable lvalue'));
  assert.ok(messages('int main(void) { const int x = 1; int *p = &x; return 0; }')
    .includes("cannot initialize 'int *' with 'const int *'"));
  assert.ok(messages('int main(void) { int a[2], b[2]; a = b; return 0; }')
    .includes('left operand of assignment is not a modifiable lvalue'));
  assert.ok(messages('struct S; struct S s;')
    .includes('object has incomplete type'));
  assert.deepStrictEqual(messages('void v;'), [
    "object has incomplete type 'void'",
  ]);
  assert.ok(messages('int f(void); int main(void) { int x = f; return x; }')
    .some(item => item.includes("cannot initialize 'int' with 'int () *'")));
  assert.ok(messages('int f(int a, int b); int main(void) { return f(1); }')
    .includes('function expects 2 argument(s), got 1'));
  assert.ok(messages('int main(void) { int *p; return p; }')
    .includes("cannot return 'int *' from a function returning 'int'"));
  assert.ok(messages('void f(void) { return 1; }')
    .includes('void function must not return a value'));
  assert.ok(messages('int f(void) { return; }')
    .includes('non-void function must return a value'));
});

test('assigns structs with arrays but rejects const subobjects', () => {
  valid(`
    struct S { int a[2]; };
    int main(void) { struct S x, y; x = y; return 0; }
  `);
  assert.deepStrictEqual(messages(
    'struct S { const int a[2]; }; '
    + 'int main(void) { struct S x, y; x = y; return 0; }',
  ), ['left operand of assignment is not a modifiable lvalue']);
});

test('reports pointer, enum, storage and literal errors', () => {
  valid(`
    int f(void);
    int main(void) {
      int value = 0;
      int *p = &value;
      void *v = p;
      return f == f && v == p && p < p + 1;
    }
  `);
  assert.ok(messages(
    'int main(void) { void *p; p = p + 1; return 0; }',
  ).includes('pointer arithmetic requires a complete object type'));
  assert.ok(messages(
    'int f(void); int main(void) { return f < f; }',
  ).includes('relational comparison requires compatible complete object pointers'));
  assert.ok(messages(
    'struct S; int main(void) { struct S *p; return p < p; }',
  ).includes('relational comparison requires compatible complete object pointers'));
  assert.ok(messages(
    'int main(void) { int **p; const int **q = p; return 0; }',
  ).includes("cannot initialize 'const int * *' with 'int * *'"));
  assert.ok(messages('enum E;').includes("enum 'E' requires a definition"));
  assert.ok(messages(
    'int main(void) { for (static int i = 0; i < 1; i++) {} return 0; }',
  ).includes("'static' is not valid in a for declaration"));
  assert.ok(messages('int main(void) { int x = 1lul; return x; }')
    .includes("invalid integer suffix 'lul'"));
  assert.ok(messages('int main(void) { double x = 0x1.2; return 0; }')
    .includes("invalid hexadecimal floating literal '0x1.2'"));
});

test('reports control flow errors', () => {
  assert.ok(messages('int main(void) { break; }')
    .includes('break statement not within a loop or switch'));
  assert.ok(messages('int main(void) { continue; }')
    .includes('continue statement not within a loop'));
  assert.ok(messages('int main(void) { goto nope; }')
    .includes("label 'nope' is not defined"));
  assert.ok(messages('int main(void) { a: ; a: ; }')
    .includes("duplicate label 'a'"));
  assert.ok(messages('int main(void) { int x = 1; switch (x) { case 1: break; case 1: break; } }')
    .includes("duplicate case value '1'"));
  assert.ok(messages('int main(void) { int x = 1; switch (x) { case x: break; } }')
    .includes('case value must be an integer constant expression'));
  assert.ok(messages('int main(void) { switch ((void *)0) { case 1: break; } }')
    .includes('switch expression must have integer type'));
  assert.ok(messages('_Static_assert(0, "bad");')
    .includes('static assertion failed: "bad"'));
});

test('reports initializer errors', () => {
  assert.ok(messages('int main(void) { int a[2] = {1, 2, 3}; return 0; }')
    .includes('excess elements in array initializer'));
  assert.ok(messages('int main(void) { char s[2] = "abc"; return 0; }')
    .includes("string literal is too long for 'char[2]'"));
  assert.ok(messages('struct S { int n; char data[]; }; int main(void) { struct S s = {1, {2}}; return 0; }')
    .includes('flexible array member cannot be initialized'));
  assert.ok(messages('struct S { int n; char data[]; }; int main(void) { struct S s = {.data = {2}}; return 0; }')
    .includes('flexible array member cannot be initialized'));
  assert.ok(messages('int main(void) { int a[2] = {}; return 0; }')
    .some(item => item.includes('empty initializer is not valid C11')));
  assert.ok(messages('struct S { int x; }; int main(void) { struct S s = {1, 2}; return 0; }')
    .includes('excess elements in struct initializer'));
});

test('reports inline asm errors', () => {
  assert.ok(messages('int main(void) { int x; asm("nop" : "=r"(x) : "x"(x)); return x; }')
    .includes("unsupported asm constraint 'x'"));
  assert.ok(messages('int main(void) { int x; asm("nop" : "=i"(x)); return x; }')
    .includes('output operands cannot use the immediate constraint'));
  assert.ok(messages('int main(void) { asm("nop" : "=r"(1)); return 0; }')
    .includes('asm output must be a modifiable lvalue'));
  assert.ok(messages('int main(void) { int x; asm("nop" : : "i"(x)); return x; }')
    .includes('asm immediate input requires an integer constant expression'));
  assert.ok(messages('int main(void) { int x; asm("nop" : : "m"(1)); return x; }')
    .includes('asm memory input requires an lvalue'));
});

test('diagnostics carry semantic phase, code and source location', () => {
  const result = analyzeSource(`
    int main(void) {
      int x = 1;
      x = "bad";
      return x;
    }
  `);
  assert.strictEqual(result.diagnostics.length, 1);
  const diagnostic = result.diagnostics[0];
  assert.strictEqual(diagnostic.severity, 'error');
  assert.strictEqual(diagnostic.phase, 'semantic');
  assert.strictEqual(diagnostic.code, 'IFC0005');
  assert.strictEqual(diagnostic.file, 'test.c');
  assert.strictEqual(diagnostic.line, 4);
  assert.strictEqual(diagnostic.column, 7);
  assert.strictEqual(diagnostic.message, "cannot assign 'char *' to 'int'");
});

console.log(`\n${passed} passed, ${failed} failed`);
if (failed > 0) {
  process.exit(1);
}
