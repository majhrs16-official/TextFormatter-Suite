/**
 * C source of the baseline freestanding `libiflow` runtime: `mem*`/`str*`
 * routines and the explicit arena allocator.
 *
 * The runtime is compiled with the same pipeline as user code so it stays
 * bound to the C ABI v3 and the target's 4-byte `size_t`. Functions are
 * emitted on demand; only functions referenced by the module enter the final
 * program. Allocation is explicit: there is no hidden heap, `malloc` or
 * `free`.
 */
export const LIBIFLOW_SOURCE = `
typedef unsigned long size_t;

struct iflow_arena {
  unsigned char *base;
  size_t capacity;
  size_t used;
};

void iflow_arena_init(struct iflow_arena *arena, void *buffer, size_t capacity) {
  if (arena == 0) {
    return;
  }
  arena->base = (unsigned char *)buffer;
  arena->capacity = buffer == 0 ? 0 : capacity;
  arena->used = 0;
}

void *iflow_arena_alloc(
  struct iflow_arena *arena,
  size_t size,
  size_t alignment
) {
  if (arena == 0 || arena->base == 0) {
    return (void *)0;
  }
  if (alignment == 0 || (alignment & (alignment - 1)) != 0) {
    return (void *)0;
  }
  if (size == 0 || arena->used > arena->capacity) {
    return (void *)0;
  }
  unsigned long address =
    (unsigned long)arena->base + (unsigned long)arena->used;
  unsigned long padding =
    ((unsigned long)0 - address) & (alignment - 1);
  if (padding > (unsigned long)(arena->capacity - arena->used)) {
    return (void *)0;
  }
  size_t offset = arena->used + (size_t)padding;
  if (size > arena->capacity - offset) {
    return (void *)0;
  }
  arena->used = offset + size;
  return (void *)(address + padding);
}

void iflow_arena_reset(struct iflow_arena *arena) {
  if (arena != 0) {
    arena->used = 0;
  }
}

size_t iflow_arena_used(const struct iflow_arena *arena) {
  if (arena == 0 || arena->used > arena->capacity) {
    return 0;
  }
  return arena->used;
}

size_t iflow_arena_remaining(const struct iflow_arena *arena) {
  if (arena == 0 || arena->used > arena->capacity) {
    return 0;
  }
  return arena->capacity - arena->used;
}

void *memcpy(void *dest, const void *source, size_t count) {
  unsigned char *out = (unsigned char *)dest;
  const unsigned char *in = (const unsigned char *)source;
  size_t index = 0;
  while (index < count) {
    out[index] = in[index];
    index++;
  }
  return dest;
}

void *memmove(void *dest, const void *source, size_t count) {
  unsigned char *out = (unsigned char *)dest;
  const unsigned char *in = (const unsigned char *)source;
  if (out < in) {
    size_t index = 0;
    while (index < count) {
      out[index] = in[index];
      index++;
    }
  } else if (out > in) {
    size_t index = count;
    while (index > 0) {
      index--;
      out[index] = in[index];
    }
  }
  return dest;
}

void *memset(void *dest, int value, size_t count) {
  unsigned char *out = (unsigned char *)dest;
  unsigned char byte = (unsigned char)value;
  size_t index = 0;
  while (index < count) {
    out[index] = byte;
    index++;
  }
  return dest;
}

int memcmp(const void *left, const void *right, size_t count) {
  const unsigned char *a = (const unsigned char *)left;
  const unsigned char *b = (const unsigned char *)right;
  size_t index = 0;
  while (index < count) {
    if (a[index] != b[index]) {
      return (int)a[index] - (int)b[index];
    }
    index++;
  }
  return 0;
}

void *memchr(const void *memory, int value, size_t count) {
  const unsigned char *bytes = (const unsigned char *)memory;
  unsigned char target = (unsigned char)value;
  size_t index = 0;
  while (index < count) {
    if (bytes[index] == target) {
      return (void *)(bytes + index);
    }
    index++;
  }
  return (void *)0;
}

size_t strlen(const char *text) {
  size_t length = 0;
  while (text[length] != 0) {
    length++;
  }
  return length;
}

int strcmp(const char *left, const char *right) {
  size_t index = 0;
  while (left[index] != 0 && left[index] == right[index]) {
    index++;
  }
  return (int)(unsigned char)left[index] - (int)(unsigned char)right[index];
}

int strncmp(const char *left, const char *right, size_t count) {
  size_t index = 0;
  while (index < count) {
    unsigned char a = (unsigned char)left[index];
    unsigned char b = (unsigned char)right[index];
    if (a != b || a == 0) {
      return (int)a - (int)b;
    }
    index++;
  }
  return 0;
}

char *strcpy(char *dest, const char *source) {
  size_t index = 0;
  while (source[index] != 0) {
    dest[index] = source[index];
    index++;
  }
  dest[index] = 0;
  return dest;
}

char *strncpy(char *dest, const char *source, size_t count) {
  size_t index = 0;
  while (index < count && source[index] != 0) {
    dest[index] = source[index];
    index++;
  }
  while (index < count) {
    dest[index] = 0;
    index++;
  }
  return dest;
}

char *strcat(char *dest, const char *source) {
  size_t length = 0;
  while (dest[length] != 0) {
    length++;
  }
  size_t index = 0;
  while (source[index] != 0) {
    dest[length + index] = source[index];
    index++;
  }
  dest[length + index] = 0;
  return dest;
}

char *strncat(char *dest, const char *source, size_t count) {
  size_t length = 0;
  while (dest[length] != 0) {
    length++;
  }
  size_t index = 0;
  while (index < count && source[index] != 0) {
    dest[length + index] = source[index];
    index++;
  }
  dest[length + index] = 0;
  return dest;
}

char *strchr(const char *text, int value) {
  char target = (char)value;
  size_t index = 0;
  while (text[index] != 0) {
    if (text[index] == target) {
      return (char *)(text + index);
    }
    index++;
  }
  if (target == 0) {
    return (char *)(text + index);
  }
  return (char *)0;
}

char *strrchr(const char *text, int value) {
  char target = (char)value;
  char *last = (char *)0;
  size_t index = 0;
  while (text[index] != 0) {
    if (text[index] == target) {
      last = (char *)(text + index);
    }
    index++;
  }
  if (target == 0) {
    last = (char *)(text + index);
  }
  return last;
}

char *strstr(const char *haystack, const char *needle) {
  if (needle[0] == 0) {
    return (char *)haystack;
  }
  size_t outer = 0;
  while (haystack[outer] != 0) {
    size_t inner = 0;
    while (needle[inner] != 0
      && haystack[outer + inner] == needle[inner]) {
      inner++;
    }
    if (needle[inner] == 0) {
      return (char *)(haystack + outer);
    }
    outer++;
  }
  return (char *)0;
}
`;
