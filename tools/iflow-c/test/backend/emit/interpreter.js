'use strict';
/**
 * Minimal iFlow-32 ISA v3 interpreter for the emitter tests.
 *
 * The v3 assembler validates encodings and ROM layout but not behaviour, so the
 * private 64-bit helpers are executed here and compared against BigInt
 * arithmetic. Only the instruction subset emitted by those helpers is
 * implemented; any other instruction fails loudly instead of being ignored, so
 * a new sequence cannot silently pass the test.
 */

const SENTINEL = 0xFFFFFFF0;
const STACK_BASE = 0x00100000;
const MASK32 = 0xFFFFFFFF;
const INT32_MIN = 0x80000000;

class IsaTrap extends Error {
  constructor(code) {
    super(code);
    this.name = 'IsaTrap';
    this.code = code;
  }
}

function u32(value) {
  return value >>> 0;
}

function s32(value) {
  return value | 0;
}

function parseProgram(text) {
  const labels = new Map();
  const code = [];
  for (const raw of text.split('\n')) {
    const comment = raw.indexOf(';');
    const line = (comment >= 0 ? raw.slice(0, comment) : raw).trim();
    if (line.length === 0 || line.startsWith(';') || line.startsWith('.')) {
      continue;
    }
    let rest = line;
    const colon = rest.indexOf(':');
    if (colon >= 0) {
      const label = rest.slice(0, colon).trim();
      if (label.length > 0) {
        labels.set(label, code.length);
      }
      rest = rest.slice(colon + 1).trim();
      if (rest.length === 0) {
        continue;
      }
    }
    code.push(rest);
  }
  return { labels, code };
}

function runFunction(program, name, args, options = {}) {
  const maxSteps = options.maxSteps === undefined ? 2000000 : options.maxSteps;
  const memory = new Map(); // byte address -> byte value
  const registers = {
    R0: 0, R1: 0, R2: 0, R3: 0, R4: 0,
    R5: 0, R6: 0, R7: 0, R8: 0, R9: 0, R10: 0, R11: 0, R12: 0,
    SP: STACK_BASE, FP: 0, LR: SENTINEL,
  };
  const flags = { Z: 0, C: 0, N: 0, V: 0 };

  const entry = program.labels.get(name);
  if (entry === undefined) {
    throw new Error(`unknown function '${name}'`);
  }

  function reg(name_) {
    if (!(name_ in registers)) {
      throw new Error(`unknown register '${name_}'`);
    }
    return u32(registers[name_]);
  }

  function set(name_, value) {
    if (!(name_ in registers)) {
      throw new Error(`unknown register '${name_}'`);
    }
    registers[name_] = u32(value);
  }

  function address(operand) {
    const match = /^\[(R\d+|FP|SP|LR)(?:\s*([+-])\s*(\d+))?\]$/.exec(operand);
    if (!match) {
      throw new Error(`unsupported address '${operand}'`);
    }
    const base = reg(match[1]);
    if (match[2] === undefined) {
      return base;
    }
    const offset = Number(match[3]);
    return u32(match[2] === '+' ? base + offset : base - offset);
  }

  function readByte(address_) {
    return memory.get(address_) || 0;
  }

  function writeByte(address_, value) {
    memory.set(address_, value & 0xFF);
  }

  function readHalf(address_) {
    if (address_ % 2 !== 0) {
      throw new IsaTrap('ALIGNMENT');
    }
    return readByte(address_) | (readByte(address_ + 1) << 8);
  }

  function writeHalf(address_, value) {
    if (address_ % 2 !== 0) {
      throw new IsaTrap('ALIGNMENT');
    }
    writeByte(address_, value);
    writeByte(address_ + 1, value >>> 8);
  }

  function read(address_) {
    if (address_ % 4 !== 0) {
      throw new IsaTrap('ALIGNMENT');
    }
    return u32(
      readByte(address_)
      | (readByte(address_ + 1) << 8)
      | (readByte(address_ + 2) << 16)
      | (readByte(address_ + 3) << 24),
    );
  }

  function write(address_, value) {
    if (address_ % 4 !== 0) {
      throw new IsaTrap('ALIGNMENT');
    }
    const word = u32(value);
    writeByte(address_, word);
    writeByte(address_ + 1, word >>> 8);
    writeByte(address_ + 2, word >>> 16);
    writeByte(address_ + 3, word >>> 24);
  }

  function readDouble(address_) {
    if (address_ % 8 !== 0) {
      throw new IsaTrap('ALIGNMENT');
    }
    const low = BigInt(read(address_));
    const high = BigInt(read(address_ + 4));
    return low | (high << 32n);
  }

  function writeDouble(address_, value) {
    if (address_ % 8 !== 0) {
      throw new IsaTrap('ALIGNMENT');
    }
    const normalized = BigInt.asUintN(64, value);
    write(address_, Number(normalized & 0xFFFFFFFFn));
    write(address_ + 4, Number((normalized >> 32n) & 0xFFFFFFFFn));
  }

  function pairRegisterName(registerName) {
    const match = /^R(\d+)$/.exec(registerName);
    if (!match) {
      throw new Error(`expected a register pair, got '${registerName}'`);
    }
    const number = Number(match[1]);
    if (number % 2 !== 0 || number > 14) {
      throw new Error(`invalid register pair '${registerName}'`);
    }
    return number;
  }

  function getPair(registerName) {
    const number = pairRegisterName(registerName);
    return BigInt(reg(`R${number}`)) | (BigInt(reg(`R${number + 1}`)) << 32n);
  }

  function setPair(registerName, value) {
    const number = pairRegisterName(registerName);
    const normalized = BigInt.asUintN(64, value);
    set(`R${number}`, Number(normalized & 0xFFFFFFFFn));
    set(`R${number + 1}`, Number((normalized >> 32n) & 0xFFFFFFFFn));
  }

  function operand(text_) {
    if (/^R\d+$/.test(text_) || text_ === 'SP' || text_ === 'FP'
      || text_ === 'LR') {
      return reg(text_);
    }
    if (text_.startsWith('[')) {
      return read(address(text_));
    }
    if (/^0x[0-9A-Fa-f]+$/.test(text_)) {
      return parseInt(text_.slice(2), 16) >>> 0;
    }
    if (/^-?\d+$/.test(text_)) {
      return Number(text_) >>> 0;
    }
    throw new Error(`unsupported operand '${text_}'`);
  }

  function setZN(result) {
    const value = u32(result);
    flags.Z = value === 0 ? 1 : 0;
    flags.N = (value & 0x80000000) !== 0 ? 1 : 0;
  }

  function setAddFlags(left, right, result, carry) {
    setZN(result);
    flags.C = left + right + carry > MASK32 ? 1 : 0;
    flags.V = (~(left ^ right) & (left ^ u32(result)) & 0x80000000) !== 0
      ? 1 : 0;
  }

  function setSubFlags(left, right, result) {
    setZN(result);
    flags.C = left >= right ? 1 : 0;
    flags.V = ((left ^ right) & (left ^ u32(result)) & 0x80000000) !== 0
      ? 1 : 0;
  }

  // ABI: args are 32-bit words in order, written below the initial SP and
  // pushed right to left, exactly like the caller emitted by the backend.
  const base = reg('SP') - args.length * 4;
  args.forEach((word, index) => write(base + index * 4, word));
  set('SP', base);

  let pc = entry;
  let steps = 0;
  while (pc !== SENTINEL) {
    if (pc < 0 || pc >= program.code.length) {
      throw new Error(`program counter out of range: ${pc}`);
    }
    const line = program.code[pc];
    pc += 1;
    steps += 1;
    if (steps > maxSteps) {
      throw new Error(`step limit exceeded in '${name}'`);
    }
    let match;
    if ((match = /^MOV\.B\s+(\[[^\]]+\]),\s*(\w+)$/.exec(line))) {
      writeByte(address(match[1]), reg(match[2]));
      continue;
    }
    if ((match = /^MOV\.B\s+(\w+),\s*(.+)$/.exec(line))) {
      const source = match[2].trim();
      set(
        match[1],
        source.startsWith('[') ? readByte(address(source)) : operand(source),
      );
      continue;
    }
    if ((match = /^MOV\.H\s+(\[[^\]]+\]),\s*(\w+)$/.exec(line))) {
      writeHalf(address(match[1]), reg(match[2]));
      continue;
    }
    if ((match = /^MOV\.H\s+(\w+),\s*(.+)$/.exec(line))) {
      const source = match[2].trim();
      set(
        match[1],
        source.startsWith('[') ? readHalf(address(source)) : operand(source),
      );
      continue;
    }
    if ((match = /^MOV\s+(\[[^\]]+\]),\s*(\w+)$/.exec(line))) {
      write(address(match[1]), reg(match[2]));
      continue;
    }
    if ((match = /^MOV\s+(\w+),\s*(.+)$/.exec(line))) {
      set(match[1], operand(match[2]));
      continue;
    }
    if ((match = /^LEA\s+(\w+),\s*(\[[^\]]+\])$/.exec(line))) {
      set(match[1], address(match[2]));
      continue;
    }
    if ((match = /^PUSH\s+(\w+)$/.exec(line))) {
      set('SP', reg('SP') - 4);
      write(reg('SP'), reg(match[1]));
      continue;
    }
    if ((match = /^POP\s+(\w+)$/.exec(line))) {
      set(match[1], read(reg('SP')));
      set('SP', reg('SP') + 4);
      continue;
    }
    if ((match = /^(LR\.W|SC\.W|AMOADD\.W|AMOSWAP\.W|AMOAND\.W|AMOOR\.W|LR\.D|SC\.D|AMOADD\.D|AMOSWAP\.D|AMOAND\.D|AMOOR\.D)\s+(.+)$/.exec(line))) {
      const mnemonic = match[1];
      const operands = match[2].split(',').map(part => part.trim());
      if (mnemonic.endsWith('.D')) {
        if (mnemonic === 'LR.D') {
          if (operands.length !== 2) {
            throw new Error(`malformed ${line}`);
          }
          setPair(operands[0], readDouble(address(operands[1])));
          continue;
        }
        if (mnemonic === 'SC.D') {
          if (operands.length !== 3) {
            throw new Error(`malformed ${line}`);
          }
          writeDouble(address(operands[2]), getPair(operands[1]));
          set(operands[0], 1);
          continue;
        }
        if (operands.length !== 3) {
          throw new Error(`malformed ${line}`);
        }
        const destination = operands[0];
        const source = getPair(operands[1]);
        const memoryAddress = address(operands[2]);
        const previous = readDouble(memoryAddress);
        let next;
        switch (mnemonic) {
          case 'AMOADD.D':
            next = previous + source;
            break;
          case 'AMOSWAP.D':
            next = source;
            break;
          case 'AMOAND.D':
            next = previous & source;
            break;
          case 'AMOOR.D':
            next = previous | source;
            break;
          default:
            throw new Error(`unsupported atomic '${mnemonic}'`);
        }
        writeDouble(memoryAddress, next);
        setPair(destination, previous);
        continue;
      }
      if (mnemonic === 'LR.W') {
        if (operands.length !== 2) {
          throw new Error(`malformed ${line}`);
        }
        set(operands[0], read(address(operands[1])));
        continue;
      }
      if (mnemonic === 'SC.W') {
        if (operands.length !== 3) {
          throw new Error(`malformed ${line}`);
        }
        const success = operands[0];
        const value = operand(operands[1]);
        write(address(operands[2]), value);
        set(success, 1);
        continue;
      }
      if (operands.length !== 3) {
        throw new Error(`malformed ${line}`);
      }
      const destination = operands[0];
      const source = operand(operands[1]);
      const memoryAddress = address(operands[2]);
      const previous = read(memoryAddress);
      let next;
      switch (mnemonic) {
        case 'AMOADD.W':
          next = previous + source;
          break;
        case 'AMOSWAP.W':
          next = source;
          break;
        case 'AMOAND.W':
          next = previous & source;
          break;
        case 'AMOOR.W':
          next = previous | source;
          break;
        default:
          throw new Error(`unsupported atomic '${mnemonic}'`);
      }
      write(memoryAddress, next);
      set(destination, previous);
      continue;
    }
    if ((match = /^(ADD|ADC|SUB|MUL|AND|OR|XOR|SHL|SHR|SAR|CMP)\s+(\w+),\s*(.+)$/.exec(line))) {
      const operator = match[1];
      const dest = match[2];
      const right = operand(match[3]);
      const left = reg(dest);
      switch (operator) {
        case 'ADD':
          set(dest, left + right);
          setAddFlags(left, right, left + right, 0);
          break;
        case 'ADC':
          set(dest, left + right + flags.C);
          setAddFlags(left, right, left + right + flags.C, flags.C);
          break;
        case 'SUB':
          set(dest, left - right);
          setSubFlags(left, right, left - right);
          break;
        case 'CMP':
          setSubFlags(left, right, left - right);
          break;
        case 'MUL':
          set(dest, left * right);
          setZN(left * right);
          flags.C = 0;
          flags.V = 0;
          break;
        case 'AND':
          set(dest, left & right);
          setZN(left & right);
          flags.C = 0;
          flags.V = 0;
          break;
        case 'OR':
          set(dest, left | right);
          setZN(left | right);
          flags.C = 0;
          flags.V = 0;
          break;
        case 'XOR':
          set(dest, left ^ right);
          setZN(left ^ right);
          flags.C = 0;
          flags.V = 0;
          break;
        case 'SHL': {
          const count = right & 31;
          if (count !== 0) {
            flags.C = (left >>> (32 - count)) & 1;
            set(dest, left << count);
            setZN(left << count);
            flags.V = 0;
          }
          break;
        }
        case 'SHR': {
          const count = right & 31;
          if (count !== 0) {
            flags.C = (left >>> (count - 1)) & 1;
            set(dest, left >>> count);
            setZN(left >>> count);
            flags.V = 0;
          }
          break;
        }
        case 'SAR': {
          const count = right & 31;
          if (count !== 0) {
            flags.C = (s32(left) >>> (count - 1)) & 1;
            set(dest, s32(left) >> count);
            setZN(s32(left) >> count);
            flags.V = 0;
          }
          break;
        }
        default:
          throw new Error(`unsupported operator '${operator}'`);
      }
      continue;
    }
    if ((match = /^(DIVU|DIV|MODU|MOD)\s+(\w+),\s*(\w+)$/.exec(line))) {
      const operator = match[1];
      const dest = match[2];
      const divisor = reg(match[3]);
      const dividend = reg(dest);
      if (divisor === 0) {
        throw new IsaTrap('DIVIDE_BY_ZERO');
      }
      let result;
      if (operator === 'DIVU') {
        result = Math.floor(dividend / divisor);
      } else if (operator === 'MODU') {
        result = dividend % divisor;
      } else if (operator === 'DIV') {
        if (dividend === INT32_MIN && divisor === MASK32) {
          throw new IsaTrap('ARITHMETIC_OVERFLOW');
        }
        result = s32(dividend) / s32(divisor);
      } else {
        if (dividend === INT32_MIN && divisor === MASK32) {
          throw new IsaTrap('ARITHMETIC_OVERFLOW');
        }
        result = s32(dividend) % s32(divisor);
      }
      set(dest, result);
      setZN(result);
      flags.C = 0;
      flags.V = 0;
      continue;
    }
    if ((match = /^(JZ|JNZ|JNE|JB|JHI|JLS|JAE|JLT|JGT|JLE|JGE|JMP)\s+(\S+)$/.exec(line))) {
      const target = program.labels.get(match[2]);
      if (target === undefined) {
        throw new Error(`unknown label '${match[2]}'`);
      }
      const jump = match[1] === 'JMP'
        || (match[1] === 'JZ' && flags.Z === 1)
        || (match[1] === 'JNZ' && flags.Z === 0)
        || (match[1] === 'JNE' && flags.Z === 0)
        || (match[1] === 'JB' && flags.C === 0)
        || (match[1] === 'JHI' && flags.C === 1 && flags.Z === 0)
        || (match[1] === 'JLS' && (flags.C === 0 || flags.Z === 1))
        || (match[1] === 'JAE' && flags.C === 1)
        || (match[1] === 'JLT' && flags.N !== flags.V)
        || (match[1] === 'JGT' && flags.Z === 0 && flags.N === flags.V)
        || (match[1] === 'JLE' && (flags.Z === 1 || flags.N !== flags.V))
        || (match[1] === 'JGE' && flags.N === flags.V);
      if (jump) {
        pc = target;
      }
      continue;
    }
    if ((match = /^CALL\s+(\S+)$/.exec(line))) {
      const target = program.labels.get(match[1]);
      if (target === undefined) {
        throw new Error(`unknown label '${match[1]}'`);
      }
      set('LR', pc);
      pc = target;
      continue;
    }
    if (line === 'FENCE' || line === 'NOP') {
      // The test interpreter executes a single thread in program order, so a
      // full fence is already satisfied.
      continue;
    }
    if (line === 'ECALL') {
      pc = SENTINEL;
      continue;
    }
    if (line === 'RET') {
      pc = reg('LR');
      continue;
    }
    throw new Error(`unsupported instruction '${line}'`);
  }

  return [reg('R0'), reg('R1')];
}

module.exports = {
  IsaTrap,
  parseProgram,
  runFunction,
};
