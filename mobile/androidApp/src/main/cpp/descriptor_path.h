/*
 * A SAF file reaches native code as "/proc/self/fd/N". On a device that path
 * must never be opened again: the app may use the descriptor it was granted but
 * holds no storage permission for the file behind it, so open() fails with
 * EACCES. Native readers use descriptor N itself instead.
 */
#ifndef AIRMEDY_DESCRIPTOR_PATH_H
#define AIRMEDY_DESCRIPTOR_PATH_H

#include <string.h>

/* N for exactly "/proc/self/fd/N", otherwise -1. */
static inline int airmedy_descriptor_of(const char *path) {
    static const char prefix[] = "/proc/self/fd/";
    if (path == NULL || strncmp(path, prefix, sizeof(prefix) - 1) != 0) return -1;
    const char *digit = path + sizeof(prefix) - 1;
    if (*digit == '\0') return -1;
    int number = 0;
    for (; *digit != '\0'; ++digit) {
        if (*digit < '0' || *digit > '9' || number > 1000000) return -1;
        number = number * 10 + (*digit - '0');
    }
    return number;
}

#endif
