#!/usr/bin/env node
/* tests/unit/disasm.test.cjs — unit tests for Suite.disasm */

const fs = require('fs');
const path = require('path');
const { JSDOM } = require('jsdom');

const dir = path.join(__dirname, '..', '..');
const repo = path.join(dir, '..', '..', '..');
const dom = new JSDOM('<!DOCTYPE html><html><body></body></html>', {
  runScripts: 'outside-only',
  url: 'https://localhost/',
});
const { window } = dom;
window.eval(fs.readFileSync(path.join(dir, 'js', 'disasm.js'), 'utf8'));
const Disasm = window.Suite.disasm;
const Flow32 = require('./flow32Fixture.cjs');

let passed = 0;
let failed = 0;

function assert(condition, message) {
  if (condition) {
    console.log('✓ ' + message);
    passed++;
  } else {
    console.log('✗ ' + message);
    failed++;
  }
}

function assertEq(actual, expected, message) {
  const same = JSON.stringify(actual) === JSON.stringify(expected);
  assert(same, message + (same ? '' : ' — expected ' + JSON.stringify(expected) + ' got ' + JSON.stringify(actual)));
}

function fixture(name) {
  return new Uint8Array(fs.readFileSync(path.join(repo, 'tools', 'iflow-compiler', 'test', name + '.flow')));
}

function tsOpcodeTable() {
  const source = fs.readFileSync(path.join(repo, 'tools', 'iflow-compiler', 'src', 'types.ts'), 'utf8');
  const start = source.indexOf('export enum Opcode {');
  const body = source.slice(start, source.indexOf('}', start));
  const table = {};
  for (const match of body.matchAll(/([A-Z]+)\s*=\s*(0x[0-9a-fA-F]+|\d+)/g)) {
    table[match[1]] = Number(match[2]);
  }
  return table;
}

function tsSizeTable() {
  const source = fs.readFileSync(path.join(repo, 'tools', 'iflow-compiler', 'src', 'types.ts'), 'utf8');
  const start = source.indexOf('export const INSTRUCTION_SIZES');
  const body = source.slice(start, source.indexOf('};', start));
  const table = {};
  for (const match of body.matchAll(/\[Opcode\.([A-Z]+)\]:\s*(\d+)/g)) {
    table[match[1]] = Number(match[2]);
  }
  return table;
}

function javaOpcodeTable() {
  const file = path.join(
    repo,
    'src',
    'packages',
    'iflow',
    '16',
    'src',
    'main',
    'java',
    'me',
    'majhrs16',
    'suite',
    'iflow',
    'vm',
    'isa',
    'Opcode.java'
  );
  const source = fs.readFileSync(file, 'utf8');
  const table = {};
  for (const match of source.matchAll(/public static final int ([A-Z]+)\s*=\s*(0x[0-9a-fA-F]+)/g)) {
    table[match[1]] = Number(match[2]);
  }
  return table;
}

console.log('\n=== Suite.disasm Unit Tests ===\n');

console.log('--- ISA table parity ---');
const tsOpcodes = tsOpcodeTable();
const tsSizes = tsSizeTable();
const javaOpcodes = javaOpcodeTable();
const jsOpcodes = {};
for (const [opcode, name] of Object.entries(Disasm.OPCODES)) {
  jsOpcodes[name] = Number(opcode);
}
assert(Object.keys(tsOpcodes).length >= 34, 'parses the TypeScript opcode enum');
assertEq(jsOpcodes, tsOpcodes, 'the JS opcode table matches types.ts');
assertEq(jsOpcodes, javaOpcodes, 'the JS opcode table matches Opcode.java');
const jsSizes = {};
for (const [opcode, name] of Object.entries(Disasm.OPCODES)) {
  jsSizes[name] = Disasm.SIZES[opcode];
}
assertEq(jsSizes, tsSizes, 'the JS size table matches types.ts');
for (const [name, size] of Object.entries(tsSizes)) {
  assert(
    Disasm.OPCODES[tsOpcodes[name]] === name && Disasm.SIZES[tsOpcodes[name]] === size,
    'consistent entry for ' + name
  );
}

console.log('\n--- simple.flow ---');
const simple = Disasm.decode(fixture('simple'));
assertEq(simple.userStart, 0x1000, 'starts at the user origin');
assertEq(simple.userEnd, 0x1005, 'ends at the code length');
assertEq(simple.entryPoint, 0x0202, 'reports the BIOS entry point');
assertEq(simple.instructions.length, 2, 'decodes two instructions');
assertEq(simple.instructions[0].text, 'LI R0, 0x1234', 'decodes LI');
assertEq(simple.instructions[0].bytes, [0x00, 0x00, 0x34, 0x12], 'keeps the instruction bytes');
assertEq(simple.instructions[1].text, 'HALT', 'decodes HALT');
assertEq(simple.blocks.length, 1, 'builds one block');
assertEq(simple.blocks[0].successors, [], 'the single block has no successors');
assertEq(simple.blocks[0].exits, [], 'the single block has no exits');
assertEq(simple.diagnostics, [], 'no diagnostics');

console.log('\n--- main_only.flow ---');
const mainOnly = Disasm.decode(fixture('main_only'));
assertEq(mainOnly.diagnostics, [], 'no diagnostics');
const call = mainOnly.instructions.find(instruction => instruction.mnemonic === 'CALL');
assert(call && call.target === 0x1004, 'resolves the CALL target');
const callBlock = mainOnly.blocks.find(block => block.start === 0x1000);
assert(
  callBlock && callBlock.successors.includes(0x1004) && callBlock.successors.includes(0x1003),
  'a CALL keeps the callee and the return edges'
);
const ret = mainOnly.instructions.find(instruction => instruction.mnemonic === 'RET');
assert(ret && ret.flow === 'return', 'marks RET as a return');
assertEq(mainOnly.blocks[mainOnly.blocks.length - 1].successors, [], 'the last block ends the CFG');

console.log('\n--- firmware.flow ---');
const firmware = Disasm.decode(fixture('firmware'));
assertEq(firmware.diagnostics, [], 'no diagnostics');
const exits = firmware.blocks.flatMap(block => block.exits);
assert(exits.includes(0x0102), 'a CALL into firmware is an exit');
assert(
  firmware.instructions.some(instruction => instruction.mnemonic === 'HOST'),
  'decodes HOST'
);

console.log('\n--- irq.flow y bios_screen.flow ---');
for (const name of ['irq', 'bios_screen']) {
  const result = Disasm.decode(fixture(name));
  assertEq(result.diagnostics, [], name + ' has no diagnostics');
  assert(result.instructions.length > 0, name + ' decodes instructions');
  const last = result.instructions[result.instructions.length - 1];
  assert(last.address + last.size === result.userEnd, name + ' covers the user range');
}

console.log('\n--- rango de usuario ---');
const override = Disasm.decode(fixture('simple'), { userStart: 0x1004 });
assertEq(override.instructions.length, 1, 'honours userStart');
assertEq(override.instructions[0].text, 'HALT', 'the override lands on the HALT');
let threw = false;
try {
  Disasm.decode(fixture('simple'), { userStart: 0x2000 });
} catch (error) {
  threw = error.name === 'DisasmError';
}
assert(threw, 'rejects a userStart outside the code');

console.log('\n--- errores y resincronización ---');
function programFileOffset(bytes) {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const tocOffset = view.getUint16(10, true);
  const tocCount = view.getUint16(12, true);
  for (let i = 0; i < tocCount; i++) {
    const base = tocOffset + i * 16;
    if (bytes[base] === 4) {
      return view.getUint32(base + 4, true);
    }
  }
  throw new Error('PROGRAM segment not found');
}

const unknown = Buffer.from(fixture('simple'));
unknown[programFileOffset(unknown)] = 0xf0;
const unknownResult = Disasm.decode(unknown);
assert(
  unknownResult.diagnostics.some(diagnostic => diagnostic.message.includes('opcode desconocido 0xF0')),
  'reports the unknown opcode'
);
assertEq(unknownResult.instructions[0].mnemonic, '.byte', 'emits .byte');
assert(unknownResult.instructions.length > 1, 'resynchronises after the .byte');

const badMagic = fixture('simple');
badMagic[0] = 0xff;
threw = false;
try {
  Disasm.decode(badMagic);
} catch (error) {
  threw = error.name === 'DisasmError' && /magic/.test(error.message);
}
assert(threw, 'rejects a bad magic');

const oldLayout = Buffer.from(fixture('simple'));
oldLayout.writeUInt32BE(0, 16);
threw = false;
try {
  Disasm.decode(oldLayout);
} catch (error) {
  threw = error.name === 'DisasmError' && /layout/.test(error.message);
}
assert(threw, 'rejects the previous layout');

threw = false;
try {
  Disasm.decode(new Uint8Array([0, 1, 2]));
} catch (error) {
  threw = error.name === 'DisasmError';
}
assert(threw, 'rejects a short header');

const truncated = Buffer.from(fixture('simple'));
truncated.writeUInt32LE(truncated.length, 20);
threw = false;
try {
  Disasm.decode(truncated);
} catch (error) {
  threw = error.name === 'DisasmError' && /truncad|incoherente/.test(error.message);
}
assert(threw, 'rejects a truncated payload');

console.log('\n--- ISA v3 table parity ---');
function tsV3Opcodes() {
  const source = fs.readFileSync(path.join(repo, 'tools', 'iflow-compiler', 'src', 'v3', 'types.ts'), 'utf8');
  const start = source.indexOf('export const OPCODES');
  const body = source.slice(start, source.indexOf('});', start));
  const forms = { RR: 0, RI: 1, RD: 2, WR: 3 };
  const table = {};
  for (const match of body.matchAll(/^\s*([A-Z0-9_]+): op\('([^']+)', (\d+), (\d+), \[([^\]]*)\](?:,\s*(true))?\),/gm)) {
    const formList = match[5]
      .split(',')
      .map(value => value.trim())
      .filter(Boolean)
      .map(value => forms[value]);
    table[match[3] + ':' + match[4]] = {
      mnemonic: match[2].toUpperCase(),
      forms: formList,
      usesRs: Boolean(match[6]),
    };
  }
  return table;
}
const tsV3 = tsV3Opcodes();
const jsV3 = {};
for (const [key, def] of Object.entries(Disasm.V3_OPCODES)) {
  jsV3[key] = { mnemonic: def.mnemonic.toUpperCase(), forms: def.forms, usesRs: Boolean(def.usesRs) };
}
assert(Object.keys(tsV3).length >= 51, 'parses the TypeScript v3 opcode table');
const jsV3Keys = Object.keys(jsV3).sort();
const tsV3Keys = Object.keys(tsV3).sort();
assertEq(jsV3Keys, tsV3Keys, 'the JS v3 opcode table has the same keys as types.ts');
assert(
  tsV3Keys.every(key => JSON.stringify(jsV3[key]) === JSON.stringify(tsV3[key])),
  'the JS v3 opcode table matches types.ts'
);

console.log('\n--- FLOWROM v4 ---');
const programAddress = Flow32.USER_BASE + 32;
const flow32Code = Buffer.concat([
  Flow32.encodeV3(0, 0, 1, { rd: 1, imm: 0x1234 }),
  Flow32.encodeV3(1, 0, 0, { rd: 2, rs: 1 }),
  Flow32.encodeV3(2, 1, 1, { rs: 0, imm: 3 }),
  Flow32.encodeV3(2, 6, 0),
  Flow32.encodeV3(2, 6, 0),
  Flow32.encodeV3(0, 0, 3, { rd: 5, rs: 4, base: 3, indexed: true, imm: 8, sizeCode: 2 }),
]);
const flow32 = Flow32.buildFlow32({
  programs: [{ loadAddress: Flow32.USER_BASE, code: flow32Code, capabilities: ['iflow.message.id'] }],
});
const decoded32 = Disasm.decode(flow32);
assertEq(decoded32.formatVersion, 4, 'detects FLOWROM v4');
assertEq(decoded32.resetVector, Flow32.BIOS_BASE, 'reports the BIOS reset vector');
assertEq(decoded32.programs.length, 1, 'reports the PROGRAM segments');
assertEq(decoded32.instructions.length, 6, 'decodes only the PROGRAM code');
assertEq(decoded32.diagnostics, [], 'no diagnostics for valid v4 code');
assert(
  decoded32.instructions.every(
    instruction => instruction.address >= Flow32.USER_BASE && instruction.address < 0x80000000
  ),
  'excludes BIOS, BOOT and KERNEL instructions'
);
assertEq(decoded32.instructions[0].address, programAddress, 'starts at the PRG3 code range');
assertEq(decoded32.instructions[0].text, 'MOV R1, 0x00001234', 'decodes MOV immediate');
assertEq(decoded32.instructions[1].text, 'ADD R2, R1', 'decodes ALU register');
assertEq(decoded32.instructions[2].text, 'JCC EQ, 0x02000034', 'resolves the JCC target');
assertEq(decoded32.instructions[2].target, 0x02000034, 'keeps the JCC target address');
assertEq(decoded32.instructions[3].text, 'HALT', 'decodes HALT');
assertEq(decoded32.instructions[5].text, 'MOV [R3 + R4 + 0x00000008], R5', 'decodes indexed STORE');
const branchBlock = decoded32.blocks.find(block => block.start === programAddress);
assert(
  branchBlock &&
    branchBlock.successors.includes(0x02000034) &&
    branchBlock.successors.includes(0x02000031),
  'builds the branch CFG edges'
);
const byteLoad = Flow32.buildFlow32({
  programs: [
    {
      loadAddress: Flow32.USER_BASE,
      code: Flow32.encodeV3(0, 0, 2, { rd: 1, base: 2, imm: 4, sizeCode: 0 }),
    },
  ],
});
assertEq(Disasm.decode(byteLoad).instructions[0].text, 'MOV.B R1, [R2 + 0x00000004]', 'decodes MOV.B load');
const atomic = Flow32.buildFlow32({
  programs: [
    {
      loadAddress: Flow32.USER_BASE,
      code: Flow32.encodeV3(3, 12, 3, { rd: 1, rs: 2, base: 3, imm: 4 }),
    },
  ],
});
assertEq(
  Disasm.decode(atomic).instructions[0].text,
  'AMOADD.W R1, R2, [R3 + 0x00000004]',
  'decodes AMOADD.W store form'
);
const unknown32Code = Buffer.concat([Buffer.from([0xbc]), Flow32.encodeV3(2, 6, 0)]);
const unknown32 = Flow32.buildFlow32({ programs: [{ loadAddress: Flow32.USER_BASE, code: unknown32Code }] });
const unknown32Result = Disasm.decode(unknown32);
assertEq(unknown32Result.instructions[0].mnemonic, '.byte', 'emits .byte for reserved v3 opcode');
assert(
  unknown32Result.diagnostics.some(diagnostic => diagnostic.message.includes('opcode v3 desconocido')),
  'reports reserved v3 opcode'
);
assertEq(unknown32Result.instructions[1].mnemonic, 'HALT', 'resynchronises after reserved v3 opcode');

const oldFormat32 = Buffer.from(flow32);
oldFormat32.writeUInt16LE(3, 8);
threw = false;
try {
  Disasm.decode(oldFormat32);
} catch (error) {
  threw = error.name === 'DisasmError' && /formatVersion/.test(error.message);
}
assert(threw, 'rejects retired formatVersion 3 in disassembler');
const badPrg32 = Buffer.from(flow32);
{
  const tocOffset = badPrg32.readUInt32LE(28);
  const tocCount = badPrg32.readUInt16LE(32);
  for (let i = 0; i < tocCount; i++) {
    const base = tocOffset + i * 64;
    if (badPrg32[base] === 4) {
      const offset = badPrg32.readUInt32LE(base + 4);
      badPrg32.write('XXXX', offset, 'ascii');
      break;
    }
  }
}
threw = false;
try {
  Disasm.decode(badPrg32);
} catch (error) {
  threw = error.name === 'DisasmError' && /PRG3/.test(error.message);
}
assert(threw, 'rejects PROGRAM without PRG3 magic');

console.log('\n--- listado ---');
const listing = Disasm.formatListing(simple);
assert(listing.includes('; entry 0x0202'), 'the listing reports the entry point');
assert(listing.includes('0x1000  00 00 34 12'), 'the listing shows address and bytes');
assert(listing.includes('LI R0, 0x1234'), 'the listing shows the mnemonic');
assert(listing.includes('; CFG'), 'the listing shows the CFG');
const unknownListing = Disasm.formatListing(unknownResult);
assert(unknownListing.includes('; diagnósticos'), 'the listing shows the diagnostics');
const listing32 = Disasm.formatListing(decoded32);
assert(listing32.includes('; FLOWROM v4, reset 0x00F00000'), 'the v4 listing reports the reset vector');
assert(listing32.includes('0x02000020'), 'the v4 listing uses the PROGRAM virtual address');
assert(!listing32.includes('0x80000000'), 'the v4 listing excludes firmware');
assert(listing32.includes('MOV R1, 0x00001234'), 'the v4 listing shows v3 mnemonics');

console.log('\n' + passed + ' passed, ' + failed + ' failed\n');
if (failed > 0) {
  process.exitCode = 1;
}
