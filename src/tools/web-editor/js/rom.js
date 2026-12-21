/* rom.js — gestión de las ROM de iFlow (`policy.flow` y `policy.wasm`).
 *
 * El editor valida el contenedor antes de aceptar un archivo, calcula el
 * SHA-256 del `.wasm` y mantiene el sidecar que exige `WasmPolicyRouter`. Todo
 * es síncrono y sin dependencias para que la exportación pueda abortar antes de
 * escribir bytes inválidos.
 *
 * Formato `.flow` v2 (ProgramImageParser, `iflow-16`): cabecera little-endian de
 * 32 bytes con layout ROM2, TOC de 16 bytes por entrada, segmentos tipados
 * (BIOS, PROGRAM, CONSTANTS y metadatos), payload copiado a memoria y un
 * trailer SHA-256 de 32 bytes sobre todo lo anterior. `FLOW` y `ROM2` son
 * firmas de bytes ASCII, no enteros multibyte.
 *
 * Formato `.flow` v4 / `FLOWROM` (`iflow-32`, ADR-047): cabecera little-endian
 * de 80 bytes, TOC de 64 bytes por entrada, hasta 15 MiB de ROM de programas y
 * BIOS XIP separado; el parser Java/TS y esta validación comparten las mismas
 * reglas y rechazan v3 sin lector dual.
 *
 * Formato `.wasm`: magic `\0asm`, versión 1 little-endian y secciones con
 * longitud varuint32. El editor no valida la semántica del módulo; solo la
 * cabecera y que las longitudes no se salgan del archivo. */
(function (global) {
  'use strict';

  const PATHS = Object.freeze({
    vm: 'config/iflow-16/policy.flow',
    vm32: 'config/iflow-32/policy.flow',
    wasm: 'config/iflow-wasm/policy.wasm',
    sidecar: 'config/iflow-wasm/policy.sha256',
  });

  const FLOW = Object.freeze({
    MAGIC: 'FLOW',
    LAYOUT_MAGIC: 'ROM2',
    HEADER_SIZE: 32,
    TOC_ENTRY_SIZE: 16,
    MAX_TOC_ENTRIES: 16,
    FORMAT_VERSION: 2,
    ISA_VERSION: 2,
    ABI_VERSION: 2,
    FIRMWARE_VERSION: 1,
    PAGE_SIZE: 0x1000,
    IMAGE_END: 0x3000,
    CONSTANTS_BASE: 0x2000,
    CONSTANTS_MAX_SIZE: 4096,
    HASH_SIZE: 32,
    FLAG_READ: 1,
    FLAG_WRITE: 2,
    FLAG_EXECUTE: 4,
    FLAG_USER: 8,
    SEGMENT_BIOS: 1,
    SEGMENT_BOOTLOADER: 2,
    SEGMENT_KERNEL: 3,
    SEGMENT_PROGRAM: 4,
    SEGMENT_CONSTANTS: 5,
    SEGMENT_CAPABILITIES: 6,
    SEGMENT_DEBUG: 7,
  });

  const FLOW32 = Object.freeze({
    MAGIC: [0x46, 0x4c, 0x4f, 0x57, 0x52, 0x4f, 0x4d, 0x00],
    HEADER_SIZE: 80,
    TOC_ENTRY_SIZE: 64,
    FORMAT_VERSION: 4,
    ISA_VERSION: 32,
    ABI_VERSION: 3,
    HASH_SIZE: 32,
    HASH_OFFSET: 48,
    HASH_ALGORITHM_SHA256: 1,
    BIOS_BASE: 0x00f00000,
    BIOS_END: 0x01000000,
    BIOS_WINDOW_SIZE: 0x00100000,
    MAX_ROM_SIZE: 0x00f00000,
    MAX_TOC_ENTRIES: 0xffff,
    MAX_PROGRAMS: 0xffff - 3,
    MAX_CAPABILITIES: 256,
    MAX_CAPABILITY_BYTES: 128,
    PAGE_SIZE: 4096,
    PRG3_SIZE: 32,
    ADDRESS_SPACE_END: 0x100000000,
    USER_BASE: 0x02000000,
    USER_END: 0x80000000,
    KERNEL_BASE: 0x80000000,
    SECTION_BIOS: 1,
    SECTION_BOOT: 2,
    SECTION_KERNEL: 3,
    SECTION_PROGRAM: 4,
    SECTION_DATA: 5,
    SECTION_FONT: 6,
    SECTION_CONFIG: 7,
    FLAG_READ: 1,
    FLAG_WRITE: 2,
    FLAG_EXECUTE: 4,
    FLAG_USER: 8,
  });

  const BASELINE_CAPABILITIES = Object.freeze([
    'iflow.property.read',
    'iflow.property.write',
    'iflow.permission.check',
    'iflow.route.decision',
    'iflow.transform.apply',
    'iflow.message.id',
    'sync.surface',
    'sync.invoke',
  ]);

  const WASM = Object.freeze({
    MAGIC: [0x00, 0x61, 0x73, 0x6d],
    VERSION: 1,
    HEADER_SIZE: 8,
  });

  const SHA256_RE = /[a-fA-F0-9]{64}/;
  const B64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  const B64_INDEX = (() => {
    const index = new Int16Array(128).fill(-1);
    for (let i = 0; i < B64.length; i++) {
      index[B64.charCodeAt(i)] = i;
    }
    return index;
  })();

  class RomError extends Error {
    constructor(message) {
      super(message);
      this.name = 'RomError';
    }
  }

  function fail(message) {
    throw new RomError(message);
  }

  /* ── SHA-256 (síncrono, sin WebCrypto) ─────────────────────── */

  const K = new Uint32Array([
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5, 0xd807aa98,
    0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174, 0xe49b69c1, 0xefbe4786,
    0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da, 0x983e5152, 0xa831c66d, 0xb00327c8,
    0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
    0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85, 0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819,
    0xd6990624, 0xf40e3585, 0x106aa070, 0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a,
    0x5b9cca4f, 0x682e6ff3, 0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7,
    0xc67178f2,
  ]);

  function rotr(value, bits) {
    return (value >>> bits) | (value << (32 - bits));
  }

  function sha256(bytes) {
    const data = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
    const length = data.length;
    const paddedLength = (((length + 9 + 63) >> 6) << 6) >>> 0;
    const padded = new Uint8Array(paddedLength);
    padded.set(data);
    padded[length] = 0x80;
    const view = new DataView(padded.buffer);
    const bitLengthHi = Math.floor(length / 0x20000000) >>> 0;
    const bitLengthLo = (length << 3) >>> 0;
    view.setUint32(paddedLength - 8, bitLengthHi);
    view.setUint32(paddedLength - 4, bitLengthLo);

    const hash = new Uint32Array([
      0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
    ]);
    const w = new Uint32Array(64);

    for (let offset = 0; offset < paddedLength; offset += 64) {
      for (let i = 0; i < 16; i++) {
        w[i] = view.getUint32(offset + i * 4);
      }
      for (let i = 16; i < 64; i++) {
        const s0 = rotr(w[i - 15], 7) ^ rotr(w[i - 15], 18) ^ (w[i - 15] >>> 3);
        const s1 = rotr(w[i - 2], 17) ^ rotr(w[i - 2], 19) ^ (w[i - 2] >>> 10);
        w[i] = (w[i - 16] + s0 + w[i - 7] + s1) >>> 0;
      }

      let a = hash[0];
      let b = hash[1];
      let c = hash[2];
      let d = hash[3];
      let e = hash[4];
      let f = hash[5];
      let g = hash[6];
      let h = hash[7];

      for (let i = 0; i < 64; i++) {
        const s1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
        const ch = (e & f) ^ (~e & g);
        const t1 = (h + s1 + ch + K[i] + w[i]) >>> 0;
        const s0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
        const maj = (a & b) ^ (a & c) ^ (b & c);
        const t2 = (s0 + maj) >>> 0;
        h = g;
        g = f;
        f = e;
        e = (d + t1) >>> 0;
        d = c;
        c = b;
        b = a;
        a = (t1 + t2) >>> 0;
      }

      hash[0] = (hash[0] + a) >>> 0;
      hash[1] = (hash[1] + b) >>> 0;
      hash[2] = (hash[2] + c) >>> 0;
      hash[3] = (hash[3] + d) >>> 0;
      hash[4] = (hash[4] + e) >>> 0;
      hash[5] = (hash[5] + f) >>> 0;
      hash[6] = (hash[6] + g) >>> 0;
      hash[7] = (hash[7] + h) >>> 0;
    }

    const out = new Uint8Array(32);
    const outView = new DataView(out.buffer);
    for (let i = 0; i < 8; i++) {
      outView.setUint32(i * 4, hash[i]);
    }
    return out;
  }

  function hexOf(bytes) {
    let out = '';
    for (let i = 0; i < bytes.length; i++) {
      out += (bytes[i] < 16 ? '0' : '') + bytes[i].toString(16);
    }
    return out;
  }

  function sha256Hex(bytes) {
    return hexOf(sha256(bytes));
  }

  /* ── base64 ────────────────────────────────────────────────── */

  function toBase64(bytes) {
    const data = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
    let out = '';
    for (let i = 0; i < data.length; i += 3) {
      const a = data[i];
      const b = i + 1 < data.length ? data[i + 1] : 0;
      const c = i + 2 < data.length ? data[i + 2] : 0;
      out += B64[a >> 2];
      out += B64[((a & 0x03) << 4) | (b >> 4)];
      out += i + 1 < data.length ? B64[((b & 0x0f) << 2) | (c >> 6)] : '=';
      out += i + 2 < data.length ? B64[c & 0x3f] : '=';
    }
    return out;
  }

  function fromBase64(text) {
    if (typeof text !== 'string') {
      fail('los datos de la ROM deben ser base64');
    }
    const clean = text.replace(/[\s]/g, '');
    if (clean.length % 4 !== 0 || /[^A-Za-z0-9+/=]/.test(clean)) {
      fail('base64 inválido en la ROM');
    }
    const padding = clean.endsWith('==') ? 2 : clean.endsWith('=') ? 1 : 0;
    const out = new Uint8Array((clean.length / 4) * 3 - padding);
    let offset = 0;
    for (let i = 0; i < clean.length; i += 4) {
      const c0 = B64_INDEX[clean.charCodeAt(i)];
      const c1 = B64_INDEX[clean.charCodeAt(i + 1)];
      const c2 = clean[i + 2] === '=' ? 0 : B64_INDEX[clean.charCodeAt(i + 2)];
      const c3 = clean[i + 3] === '=' ? 0 : B64_INDEX[clean.charCodeAt(i + 3)];
      if (c0 < 0 || c1 < 0 || c2 < 0 || c3 < 0) {
        fail('base64 inválido en la ROM');
      }
      out[offset++] = (c0 << 2) | (c1 >> 4);
      if (offset < out.length) {
        out[offset++] = ((c1 & 0x0f) << 4) | (c2 >> 2);
      }
      if (offset < out.length) {
        out[offset++] = ((c2 & 0x03) << 6) | c3;
      }
    }
    return out;
  }

  /* ── sidecar SHA-256 ───────────────────────────────────────── */

  function sidecarHash(text) {
    if (typeof text !== 'string') {
      return null;
    }
    const match = SHA256_RE.exec(text);
    return match ? match[0].toLowerCase() : null;
  }

  function formatSidecar(hash, basename) {
    if (!SHA256_RE.test(hash)) {
      fail('hash SHA-256 inválido para el sidecar');
    }
    return hash.toLowerCase() + '  ' + (basename || 'policy.wasm') + '\n';
  }

  function sidecarPathFor(path) {
    return path.replace(/\.wasm$/i, '.sha256');
  }

  /* ── validación `.flow` ────────────────────────────────────── */

  function validateFlow(bytes) {
    const data = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
    const fail = message => ({ ok: false, error: message, meta: null });
    if (data.length < FLOW.HEADER_SIZE + FLOW.HASH_SIZE) {
      return fail('datos demasiado cortos para la cabecera .flow y el hash');
    }
    const view = new DataView(data.buffer, data.byteOffset, data.byteLength);
    const magic = String.fromCharCode(data[0], data[1], data[2], data[3]);
    if (magic !== FLOW.MAGIC) {
      return fail('no es un .flow (magic ' + JSON.stringify(magic) + ', se espera FLOW)');
    }
    const formatVersion = data[4];
    const isaVersion = data[5];
    const abiVersion = data[6];
    const firmwareVersion = data[7];
    if (formatVersion !== FLOW.FORMAT_VERSION) {
      return fail('versión de formato .flow no soportada: ' + formatVersion);
    }
    if (isaVersion > FLOW.ISA_VERSION) {
      return fail('versión de ISA demasiado nueva: ' + isaVersion);
    }
    if (abiVersion !== FLOW.ABI_VERSION) {
      return fail('ABI incompatible: ' + abiVersion + ' (se espera ' + FLOW.ABI_VERSION + ')');
    }
    if (firmwareVersion > FLOW.FIRMWARE_VERSION) {
      return fail('firmware mínimo demasiado nuevo: ' + firmwareVersion);
    }
    const layoutMagic = String.fromCharCode(data[16], data[17], data[18], data[19]);
    if (layoutMagic !== FLOW.LAYOUT_MAGIC) {
      return fail('layout .flow no soportado: ' + JSON.stringify(layoutMagic) + ' (se espera ROM2)');
    }

    const entryPoint = view.getUint16(8, true);
    const tocOffset = view.getUint16(10, true);
    const tocCount = view.getUint16(12, true);
    const headerFlags = view.getUint16(14, true);
    const payloadSize = view.getUint32(20, true);
    if (headerFlags !== 0) {
      return fail('flags de cabecera no soportados: 0x' + headerFlags.toString(16));
    }
    if (view.getUint32(24, true) !== 0 || view.getUint32(28, true) !== 0) {
      return fail('campos reservados de cabecera no nulos');
    }
    if (payloadSize + FLOW.HASH_SIZE > data.length) {
      return fail('payload .flow truncado: cabecera ' + payloadSize + ', archivo ' + (data.length - FLOW.HASH_SIZE));
    }
    if (payloadSize + FLOW.HASH_SIZE < data.length) {
      return fail('bytes extra después del hash: ' + (data.length - payloadSize - FLOW.HASH_SIZE));
    }
    if (tocOffset < FLOW.HEADER_SIZE) {
      return fail('el TOC se solapa con la cabecera');
    }
    if (tocCount < 1 || tocCount > FLOW.MAX_TOC_ENTRIES) {
      return fail('número de entradas TOC inválido: ' + tocCount);
    }
    const tocEnd = tocOffset + tocCount * FLOW.TOC_ENTRY_SIZE;
    if (tocEnd > payloadSize) {
      return fail('el TOC se extiende más allá del payload');
    }

    const toc = [];
    for (let i = 0; i < tocCount; i++) {
      const base = tocOffset + i * FLOW.TOC_ENTRY_SIZE;
      const type = data[base];
      if (type < 1 || type > 7) {
        return fail('tipo de segmento desconocido: 0x' + type.toString(16));
      }
      const flags = data[base + 1];
      if ((flags & ~(FLOW.FLAG_READ | FLOW.FLAG_WRITE | FLOW.FLAG_EXECUTE | FLOW.FLAG_USER)) !== 0) {
        return fail('flags de segmento desconocidos: 0x' + flags.toString(16));
      }
      const vaddr = view.getUint16(base + 2, true);
      const fileOffset = view.getUint32(base + 4, true);
      const size = view.getUint16(base + 8, true);
      const memSize = view.getUint16(base + 10, true);
      if (view.getUint32(base + 12, true) !== 0) {
        return fail('campos reservados de TOC no nulos');
      }
      if (fileOffset < tocEnd || fileOffset + size > payloadSize) {
        return fail('rango de archivo fuera del payload en TOC[' + i + ']');
      }
      toc.push({ type, flags, vaddr, fileOffset, size, memSize });
    }

    for (let i = 0; i < toc.length; i++) {
      const a = toc[i];
      for (let j = i + 1; j < toc.length; j++) {
        const b = toc[j];
        if (a.size > 0 && b.size > 0 && a.fileOffset < b.fileOffset + b.size && b.fileOffset < a.fileOffset + a.size) {
          return fail('rangos de archivo solapados en TOC[' + i + '] y TOC[' + j + ']');
        }
        if (
          a.type <= FLOW.SEGMENT_CONSTANTS &&
          b.type <= FLOW.SEGMENT_CONSTANTS &&
          a.memSize > 0 &&
          b.memSize > 0 &&
          a.vaddr < b.vaddr + b.memSize &&
          b.vaddr < a.vaddr + a.memSize
        ) {
          return fail('rangos virtuales solapados en TOC[' + i + '] y TOC[' + j + ']');
        }
      }
    }

    const counts = new Map();
    let program = null;
    let constants = null;
    let capabilitiesCount = 0;
    let debugLength = 0;
    let codeLength = 0;
    const codeFlags = FLOW.FLAG_READ | FLOW.FLAG_EXECUTE;
    for (const segment of toc) {
      counts.set(segment.type, (counts.get(segment.type) || 0) + 1);
      if (segment.type === FLOW.SEGMENT_CAPABILITIES || segment.type === FLOW.SEGMENT_DEBUG) {
        if (segment.vaddr !== 0 || segment.memSize !== 0 || segment.flags !== 0) {
          return fail('segmento de metadatos inválido');
        }
        if (segment.size === 0) {
          return fail('segmento de metadatos vacío');
        }
        if (segment.type === FLOW.SEGMENT_DEBUG) {
          debugLength = segment.size;
        } else {
          let start = 0;
          for (let i = segment.fileOffset; i < segment.fileOffset + segment.size; i++) {
            if (data[i] !== 0) {
              continue;
            }
            if (i === start + segment.fileOffset) {
              return fail('capacidad vacía');
            }
            capabilitiesCount++;
            start = i - segment.fileOffset + 1;
          }
          if (start !== segment.size) {
            return fail('capacidad sin terminador NUL');
          }
        }
        continue;
      }

      if (segment.vaddr % FLOW.PAGE_SIZE !== 0) {
        return fail('segmento no alineado a página');
      }
      if (segment.size === 0 || segment.memSize < segment.size) {
        return fail('tamaño de segmento inválido');
      }
      const region = segment.type === FLOW.SEGMENT_CONSTANTS ? 'imagen' : 'código';
      const limit = segment.type === FLOW.SEGMENT_CONSTANTS ? FLOW.IMAGE_END : FLOW.CONSTANTS_BASE;
      if (segment.vaddr + segment.memSize > limit) {
        return fail('segmento fuera de la región de ' + region);
      }
      if (
        segment.type === FLOW.SEGMENT_BIOS ||
        segment.type === FLOW.SEGMENT_BOOTLOADER ||
        segment.type === FLOW.SEGMENT_KERNEL
      ) {
        if ((segment.flags & codeFlags) !== codeFlags || (segment.flags & (FLOW.FLAG_WRITE | FLOW.FLAG_USER)) !== 0) {
          return fail('segmento de código con flags inválidos');
        }
        if (segment.type === FLOW.SEGMENT_BIOS && (segment.vaddr !== 0 || segment.memSize > FLOW.PAGE_SIZE)) {
          return fail('el BIOS debe ocupar la página 0');
        }
      } else if (segment.type === FLOW.SEGMENT_PROGRAM) {
        if (
          (segment.flags & (codeFlags | FLOW.FLAG_USER)) !== (codeFlags | FLOW.FLAG_USER) ||
          (segment.flags & FLOW.FLAG_WRITE) !== 0
        ) {
          return fail('PROGRAM debe ser R/X y de usuario');
        }
        program = segment;
      } else if (segment.type === FLOW.SEGMENT_CONSTANTS) {
        if (
          segment.vaddr !== FLOW.CONSTANTS_BASE ||
          segment.memSize !== segment.size ||
          (segment.size & 1) !== 0 ||
          segment.size > FLOW.CONSTANTS_MAX_SIZE ||
          segment.flags !== FLOW.FLAG_READ
        ) {
          return fail('segmento CONSTANTS inválido');
        }
        constants = segment;
      }
    }
    if ((counts.get(FLOW.SEGMENT_PROGRAM) || 0) !== 1 || !program) {
      return fail('la imagen debe tener exactamente un segmento PROGRAM');
    }
    for (const type of [
      FLOW.SEGMENT_BIOS,
      FLOW.SEGMENT_BOOTLOADER,
      FLOW.SEGMENT_KERNEL,
      FLOW.SEGMENT_CONSTANTS,
      FLOW.SEGMENT_CAPABILITIES,
      FLOW.SEGMENT_DEBUG,
    ]) {
      if ((counts.get(type) || 0) > 1) {
        return fail('segmento duplicado');
      }
    }
    if (program.size === 0) {
      return fail('el .flow no tiene código');
    }
    for (const segment of toc) {
      if (segment.type >= FLOW.SEGMENT_BIOS && segment.type <= FLOW.SEGMENT_PROGRAM) {
        codeLength = Math.max(codeLength, segment.vaddr + segment.memSize);
      }
    }
    const entryOk = toc.some(
      segment =>
        segment.type >= FLOW.SEGMENT_BIOS &&
        segment.type <= FLOW.SEGMENT_PROGRAM &&
        entryPoint >= segment.vaddr &&
        entryPoint < segment.vaddr + segment.size
    );
    if (!entryOk) {
      return fail('punto de entrada inválido: 0x' + entryPoint.toString(16));
    }

    const expected = data.slice(payloadSize, payloadSize + FLOW.HASH_SIZE);
    const actual = sha256(data.subarray(0, payloadSize));
    let same = true;
    for (let i = 0; i < FLOW.HASH_SIZE; i++) {
      if (expected[i] !== actual[i]) {
        same = false;
        break;
      }
    }
    if (!same) {
      return fail('el SHA-256 del .flow no coincide');
    }

    return {
      ok: true,
      error: null,
      meta: {
        formatVersion,
        isaVersion,
        abiVersion,
        firmwareVersion,
        entryPoint,
        codeLength,
        constantsLength: constants ? constants.size / 2 : 0,
        capabilitiesCount,
        debugLength,
        segmentCount: toc.length,
        hash: hexOf(expected),
      },
    };
  }

  /* ── validación `.flow` v4 / FLOWROM (iflow-32) ─────────────── */

  function bytesEqual(a, b) {
    if (a.length !== b.length) {
      return false;
    }
    for (let i = 0; i < a.length; i++) {
      if (a[i] !== b[i]) {
        return false;
      }
    }
    return true;
  }

  function allZero(bytes) {
    for (let i = 0; i < bytes.length; i++) {
      if (bytes[i] !== 0) {
        return false;
      }
    }
    return true;
  }

  function overlaps(aStart, aEnd, bStart, bEnd) {
    if (aStart >= aEnd || bStart >= bEnd) {
      return false;
    }
    return aStart < bEnd && bStart < aEnd;
  }

  function isKnownCapability32(name) {
    if (BASELINE_CAPABILITIES.includes(name)) {
      return true;
    }
    const parts = name.split('.');
    if (parts.length < 3 || parts.some(part => part.length === 0)) {
      return false;
    }
    return parts[0] === 'sync' || parts[0] === 'module';
  }

  function parseCapabilities32(data, offset, length, fail) {
    if (length === 0) {
      return [];
    }
    if (length < 2 || offset < 0 || offset + length > data.length) {
      return fail('blob de capacidades truncado');
    }
    const view = new DataView(data.buffer, data.byteOffset, data.byteLength);
    const count = view.getUint16(offset, true);
    if (count > FLOW32.MAX_CAPABILITIES) {
      return fail('número de capacidades supera ' + FLOW32.MAX_CAPABILITIES);
    }
    let cursor = offset + 2;
    const end = offset + length;
    const capabilities = [];
    const decoder = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true });
    for (let i = 0; i < count; i++) {
      if (cursor + 2 > end) {
        return fail('entrada de capacidad truncada');
      }
      const entryLength = view.getUint16(cursor, true);
      cursor += 2;
      if (entryLength > FLOW32.MAX_CAPABILITY_BYTES) {
        return fail('capacidad supera ' + FLOW32.MAX_CAPABILITY_BYTES + ' bytes');
      }
      if (cursor + entryLength > end) {
        return fail('entrada de capacidad excede su blob');
      }
      let value;
      try {
        value = decoder.decode(data.subarray(cursor, cursor + entryLength));
      } catch (error) {
        return fail('capacidad con UTF-8 inválido');
      }
      if (value.length === 0 || value.includes('\0')) {
        return fail('nombre de capacidad vacío o con NUL');
      }
      if (!isKnownCapability32(value)) {
        return fail('capacidad desconocida: ' + value);
      }
      capabilities.push(value);
      cursor += entryLength;
    }
    if (cursor !== end) {
      return fail('blob de capacidades con bytes extra');
    }
    return capabilities;
  }

  function validateFlow32(bytes) {
    const data = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
    const fail = message => ({ ok: false, error: message, meta: null });
    if (data.length < FLOW32.MAGIC.length) {
      return fail('datos demasiado cortos para el magic FLOWROM');
    }
    for (let i = 0; i < FLOW32.MAGIC.length; i++) {
      if (data[i] !== FLOW32.MAGIC[i]) {
        if (data[0] === 0x46 && data[1] === 0x4c && data[2] === 0x4f && data[3] === 0x57) {
          return fail('iflow-16 .flow no es compatible con iflow-32; recompilar como FLOWROM v4');
        }
        return fail('no es un FLOWROM (magic inválido)');
      }
    }
    if (data.length < FLOW32.HEADER_SIZE) {
      return fail('cabecera FLOWROM truncada');
    }
    const view = new DataView(data.buffer, data.byteOffset, data.byteLength);
    const formatVersion = view.getUint16(8, true);
    const isaVersion = view.getUint16(10, true);
    const abiVersion = view.getUint16(12, true);
    const headerSize = view.getUint16(14, true);
    const flags = view.getUint32(16, true);
    const romSize = view.getUint32(20, true);
    const resetVector = view.getUint32(24, true);
    const tocOffset = view.getUint32(28, true);
    const tocCount = view.getUint16(32, true);
    const tocEntrySize = view.getUint16(34, true);
    const hashAlgorithm = view.getUint32(36, true);
    const signatureOffset = view.getUint32(40, true);
    const signatureSize = view.getUint32(44, true);

    if (formatVersion !== FLOW32.FORMAT_VERSION) {
      if (formatVersion === 3) {
        return fail('formatVersion 3 está retirado; recompilar como formatVersion 4');
      }
      return fail('versión de formato FLOWROM no soportada: ' + formatVersion);
    }
    if (isaVersion !== FLOW32.ISA_VERSION || abiVersion !== FLOW32.ABI_VERSION) {
      return fail('ISA/ABI FLOWROM no soportadas: ISA ' + isaVersion + ', ABI ' + abiVersion);
    }
    if (headerSize !== FLOW32.HEADER_SIZE) {
      return fail('headerSize FLOWROM no soportado: ' + headerSize);
    }
    if ((flags & 0xfffffffe) !== 0) {
      return fail('flags de cabecera con bits reservados');
    }
    if (romSize > FLOW32.MAX_ROM_SIZE) {
      return fail('romSize excede la ventana de 15 MiB de ROM de programas');
    }
    if (romSize < FLOW32.HEADER_SIZE) {
      return fail('romSize es menor que la cabecera');
    }
    if (data.length < romSize) {
      return fail('datos FLOWROM más cortos que romSize');
    }
    if (tocOffset < FLOW32.HEADER_SIZE || tocOffset % 8 !== 0) {
      return fail('tocOffset debe ser al menos 80 y estar alineado a 8 bytes');
    }
    if (tocCount > FLOW32.MAX_TOC_ENTRIES) {
      return fail('tocCount excede ' + FLOW32.MAX_TOC_ENTRIES);
    }
    const tocEnd = tocOffset + tocCount * FLOW32.TOC_ENTRY_SIZE;
    if (tocOffset > romSize || tocEnd > romSize) {
      return fail('el TOC no cabe en la ROM');
    }
    if (tocEntrySize !== FLOW32.TOC_ENTRY_SIZE) {
      return fail('tocEntrySize FLOWROM no soportado: ' + tocEntrySize);
    }
    if (hashAlgorithm !== FLOW32.HASH_ALGORITHM_SHA256) {
      return fail('hashAlgorithm FLOWROM no soportado: ' + hashAlgorithm);
    }

    const signed = (flags & 1) !== 0;
    if (signed) {
      if (signatureSize === 0) {
        return fail('ROM firmada sin firma');
      }
      if (signatureOffset < FLOW32.HEADER_SIZE || signatureOffset + signatureSize > romSize) {
        return fail('la firma no cabe en la ROM');
      }
    } else if (signatureOffset !== 0 || signatureSize !== 0) {
      return fail('ROM sin firmar con campos de firma');
    }

    const headerHash = data.slice(FLOW32.HASH_OFFSET, FLOW32.HASH_OFFSET + FLOW32.HASH_SIZE);
    if (allZero(headerHash)) {
      return fail('hash de cabecera FLOWROM todo a cero');
    }
    const hashInput = new Uint8Array(romSize);
    hashInput.set(data.subarray(0, FLOW32.HASH_OFFSET));
    hashInput.set(data.subarray(FLOW32.HEADER_SIZE, romSize), FLOW32.HEADER_SIZE);
    if (!bytesEqual(headerHash, sha256(hashInput))) {
      return fail('el SHA-256 de FLOWROM no coincide');
    }

    const minimumSegmentOffset = FLOW32.HEADER_SIZE + tocCount * FLOW32.TOC_ENTRY_SIZE;
    const entries = [];
    for (let i = 0; i < tocCount; i++) {
      const base = tocOffset + i * FLOW32.TOC_ENTRY_SIZE;
      const type = data[base];
      if (type < 1 || type > 7) {
        return fail('tipo de segmento FLOWROM desconocido en TOC[' + i + ']: ' + type);
      }
      const segmentFlags = data[base + 1];
      if ((segmentFlags & 0xf0) !== 0) {
        return fail('flags de TOC con bits reservados en TOC[' + i + ']');
      }
      if (view.getUint16(base + 2, true) !== 0) {
        return fail('campo reservado de TOC no nulo en TOC[' + i + ']');
      }
      const offset = view.getUint32(base + 4, true);
      const size = view.getUint32(base + 8, true);
      const loadAddress = view.getUint32(base + 12, true);
      const entryPoint = view.getUint32(base + 16, true);
      const memSize = view.getUint32(base + 20, true);
      if (size === 0) {
        return fail('segmento TOC con size 0 en TOC[' + i + ']');
      }
      if (offset < minimumSegmentOffset || offset + size > romSize) {
        return fail('segmento TOC fuera de la ROM en TOC[' + i + ']');
      }
      if (overlaps(offset, offset + size, tocOffset, tocEnd)) {
        return fail('segmento TOC solapa el TOC en TOC[' + i + ']');
      }
      if (memSize < size) {
        return fail('memSize menor que size en TOC[' + i + ']');
      }
      if (loadAddress % FLOW32.PAGE_SIZE !== 0) {
        return fail('loadAddress no alineado a 4 KiB en TOC[' + i + ']');
      }
      if (loadAddress + memSize > FLOW32.ADDRESS_SPACE_END) {
        return fail('loadAddress + memSize desborda 32 bits en TOC[' + i + ']');
      }
      const segmentHash = data.slice(base + 24, base + 24 + FLOW32.HASH_SIZE);
      if (allZero(segmentHash)) {
        return fail('hash de segmento todo a cero en TOC[' + i + ']');
      }
      if (!allZero(data.subarray(base + 56, base + 64))) {
        return fail('campo reservado final de TOC no nulo en TOC[' + i + ']');
      }
      entries.push({ type, flags: segmentFlags, offset, size, loadAddress, entryPoint, memSize, hash: segmentHash });
    }

    let biosCount = 0;
    let bootCount = 0;
    let kernelCount = 0;
    let programCount = 0;
    for (const entry of entries) {
      if (entry.type === FLOW32.SECTION_BIOS) biosCount++;
      if (entry.type === FLOW32.SECTION_BOOT) bootCount++;
      if (entry.type === FLOW32.SECTION_KERNEL) kernelCount++;
      if (entry.type === FLOW32.SECTION_PROGRAM) programCount++;
    }
    if (biosCount !== 1 || bootCount !== 1 || kernelCount !== 1) {
      return fail('FLOWROM debe tener exactamente un BIOS, BOOT y KERNEL');
    }
    if (programCount > FLOW32.MAX_PROGRAMS) {
      return fail('FLOWROM contiene más de ' + FLOW32.MAX_PROGRAMS + ' programas');
    }

    const withinRom = (load, end) => load >= 0 && end <= FLOW32.BIOS_BASE;
    const withinUser = (load, end) => load >= FLOW32.USER_BASE && end <= FLOW32.USER_END;
    const withinKernel = (load, end) => load >= FLOW32.KERNEL_BASE && end <= FLOW32.ADDRESS_SPACE_END;
    for (const entry of entries) {
      const load = entry.loadAddress;
      const end = load + entry.memSize;
      const readable = (entry.flags & FLOW32.FLAG_READ) !== 0;
      const writable = (entry.flags & FLOW32.FLAG_WRITE) !== 0;
      const executable = (entry.flags & FLOW32.FLAG_EXECUTE) !== 0;
      const user = (entry.flags & FLOW32.FLAG_USER) !== 0;
      if (writable && executable) {
        return fail('violación W^X en segmento ' + entry.type);
      }
      if (entry.type === FLOW32.SECTION_BIOS) {
        if (
          load !== FLOW32.BIOS_BASE ||
          end > FLOW32.BIOS_END ||
          entry.memSize !== entry.size ||
          !readable ||
          !executable ||
          writable ||
          user
        ) {
          return fail('BIOS XIP debe estar en 0x00F00000, R/X, supervisor y memSize == size');
        }
      } else if (entry.type === FLOW32.SECTION_BOOT || entry.type === FLOW32.SECTION_KERNEL) {
        if (
          load < FLOW32.KERNEL_BASE ||
          end > FLOW32.ADDRESS_SPACE_END ||
          !readable ||
          executable === writable ||
          user
        ) {
          return fail('BOOT/KERNEL debe estar en espacio kernel, R/X o R/W y solo supervisor');
        }
      } else if (entry.type === FLOW32.SECTION_PROGRAM) {
        if (
          load < FLOW32.USER_BASE ||
          load >= FLOW32.USER_END ||
          end > FLOW32.USER_END ||
          !user ||
          !readable ||
          !executable ||
          writable
        ) {
          return fail('PROGRAM debe estar en espacio usuario, U=1, R/X y W=0');
        }
      } else if (entry.type === FLOW32.SECTION_DATA) {
        if (!readable || executable || user || (!withinRom(load, end) && !withinKernel(load, end))) {
          return fail('DATA debe ser dato supervisor en ROM o kernel');
        }
      } else if (
        !readable ||
        executable ||
        (!withinRom(load, end) && !withinUser(load, end) && !withinKernel(load, end))
      ) {
        return fail('FONT/CONFIG debe ser dato en ROM, usuario o kernel');
      }
      if (executable) {
        if (entry.entryPoint < load || entry.entryPoint >= load + entry.size) {
          return fail('entryPoint fuera del segmento ' + entry.type);
        }
      } else if (entry.entryPoint !== 0) {
        return fail('segmento no ejecutable con entryPoint no nulo');
      }
    }

    for (let i = 0; i < entries.length; i++) {
      for (let j = i + 1; j < entries.length; j++) {
        const a = entries[i];
        const b = entries[j];
        if (overlaps(a.offset, a.offset + a.size, b.offset, b.offset + b.size)) {
          return fail('segmentos FLOWROM solapados en archivo');
        }
        if (overlaps(a.loadAddress, a.loadAddress + a.memSize, b.loadAddress, b.loadAddress + b.memSize)) {
          return fail('segmentos FLOWROM solapados en memoria virtual');
        }
      }
    }

    if (signed) {
      const sigStart = signatureOffset;
      const sigEnd = sigStart + signatureSize;
      if (overlaps(sigStart, sigEnd, 0, FLOW32.HEADER_SIZE) || overlaps(sigStart, sigEnd, tocOffset, tocEnd)) {
        return fail('la firma solapa cabecera o TOC');
      }
      for (const entry of entries) {
        if (overlaps(sigStart, sigEnd, entry.offset, entry.offset + entry.size)) {
          return fail('la firma solapa un segmento');
        }
      }
    }

    let bios = null;
    const programs = [];
    for (const entry of entries) {
      const segmentData = data.subarray(entry.offset, entry.offset + entry.size);
      if (!bytesEqual(entry.hash, sha256(segmentData))) {
        return fail('hash de segmento no coincide en TOC tipo ' + entry.type);
      }
      entry.data = segmentData;
      if (entry.type === FLOW32.SECTION_BIOS) {
        bios = entry;
      }
      if (entry.type === FLOW32.SECTION_PROGRAM) {
        if (segmentData.length < FLOW32.PRG3_SIZE) {
          return fail('PROGRAM más pequeño que PRG3');
        }
        if (!bytesEqual(segmentData.subarray(0, 4), new Uint8Array([0x50, 0x52, 0x47, 0x33]))) {
          return fail('PROGRAM no comienza con PRG3');
        }
        const pview = new DataView(segmentData.buffer, segmentData.byteOffset, segmentData.byteLength);
        if (pview.getUint32(28, true) !== 0) {
          return fail('PRG3 con campo reservado no nulo');
        }
        const codeOffset = pview.getUint32(4, true);
        const codeEnd = pview.getUint32(8, true);
        const dataOffset = pview.getUint32(12, true);
        const dataEnd = pview.getUint32(16, true);
        const capOffset = pview.getUint32(20, true);
        const capLength = pview.getUint32(24, true);
        const size = segmentData.length;
        if (codeOffset < FLOW32.PRG3_SIZE || codeEnd <= codeOffset || codeEnd > size) {
          return fail('rango de código PRG3 inválido');
        }
        const hasData = dataOffset !== 0 || dataEnd !== 0;
        if (dataEnd < dataOffset) {
          return fail('dataEnd de PRG3 menor que dataOffset');
        }
        if (hasData && dataOffset === dataEnd) {
          return fail('rango de datos PRG3 vacío debe ser 0/0');
        }
        if (hasData) {
          if (dataOffset < FLOW32.PRG3_SIZE || dataEnd > size) {
            return fail('rango de datos PRG3 fuera del segmento');
          }
        } else if (dataOffset !== 0 || dataEnd !== 0) {
          return fail('rango de datos PRG3 vacío debe ser 0/0');
        }
        if (capLength === 0) {
          if (capOffset > size) {
            return fail('offset de capacidades PRG3 fuera del segmento');
          }
        } else if (capOffset < FLOW32.PRG3_SIZE || capOffset + capLength > size) {
          return fail('rango de capacidades PRG3 fuera del segmento');
        }
        if (hasData && overlaps(codeOffset, codeEnd, dataOffset, dataEnd)) {
          return fail('código y datos PRG3 solapados');
        }
        if (capLength > 0) {
          if (overlaps(codeOffset, codeEnd, capOffset, capOffset + capLength)) {
            return fail('código y capacidades PRG3 solapados');
          }
          if (hasData && overlaps(dataOffset, dataEnd, capOffset, capOffset + capLength)) {
            return fail('datos y capacidades PRG3 solapados');
          }
        }
        const entryOffset = entry.entryPoint - entry.loadAddress;
        if (entryOffset < codeOffset || entryOffset >= codeEnd) {
          return fail('entryPoint de PROGRAM fuera del código PRG3');
        }
        if (entry.memSize < dataEnd) {
          return fail('memSize de PROGRAM menor que dataEnd');
        }
        const capabilities = parseCapabilities32(segmentData, capOffset, capLength, fail);
        if (!Array.isArray(capabilities)) {
          return capabilities;
        }
        programs.push({
          loadAddress: entry.loadAddress,
          entryPoint: entry.entryPoint,
          codeOffset,
          codeEnd,
          capabilities,
        });
      }
    }
    if (!bios || (bios.flags & FLOW32.FLAG_EXECUTE) === 0) {
      return fail('segmento BIOS no ejecutable');
    }
    if (resetVector < bios.loadAddress || resetVector >= bios.loadAddress + bios.size) {
      return fail('resetVector fuera del segmento BIOS');
    }

    return {
      ok: true,
      error: null,
      meta: {
        formatVersion,
        isaVersion,
        abiVersion,
        romSize,
        resetVector,
        tocCount,
        segmentCount: entries.length,
        programCount: programs.length,
        programs,
        biosBytes: bios.size,
        signed,
        hash: hexOf(headerHash),
      },
    };
  }

  /* ── validación `.wasm` ────────────────────────────────────── */

  function readVarUint(data, offset) {
    let result = 0;
    let shift = 0;
    for (let i = 0; i < 5; i++) {
      if (offset >= data.length) {
        return null;
      }
      const byte = data[offset++];
      result |= (byte & 0x7f) << shift;
      if ((byte & 0x80) === 0) {
        return { value: result >>> 0, offset };
      }
      shift += 7;
    }
    return null;
  }

  function validateWasm(bytes) {
    const data = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
    if (data.length < WASM.HEADER_SIZE) {
      return { ok: false, error: 'datos demasiado cortos para la cabecera .wasm', meta: null };
    }
    for (let i = 0; i < 4; i++) {
      if (data[i] !== WASM.MAGIC[i]) {
        return { ok: false, error: 'no es un .wasm (magic inválido)', meta: null };
      }
    }
    const view = new DataView(data.buffer, data.byteOffset, data.byteLength);
    const version = view.getUint32(4, true);
    if (version !== WASM.VERSION) {
      return { ok: false, error: 'versión .wasm no soportada: ' + version, meta: null };
    }

    let offset = WASM.HEADER_SIZE;
    let sections = 0;
    while (offset < data.length) {
      const id = data[offset++];
      const size = readVarUint(data, offset);
      if (size === null) {
        return { ok: false, error: 'longitud de sección .wasm inválida', meta: null };
      }
      offset = size.offset;
      if (offset + size.value > data.length) {
        return {
          ok: false,
          error: 'sección .wasm ' + id + ' truncada: declara ' + size.value + ' bytes',
          meta: null,
        };
      }
      offset += size.value;
      sections++;
    }

    return {
      ok: true,
      error: null,
      meta: { version, sections, bytes: data.length, hash: sha256Hex(data) },
    };
  }

  function validate(kind, bytes) {
    if (kind === 'flow') {
      return validateFlow(bytes);
    }
    if (kind === 'flow32') {
      return validateFlow32(bytes);
    }
    if (kind === 'wasm') {
      return validateWasm(bytes);
    }
    return { ok: false, error: 'tipo de ROM desconocido: ' + kind, meta: null };
  }

  /* ── rutas y entradas ──────────────────────────────────────── */

  function kindOfPath(path) {
    if (/\.flow$/i.test(path)) {
      return path.startsWith('config/iflow-32/') ? 'flow32' : 'flow';
    }
    if (/\.wasm$/i.test(path)) {
      return 'wasm';
    }
    return null;
  }

  function kindOfBytes(bytes, pathOrName) {
    const kind = kindOfPath(pathOrName || '');
    if (kind === 'flow') {
      const data = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes || []);
      const isFlow32 =
        data.length >= FLOW32.MAGIC.length && FLOW32.MAGIC.every((value, index) => data[index] === value);
      if (isFlow32) {
        return 'flow32';
      }
    }
    return kind;
  }

  function isRomPath(path) {
    return (
      (path.startsWith('config/iflow-16/') && kindOfPath(path) === 'flow') ||
      (path.startsWith('config/iflow-32/') && kindOfPath(path) === 'flow32') ||
      (path.startsWith('config/iflow-wasm/') && kindOfPath(path) === 'wasm')
    );
  }

  function isSidecarPath(path) {
    return path.startsWith('config/iflow-wasm/') && /\.sha256$/i.test(path);
  }

  function canonicalPath(kind) {
    return kind === 'flow' ? PATHS.vm : kind === 'flow32' ? PATHS.vm32 : kind === 'wasm' ? PATHS.wasm : null;
  }

  function basename(path) {
    return path.slice(path.lastIndexOf('/') + 1);
  }

  function clonePath(path, used) {
    const dot = path.lastIndexOf('.');
    const base = dot > path.lastIndexOf('/') ? path.slice(0, dot) : path;
    const ext = dot > path.lastIndexOf('/') ? path.slice(dot) : '';
    const taken = used instanceof Set ? used : new Set(used || []);
    let candidate = base + '-copy' + ext;
    let counter = 2;
    while (taken.has(candidate)) {
      candidate = base + '-copy-' + counter + ext;
      counter++;
    }
    return candidate;
  }

  function entryFromBytes(path, bytes, options) {
    const opts = options || {};
    const kind = kindOfPath(path);
    if (!kind) {
      fail('la ruta de ROM no termina en .flow o .wasm: ' + path);
    }
    const data = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
    const result = validate(kind, data);
    const entry = {
      id: opts.id || path,
      path,
      kind,
      canonical: path === canonicalPath(kind),
      data: toBase64(data),
      valid: result.ok,
      error: result.error,
      meta: result.meta,
      sidecarPath: null,
      sidecarText: null,
      sha256: null,
    };
    if (kind === 'wasm') {
      entry.sha256 = sha256Hex(data);
      entry.sidecarPath = opts.sidecarPath || sidecarPathFor(path);
      entry.sidecarText = opts.sidecarText === undefined ? null : opts.sidecarText;
      if (entry.valid && entry.sidecarText !== null) {
        const declared = sidecarHash(entry.sidecarText);
        if (declared === null) {
          entry.valid = false;
          entry.error = 'el sidecar no contiene un SHA-256';
        } else if (declared !== entry.sha256) {
          entry.valid = false;
          entry.error = 'el SHA-256 del sidecar no coincide con el .wasm';
        }
      } else if (entry.valid && entry.sidecarText === null && opts.requireSidecar) {
        entry.valid = false;
        entry.error = 'falta el sidecar SHA-256 del .wasm';
      }
    }
    return entry;
  }

  global.Suite = global.Suite || {};
  global.Suite.rom = {
    RomError,
    PATHS,
    FLOW,
    FLOW32,
    WASM,
    sha256,
    sha256Hex,
    toBase64,
    fromBase64,
    sidecarHash,
    formatSidecar,
    sidecarPathFor,
    validateFlow,
    validateFlow32,
    validateWasm,
    validate,
    kindOfPath,
    kindOfBytes,
    isRomPath,
    isSidecarPath,
    canonicalPath,
    basename,
    clonePath,
    entryFromBytes,
  };
})(window || this);
