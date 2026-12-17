#ifndef IFLOW_STDATOMIC_H
#define IFLOW_STDATOMIC_H

/*
 * C11 atomics for TextFormatter Suite iFlow.
 *
 * Generic atomic functions are macros that forward to private compiler
 * builtins instead of using `_Generic`, which is outside the supported C
 * subset. Supported atomic objects are 1, 2, 4 and 8 byte scalars; every
 * operation is sequentially consistent. Explicit memory-order arguments are
 * evaluated for side effects and accepted for all standard memory orders.
 */

typedef enum memory_order {
  memory_order_relaxed = 0,
  memory_order_consume = 1,
  memory_order_acquire = 2,
  memory_order_release = 3,
  memory_order_acq_rel = 4,
  memory_order_seq_cst = 5
} memory_order;

typedef _Atomic _Bool atomic_bool;
typedef _Atomic char atomic_char;
typedef _Atomic signed char atomic_schar;
typedef _Atomic unsigned char atomic_uchar;
typedef _Atomic short atomic_short;
typedef _Atomic unsigned short atomic_ushort;
typedef _Atomic int atomic_int;
typedef _Atomic unsigned int atomic_uint;
typedef _Atomic long atomic_long;
typedef _Atomic unsigned long atomic_ulong;
typedef _Atomic long long atomic_llong;
typedef _Atomic unsigned long long atomic_ullong;

typedef _Atomic signed char atomic_int_least8_t;
typedef _Atomic unsigned char atomic_uint_least8_t;
typedef _Atomic short atomic_int_least16_t;
typedef _Atomic unsigned short atomic_uint_least16_t;
typedef _Atomic int atomic_int_least32_t;
typedef _Atomic unsigned int atomic_uint_least32_t;
typedef _Atomic long long atomic_int_least64_t;
typedef _Atomic unsigned long long atomic_uint_least64_t;

typedef _Atomic int atomic_int_fast8_t;
typedef _Atomic unsigned int atomic_uint_fast8_t;
typedef _Atomic int atomic_int_fast16_t;
typedef _Atomic unsigned int atomic_uint_fast16_t;
typedef _Atomic int atomic_int_fast32_t;
typedef _Atomic unsigned int atomic_uint_fast32_t;
typedef _Atomic long long atomic_int_fast64_t;
typedef _Atomic unsigned long long atomic_uint_fast64_t;

typedef _Atomic long atomic_intptr_t;
typedef _Atomic unsigned long atomic_uintptr_t;
typedef _Atomic unsigned long atomic_size_t;
typedef _Atomic long atomic_ptrdiff_t;
typedef _Atomic long long atomic_intmax_t;
typedef _Atomic unsigned long long atomic_uintmax_t;

typedef _Atomic _Bool atomic_flag;

#define ATOMIC_VAR_INIT(value) (value)
#define ATOMIC_FLAG_INIT 0
#define kill_dependency(value) (value)

#define atomic_init(object, value) \
  __iflow_atomic_store((object), (value))

#define atomic_load(object) \
  __iflow_atomic_load((object))
#define atomic_load_explicit(object, order) \
  __iflow_atomic_load_explicit((object), (order))

#define atomic_store(object, value) \
  __iflow_atomic_store((object), (value))
#define atomic_store_explicit(object, value, order) \
  __iflow_atomic_store_explicit((object), (value), (order))

#define atomic_exchange(object, value) \
  __iflow_atomic_exchange((object), (value))
#define atomic_exchange_explicit(object, value, order) \
  __iflow_atomic_exchange_explicit((object), (value), (order))

#define atomic_compare_exchange_strong(object, expected, desired) \
  __iflow_atomic_compare_exchange_strong((object), (expected), (desired))
#define atomic_compare_exchange_strong_explicit(object, expected, desired, success, failure) \
  __iflow_atomic_compare_exchange_strong_explicit((object), (expected), (desired), (success), (failure))
#define atomic_compare_exchange_weak(object, expected, desired) \
  __iflow_atomic_compare_exchange_weak((object), (expected), (desired))
#define atomic_compare_exchange_weak_explicit(object, expected, desired, success, failure) \
  __iflow_atomic_compare_exchange_weak_explicit((object), (expected), (desired), (success), (failure))

#define atomic_fetch_add(object, operand) \
  __iflow_atomic_fetch_add((object), (operand))
#define atomic_fetch_add_explicit(object, operand, order) \
  __iflow_atomic_fetch_add_explicit((object), (operand), (order))
#define atomic_fetch_sub(object, operand) \
  __iflow_atomic_fetch_sub((object), (operand))
#define atomic_fetch_sub_explicit(object, operand, order) \
  __iflow_atomic_fetch_sub_explicit((object), (operand), (order))
#define atomic_fetch_and(object, operand) \
  __iflow_atomic_fetch_and((object), (operand))
#define atomic_fetch_and_explicit(object, operand, order) \
  __iflow_atomic_fetch_and_explicit((object), (operand), (order))
#define atomic_fetch_or(object, operand) \
  __iflow_atomic_fetch_or((object), (operand))
#define atomic_fetch_or_explicit(object, operand, order) \
  __iflow_atomic_fetch_or_explicit((object), (operand), (order))
#define atomic_fetch_xor(object, operand) \
  __iflow_atomic_fetch_xor((object), (operand))
#define atomic_fetch_xor_explicit(object, operand, order) \
  __iflow_atomic_fetch_xor_explicit((object), (operand), (order))

#define atomic_is_lock_free(object) \
  __iflow_atomic_is_lock_free((object))

#define atomic_flag_test_and_set(object) \
  __iflow_atomic_exchange((object), (_Bool)1)
#define atomic_flag_test_and_set_explicit(object, order) \
  __iflow_atomic_exchange_explicit((object), (_Bool)1, (order))
#define atomic_flag_clear(object) \
  __iflow_atomic_store((object), (_Bool)0)
#define atomic_flag_clear_explicit(object, order) \
  __iflow_atomic_store_explicit((object), (_Bool)0, (order))

#define atomic_thread_fence(order) \
  __iflow_atomic_fence((order))
#define atomic_signal_fence(order) \
  __iflow_atomic_fence((order))

#endif
