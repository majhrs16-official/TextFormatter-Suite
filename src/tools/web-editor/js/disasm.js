/* disasm.js — desensamblador de solo lectura para `.flow` v2.
 *
 * Decodifica únicamente el rango de usuario (>= 0x1000, o desde 0x0000 en
 * binarios bare-metal) y construye una CFG de bloques básicos. No reconstruye
 * el grafo de reglas del editor: la ROM no guarda ese grafo, así que se muestra
 * lo que dicen los bytes. La tabla de opcodes y tamaños debe coincidir con
 * `tools/iflow-compiler/src/types.ts` y `Opcode.java`; el test de regresión lo
 * comprueba.
 */
(function (global) {
  'use strict';

  const USER_ORIGIN = 0x1000;
  const HEADER_SIZE = 32;
  const TOC_ENTRY_SIZE = 16;
  const HASH_SIZE = 32;
  const MAGIC = 'FLOW';
  const LAYOUT_MAGIC = 'ROM2';
  const MAX_TOC_ENTRIES = 16;
  const EXECUTABLE = new Set([1, 2, 3, 4]);

  const OPCODES = {
    0x00: 'LI',
    0x01: 'MOV',
    0x02: 'LDB',
    0x03: 'LDW',
    0x04: 'STB',
    0x05: 'STW',
    0x06: 'COPY',
    0x07: 'MOVE',
    0x08: 'LDBI',
    0x09: 'LDWI',
    0x0a: 'STBI',
    0x0b: 'STWI',
    0x20: 'ADD',
    0x21: 'SUB',
    0x22: 'MUL',
    0x23: 'DIV',
    0x24: 'MOD',
    0x28: 'AND',
    0x29: 'OR',
    0x2a: 'XOR',
    0x2b: 'NOT',
    0x2c: 'SHL',
    0x2d: 'SHR',
    0x2e: 'SAR',
    0x30: 'CMP',
    0x31: 'CMPU',
    0x40: 'JMP',
    0x41: 'JZ',
    0x42: 'JNZ',
    0x43: 'JC',
    0x44: 'JV',
    0x48: 'CALL',
    0x49: 'RET',
    0x60: 'HOST',
    0x68: 'HALT',
    0x69: 'TRAP',
  };

  const SIZES = {
    0x00: 4,
    0x01: 2,
    0x02: 4,
    0x03: 4,
    0x04: 4,
    0x05: 4,
    0x06: 8,
    0x07: 8,
    0x08: 2,
    0x09: 2,
    0x0a: 2,
    0x0b: 2,
    0x20: 2,
    0x21: 2,
    0x22: 2,
    0x23: 2,
    0x24: 2,
    0x28: 2,
    0x29: 2,
    0x2a: 2,
    0x2b: 2,
    0x2c: 2,
    0x2d: 2,
    0x2e: 2,
    0x30: 2,
    0x31: 2,
    0x40: 3,
    0x41: 3,
    0x42: 3,
    0x43: 3,
    0x44: 3,
    0x48: 3,
    0x49: 1,
    0x60: 2,
    0x68: 1,
    0x69: 2,
  };

  const REGISTERS = ['R0', 'R1', 'R2', 'R3', 'R4', 'R5', 'R6', 'R7', 'IP', 'SP', 'FP', 'FL'];

  class DisasmError extends Error {
    constructor(message) {
      super(message);
      this.name = 'DisasmError';
    }
  }

  function u16(data, offset) {
    return (data[offset] & 0xff) | ((data[offset + 1] & 0xff) << 8);
  }

  function u32(data, offset) {
    return (
      (data[offset] & 0xff) |
      ((data[offset + 1] & 0xff) << 8) |
      ((data[offset + 2] & 0xff) << 16) |
      ((data[offset + 3] & 0xff) << 24)
    );
  }

  function hex(value, digits) {
    return '0x' + (value >>> 0).toString(16).toUpperCase().padStart(digits, '0');
  }

  function registerName(index) {
    return REGISTERS[index] || 'R?(' + index + ')';
  }

  function readCode(bytes) {
    if (!bytes || typeof bytes.length !== 'number' || typeof bytes.subarray !== 'function') {
      throw new DisasmError('datos demasiado cortos para la cabecera');
    }
    if (bytes.length < HEADER_SIZE + HASH_SIZE) {
      throw new DisasmError('datos demasiado cortos para la cabecera y el hash');
    }
    const magic = String.fromCharCode(bytes[0], bytes[1], bytes[2], bytes[3]);
    if (magic !== MAGIC) {
      throw new DisasmError('no es un .flow (magic ' + hex(u32(bytes, 0), 8) + ')');
    }
    const layoutMagic = String.fromCharCode(bytes[16], bytes[17], bytes[18], bytes[19]);
    if (layoutMagic !== LAYOUT_MAGIC) {
      throw new DisasmError('layout .flow no soportado: ' + hex(u32(bytes, 16), 8));
    }
    const entryPoint = u16(bytes, 8);
    const tocOffset = u16(bytes, 10);
    const tocCount = u16(bytes, 12);
    const payloadSize = u32(bytes, 20) >>> 0;
    if (payloadSize !== bytes.length - HASH_SIZE) {
      throw new DisasmError('payload .flow truncado o incoherente');
    }
    if (tocOffset < HEADER_SIZE) {
      throw new DisasmError('el TOC se solapa con la cabecera');
    }
    if (tocCount < 1 || tocCount > MAX_TOC_ENTRIES) {
      throw new DisasmError('número de entradas TOC inválido: ' + tocCount);
    }
    const tocEnd = tocOffset + tocCount * TOC_ENTRY_SIZE;
    if (tocEnd > payloadSize) {
      throw new DisasmError('el TOC se extiende más allá del payload');
    }

    const segments = [];
    let end = 0;
    for (let i = 0; i < tocCount; i++) {
      const base = tocOffset + i * TOC_ENTRY_SIZE;
      const type = bytes[base];
      if (type < 1 || type > 7) {
        throw new DisasmError('tipo de segmento desconocido: 0x' + type.toString(16));
      }
      const flags = bytes[base + 1];
      if ((flags & ~0x0f) !== 0) {
        throw new DisasmError('flags de segmento desconocidos: 0x' + flags.toString(16));
      }
      const vaddr = u16(bytes, base + 2);
      const fileOffset = u32(bytes, base + 4) >>> 0;
      const size = u16(bytes, base + 8);
      const memSize = u16(bytes, base + 10);
      const reserved = u32(bytes, base + 12);
      if (reserved !== 0) {
        throw new DisasmError('campos reservados de TOC no nulos');
      }
      if (fileOffset < tocEnd || fileOffset + size > payloadSize) {
        throw new DisasmError('rango de archivo fuera del payload en TOC[' + i + ']');
      }
      if (EXECUTABLE.has(type)) {
        if (size === 0 || size > memSize) {
          throw new DisasmError('segmento ejecutable truncado en TOC[' + i + ']');
        }
        end = Math.max(end, vaddr + memSize);
      }
      segments.push({ type, vaddr, fileOffset, size });
    }

    const code = new Uint8Array(end);
    for (const segment of segments) {
      if (!EXECUTABLE.has(segment.type)) {
        continue;
      }
      code.set(bytes.subarray(segment.fileOffset, segment.fileOffset + segment.size), segment.vaddr);
    }
    return { entryPoint, code };
  }

  function decodeAt(code, address) {
    const opcode = code[address];
    const size = SIZES[opcode] || 0;
    if (size === 0) {
      return null;
    }
    if (address + size > code.length) {
      return {
        mnemonic: '.byte',
        operands: [hex(opcode, 2)],
        flow: 'halt',
        diagnostics: ['instrucción truncada'],
        size: 1,
      };
    }
    const diagnostics = [];
    const bytes = Array.from(code.subarray(address, address + size));
    const gpr = value => {
      if (value > 7) {
        diagnostics.push('registro no válido R' + value);
      }
      return registerName(value);
    };
    const packed = () => {
      const value = bytes[1];
      return [gpr((value >> 4) & 0x0f), gpr(value & 0x0f)];
    };

    switch (opcode) {
      case 0x00:
        return { mnemonic: 'LI', operands: [gpr(bytes[1]), hex(u16(bytes, 2), 4)], flow: 'next' };
      case 0x01:
      case 0x20:
      case 0x21:
      case 0x22:
      case 0x23:
      case 0x24:
      case 0x28:
      case 0x29:
      case 0x2a:
      case 0x2c:
      case 0x2d:
      case 0x2e:
      case 0x30:
      case 0x31:
        return { mnemonic: OPCODES[opcode], operands: packed(), flow: 'next' };
      case 0x08:
      case 0x09:
      case 0x0a:
      case 0x0b: {
        const operands = packed();
        return {
          mnemonic: OPCODES[opcode],
          operands: [operands[0], '[' + operands[1] + ']'],
          flow: 'next',
        };
      }
      case 0x02:
      case 0x03:
      case 0x04:
      case 0x05:
        return {
          mnemonic: OPCODES[opcode],
          operands: [gpr(bytes[1]), '[' + hex(u16(bytes, 2), 4) + ']'],
          flow: 'next',
        };
      case 0x06:
      case 0x07:
        return {
          mnemonic: OPCODES[opcode],
          operands: [hex(u16(bytes, 1), 4), hex(u16(bytes, 3), 4), hex(u16(bytes, 5), 4)],
          flow: 'next',
        };
      case 0x2b:
        return { mnemonic: 'NOT', operands: [gpr(bytes[1] & 0x0f)], flow: 'next' };
      case 0x40:
      case 0x41:
      case 0x42:
      case 0x43:
      case 0x44:
      case 0x48: {
        const raw = u16(bytes, 1);
        const signed = raw & 0x8000 ? raw - 0x10000 : raw;
        const target = address + size + signed;
        const flow = opcode === 0x40 ? 'jump' : opcode === 0x48 ? 'call' : 'branch';
        return { mnemonic: OPCODES[opcode], operands: [hex(target, 4)], flow, target };
      }
      case 0x49:
        return { mnemonic: 'RET', operands: [], flow: 'return' };
      case 0x60:
        return { mnemonic: 'HOST', operands: [], flow: 'next' };
      case 0x68:
        return { mnemonic: 'HALT', operands: [], flow: 'halt' };
      case 0x69:
        return { mnemonic: 'TRAP', operands: [hex(bytes[1], 2)], flow: 'halt' };
      default:
        return null;
    }
  }

  /**
   * Decodifica el rango de usuario de un `.flow` v2.
   * @param {Uint8Array} bytes
   * @param {{userStart?: number}} [options]
   */
  function decodeFlow(bytes, options) {
    const opts = options || {};
    const { entryPoint, code } = readCode(bytes);
    const end = code.length;
    let start;
    if (typeof opts.userStart === 'number') {
      if (opts.userStart < 0 || opts.userStart > end) {
        throw new DisasmError('userStart fuera del código: ' + opts.userStart);
      }
      start = opts.userStart;
    } else {
      start = end > USER_ORIGIN ? USER_ORIGIN : 0;
    }

    const diagnostics = [];
    const instructions = [];
    if (code.length > 0 && entryPoint >= code.length) {
      diagnostics.push({ address: entryPoint, message: 'entryPoint fuera del código' });
    }

    for (let address = start; address < end;) {
      const decoded = decodeAt(code, address);
      if (decoded === null) {
        const opcode = code[address];
        diagnostics.push({ address, message: 'opcode desconocido ' + hex(opcode, 2) });
        instructions.push({
          address,
          size: 1,
          bytes: [opcode],
          mnemonic: '.byte',
          operands: [hex(opcode, 2)],
          text: '.byte ' + hex(opcode, 2),
          flow: 'next',
        });
        address += 1;
        continue;
      }
      const size = decoded.size || SIZES[code[address]] || 1;
      for (const message of decoded.diagnostics || []) {
        diagnostics.push({ address, message });
      }
      const text = decoded.mnemonic + (decoded.operands.length > 0 ? ' ' + decoded.operands.join(', ') : '');
      instructions.push({
        address,
        size,
        bytes: Array.from(code.subarray(address, address + size)),
        mnemonic: decoded.mnemonic,
        operands: decoded.operands,
        text,
        target: decoded.target,
        flow: decoded.flow,
      });
      if (address + size > end) {
        diagnostics.push({ address, message: 'instrucción truncada al final del código' });
        break;
      }
      address += size;
    }

    const byAddress = new Map();
    for (const instruction of instructions) {
      byAddress.set(instruction.address, instruction);
    }
    const boundaries = new Set([end]);
    for (const instruction of instructions) {
      boundaries.add(instruction.address);
    }
    for (const instruction of instructions) {
      if (typeof instruction.target !== 'number') {
        continue;
      }
      if (instruction.target < 0 || instruction.target >= code.length) {
        diagnostics.push({
          address: instruction.address,
          message: 'salto fuera del código: ' + hex(instruction.target, 4),
        });
      } else if (instruction.target >= start && instruction.target < end && !boundaries.has(instruction.target)) {
        diagnostics.push({
          address: instruction.address,
          message: 'salto a un límite no decodificado: ' + hex(instruction.target, 4),
        });
      }
    }

    const leaders = new Set();
    if (instructions.length > 0) {
      leaders.add(instructions[0].address);
    }
    for (const instruction of instructions) {
      if (typeof instruction.target === 'number' && instruction.target >= start && instruction.target < end) {
        leaders.add(instruction.target);
      }
      const next = instruction.address + instruction.size;
      if (
        next < end &&
        (instruction.flow === 'jump' ||
          instruction.flow === 'branch' ||
          instruction.flow === 'call' ||
          instruction.flow === 'return' ||
          instruction.flow === 'halt')
      ) {
        leaders.add(next);
      }
    }
    const sorted = Array.from(leaders).sort((a, b) => a - b);

    const blocks = [];
    const blockStart = new Map();
    for (let i = 0; i < sorted.length; i++) {
      const blockBegin = sorted[i];
      const blockEnd = i + 1 < sorted.length ? sorted[i + 1] : end;
      const blockInstructions = [];
      for (let address = blockBegin; address < blockEnd;) {
        const instruction = byAddress.get(address);
        if (!instruction) {
          break;
        }
        blockInstructions.push(address);
        address += instruction.size;
      }
      const block = { start: blockBegin, end: blockEnd, instructions: blockInstructions, successors: [], exits: [] };
      blocks.push(block);
      blockStart.set(blockBegin, block);
    }

    for (const block of blocks) {
      const lastAddress = block.instructions[block.instructions.length - 1];
      const last = lastAddress === undefined ? undefined : byAddress.get(lastAddress);
      if (!last) {
        continue;
      }
      const next = last.address + last.size;
      const addTarget = target => {
        if (typeof target !== 'number') {
          return;
        }
        if (blockStart.has(target)) {
          if (!block.successors.includes(target)) {
            block.successors.push(target);
          }
        } else if (!block.exits.includes(target)) {
          block.exits.push(target);
        }
      };
      if (last.flow === 'jump') {
        addTarget(last.target);
      } else if (last.flow === 'branch' || last.flow === 'call') {
        addTarget(last.target);
        if (next < end) {
          addTarget(next);
        }
      } else if (last.flow !== 'return' && last.flow !== 'halt' && next < end) {
        addTarget(next);
      }
    }

    return {
      entryPoint,
      codeLength: code.length,
      userStart: start,
      userEnd: end,
      instructions,
      blocks,
      diagnostics,
    };
  }

  const V3_REGISTERS = [
    'R0',
    'R1',
    'R2',
    'R3',
    'R4',
    'R5',
    'R6',
    'R7',
    'R8',
    'R9',
    'R10',
    'R11',
    'R12',
    'FP',
    'SP',
    'LR',
  ];
  const V3_CONDITIONS = [
    'EQ',
    'NE',
    'CS',
    'CC',
    'MI',
    'PL',
    'VS',
    'VC',
    'HI',
    'LS',
    'GE',
    'LT',
    'GT',
    'LE',
    'ALWAYS',
    'NEVER',
  ];
  const V3_CSRS = {
    0x100: 'STATUS',
    0x101: 'EPC',
    0x102: 'CAUSE',
    0x103: 'BADVADDR',
    0x104: 'TVEC',
    0x105: 'PTBR',
    0x106: 'SCRATCH',
    0x107: 'PIDENT',
    0x108: 'MIDENT',
    0x109: 'FLAGS',
    0x10a: 'COREID',
  };
  const RR = 0;
  const RI = 1;
  const RD = 2;
  const WR = 3;
  const V3_OPCODES = Object.freeze({
    '0:0': { mnemonic: 'MOV', forms: [RR, RI, RD, WR] },
    '0:1': { mnemonic: 'LEA', forms: [RD] },
    '0:2': { mnemonic: 'PUSH', forms: [RR] },
    '0:3': { mnemonic: 'POP', forms: [RR] },
    '1:0': { mnemonic: 'ADD', forms: [RR, RI] },
    '1:1': { mnemonic: 'ADC', forms: [RR, RI] },
    '1:2': { mnemonic: 'SUB', forms: [RR, RI] },
    '1:3': { mnemonic: 'AND', forms: [RR, RI] },
    '1:4': { mnemonic: 'OR', forms: [RR, RI] },
    '1:5': { mnemonic: 'XOR', forms: [RR, RI] },
    '1:6': { mnemonic: 'SHL', forms: [RR, RI] },
    '1:7': { mnemonic: 'SHR', forms: [RR, RI] },
    '1:8': { mnemonic: 'SAR', forms: [RR, RI] },
    '1:9': { mnemonic: 'MUL', forms: [RR, RI] },
    '1:10': { mnemonic: 'DIV', forms: [RR, RI] },
    '1:11': { mnemonic: 'DIVU', forms: [RR, RI] },
    '1:12': { mnemonic: 'MOD', forms: [RR, RI] },
    '1:13': { mnemonic: 'MODU', forms: [RR, RI] },
    '1:14': { mnemonic: 'CMP', forms: [RR, RI] },
    '1:15': { mnemonic: 'TEST', forms: [RR, RI] },
    '2:0': { mnemonic: 'JMP', forms: [RR, RI] },
    '2:1': { mnemonic: 'JCC', forms: [RI] },
    '2:2': { mnemonic: 'CALL', forms: [RR, RI] },
    '2:3': { mnemonic: 'RET', forms: [RR] },
    '2:4': { mnemonic: 'ECALL', forms: [RR] },
    '2:5': { mnemonic: 'ERET', forms: [RR] },
    '2:6': { mnemonic: 'HALT', forms: [RR] },
    '2:7': { mnemonic: 'BREAK', forms: [RR] },
    '2:8': { mnemonic: 'NOP', forms: [RR] },
    '2:9': { mnemonic: 'LR.D', forms: [RD] },
    '2:10': { mnemonic: 'SC.D', forms: [WR], usesRs: true },
    '2:11': { mnemonic: 'AMOADD.D', forms: [WR], usesRs: true },
    '2:12': { mnemonic: 'AMOSWAP.D', forms: [WR], usesRs: true },
    '2:13': { mnemonic: 'AMOAND.D', forms: [WR], usesRs: true },
    '2:14': { mnemonic: 'AMOOR.D', forms: [WR], usesRs: true },
    '3:0': { mnemonic: 'HOST', forms: [RR] },
    '3:1': { mnemonic: 'RDCYCLE', forms: [RR] },
    '3:2': { mnemonic: 'RDTIME', forms: [RR] },
    '3:3': { mnemonic: 'CSRRW', forms: [RI] },
    '3:4': { mnemonic: 'CSRRS', forms: [RI] },
    '3:5': { mnemonic: 'CSRRC', forms: [RI] },
    '3:6': { mnemonic: 'CSRR', forms: [RI] },
    '3:7': { mnemonic: 'CSRW', forms: [RI] },
    '3:8': { mnemonic: 'SFENCE.VMA', forms: [RR] },
    '3:9': { mnemonic: 'FENCE', forms: [RR] },
    '3:10': { mnemonic: 'LR.W', forms: [RD] },
    '3:11': { mnemonic: 'SC.W', forms: [WR], usesRs: true },
    '3:12': { mnemonic: 'AMOADD.W', forms: [WR], usesRs: true },
    '3:13': { mnemonic: 'AMOSWAP.W', forms: [WR], usesRs: true },
    '3:14': { mnemonic: 'AMOAND.W', forms: [WR], usesRs: true },
    '3:15': { mnemonic: 'AMOOR.W', forms: [WR], usesRs: true },
  });

  function isFlow32(bytes) {
    if (!bytes || bytes.length < 7) {
      return false;
    }
    return (
      bytes[0] === 0x46 &&
      bytes[1] === 0x4c &&
      bytes[2] === 0x4f &&
      bytes[3] === 0x57 &&
      bytes[4] === 0x52 &&
      bytes[5] === 0x4f &&
      bytes[6] === 0x4d
    );
  }

  function readFlow32(bytes) {
    if (!isFlow32(bytes) || bytes.length < 80) {
      throw new DisasmError('FLOWROM truncado o magic inválido');
    }
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    const formatVersion = view.getUint16(8, true);
    if (formatVersion !== 4) {
      throw new DisasmError('formatVersion FLOWROM no soportado: ' + formatVersion);
    }
    const romSize = view.getUint32(20, true);
    const resetVector = view.getUint32(24, true);
    const tocOffset = view.getUint32(28, true);
    const tocCount = view.getUint16(32, true);
    if (bytes.length < romSize || tocOffset + tocCount * 64 > romSize) {
      throw new DisasmError('TOC FLOWROM fuera de la ROM');
    }
    const programs = [];
    for (let i = 0; i < tocCount; i++) {
      const base = tocOffset + i * 64;
      const type = bytes[base];
      const size = view.getUint32(base + 8, true);
      const offset = view.getUint32(base + 4, true);
      const loadAddress = view.getUint32(base + 12, true);
      const entryPoint = view.getUint32(base + 16, true);
      if (type !== 4) {
        continue;
      }
      const segment = bytes.subarray(offset, offset + size);
      if (segment.length < 32 || String.fromCharCode(segment[0], segment[1], segment[2], segment[3]) !== 'PRG3') {
        throw new DisasmError('PROGRAM sin cabecera PRG3');
      }
      const pview = new DataView(segment.buffer, segment.byteOffset, segment.byteLength);
      const codeOffset = pview.getUint32(4, true);
      const codeEnd = pview.getUint32(8, true);
      if (codeOffset < 32 || codeEnd <= codeOffset || codeEnd > segment.length) {
        throw new DisasmError('rango de código PRG3 inválido');
      }
      programs.push({
        entryPoint,
        base: (loadAddress + codeOffset) >>> 0,
        code: segment.subarray(codeOffset, codeEnd),
      });
    }
    return { resetVector, romSize, programs };
  }

  function v3Register(index) {
    if (index >= 0 && index < V3_REGISTERS.length) {
      return V3_REGISTERS[index];
    }
    return 'R?(' + index + ')';
  }

  function v3MemoryOperand(base, index, indexed, disp) {
    const parts = [v3Register(base)];
    if (indexed) {
      parts.push(v3Register(index));
    }
    const unsigned = disp >>> 0;
    if (unsigned !== 0 || parts.length === 1) {
      parts.push('0x' + unsigned.toString(16).toUpperCase().padStart(8, '0'));
    }
    return '[' + parts.join(' + ') + ']';
  }

  function decodeV3At(code, offset, pc) {
    if (offset >= code.length) {
      return null;
    }
    const b0 = code[offset];
    const family = (b0 >>> 6) & 3;
    const operation = (b0 >>> 2) & 15;
    const form = b0 & 3;
    const def = V3_OPCODES[family + ':' + operation];
    if (!def) {
      return { error: 'opcode v3 desconocido' };
    }
    if (!def.forms.includes(form)) {
      return { error: def.mnemonic + ' no soporta la forma ' + form };
    }
    const size = form === RR ? 3 : 7;
    if (offset + size > code.length) {
      return { error: 'instrucción v3 truncada', size };
    }
    const descriptor = code[offset + 1] | (code[offset + 2] << 8);
    if ((descriptor & 1) !== 0) {
      return { error: 'bit reservado del descriptor v3 activo' };
    }
    const rd = (descriptor >>> 12) & 15;
    const rs = (descriptor >>> 8) & 15;
    const base = (descriptor >>> 4) & 15;
    const indexed = ((descriptor >>> 3) & 1) === 1;
    const sizeCode = (descriptor >>> 1) & 3;
    if (sizeCode === 3) {
      return { error: 'tamaño v3 reservado (11)' };
    }
    const memoryForm = form === RD || form === WR;
    if (!memoryForm && (base !== 0 || indexed)) {
      return { error: 'base/idx deben ser cero fuera de formas de memoria' };
    }
    if (memoryForm && !indexed && rs !== 0 && !def.usesRs) {
      return { error: 'rs debe ser cero si idx=0' };
    }
    if (memoryForm && indexed && def.usesRs) {
      return { error: def.mnemonic + ' no acepta registro índice' };
    }
    const immediate =
      size === 7 ? code[offset + 3] | (code[offset + 4] << 8) | (code[offset + 5] << 16) | (code[offset + 6] << 24) : 0;
    const unsignedImm = immediate >>> 0;
    const signedImm = immediate | 0;
    const mnemonic = def.mnemonic;
    const operands = [];
    let flow = 'next';
    let target;
    const memory = () => v3MemoryOperand(base, rs, indexed, immediate);
    const movSuffix = mnemonic === 'MOV' ? (sizeCode === 0 ? '.B' : sizeCode === 1 ? '.H' : '') : '';
    const branchTarget = () => (pc + size + signedImm) >>> 0;
    const register = index => v3Register(index);

    if (mnemonic === 'MOV') {
      if (form === RI && sizeCode !== 2) {
        return { error: 'MOV inmediato requiere size 32' };
      }
      if (form === RR) {
        operands.push(register(rd), register(rs));
      } else if (form === RI) {
        operands.push(register(rd), '0x' + unsignedImm.toString(16).toUpperCase().padStart(8, '0'));
      } else if (form === RD) {
        operands.push(register(rd), memory());
      } else {
        operands.push(memory(), register(rd));
      }
    } else if (mnemonic === 'LEA') {
      operands.push(register(rd), memory());
    } else if (mnemonic === 'PUSH') {
      if (sizeCode !== 2) {
        return { error: 'PUSH requiere size 32' };
      }
      operands.push(register(rs));
    } else if (mnemonic === 'POP') {
      if (sizeCode !== 2) {
        return { error: 'POP requiere size 32' };
      }
      operands.push(register(rd));
    } else if (mnemonic === 'JMP' || mnemonic === 'CALL') {
      if (form === RR) {
        operands.push(register(rs));
        flow = mnemonic === 'JMP' ? 'jump' : 'call';
      } else {
        target = branchTarget();
        operands.push('0x' + target.toString(16).toUpperCase().padStart(8, '0'));
        flow = mnemonic === 'JMP' ? 'jump' : 'call';
      }
    } else if (mnemonic === 'JCC') {
      if (rd !== 0) {
        return { error: 'JCC reserva rd' };
      }
      target = branchTarget();
      const condition = V3_CONDITIONS[rs] || String(rs);
      operands.push(condition, '0x' + target.toString(16).toUpperCase().padStart(8, '0'));
      flow = 'branch';
    } else if (mnemonic === 'RET' || mnemonic === 'ERET') {
      flow = 'return';
    } else if (mnemonic === 'HALT') {
      flow = 'halt';
    } else if (mnemonic === 'BREAK') {
      flow = 'halt';
    } else if (
      mnemonic === 'ECALL' ||
      mnemonic === 'NOP' ||
      mnemonic === 'HOST' ||
      mnemonic === 'SFENCE.VMA' ||
      mnemonic === 'FENCE'
    ) {
      // sin operandos
    } else if (mnemonic === 'RDCYCLE' || mnemonic === 'RDTIME') {
      if (rd === rs) {
        return { error: mnemonic + ' requiere rd != rs' };
      }
      operands.push(register(rd), register(rs));
    } else if (mnemonic.startsWith('CSR')) {
      if (unsignedImm >>> 12 !== 0) {
        return { error: 'CSR inmediato con bits altos no nulos' };
      }
      const csr = unsignedImm & 0xfff;
      if (!(csr in V3_CSRS)) {
        return { error: 'CSR desconocido: 0x' + csr.toString(16) };
      }
      const csrName = V3_CSRS[csr] + ' (0x' + csr.toString(16).toUpperCase() + ')';
      if (mnemonic === 'CSRR') {
        operands.push(register(rd), csrName);
      } else if (mnemonic === 'CSRW') {
        operands.push(csrName, register(rs));
      } else {
        operands.push(register(rd), csrName, register(rs));
      }
    } else if (mnemonic.startsWith('LR.')) {
      if (sizeCode !== 2) {
        return { error: mnemonic + ' requiere size 32' };
      }
      if (mnemonic === 'LR.D' && ((rd & 1) !== 0 || rd === 15)) {
        return { error: 'LR.D requiere par par en Rd' };
      }
      operands.push(register(rd), memory());
    } else if (mnemonic.startsWith('SC.') || mnemonic.startsWith('AMO')) {
      if (sizeCode !== 2) {
        return { error: mnemonic + ' requiere size 32' };
      }
      if (mnemonic.endsWith('.D')) {
        if (mnemonic !== 'SC.D' && ((rd & 1) !== 0 || rd === 15)) {
          return { error: mnemonic + ' requiere par par en Rd' };
        }
        if ((rs & 1) !== 0 || rs === 15) {
          return { error: mnemonic + ' requiere par par en Rs' };
        }
      }
      operands.push(register(rd), register(rs), memory());
    } else if (family === 1) {
      if (sizeCode !== 2) {
        return { error: mnemonic + ' requiere size 32' };
      }
      if (form === RI) {
        operands.push(register(rd), '0x' + unsignedImm.toString(16).toUpperCase().padStart(8, '0'));
      } else {
        operands.push(register(rd), register(rs));
      }
    } else {
      return { error: 'opcode v3 sin decodificador: ' + mnemonic };
    }

    const text = mnemonic + movSuffix + (operands.length > 0 ? ' ' + operands.join(', ') : '');
    return {
      mnemonic: mnemonic + movSuffix,
      operands,
      text,
      flow,
      target,
      size,
      bytes: Array.from(code.subarray(offset, offset + size)),
    };
  }

  function buildV3Program(program, instructions) {
    const end = program.base + program.code.length;
    const start = program.base;
    const byAddress = new Map();
    for (const instruction of instructions) {
      if (instruction.address >= start && instruction.address < end) {
        byAddress.set(instruction.address, instruction);
      }
    }
    const boundaries = new Set([end]);
    for (const address of byAddress.keys()) {
      boundaries.add(address);
    }
    const leaders = new Set();
    if (byAddress.size > 0) {
      leaders.add(Math.min(...byAddress.keys()));
    }
    for (const instruction of instructions) {
      if (instruction.address < start || instruction.address >= end) {
        continue;
      }
      if (typeof instruction.target === 'number' && instruction.target >= start && instruction.target < end) {
        leaders.add(instruction.target);
      }
      const next = instruction.address + instruction.size;
      if (
        next < end &&
        (instruction.flow === 'jump' ||
          instruction.flow === 'branch' ||
          instruction.flow === 'call' ||
          instruction.flow === 'return' ||
          instruction.flow === 'halt')
      ) {
        leaders.add(next);
      }
    }
    const sorted = Array.from(leaders).sort((a, b) => a - b);
    const blocks = [];
    const blockStart = new Map();
    for (let i = 0; i < sorted.length; i++) {
      const blockBegin = sorted[i];
      const blockEnd = i + 1 < sorted.length ? sorted[i + 1] : end;
      const blockInstructions = [];
      for (let address = blockBegin; address < blockEnd;) {
        const instruction = byAddress.get(address);
        if (!instruction) {
          break;
        }
        blockInstructions.push(address);
        address += instruction.size;
      }
      const block = { start: blockBegin, end: blockEnd, instructions: blockInstructions, successors: [], exits: [] };
      blocks.push(block);
      blockStart.set(blockBegin, block);
    }
    for (const block of blocks) {
      const lastAddress = block.instructions[block.instructions.length - 1];
      const last = lastAddress === undefined ? undefined : byAddress.get(lastAddress);
      if (!last) {
        continue;
      }
      const next = last.address + last.size;
      const addTarget = target => {
        if (typeof target !== 'number') {
          return;
        }
        if (blockStart.has(target)) {
          if (!block.successors.includes(target)) {
            block.successors.push(target);
          }
        } else if (!block.exits.includes(target)) {
          block.exits.push(target);
        }
      };
      if (last.flow === 'jump') {
        addTarget(last.target);
      } else if (last.flow === 'branch' || last.flow === 'call') {
        addTarget(last.target);
        if (next < end) {
          addTarget(next);
        }
      } else if (last.flow !== 'return' && last.flow !== 'halt' && next < end) {
        addTarget(next);
      }
    }
    return blocks;
  }

  function decodeFlow32(bytes) {
    const { resetVector, romSize, programs } = readFlow32(bytes);
    const diagnostics = [];
    const instructions = [];
    const blocks = [];
    for (const program of programs) {
      const end = program.base + program.code.length;
      for (let offset = 0; offset < program.code.length;) {
        const address = program.base + offset;
        const decoded = decodeV3At(program.code, offset, address);
        if (!decoded) {
          break;
        }
        if (decoded.error) {
          const opcode = program.code[offset];
          diagnostics.push({ address, message: decoded.error });
          instructions.push({
            address,
            size: 1,
            bytes: [opcode],
            mnemonic: '.byte',
            operands: [hex(opcode, 2)],
            text: '.byte ' + hex(opcode, 2),
            flow: 'next',
          });
          offset += 1;
          continue;
        }
        const size = decoded.size;
        instructions.push({
          address,
          size,
          bytes: decoded.bytes,
          mnemonic: decoded.mnemonic,
          operands: decoded.operands,
          text: decoded.text,
          target: decoded.target,
          flow: decoded.flow,
        });
        if (typeof decoded.target === 'number' && (decoded.target < program.base || decoded.target >= end)) {
          diagnostics.push({
            address,
            message: 'salto fuera del programa: ' + hex(decoded.target, 8),
          });
        }
        offset += size;
      }
      blocks.push(...buildV3Program(program, instructions));
    }
    return {
      formatVersion: 4,
      resetVector,
      codeLength: instructions.reduce((sum, instruction) => sum + instruction.size, 0),
      romSize,
      programs,
      instructions,
      blocks,
      diagnostics,
    };
  }

  function decode(bytes, options) {
    if (isFlow32(bytes)) {
      return decodeFlow32(bytes);
    }
    return decodeFlow(bytes, options);
  }

  /** Listado legible equivalente al de `iflow-dis`. */
  function formatListing(result) {
    const v4 = result.formatVersion === 4;
    const addr = value => hex(value, v4 ? 8 : 4);
    const lines = [];
    if (v4) {
      lines.push(
        '; FLOWROM v4, reset ' +
          addr(result.resetVector) +
          ', ROM ' +
          result.romSize +
          ' bytes, programs ' +
          result.programs.length
      );
    } else {
      lines.push(
        '; entry ' +
          addr(result.entryPoint) +
          ', code ' +
          result.codeLength +
          ' bytes, user ' +
          addr(result.userStart) +
          '..' +
          addr(result.userEnd)
      );
    }
    lines.push('');
    for (const instruction of result.instructions) {
      const bytes = instruction.bytes.map(b => b.toString(16).toUpperCase().padStart(2, '0')).join(' ');
      lines.push(addr(instruction.address) + '  ' + bytes.padEnd(24, ' ') + '  ' + instruction.text);
    }
    lines.push('');
    lines.push('; CFG');
    for (const block of result.blocks) {
      const successors = block.successors.length > 0 ? block.successors.map(a => addr(a)).join(', ') : '—';
      const exits = block.exits.length > 0 ? ' exits ' + block.exits.map(a => addr(a)).join(', ') : '';
      lines.push(addr(block.start) + '..' + addr(block.end) + '  → ' + successors + exits);
    }
    if (result.diagnostics.length > 0) {
      lines.push('');
      lines.push('; diagnósticos');
      for (const diagnostic of result.diagnostics) {
        lines.push(addr(diagnostic.address) + '  ' + diagnostic.message);
      }
    }
    return lines.join('\n') + '\n';
  }

  global.Suite = global.Suite || {};
  global.Suite.disasm = {
    DisasmError,
    OPCODES,
    SIZES,
    V3_OPCODES,
    decode,
    decodeFlow32,
    formatListing,
    readCode,
  };
})(window || this);
