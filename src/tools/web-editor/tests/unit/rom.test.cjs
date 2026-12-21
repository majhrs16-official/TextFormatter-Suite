#!/usr/bin/env node
/* tests/unit/rom.test.cjs — unit tests for Suite.rom */

const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const { JSDOM } = require('jsdom');

const dir = path.join(__dirname, '..', '..');
const dom = new JSDOM('<!DOCTYPE html><html><body></body></html>', {
  runScripts: 'outside-only',
  url: 'https://localhost/',
});
const { window } = dom;
window.TextDecoder = globalThis.TextDecoder;
window.eval(fs.readFileSync(path.join(dir, 'js', 'rom.js'), 'utf8'));
const Flow32 = require('./flow32Fixture.cjs');
const Rom = window.Suite.rom;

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

function hashOf(bytes) {
  return crypto.createHash('sha256').update(Buffer.from(bytes)).digest();
}

function buildFlow(over) {
  const options = Object.assign(
    {
      format: 2,
      isa: 2,
      abi: 2,
      firmware: 1,
      layout: 0x524f4d32,
      entryPoint: 0,
      code: [0x00, 0x00],
      programVaddr: 0,
      constants: [],
      capabilities: [],
      rawCapabilities: null,
      debug: '',
      tocCount: null,
    },
    over || {}
  );

  const code = Buffer.from(options.code);
  const segments = [
    { type: 4, flags: 1 | 4 | 8, vaddr: options.programVaddr, data: code, memSize: code.length },
  ];

  if (options.constants.length > 0) {
    const data = Buffer.alloc(options.constants.length * 2);
    options.constants.forEach((value, index) => data.writeUInt16LE(value, index * 2));
    segments.push({ type: 5, flags: 1, vaddr: 0x2000, data, memSize: data.length });
  }

  let capabilityData = Buffer.alloc(0);
  if (options.rawCapabilities !== null) {
    capabilityData = Buffer.from(options.rawCapabilities);
  } else {
    const parts = [];
    for (const cap of options.capabilities) {
      parts.push(Buffer.from(cap, 'utf8'), Buffer.from([0]));
    }
    capabilityData = parts.length > 0 ? Buffer.concat(parts) : Buffer.alloc(0);
  }
  if (capabilityData.length > 0) {
    segments.push({ type: 6, flags: 0, vaddr: 0, data: capabilityData, memSize: 0 });
  }

  const debug = Buffer.from(options.debug, 'utf8');
  if (debug.length > 0) {
    segments.push({ type: 7, flags: 0, vaddr: 0, data: debug, memSize: 0 });
  }

  const tocCount = options.tocCount === null ? segments.length : options.tocCount;
  const tocOffset = 32;
  let cursor = tocOffset + tocCount * 16;
  for (const segment of segments) {
    segment.fileOffset = cursor;
    cursor += segment.data.length;
  }
  const payloadSize = cursor;
  const out = Buffer.alloc(payloadSize);

  out.writeUInt32BE(0x464c4f57, 0);
  out[4] = options.format;
  out[5] = options.isa;
  out[6] = options.abi;
  out[7] = options.firmware;
  out.writeUInt16LE(options.entryPoint, 8);
  out.writeUInt16LE(tocOffset, 10);
  out.writeUInt16LE(tocCount, 12);
  out.writeUInt16LE(0, 14);
  out.writeUInt32BE(options.layout, 16);
  out.writeUInt32LE(payloadSize, 20);
  out.writeUInt32LE(0, 24);
  out.writeUInt32LE(0, 28);

  for (let i = 0; i < tocCount; i++) {
    const segment = segments[i];
    if (!segment) {
      continue;
    }
    const base = tocOffset + i * 16;
    out[base] = segment.type;
    out[base + 1] = segment.flags;
    out.writeUInt16LE(segment.vaddr, base + 2);
    out.writeUInt32LE(segment.fileOffset, base + 4);
    out.writeUInt16LE(segment.data.length, base + 8);
    out.writeUInt16LE(segment.memSize, base + 10);
    out.writeUInt32LE(0, base + 12);
  }
  for (const segment of segments) {
    segment.data.copy(out, segment.fileOffset);
  }
  return Buffer.concat([out, hashOf(out)]);
}

function validWasm(extraSection) {
  const header = Buffer.from([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00]);
  if (!extraSection) {
    return header;
  }
  return Buffer.concat([header, Buffer.from(extraSection)]);
}

console.log('\n=== Suite.rom Unit Tests ===\n');

console.log('--- SHA-256 y base64 ---');
assertEq(
  Rom.sha256Hex(new Uint8Array(0)),
  'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855',
  'sha256 vacío'
);
assertEq(
  Rom.sha256Hex(new TextEncoder().encode('abc')),
  'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad',
  'sha256 de abc'
);
const bytes = new Uint8Array([0, 1, 2, 250, 251, 252, 253, 254, 255]);
assertEq(Rom.fromBase64(Rom.toBase64(bytes)), bytes, 'base64 round-trip');
assertEq(Rom.toBase64(new Uint8Array([0])), 'AA==', 'base64 de un byte');
assertEq(Rom.fromBase64('AA==').length, 1, 'base64 con padding');
let threw = false;
try {
  Rom.fromBase64('***');
} catch (error) {
  threw = error.name === 'RomError';
}
assert(threw, 'base64 inválido se rechaza');

console.log('\n--- sidecar ---');
const sidecarHash = 'a'.repeat(64);
assertEq(Rom.sidecarHash(sidecarHash + '  policy.wasm\n'), sidecarHash, 'lee el hash del sidecar');
assertEq(Rom.sidecarHash('texto sin hash'), null, 'sin hash devuelve null');
assertEq(
  Rom.formatSidecar(sidecarHash, 'policy.wasm'),
  sidecarHash + '  policy.wasm\n',
  'formatea el sidecar como sha256sum'
);
assertEq(
  Rom.sidecarPathFor('config/iflow-wasm/policy.wasm'),
  'config/iflow-wasm/policy.sha256',
  'deriva la ruta del sidecar'
);

console.log('\n--- .flow válido ---');
const flow = buildFlow({ capabilities: ['log'], debug: 'main', constants: [0x1234] });
const flowResult = Rom.validateFlow(flow);
assert(flowResult.ok, 'acepta un .flow v2 válido — ' + flowResult.error);
assertEq(flowResult.meta.formatVersion, 2, 'lee formatVersion');
assertEq(flowResult.meta.isaVersion, 2, 'lee isaVersion');
assertEq(flowResult.meta.abiVersion, 2, 'lee abiVersion');
assertEq(flowResult.meta.codeLength, 2, 'lee codeLength');
assertEq(flowResult.meta.constantsLength, 1, 'lee constantsLength');
assertEq(flowResult.meta.capabilitiesCount, 1, 'lee capabilitiesCount');
assertEq(flowResult.meta.segmentCount, 4, 'lee el número de segmentos');
assertEq(flowResult.meta.hash, Rom.sha256Hex(flow.subarray(0, flow.length - 32)), 'expone el hash');
const entry = Rom.entryFromBytes('config/iflow-16/policy.flow', flow);
assert(entry.valid, 'entryFromBytes acepta el .flow');
assertEq(entry.kind, 'flow', 'detecta el tipo flow');
assert(entry.canonical, 'marca la ruta canónica');
assertEq(Rom.fromBase64(entry.data).length, flow.length, 'conserva los bytes');

console.log('\n--- .flow inválido ---');
const badMagic = Buffer.from(flow);
badMagic.writeUInt32BE(0x11111111, 0);
assert(!Rom.validateFlow(badMagic).ok, 'rechaza magic inválido');
assert(/magic/.test(Rom.validateFlow(badMagic).error), 'explica el magic');
assert(!Rom.validateFlow(buildFlow({ format: 1 })).ok, 'rechaza formato 1');
assert(!Rom.validateFlow(buildFlow({ isa: 3 })).ok, 'rechaza ISA futura');
assert(!Rom.validateFlow(buildFlow({ abi: 1 })).ok, 'rechaza ABI distinta');
assert(!Rom.validateFlow(buildFlow({ firmware: 2 })).ok, 'rechaza firmware futuro');
assert(!Rom.validateFlow(buildFlow({ entryPoint: 2 })).ok, 'rechaza entryPoint fuera del código');
assert(!Rom.validateFlow(buildFlow({ code: [] })).ok, 'rechaza código vacío');
assert(!Rom.validateFlow(buildFlow({ programVaddr: 0x2000 })).ok, 'rechaza programa en la página de constantes');
assert(
  /región de código/.test(Rom.validateFlow(buildFlow({ programVaddr: 0x2000 })).error),
  'explica la región del programa'
);
assert(!Rom.validateFlow(Buffer.from([0, 1, 2])).ok, 'rechaza datos cortos');

const badHash = Buffer.from(flow);
badHash[badHash.length - 1] ^= 0xff;
assert(!Rom.validateFlow(badHash).ok, 'rechaza hash que no coincide');
assert(/SHA-256/.test(Rom.validateFlow(badHash).error), 'explica el hash');

const extra = Buffer.concat([flow, Buffer.from([0])]);
assert(!Rom.validateFlow(extra).ok, 'rechaza bytes extra');
assert(/bytes extra/.test(Rom.validateFlow(extra).error), 'explica los bytes extra');

const truncated = flow.subarray(0, flow.length - 1);
assert(!Rom.validateFlow(truncated).ok, 'rechaza trailer truncado');

const oldLayout = buildFlow({ layout: 0 });
assert(!Rom.validateFlow(oldLayout).ok, 'rechaza el layout anterior de 20 B');
assert(/layout/.test(Rom.validateFlow(oldLayout).error), 'explica el layout no soportado');

const unterminated = buildFlow({ rawCapabilities: Buffer.from('log') });
assert(!Rom.validateFlow(unterminated).ok, 'rechaza capacidad sin NUL');
assert(/terminador NUL/.test(Rom.validateFlow(unterminated).error), 'explica la capacidad sin NUL');

console.log('\n--- .flow v4 / FLOWROM ---');
const flow32 = Flow32.buildFlow32();
const flow32Result = Rom.validateFlow32(flow32);
assert(flow32Result.ok, 'acepta un FLOWROM v4 válido — ' + flow32Result.error);
assertEq(flow32Result.meta.formatVersion, 4, 'lee formatVersion v4');
assertEq(flow32Result.meta.isaVersion, 32, 'lee isaVersion 32');
assertEq(flow32Result.meta.abiVersion, 3, 'lee abiVersion 3');
assertEq(flow32Result.meta.tocCount, 4, 'cuenta el TOC v4');
assertEq(flow32Result.meta.programCount, 1, 'cuenta programas v4');
assertEq(flow32Result.meta.programs[0].capabilities, ['iflow.message.id'], 'lee capacidades del PRG3');
assertEq(flow32Result.meta.resetVector, Flow32.BIOS_BASE, 'lee resetVector');
assertEq(flow32Result.meta.biosBytes, 3, 'lee el tamaño del BIOS');
assert(Rom.validate('flow32', flow32).ok, 'validate despacha flow32');
const flow32Entry = Rom.entryFromBytes('config/iflow-32/policy.flow', flow32);
assert(flow32Entry.valid, 'entryFromBytes acepta FLOWROM en iflow-32');
assertEq(flow32Entry.kind, 'flow32', 'detecta el tipo flow32');
assert(flow32Entry.canonical, 'marca config/iflow-32/policy.flow como canónica');
const multi = Flow32.buildFlow32({
  programs: [
    { loadAddress: Flow32.USER_BASE, code: Flow32.encodeV3(2, 6, 0) },
    { loadAddress: Flow32.USER_BASE + 0x10000, code: Flow32.encodeV3(2, 6, 0) },
  ],
});
const multiResult = Rom.validateFlow32(multi);
assert(multiResult.ok, 'acepta varios programas — ' + multiResult.error);
assertEq(multiResult.meta.programCount, 2, 'cuenta ambos programas');

const retiredV3 = Buffer.from(flow32);
retiredV3.writeUInt16LE(3, 8);
assert(!Rom.validateFlow32(retiredV3).ok, 'rechaza formatVersion 3 retirado');
assert(/retirado/.test(Rom.validateFlow32(retiredV3).error), 'explica que v3 está retirado');
assert(!Rom.validateFlow32(flow).ok, 'rechaza un .flow v2 como FLOWROM');
assert(/iflow-16/.test(Rom.validateFlow32(flow).error), 'explica la incompatibilidad 16/32');

const badIsa = Buffer.from(flow32);
badIsa.writeUInt16LE(31, 10);
assert(!Rom.validateFlow32(badIsa).ok, 'rechaza ISA distinta de 32');
const badHeaderSize = Buffer.from(flow32);
badHeaderSize.writeUInt16LE(64, 14);
assert(!Rom.validateFlow32(badHeaderSize).ok, 'rechaza headerSize distinto de 80');
const badFlags = Buffer.from(flow32);
badFlags.writeUInt32LE(2, 16);
assert(!Rom.validateFlow32(badFlags).ok, 'rechaza flags reservados de cabecera');
const badGlobalHash = Buffer.from(flow32);
badGlobalHash[48] ^= 0xff;
assert(!Rom.validateFlow32(badGlobalHash).ok, 'rechaza hash global alterado');
assert(/SHA-256/.test(Rom.validateFlow32(badGlobalHash).error), 'explica el hash global');

assert(!Rom.validateFlow32(Flow32.buildFlow32({ includeBios: false })).ok, 'exige BIOS');
assert(!Rom.validateFlow32(Flow32.buildFlow32({ includeBoot: false })).ok, 'exige BOOT');
assert(!Rom.validateFlow32(Flow32.buildFlow32({ includeKernel: false })).ok, 'exige KERNEL');

const badBiosAddr = Flow32.buildFlow32({ biosAddress: Flow32.BIOS_BASE + 0x1000 });
assert(!Rom.validateFlow32(badBiosAddr).ok, 'rechaza BIOS fuera de la ventana XIP');
assert(/BIOS XIP/.test(Rom.validateFlow32(badBiosAddr).error), 'explica la ventana BIOS');
const badBiosMem = Buffer.from(flow32);
{
  const toc = badBiosMem.readUInt32LE(28);
  const memSize = badBiosMem.readUInt32LE(toc + 20);
  badBiosMem.writeUInt32LE(memSize + 4, toc + 20);
}
assert(!Rom.validateFlow32(Flow32.sealFlow32(badBiosMem)).ok, 'rechaza BIOS con memSize != size');
const badOx = Flow32.buildFlow32({ biosFlags: Flow32.R | Flow32.X | Flow32.W });
assert(!Rom.validateFlow32(badOx).ok, 'rechaza BIOS W/X');
assert(/W\^X/.test(Rom.validateFlow32(badOx).error), 'explica W^X');
const badReset = Flow32.buildFlow32({ resetVector: Flow32.BIOS_END });
assert(!Rom.validateFlow32(badReset).ok, 'rechaza resetVector fuera del BIOS');

assert(!Rom.validateFlow32(Flow32.corruptSegmentHash(Buffer.from(flow32), 0)).ok, 'rechaza hash de segmento BIOS');
const badProgramHash = Flow32.corruptSegmentHash(Buffer.from(flow32), 3);
assert(!Rom.validateFlow32(badProgramHash).ok, 'rechaza hash de segmento PROGRAM');
assert(/hash de segmento/.test(Rom.validateFlow32(badProgramHash).error), 'explica el hash de segmento');
const badEntry = Flow32.buildFlow32({ programs: [{ loadAddress: Flow32.USER_BASE, entryPoint: Flow32.USER_BASE }] });
assert(!Rom.validateFlow32(badEntry).ok, 'rechaza entryPoint fuera del código PRG3');
const badCaps = Flow32.buildFlow32({ programs: [{ loadAddress: Flow32.USER_BASE, capabilities: ['desconocida'] }] });
assert(!Rom.validateFlow32(badCaps).ok, 'rechaza capacidad desconocida');
assert(/capacidad desconocida/.test(Rom.validateFlow32(badCaps).error), 'explica la capacidad desconocida');
const badUtf8 = Flow32.buildFlow32({
  programs: [{ loadAddress: Flow32.USER_BASE, rawCapabilities: Buffer.from([1, 0, 2, 0, 0xff, 0xfe]) }],
});
assert(!Rom.validateFlow32(badUtf8).ok, 'rechaza capacidad UTF-8 inválida');
const emptyDataRange = 32 + Flow32.encodeV3(2, 6, 0).length;
const badEmptyData = Flow32.buildFlow32({
  programs: [{ loadAddress: Flow32.USER_BASE, dataOffset: emptyDataRange, dataEnd: emptyDataRange }],
});
assert(!Rom.validateFlow32(badEmptyData).ok, 'rechaza rango de datos PRG3 vacío no 0/0');
assert(/vacío debe ser 0\/0/.test(Rom.validateFlow32(badEmptyData).error), 'explica rango de datos vacío');

console.log('\n--- .wasm ---');
const wasm = validWasm();
const wasmResult = Rom.validateWasm(wasm);
assert(wasmResult.ok, 'acepta un .wasm mínimo — ' + wasmResult.error);
assertEq(wasmResult.meta.version, 1, 'lee la versión wasm');
assertEq(wasmResult.meta.sections, 0, 'cuenta secciones');
assertEq(wasmResult.meta.hash, Rom.sha256Hex(wasm), 'calcula el hash wasm');

const wasmSection = validWasm([0x01, 0x01, 0x00]);
assert(Rom.validateWasm(wasmSection).ok, 'acepta una sección con longitud válida');
assertEq(Rom.validateWasm(wasmSection).meta.sections, 1, 'cuenta una sección');

const wasmBadMagic = Buffer.from(wasm);
wasmBadMagic[0] = 0xff;
assert(!Rom.validateWasm(wasmBadMagic).ok, 'rechaza magic wasm inválido');
assert(!Rom.validateWasm(Buffer.from([0x00, 0x61, 0x73, 0x6d, 0x02, 0x00, 0x00, 0x00])).ok, 'rechaza versión 2');
assert(!Rom.validateWasm(validWasm([0x01, 0x05, 0x00])).ok, 'rechaza sección truncada');
assert(!Rom.validateWasm(Buffer.from([0, 1])).ok, 'rechaza datos cortos');

const wasmEntry = Rom.entryFromBytes('config/iflow-wasm/policy.wasm', wasm);
assert(wasmEntry.valid, 'entryFromBytes acepta el wasm sin sidecar');
assertEq(wasmEntry.sha256, Rom.sha256Hex(wasm), 'calcula sha256 de la entrada');
assertEq(wasmEntry.sidecarPath, 'config/iflow-wasm/policy.sha256', 'asigna el sidecar canónico');

const withSidecar = Rom.entryFromBytes('config/iflow-wasm/policy.wasm', wasm, {
  sidecarText: Rom.formatSidecar(wasmEntry.sha256, 'policy.wasm'),
});
assert(withSidecar.valid, 'acepta un sidecar que coincide');

const wrongSidecar = Rom.entryFromBytes('config/iflow-wasm/policy.wasm', wasm, {
  sidecarText: '0'.repeat(64) + '  policy.wasm\n',
});
assert(!wrongSidecar.valid, 'rechaza un sidecar que no coincide');
assert(/no coincide/.test(wrongSidecar.error), 'explica el sidecar');

const missingSidecar = Rom.entryFromBytes('config/iflow-wasm/policy.wasm', wasm, { requireSidecar: true });
assert(!missingSidecar.valid, 'exige sidecar al importar');
assert(/falta el sidecar/.test(missingSidecar.error), 'explica el sidecar ausente');

console.log('\n--- rutas y clones ---');
assert(Rom.isRomPath('config/iflow-16/policy.flow'), 'reconoce un .flow canónico');
assert(Rom.isRomPath('config/iflow-16/policy-copy.flow'), 'reconoce un .flow clonado');
assert(Rom.isRomPath('config/iflow-32/policy.flow'), 'reconoce un FLOWROM canónico');
assert(Rom.isRomPath('config/iflow-32/policy-copy.flow'), 'reconoce un FLOWROM clonado');
assert(Rom.isRomPath('config/iflow-wasm/policy.wasm'), 'reconoce un .wasm canónico');
assert(!Rom.isRomPath('config/iflow-16/readme.txt'), 'ignora un archivo que no es ROM');
assert(!Rom.isRomPath('config/other/policy.flow'), 'ignora un .flow fuera de iflow-16');
assert(Rom.isSidecarPath('config/iflow-wasm/policy.sha256'), 'reconoce un sidecar');
assertEq(Rom.kindOfPath('a.flow'), 'flow', 'kindOfPath flow');
assertEq(Rom.kindOfPath('config/iflow-32/policy.flow'), 'flow32', 'kindOfPath flow32');
assertEq(Rom.kindOfBytes(flow32, 'policy.flow'), 'flow32', 'kindOfBytes detecta FLOWROM');
assertEq(Rom.kindOfBytes(flow, 'policy.flow'), 'flow', 'kindOfBytes detecta .flow v2');
assertEq(Rom.kindOfBytes(flow32, 'policy.bin'), null, 'kindOfBytes no acepta extensión desconocida');
assertEq(Rom.canonicalPath('flow32'), 'config/iflow-32/policy.flow', 'ruta canónica flow32');
assertEq(Rom.kindOfPath('a.wasm'), 'wasm', 'kindOfPath wasm');
assertEq(Rom.kindOfPath('a.txt'), null, 'kindOfPath desconocido');
assertEq(
  Rom.clonePath('config/iflow-16/policy.flow', new Set()),
  'config/iflow-16/policy-copy.flow',
  'sugiere un nombre de clon'
);
assertEq(
  Rom.clonePath('config/iflow-16/policy.flow', new Set(['config/iflow-16/policy-copy.flow'])),
  'config/iflow-16/policy-copy-2.flow',
  'evita colisiones de clon'
);

console.log('\n' + passed + ' passed, ' + failed + ' failed\n');
if (failed > 0) {
  process.exitCode = 1;
}
