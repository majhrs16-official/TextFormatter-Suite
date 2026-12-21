#!/usr/bin/env node
/**
 * v4 FLOWROM validator tests.
 *
 * Scope: header, TOC, hashes, per-type permissions, PRG3 subheader,
 * capability blob, CLI behavior and parity with the iflow-32 fixtures.
 */
'use strict';

const assert = require('assert');
const crypto = require('crypto');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { spawnSync } = require('child_process');
const {
  AssemblerV3,
  RomValidationError,
  SectionType,
  validateRom,
} = require('../../dist/v3');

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

function source(extra = '') {
  return `
.section .bios
.org 0x00F00000
.entry start
start:
  MOV R0, 0
  HALT
.section .boot
.org 0x80000000
.entry boot
boot:
  NOP
.section .kernel
.org 0x80001000
.entry kmain
kmain:
  NOP
${extra}
`;
}

function rom(extra = '') {
  return Buffer.from(new AssemblerV3().assemble(source(extra), 'validator.flowasm').bytes);
}

function programExtra(body = '') {
  return `
.section .program.main
.org 0x02000000
.entry main
.capability "iflow.property.read"
main:
  NOP
${body}
`;
}

function u16(buffer, offset) {
  return buffer.readUInt16LE(offset);
}

function u32(buffer, offset) {
  return buffer.readUInt32LE(offset);
}

function putU16(buffer, offset, value) {
  buffer.writeUInt16LE(value & 0xFFFF, offset);
}

function putU32(buffer, offset, value) {
  buffer.writeUInt32LE(value >>> 0, offset);
}

function sha256(data) {
  return crypto.createHash('sha256').update(data).digest();
}

function fixGlobalHash(bytes) {
  const romSize = u32(bytes, 20);
  const copy = Buffer.from(bytes.subarray(0, romSize));
  copy.fill(0, 48, 80);
  sha256(copy).copy(bytes, 48);
}

function fixSegmentHash(bytes, index) {
  const entry = u32(bytes, 28) + index * 64;
  const offset = u32(bytes, entry + 4);
  const size = u32(bytes, entry + 8);
  sha256(bytes.subarray(offset, offset + size)).copy(bytes, entry + 24);
}

function fixAllHashes(bytes) {
  const count = u16(bytes, 32);
  for (let i = 0; i < count; i += 1) {
    fixSegmentHash(bytes, i);
  }
  fixGlobalHash(bytes);
}

function tocIndex(bytes, type) {
  const toc = u32(bytes, 28);
  const count = u16(bytes, 32);
  for (let i = 0; i < count; i += 1) {
    if (bytes[toc + i * 64] === type) {
      return i;
    }
  }
  throw new Error(`TOC type not present: ${type}`);
}

function tocEntry(bytes, type) {
  return u32(bytes, 28) + tocIndex(bytes, type) * 64;
}

function programOffset(bytes) {
  return u32(bytes, tocEntry(bytes, SectionType.PROGRAM) + 4);
}

function expectInvalid(bytes, pattern) {
  assert.throws(() => validateRom(bytes), error => {
    assert.ok(error instanceof RomValidationError, `expected RomValidationError, got ${error}`);
    assert.strictEqual(error.unsupported, false, `unexpected unsupported error: ${error.message}`);
    assert.match(error.message, pattern);
    return true;
  });
}

function expectUnsupported(bytes, pattern) {
  assert.throws(() => validateRom(bytes), error => {
    assert.ok(error instanceof RomValidationError, `expected RomValidationError, got ${error}`);
    assert.strictEqual(error.unsupported, true, `expected unsupported error: ${error.message}`);
    assert.match(error.message, pattern);
    return true;
  });
}

test('accepts a minimal FLOWROM v4', () => {
  const image = validateRom(rom());
  assert.strictEqual(image.header.formatVersion, 4);
  assert.strictEqual(image.header.isaVersion, 32);
  assert.strictEqual(image.header.abiVersion, 3);
  assert.strictEqual(image.header.headerSize, 80);
  assert.strictEqual(image.header.tocEntrySize, 64);
  assert.strictEqual(image.header.hashAlgorithm, 1);
  assert.strictEqual(image.header.signed, false);
  assert.deepStrictEqual(
    image.segments.map(segment => segment.type),
    [SectionType.BIOS, SectionType.BOOT, SectionType.KERNEL]);
  assert.strictEqual(image.programs.length, 0);
  assert.strictEqual(image.bytes.length, image.header.romSize);
});

test('accepts a PROGRAM with data, bss and capabilities', () => {
  const image = validateRom(rom(programExtra(`
  .align 4096
.data
value:
  .word 0x11223344
.bss
.align 4
buffer:
  .space 8
`)));
  assert.strictEqual(image.programs.length, 1);
  const program = image.programs[0];
  assert.deepStrictEqual([...program.capabilities], ['iflow.property.read']);
  assert.ok(program.codeEnd > program.codeOffset);
  assert.ok(program.dataEnd > program.dataOffset);
  assert.ok(program.segment.memSize > program.segment.size);
});

test('accepts every iflow-32 ROM fixture', () => {
  const directory = path.resolve(
    __dirname, '../../../../src/packages/iflow/32/src/test/resources/rom/v3');
  const files = fs.readdirSync(directory).filter(file => file.endsWith('.rom'));
  assert.ok(files.length > 0, 'no .rom fixtures found');
  for (const file of files) {
    const image = validateRom(fs.readFileSync(path.join(directory, file)));
    assert.strictEqual(image.header.formatVersion, 4, file);
    assert.strictEqual(image.bytes.length, image.header.romSize, file);
  }
});

test('rejects iflow-16 and non-FLOWROM artifacts', () => {
  const iflow16 = Buffer.alloc(80);
  iflow16.write('FLOW', 0, 'ascii');
  expectUnsupported(iflow16, /iflow-16/);

  const other = Buffer.from('not a rom');
  expectUnsupported(other, /not a FLOWROM image/);
});

test('rejects truncated headers and unsupported versions', () => {
  expectInvalid(Buffer.from('abc'), /truncated before its magic/);
  const header = Buffer.alloc(8);
  header.write('FLOWROM\0', 0, 'ascii');
  expectInvalid(header, /header is truncated/);

  let bytes = rom();
  putU16(bytes, 8, 3);
  expectUnsupported(bytes, /formatVersion 3 is retired/);

  bytes = rom();
  putU16(bytes, 8, 5);
  expectUnsupported(bytes, /formatVersion 5/);

  bytes = rom();
  putU16(bytes, 10, 16);
  expectUnsupported(bytes, /isaVersion 16/);

  bytes = rom();
  putU16(bytes, 12, 2);
  expectUnsupported(bytes, /abiVersion 2/);

  bytes = rom();
  putU16(bytes, 14, 64);
  expectUnsupported(bytes, /headerSize 64/);

  bytes = rom();
  putU16(bytes, 34, 32);
  expectUnsupported(bytes, /tocEntrySize 32/);

  bytes = rom();
  putU32(bytes, 36, 2);
  expectUnsupported(bytes, /hashAlgorithm 2/);
});

test('rejects invalid header sizes, flags and TOC offsets', () => {
  let bytes = rom();
  putU32(bytes, 16, 2);
  expectInvalid(bytes, /header flags contain reserved bits/);

  bytes = rom();
  putU32(bytes, 20, 16 * 1024 * 1024 + 1);
  expectInvalid(bytes, /romSize exceeds 15 MiB program ROM window/);

  bytes = rom();
  putU32(bytes, 20, 64);
  expectInvalid(bytes, /romSize is smaller than the header/);

  bytes = rom();
  putU32(bytes, 20, bytes.length + 1);
  expectInvalid(bytes, /shorter than romSize/);

  bytes = rom();
  putU32(bytes, 28, 81);
  expectInvalid(bytes, /tocOffset must be at least 80 and 8-byte aligned/);

  bytes = rom();
  putU32(bytes, 28, 72);
  expectInvalid(bytes, /tocOffset must be at least 80 and 8-byte aligned/);

  bytes = rom();
  putU32(bytes, 28, (bytes.length - 64) & ~7);
  expectInvalid(bytes, /TOC does not fit in the ROM/);
});

test('rejects invalid global and segment hashes', () => {
  let bytes = rom();
  bytes.fill(0, 48, 80);
  expectInvalid(bytes, /header hash is all zero/);

  bytes = rom();
  bytes[48] ^= 1;
  expectInvalid(bytes, /header hash mismatch/);

  bytes = rom();
  bytes[u32(bytes, tocEntry(bytes, SectionType.BIOS) + 4)] ^= 1;
  fixGlobalHash(bytes);
  expectInvalid(bytes, /segment hash mismatch for BIOS/);
});

test('accepts signed ROMs and rejects bad signature fields', () => {
  const unsigned = rom();
  const oldSize = unsigned.length;
  const signed = Buffer.concat([unsigned, Buffer.from([1, 2, 3, 4])]);
  putU32(signed, 20, oldSize + 4);
  putU32(signed, 40, oldSize);
  putU32(signed, 44, 4);
  putU32(signed, 16, 1);
  fixGlobalHash(signed);

  const image = validateRom(signed);
  assert.strictEqual(image.header.signed, true);
  assert.strictEqual(image.header.signatureOffset, oldSize);
  assert.strictEqual(image.header.signatureSize, 4);

  let bytes = rom();
  putU32(bytes, 16, 1);
  expectInvalid(bytes, /signed ROM has no signature/);

  bytes = rom();
  putU32(bytes, 40, bytes.length - 4);
  putU32(bytes, 44, 4);
  fixGlobalHash(bytes);
  expectInvalid(bytes, /unsigned ROM has signature fields/);

  bytes = Buffer.from(signed);
  const bios = tocEntry(bytes, SectionType.BIOS);
  putU32(bytes, 40, u32(bytes, bios + 4));
  putU32(bytes, 44, 4);
  fixGlobalHash(bytes);
  expectInvalid(bytes, /signature overlaps a segment/);
});

test('rejects malformed TOC entries', () => {
  let bytes = rom();
  bytes[tocEntry(bytes, SectionType.BIOS)] = 8;
  fixGlobalHash(bytes);
  expectInvalid(bytes, /unknown TOC segment type 8/);

  bytes = rom();
  bytes[tocEntry(bytes, SectionType.BIOS) + 1] = 0x10;
  fixGlobalHash(bytes);
  expectInvalid(bytes, /TOC flags contain reserved bits/);

  bytes = rom();
  putU16(bytes, tocEntry(bytes, SectionType.BIOS) + 2, 1);
  fixGlobalHash(bytes);
  expectInvalid(bytes, /TOC reserved field is non-zero/);

  bytes = rom();
  putU32(bytes, tocEntry(bytes, SectionType.BIOS) + 8, 0);
  fixAllHashes(bytes);
  expectInvalid(bytes, /TOC segment has size 0/);

  bytes = rom();
  putU32(bytes, tocEntry(bytes, SectionType.BIOS) + 4, 80);
  fixAllHashes(bytes);
  expectInvalid(bytes, /TOC segment does not fit in the ROM/);

  bytes = rom();
  putU32(bytes, tocEntry(bytes, SectionType.BIOS) + 4, bytes.length);
  fixAllHashes(bytes);
  expectInvalid(bytes, /TOC segment does not fit in the ROM/);

  bytes = rom();
  putU32(bytes, tocEntry(bytes, SectionType.BIOS) + 20, 1);
  fixAllHashes(bytes);
  expectInvalid(bytes, /TOC memSize is smaller than size/);

  bytes = rom();
  putU32(bytes, tocEntry(bytes, SectionType.BIOS) + 12, 0x1001);
  fixAllHashes(bytes);
  expectInvalid(bytes, /TOC loadAddress is not 4 KiB aligned/);

  bytes = rom();
  const bios = tocEntry(bytes, SectionType.BIOS);
  putU32(bytes, bios + 12, 0xFFFFF000);
  putU32(bytes, bios + 20, 0x2000);
  fixAllHashes(bytes);
  expectInvalid(bytes, /TOC loadAddress \+ memSize overflows 32 bits/);

  bytes = rom();
  const entry = tocEntry(bytes, SectionType.BIOS);
  bytes.fill(0, entry + 24, entry + 56);
  fixGlobalHash(bytes);
  expectInvalid(bytes, /TOC segment hash is all zero/);

  bytes = rom();
  bytes[tocEntry(bytes, SectionType.BIOS) + 56] = 1;
  fixGlobalHash(bytes);
  expectInvalid(bytes, /TOC trailing reserved field is non-zero/);
});

test('requires exactly one BIOS, BOOT and KERNEL', () => {
  let bytes = rom();
  bytes[tocEntry(bytes, SectionType.KERNEL)] = SectionType.DATA;
  fixGlobalHash(bytes);
  expectInvalid(bytes, /exactly one BIOS, BOOT and KERNEL/);

  bytes = rom();
  bytes[tocEntry(bytes, SectionType.BOOT)] = SectionType.BIOS;
  fixGlobalHash(bytes);
  expectInvalid(bytes, /exactly one BIOS, BOOT and KERNEL/);
});

test('applies per-type permissions and addresses', () => {
  let bytes = rom();
  let entry = tocEntry(bytes, SectionType.BIOS);
  putU32(bytes, entry + 12, 0x00100000);
  fixAllHashes(bytes);
  expectInvalid(bytes, /BIOS XIP must be mapped at 0x00f00000/);

  bytes = rom();
  entry = tocEntry(bytes, SectionType.BIOS);
  putU32(bytes, entry + 20, u32(bytes, entry + 8) + 4096);
  fixAllHashes(bytes);
  expectInvalid(bytes, /BIOS XIP.*memSize == size/);

  bytes = rom();
  entry = tocEntry(bytes, SectionType.BIOS);
  bytes[entry + 1] = 0x07;
  fixAllHashes(bytes);
  expectInvalid(bytes, /W\^X violation in BIOS/);

  bytes = rom();
  entry = tocEntry(bytes, SectionType.BIOS);
  bytes[entry + 1] = 0x0D;
  fixAllHashes(bytes);
  expectInvalid(bytes, /BIOS XIP must be mapped at 0x00f00000/);

  bytes = rom();
  entry = tocEntry(bytes, SectionType.BOOT);
  putU32(bytes, entry + 12, 0x1000);
  fixAllHashes(bytes);
  expectInvalid(bytes, /BOOT must be in kernel space/);

  bytes = rom(programExtra());
  entry = tocEntry(bytes, SectionType.PROGRAM);
  putU32(bytes, entry + 12, 0x1000);
  fixAllHashes(bytes);
  expectInvalid(bytes, /PROGRAM must be in user space/);

  bytes = rom(`
.section .data
.org 0x80002000
.flags R
payload:
  .byte 1
`);
  entry = tocEntry(bytes, SectionType.DATA);
  bytes[entry + 1] = 0x05;
  fixAllHashes(bytes);
  expectInvalid(bytes, /DATA must be supervisor firmware\/kernel data/);
});

test('rejects invalid entry points and overlapping segments', () => {
  let bytes = rom();
  let entry = tocEntry(bytes, SectionType.BIOS);
  putU32(bytes, entry + 16, u32(bytes, entry + 12) + u32(bytes, entry + 8) + 4);
  fixGlobalHash(bytes);
  expectInvalid(bytes, /entryPoint is outside the BIOS segment/);

  bytes = rom(`
.section .data
.org 0x80002000
.flags R
payload:
  .byte 1
`);
  entry = tocEntry(bytes, SectionType.DATA);
  putU32(bytes, entry + 16, 1);
  fixGlobalHash(bytes);
  expectInvalid(bytes, /non-executable DATA has a non-zero entryPoint/);

  bytes = rom();
  const biosEntry = tocEntry(bytes, SectionType.BIOS);
  const bootEntry = tocEntry(bytes, SectionType.BOOT);
  putU32(bytes, bootEntry + 4, u32(bytes, biosEntry + 4));
  fixAllHashes(bytes);
  expectInvalid(bytes, /ROM segments overlap/);

  bytes = rom();
  const kernelEntry = tocEntry(bytes, SectionType.KERNEL);
  const boot = tocEntry(bytes, SectionType.BOOT);
  putU32(bytes, boot + 12, u32(bytes, kernelEntry + 12));
  putU32(bytes, boot + 16, u32(bytes, kernelEntry + 12));
  fixGlobalHash(bytes);
  expectInvalid(bytes, /virtual segments overlap/);

  bytes = rom();
  putU32(bytes, 24, 0);
  fixGlobalHash(bytes);
  expectInvalid(bytes, /resetVector is outside the BIOS segment/);
});

test('rejects malformed PRG3 subheaders', () => {
  let bytes = rom(programExtra());
  let entry = tocEntry(bytes, SectionType.PROGRAM);
  putU32(bytes, entry + 8, 16);
  putU32(bytes, entry + 16, u32(bytes, entry + 12) + 8);
  fixAllHashes(bytes);
  expectInvalid(bytes, /PROGRAM segment is smaller than PRG3/);

  bytes = rom(programExtra());
  bytes[programOffset(bytes)] = 0;
  fixAllHashes(bytes);
  expectInvalid(bytes, /does not start with PRG3/);

  bytes = rom(programExtra());
  putU32(bytes, programOffset(bytes) + 28, 1);
  fixAllHashes(bytes);
  expectInvalid(bytes, /PRG3 reserved field is non-zero/);

  bytes = rom(programExtra());
  putU32(bytes, programOffset(bytes) + 4, 0);
  fixAllHashes(bytes);
  expectInvalid(bytes, /invalid PRG3 code range/);

  bytes = rom(programExtra());
  entry = tocEntry(bytes, SectionType.PROGRAM);
  putU32(bytes, programOffset(bytes) + 12, 32);
  putU32(bytes, programOffset(bytes) + 16, u32(bytes, entry + 8) + 1);
  fixAllHashes(bytes);
  expectInvalid(bytes, /PRG3 data range is outside the segment/);

  bytes = rom(programExtra());
  putU32(bytes, programOffset(bytes) + 12, u32(bytes, programOffset(bytes) + 8));
  putU32(bytes, programOffset(bytes) + 16, u32(bytes, programOffset(bytes) + 8));
  fixAllHashes(bytes);
  expectInvalid(bytes, /PRG3 empty data range must be 0\/0/);

  bytes = rom(programExtra());
  entry = tocEntry(bytes, SectionType.PROGRAM);
  putU32(bytes, programOffset(bytes) + 20, u32(bytes, entry + 8));
  putU32(bytes, programOffset(bytes) + 24, 2);
  fixAllHashes(bytes);
  expectInvalid(bytes, /PRG3 capability range is outside the segment/);

  bytes = rom(programExtra());
  entry = tocEntry(bytes, SectionType.PROGRAM);
  putU32(bytes, entry + 16, u32(bytes, entry + 12) + 1);
  fixGlobalHash(bytes);
  expectInvalid(bytes, /PROGRAM entryPoint is outside the PRG3 code range/);
});

test('rejects malformed capability blobs', () => {
  let bytes = rom(programExtra());
  const offset = programOffset(bytes);
  const capabilities = u32(bytes, offset + 20);
  bytes[offset + capabilities + 4] = 0x78;
  fixAllHashes(bytes);
  expectInvalid(bytes, /unknown capability: xflow\.property\.read/);

  bytes = rom(programExtra());
  putU16(bytes, programOffset(bytes) + u32(bytes, programOffset(bytes) + 20), 257);
  fixAllHashes(bytes);
  expectInvalid(bytes, /capability count exceeds 256/);

  bytes = rom(programExtra());
  bytes[programOffset(bytes) + u32(bytes, programOffset(bytes) + 20) + 4] = 0xFF;
  fixAllHashes(bytes);
  expectInvalid(bytes, /capability is not valid UTF-8/);
});

test('ignores bytes after romSize', () => {
  const bytes = rom();
  const padded = Buffer.concat([bytes, Buffer.from([1, 2, 3])]);
  const image = validateRom(padded);
  assert.strictEqual(image.header.romSize, bytes.length);
  assert.strictEqual(image.bytes.length, bytes.length);
});

test('CLI validates artifacts and returns a non-zero exit on failure', () => {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'iflow-val-'));
  const cli = path.resolve(__dirname, '../../dist/validate-cli.js');
  try {
    const valid = path.join(directory, 'valid.rom');
    fs.writeFileSync(valid, rom());
    const ok = spawnSync(process.execPath, [cli, valid, '--json'], { encoding: 'utf8' });
    assert.strictEqual(ok.status, 0, ok.stderr);
    const parsed = JSON.parse(ok.stdout);
    assert.strictEqual(parsed.header.formatVersion, 4);

    const invalid = path.join(directory, 'invalid.rom');
    fs.writeFileSync(invalid, Buffer.from('nope'));
    const failure = spawnSync(process.execPath, [cli, invalid], { encoding: 'utf8' });
    assert.strictEqual(failure.status, 1);
    assert.match(failure.stderr, /Invalid ROM|Unsupported ROM/);
  } finally {
    fs.rmSync(directory, { recursive: true, force: true });
  }
});

if (failed > 0) {
  console.error(`\n${failed} test(s) failed, ${passed} passed`);
  process.exitCode = 1;
} else {
  console.log(`\n${passed} test(s) passed`);
}
