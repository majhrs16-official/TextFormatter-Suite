#!/usr/bin/env node
/**
 * C0 contract tests.
 *
 * Scope: the frozen ADR-023 values that C1–C5 must obey. These tests do not
 * compile C; they prevent the contract from drifting silently.
 */
'use strict';

const assert = require('assert');
const {
  C_ABI,
  CLI,
  CONTRACT,
  CONTRACT_VERSION,
  C_TYPES,
  DIAGNOSTIC_CODES,
  EXCLUDED_FEATURES,
  OPTIMIZATION,
  PIPELINE,
  PROGRAM_MODEL,
  SUPPORTED_FEATURES,
  TARGET,
  checkContract,
  diagnostic,
  featureStatus,
  formatDiagnostic,
  unsupportedFeature,
} = require('../../dist');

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

test('contract is internally consistent', () => {
  assert.deepStrictEqual([...checkContract()], []);
});

test('target is iflow-32 ISA v3 little-endian', () => {
  assert.strictEqual(TARGET.machine, 'iflow-32');
  assert.strictEqual(TARGET.isa, 'v3');
  assert.strictEqual(TARGET.endianness, 'little');
  assert.strictEqual(TARGET.pointerBits, 32);
  assert.strictEqual(TARGET.outputExtension, '.flowasm');
  assert.strictEqual(TARGET.romProducer, 'tools/iflow-compiler');
});

test('pipeline keeps the ADR-023 order', () => {
  assert.deepStrictEqual([...PIPELINE], [
    'preprocess',
    'lex',
    'parse',
    'semantic-analysis',
    'typed-ast',
    'three-address-ir',
    'local-optimization',
    'target-lowering',
    'register-allocation',
    'emit-flowasm',
  ]);
});

test('scalar layouts match the C ABI', () => {
  const expected = {
    _Bool: [1, 1],
    char: [1, 1],
    'signed char': [1, 1],
    'unsigned char': [1, 1],
    short: [2, 2],
    'unsigned short': [2, 2],
    int: [4, 4],
    'unsigned int': [4, 4],
    long: [4, 4],
    'unsigned long': [4, 4],
    'long long': [8, 8],
    'unsigned long long': [8, 8],
    float: [4, 4],
    double: [8, 8],
    'long double': [8, 8],
    pointer: [4, 4],
  };
  for (const [name, [size, alignment]] of Object.entries(expected)) {
    assert.strictEqual(C_TYPES[name].size, size, `${name} size`);
    assert.strictEqual(C_TYPES[name].alignment, alignment, `${name} alignment`);
  }
  assert.strictEqual(C_TYPES.void.size, null);
  assert.strictEqual(C_TYPES.void.alignment, null);
  assert.strictEqual(C_TYPES.char.signed, false);
});

test('pointers and size types are 32 bits', () => {
  assert.strictEqual(C_ABI.pointerBytes, 4);
  assert.strictEqual(C_ABI.integers.sizeTBytes, 4);
  assert.strictEqual(C_ABI.integers.uintptrTBytes, 4);
  assert.strictEqual(C_ABI.integers.ptrdiffTBytes, 4);
  assert.strictEqual(C_ABI.integers.longBytes, 4);
  assert.strictEqual(C_ABI.integers.longLongBytes, 8);
});

test('stack is full-descending with 4-byte slots and 8-byte wide alignment', () => {
  assert.strictEqual(C_ABI.stack.direction, 'full-descending');
  assert.strictEqual(C_ABI.stack.slotBytes, 4);
  assert.strictEqual(C_ABI.stack.alignmentBytes, 4);
  assert.strictEqual(C_ABI.stack.wideAlignmentBytes, 8);
  assert.strictEqual(C_ABI.stack.pushInstruction, 'PUSH');
  assert.strictEqual(C_ABI.stack.popInstruction, 'POP');
});

test('arguments are on the stack, right-to-left, cleaned by the caller', () => {
  assert.strictEqual(C_ABI.arguments.location, 'stack');
  assert.strictEqual(C_ABI.arguments.order, 'right-to-left');
  assert.strictEqual(C_ABI.arguments.cleanup, 'caller');
});

test('return registers are R0 and R1:R0', () => {
  assert.strictEqual(C_ABI.returnValues.integer32, 'R0');
  assert.strictEqual(C_ABI.returnValues.integer64, 'R1:R0');
  assert.strictEqual(C_ABI.returnValues.float, 'R0');
  assert.strictEqual(C_ABI.returnValues.double, 'R1:R0');
  assert.strictEqual(C_ABI.returnValues.aggregate, 'hidden-pointer');
});

test('register roles match the v3 machine contract', () => {
  assert.strictEqual(C_ABI.registers.framePointer, 'R13');
  assert.strictEqual(C_ABI.registers.stackPointer, 'R14');
  assert.strictEqual(C_ABI.registers.linkRegister, 'R15');
  assert.deepStrictEqual([...C_ABI.registers.calleeSaved], ['R13', 'R14']);
  assert.ok(C_ABI.registers.callerSaved.includes('R0'));
  assert.ok(C_ABI.registers.callerSaved.includes('R12'));
  assert.ok(C_ABI.registers.callerSaved.includes('R15'));
  assert.ok(!C_ABI.registers.callerSaved.includes('R13'));
  assert.ok(!C_ABI.registers.callerSaved.includes('R14'));
});

test('aggregates use a hidden pointer by value and by return', () => {
  assert.strictEqual(C_ABI.aggregates.byValue, 'hidden-pointer');
  assert.strictEqual(C_ABI.aggregates.returnByValue, 'hidden-pointer');
});

test('floating point is soft-float binary32/binary64 on the stack', () => {
  assert.strictEqual(C_ABI.floatingPoint.model, 'soft-float');
  assert.strictEqual(C_ABI.floatingPoint.floatFormat, 'binary32');
  assert.strictEqual(C_ABI.floatingPoint.doubleFormat, 'binary64');
  assert.strictEqual(C_ABI.floatingPoint.passedOnStack, true);
});

test('supported features cover the ADR-023 subset', () => {
  for (const feature of [
    'void', '_Bool', 'unsigned char', 'signed char', 'short', 'unsigned short',
    'int', 'unsigned int', 'long', 'unsigned long', 'long long',
    'unsigned long long', 'float', 'double', 'long double', '32-bit pointers',
    'arrays', 'struct', 'union', 'enum', 'typedef', 'const', 'volatile',
    '_Atomic scalar and pointer',
  ]) {
    assert.strictEqual(featureStatus(feature), 'supported', feature);
  }
  for (const feature of ['goto', 'switch', '_Static_assert', '#pragma once']) {
    assert.strictEqual(featureStatus(feature), 'supported', feature);
  }
  assert.deepStrictEqual([...SUPPORTED_FEATURES.atomics], [
    'load', 'store', 'exchange', 'compare-exchange', 'fetch-add', 'fetch-sub',
    'fetch-and', 'fetch-or', 'fetch-xor',
  ]);
});

test('every explicit ADR exclusion is present', () => {
  const names = EXCLUDED_FEATURES.map(item => item.feature);
  for (const feature of [
    '_Complex', 'threads', 'setjmp/longjmp', 'VLA', 'bitfields',
    'wide characters', '_Generic', 'typeof', 'asm goto', 'variadic functions',
  ]) {
    assert.ok(names.includes(feature), `missing exclusion ${feature}`);
    assert.strictEqual(featureStatus(feature), 'excluded', feature);
  }
  assert.strictEqual(featureStatus('unknown feature'), undefined);
});

test('unsupportedFeature returns a located hard error', () => {
  const diagnostic = unsupportedFeature('VLA', {
    file: 'policy.c', line: 12, column: 7,
  });
  assert.strictEqual(diagnostic.severity, 'error');
  assert.strictEqual(diagnostic.phase, 'semantic');
  assert.strictEqual(diagnostic.code, DIAGNOSTIC_CODES.UNSUPPORTED_FEATURE);
  assert.strictEqual(diagnostic.file, 'policy.c');
  assert.strictEqual(diagnostic.line, 12);
  assert.strictEqual(diagnostic.column, 7);
  assert.strictEqual(diagnostic.message, 'unsupported C feature: VLA');
  assert.strictEqual(
    formatDiagnostic(diagnostic),
    'policy.c:12:7: error IFC0001: unsupported C feature: VLA',
  );
});

test('diagnostic rejects invalid locations', () => {
  assert.throws(
    () => diagnostic('X', 'parse', { file: '', line: 1, column: 1 }, 'bad'),
    TypeError,
  );
  assert.throws(
    () => diagnostic('X', 'parse', { file: 'a.c', line: 0, column: 1 }, 'bad'),
    RangeError,
  );
  assert.throws(
    () => diagnostic('X', 'parse', { file: 'a.c', line: 1, column: 0 }, 'bad'),
    RangeError,
  );
});

test('optimization defaults to O0 and keeps IEEE-754', () => {
  assert.strictEqual(OPTIMIZATION.defaultLevel, 'O0');
  assert.deepStrictEqual([...OPTIMIZATION.levels], ['O0', 'O1']);
  assert.strictEqual(OPTIMIZATION.preservesVolatile, true);
  assert.strictEqual(OPTIMIZATION.reordersAtomics, false);
  assert.strictEqual(OPTIMIZATION.fastMath, false);
  assert.strictEqual(OPTIMIZATION.deterministic, true);
  assert.deepStrictEqual([...OPTIMIZATION.o1Passes], [
    'constant-folding', 'local-propagation', 'dead-code-elimination', 'peephole',
  ]);
});

test('program model compiles the whole program to one .flowasm', () => {
  assert.strictEqual(PROGRAM_MODEL.objectFormat, null);
  assert.strictEqual(PROGRAM_MODEL.linker, null);
  assert.strictEqual(PROGRAM_MODEL.entry, 'crt0 calls main');
  assert.strictEqual(PROGRAM_MODEL.globalConstructors, false);
});

test('CLI contract is stable', () => {
  assert.strictEqual(CLI.name, 'iflow-cc');
  assert.strictEqual(CLI.usage, 'iflow-cc [options] <file.c...>');
  assert.deepStrictEqual({ ...CLI.exitCodes }, {
    ok: 0, compileError: 1, usageError: 2,
  });
  const flags = CLI.options.map(option => option.flag);
  for (const flag of ['-o', '-I', '-D', '-U', '-O0', '-O1', '--version', '--help']) {
    assert.ok(flags.includes(flag), `missing option ${flag}`);
  }
  assert.ok(!flags.includes('-ffast-math'));
});

test('contract is frozen and deterministic', () => {
  assert.strictEqual(CONTRACT.version, CONTRACT_VERSION);
  assert.ok(Object.isFrozen(CONTRACT));
  assert.ok(Object.isFrozen(C_ABI));
  assert.ok(Object.isFrozen(C_ABI.stack));
  assert.ok(Object.isFrozen(SUPPORTED_FEATURES));
  assert.ok(Object.isFrozen(SUPPORTED_FEATURES.types));
  assert.strictEqual(JSON.stringify(CONTRACT), JSON.stringify(CONTRACT));
});

console.log(`\n${passed} passed, ${failed} failed`);
if (failed > 0) {
  process.exit(1);
}
