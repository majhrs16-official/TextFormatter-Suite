#!/usr/bin/env node
/**
 * C4 local optimizer tests (`-O1`).
 *
 * They execute optimized programs in the ISA interpreter, inspect the IR for
 * conservative boundaries (volatile, atomics, floating point, trapping
 * divisions) and check determinism, idempotence and non-mutation.
 */
'use strict';

const assert = require('assert');
const path = require('path');
const {
  compileSources,
  emitModule,
  optimizeModule,
} = require('../../dist');
const {
  parseProgram,
  runFunction,
} = require('../backend/emit/interpreter');

const includeDir = path.resolve(__dirname, '../../include');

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

function compile(source, options = {}) {
  const result = compileSources([{ file: 'optimizer.c', source }], {
    includePaths: [includeDir],
    ...options,
  });
  assert.strictEqual(
    result.success,
    true,
    result.diagnostics.map(item => item.message).join('\n'),
  );
  assert.ok(result.module);
  assert.ok(result.flowasm);
  return result;
}

function run(source, optimization = 'O1', steps = 5000000) {
  const result = compile(source, { optimization });
  const [value] = runFunction(
    parseProgram(result.flowasm),
    'main',
    [],
    { maxSteps: steps },
  );
  return value >>> 0;
}

function instructionKinds(module, functionName = 'main') {
  const fn = module.functions.find(item => item.name === functionName);
  assert.ok(fn, `missing function ${functionName}`);
  return fn.blocks.flatMap(block => block.instructions);
}

function serialize(module) {
  return JSON.stringify(module, (_key, value) => (
    typeof value === 'bigint' ? `${value.toString()}n` : value
  ));
}

test('constant folding, propagation and dead locals reduce main to a return', () => {
  const source = `
int main(void) {
  int a = 2 + 3;
  int b = a * 4;
  return b;
}`;
  const baseline = compile(source, { optimization: 'O0' });
  const optimized = compile(source, { optimization: 'O1' });
  const main = optimized.module.functions.find(fn => fn.name === 'main');
  assert.strictEqual(main.blocks.length, 1);
  assert.strictEqual(main.blocks[0].instructions.length, 0);
  assert.strictEqual(main.blocks[0].terminator.kind, 'return');
  assert.strictEqual(main.blocks[0].terminator.value.kind, 'integer');
  assert.strictEqual(main.blocks[0].terminator.value.value, 20n);
  assert.ok(optimized.flowasm.includes('MOV R0, 0x14'));
  assert.ok(optimized.flowasm.length < baseline.flowasm.length);
  assert.strictEqual(run(source, 'O1'), 20);
});

test('folds integer arithmetic, casts and narrow unary values with C semantics', () => {
  const source = `
int main(void) {
  int a = (2 + 3) * 4 - 6 / 2 + 5 % 3;
  int b = (~(signed char)(-128) == 127);
  int c = (-(unsigned char)255 == -255);
  int d = ((int)(signed char)255 == -1);
  int e = ((unsigned int)-1 == 0xFFFFFFFFu);
  int f = (1u << 31) >> 31;
  return a + b * 100 + c * 200 + d * 400 + e * 800 + f * 1000;
}`;
  const expected = 19 + 100 + 200 + 400 + 800 + 1000;
  assert.strictEqual(run(source, 'O0'), expected);
  assert.strictEqual(run(source, 'O1'), expected);
  const optimized = compile(source, { optimization: 'O1' });
  const instructions = instructionKinds(optimized.module);
  assert.strictEqual(instructions.length, 0);
});

test('does not fold or delete trapping divisions', () => {
  const source = `
int f(void) { return 1 / 0; }
int g(int divisor) { int dead = 7 / divisor; return 3; }
int main(void) { return f() + g(2); }`;
  const optimized = compile(source, { optimization: 'O1' });
  const f = instructionKinds(optimized.module, 'f');
  assert.ok(f.some(instruction => (
    instruction.kind === 'binary' && instruction.operator === '/'
  )), 'division by zero must stay in the IR');
  const g = instructionKinds(optimized.module, 'g');
  assert.ok(g.some(instruction => (
    instruction.kind === 'binary' && instruction.operator === '/'
  )), 'division by an unknown divisor must not be deleted');
});

test('preserves volatile accesses, atomics and inline assembly', () => {
  const source = `#include <stdatomic.h>
int main(void) {
  volatile int value = 1;
  value = 2;
  atomic_int counter = 0;
  int old = atomic_fetch_add(&counter, 3);
  int total = old + atomic_load(&counter);
  int asm_value = 4;
  asm volatile("ADD %0, %1" : "+r"(asm_value) : "i"(3));
  return (int)value + total + asm_value;
}`;
  const baseline = compile(source, { optimization: 'O0' });
  const optimized = compile(source, { optimization: 'O1' });
  const before = instructionKinds(baseline.module);
  const after = instructionKinds(optimized.module);
  const sideEffectKinds = new Set([
    'atomic-load', 'atomic-store', 'atomic-rmw', 'atomic-exchange',
    'atomic-compare-exchange', 'asm',
  ]);
  const beforeSideEffects = before
    .map(instruction => instruction.kind)
    .filter(kind => sideEffectKinds.has(kind));
  const afterSideEffects = after
    .map(instruction => instruction.kind)
    .filter(kind => sideEffectKinds.has(kind));
  assert.deepStrictEqual(afterSideEffects, beforeSideEffects);
  assert.ok(after.some(instruction => (
    instruction.kind === 'store' && instruction.volatile
  )), 'volatile store was removed');
  assert.ok(after.some(instruction => instruction.kind === 'asm'));
  const [result] = runFunction(
    parseProgram(optimized.flowasm),
    'main',
    [],
  );
  assert.strictEqual(result >>> 0, 2 + (0 + 3) + 7);
});

test('does not fold floating-point arithmetic or comparisons', () => {
  const source = `
int main(void) {
  float zero = 0.0f;
  float nan = zero / zero;
  float inf = 1.0f / zero;
  int ordered = inf > 1.0f;
  int unordered = nan != nan;
  return ordered + unordered * 2;
}`;
  const optimized = compile(source, { optimization: 'O1' });
  const instructions = instructionKinds(optimized.module);
  assert.ok(instructions.some(instruction => (
    instruction.kind === 'binary' && instruction.operator === '/'
  )), 'floating division was folded');
  assert.ok(instructions.some(instruction => instruction.kind === 'compare'));
  assert.strictEqual(run(source, 'O1', 50000000), 3);
});

test('prunes constant branches and unreachable switch blocks', () => {
  const source = `
int f(int x) {
  if (1) {
    return x + 1;
  } else {
    return x + 2;
  }
}
int g(void) {
  switch (2) {
    case 1: return 1;
    case 2: return 5;
    default: return 9;
  }
}
int main(void) {
  return f(3) * 10 + g();
}`;
  const baseline = compile(source, { optimization: 'O0' });
  const optimized = compile(source, { optimization: 'O1' });
  const baselineF = baseline.module.functions.find(fn => fn.name === 'f');
  const optimizedF = optimized.module.functions.find(fn => fn.name === 'f');
  assert.ok(optimizedF.blocks.length < baselineF.blocks.length);
  assert.strictEqual(run(source, 'O1'), 45);
  const optimizedG = optimized.module.functions.find(fn => fn.name === 'g');
  assert.ok(optimizedG.blocks.length < compile(source, { optimization: 'O0' })
    .module.functions.find(fn => fn.name === 'g').blocks.length);
});

test('keeps runtime loops and switch dispatch correct under -O1', () => {
  const source = `
int sum(int limit) {
  int total = 0;
  for (int i = 0; i < limit; i++) {
    if (i % 2 == 0) {
      total += i;
    } else {
      total -= 1;
    }
  }
  return total;
}
int choose(int value) {
  switch (value) {
    case 0: return 4;
    case 1: return 7;
    case 2: return 11;
    default: return 3;
  }
}
int main(void) {
  return sum(10) * 100 + choose(0) + choose(1) * 10
    + choose(2) * 1000 + choose(7) * 10000;
}`;
  const expected = 15 * 100 + 4 + 70 + 11000 + 30000;
  assert.strictEqual(run(source, 'O0'), expected);
  assert.strictEqual(run(source, 'O1'), expected);
});

test('forwards non-escaping scalar locals and removes dead stores', () => {
  const source = `
int main(void) {
  int x = 4;
  int y = x + 1;
  x = 9;
  int z = y + x;
  return z;
}`;
  const optimized = compile(source, { optimization: 'O1' });
  const main = optimized.module.functions.find(fn => fn.name === 'main');
  assert.strictEqual(main.blocks[0].instructions.length, 0);
  assert.strictEqual(main.blocks[0].terminator.value.value, 14n);
});

test('does not assume locals whose address escapes are private', () => {
  const source = `
int read(int *pointer) { return *pointer; }
int main(void) {
  int values[2];
  values[0] = 5;
  values[1] = 9;
  int *cursor = values;
  cursor++;
  return read(cursor) + values[0];
}`;
  assert.strictEqual(run(source, 'O0'), 14);
  assert.strictEqual(run(source, 'O1'), 14);
});

test('O1 is deterministic, idempotent, non-mutating and O0 is identity', () => {
  const source = `
int helper(int value) { return value * 3 + 1; }
int main(void) {
  int total = 0;
  for (int i = 0; i < 5; i++) {
    total += helper(i);
  }
  return total;
}`;
  const baseline = compile(source, { optimization: 'O0' });
  const before = serialize(baseline.module);
  assert.strictEqual(optimizeModule(baseline.module, 'O0'), baseline.module);
  const first = optimizeModule(baseline.module, 'O1');
  assert.strictEqual(serialize(baseline.module), before);
  const second = optimizeModule(baseline.module, 'O1');
  assert.strictEqual(serialize(first), serialize(second));
  const fixedPoint = optimizeModule(first, 'O1');
  assert.strictEqual(serialize(first), serialize(fixedPoint));
  const emittedA = emitModule(baseline.module, { optimization: 'O1' });
  const emittedB = emitModule(baseline.module, { optimization: 'O1' });
  assert.strictEqual(emittedA, emittedB);
  assert.strictEqual(run(source, 'O1'), 35);
});

test('rejects an unknown optimization level explicitly', () => {
  const result = compileSources(
    [{ file: 'bad.c', source: 'int main(void) { return 0; }' }],
    { optimization: 'O2' },
  );
  assert.strictEqual(result.success, false);
  assert.strictEqual(result.diagnostics[0].code, 'IFC0010');
});

console.log(`\n${passed} passed, ${failed} failed`);
process.exit(failed === 0 ? 0 : 1);
