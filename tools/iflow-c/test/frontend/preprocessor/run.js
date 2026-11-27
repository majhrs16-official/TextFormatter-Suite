#!/usr/bin/env node
/**
 * C11 preprocessor tests.
 *
 * Scope: macro expansion, stringification/paste, includes, conditionals,
 * expression evaluation and explicit error paths. Includes use a virtual file
 * system so the test does not depend on the working directory.
 */
'use strict';

const assert = require('assert');
const path = require('path');
const { preprocess } = require('../../../dist');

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

function run(source, files = {}, options = {}) {
  const virtual = new Map(Object.entries(files).map(
    ([file, content]) => [path.resolve(file), content],
  ));
  return preprocess(source, path.resolve('/src/main.c'), {
    includePaths: [path.resolve('/inc')],
    readFile: file => virtual.get(path.resolve(file)),
    ...options,
  });
}

function texts(source, files, options) {
  const result = run(source, files, options);
  assert.deepStrictEqual(result.diagnostics, []);
  return result.tokens.map(token => token.text);
}

function messages(source, files) {
  return run(source, files).diagnostics.map(item => item.message);
}

test('expands object-like macros', () => {
  assert.deepStrictEqual(texts('#define X 1\nX + X'), ['1', '+', '1']);
});

test('expands function-like macros with nested arguments', () => {
  assert.deepStrictEqual(
    texts('#define ADD(a,b) a+b\nADD((1,2),3)'),
    ['(', '1', ',', '2', ')', '+', '3'],
  );
});

test('requires an immediate parenthesis for function macros', () => {
  assert.deepStrictEqual(
    texts('#define F(x) x\nF (1)'),
    ['F', '(', '1', ')'],
  );
});

test('supports zero-argument function macros', () => {
  assert.deepStrictEqual(texts('#define F() 7\nF()'), ['7']);
});

test('expands macros across source lines', () => {
  assert.deepStrictEqual(
    texts('#define F(a,b) a+b\nF(1,\n2)'),
    ['1', '+', '2'],
  );
});

test('stringifies arguments with normalized whitespace', () => {
  assert.deepStrictEqual(
    texts('#define S(x) #x\nS(a   b)'),
    ['"a b"'],
  );
  assert.deepStrictEqual(
    texts('#define S(x) #x\nS("a\\"b")'),
    ['"\\"a\\\\\\"b\\""'],
  );
});

test('pastes tokens on both sides of ##', () => {
  assert.deepStrictEqual(texts('#define P(a,b) a##b\nP(foo,bar)'), ['foobar']);
  assert.deepStrictEqual(texts('#define P(a,b) a##b\nP(1,2)'), ['12']);
  assert.deepStrictEqual(texts('#define P(a,b) a##b\nP(+,+)'), ['++']);
});

test('rescans replacement lists and paints blue', () => {
  assert.deepStrictEqual(
    texts('#define A B\n#define B 1\nA'),
    ['1'],
  );
  assert.deepStrictEqual(
    texts('#define A A\nA'),
    ['A'],
  );
  assert.deepStrictEqual(
    texts('#define F(x) x\nF(F(1))'),
    ['F', '(', '1', ')'],
  );
});

test('reports argument-count mismatches', () => {
  assert.ok(messages('#define F(a,b) a+b\nF(1)').some(
    item => item === 'macro F expects 2 argument(s), got 1',
  ));
});

test('includes quoted and angle headers', () => {
  const files = {
    '/inc/a.h': '#define A 1\nA',
    '/src/local.h': 'local',
  };
  assert.deepStrictEqual(
    texts('#include "a.h"\n#include <a.h>\n#include "local.h"', files),
    ['1', '1', 'local'],
  );
});

test('expands macros before parsing an include name', () => {
  assert.deepStrictEqual(
    texts('#define H "a.h"\n#include H', { '/inc/a.h': '#define A 1\nA' }),
    ['1'],
  );
});

test('honors #pragma once', () => {
  const files = { '/inc/once.h': '#pragma once\n#define O 1\nO' };
  assert.deepStrictEqual(
    texts('#include "once.h"\n#include "once.h"', files),
    ['1'],
  );
});

test('supports classic include guards', () => {
  const files = {
    '/inc/guard.h': '#ifndef GUARD_H\n#define GUARD_H\n#define G 1\n#endif\nG',
  };
  assert.deepStrictEqual(
    texts('#include "guard.h"\n#include "guard.h"\nG', files),
    ['1', '1', '1'],
  );
});

test('does not resolve includes in inactive branches', () => {
  assert.deepStrictEqual(
    texts('#if 0\n#include "missing.h"\n#endif\nok'),
    ['ok'],
  );
  assert.ok(messages('#if 1\n#include "missing.h"\n#endif').includes(
    'include file not found: missing.h',
  ));
});

test('selects #if, #elif and #else branches', () => {
  const source = `
#define A 2
#if A == 1
one
#elif A == 2
two
#else
three
#endif
`;
  assert.deepStrictEqual(texts(source), ['two']);
});

test('supports defined, #ifdef, #ifndef and #undef', () => {
  const source = `
#define X
#if defined(X) && defined X
ok
#endif
#ifdef Y
no
#else
yes
#endif
#ifndef Y
ok2
#endif
#undef X
#ifdef X
bad
#endif
`;
  assert.deepStrictEqual(texts(source), ['ok', 'yes', 'ok2']);
});

test('supports nested conditionals', () => {
  const source = `
#if 1
#if 0
no
#else
yes
#endif
#endif
`;
  assert.deepStrictEqual(texts(source), ['yes']);
});

test('evaluates integer and character constant expressions', () => {
  const source = `
#if (2 + 3 * 4) == 14 && 'A' == 65 && 0x1e == 30 && (1 << 4) == 16
ok
#endif
`;
  assert.deepStrictEqual(texts(source), ['ok']);
});

test('short-circuits && and || in #if', () => {
  assert.deepStrictEqual(texts('#if 0 && (1/0)\nok\n#endif'), []);
  assert.deepStrictEqual(texts('#if 1 || (1/0)\nok\n#endif'), ['ok']);
});

test('reports #error and unsupported directives', () => {
  assert.ok(messages('#error stop here').includes('#error stop here'));
  assert.ok(messages('#line 3').includes('unsupported preprocessor directive: #line'));
  assert.ok(messages('#pragma GCC').includes('unsupported #pragma: GCC'));
});

test('reports unterminated conditionals', () => {
  assert.ok(messages('#if 1\nok').includes('unterminated conditional directive'));
  assert.ok(messages('#endif').includes('#endif without #if'));
  assert.ok(messages('#else').includes('#else without #if'));
});

test('rejects malformed conditional chains', () => {
  assert.ok(messages('#if 0\n#else\n#elif 1\n#endif').includes('#elif after #else'));
  assert.ok(messages('#if 0\n#else\n#else\n#endif').includes('duplicate #else'));
});

test('rejects invalid macro definitions and expressions', () => {
  assert.ok(messages('#define F(...) 1').includes(
    'unsupported C feature: variadic macros',
  ));
  assert.ok(messages('#define F(x) #y').includes(
    "'#' must be followed by a macro parameter",
  ));
  assert.ok(messages('#define X a ##').includes(
    "'##' cannot appear at the edge of a macro replacement list",
  ));
  assert.ok(messages('#if 0b101\nok\n#endif').includes(
    'binary integer literals are not C11',
  ));
  assert.ok(messages('#if 1.0\nok\n#endif').includes(
    'floating constant in preprocessor expression: 1.0',
  ));
  assert.ok(messages('#if 1/0\nok\n#endif').includes(
    'division by zero in preprocessor expression',
  ));
});

test('warns on incompatible macro redefinition', () => {
  const result = run('#define X 1\n#define X 2\nX');
  assert.strictEqual(result.diagnostics.length, 1);
  assert.strictEqual(result.diagnostics[0].severity, 'warning');
  assert.strictEqual(result.diagnostics[0].message, 'macro redefinition: X');
  assert.deepStrictEqual(result.tokens.map(token => token.text), ['2']);
});

console.log(`\n${passed} passed, ${failed} failed`);
if (failed > 0) {
  process.exit(1);
}
