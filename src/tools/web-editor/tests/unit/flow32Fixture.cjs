/* tests/unit/flow32Fixture.cjs — builds minimal valid FLOWROM v4 images for tests */

const crypto = require('crypto');

const BIOS_BASE = 0x00f00000;
const BIOS_END = 0x01000000;
const USER_BASE = 0x02000000;
const KERNEL_BASE = 0x80000000;
const HEADER_SIZE = 80;
const TOC_ENTRY_SIZE = 64;
const PRG3_SIZE = 32;
const PAGE_SIZE = 4096;

const R = 1;
const W = 2;
const X = 4;
const U = 8;

function sha256(bytes) {
  return crypto.createHash('sha256').update(Buffer.from(bytes)).digest();
}

function align8(value) {
  return (value + 7) & ~7;
}

function encodeV3(family, operation, form, options) {
  const opts = options || {};
  const opcode = (family << 6) | (operation << 2) | form;
  const rd = opts.rd || 0;
  const rs = opts.rs || 0;
  const base = opts.base || 0;
  const indexed = opts.indexed ? 1 : 0;
  const sizeCode = opts.sizeCode === undefined ? 2 : opts.sizeCode;
  const descriptor = ((rd & 15) << 12) | ((rs & 15) << 8) | ((base & 15) << 4) | (indexed << 3) | ((sizeCode & 3) << 1);
  const out = Buffer.alloc(form === 0 ? 3 : 7);
  out[0] = opcode;
  out.writeUInt16LE(descriptor, 1);
  if (form !== 0) {
    out.writeInt32LE((opts.imm || 0) | 0, 3);
  }
  return out;
}

function programBlob(options) {
  const opts = options || {};
  const code = Buffer.from(opts.code || encodeV3(2, 6, 0));
  const data = opts.data ? Buffer.from(opts.data) : Buffer.alloc(0);
  const capabilities = opts.capabilities || [];
  const capParts = [];
  if (capabilities.length > 0) {
    const header = Buffer.alloc(2);
    header.writeUInt16LE(capabilities.length, 0);
    capParts.push(header);
    for (const name of capabilities) {
      const encoded = Buffer.from(name, 'utf8');
      const length = Buffer.alloc(2);
      length.writeUInt16LE(encoded.length, 0);
      capParts.push(length, encoded);
    }
  }
  const caps = opts.rawCapabilities ? Buffer.from(opts.rawCapabilities) : Buffer.concat(capParts);
  const codeOffset = PRG3_SIZE;
  const dataOffset = data.length > 0 ? codeOffset + code.length : 0;
  const dataEnd = data.length > 0 ? dataOffset + data.length : 0;
  const capsOffset = codeOffset + code.length + data.length;
  const capLength = caps.length;
  const total = capsOffset + capLength;
  const out = Buffer.alloc(total);
  out.write('PRG3', 0, 'ascii');
  out.writeUInt32LE(codeOffset, 4);
  out.writeUInt32LE(codeOffset + code.length, 8);
  out.writeUInt32LE(opts.dataOffset === undefined ? dataOffset : opts.dataOffset, 12);
  out.writeUInt32LE(opts.dataEnd === undefined ? dataEnd : opts.dataEnd, 16);
  out.writeUInt32LE(opts.capsOffset === undefined ? capsOffset : opts.capsOffset, 20);
  out.writeUInt32LE(opts.capLength === undefined ? capLength : opts.capLength, 24);
  out.writeUInt32LE(opts.reserved || 0, 28);
  code.copy(out, codeOffset);
  data.copy(out, dataOffset);
  caps.copy(out, capsOffset);
  return { data: out, codeOffset };
}

function buildFlow32(over) {
  const options = Object.assign(
    {
      formatVersion: 4,
      isaVersion: 32,
      abiVersion: 3,
      headerSize: HEADER_SIZE,
      flags: 0,
      tocEntrySize: TOC_ENTRY_SIZE,
      hashAlgorithm: 1,
      signatureOffset: 0,
      signatureSize: 0,
      resetVector: BIOS_BASE,
      biosCode: encodeV3(2, 6, 0),
      bootCode: encodeV3(2, 6, 0),
      kernelCode: encodeV3(2, 6, 0),
      programs: [
        {
          loadAddress: USER_BASE,
          code: encodeV3(2, 6, 0),
          capabilities: ['iflow.message.id'],
        },
      ],
      extraSegments: [],
      tocOffset: HEADER_SIZE,
      tocCount: null,
    },
    over || {}
  );

  const segments = [];
  if (options.includeBios !== false) {
    segments.push({
      type: 1,
      flags: options.biosFlags === undefined ? R | X : options.biosFlags,
      loadAddress: options.biosAddress === undefined ? BIOS_BASE : options.biosAddress,
      entryPoint: options.biosEntryPoint === undefined ? options.biosAddress || BIOS_BASE : options.biosEntryPoint,
      data: Buffer.from(options.biosCode),
    });
  }
  if (options.includeBoot !== false) {
    segments.push({
      type: 2,
      flags: options.bootFlags === undefined ? R | X : options.bootFlags,
      loadAddress: options.bootAddress === undefined ? KERNEL_BASE : options.bootAddress,
      entryPoint: options.bootEntryPoint === undefined ? options.bootAddress || KERNEL_BASE : options.bootEntryPoint,
      data: Buffer.from(options.bootCode),
    });
  }
  if (options.includeKernel !== false) {
    segments.push({
      type: 3,
      flags: options.kernelFlags === undefined ? R | X : options.kernelFlags,
      loadAddress: options.kernelAddress === undefined ? KERNEL_BASE + PAGE_SIZE : options.kernelAddress,
      entryPoint:
        options.kernelEntryPoint === undefined ? options.kernelAddress || KERNEL_BASE + PAGE_SIZE : options.kernelEntryPoint,
      data: Buffer.from(options.kernelCode),
    });
  }
  for (let i = 0; i < options.programs.length; i++) {
    const program = options.programs[i];
    const loadAddress = program.loadAddress === undefined ? USER_BASE + i * 0x10000 : program.loadAddress;
    const blob = programBlob(program);
    segments.push({
      type: 4,
      flags: program.flags === undefined ? R | X | U : program.flags,
      loadAddress,
      entryPoint:
        program.entryPoint === undefined ? loadAddress + blob.codeOffset + (program.entryPointOffset || 0) : program.entryPoint,
      data: blob.data,
      memSize: program.memSize,
    });
  }
  for (const extra of options.extraSegments) {
    segments.push({
      type: extra.type,
      flags: extra.flags === undefined ? R : extra.flags,
      loadAddress: extra.loadAddress,
      entryPoint: extra.entryPoint === undefined ? 0 : extra.entryPoint,
      data: Buffer.from(extra.data || [0]),
      memSize: extra.memSize,
      size: extra.size,
      offset: extra.offset,
      hash: extra.hash,
    });
  }

  const tocCount = options.tocCount === null ? segments.length : options.tocCount;
  const tocOffset = options.tocOffset;
  let cursor = align8(Math.max(HEADER_SIZE + tocCount * TOC_ENTRY_SIZE, tocOffset + tocCount * TOC_ENTRY_SIZE));
  const computed = segments.map(segment => {
    const fileOffset = segment.offset === undefined ? cursor : segment.offset;
    if (segment.offset === undefined) {
      cursor = align8(fileOffset + segment.data.length);
    }
    const size = segment.size === undefined ? segment.data.length : segment.size;
    const memSize = segment.memSize === undefined ? size : segment.memSize;
    return {
      ...segment,
      fileOffset,
      size,
      memSize,
      hash: segment.hash || sha256(segment.data),
    };
  });
  const declaredRomSize = options.romSize === undefined ? cursor : options.romSize;
  const out = Buffer.alloc(declaredRomSize);
  out[0] = 0x46;
  out[1] = 0x4c;
  out[2] = 0x4f;
  out[3] = 0x57;
  out[4] = 0x52;
  out[5] = 0x4f;
  out[6] = 0x4d;
  out[7] = 0x00;
  out.writeUInt16LE(options.formatVersion, 8);
  out.writeUInt16LE(options.isaVersion, 10);
  out.writeUInt16LE(options.abiVersion, 12);
  out.writeUInt16LE(options.headerSize, 14);
  out.writeUInt32LE(options.flags, 16);
  out.writeUInt32LE(declaredRomSize, 20);
  out.writeUInt32LE(options.resetVector, 24);
  out.writeUInt32LE(tocOffset, 28);
  out.writeUInt16LE(tocCount, 32);
  out.writeUInt16LE(options.tocEntrySize, 34);
  out.writeUInt32LE(options.hashAlgorithm, 36);
  out.writeUInt32LE(options.signatureOffset, 40);
  out.writeUInt32LE(options.signatureSize, 44);
  computed.forEach((segment, index) => {
    if (index >= tocCount) {
      return;
    }
    const base = tocOffset + index * TOC_ENTRY_SIZE;
    out[base] = segment.type;
    out[base + 1] = segment.flags;
    out.writeUInt16LE(0, base + 2);
    out.writeUInt32LE(segment.fileOffset, base + 4);
    out.writeUInt32LE(segment.size, base + 8);
    out.writeUInt32LE(segment.loadAddress, base + 12);
    out.writeUInt32LE(segment.entryPoint, base + 16);
    out.writeUInt32LE(segment.memSize, base + 20);
    segment.hash.copy(out, base + 24);
    if (segment.data.length > 0 && segment.fileOffset + segment.data.length <= out.length) {
      segment.data.copy(out, segment.fileOffset, 0, Math.min(segment.data.length, out.length - segment.fileOffset));
    }
  });
  return sealFlow32(out);
}

function sealFlow32(input) {
  const out = Buffer.from(input);
  const romSize = out.readUInt32LE(20);
  out.fill(0, 48, 80);
  const digest = sha256(out.subarray(0, romSize));
  digest.copy(out, 48);
  return out;
}

function corruptSegmentHash(buffer, index, zero) {
  const tocOffset = buffer.readUInt32LE(28);
  const base = tocOffset + index * TOC_ENTRY_SIZE;
  if (zero) {
    buffer.fill(0, base + 24, base + 56);
  } else {
    buffer[base + 24] ^= 0xff;
  }
  return sealFlow32(buffer);
}

module.exports = {
  BIOS_BASE,
  BIOS_END,
  USER_BASE,
  KERNEL_BASE,
  HEADER_SIZE,
  TOC_ENTRY_SIZE,
  R,
  W,
  X,
  U,
  encodeV3,
  programBlob,
  buildFlow32,
  sealFlow32,
  corruptSegmentHash,
  sha256,
};
