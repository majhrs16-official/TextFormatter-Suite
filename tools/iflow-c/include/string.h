#ifndef IFLOW_STRING_H
#define IFLOW_STRING_H

typedef unsigned long size_t;

void *memcpy(void *dest, const void *source, size_t count);
void *memmove(void *dest, const void *source, size_t count);
void *memset(void *dest, int value, size_t count);
int memcmp(const void *left, const void *right, size_t count);
void *memchr(const void *memory, int value, size_t count);

size_t strlen(const char *text);
int strcmp(const char *left, const char *right);
int strncmp(const char *left, const char *right, size_t count);
char *strcpy(char *dest, const char *source);
char *strncpy(char *dest, const char *source, size_t count);
char *strcat(char *dest, const char *source);
char *strncat(char *dest, const char *source, size_t count);
char *strchr(const char *text, int value);
char *strrchr(const char *text, int value);
char *strstr(const char *haystack, const char *needle);

#endif
