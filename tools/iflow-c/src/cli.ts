#!/usr/bin/env node
/**
 * C5 — `iflow-cc` command-line driver.
 *
 * Exit codes follow the frozen C0 CLI contract: 0 on success, 1 on compile or
 * I/O failure, 2 on command-line usage errors. Without `-o`, the generated
 * `.flowasm` is written to stdout so the CLI composes with the v3 assembler.
 */

import * as fs from 'fs';

import { CLI, CONTRACT_VERSION, DIAGNOSTIC_CODES, formatDiagnostic } from './contract';
import { compileSources, type CompileSource } from './compile';
import type { PredefinedMacro } from './frontend';
import type { OptimizationLevel } from './ir';

interface CliOptions {
  readonly output: string | null;
  readonly includePaths: string[];
  readonly predefined: PredefinedMacro[];
  readonly optimization: OptimizationLevel;
  readonly inputs: string[];
  readonly help: boolean;
  readonly version: boolean;
}

class UsageError extends Error {}

function parseArguments(argv: readonly string[]): CliOptions {
  const result = {
    output: null as string | null,
    includePaths: [] as string[],
    predefined: [] as PredefinedMacro[],
    optimization: 'O0' as OptimizationLevel,
    inputs: [] as string[],
    help: false,
    version: false,
  };
  let index = 0;
  let optionsEnded = false;
  while (index < argv.length) {
    const argument = argv[index];
    index += 1;
    if (optionsEnded || argument === '-' || !argument.startsWith('-')) {
      result.inputs.push(argument);
      continue;
    }
    if (argument === '--') {
      optionsEnded = true;
      continue;
    }
    if (argument === '--help') {
      result.help = true;
      continue;
    }
    if (argument === '--version') {
      result.version = true;
      continue;
    }
    if (argument === '-O0') {
      result.optimization = 'O0';
      continue;
    }
    if (argument === '-O1') {
      result.optimization = 'O1';
      continue;
    }
    if (argument === '-o' || argument === '-I' || argument === '-D'
      || argument === '-U') {
      const value = argv[index];
      if (value === undefined) {
        throw new UsageError(`option '${argument}' requires an argument`);
      }
      index += 1;
      applyValuedOption(result, argument, value);
      continue;
    }
    if (argument.startsWith('-o') && argument.length > 2) {
      applyValuedOption(result, '-o', argument.slice(2));
      continue;
    }
    if (argument.startsWith('-I') && argument.length > 2) {
      applyValuedOption(result, '-I', argument.slice(2));
      continue;
    }
    if (argument.startsWith('-D') && argument.length > 2) {
      applyValuedOption(result, '-D', argument.slice(2));
      continue;
    }
    if (argument.startsWith('-U') && argument.length > 2) {
      applyValuedOption(result, '-U', argument.slice(2));
      continue;
    }
    throw new UsageError(`unknown option '${argument}'`);
  }
  return result;
}

function applyValuedOption(
  options: {
    output: string | null;
    includePaths: string[];
    predefined: PredefinedMacro[];
  },
  option: string,
  value: string,
): void {
  switch (option) {
    case '-o':
      options.output = value;
      return;
    case '-I':
      options.includePaths.push(value);
      return;
    case '-D': {
      const equals = value.indexOf('=');
      const name = equals < 0 ? value : value.slice(0, equals);
      const replacement = equals < 0 ? '1' : value.slice(equals + 1);
      validateMacroName(name, '-D');
      options.predefined.push({ name, value: replacement });
      return;
    }
    case '-U': {
      validateMacroName(value, '-U');
      options.predefined.push({ name: value, undefine: true });
      return;
    }
    default:
      throw new UsageError(`unknown option '${option}'`);
  }
}

function validateMacroName(name: string, option: string): void {
  if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(name)) {
    throw new UsageError(`invalid macro name '${name}' for ${option}`);
  }
}

function helpText(): string {
  const lines = [
    `Usage: ${CLI.usage}`,
    '',
    `Target: iflow-32, ISA v3, output .flowasm (contract ${CONTRACT_VERSION})`,
    '',
    'Options:',
  ];
  for (const option of CLI.options) {
    const flag = option.argument === null
      ? option.flag
      : `${option.flag} ${option.argument}`;
    lines.push(`  ${flag.padEnd(18)}${option.description}`);
  }
  return `${lines.join('\n')}\n`;
}

function main(argv: readonly string[]): number {
  let options: CliOptions;
  try {
    options = parseArguments(argv);
  } catch (error) {
    if (error instanceof UsageError) {
      process.stderr.write(
        `iflow-cc: error ${DIAGNOSTIC_CODES.USAGE_ERROR}: ${error.message}\n`,
      );
      return CLI.exitCodes.usageError;
    }
    throw error;
  }

  if (options.help) {
    process.stdout.write(helpText());
    return CLI.exitCodes.ok;
  }
  if (options.version) {
    process.stdout.write(`${CONTRACT_VERSION}\n`);
    return CLI.exitCodes.ok;
  }
  if (options.inputs.length === 0) {
    process.stderr.write(
      `iflow-cc: error ${DIAGNOSTIC_CODES.USAGE_ERROR}: no input files\n`,
    );
    return CLI.exitCodes.usageError;
  }

  const sources: CompileSource[] = [];
  for (const input of options.inputs) {
    if (input === '-') {
      sources.push({ file: '<stdin>', source: fs.readFileSync(0, 'utf8') });
      continue;
    }
    try {
      sources.push({ file: input, source: fs.readFileSync(input, 'utf8') });
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      process.stderr.write(
        `iflow-cc: error: cannot read '${input}': ${message}\n`,
      );
      return CLI.exitCodes.compileError;
    }
  }

  const result = compileSources(sources, {
    includePaths: options.includePaths,
    predefined: options.predefined,
    optimization: options.optimization,
  });
  if (!result.success || result.flowasm === null) {
    for (const item of result.diagnostics) {
      process.stderr.write(`${formatDiagnostic(item)}\n`);
    }
    return CLI.exitCodes.compileError;
  }

  if (options.output === null || options.output === '-') {
    process.stdout.write(result.flowasm);
    return CLI.exitCodes.ok;
  }
  try {
    fs.writeFileSync(options.output, result.flowasm, 'utf8');
  } catch (error) {
    const message = error instanceof Error ? error.message : String(error);
    process.stderr.write(
      `iflow-cc: error: cannot write '${options.output}': ${message}\n`,
    );
    return CLI.exitCodes.compileError;
  }
  return CLI.exitCodes.ok;
}

process.exitCode = main(process.argv.slice(2));
