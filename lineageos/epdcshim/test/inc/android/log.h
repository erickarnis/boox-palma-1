#include <stdio.h>
#include <stdarg.h>
enum { ANDROID_LOG_INFO = 4, ANDROID_LOG_WARN = 5, ANDROID_LOG_ERROR = 6 };
static inline int __android_log_print(int p, const char *t, const char *f, ...) { va_list a; va_start(a, f); printf("  [%d %s] ", p, t); vprintf(f, a); printf("\n"); va_end(a); return 0; }
static inline int __android_log_write(int p, const char *t, const char *m) { printf("  [%d %s] %s\n", p, t, m); return 0; }
