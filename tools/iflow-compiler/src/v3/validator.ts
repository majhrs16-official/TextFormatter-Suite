/**
 * Validator for the v4 {@code FLOWROM} container of ADR-047.
 *
 * The old v3 layout is rejected explicitly; validation mirrors Java RomParser.
 */

import { createHash } from 'crypto';
import { TextDecoder } from 'util';
import { isKnownCapability, SectionType } from './types';

const HASH_SIZE = 32;
const HEADER_SIZE = 80;
const TOC_ENTRY_SIZE = 64;
const FORMAT_VERSION = 4;
const ISA_VERSION = 32;
const ABI_VERSION = 3;
const HASH_ALGORITHM_SHA256 = 1;
const BIOS_BASE = 0x00F0_0000;
const BIOS_END = 0x0100_0000;
const MAX_ROM_SIZE = BIOS_BASE;
const MAX_TOC_ENTRIES = 0xFFFF;
const MAX_PROGRAMS = MAX_TOC_ENTRIES - 3;
const PAGE_SIZE = 4096;
const PRG3_SIZE = 32;
const MAX_CAPABILITIES = 256;
const MAX_CAPABILITY_BYTES = 128;

const ADDRESS_SPACE_END = 0x1_0000_0000;
const ROM_END = BIOS_END;
const USER_BASE = 0x0200_0000;
const USER_END = 0x8000_0000;
const KERNEL_BASE = 0x8000_0000;

const HASH_OFFSET = 48;
const MAGIC = Uint8Array.from([0x46, 0x4c, 0x4f, 0x57, 0x52, 0x4f, 0x4d, 0x00]);
const IFLOW16_MAGIC = Uint8Array.from([0x46, 0x4c, 0x4f, 0x57]);
const PRG3_MAGIC = Uint8Array.from([0x50, 0x52, 0x47, 0x33]);
const ZERO_HASH = new Uint8Array(HASH_SIZE);

export class RomValidationError extends Error {
  readonly unsupported: boolean;
  readonly code: string;

  constructor(
    message: string,
    options: { unsupported?: boolean; code?: string } = {},
  ) {
    super(message);
    this.name = 'RomValidationError';
    this.unsupported = options.unsupported ?? false;
    this.code = options.code ?? (this.unsupported ? 'UNSUPPORTED_FORMAT' : 'INVALID_ROM');
    Object.setPrototypeOf(this, RomValidationError.prototype);
  }
}

export interface RomHeader {
  readonly formatVersion: number;
  readonly isaVersion: number;
  readonly abiVersion: number;
  readonly headerSize: number;
  readonly flags: number;
  readonly romSize: number;
  readonly resetVector: number;
  readonly tocOffset: number;
  readonly tocCount: number;
  readonly tocEntrySize: number;
  readonly hashAlgorithm: number;
  readonly signatureOffset: number;
  readonly signatureSize: number;
  readonly hash: Uint8Array;
  readonly signed: boolean;
}

export interface RomSegment {
  readonly type: SectionType;
  readonly typeName: string;
  readonly flags: number;
  readonly offset: number;
  readonly size: number;
  readonly loadAddress: number;
  readonly entryPoint: number;
  readonly memSize: number;
  readonly hash: Uint8Array;
  readonly data: Uint8Array;
}

export interface RomProgram {
  readonly segment: RomSegment;
  readonly codeOffset: number;
  readonly codeEnd: number;
  readonly dataOffset: number;
  readonly dataEnd: number;
  readonly capabilitiesOffset: number;
  readonly capabilitiesLength: number;
  readonly capabilities: readonly string[];
}

export interface ValidatedRom {
  readonly header: RomHeader;
  readonly segments: readonly RomSegment[];
  readonly programs: readonly RomProgram[];
  readonly bytes: Uint8Array;
}

interface TocEntry {
  readonly type: SectionType;
  readonly typeName: string;
  readonly flags: number;
  readonly offset: number;
  readonly size: number;
  readonly loadAddress: number;
  readonly entryPoint: number;
  readonly memSize: number;
  readonly hash: Uint8Array;
}

/**
 * Validates a complete v4 FLOWROM image.
 *
 * @throws {RomValidationError} when the artifact is malformed or unsupported.
 */
export function validateRom(data: Uint8Array): ValidatedRom {
  if (!(data instanceof Uint8Array)) {
    invalid('ROM data is null');
  }
  if (data.length < MAGIC.length) {
    rejectIflow16IfPresent(data);
    invalid('ROM is truncated before its magic');
  }
  if (!matches(data, 0, MAGIC)) {
    rejectIflow16IfPresent(data);
    unsupported('not a FLOWROM image', 'NOT_FLOWROM');
  }
  if (data.length < HEADER_SIZE) {
    invalid('ROM header is truncated');
  }

  const formatVersion = u16(data, 8);
  const isaVersion = u16(data, 10);
  const abiVersion = u16(data, 12);
  const headerSize = u16(data, 14);
  const flags = u32(data, 16);
  const romSizeLong = u32(data, 20);
  const resetVector = u32(data, 24);
  const tocOffsetLong = u32(data, 28);
  const tocCount = u16(data, 32);
  const tocEntrySize = u16(data, 34);
  const hashAlgorithm = u32(data, 36);
  const signatureOffsetLong = u32(data, 40);
  const signatureSizeLong = u32(data, 44);

  if (formatVersion !== FORMAT_VERSION) {
    if (formatVersion === 3) {
      unsupported('formatVersion 3 is retired; rebuild as formatVersion 4', 'FORMAT_VERSION');
    }
    unsupported(`unsupported formatVersion ${formatVersion}`, 'FORMAT_VERSION');
  }
  if (isaVersion !== ISA_VERSION) {
    unsupported(`unsupported isaVersion ${isaVersion}`, 'ISA_VERSION');
  }
  if (abiVersion !== ABI_VERSION) {
    unsupported(`unsupported abiVersion ${abiVersion}`, 'ABI_VERSION');
  }
  if (headerSize !== HEADER_SIZE) {
    unsupported(`unsupported headerSize ${headerSize}`, 'HEADER_SIZE');
  }
  if ((flags & 0xFFFF_FFFE) !== 0) {
    invalid('header flags contain reserved bits');
  }
  if (romSizeLong > MAX_ROM_SIZE) {
    invalid('romSize exceeds 15 MiB program ROM window');
  }
  if (romSizeLong < HEADER_SIZE) {
    invalid('romSize is smaller than the header');
  }
  const romSize = romSizeLong;
  if (data.length < romSize) {
    invalid('ROM data is shorter than romSize');
  }
  if (tocOffsetLong < HEADER_SIZE || tocOffsetLong % 8 !== 0) {
    invalid('tocOffset must be at least 80 and 8-byte aligned');
  }
  if (tocCount > MAX_TOC_ENTRIES) {
    invalid(`tocCount exceeds ${MAX_TOC_ENTRIES}`);
  }
  const tocEnd = tocOffsetLong + tocCount * TOC_ENTRY_SIZE;
  if (tocOffsetLong > romSize || tocEnd > romSize) {
    invalid('TOC does not fit in the ROM');
  }
  const minimumSegmentOffset = HEADER_SIZE + tocCount * TOC_ENTRY_SIZE;
  if (tocEntrySize !== TOC_ENTRY_SIZE) {
    unsupported(`unsupported tocEntrySize ${tocEntrySize}`, 'TOC_ENTRY_SIZE');
  }
  if (hashAlgorithm !== HASH_ALGORITHM_SHA256) {
    unsupported(`unsupported hashAlgorithm ${hashAlgorithm}`, 'HASH_ALGORITHM');
  }

  const signed = (flags & 1) !== 0;
  if (signed) {
    if (signatureSizeLong === 0) {
      invalid('signed ROM has no signature');
    }
    if (signatureOffsetLong < HEADER_SIZE
        || signatureOffsetLong + signatureSizeLong > romSize) {
      invalid('signature does not fit in the ROM');
    }
  } else if (signatureOffsetLong !== 0 || signatureSizeLong !== 0) {
    invalid('unsigned ROM has signature fields');
  }

  const headerHash = data.slice(HASH_OFFSET, HASH_OFFSET + HASH_SIZE);
  if (isZero(headerHash)) {
    invalid('ROM header hash is all zero');
  }
  if (!sameBytes(headerHash, globalHash(data, romSize))) {
    invalid('ROM header hash mismatch');
  }

  const entries: TocEntry[] = [];
  for (let i = 0; i < tocCount; i += 1) {
    const base = tocOffsetLong + i * TOC_ENTRY_SIZE;
    const typeCode = data[base];
    const type = segmentType(typeCode);
    const typeName = SectionType[type];
    const segmentFlags = data[base + 1];
    if ((segmentFlags & 0xF0) !== 0) {
      invalid('TOC flags contain reserved bits');
    }
    if (u16(data, base + 2) !== 0) {
      invalid('TOC reserved field is non-zero');
    }

    const offset = u32(data, base + 4);
    const size = u32(data, base + 8);
    const loadAddress = u32(data, base + 12);
    const entryPoint = u32(data, base + 16);
    const memSize = u32(data, base + 20);

    if (size === 0) {
      invalid('TOC segment has size 0');
    }
    if (offset < minimumSegmentOffset || offset + size > romSize) {
      invalid('TOC segment does not fit in the ROM');
    }
    if (overlaps(offset, offset + size, tocOffsetLong, tocEnd)) {
      invalid('TOC segment overlaps the TOC');
    }
    if (memSize < size) {
      invalid('TOC memSize is smaller than size');
    }
    if (loadAddress % PAGE_SIZE !== 0) {
      invalid('TOC loadAddress is not 4 KiB aligned');
    }
    if (loadAddress + memSize > ADDRESS_SPACE_END) {
      invalid('TOC loadAddress + memSize overflows 32 bits');
    }
    const segmentHash = data.slice(base + 24, base + 24 + HASH_SIZE);
    if (isZero(segmentHash)) {
      invalid('TOC segment hash is all zero');
    }
    if (!isZero(data, base + 56, 8)) {
      invalid('TOC trailing reserved field is non-zero');
    }

    entries.push({
      type,
      typeName,
      flags: segmentFlags,
      offset,
      size,
      loadAddress,
      entryPoint,
      memSize,
      hash: segmentHash,
    });
  }

  let biosCount = 0;
  let bootCount = 0;
  let kernelCount = 0;
  let programCount = 0;
  for (const entry of entries) {
    switch (entry.type) {
      case SectionType.BIOS:
        biosCount += 1;
        break;
      case SectionType.BOOT:
        bootCount += 1;
        break;
      case SectionType.KERNEL:
        kernelCount += 1;
        break;
      case SectionType.PROGRAM:
        programCount += 1;
        break;
      default:
        break;
    }
  }
  if (biosCount !== 1 || bootCount !== 1 || kernelCount !== 1) {
    invalid('ROM must contain exactly one BIOS, BOOT and KERNEL');
  }
  if (programCount > MAX_PROGRAMS) {
    invalid(`ROM contains more than ${MAX_PROGRAMS} programs`);
  }

  for (const entry of entries) {
    validateTocEntry(entry);
  }
  for (let i = 0; i < entries.length; i += 1) {
    for (let j = i + 1; j < entries.length; j += 1) {
      const first = entries[i];
      const second = entries[j];
      if (overlaps(
        first.offset, first.offset + first.size,
        second.offset, second.offset + second.size,
      )) {
        invalid('ROM segments overlap');
      }
      if (overlaps(
        first.loadAddress, first.loadAddress + first.memSize,
        second.loadAddress, second.loadAddress + second.memSize,
      )) {
        invalid('virtual segments overlap');
      }
    }
  }

  if (signed) {
    const signatureStart = signatureOffsetLong;
    const signatureEnd = signatureStart + signatureSizeLong;
    if (overlaps(signatureStart, signatureEnd, 0, HEADER_SIZE)
        || overlaps(signatureStart, signatureEnd, tocOffsetLong, tocEnd)) {
      invalid('signature overlaps the header or TOC');
    }
    for (const entry of entries) {
      if (overlaps(
        signatureStart, signatureEnd,
        entry.offset, entry.offset + entry.size,
      )) {
        invalid('signature overlaps a segment');
      }
    }
  }

  const segments: RomSegment[] = [];
  for (const entry of entries) {
    const segmentData = data.slice(entry.offset, entry.offset + entry.size);
    if (!sameBytes(entry.hash, sha256(segmentData))) {
      invalid(`segment hash mismatch for ${entry.typeName}`);
    }
    segments.push({
      ...entry,
      data: segmentData,
    });
  }

  const programs: RomProgram[] = [];
  let bios: RomSegment | undefined;
  for (const segment of segments) {
    if (segment.type === SectionType.BIOS) {
      bios = segment;
    }
    if (segment.type === SectionType.PROGRAM) {
      programs.push(parseProgram(segment));
    }
  }

  if (!bios || (bios.flags & 0x04) === 0) {
    invalid('BIOS segment is not executable');
  }
  if (resetVector < bios.loadAddress || resetVector >= bios.loadAddress + bios.size) {
    invalid('resetVector is outside the BIOS segment');
  }

  return {
    header: {
      formatVersion,
      isaVersion,
      abiVersion,
      headerSize,
      flags,
      romSize,
      resetVector,
      tocOffset: tocOffsetLong,
      tocCount,
      tocEntrySize,
      hashAlgorithm,
      signatureOffset: signatureOffsetLong,
      signatureSize: signatureSizeLong,
      hash: headerHash,
      signed,
    },
    segments,
    programs,
    bytes: data.slice(0, romSize),
  };
}

function parseProgram(segment: RomSegment): RomProgram {
  const data = segment.data;
  const size = data.length;
  if (size < PRG3_SIZE) {
    invalid('PROGRAM segment is smaller than PRG3');
  }
  if (!matches(data, 0, PRG3_MAGIC)) {
    invalid('PROGRAM segment does not start with PRG3');
  }
  if (u32(data, 28) !== 0) {
    invalid('PRG3 reserved field is non-zero');
  }

  const codeOffset = u32(data, 4);
  const codeEnd = u32(data, 8);
  const dataOffset = u32(data, 12);
  const dataEnd = u32(data, 16);
  const capabilitiesOffset = u32(data, 20);
  const capabilitiesLength = u32(data, 24);

  if (codeOffset < PRG3_SIZE || codeEnd <= codeOffset || codeEnd > size) {
    invalid('invalid PRG3 code range');
  }

  const hasData = dataOffset !== 0 || dataEnd !== 0;
  if (dataEnd < dataOffset) {
    invalid('PRG3 dataEnd is smaller than dataOffset');
  }
  if (hasData && dataOffset === dataEnd) {
    invalid('PRG3 empty data range must be 0/0');
  }
  if (hasData) {
    if (dataOffset < PRG3_SIZE || dataEnd > size) {
      invalid('PRG3 data range is outside the segment');
    }
  } else if (dataOffset !== 0 || dataEnd !== 0) {
    invalid('PRG3 empty data range must be 0/0');
  }

  if (capabilitiesLength === 0) {
    if (capabilitiesOffset > size) {
      invalid('PRG3 capability offset is outside the segment');
    }
  } else if (capabilitiesOffset < PRG3_SIZE
      || capabilitiesOffset + capabilitiesLength > size) {
    invalid('PRG3 capability range is outside the segment');
  }

  if (hasData && overlaps(codeOffset, codeEnd, dataOffset, dataEnd)) {
    invalid('PRG3 code and data ranges overlap');
  }
  if (capabilitiesLength > 0) {
    const capabilitiesEnd = capabilitiesOffset + capabilitiesLength;
    if (overlaps(codeOffset, codeEnd, capabilitiesOffset, capabilitiesEnd)) {
      invalid('PRG3 code and capability ranges overlap');
    }
    if (hasData && overlaps(dataOffset, dataEnd, capabilitiesOffset, capabilitiesEnd)) {
      invalid('PRG3 data and capability ranges overlap');
    }
  }

  const entryOffset = segment.entryPoint - segment.loadAddress;
  if (entryOffset < codeOffset || entryOffset >= codeEnd) {
    invalid('PROGRAM entryPoint is outside the PRG3 code range');
  }
  if (segment.memSize < dataEnd) {
    invalid('PROGRAM memSize is smaller than dataEnd');
  }

  return {
    segment,
    codeOffset,
    codeEnd,
    dataOffset,
    dataEnd,
    capabilitiesOffset,
    capabilitiesLength,
    capabilities: parseCapabilities(data, capabilitiesOffset, capabilitiesLength),
  };
}

function parseCapabilities(data: Uint8Array, offset: number, length: number): readonly string[] {
  if (length === 0) {
    return [];
  }
  if (length < 2 || offset < 0 || offset + length > data.length) {
    invalid('capability blob is truncated');
  }

  const count = u16(data, offset);
  if (count > MAX_CAPABILITIES) {
    invalid(`capability count exceeds ${MAX_CAPABILITIES}`);
  }

  let cursor = offset + 2;
  const end = offset + length;
  const capabilities: string[] = [];
  for (let i = 0; i < count; i += 1) {
    if (cursor + 2 > end) {
      invalid('capability entry is truncated');
    }
    const entryLength = u16(data, cursor);
    cursor += 2;
    if (entryLength > MAX_CAPABILITY_BYTES) {
      invalid(`capability exceeds ${MAX_CAPABILITY_BYTES} bytes`);
    }
    if (cursor + entryLength > end) {
      invalid('capability entry exceeds its blob');
    }
    const value = decodeUtf8(data, cursor, entryLength);
    if (value.length === 0) {
      invalid('capability name is empty');
    }
    if (value.includes('\0')) {
      invalid('capability name contains NUL');
    }
    if (!isKnownCapability(value)) {
      invalid(`unknown capability: ${value}`);
    }
    capabilities.push(value);
    cursor += entryLength;
  }
  if (cursor !== end) {
    invalid('capability blob has trailing bytes');
  }
  return capabilities;
}

function validateTocEntry(entry: TocEntry): void {
  const load = entry.loadAddress;
  const end = load + entry.memSize;
  if (end > ADDRESS_SPACE_END) {
    invalid('loadAddress + memSize overflows 32 bits');
  }
  const readable = (entry.flags & 0x01) !== 0;
  const writable = (entry.flags & 0x02) !== 0;
  const executable = (entry.flags & 0x04) !== 0;
  const user = (entry.flags & 0x08) !== 0;

  if (writable && executable) {
    invalid(`W^X violation in ${entry.typeName} segment`);
  }

  switch (entry.type) {
    case SectionType.BIOS:
      if (load !== BIOS_BASE
          || end > BIOS_END
          || entry.memSize !== entry.size
          || !readable
          || !executable
          || writable
          || user) {
        invalid('BIOS XIP must be mapped at 0x00f00000, R/X, supervisor-only and memSize == size');
      }
      break;
    case SectionType.BOOT:
    case SectionType.KERNEL:
      if (load < KERNEL_BASE
          || end > ADDRESS_SPACE_END
          || !readable
          || executable === writable
          || user) {
        invalid(`${entry.typeName} must be in kernel space, R/X or R/W and supervisor-only`);
      }
      break;
    case SectionType.PROGRAM:
      if (load < USER_BASE
          || load >= USER_END
          || end > USER_END
          || !user
          || !readable
          || !executable
          || writable) {
        invalid('PROGRAM must be in user space, U=1, R/X and W=0');
      }
      break;
    case SectionType.DATA:
      if (!readable
          || executable
          || user
          || (!withinRom(load, end) && !withinKernel(load, end))) {
        invalid('DATA must be supervisor firmware/kernel data');
      }
      break;
    case SectionType.FONT:
    case SectionType.CONFIG:
      if (!readable
          || executable
          || (!withinRom(load, end) && !withinUser(load, end) && !withinKernel(load, end))) {
        invalid(`${entry.typeName} must be data in ROM, user or kernel space`);
      }
      break;
  }

  if (executable) {
    if (entry.entryPoint < load || entry.entryPoint >= load + entry.size) {
      invalid(`entryPoint is outside the ${entry.typeName} segment`);
    }
  } else if (entry.entryPoint !== 0) {
    invalid(`non-executable ${entry.typeName} has a non-zero entryPoint`);
  }
}

function withinRom(load: number, end: number): boolean {
  return load >= 0 && end <= BIOS_BASE;
}

function withinUser(load: number, end: number): boolean {
  return load >= USER_BASE && end <= USER_END;
}

function withinKernel(load: number, end: number): boolean {
  return load >= KERNEL_BASE && end <= ADDRESS_SPACE_END;
}

function segmentType(code: number): SectionType {
  switch (code) {
    case 1:
      return SectionType.BIOS;
    case 2:
      return SectionType.BOOT;
    case 3:
      return SectionType.KERNEL;
    case 4:
      return SectionType.PROGRAM;
    case 5:
      return SectionType.DATA;
    case 6:
      return SectionType.FONT;
    case 7:
      return SectionType.CONFIG;
    default:
      return invalid(`unknown TOC segment type ${code}`);
  }
}

function rejectIflow16IfPresent(data: Uint8Array): void {
  if (startsWith(data, IFLOW16_MAGIC)) {
    unsupported(
      'iflow-16 .flow is not supported by iflow-32; rebuild as an iflow-32 FLOWROM',
      'IFLOW16',
    );
  }
}

function startsWith(data: Uint8Array, prefix: Uint8Array): boolean {
  return matches(data, 0, prefix);
}

function matches(data: Uint8Array, offset: number, expected: Uint8Array): boolean {
  if (offset < 0 || offset + expected.length > data.length) {
    return false;
  }
  for (let i = 0; i < expected.length; i += 1) {
    if (data[offset + i] !== expected[i]) {
      return false;
    }
  }
  return true;
}

function isZero(data: Uint8Array, offset = 0, length = data.length): boolean {
  for (let i = 0; i < length; i += 1) {
    if (data[offset + i] !== 0) {
      return false;
    }
  }
  return true;
}

function sameBytes(first: Uint8Array, second: Uint8Array): boolean {
  if (first.length !== second.length) {
    return false;
  }
  for (let i = 0; i < first.length; i += 1) {
    if (first[i] !== second[i]) {
      return false;
    }
  }
  return true;
}

function overlaps(aStart: number, aEnd: number, bStart: number, bEnd: number): boolean {
  if (aStart >= aEnd || bStart >= bEnd) {
    return false;
  }
  return aStart < bEnd && bStart < aEnd;
}

function globalHash(data: Uint8Array, romSize: number): Uint8Array {
  const digest = createHash('sha256');
  digest.update(data.subarray(0, HASH_OFFSET));
  digest.update(ZERO_HASH);
  if (romSize > HEADER_SIZE) {
    digest.update(data.subarray(HEADER_SIZE, romSize));
  }
  return digest.digest();
}

function sha256(data: Uint8Array): Uint8Array {
  return createHash('sha256').update(data).digest();
}

function decodeUtf8(data: Uint8Array, offset: number, length: number): string {
  try {
    return new TextDecoder('utf-8', { fatal: true, ignoreBOM: true })
      .decode(data.subarray(offset, offset + length));
  } catch {
    return invalid('capability is not valid UTF-8');
  }
}

function u16(data: Uint8Array, offset: number): number {
  return data[offset] | (data[offset + 1] << 8);
}

function u32(data: Uint8Array, offset: number): number {
  return (data[offset]
    | (data[offset + 1] << 8)
    | (data[offset + 2] << 16)
    | (data[offset + 3] << 24)) >>> 0;
}

function invalid(message: string): never {
  throw new RomValidationError(message, { code: 'INVALID_ROM' });
}

function unsupported(message: string, code: string): never {
  throw new RomValidationError(message, { unsupported: true, code });
}
