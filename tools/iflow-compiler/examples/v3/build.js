#!/usr/bin/env node
/**
 * Builds the v3 example corpus.
 *
 * Each program is a PROGRAM-only source. The script prepends the reference
 * firmware (BIOS + BOOT + KERNEL), assembles the complete ROM, validates it
 * with the same validator exposed as `iflow-val`, and checks determinism.
 *
 * `--check` assembles in memory and does not write `build/`.
 */
'use strict';

const crypto = require('crypto');
const fs = require('fs');
const path = require('path');
const { AssemblerV3, validateRom } = require('../../dist/v3');

const root = path.resolve(__dirname, '../../../..');
const firmwarePath = path.join(__dirname, 'firmware.flowasm');
const programsDir = path.join(__dirname, 'programs');
const outDir = path.join(__dirname, 'build');
const fixturePath = path.join(
  root,
  'src',
  'packages',
  'iflow',
  '32',
  'src',
  'test',
  'resources',
  'rom',
  'v3',
  'program-loader.rom',
);

function sha256(bytes) {
  return crypto.createHash('sha256').update(Buffer.from(bytes)).digest('hex');
}

function assemble(firmware, program, name) {
  const source = `${firmware.trimEnd()}\n\n${program.trimStart()}\n`;
  const result = new AssemblerV3().assemble(source, `${name}.flowasm`);
  validateRom(result.bytes);
  return result.bytes;
}

function firstDifference(left, right) {
  const length = Math.min(left.length, right.length);
  for (let index = 0; index < length; index += 1) {
    if (left[index] !== right[index]) {
      return `byte ${index}: ${left[index]} != ${right[index]}`;
    }
  }
  return `length ${left.length} != ${right.length}`;
}

function main() {
  const check = process.argv.includes('--check');
  const firmware = fs.readFileSync(firmwarePath, 'utf8');
  const programs = fs
    .readdirSync(programsDir)
    .filter(name => name.endsWith('.flowasm'))
    .sort();

  if (programs.length === 0) {
    throw new Error(`no .flowasm programs under ${programsDir}`);
  }

  if (!check) {
    fs.mkdirSync(outDir, { recursive: true });
  }

  const firmwareRom = new AssemblerV3().assemble(firmware, 'firmware.flowasm').bytes;
  const firmwareAgain = new AssemblerV3().assemble(firmware, 'firmware.flowasm').bytes;
  if (Buffer.compare(Buffer.from(firmwareRom), Buffer.from(firmwareAgain)) !== 0) {
    throw new Error('firmware.rom: assembly is not deterministic');
  }
  validateRom(firmwareRom);
  if (!check) {
    fs.writeFileSync(path.join(outDir, 'firmware.rom'), firmwareRom);
  }
  console.log(`OK firmware.rom ${firmwareRom.length} B ${sha256(firmwareRom)}`);

  let fixture = null;
  for (const file of programs) {
    const name = path.basename(file, '.flowasm');
    const program = fs.readFileSync(path.join(programsDir, file), 'utf8');
    const first = assemble(firmware, program, name);
    const second = assemble(firmware, program, name);
    if (Buffer.compare(Buffer.from(first), Buffer.from(second)) !== 0) {
      throw new Error(`${name}: assembly is not deterministic`);
    }

    if (!check) {
      fs.writeFileSync(path.join(outDir, `${name}.rom`), first);
    }
    console.log(`OK ${name}.rom ${first.length} B ${sha256(first)}`);

    if (name === 'loader') {
      fixture = fs.readFileSync(fixturePath);
      if (Buffer.compare(Buffer.from(first), fixture) !== 0) {
        throw new Error(
          `loader.rom does not match program-loader.rom (${firstDifference(first, fixture)})`,
        );
      }
      console.log(`OK loader.rom == program-loader.rom (${sha256(fixture)})`);
    }
  }

  if (fixture === null) {
    throw new Error('programs/loader.flowasm is missing; parity fixture not checked');
  }
  console.log(`${programs.length} program(s) validated${check ? ' (check only)' : ''}`);
}

try {
  main();
} catch (error) {
  console.error(`FAIL ${error.message}`);
  if (error.diagnostics) {
    for (const diagnostic of error.diagnostics) {
      console.error(`  ${diagnostic.line}:${diagnostic.column} ${diagnostic.message}`);
    }
  }
  process.exitCode = 1;
}
