/**
 * IEEE-754 bit encoding shared by the lowering and emission layers.
 *
 * The compiler does not evaluate floating-point arithmetic here. It only turns
 * a literal or a constant-folded value into the exact little-endian payload
 * that the soft-float runtime will consume.
 */

export type FloatingSize = 4 | 8;

export function encodeFloatBits(value: number, size: FloatingSize): bigint {
  const buffer = new ArrayBuffer(size);
  const view = new DataView(buffer);
  if (size === 4) {
    view.setFloat32(0, value, true);
    return BigInt(view.getUint32(0, true));
  }
  view.setFloat64(0, value, true);
  return view.getBigUint64(0, true);
}

export function encodeFloatBytes(
  value: number,
  size: FloatingSize,
): readonly number[] {
  const bits = encodeFloatBits(value, size);
  const bytes: number[] = [];
  let remaining = bits;
  for (let index = 0; index < size; index += 1) {
    bytes.push(Number(remaining & 0xffn));
    remaining >>= 8n;
  }
  return bytes;
}
