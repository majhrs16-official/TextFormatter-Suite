#ifndef IFLOW_ARENA_H
#define IFLOW_ARENA_H

/*
 * Explicit arena allocator provided by libiflow.
 *
 * The arena owns no memory: the caller supplies the buffer and its lifetime.
 * Allocation is bump-only; reset reuses the same buffer, and there is no
 * per-object free. Invalid alignments (zero or not a power of two), zero-size
 * allocations, exhausted arenas and empty arenas return a null pointer.
 */

typedef unsigned long size_t;

struct iflow_arena {
  unsigned char *base;
  size_t capacity;
  size_t used;
};

typedef struct iflow_arena iflow_arena;

void iflow_arena_init(iflow_arena *arena, void *buffer, size_t capacity);
void *iflow_arena_alloc(iflow_arena *arena, size_t size, size_t alignment);
void iflow_arena_reset(iflow_arena *arena);
size_t iflow_arena_used(const iflow_arena *arena);
size_t iflow_arena_remaining(const iflow_arena *arena);

#endif
