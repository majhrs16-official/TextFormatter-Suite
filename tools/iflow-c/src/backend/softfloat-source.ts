/**
 * Integer-only soft-float runtime compiled by iflow-c itself.
 *
 * The source is deliberately freestanding C11: no floating types, no libc and
 * no 64-bit multiply or divide operators. Binary32 and binary64 values share a
 * normalized 64-bit significand (`sig` in [2^63, 2^64)) and an unbiased
 * exponent such that value = sig * 2^(exp - 63). Arithmetic keeps enough bits
 * for round-to-nearest-even packing, including subnormals, infinities and NaN.
 */

export const SOFTFLOAT_SOURCE = `
struct __iflow_sf_value {
  int cls;
  int sign;
  int exp;
  unsigned long long sig;
  int sticky;
};

struct __iflow_sf_u128 {
  unsigned long long lo;
  unsigned long long hi;
};

int __iflow_sf_msb64(unsigned long long x) {
  int n = 63;
  while ((x & 0x8000000000000000ULL) == 0) {
    x = x << 1;
    n = n - 1;
  }
  return n;
}

struct __iflow_sf_value __iflow_sf_zero(int sign) {
  struct __iflow_sf_value v;
  v.cls = 0;
  v.sign = sign;
  v.exp = 0;
  v.sig = 0;
  v.sticky = 0;
  return v;
}

struct __iflow_sf_value __iflow_sf_inf(int sign) {
  struct __iflow_sf_value v;
  v.cls = 2;
  v.sign = sign;
  v.exp = 0;
  v.sig = 0;
  v.sticky = 0;
  return v;
}

struct __iflow_sf_value __iflow_sf_nan(void) {
  struct __iflow_sf_value v;
  v.cls = 3;
  v.sign = 0;
  v.exp = 0;
  v.sig = 0;
  v.sticky = 0;
  return v;
}

struct __iflow_sf_value __iflow_sf_from_f32(unsigned int bits) {
  struct __iflow_sf_value v;
  unsigned int sign = bits >> 31;
  unsigned int ef = (bits >> 23) & 0xFFu;
  unsigned int frac = bits & 0x7FFFFFu;
  v.sign = (int)sign;
  v.exp = 0;
  v.sig = 0;
  v.sticky = 0;
  v.cls = 1;
  if (ef == 0xFFu) {
    if (frac == 0) return __iflow_sf_inf((int)sign);
    return __iflow_sf_nan();
  }
  if (ef == 0) {
    if (frac == 0) return __iflow_sf_zero((int)sign);
    int h = 22;
    while (((frac >> h) & 1u) == 0) h = h - 1;
    v.sig = (unsigned long long)frac << (63 - h);
    v.exp = h - 149;
    return v;
  }
  v.sig = ((unsigned long long)(frac | 0x800000u)) << 40;
  v.exp = (int)ef - 127;
  return v;
}

struct __iflow_sf_value __iflow_sf_from_f64(unsigned long long bits) {
  struct __iflow_sf_value v;
  unsigned long long sign = bits >> 63;
  unsigned long long ef = (bits >> 52) & 0x7FFULL;
  unsigned long long frac = bits & 0xFFFFFFFFFFFFFULL;
  v.sign = (int)sign;
  v.exp = 0;
  v.sig = 0;
  v.sticky = 0;
  v.cls = 1;
  if (ef == 0x7FFULL) {
    if (frac == 0) return __iflow_sf_inf((int)sign);
    return __iflow_sf_nan();
  }
  if (ef == 0) {
    if (frac == 0) return __iflow_sf_zero((int)sign);
    int h = 51;
    while (((frac >> h) & 1ULL) == 0) h = h - 1;
    v.sig = frac << (63 - h);
    v.exp = h - 1074;
    return v;
  }
  v.sig = (frac | 0x0010000000000000ULL) << 11;
  v.exp = (int)ef - 1023;
  return v;
}

unsigned int __iflow_sf_pack_f32(
  int sign,
  int exp,
  unsigned long long sig,
  int sticky
) {
  unsigned int s = sign ? 0x80000000u : 0u;
  if (sig == 0) return s;
  if (exp >= -126) {
    if (exp > 127) return s | 0x7F800000u;
    unsigned long long q = sig >> 40;
    unsigned long long rem = sig & 0xFFFFFFFFFFULL;
    unsigned long long half = 0x8000000000ULL;
    if (rem > half || (rem == half && (((q & 1ULL) != 0) || sticky != 0))) {
      q = q + 1;
    }
    if (q == 0x1000000ULL) {
      q = q >> 1;
      exp = exp + 1;
      if (exp > 127) return s | 0x7F800000u;
    }
    return s | (((unsigned int)(exp + 127)) << 23)
      | ((unsigned int)q & 0x7FFFFFu);
  }
  int shift = 40 + (-126 - exp);
  unsigned long long q = 0;
  if (shift < 64) {
    q = sig >> shift;
    unsigned long long rem = sig & ((1ULL << shift) - 1ULL);
    unsigned long long half = 1ULL << (shift - 1);
    if (rem > half || (rem == half && (((q & 1ULL) != 0) || sticky != 0))) {
      q = q + 1;
    }
  } else if (shift == 64) {
    unsigned long long half = 0x8000000000000000ULL;
    if (sig > half || (sig == half && sticky != 0)) q = 1;
  }
  return s | (unsigned int)q;
}

unsigned long long __iflow_sf_pack_f64(
  int sign,
  int exp,
  unsigned long long sig,
  int sticky
) {
  unsigned long long s = sign ? 0x8000000000000000ULL : 0ULL;
  if (sig == 0) return s;
  if (exp >= -1022) {
    if (exp > 1023) return s | 0x7FF0000000000000ULL;
    unsigned long long q = sig >> 11;
    unsigned long long rem = sig & 0x7FFULL;
    unsigned long long half = 0x400ULL;
    if (rem > half || (rem == half && (((q & 1ULL) != 0) || sticky != 0))) {
      q = q + 1;
    }
    if (q == 0x20000000000000ULL) {
      q = q >> 1;
      exp = exp + 1;
      if (exp > 1023) return s | 0x7FF0000000000000ULL;
    }
    return s | (((unsigned long long)(exp + 1023)) << 52)
      | (q & 0xFFFFFFFFFFFFFULL);
  }
  int shift = 11 + (-1022 - exp);
  unsigned long long q = 0;
  if (shift < 64) {
    q = sig >> shift;
    unsigned long long rem = sig & ((1ULL << shift) - 1ULL);
    unsigned long long half = 1ULL << (shift - 1);
    if (rem > half || (rem == half && (((q & 1ULL) != 0) || sticky != 0))) {
      q = q + 1;
    }
  } else if (shift == 64) {
    unsigned long long half = 0x8000000000000000ULL;
    if (sig > half || (sig == half && sticky != 0)) q = 1;
  }
  return s | q;
}

unsigned int __iflow_sf_to_f32(struct __iflow_sf_value v) {
  if (v.cls == 3) return 0x7FC00000u;
  if (v.cls == 2) {
    return v.sign ? 0xFF800000u : 0x7F800000u;
  }
  if (v.cls == 0) return v.sign ? 0x80000000u : 0u;
  return __iflow_sf_pack_f32(v.sign, v.exp, v.sig, v.sticky);
}

unsigned long long __iflow_sf_to_f64(struct __iflow_sf_value v) {
  if (v.cls == 3) return 0x7FF8000000000000ULL;
  if (v.cls == 2) {
    return v.sign ? 0xFFF0000000000000ULL : 0x7FF0000000000000ULL;
  }
  if (v.cls == 0) return v.sign ? 0x8000000000000000ULL : 0ULL;
  return __iflow_sf_pack_f64(v.sign, v.exp, v.sig, v.sticky);
}

struct __iflow_sf_u128 __iflow_sf_shr128(struct __iflow_sf_u128 v, int n) {
  struct __iflow_sf_u128 out;
  if (n <= 0) {
    out.lo = v.lo;
    out.hi = v.hi;
    return out;
  }
  if (n >= 128) {
    out.lo = 0;
    out.hi = 0;
    return out;
  }
  if (n >= 64) {
    out.lo = v.hi >> (n - 64);
    out.hi = 0;
    return out;
  }
  out.lo = (v.lo >> n) | (v.hi << (64 - n));
  out.hi = v.hi >> n;
  return out;
}

int __iflow_sf_add128(
  struct __iflow_sf_u128 a,
  struct __iflow_sf_u128 b,
  struct __iflow_sf_u128 *out
) {
  unsigned long long lo = a.lo + b.lo;
  unsigned long long carry = lo < a.lo ? 1ULL : 0ULL;
  unsigned long long hi = a.hi + b.hi;
  unsigned long long carry2 = hi < a.hi ? 1ULL : 0ULL;
  unsigned long long hi2 = hi + carry;
  unsigned long long carry3 = hi2 < hi ? 1ULL : 0ULL;
  out->lo = lo;
  out->hi = hi2;
  return (carry2 != 0 || carry3 != 0) ? 1 : 0;
}

void __iflow_sf_sub128(
  struct __iflow_sf_u128 a,
  struct __iflow_sf_u128 b,
  struct __iflow_sf_u128 *out
) {
  unsigned long long lo = a.lo - b.lo;
  unsigned long long borrow = a.lo < b.lo ? 1ULL : 0ULL;
  out->lo = lo;
  out->hi = a.hi - b.hi - borrow;
}

int __iflow_sf_cmp128(struct __iflow_sf_u128 a, struct __iflow_sf_u128 b) {
  if (a.hi > b.hi) return 1;
  if (a.hi < b.hi) return -1;
  if (a.lo > b.lo) return 1;
  if (a.lo < b.lo) return -1;
  return 0;
}

struct __iflow_sf_value __iflow_sf_norm128(
  int sign,
  int ea,
  struct __iflow_sf_u128 r,
  int carry
) {
  struct __iflow_sf_value v;
  v.cls = 1;
  v.sign = sign;
  v.exp = 0;
  v.sig = 0;
  v.sticky = 0;
  if (carry != 0) {
    v.sig = (1ULL << 63) | (r.hi >> 1);
    v.exp = ea + 1;
    v.sticky = ((r.hi & 1ULL) != 0 || r.lo != 0) ? 1 : 0;
    return v;
  }
  if (r.hi == 0 && r.lo == 0) return __iflow_sf_zero(sign);
  int h = r.hi != 0 ? 64 + __iflow_sf_msb64(r.hi) : __iflow_sf_msb64(r.lo);
  v.exp = ea + h - 127;
  if (h < 63) {
    v.sig = r.lo << (63 - h);
  } else {
    int sh = h - 63;
    if (sh == 0) {
      v.sig = r.lo;
    } else if (sh < 64) {
      v.sig = (r.lo >> sh) | (r.hi << (64 - sh));
      v.sticky = (r.lo & ((1ULL << sh) - 1ULL)) != 0 ? 1 : 0;
    } else {
      v.sig = r.hi;
      v.sticky = r.lo != 0 ? 1 : 0;
    }
  }
  return v;
}

struct __iflow_sf_value __iflow_sf_add(
  struct __iflow_sf_value a,
  struct __iflow_sf_value b
) {
  if (a.cls == 3 || b.cls == 3) return __iflow_sf_nan();
  if (a.cls == 2 && b.cls == 2) {
    if (a.sign == b.sign) return a;
    return __iflow_sf_nan();
  }
  if (a.cls == 2) return a;
  if (b.cls == 2) return b;
  if (a.cls == 0 && b.cls == 0) {
    return __iflow_sf_zero(a.sign & b.sign);
  }
  if (a.cls == 0) return b;
  if (b.cls == 0) return a;

  int ea = a.exp;
  int eb = b.exp;
  int signA = a.sign;
  int signB = b.sign;
  unsigned long long sigA = a.sig;
  unsigned long long sigB = b.sig;
  if (ea < eb) {
    int t = ea;
    ea = eb;
    eb = t;
    t = signA;
    signA = signB;
    signB = t;
    unsigned long long u = sigA;
    sigA = sigB;
    sigB = u;
  }
  struct __iflow_sf_u128 va;
  va.lo = 0;
  va.hi = sigA;
  struct __iflow_sf_u128 vb;
  vb.lo = 0;
  vb.hi = sigB;
  vb = __iflow_sf_shr128(vb, ea - eb);
  if (signA == signB) {
    struct __iflow_sf_u128 sum;
    int carry = __iflow_sf_add128(va, vb, &sum);
    return __iflow_sf_norm128(signA, ea, sum, carry);
  }
  int cmp = __iflow_sf_cmp128(va, vb);
  if (cmp == 0) return __iflow_sf_zero(0);
  if (cmp > 0) {
    struct __iflow_sf_u128 diff;
    __iflow_sf_sub128(va, vb, &diff);
    return __iflow_sf_norm128(signA, ea, diff, 0);
  }
  struct __iflow_sf_u128 diff;
  __iflow_sf_sub128(vb, va, &diff);
  return __iflow_sf_norm128(signB, ea, diff, 0);
}

struct __iflow_sf_value __iflow_sf_sub(
  struct __iflow_sf_value a,
  struct __iflow_sf_value b
) {
  b.sign = b.sign ? 0 : 1;
  return __iflow_sf_add(a, b);
}

struct __iflow_sf_u128 __iflow_sf_mulwide(
  unsigned long long a,
  unsigned long long b
) {
  unsigned int a0 = (unsigned int)(a & 0xFFFFULL);
  unsigned int a1 = (unsigned int)((a >> 16) & 0xFFFFULL);
  unsigned int a2 = (unsigned int)((a >> 32) & 0xFFFFULL);
  unsigned int a3 = (unsigned int)((a >> 48) & 0xFFFFULL);
  unsigned int b0 = (unsigned int)(b & 0xFFFFULL);
  unsigned int b1 = (unsigned int)((b >> 16) & 0xFFFFULL);
  unsigned int b2 = (unsigned int)((b >> 32) & 0xFFFFULL);
  unsigned int b3 = (unsigned int)((b >> 48) & 0xFFFFULL);

  unsigned long long p0 = (unsigned long long)(a0 * b0);
  unsigned long long p1 = (unsigned long long)(a0 * b1)
    + (unsigned long long)(a1 * b0);
  unsigned long long p2 = (unsigned long long)(a0 * b2)
    + (unsigned long long)(a1 * b1)
    + (unsigned long long)(a2 * b0);
  unsigned long long p3 = (unsigned long long)(a0 * b3)
    + (unsigned long long)(a1 * b2)
    + (unsigned long long)(a2 * b1)
    + (unsigned long long)(a3 * b0);
  unsigned long long p4 = (unsigned long long)(a1 * b3)
    + (unsigned long long)(a2 * b2)
    + (unsigned long long)(a3 * b1);
  unsigned long long p5 = (unsigned long long)(a2 * b3)
    + (unsigned long long)(a3 * b2);
  unsigned long long p6 = (unsigned long long)(a3 * b3);

  unsigned long long c = p0 >> 16;
  unsigned long long r0 = p0 & 0xFFFFULL;
  unsigned long long t = p1 + c;
  unsigned long long r1 = t & 0xFFFFULL;
  c = t >> 16;
  t = p2 + c;
  unsigned long long r2 = t & 0xFFFFULL;
  c = t >> 16;
  t = p3 + c;
  unsigned long long r3 = t & 0xFFFFULL;
  c = t >> 16;
  t = p4 + c;
  unsigned long long r4 = t & 0xFFFFULL;
  c = t >> 16;
  t = p5 + c;
  unsigned long long r5 = t & 0xFFFFULL;
  c = t >> 16;
  t = p6 + c;
  unsigned long long r6 = t & 0xFFFFULL;
  unsigned long long r7 = t >> 16;

  struct __iflow_sf_u128 out;
  out.lo = r0 | (r1 << 16) | (r2 << 32) | (r3 << 48);
  out.hi = r4 | (r5 << 16) | (r6 << 32) | (r7 << 48);
  return out;
}

struct __iflow_sf_value __iflow_sf_mul(
  struct __iflow_sf_value a,
  struct __iflow_sf_value b
) {
  if (a.cls == 3 || b.cls == 3) return __iflow_sf_nan();
  int sign = a.sign ^ b.sign;
  if (a.cls == 2 || b.cls == 2) {
    if (a.cls == 0 || b.cls == 0) return __iflow_sf_nan();
    return __iflow_sf_inf(sign);
  }
  if (a.cls == 0 || b.cls == 0) return __iflow_sf_zero(sign);
  struct __iflow_sf_u128 p = __iflow_sf_mulwide(a.sig, b.sig);
  return __iflow_sf_norm128(sign, a.exp + b.exp + 1, p, 0);
}

struct __iflow_sf_value __iflow_sf_div(
  struct __iflow_sf_value a,
  struct __iflow_sf_value b
) {
  if (a.cls == 3 || b.cls == 3) return __iflow_sf_nan();
  int sign = a.sign ^ b.sign;
  if (a.cls == 2 && b.cls == 2) return __iflow_sf_nan();
  if (a.cls == 2) return __iflow_sf_inf(sign);
  if (b.cls == 2) return __iflow_sf_zero(sign);
  if (b.cls == 0) {
    if (a.cls == 0) return __iflow_sf_nan();
    return __iflow_sf_inf(sign);
  }
  if (a.cls == 0) return __iflow_sf_zero(sign);

  int qint = a.sig >= b.sig ? 1 : 0;
  unsigned long long q = qint ? 1ULL : 0ULL;
  unsigned long long rem = qint ? a.sig - b.sig : a.sig;
  int bits = qint ? 63 : 64;
  int i = 0;
  while (i < bits) {
    int carry = (int)(rem >> 63);
    rem = rem << 1;
    q = q << 1;
    if (carry != 0 || rem >= b.sig) {
      rem = rem - b.sig;
      q = q | 1ULL;
    }
    i = i + 1;
  }
  struct __iflow_sf_value v;
  v.cls = 1;
  v.sign = sign;
  v.exp = a.exp - b.exp + (qint ? 0 : -1);
  v.sig = q;
  v.sticky = rem != 0 ? 1 : 0;
  return v;
}

struct __iflow_sf_value __iflow_sf_from_u64(unsigned long long a) {
  if (a == 0) return __iflow_sf_zero(0);
  int h = __iflow_sf_msb64(a);
  struct __iflow_sf_value v;
  v.cls = 1;
  v.sign = 0;
  v.exp = h;
  v.sig = a << (63 - h);
  v.sticky = 0;
  return v;
}

struct __iflow_sf_value __iflow_sf_from_i64(long long a) {
  int sign = a < 0 ? 1 : 0;
  unsigned long long mag = sign ? 0ULL - (unsigned long long)a
    : (unsigned long long)a;
  struct __iflow_sf_value v = __iflow_sf_from_u64(mag);
  v.sign = sign;
  return v;
}

unsigned long long __iflow_sf_to_u64(struct __iflow_sf_value v) {
  if (v.cls != 1 || v.exp < 0) return 0ULL;
  if (v.exp > 63) return 0xFFFFFFFFFFFFFFFFULL;
  return v.sig >> (63 - v.exp);
}

unsigned int __iflow_sf_add32(unsigned int a, unsigned int b) {
  return __iflow_sf_to_f32(__iflow_sf_add(
    __iflow_sf_from_f32(a), __iflow_sf_from_f32(b)));
}

unsigned int __iflow_sf_sub32(unsigned int a, unsigned int b) {
  return __iflow_sf_to_f32(__iflow_sf_sub(
    __iflow_sf_from_f32(a), __iflow_sf_from_f32(b)));
}

unsigned int __iflow_sf_mul32(unsigned int a, unsigned int b) {
  return __iflow_sf_to_f32(__iflow_sf_mul(
    __iflow_sf_from_f32(a), __iflow_sf_from_f32(b)));
}

unsigned int __iflow_sf_div32(unsigned int a, unsigned int b) {
  return __iflow_sf_to_f32(__iflow_sf_div(
    __iflow_sf_from_f32(a), __iflow_sf_from_f32(b)));
}

unsigned long long __iflow_sf_add64(unsigned long long a, unsigned long long b) {
  return __iflow_sf_to_f64(__iflow_sf_add(
    __iflow_sf_from_f64(a), __iflow_sf_from_f64(b)));
}

unsigned long long __iflow_sf_sub64(unsigned long long a, unsigned long long b) {
  return __iflow_sf_to_f64(__iflow_sf_sub(
    __iflow_sf_from_f64(a), __iflow_sf_from_f64(b)));
}

unsigned long long __iflow_sf_mul64(unsigned long long a, unsigned long long b) {
  return __iflow_sf_to_f64(__iflow_sf_mul(
    __iflow_sf_from_f64(a), __iflow_sf_from_f64(b)));
}

unsigned long long __iflow_sf_div64(unsigned long long a, unsigned long long b) {
  return __iflow_sf_to_f64(__iflow_sf_div(
    __iflow_sf_from_f64(a), __iflow_sf_from_f64(b)));
}

unsigned int __iflow_sf_i32_to_f32(int a) {
  return __iflow_sf_to_f32(__iflow_sf_from_i64((long long)a));
}

unsigned int __iflow_sf_u32_to_f32(unsigned int a) {
  return __iflow_sf_to_f32(__iflow_sf_from_u64((unsigned long long)a));
}

unsigned int __iflow_sf_i64_to_f32(long long a) {
  return __iflow_sf_to_f32(__iflow_sf_from_i64(a));
}

unsigned int __iflow_sf_u64_to_f32(unsigned long long a) {
  return __iflow_sf_to_f32(__iflow_sf_from_u64(a));
}

unsigned long long __iflow_sf_i32_to_f64(int a) {
  return __iflow_sf_to_f64(__iflow_sf_from_i64((long long)a));
}

unsigned long long __iflow_sf_u32_to_f64(unsigned int a) {
  return __iflow_sf_to_f64(__iflow_sf_from_u64((unsigned long long)a));
}

unsigned long long __iflow_sf_i64_to_f64(long long a) {
  return __iflow_sf_to_f64(__iflow_sf_from_i64(a));
}

unsigned long long __iflow_sf_u64_to_f64(unsigned long long a) {
  return __iflow_sf_to_f64(__iflow_sf_from_u64(a));
}

int __iflow_sf_f32_to_i32(unsigned int a) {
  struct __iflow_sf_value v = __iflow_sf_from_f32(a);
  unsigned int mag = (unsigned int)__iflow_sf_to_u64(v);
  return v.sign ? (int)(0u - mag) : (int)mag;
}

unsigned int __iflow_sf_f32_to_u32(unsigned int a) {
  return (unsigned int)__iflow_sf_to_u64(__iflow_sf_from_f32(a));
}

long long __iflow_sf_f32_to_i64(unsigned int a) {
  struct __iflow_sf_value v = __iflow_sf_from_f32(a);
  unsigned long long mag = __iflow_sf_to_u64(v);
  return v.sign ? (long long)(0ULL - mag) : (long long)mag;
}

unsigned long long __iflow_sf_f32_to_u64(unsigned int a) {
  return __iflow_sf_to_u64(__iflow_sf_from_f32(a));
}

int __iflow_sf_f64_to_i32(unsigned long long a) {
  struct __iflow_sf_value v = __iflow_sf_from_f64(a);
  unsigned int mag = (unsigned int)__iflow_sf_to_u64(v);
  return v.sign ? (int)(0u - mag) : (int)mag;
}

unsigned int __iflow_sf_f64_to_u32(unsigned long long a) {
  return (unsigned int)__iflow_sf_to_u64(__iflow_sf_from_f64(a));
}

long long __iflow_sf_f64_to_i64(unsigned long long a) {
  struct __iflow_sf_value v = __iflow_sf_from_f64(a);
  unsigned long long mag = __iflow_sf_to_u64(v);
  return v.sign ? (long long)(0ULL - mag) : (long long)mag;
}

unsigned long long __iflow_sf_f64_to_u64(unsigned long long a) {
  return __iflow_sf_to_u64(__iflow_sf_from_f64(a));
}

unsigned long long __iflow_sf_f32_to_f64(unsigned int a) {
  return __iflow_sf_to_f64(__iflow_sf_from_f32(a));
}

unsigned int __iflow_sf_f64_to_f32(unsigned long long a) {
  return __iflow_sf_to_f32(__iflow_sf_from_f64(a));
}
`;
