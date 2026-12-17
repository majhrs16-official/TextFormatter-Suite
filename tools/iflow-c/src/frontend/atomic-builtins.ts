/**
 * Internal C11 atomic builtins used by `stdatomic.h`.
 *
 * C11 exposes generic atomic functions through `_Generic`, which is outside
 * the supported subset. The bundled header therefore maps every public macro
 * to a private compiler builtin. Semantic analysis resolves the object type
 * once and the IR carries explicit atomic instructions; no hidden runtime
 * function is declared or called.
 */

export type AtomicBuiltinOperation =
  | 'load'
  | 'store'
  | 'exchange'
  | 'compare-exchange'
  | 'fetch-add'
  | 'fetch-sub'
  | 'fetch-and'
  | 'fetch-or'
  | 'fetch-xor'
  | 'fence'
  | 'is-lock-free';

export interface AtomicBuiltinSpec {
  readonly identifier: string;
  readonly operation: AtomicBuiltinOperation;
  readonly explicitOrder: boolean;
  readonly weak: boolean;
  readonly arity: number;
}

function spec(
  identifier: string,
  operation: AtomicBuiltinOperation,
  arity: number,
  explicitOrder = false,
  weak = false,
): AtomicBuiltinSpec {
  return Object.freeze({ identifier, operation, explicitOrder, weak, arity });
}

const SPECS: readonly AtomicBuiltinSpec[] = Object.freeze([
  spec('__iflow_atomic_load', 'load', 1),
  spec('__iflow_atomic_load_explicit', 'load', 2, true),
  spec('__iflow_atomic_store', 'store', 2),
  spec('__iflow_atomic_store_explicit', 'store', 3, true),
  spec('__iflow_atomic_exchange', 'exchange', 2),
  spec('__iflow_atomic_exchange_explicit', 'exchange', 3, true),
  spec('__iflow_atomic_compare_exchange_strong', 'compare-exchange', 3),
  spec('__iflow_atomic_compare_exchange_strong_explicit', 'compare-exchange',
    5, true),
  spec('__iflow_atomic_compare_exchange_weak', 'compare-exchange', 3,
    false, true),
  spec('__iflow_atomic_compare_exchange_weak_explicit', 'compare-exchange',
    5, true, true),
  spec('__iflow_atomic_fetch_add', 'fetch-add', 2),
  spec('__iflow_atomic_fetch_add_explicit', 'fetch-add', 3, true),
  spec('__iflow_atomic_fetch_sub', 'fetch-sub', 2),
  spec('__iflow_atomic_fetch_sub_explicit', 'fetch-sub', 3, true),
  spec('__iflow_atomic_fetch_and', 'fetch-and', 2),
  spec('__iflow_atomic_fetch_and_explicit', 'fetch-and', 3, true),
  spec('__iflow_atomic_fetch_or', 'fetch-or', 2),
  spec('__iflow_atomic_fetch_or_explicit', 'fetch-or', 3, true),
  spec('__iflow_atomic_fetch_xor', 'fetch-xor', 2),
  spec('__iflow_atomic_fetch_xor_explicit', 'fetch-xor', 3, true),
  spec('__iflow_atomic_fence', 'fence', 1, true),
  spec('__iflow_atomic_is_lock_free', 'is-lock-free', 1),
]);

const BY_IDENTIFIER = new Map(SPECS.map(item => [item.identifier, item]));

export function findAtomicBuiltin(
  identifier: string,
): AtomicBuiltinSpec | undefined {
  return BY_IDENTIFIER.get(identifier);
}
