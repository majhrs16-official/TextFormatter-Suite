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

test('decays array operands in pointer subtraction', () => {
  const module = valid(`
int main(void) {
  int values[4];
  int *cursor = values + 2;
  return (int)(cursor - values);
}
`, 'pointer-difference');
  const instructions = functionNamed(module, 'main')
    .blocks.flatMap(block => block.instructions);
  assert.ok(instructions.some(instruction => instruction.kind === 'binary'
    && instruction.operator === '-'
    && instruction.operandType.kind === 'pointer'));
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

test('lowers floating conditions through a zero comparison', () => {
  const module = valid(`
int main(void) {
  float value = 1.0f;
  if (value) return 1;
  return 0;
}
`);
  const main = functionNamed(module, 'main');
  assert.ok(main.blocks.flatMap(block => block.instructions).some(
    instruction => instruction.kind === 'compare'
      && instruction.operator === '!='
      && instruction.operandType.name === 'float',
  ));
});

test('lowers floating storage, ABI, negation and comparisons', () => {
  const module = valid(`
float global = 1.5f;
double pass(double value) { return value; }
double negate(double value) { return -value; }
int main(void) {
  float local = 1.5f;
  double wide = 2.5;
  double negative = negate(wide);
  int ordered = negative < wide;
  int equal = local == global;
  return ordered + equal;
}
`);
  const pass = functionNamed(module, 'pass');
  assert.ok(pass.blocks.flatMap(block => block.instructions).some(
    instruction => instruction.kind === 'param'
      && instruction.parameterType.name === 'double',
  ));
  const negate = functionNamed(module, 'negate');
  assert.ok(negate.blocks.flatMap(block => block.instructions).some(
    instruction => instruction.kind === 'unary'
      && instruction.operator === '-'
      && instruction.type.name === 'double',
  ));
  const main = functionNamed(module, 'main');
  const instructions = main.blocks.flatMap(block => block.instructions);
  assert.ok(instructions.some(
    instruction => instruction.kind === 'compare'
      && instruction.operator === '<'
      && instruction.operandType.name === 'double',
  ));
  assert.ok(instructions.some(
    instruction => instruction.kind === 'compare'
      && instruction.operator === '=='
      && instruction.operandType.name === 'float',
  ));
});

test('lowers runtime floating conversions through casts', () => {
  const module = valid(`
int main(void) {
  float value = 1.0f;
  int converted = value;
  return converted;
}
`);
  const main = functionNamed(module, 'main');
  const cast = main.blocks.flatMap(block => block.instructions)
    .find(instruction => instruction.kind === 'cast'
      && instruction.from.name === 'float'
      && instruction.to.name === 'int');
  assert.ok(cast, 'missing float-to-int cast');
});

test('lowers aggregate parameters and returns through hidden pointers', () => {
  const module = valid(`
struct point { int x; int y; };
struct point identity(struct point value) { return value; }
int main(void) {
  struct point value;
  value.x = 1;
  value.y = 2;
  return identity(value).x;
}
`, 'aggregate-abi');
  const identity = functionNamed(module, 'identity');
  assert.strictEqual(identity.parameters.length, 2);
  assert.strictEqual(identity.parameters[0].type.kind, 'pointer');
  assert.strictEqual(identity.parameters[1].type.kind, 'pointer');
  const identityKinds = instructionKinds(identity);
  assert.ok(identityKinds.has('param'));
  assert.ok(identityKinds.has('memcpy'));
  assert.ok(identity.blocks.some(
    block => block.terminator?.kind === 'return'
      && block.terminator.value === null,
  ));

  const main = functionNamed(module, 'main');
  const call = main.blocks
    .flatMap(block => block.instructions)
    .find(instruction => instruction.kind === 'call');
  assert.ok(call);
  assert.strictEqual(call.dest, null);
  assert.strictEqual(call.arguments.length, 2);
  assert.strictEqual(call.arguments[0].type.kind, 'pointer');
  assert.strictEqual(call.arguments[1].type.kind, 'pointer');
});

test('lowers floating arithmetic to soft-float binary operations', () => {
  const module = valid(`
float scale(float value) {
  return value * 2.0f;
}
int main(void) { return 0; }
`, 'float-arith');
  const scale = functionNamed(module, 'scale');
  const multiply = scale.blocks.flatMap(block => block.instructions)
    .find(instruction => instruction.kind === 'binary'
      && instruction.operator === '*'
      && instruction.operandType.name === 'float');
  assert.ok(multiply, 'missing float multiply');
});

test('lowers 64-bit loads, arithmetic, shifts, comparisons and calls', () => {
  const result = compile(`
long long global = 0x1122334455667788;
long long combine(long long left, long long right) {
  return (left + right) ^ (left - right);
}
int main(void) {
  long long value = combine(global, 1);
  value = value << 5;
  value = value >> 3;
  if (value < 0) value = -value;
  return (int)value + (value != 0);
}
`);
  assert.deepStrictEqual(result.diagnostics, []);
  const module = result.module;
  const combine = module.functions.find(fn => fn.name === 'combine');
  assert.ok(combine);
  const combineInstructions = combine.blocks.flatMap(block => block.instructions);
  assert.ok(combineInstructions.some(ins => ins.kind === 'binary'
    && ins.operandType.size === 8 && ins.operator === '+'));
  assert.ok(combineInstructions.some(ins => ins.kind === 'binary'
    && ins.operandType.size === 8 && ins.operator === '^'));
  const main = module.functions.find(fn => fn.name === 'main');
  assert.ok(main);
  const mainInstructions = main.blocks.flatMap(block => block.instructions);
  assert.ok(mainInstructions.some(ins => ins.kind === 'binary'
    && ins.operandType.size === 8 && ins.operator === '<<'));
  assert.ok(mainInstructions.some(ins => ins.kind === 'binary'
    && ins.operandType.size === 8 && ins.operator === '>>'));
  assert.ok(mainInstructions.some(ins => ins.kind === 'compare'
    && ins.operandType.size === 8));
  assert.ok(mainInstructions.some(ins => ins.kind === 'cast'
    && ins.from.size === 8 && ins.to.size === 4));
  assert.ok(mainInstructions.some(ins => ins.kind === 'call'));
  assert.ok(mainInstructions.some(ins => ins.kind === 'load'
    && ins.type.size === 8));
  assert.ok(mainInstructions.some(ins => ins.kind === 'store'
    && ins.type.size === 8));
  const global = module.globals.find(item => item.name === 'global');
  assert.ok(global && global.initializer);
  assert.strictEqual(global.initializer.size, 8);
  assert.deepStrictEqual(global.initializer.pieces[0].bytes,
    [0x88, 0x77, 0x66, 0x55, 0x44, 0x33, 0x22, 0x11]);
});

test('lowers 64-bit switches, compound assignments and boolean casts', () => {
  const result = compile(`
long long adjust(long long value) {
  value += 5;
  value--;
  value <<= 2;
  return value;
}
int main(void) {
  unsigned long long wide = 0x8000000000000001;
  long long negative = -2;
  _Bool nonzero = wide;
  switch (negative) {
    case -2: wide += 1; break;
    default: wide = 0; break;
  }
  return (int)(adjust(negative) + (long long)nonzero)
    + (wide > 0) + (wide >= 0);
}
`);
  assert.deepStrictEqual(result.diagnostics, []);
  const adjust = result.module.functions.find(fn => fn.name === 'adjust');
  assert.ok(adjust);
  const adjustInstructions = adjust.blocks.flatMap(block => block.instructions);
  for (const operator of ['+', '-', '<<']) {
    assert.ok(adjustInstructions.some(ins => ins.kind === 'binary'
      && ins.operandType.size === 8 && ins.operator === operator),
    `missing 64-bit compound assignment '${operator}='`);
  }
  const main = result.module.functions.find(fn => fn.name === 'main');
  assert.ok(main);
  const mainInstructions = main.blocks.flatMap(block => block.instructions);
  assert.ok(mainInstructions.some(ins => ins.kind === 'cast'
    && ins.from.size === 8 && ins.to.size === 1));
  assert.ok(mainInstructions.some(ins => ins.kind === 'cast'
    && ins.from.size === 1 && ins.to.size === 8));
  assert.ok(mainInstructions.some(ins => ins.kind === 'compare'
    && ins.operator === '==' && ins.operandType.size === 8));
  for (const operator of ['>', '>=']) {
    assert.ok(mainInstructions.some(ins => ins.kind === 'compare'
      && ins.operator === operator && ins.operandType.size === 8),
    `missing unsigned 64-bit comparison '${operator}'`);
  }
  assert.ok(mainInstructions.some(ins => ins.kind === 'binary'
    && ins.operator === '+' && ins.operandType.size === 8));
});

test('lowers 64-bit multiplication, division and remainder', () => {
  const module = valid(`
long long product(long long a, long long b) { return a * b; }
long long quotient(long long a, long long b) { return a / b; }
unsigned long long uquotient(unsigned long long a, unsigned long long b) {
  return a / b;
}
long long remainder(long long a, long long b) { return a % b; }
unsigned long long uremainder(unsigned long long a, unsigned long long b) {
  return a % b;
}
int main(void) {
  long long value = 6;
  value *= 7;
  value /= 2;
  value %= 5;
  return (int)(product(6, 7) + quotient(8, 2)
    + (long long)uquotient(9, 3) + remainder(9, 2)
    + (long long)uremainder(9, 2) + value);
}
`);
  const expectations = [
    ['product', '*', true],
    ['quotient', '/', true],
    ['uquotient', '/', false],
    ['remainder', '%', true],
    ['uremainder', '%', false],
  ];
  for (const [name, operator, signed] of expectations) {
    const fn = functionNamed(module, name);
    const instruction = fn.blocks
      .flatMap(block => block.instructions)
      .find(ins => ins.kind === 'binary' && ins.operator === operator
        && ins.operandType.size === 8);
    assert.ok(instruction, `missing 64-bit '${operator}' in ${name}`);
    assert.strictEqual(instruction.operandType.signed, signed);
  }
  const main = functionNamed(module, 'main');
  const mainInstructions = main.blocks.flatMap(block => block.instructions);
  for (const operator of ['*', '/', '%']) {
    assert.ok(mainInstructions.some(ins => ins.kind === 'binary'
      && ins.operator === operator && ins.operandType.size === 8),
    `missing 64-bit compound assignment '${operator}='`);
  }
});

test('lowers 32-bit atomic loads, stores and read-modify-write operations', () => {
  const module = valid(`
_Atomic int shared = 3;
int values[2];
int main(void) {
  _Atomic int local = 1;
  local = shared;
  local += 2;
  local -= 1;
  local *= 3;
  local /= 2;
  local %= 5;
  local &= 6;
  local |= 8;
  local ^= 1;
  local <<= 1;
  local >>= 1;
  int previous = local++;
  int next = --local;
  shared = local;
  _Atomic(int *) cursor = values;
  cursor++;
  ++cursor;
  cursor -= 1;
  cursor += 1;
  int *address = cursor;
  return previous + next + shared + (int)(address - values);
}
`, 'atomics');
  const kinds = instructionKinds(functionNamed(module, 'main'));
  for (const kind of ['atomic-load', 'atomic-store', 'atomic-rmw']) {
    assert.ok(kinds.has(kind), `missing ${kind}`);
  }
  const instructions = functionNamed(module, 'main')
    .blocks.flatMap(block => block.instructions);
  const rmw = instructions.filter(instruction => instruction.kind === 'atomic-rmw');
  const operators = new Set(rmw.map(instruction => instruction.operator));
  for (const operator of ['+', '-', '*', '/', '%', '&', '|', '^', '<<', '>>']) {
    assert.ok(operators.has(operator), `missing atomic '${operator}='`);
  }
  assert.ok(rmw.every(instruction => instruction.operandType.size === 4));
  const pointerRmw = rmw.filter(
    instruction => instruction.type.kind === 'pointer',
  );
  assert.ok(pointerRmw.length >= 2, 'missing atomic pointer increments');
  const stores = instructions.filter(
    instruction => instruction.kind === 'atomic-store',
  );
  assert.ok(stores.length >= 2, 'missing atomic stores');
});

test('lowers narrow and 64-bit atomics with width-preserving operations', () => {
  const narrow = valid(`
_Atomic char flag;
_Atomic short count;
int main(void) {
  flag = 1;
  flag += 2;
  count = flag;
  count *= 3;
  return flag + count;
}
`, 'narrow-atomics');
  const narrowKinds = instructionKinds(functionNamed(narrow, 'main'));
  for (const kind of ['atomic-load', 'atomic-store', 'atomic-rmw']) {
    assert.ok(narrowKinds.has(kind), `missing narrow ${kind}`);
  }
  const narrowInstructions = functionNamed(narrow, 'main')
    .blocks.flatMap(block => block.instructions)
    .filter(instruction => instruction.kind.startsWith('atomic-'));
  assert.ok(narrowInstructions.every(
    instruction => instruction.type.size === 1 || instruction.type.size === 2,
  ), 'narrow atomic instruction widened its value type');

  const wide = valid(`
_Atomic long long shared;
int main(void) {
  shared = 1;
  long long loaded = shared;
  shared += 2;
  shared -= 1;
  shared *= 3;
  shared /= 2;
  shared %= 5;
  shared &= 6;
  shared |= 8;
  shared ^= 1;
  shared <<= 1;
  shared >>= 1;
  long long before = shared++;
  long long after = --shared;
  return (int)(loaded + before + after + shared);
}
`, 'wide-atomics');
  const wideKinds = instructionKinds(functionNamed(wide, 'main'));
  for (const kind of ['atomic-load', 'atomic-store', 'atomic-rmw']) {
    assert.ok(wideKinds.has(kind), `missing wide ${kind}`);
  }
  const wideInstructions = functionNamed(wide, 'main')
    .blocks.flatMap(block => block.instructions)
    .filter(instruction => instruction.kind.startsWith('atomic-'));
  assert.ok(wideInstructions.length > 0);
  assert.ok(wideInstructions.every(
    instruction => instruction.type.size === 8,
  ), '64-bit atomic instruction lost its width');

  const promoted = compile(`
_Atomic int shared;
int main(void) {
  long long value = 1;
  shared += value;
  return shared;
}
`);
  assert.ok(promoted.diagnostics.some(
    item => item.code === DIAGNOSTIC_CODES.LOWERING_ERROR
      && item.message.includes("atomic operation on 'long long'"),
  ));
});

test('lowers atomic exchange, compare-exchange and fetch builtins', () => {
  const module = valid(`
_Atomic int shared;
_Atomic long long wide;
int main(void) {
  int expected = 1;
  int old = __iflow_atomic_exchange(&shared, 2);
  int ok = __iflow_atomic_compare_exchange_strong(&shared, &expected, 3);
  int fetched = __iflow_atomic_fetch_add(&shared, 4);
  long long wideOld = __iflow_atomic_fetch_xor(&wide, 5);
  int loaded = __iflow_atomic_load_explicit(&shared, 0);
  __iflow_atomic_store_explicit(&shared, loaded, 0);
  __iflow_atomic_fence(0);
  return old + ok + fetched + (int)wideOld
    + __iflow_atomic_is_lock_free(&shared);
}
`, 'atomic-builtins');
  const fn = functionNamed(module, 'main');
  const kinds = instructionKinds(fn);
  for (const kind of [
    'atomic-load',
    'atomic-store',
    'atomic-rmw',
    'atomic-exchange',
    'atomic-compare-exchange',
    'asm',
  ]) {
    assert.ok(kinds.has(kind), `missing ${kind}`);
  }
  const instructions = fn.blocks.flatMap(block => block.instructions);
  const exchanges = instructions.filter(
    instruction => instruction.kind === 'atomic-exchange',
  );
  assert.strictEqual(exchanges.length, 1);
  assert.strictEqual(exchanges[0].type.size, 4);
  const compareExchanges = instructions.filter(
    instruction => instruction.kind === 'atomic-compare-exchange',
  );
  assert.strictEqual(compareExchanges.length, 1);
  assert.strictEqual(compareExchanges[0].dest.type.name, '_Bool');
  assert.strictEqual(compareExchanges[0].type.size, 4);
  const fetches = instructions.filter(
    instruction => instruction.kind === 'atomic-rmw',
  );
  assert.strictEqual(fetches.length, 2);
  assert.ok(fetches.every(instruction => instruction.returnPrevious === true));
  assert.ok(fetches.some(instruction => instruction.type.size === 8));
  const fences = instructions.filter(
    instruction => instruction.kind === 'asm',
  );
  assert.strictEqual(fences.length, 1);
  assert.strictEqual(fences[0].template, 'FENCE');
});

test('rejects atomic operands in inline assembly explicitly', () => {
  const module = compile(`
_Atomic int shared;
int main(void) {
  asm volatile ("nop" : "+r"(shared));
  return shared;
}
`, 'atomic-asm');
  assert.ok(module.diagnostics.some(
    item => item.code === DIAGNOSTIC_CODES.LOWERING_ERROR
      && item.message.includes('atomic operand in inline assembly'),
  ));
});

test('posts a located IFC0008 for file-scope asm', () => {
  const fileAsm = compile(`
asm("nop");
int main(void) { return 0; }
`);
  assert.ok(fileAsm.diagnostics.some(
    item => item.code === DIAGNOSTIC_CODES.LOWERING_ERROR
      && item.message.includes('file-scope inline assembly'),
  ));
});

test('lowers inline asm outputs, inputs and immediate operands', () => {
  const module = valid(`
int add(int left, int right) {
  int result;
  asm volatile("MOV %0, %1\\nADD %0, %2"
    : "=r"(result)
    : "r"(left), "r"(right)
    : "R5");
  return result;
}
int bump(int value) {
  asm("ADD %0, %1" : "+r"(value) : "i"(3));
  return value;
}
int main(void) { return add(2, 5) + bump(4); }
`, 'asm');
  const add = functionNamed(module, 'add');
  const asm = add.blocks
    .flatMap(block => block.instructions)
    .find(instruction => instruction.kind === 'asm');
  assert.ok(asm, 'missing asm instruction');
  assert.strictEqual(asm.template, 'MOV %0, %1\nADD %0, %2');
  assert.strictEqual(asm.volatile, true);
  assert.deepStrictEqual(
    asm.outputs.map(operand => operand.constraint),
    ['r'],
  );
  assert.deepStrictEqual(
    asm.inputs.map(operand => operand.constraint),
    ['r', 'r'],
  );
  assert.deepStrictEqual(asm.clobbers, ['R5']);
  const bump = functionNamed(module, 'bump');
  const bumpAsm = bump.blocks
    .flatMap(block => block.instructions)
    .find(instruction => instruction.kind === 'asm');
  assert.ok(bumpAsm);
  assert.strictEqual(bumpAsm.outputs[0].initialize, true);
  assert.strictEqual(bumpAsm.inputs[0].constraint, 'i');
});

test('lowers block-scope compound literals with automatic storage', () => {
  const module = valid(`
struct point { int x; int y; };
int main(void) {
  int value = (int){ 3 };
  struct point point = (struct point){ 1, 2 };
  int *pointer = &(int){ 4 };
  int *array = (int[]){ 5, 6 };
  return value + point.x + *pointer + array[1] + ((struct point){ 7, 8 }).y;
}
`);
  const instructions = functionNamed(module, 'main')
    .blocks.flatMap(block => block.instructions);
  const zeroes = instructions.filter(instruction => instruction.kind === 'memzero');
  const allocas = instructions.filter(instruction => instruction.kind === 'alloca');
  assert.deepStrictEqual(zeroes.map(instruction => instruction.size), [8, 8, 8]);
  assert.ok(allocas.length >= 4);
});

test('lowers block-scope static storage to hidden globals', () => {
  const module = valid(`
struct point { int x; int y; };
int next(void) { static int counter = 3; return ++counter; }
int zero(void) { static int value; return value; }
int main(void) {
  static struct point origin = { 1, 2 };
  return next() + zero() + origin.y;
}
`);
  const hidden = module.globals.filter(global => global.name.startsWith('$iflow$static_'));
  assert.deepStrictEqual(hidden.map(global => global.name), [
    '$iflow$static_1',
    '$iflow$static_2',
    '$iflow$static_3',
  ]);
  assert.ok(hidden[0].initializer);
  assert.deepStrictEqual(hidden[0].initializer.pieces, [
    { offset: 0, bytes: [3, 0, 0, 0] },
  ]);
  assert.strictEqual(hidden[1].initializer, null);
  assert.ok(hidden[2].initializer);
  assert.deepStrictEqual(hidden[2].initializer.pieces, [
    { offset: 0, bytes: [1, 0, 0, 0] },
    { offset: 4, bytes: [2, 0, 0, 0] },
  ]);
});

test('keeps hidden static names in pointer initializers', () => {
  const module = valid(`
int main(void) {
  static int counter = 1;
  static int *pointer = &counter;
  static void *self = &self;
  return *pointer + (self != 0);
}
`);
  const hidden = module.globals.filter(global => global.name.startsWith('$iflow$static_'));
  assert.deepStrictEqual(hidden.map(global => global.name), [
    '$iflow$static_1',
    '$iflow$static_2',
    '$iflow$static_3',
  ]);
  assert.ok(hidden[1].initializer);
  assert.deepStrictEqual(hidden[1].initializer.pieces, [
    { offset: 0, word: { symbol: '$iflow$static_1' } },
  ]);
  assert.ok(hidden[2].initializer);
  assert.deepStrictEqual(hidden[2].initializer.pieces, [
    { offset: 0, word: { symbol: '$iflow$static_3' } },
  ]);
});

test('rejects automatic addresses and block literals in static initializers', () => {
  const address = compile(`
int main(void) {
  int value = 1;
  static int *pointer = &value;
  return *pointer;
}
`);
  assert.ok(address.diagnostics.some(
    item => item.code === DIAGNOSTIC_CODES.LOWERING_ERROR
      && item.message.includes('address of automatic object'),
  ));

  const array = compile(`
int main(void) {
  int values[2] = { 1, 2 };
  static int *pointer = values;
  return *pointer;
}
`);
  assert.ok(array.diagnostics.some(
    item => item.code === DIAGNOSTIC_CODES.LOWERING_ERROR
      && item.message.includes('address of automatic object'),
  ));

  const literal = compile(`
int main(void) {
  static int *pointer = (int[]){ 1, 2 };
  return pointer[1];
}
`);
  assert.ok(literal.diagnostics.some(
    item => item.code === DIAGNOSTIC_CODES.LOWERING_ERROR
      && item.message.includes('compound literal in a static initializer'),
  ));
});

test('flattens file-scope compound literals into hidden globals', () => {
  const module = valid(`
struct point { int x; int y; };
struct point *point = &(struct point){ 1, 2 };
int *values = (int[]){ 3, 4 };
int main(void) { return point->x + values[1]; }
`);
  const literals = module.globals.filter(global => global.name.startsWith('$iflow$literal_'));
  assert.deepStrictEqual(literals.map(global => global.name), [
    '$iflow$literal_1',
    '$iflow$literal_2',
  ]);
  assert.ok(literals[0].initializer);
  assert.deepStrictEqual(literals[0].initializer.pieces, [
    { offset: 0, bytes: [1, 0, 0, 0] },
    { offset: 4, bytes: [2, 0, 0, 0] },
  ]);
  assert.ok(literals[1].initializer);
  assert.deepStrictEqual(literals[1].initializer.pieces, [
    { offset: 0, bytes: [3, 0, 0, 0] },
    { offset: 4, bytes: [4, 0, 0, 0] },
  ]);
  const point = module.globals.find(global => global.name === 'point');
  assert.ok(point && point.initializer);
  assert.deepStrictEqual(point.initializer.pieces, [
    { offset: 0, word: { symbol: '$iflow$literal_1' } },
  ]);
  const values = module.globals.find(global => global.name === 'values');
  assert.ok(values && values.initializer);
  assert.deepStrictEqual(values.initializer.pieces, [
    { offset: 0, word: { symbol: '$iflow$literal_2' } },
  ]);
});

test('rejects file-scope aggregate initializers from expressions', () => {
  const result = compile(`
struct point { int x; int y; };
struct point copy = (struct point){ 1, 2 };
int main(void) { return copy.x; }
`);
  assert.ok(result.diagnostics.some(
    item => item.code === DIAGNOSTIC_CODES.LOWERING_ERROR
      && item.message.includes('aggregate global initializer'),
  ));
});

test('lowers local aggregate initializers with zero-fill, strings and designators', () => {
  const module = valid(`
struct inner { int value; char name[4]; };
struct outer { int id; struct inner inner; int values[2]; };
int main(void) {
  struct outer item = {
    .id = 7,
    .inner = { .value = 8, .name = "ab" },
    .values = { [1] = 9 },
  };
  return item.inner.name[0];
}
`);
  const main = functionNamed(module, 'main');
  const instructions = main.blocks.flatMap(block => block.instructions);
  const zeroes = instructions.filter(instruction => instruction.kind === 'memzero');
  const copies = instructions.filter(instruction => instruction.kind === 'memcpy');
  const stores = instructions.filter(instruction => instruction.kind === 'store');
  assert.deepStrictEqual(zeroes.map(instruction => instruction.size), [20]);
  assert.deepStrictEqual(copies.map(instruction => instruction.size), [3]);
  assert.strictEqual(stores.length, 3);
  assert.ok(copies[0].source.kind === 'symbol');
  assert.ok(copies[0].source.name.startsWith('$iflow$str_'));
});

test('flattens global aggregate initializers into data pieces', () => {
  const module = valid(`
struct inner { int value; char name[4]; };
struct outer { int id; struct inner inner; int values[2]; };
struct outer item = {
  .id = 7,
  .inner = { .value = 8, .name = "ab" },
  .values = { [1] = 9 },
};
struct outer duplicate = { .id = 1, .values = { 2, 3 }, .id = 4 };
int main(void) { return item.id + duplicate.id; }
`);
  const item = module.globals.find(global => global.name === 'item');
  assert.ok(item && item.initializer);
  assert.strictEqual(item.initializer.size, 20);
  assert.deepStrictEqual(item.initializer.pieces, [
    { offset: 0, bytes: [7, 0, 0, 0] },
    { offset: 4, bytes: [8, 0, 0, 0] },
    { offset: 8, bytes: [97, 98, 0] },
    { offset: 16, bytes: [9, 0, 0, 0] },
  ]);
  const duplicate = module.globals.find(global => global.name === 'duplicate');
  assert.ok(duplicate && duplicate.initializer);
  assert.deepStrictEqual(duplicate.initializer.pieces, [
    { offset: 0, bytes: [4, 0, 0, 0] },
    { offset: 12, bytes: [2, 0, 0, 0] },
    { offset: 16, bytes: [3, 0, 0, 0] },
  ]);
});

test('applies brace elision and union initializers', () => {
  const module = valid(`
struct pair { int x; int y; };
struct box { struct pair pairs[2]; union { int value; char bytes[4]; } tag; };
struct box global = { 1, 2, 3, 4, .tag = { .bytes = "ab" } };
int main(void) {
  struct box local = { 5, 6, 7, 8, .tag = { .bytes = "cd" } };
  local.pairs[0] = global.pairs[1];
  return local.tag.bytes[0] + global.tag.bytes[0];
}
`);
  const global = module.globals.find(item => item.name === 'global');
  assert.ok(global && global.initializer);
  assert.deepStrictEqual(global.initializer.pieces, [
    { offset: 0, bytes: [1, 0, 0, 0] },
    { offset: 4, bytes: [2, 0, 0, 0] },
    { offset: 8, bytes: [3, 0, 0, 0] },
    { offset: 12, bytes: [4, 0, 0, 0] },
    { offset: 16, bytes: [97, 98, 0] },
  ]);
  const main = functionNamed(module, 'main');
  const instructions = main.blocks.flatMap(block => block.instructions);
  const copies = instructions.filter(instruction => instruction.kind === 'memcpy');
  assert.deepStrictEqual(copies.map(instruction => instruction.size), [3, 8]);
});

test('flattens pointer fields in global aggregate initializers', () => {
  const module = valid(`
struct links { const char *text; int *cursor; int value; };
int values[2] = { 1, 2 };
struct links links = { .text = "hi", .cursor = values, .value = 3 };
int main(void) {
  return links.text[0] + links.cursor[0] + links.value;
}
`);
  const links = module.globals.find(item => item.name === 'links');
  assert.ok(links && links.initializer);
  assert.deepStrictEqual(links.initializer.pieces, [
    { offset: 0, word: { symbol: '$iflow$str_1' } },
    { offset: 4, word: { symbol: 'values' } },
    { offset: 8, bytes: [3, 0, 0, 0] },
  ]);
});

test('lowers aggregate copies, conditionals and comma expressions', () => {
  const module = valid(`
struct pair { int x; int y; };
int main(void) {
  struct pair a = { 1, 2 };
  struct pair b = { 3, 4 };
  struct pair c = (1 ? a : b);
  struct pair d = (a, b);
  a = b;
  c = (1 ? a : b);
  d = (a, b);
  return (a = b).y + (c = a).x + d.y;
}
`);
  const main = functionNamed(module, 'main');
  const instructions = main.blocks.flatMap(block => block.instructions);
  const copies = instructions.filter(instruction => instruction.kind === 'memcpy');
  const zeroes = instructions.filter(instruction => instruction.kind === 'memzero');
  assert.ok(copies.length >= 7);
  assert.ok(copies.every(instruction => instruction.size === 8));
  assert.ok(zeroes.length >= 2);
  assert.ok(zeroes.every(instruction => instruction.size === 8));
});

test('rejects partial overlapping global designators explicitly', () => {
  const result = compile(`
struct label { char name[4]; int value; };
struct label item = { .name = "ab", .name[1] = 'x' };
int main(void) { return item.name[0]; }
`);
  assert.ok(result.diagnostics.some(
    item => item.code === DIAGNOSTIC_CODES.LOWERING_ERROR
      && item.message.includes('overlapping global initializer designators'),
  ));
});

test('rejects non-constant global aggregate expressions explicitly', () => {
  const result = compile(`
struct pair { int x; int y; };
struct pair source = { 1, 2 };
struct pair copy = source;
int main(void) { return copy.x; }
`);
  assert.ok(result.diagnostics.some(
    item => item.code === DIAGNOSTIC_CODES.LOWERING_ERROR
      && item.message.includes('aggregate global initializer'),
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
