#!/usr/bin/env node
/**
 * `iflow-val`: validates a v3 FLOWROM artifact against ADR-037 §8.
 *
 * The validator is intentionally independent from the VM loader. It checks the
 * header, TOC, hashes, per-type permissions, PRG3 subheaders and capability
 * blobs before an artifact is handed to `iflow-32`.
 */

import { program } from 'commander';
import * as fs from 'fs';
import * as path from 'path';
import { RomValidationError, validateRom, type ValidatedRom } from './v3';

interface CliOptions {
  readonly json?: boolean;
  readonly verbose?: boolean;
}

program
  .name('iflow-val')
  .description('Validate a v3 FLOWROM artifact (.rom)')
  .version('1.0.0')
  .argument('<rom>', 'FLOWROM v3 artifact')
  .option('-j, --json', 'print the validated image as JSON')
  .option('-v, --verbose', 'print every TOC segment')
  .parse(process.argv);

const options = program.opts<CliOptions>();
const input = program.args[0];
const inputPath = path.resolve(input);

main(inputPath, options)
  .then(code => {
    process.exitCode = code;
  })
  .catch(error => {
    console.error(`Error: ${(error as Error).message}`);
    process.exitCode = 1;
  });

async function main(file: string, cli: CliOptions): Promise<number> {
  if (!fs.existsSync(file)) {
    console.error(`Error: file not found: ${file}`);
    return 1;
  }

  let image: ValidatedRom;
  try {
    image = validateRom(fs.readFileSync(file));
  } catch (error) {
    if (error instanceof RomValidationError) {
      const kind = error.unsupported ? 'Unsupported ROM' : 'Invalid ROM';
      console.error(`${kind}: ${error.message}`);
      return 1;
    }
    throw error;
  }

  if (cli.json) {
    console.log(JSON.stringify(toJson(file, image), null, 2));
    return 0;
  }

  console.log(
    `✓ Valid FLOWROM v3: ${file} (${image.header.romSize} bytes, `
    + `${image.segments.length} segments, ${image.programs.length} programs)`);
  console.log(
    `  reset=0x${hex(image.header.resetVector, 8)} `
    + `toc=0x${hex(image.header.tocOffset, 8)} `
    + `entries=${image.header.tocCount}`);

  if (cli.verbose) {
    for (const segment of image.segments) {
      console.log(
        `  ${segment.typeName.padEnd(8)} ${flags(segment.flags)} `
        + `offset=0x${hex(segment.offset, 8)} size=${segment.size} `
        + `load=0x${hex(segment.loadAddress, 8)} `
        + `entry=0x${hex(segment.entryPoint, 8)}`);
    }
    for (const item of image.programs) {
      console.log(
        `  PROGRAM capabilities=${item.capabilities.length > 0
          ? item.capabilities.join(',')
          : '(none)'}`);
    }
  }
  return 0;
}

function toJson(file: string, image: ValidatedRom): unknown {
  return {
    file,
    header: {
      ...image.header,
      hash: Buffer.from(image.header.hash).toString('hex'),
    },
    segments: image.segments.map(segment => ({
      type: segment.type,
      typeName: segment.typeName,
      flags: segment.flags,
      offset: segment.offset,
      size: segment.size,
      loadAddress: segment.loadAddress,
      entryPoint: segment.entryPoint,
      memSize: segment.memSize,
      hash: Buffer.from(segment.hash).toString('hex'),
    })),
    programs: image.programs.map(item => ({
      codeOffset: item.codeOffset,
      codeEnd: item.codeEnd,
      dataOffset: item.dataOffset,
      dataEnd: item.dataEnd,
      capabilitiesOffset: item.capabilitiesOffset,
      capabilitiesLength: item.capabilitiesLength,
      capabilities: item.capabilities,
    })),
  };
}

function flags(value: number): string {
  return [
    (value & 0x01) !== 0 ? 'R' : '-',
    (value & 0x02) !== 0 ? 'W' : '-',
    (value & 0x04) !== 0 ? 'X' : '-',
    (value & 0x08) !== 0 ? 'U' : '-',
  ].join('');
}

function hex(value: number, width: number): string {
  return value.toString(16).padStart(width, '0');
}
