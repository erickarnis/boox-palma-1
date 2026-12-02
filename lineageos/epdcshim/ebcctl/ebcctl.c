// SPDX-License-Identifier: Apache-2.0
/*
 * ebcctl: set the Boox Palma's /dev/ebc (Lattice TCON driver, ebc_ioctl) display scheme and related
 * single-int controls, from root shell scripts (module/service.sh).
 *
 * Palma port of device/ebcctl of github.com/jonaseck2/boox-note5 (Apache License 2.0). The Note5 tool
 * was a syscall-only assembly program that sent 0x700b (SET_EBC_FORCE_WAVEFORM). On the Palma's TCON
 * driver 0x700b is a no-op, so this is a rewrite in C for the ioctls stock SurfaceFlinger sends
 * (re/ghidra/open-ioctls.md, re/kernel/kernel-epdc.md).
 *
 * Safeguards:
 *  - Only an allowlist of commands and values. No raw ioctl numbers.
 *  - Scheme 3 (HANDWRITE) is refused: it calls drm_mode_atomic_enable(0) and stops every DRM commit.
 *  - 0x700c (SET_EBC_SEND_UPDATE, takes an onyxfb_update_data) is not offered, so flags 0x200000
 *    (permanent display_shutdown latch) and 0x40000 (handwrite -> scheme 3) can never be sent.
 *  - 0x7027 / 0x72xx raw TCON register writes are not offered.
 *
 * usage: ebcctl scheme 2|4 | turbo 0|1|2 | regal 0|1 | enhance 0|1 | init | mode normal | mode speed [0|1|2]
 *        ebcctl get regal|antiflicker|turbo
 * Exit status: 0 ok, 1 open/ioctl error, 2 usage or value refused.
 */
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

#define EBC_SET_SCHEME      0x7006   /* 2 normal, 4 A2/speed. NEVER 3 */
#define EBC_GET_REGAL       0x7009   /* out: REAGL supported */
#define EBC_SET_REGAL       0x700a   /* 0/1 */
#define EBC_SET_TURBO       0x7024   /* A2 cut-frame: 0 Balanced, 1 Fast, 2 Ultrafast */
#define EBC_GET_TURBO       0x7028
#define EBC_SET_ENHANCE     0x720f   /* A2 mode type 0/1 (stock: 1) */
#define EBC_SET_ANTIFLICKER 0x7210   /* TCON debounce param (stock: 0) */
#define EBC_SET_DITHER_THR  0x7211   /* TCON debounce threshold (stock: 0x80) */
#define EBC_GET_ANTIFLICKER 0x7310

static int g_fd = -1;

static int xioctl(unsigned long nr, int *v, const char *what) {
    if (g_fd < 0) {
        g_fd = open("/dev/ebc", O_RDWR | O_CLOEXEC);
        if (g_fd < 0) { fprintf(stderr, "ebcctl: open /dev/ebc: %s\n", strerror(errno)); exit(1); }
    }
    int in = *v, r = ioctl(g_fd, nr, v);
    if (r < 0) { fprintf(stderr, "ebcctl: %s (0x%lx) %d: %s\n", what, nr, in, strerror(errno)); return 1; }
    return 0;
}

static int set1(unsigned long nr, int v, const char *what) { return xioctl(nr, &v, what); }

/* The one place a scheme value is checked. */
static int set_scheme(int s) {
    if (s == 3) { fprintf(stderr, "ebcctl: scheme 3 (handwrite) refused: it stops all DRM display commits\n"); return 2; }
    if (s != 2 && s != 4) { fprintf(stderr, "ebcctl: scheme %d refused (allowed: 2 normal, 4 speed)\n", s); return 2; }
    return set1(EBC_SET_SCHEME, s, "scheme");
}

static int parse(const char *s, int lo, int hi, int *out) {
    char *end;
    long v = strtol(s, &end, 0);
    if (!*s || *end || v < lo || v > hi) return 0;
    *out = (int)v;
    return 1;
}

__attribute__((noreturn)) static void usage(void) {
    fprintf(stderr,
        "usage: ebcctl scheme 2|4        update scheme (3 = handwrite is refused)\n"
        "       ebcctl turbo 0|1|2       A2 speed: Balanced / Fast / Ultrafast\n"
        "       ebcctl regal 0|1         REAGL off/on\n"
        "       ebcctl enhance 0|1       A2 mode type\n"
        "       ebcctl init              stock defaults: scheme 2, dither threshold 0x80, anti-flicker 0\n"
        "       ebcctl mode normal       scheme 2 (+ stock TCON debounce values)\n"
        "       ebcctl mode speed [T]    scheme 4, turbo T (default 0), enhance 1 (+ TCON debounce values)\n"
        "       ebcctl get regal|antiflicker|turbo\n");
    exit(2);
}

int main(int argc, char **argv) {
    int v = 0;
    if (argc < 2) usage();
    const char *c = argv[1];
    if (!strcmp(c, "scheme") && argc == 3) {
        if (!parse(argv[2], -0x7fffffff, 0x7fffffff, &v)) usage();
        return set_scheme(v);
    }
    if (!strcmp(c, "turbo") && argc == 3) { if (!parse(argv[2], 0, 2, &v)) usage(); return set1(EBC_SET_TURBO, v, "turbo"); }
    if (!strcmp(c, "regal") && argc == 3) { if (!parse(argv[2], 0, 1, &v)) usage(); return set1(EBC_SET_REGAL, v, "regal"); }
    if (!strcmp(c, "enhance") && argc == 3) { if (!parse(argv[2], 0, 1, &v)) usage(); return set1(EBC_SET_ENHANCE, v, "enhance"); }
    if (!strcmp(c, "init") && argc == 2) {
        int r = set_scheme(2);
        r |= set1(EBC_SET_DITHER_THR, 0x80, "dither threshold");
        r |= set1(EBC_SET_ANTIFLICKER, 0, "anti-flicker");
        return r ? 1 : 0;
    }
    if (!strcmp(c, "mode") && (argc == 3 || argc == 4)) {
        int r;
        if (!strcmp(argv[2], "normal") && argc == 3) {
            r = set_scheme(2);
        } else if (!strcmp(argv[2], "speed")) {
            int t = 0;
            if (argc == 4 && !parse(argv[3], 0, 2, &t)) usage();
            r = set_scheme(4);
            if (!r) r |= set1(EBC_SET_TURBO, t, "turbo") | set1(EBC_SET_ENHANCE, 1, "enhance");
        } else usage();
        if (r == 2) return 2;
        /* stock sends these around every mode change */
        r |= set1(EBC_SET_DITHER_THR, 0x80, "dither threshold") | set1(EBC_SET_ANTIFLICKER, 0, "anti-flicker");
        return r ? 1 : 0;
    }
    if (!strcmp(c, "get") && argc == 3) {
        unsigned long nr;
        if (!strcmp(argv[2], "regal")) nr = EBC_GET_REGAL;
        else if (!strcmp(argv[2], "antiflicker")) nr = EBC_GET_ANTIFLICKER;
        else if (!strcmp(argv[2], "turbo")) nr = EBC_GET_TURBO;
        else usage();
        if (xioctl(nr, &v, argv[2])) return 1;
        printf("%d\n", v);
        return 0;
    }
    usage();
    return 2;
}
