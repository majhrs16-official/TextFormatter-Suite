#!/usr/bin/env node
/**
 * C2 IR lowering tests.
 *
 * They run the real frontend, lower a scalar C program to the three-address
 * IR, verify its structure and check that every unsupported C2 feature fails
 * with a located IFC0008 diagnostic instead of producing silent code.
 */
'use strict';

const assert = require('assert');
const {
  DIAGNOSTIC_CODES,
  analyze,
  lowerTranslationUnit,
  parse,
  preprocess,
  verifyModule,
} = require('../../../dist');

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

function compile(source, moduleName = 'test') {
  const preprocessed = preprocess(source, 'test.c');
  const parsed = parse(preprocessed.tokens);
  const semantic = analyze(parsed.translationUnit);
  const lowered = lowerTranslationUnit(semantic.unit, moduleName);
  assert.ok(lowered.module, 'lowering returned no module');
  return {
    module: lowered.module,
    lowering: lowered.diagnostics,
    diagnostics: [
      ...preprocessed.diagnostics,
      ...parsed.diagnostics,
      ...semantic.diagnostics,
      ...lowered.diagnostics,
    ],
  };
}

function valid(source, moduleName = 'test') {
  const result = compile(source, moduleName);
  assert.deepStrictEqual(
    result.diagnostics.map(item => item.message),
    [],
  );
  assert.deepStrictEqual(verifyModule(result.module), []);
  return result.module;
}

function functionNamed(module, name) {
  const fn = module.functions.find(candidate => candidate.name === name);
  assert.ok(fn, `missing function ${name}`);
  return fn;
}

function instructionKinds(fn) {
  const kinds = new Set();
  for (const block of fn.blocks) {
    for (const instruction of block.instructions) {
      kinds.add(instruction.kind);
    }
  }
  return kinds;
}

const SCALAR_PROGRAM = `
int counter;
const char *banner = "iflow";

int bump(int value) {
  return value + 1;
}

int (*handler)(int) = bump;

int classify(int value) {
  int total = 0;
  for (int i = 0; i < value; i = i + 1) {
    if (i == 2) {
      continue;
    }
    total += i;
  }
  switch (value) {
    case 0:
      return 100;
    case 1:
      total += 10;
      break;
    default:
      total = 7;
  }
  return handler(total) + counter;
}

int main(void) {
  counter = classify(3);
  return banner[0] + counter;
}
`;

test('lowers a scalar program to a structurally valid module', () => {
  const module = valid(SCALAR_PROGRAM, 'sample');
  assert.strictEqual(module.name, 'sample');
  assert.strictEqual(module.entry, 'main');
  assert.deepStrictEqual(
    module.functions.map(fn => fn.name).sort(),
    ['bump', 'classify', 'main'],
  );
  for (const fn of module.functions) {
    assert.ok(fn.blocks.length > 0, `${fn.name} has no blocks`);
    assert.ok(fn.blocks.some(block => block.label === fn.entry));
    for (const block of fn.blocks) {
      assert.notStrictEqual(block.terminator, null);
    }
  }
});

test('lowers parameters, locals, calls, loops, switch and returns', () => {
  const module = valid(SCALAR_PROGRAM, 'sample');
  const classify = functionNamed(module, 'classify');
  const kinds = instructionKinds(classify);
  for (const kind of ['param', 'alloca', 'load', 'store', 'binary', 'compare',
    'call']) {
    assert.ok(kinds.has(kind), `classify is missing ${kind}`);
  }
  const terminators = new Set(
    classify.blocks.map(block => block.terminator.kind),
  );
  assert.ok(terminators.has('branch'));
  assert.ok(terminators.has('jump'));
  assert.ok(terminators.has('return'));
});

test('lowers globals, string literals and function-pointer initializers', () => {
  const module = valid(SCALAR_PROGRAM, 'sample');
  assert.deepStrictEqual(
    module.globals.map(global => global.name).sort(),
    ['banner', 'counter', 'handler'],
  );
  const counter = module.globals.find(global => global.name === 'counter');
  assert.strictEqual(counter.initializer, null);
  const banner = module.globals.find(global => global.name === 'banner');
  assert.ok(banner.initializer);
  assert.strictEqual(banner.initializer.pieces[0].word.symbol,
    '$iflow$str_1');
  const handler = module.globals.find(global => global.name === 'handler');
  assert.ok(handler.initializer);
  assert.strictEqual(handler.initializer.pieces[0].word.symbol, 'bump');
  assert.strictEqual(module.strings.length, 1);
  assert.deepStrictEqual(module.strings[0].bytes,
    [...Buffer.from('iflow', 'utf8')]);
});

test('lowers goto labels, do/while and pointer arithmetic', () => {
  const module = valid(`
int main(void) {
  int values[3];
  int *cursor = values;
  int total = 0;
again:
  total += *cursor;
  cursor++;
  if (total < 3) goto again;
  do { total--; } while (total > 0);
  return total;
}
`, 'control');
  const main = functionNamed(module, 'main');
  const kinds = instructionKinds(main);
  assert.ok(kinds.has('alloca'));
  assert.ok(kinds.has('binary'));
  assert.ok(main.blocks.length >= 5);
});

test('scales pointer prefix, postfix and compound increments by the pointee size', () => {
  const module = valid(`
int main(void) {
  int values[4];
  int *cursor = values;
  cursor++;
  ++cursor;
  cursor += 1;
  cursor -= 2;
  return *cursor;
}
`, 'pointer-scaling');
  const main = functionNamed(module, 'main');
  const scaleFactors = [];
  for (const block of main.blocks) {
    for (const instruction of block.instructions) {
      if (instruction.kind === 'binary'
        && instruction.operator === '*'
        && instruction.right.kind === 'integer') {
        scaleFactors.push(instruction.right.value);
      }
    }
  }
  assert.strictEqual(scaleFactors.length, 4);
  for (const factor of scaleFactors) {
    assert.strictEqual(factor, 4n);
  }
});

test('canonicalizes prefix increment results through the target type', () => {
  const module = valid(`
signed char increment(signed char value) {
  return ++value;
}
int main(void) { return increment(127); }
`, 'prefix');
  const increment = functionNamed(module, 'increment');
  const casts = increment.blocks.flatMap(block => block.instructions)
    .filter(instruction => instruction.kind === 'cast');
  assert.ok(casts.some(cast => cast.to.name === 'signed char'
    && cast.from.name === 'int'));
  assert.ok(casts.some(cast => cast.to.name === 'int'
    && cast.from.name === 'signed char'));
});

test('normalizes _Bool data and accepts arrays as pointer initializers', () => {
  const module = valid(`
_Bool enabled = 2;
int values[3];
int *cursor = values;
int main(void) { return enabled + cursor[0]; }
`, 'globals');
  const enabled = module.globals.find(global => global.name === 'enabled');
  assert.ok(enabled.initializer);
  assert.deepStrictEqual(enabled.initializer.pieces[0].bytes, [1]);
  const cursor = module.globals.find(global => global.name === 'cursor');
  assert.ok(cursor.initializer);
  assert.strictEqual(cursor.initializer.pieces[0].word.symbol, 'values');
});

test('lowers switch targets nested in loops and conditionals', () => {
  const module = valid(`
int duff(int count) {
  int total = 0;
  switch (count) {
    case 0:
      while (count < 3) {
        case 1:
          total++;
          count++;
      }
  }
  return total;
}
int nested(int flag, int value) {
  int result = 0;
  switch (value) {
    if (flag) {
      case 1:
        result = 3;
    }
    default:
      result += 4;
  }
  return result;
}
int main(void) { return duff(1) + nested(1, 1); }
`, 'nested-switch');
  assert.deepStrictEqual(
    module.functions.map(fn => fn.name).sort(),
    ['duff', 'main', 'nested'],
  );
});

test('rejects unsupported conditions and call signatures explicitly', () => {
  const floating = compile(`
int main(void) {
  if (1.0f) return 1;
  return 0;
}
`);
  assert.ok(floating.diagnostics.some(
    item => item.code === DIAGNOSTIC_CODES.LOWERING_ERROR
      && item.message.includes('floating'),
  ));

  const wide = compile(`
int main(void) {
  long long value = 1;
  switch (value) { case 1: return 1; }
  return 0;
}
`);
  assert.ok(wide.diagnostics.some(
    item => item.code === DIAGNOSTIC_CODES.LOWERING_ERROR
      && item.message.includes('64-bit'),
  ));

  const aggregate = compile(`
struct point { int x; };
struct point identity(struct point value) { return value; }
int main(void) {
  struct point value;
  value.x = 1;
  return identity(value).x;
}
`);
  assert.ok(aggregate.diagnostics.some(
    item => item.code === DIAGNOSTIC_CODES.LOWERING_ERROR
      && item.message.includes('aggregate return'),
  ));
  assert.ok(aggregate.diagnostics.some(
    item => item.code === DIAGNOSTIC_CODES.LOWERING_ERROR
      && item.message.includes('aggregate parameter'),
  ));
});

test('posts a located IFC0008 for floating point', () => {
  const result = compile(`
float scale(float value) {
  return value * 2.0f;
}
int main(void) { return 0; }
`);
  assert.ok(result.diagnostics.length > 0);
  for (const diagnostic of result.diagnostics) {
    assert.strictEqual(diagnostic.code, DIAGNOSTIC_CODES.LOWERING_ERROR);
    assert.strictEqual(diagnostic.phase, 'lowering');
    assert.ok(diagnostic.line > 0);
  }
  assert.ok(result.diagnostics.some(item => item.message.includes('floating')));
});

test('posts a located IFC0008 for 64-bit integers', () => {
  const result = compile(`
long long wide;
int main(void) {
  long long value = 1;
  return (int)value;
}
`);
  assert.ok(result.diagnostics.some(
    item => item.code === DIAGNOSTIC_CODES.LOWERING_ERROR
      && item.message.includes('64-bit'),
  ));
});

test('posts a located IFC0008 for atomics, inline asm and block static', () => {
  const atomic = compile(`
_Atomic int shared;
int main(void) { shared = 1; return shared; }
`);
  assert.ok(atomic.diagnostics.some(
    item => item.message.includes('atomic'),
  ));

  const asm = compile(`
int main(void) { asm("nop"); return 0; }
`);
  assert.ok(asm.diagnostics.some(
    item => item.code === DIAGNOSTIC_CODES.LOWERING_ERROR
      && item.message.includes('inline assembly'),
  ));

  const fileAsm = compile(`
asm("nop");
int main(void) { return 0; }
`);
  assert.ok(fileAsm.diagnostics.some(
    item => item.code === DIAGNOSTIC_CODES.LOWERING_ERROR
      && item.message.includes('file-scope inline assembly'),
  ));

  const blockStatic = compile(`
int main(void) { static int value; return value; }
`);
  assert.ok(blockStatic.diagnostics.some(
    item => item.code === DIAGNOSTIC_CODES.LOWERING_ERROR
      && item.message.includes('block-scope static'),
  ));
});

test('posts a located IFC0008 for compound literals and aggregate copies', () => {
  const compound = compile(`
struct point { int x; int y; };
int main(void) { return ((struct point){1, 2}).x; }
`);
  assert.ok(compound.diagnostics.some(
    item => item.message.includes('compound literal'),
  ));

  const copy = compile(`
struct point { int x; int y; };
int main(void) {
  struct point left;
  struct point right;
  left = right;
  return left.x;
}
`);
  assert.ok(copy.diagnostics.some(
    item => item.code === DIAGNOSTIC_CODES.LOWERING_ERROR
      && item.message.includes('struct point'),
  ));
});

test('verifier rejects duplicate registers and unknown blocks', () => {
  const module = valid(`
int main(void) { int value = 1; return value; }
`);
  const cloned = structuredClone(module);
  const fn = cloned.functions[0];
  const first = fn.blocks[0].instructions.find(
    instruction => instruction.kind === 'alloca',
  );
  assert.ok(first);
  fn.blocks[0].instructions.push({ ...first });
  assert.ok(verifyModule(cloned).some(
    problem => problem.includes('defined twice'),
  ));

  const broken = structuredClone(module);
  broken.functions[0].blocks[0].terminator = {
    kind: 'jump',
    target: 'missing',
  };
  assert.ok(verifyModule(broken).some(
    problem => problem.includes('unknown'),
  ));
});

test('lowering is deterministic for the same translation unit', () => {
  const first = valid(SCALAR_PROGRAM, 'sample');
  const second = valid(SCALAR_PROGRAM, 'sample');
  assert.deepStrictEqual(first, second);
});

console.log(`\n${passed} passed, ${failed} failed`);
process.exit(failed === 0 ? 0 : 1);
