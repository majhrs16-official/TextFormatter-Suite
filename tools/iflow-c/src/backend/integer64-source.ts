/**
 * C source of the private 64-bit integer helpers in libiflow.
 *
 * The source is compiled with the normal frontend, lowering and backend. It
 * deliberately avoids 64-bit `*`, `/` and `%` operators so selecting these
 * routines never creates a recursive dependency on themselves; multiplication
 * is shift-add and division is restoring. The backend maps the internal
 * `__iflow_*` names to the private `$iflow$*` symbols.
 *
 * A zero divisor executes a 32-bit `DIVU` with a zero divisor, preserving the
 * `DIVIDE_BY_ZERO` trap of the ISA instead of inventing a result.
 */

export const INTEGER64_SOURCE = `
typedef unsigned long long u64;
typedef long long s64;

u64 __iflow_mul64(u64 left, u64 right) {
  u64 result = 0;
  unsigned int count = 64;
  while (count > 0) {
    if ((right & 1ULL) != 0) {
      result += left;
    }
    left <<= 1;
    right >>= 1;
    count--;
  }
  return result;
}

u64 __iflow_udiv64(u64 dividend, u64 divisor) {
  if (divisor == 0ULL) {
    volatile unsigned int zero = 0;
    return (u64)(1u / zero);
  }
  u64 quotient = 0;
  u64 remainder = 0;
  unsigned int count = 64;
  while (count > 0) {
    u64 high = dividend >> 63;
    dividend <<= 1;
    remainder = (remainder << 1) | high;
    quotient <<= 1;
    if (remainder >= divisor) {
      remainder -= divisor;
      quotient |= 1ULL;
    }
    count--;
  }
  return quotient;
}

u64 __iflow_umod64(u64 dividend, u64 divisor) {
  u64 quotient = __iflow_udiv64(dividend, divisor);
  return dividend - __iflow_mul64(quotient, divisor);
}

s64 __iflow_div64(s64 dividend, s64 divisor) {
  int negative = 0;
  u64 left = (u64)dividend;
  u64 right = (u64)divisor;
  if (dividend < 0) {
    left = 0ULL - left;
    negative = 1;
  }
  if (divisor < 0) {
    right = 0ULL - right;
    negative = 1 - negative;
  }
  u64 result = __iflow_udiv64(left, right);
  if (negative != 0) {
    result = 0ULL - result;
  }
  return (s64)result;
}

s64 __iflow_mod64(s64 dividend, s64 divisor) {
  int negative = 0;
  u64 left = (u64)dividend;
  u64 right = (u64)divisor;
  if (dividend < 0) {
    left = 0ULL - left;
    negative = 1;
  }
  if (divisor < 0) {
    right = 0ULL - right;
  }
  u64 result = __iflow_umod64(left, right);
  if (negative != 0) {
    result = 0ULL - result;
  }
  return (s64)result;
}
`;
