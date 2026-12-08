// SPDX-License-Identifier: Apache-2.0
/*
 * libbooxepdc.so: e-ink update shim for the Boox Palma (1st gen) vendor composer under a GSI.
 *
 * Derived from device/epdcshim/epdcshim.c of github.com/jonaseck2/boox-note5 (commit accfe0e7,
 * 2026-11-29), Apache License 2.0. See ../LICENSE and ../NOTICE.
 * Palma port, 2026-12-02. Blocks changed for the Palma are marked [palma]. Why: ../PORTING.md.
 *
 * LD_PRELOAD into vendor.qti.hardware.display.composer-service. A GSI's SurfaceFlinger never sends Onyx's
 * EPDC update list (composer command 0x08020000), so libsdmcore sends EPDC_UPDATE_CNT=0 on every commit
 * and the Lattice TCON never gets an update command: the panel does not refresh.
 *
 * [palma] The Note5's v1 (call setEpdcList @0x40248) does not exist in the Palma composer (inlined). The
 * default path here is v0 done right: in the drmModeAtomicCommit wrapper, on every real (non-TEST_ONLY)
 * commit that carries a changed frame, build onyxfb_update_data entry 0 ourselves (waveform/flags as the
 * stock composer sends them) and set EPDC_UPDATE_PARMS_ADDR + EPDC_UPDATE_CNT=1 with a fresh marker on the
 * plane that carries the frame. Every other real commit gets CNT=0. No composer addresses are used.
 * v2 (ADDFB2/RMFB tracking + frame diff) decides whether a frame changed. v3 (tone curve) is kept but
 * off by default. One optional address-dependent helper (ask the composer for a refresh, read its panel
 * W/H globals) is off by default and only runs after an exact sha256 match of the composer binary.
 */
#include <stdint.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <sys/auxv.h>
#include <sys/mman.h>
#include <sys/system_properties.h>
#include <time.h>
#include <unistd.h>
#include <android/log.h>

/* [palma] ioctl() is declared here instead of <sys/ioctl.h>: bionic's header may route it through a
 * fortify wrapper, and the shim only needs the plain call. */
extern int ioctl(int, int, ...);

typedef uint32_t u32;
typedef uint64_t u64;
typedef uintptr_t uptr;

#define TAG "boox-epdc"
/* [palma] debug: also append every log line to a file (logd prunes uid 1000 on this GSI). Off unless the
 * file /data/local/tmp/boox-epdc.log already exists and is writable. */
#include <stdarg.h>
static void flog(int prio, const char *fmt, ...) {
    char buf[512];
    va_list ap; va_start(ap, fmt); vsnprintf(buf, sizeof buf, fmt, ap); va_end(ap);
    __android_log_write(prio, TAG, buf);
    static int fd = -2;
    if (fd == -2) fd = open("/data/local/tmp/boox-epdc.log", O_WRONLY | O_APPEND | O_CLOEXEC);
    if (fd >= 0) {
        struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
        char line[600];
        int n = snprintf(line, sizeof line, "%ld.%03ld %s\n", (long)ts.tv_sec, ts.tv_nsec / 1000000, buf);
        if (n > 0) { ssize_t w = write(fd, line, n < (int)sizeof line ? (size_t)n : sizeof line - 1); (void)w; }
    }
}
#define LOGI(...) flog(ANDROID_LOG_INFO, __VA_ARGS__)
#define LOGW(...) flog(ANDROID_LOG_WARN, __VA_ARGS__)
#define LOGE(...) flog(ANDROID_LOG_ERROR, __VA_ARGS__)

/* ---- libdrm (no NDK headers; layouts as in libdrm 2.4.x, same vendor build as the Note5) ---------- */
struct plane_res { u32 count_planes; u32 *planes; };
struct obj_props { u32 count_props; u32 *props; u64 *prop_values; };
struct prop_res { u32 prop_id; u32 flags; char name[32]; };
struct drm_res { int count_fbs; u32 *fbs; int count_crtcs; u32 *crtcs; int count_connectors; u32 *connectors;
                 int count_encoders; u32 *encoders; u32 min_width, max_width, min_height, max_height; };
struct drm_crtc { u32 crtc_id, buffer_id, x, y, width, height; int mode_valid; /* drmModeModeInfo follows */ };
extern struct plane_res *drmModeGetPlaneResources(int);
extern void drmModeFreePlaneResources(struct plane_res *);
extern struct obj_props *drmModeObjectGetProperties(int, u32, u32);
extern void drmModeFreeObjectProperties(struct obj_props *);
extern struct prop_res *drmModeGetProperty(int, u32);
extern void drmModeFreeProperty(struct prop_res *);
extern struct drm_res *drmModeGetResources(int);
extern void drmModeFreeResources(struct drm_res *);
extern struct drm_crtc *drmModeGetCrtc(int, u32);
extern void drmModeFreeCrtc(struct drm_crtc *);
extern void *drmModeAtomicAlloc(void);
extern void drmModeAtomicFree(void *);
extern int drmModeAtomicAddProperty(void *, u32, u32, u64);
extern int drmPrimeHandleToFD(int, u32, u32, int *);

#define DRM_MODE_OBJECT_PLANE 0xeeeeeeeeu
#define DRM_MODE_ATOMIC_TEST_ONLY 0x0100u
/* libdrm's drmModeAtomicReq / drmModeAtomicReqItem (the item carries its insertion cursor). */
/* [palma] the Palma vendor libdrm (drmModeAtomicAddProperty indexes items with lsl #4) uses the older
 * 16-byte item {object_id, property_id, value} without the newer libdrm's per-item cursor. */
struct ritem { u32 obj, prop; u64 val; };
_Static_assert(sizeof(struct ritem) == 16, "libdrm item is 16 bytes on the Palma");
struct rreq { u32 cursor, size; struct ritem *items; };

/* ---- [palma] onyxfb_update_data and the kernel rules (re/kernel/kernel-epdc.md) ------------------ */
struct onyxfb_update_data { u32 top, left, width, height, waveform_mode, update_mode, update_marker; int temp; u32 flags, pad; };
_Static_assert(sizeof(struct onyxfb_update_data) == 40, "onyxfb_update_data is 40 bytes");
#define EPDC_MAX_UPD 8                 /* the kernel copies a fixed 8 x 40 = 320 bytes at set time */
#define WF_AUTO 0xffu                  /* normal partial (rewritten to 2 by the TCON driver) */
#define WF_GC 0x2u                     /* with update_mode 1: full flashing refresh */
#define WF_A2 0x4u                     /* only effective in scheme 4 */
#define FLAG_SHUTDOWN 0x200000u        /* NEVER: latches display_shutdown until reboot */
/* Flags the stock composer produces for normal frames. Everything else (0x200000 shutdown, 0x40000
 * handwrite, 0x10000/0x20000 extbuf, 0x1000000 TCON sync) is stripped before it can reach the kernel. */
#define FLAGS_ALLOWED (0xf0u | 0x1000u | 0x2000u | 0x4000u | 0x8000u | 0x400000u)
#define PANEL_W_DEFAULT 1648u          /* native landscape scan (live trace: full rect 0 0 1648 824) */
#define PANEL_H_DEFAULT 824u
#define MAXW 1920u                     /* static band buffers (Palma fits) */

static int prop_int(const char *name, int dflt) {
    char v[PROP_VALUE_MAX] = {0};
    /* [palma] strtol base 0: waveform/flag props accept 0x.. as well as decimal */
    return __system_property_get(name, v) > 0 ? (int)strtol(v, 0, 0) : dflt;
}
static u64 mono_us(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return (u64)t.tv_sec * 1000000ull + (u64)t.tv_nsec / 1000; }
static long mono_s(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return (long)t.tv_sec; }

static int g_lock;   /* fb table, diff buffers, pending rect, gesture union */
static void lock(void) { while (__atomic_exchange_n(&g_lock, 1, __ATOMIC_ACQUIRE)) usleep(50); }
static void unlock(void) { __atomic_store_n(&g_lock, 0, __ATOMIC_RELEASE); }
/* [palma] serialises real commits with the shim's own commit (optional) and guards g_upd/g_marker */
static pthread_mutex_t g_cmx = PTHREAD_MUTEX_INITIALIZER;

/* ---- [palma] planes: FB_ID / IN_FENCE_FD / EPDC props per plane, looked up by name -------------- */
#define NPL 32
struct plane { u32 obj, fb, fence, cnt, addr; };
static struct plane g_pl[NPL];
static u32 g_nplanes, g_epdc_first;
static struct plane *plane_of(u32 obj) {
    for (u32 i = 0; i < g_nplanes; i++) if (g_pl[i].obj == obj) return &g_pl[i];
    return 0;
}
static int is_fb_prop(u32 obj, u32 prop) { struct plane *p = plane_of(obj); return p && p->fb == prop; }
static int is_fence_prop(u32 obj, u32 prop) { struct plane *p = plane_of(obj); return p && p->fence && p->fence == prop; }

static void probe_planes(int fd) {
    struct plane_res *pr = drmModeGetPlaneResources(fd);
    if (!pr) { LOGE("drmModeGetPlaneResources failed"); return; }
    for (u32 i = 0; i < pr->count_planes && g_nplanes < NPL; i++) {
        struct obj_props *op = drmModeObjectGetProperties(fd, pr->planes[i], DRM_MODE_OBJECT_PLANE);
        struct plane p = {pr->planes[i], 0, 0, 0, 0};
        for (u32 j = 0; op && j < op->count_props; j++) {
            struct prop_res *q = drmModeGetProperty(fd, op->props[j]);
            if (!q) continue;
            if (!strcmp(q->name, "FB_ID")) p.fb = q->prop_id;
            else if (!strcmp(q->name, "IN_FENCE_FD")) p.fence = q->prop_id;
            else if (!strcmp(q->name, "EPDC_UPDATE_CNT")) p.cnt = q->prop_id;
            else if (!strcmp(q->name, "EPDC_UPDATE_PARMS_ADDR")) p.addr = q->prop_id;
            drmModeFreeProperty(q);
        }
        if (op) drmModeFreeObjectProperties(op);
        if (!p.fb) continue;
        g_pl[g_nplanes++] = p;
        if (p.cnt && p.addr && !g_epdc_first) g_epdc_first = p.obj;
        LOGI("plane %u: FB_ID %u IN_FENCE_FD %u EPDC_UPDATE_CNT %u EPDC_UPDATE_PARMS_ADDR %u", p.obj, p.fb, p.fence, p.cnt, p.addr);
    }
    drmModeFreePlaneResources(pr);
    if (!g_epdc_first) LOGE("no plane has EPDC_UPDATE_CNT + EPDC_UPDATE_PARMS_ADDR: updates disabled");
}

/* ---- [palma] panel geometry: props > composer globals (optional path) > CRTC mode > default ---- */
static volatile u32 g_W = PANEL_W_DEFAULT, g_H = PANEL_H_DEFAULT;
static int g_geom_final, g_geom_tries;
static u32 g_comp_w, g_comp_h;   /* from the composer's 0x99ee0/0x99ee8, only after the sha256 check */
static void geometry(int fd) {
    if (g_geom_final) return;
    int pw = prop_int("persist.boox.epdc.panel_w", 0), ph = prop_int("persist.boox.epdc.panel_h", 0);
    if (pw > 0 && ph > 0 && (u32)pw <= 4096 && (u32)ph <= 4096) {
        g_W = (u32)pw; g_H = (u32)ph; g_geom_final = 1;
        LOGI("panel %ux%u (props)", g_W, g_H);
        return;
    }
    if (g_comp_w && g_comp_h && g_comp_w <= 4096 && g_comp_h <= 4096) {
        g_W = g_comp_w; g_H = g_comp_h; g_geom_final = 1;
        LOGI("panel %ux%u (composer globals)", g_W, g_H);
        return;
    }
    if (fd < 0 || g_geom_tries++ > 200) return;     /* keep the default after 200 tries */
    struct drm_res *r = drmModeGetResources(fd);
    for (int i = 0; r && i < r->count_crtcs && !g_geom_final; i++) {
        struct drm_crtc *c = drmModeGetCrtc(fd, r->crtcs[i]);
        if (c && c->mode_valid && c->width && c->height && c->width <= 4096 && c->height <= 4096) {
            g_W = c->width; g_H = c->height; g_geom_final = 1;
            LOGI("panel %ux%u (crtc %u mode)", g_W, g_H, c->crtc_id);
            if (g_W < g_H) LOGW("panel mode is portrait; expected native landscape 1648x824");
        }
        if (c) drmModeFreeCrtc(c);
    }
    if (r) drmModeFreeResources(r);
}

/* ---- v2: frame diff -> changed rect only ------------------------------------------------------ */
#define DRM_IOCTL_MODE_ADDFB2 0xC06864B8u
#define DRM_IOCTL_MODE_RMFB   0xC00464AFu
#define DMA_BUF_IOCTL_SYNC    0x40086200u
struct fb_cmd2 { u32 fb_id, width, height, pixel_format, flags, handles[4], pitches[4], offsets[4]; u64 modifier[4]; };
struct fbent { u32 id, handle, pitch, w, h; int dfd; unsigned char *map; };
#define NFB 64
static struct fbent g_fb[NFB];
static int g_drm_fd = -1;
static volatile u32 g_last_fb, g_fb_obj, g_safe;
static unsigned char *g_prev, *g_raw;
static u32 g_prev_w, g_prev_h;
typedef int (*ioctl_fn)(int, unsigned long, void *);
static ioctl_fn real_drm_ioctl;

int drmIoctl(int fd, unsigned long req, void *arg) {
    if (!real_drm_ioctl) real_drm_ioctl = (ioctl_fn)dlsym(RTLD_NEXT, "drmIoctl");
    int r = real_drm_ioctl(fd, req, arg);
    if (r == 0 && (u32)req == DRM_IOCTL_MODE_ADDFB2) {
        struct fb_cmd2 *c = (struct fb_cmd2 *)arg;
        int dfd = -1;
        /* [palma] Note5: width >= 1872. Export a dmabuf for any fb of at least half the panel area: the
         * geometry may not be known yet at the first ADDFB2, and small fbs are never diffed. */
        u64 half = (u64)g_W * g_H / 2;
        if ((u64)c->width * c->height >= half && drmPrimeHandleToFD(fd, c->handles[0], O_CLOEXEC | O_RDWR /*the tone pass writes*/, &dfd)) dfd = -1;
        lock();
        for (int i = 0; i < NFB; i++) if (!g_fb[i].id) {
            g_fb[i].id = c->fb_id; g_fb[i].handle = c->handles[0]; g_fb[i].pitch = c->pitches[0];
            g_fb[i].w = c->width; g_fb[i].h = c->height; g_fb[i].dfd = dfd; g_fb[i].map = 0;
            dfd = -1;
            break;
        }
        unlock();
        if (dfd >= 0) close(dfd);
    } else if ((u32)req == DRM_IOCTL_MODE_RMFB) {
        u32 id = *(u32 *)arg;
        lock();
        for (int i = 0; i < NFB; i++) if (g_fb[i].id == id) {
            if (g_fb[i].map) munmap(g_fb[i].map, (unsigned long)g_fb[i].pitch * g_fb[i].h);
            if (g_fb[i].dfd >= 0) close(g_fb[i].dfd);
            g_fb[i].id = 0;
        }
        unlock();
    }
    return r;
}

static struct fbent *fb_lookup(u32 id) {
    for (int i = 0; i < NFB; i++) if (g_fb[i].id == id) return &g_fb[i];
    return 0;
}

/* ---- v3: tone curve + diff in the commit path ---------------------------------------------------
 * Runs before the real commit, after the buffer's IN_FENCE signalled, so the frame is complete and SF
 * cannot reuse the buffer meanwhile. Every pixel with alpha 0xFF is mapped luma -> g_lut and written
 * back as grey with alpha 0xFE: idempotent, so a buffer SF re-presents from its cache is not mapped
 * twice. The diff runs on the mapped values against the previous mapped frame.
 * [palma] The curve constants were calibrated on the Note5's software-EPDC waveforms; the Palma's TCON
 * is a different pipeline, so persist.boox.lut.enable defaults to 0 here (diff only). */
static unsigned char g_lut[256];
static int g_lut_key = -1;
static volatile int g_pl_ = 1 << 30, g_pt = 1 << 30, g_pr = -1, g_pb = -1;   /* pending rect (rescan) */

static void fill_lut(unsigned char *lut, int bl, int wh, int ki, int ko, int fl, int mid, int zb) {
    if (wh <= bl) wh = bl + 1;
    int knee = ki > bl && ki < wh && ko > fl;
    for (int i = 0; i < 256; i++) {
        int v;
        if (i <= bl) v = zb ? 0 : fl;
        else if (i >= wh) v = 255;
        else if (knee && i > ki) v = ko + (i - ki) * (255 - ko) / (wh - ki);
        else {
            int hi = knee ? ki : wh, ho = knee ? ko : 255;
            if (!mid) v = fl + (i - bl) * (ho - fl) / (hi - bl);
            else {
                int t = (i - bl) * 1000 / (hi - bl);
                t = t + mid * t * (1000 - t) / 100000;
                v = fl + t * (ho - fl) / 1000;
            }
        }
        lut[i] = (unsigned char)(v < 0 ? 0 : v > 255 ? 255 : v);
    }
}

static int g_dark;
static volatile int g_flip;

static int build_lut(void) {
    int bl = prop_int("persist.boox.lut.black", 32), wh = prop_int("persist.boox.lut.white", 248);
    int ki = prop_int("persist.boox.lut.knee_in", 240), ko = prop_int("persist.boox.lut.knee_out", 208);
    int fl = prop_int("persist.boox.lut.floor", 76), zb = 1;
    int mid = prop_int("persist.boox.lut.mid", 30);
    if (g_dark) {
        bl = prop_int("persist.boox.lut.dark_black", 16); wh = prop_int("persist.boox.lut.dark_white", 160);
        ki = ko = mid = zb = 0; fl = prop_int("persist.boox.lut.dark_floor", 64);
    }
    unsigned key = ((((((unsigned)bl * 256 + wh) * 7 + ki) * 7 + ko) * 7 + fl) * 31 + mid) * 2 + (unsigned)g_dark + (unsigned)zb * 4;
    key = key * 31 + (unsigned)(prop_int("persist.boox.lut.adaptive", 1) * 1000 + prop_int("persist.boox.lut.photo_pct", 35)
          + prop_int("persist.boox.lut.bold", 1) * 7 + prop_int("persist.boox.lut.bold_step", 64) * 13);
    if ((int)key == g_lut_key) return 0;
    g_lut_key = (int)key;
    fill_lut(g_lut, bl, wh, ki, ko, fl, mid, zb);
    return 1;
}

static inline u32 luma(u32 p) { return (54 * (p & 255) + 183 * ((p >> 8) & 255) + 19 * ((p >> 16) & 255)) >> 8; }

static int dark_frame(const unsigned char *map, u32 pitch, u32 w, u32 h) {
    if (!prop_int("persist.boox.lut.auto_dark", 1)) return 0;
    u32 n = 0, d = 0;
    for (u32 y = 0; y < h; y += 4) {
        const u32 *row = (const u32 *)(map + (unsigned long)y * pitch);
        for (u32 x = 0; x < w; x += 4) { n++; d += luma(row[x]) < 64; }
    }
    int frac = prop_int("persist.boox.lut.dark_frac", 60) - (g_dark ? 10 : 0);
    return n && d * 100 > (u32)frac * n;
}

static int process_frame(struct fbent *e, int tone, int *rx, int *ry, int *rr, int *rb) {
    unsigned long sz = (unsigned long)e->pitch * e->h;
    if (!e->map) {
        if (e->dfd < 0) return -1;
        void *m = mmap(0, sz, PROT_READ | PROT_WRITE, MAP_SHARED, e->dfd, 0);
        if (m == MAP_FAILED) return -1;
        e->map = (unsigned char *)m;
    }
    /* [palma] Note5: w = min(fb width, 1872). Visible area = panel W x H, capped at the band buffers. */
    u32 w = e->w < g_W ? e->w : g_W, h = e->h < g_H ? e->h : g_H, rowb = e->w * 4;
    if (w > MAXW) w = MAXW;
    if ((unsigned long)w * 4 > e->pitch) w = e->pitch / 4;
    int first = 0;
    if (!g_prev || g_prev_w != e->w || g_prev_h != e->h) {
        free(g_prev); free(g_raw);
        g_prev = (unsigned char *)malloc((unsigned long)rowb * e->h);
        g_raw = (unsigned char *)malloc((unsigned long)rowb * e->h);
        g_prev_w = e->w; g_prev_h = e->h;
        if (!g_prev || !g_raw) { free(g_prev); free(g_raw); g_prev = g_raw = 0; return -1; }
        first = 1;
    }
    struct timespec q0, q1, q2, q3;
    clock_gettime(CLOCK_MONOTONIC, &q0);
    u64 sync = 3 /*READ|WRITE, START*/;
    ioctl(e->dfd, (int)DMA_BUF_IOCTL_SYNC, &sync);
    clock_gettime(CLOCK_MONOTONIC, &q1);
    if (tone) {
        int d = dark_frame(e->map, e->pitch, w, h);
        if (d != g_dark) { g_dark = d; g_flip = 1; LOGI("profile %s", d ? "dark" : "light"); }
        if (build_lut() && g_raw) memset(g_raw, 0, (unsigned long)rowb * e->h);
    }
    int x0 = (int)w, x1 = -1, y0 = (int)h, y1 = -1;
    enum { B = 32 };
    static u32 band[B][MAXW];
    static unsigned char st[B], photo[MAXW / B + 1], darkbg[MAXW / B + 1];
    int adaptive = prop_int("persist.boox.lut.adaptive", 1), pct = prop_int("persist.boox.lut.photo_pct", 35);
    int bold = prop_int("persist.boox.lut.bold", 1), bstep = prop_int("persist.boox.lut.bold_step", 64);
    int edges = prop_int("persist.boox.lut.edges", 1) && !g_dark;
    u32 elev = (u32)prop_int("persist.boox.lut.edge_level", 110);
    u32 plo = g_dark ? (u32)prop_int("persist.boox.lut.dark_photo_lo", 72) : 48;
    u32 ntiles = (w + B - 1) / B, e_h = h;
    int ign0 = prop_int("persist.boox.epdc.ignore_origin", 1);
    for (u32 yb = 0; yb < h; yb += B) {
        u32 nb = h - yb < B ? h - yb : B;
        int any_new = 0;
        for (u32 r = 0; r < nb; r++) {
            u32 y = yb + r;
            u32 *row = (u32 *)(e->map + (unsigned long)y * e->pitch);
            u32 *pm = (u32 *)(g_prev + (unsigned long)y * rowb);
            u32 *pr = (u32 *)(g_raw + (unsigned long)y * rowb);
            memcpy(band[r], row, w * 4);
            /* [palma] pixel (0,0) changes after commits with nothing on screen changing (seen every few
             * seconds); diffing it caused endless 1-pixel updates. Ignore it (persist.boox.epdc.ignore_origin). */
            if (y == 0 && !first && ign0) band[r][0] = pm[0];
            if (!first && !memcmp(band[r], pm, w * 4)) st[r] = 0;
            else if (tone && (band[r][0] >> 24) == 0xFE) st[r] = 3;
            else if (!first && tone && !memcmp(band[r], pr, w * 4)) st[r] = 1;
            else { st[r] = 2; any_new = 1; memcpy(pr, band[r], w * 4); }
        }
        if (tone && any_new) {
            for (u32 t = 0; t < ntiles; t++) {
                u32 xs = t * B, xe = xs + B < w ? xs + B : w, n = 0, mid = 0, sum = 0;
                for (u32 r = 0; r < nb; r += 2) {
                    const u32 *pr = (const u32 *)(g_raw + (unsigned long)(yb + r) * rowb);
                    for (u32 x = xs; x < xe; x += 2) { u32 l = luma(pr[x]); n++; sum += l; mid += l >= plo && l <= 208; }
                }
                photo[t] = adaptive && n && mid * 100 > (u32)pct * n;
                darkbg[t] = n && sum < 128 * n;
            }
        }
        for (u32 r = 0; r < nb; r++) {
            u32 y = yb + r;
            if (st[r] == 0) continue;
            u32 *row = (u32 *)(e->map + (unsigned long)y * e->pitch);
            u32 *pm = (u32 *)(g_prev + (unsigned long)y * rowb);
            u32 *pr = (u32 *)(g_raw + (unsigned long)y * rowb);
            u32 *tmp = band[r];
            if (st[r] == 1) { memcpy(row, pm, w * 4); continue; }
            if (st[r] == 3) memset(pr, 0, w * 4);
            if (st[r] == 2 && tone) {
                int prev = -1;
                for (u32 x = 0; x < w; x++) {
                    u32 v;
                    u32 c = g_lut[luma(pr[x])];
                    if (photo[x / B]) { v = c; prev = -1; }
                    else {
                        int big = prev >= 0 && (prev > (int)c ? prev - (int)c : (int)c - prev) >= bstep;
                        v = bold && big && (g_dark || darkbg[x / B] ? (u32)prev > c : (u32)prev < c) ? (u32)prev : c;
                        prev = (int)c;
                    }
                    if (edges && x >= 2 && x + 1 < w && v > elev) {
                        u32 cc = luma(pr[x]), b = luma(pr[x - 1]);
                        int ed = cc >= 230 && b >= 230 && (cc > b ? cc - b : b - cc) >= 4 &&
                                 luma(pr[x - 2]) == b && luma(pr[x + 1]) == cc;
                        if (!ed && y >= 2 && y + 1 < e_h) {
                            const u32 *p1 = (const u32 *)(g_raw + (unsigned long)(y - 1) * rowb);
                            const u32 *p2 = (const u32 *)(g_raw + (unsigned long)(y - 2) * rowb);
                            const u32 *n1 = (const u32 *)(g_raw + (unsigned long)(y + 1) * rowb);
                            u32 bu = luma(p1[x]);
                            ed = cc >= 230 && bu >= 230 && (cc > bu ? cc - bu : bu - cc) >= 4 &&
                                 luma(p2[x]) == bu && luma(n1[x]) == cc;
                        }
                        if (ed) v = elev;
                    }
                    tmp[x] = 0xFE000000u | v << 16 | v << 8 | v;
                }
                memcpy(row, tmp, w * 4);
            }
            if (!first && !memcmp(tmp, pm, w * 4)) continue;
            int l = 0, rr = (int)w - 1;
            if (!first) {
                while (l < (int)w && tmp[l] == pm[l]) l++;
                while (rr > l && tmp[rr] == pm[rr]) rr--;
            }
            if (l < x0) x0 = l;
            if (rr > x1) x1 = rr;
            if ((int)y < y0) y0 = (int)y;
            y1 = (int)y;
            memcpy(pm, tmp, w * 4);
        }
    }
    clock_gettime(CLOCK_MONOTONIC, &q2);
    sync = 3 | 4 /*READ|WRITE, END*/;
    ioctl(e->dfd, (int)DMA_BUF_IOCTL_SYNC, &sync);
    clock_gettime(CLOCK_MONOTONIC, &q3);
    {
        static u32 tn;
        if (++tn <= 5 || tn % 500 == 0)
            LOGI("timing sync_start=%ld loop=%ld sync_end=%ld us",
                 (q1.tv_sec - q0.tv_sec) * 1000000 + (q1.tv_nsec - q0.tv_nsec) / 1000,
                 (q2.tv_sec - q1.tv_sec) * 1000000 + (q2.tv_nsec - q1.tv_nsec) / 1000,
                 (q3.tv_sec - q2.tv_sec) * 1000000 + (q3.tv_nsec - q2.tv_nsec) / 1000);
    }
    if (y1 < 0) return 0;
    int pad = prop_int("persist.boox.epdc.pad", 8);
    x0 -= pad; y0 -= pad; x1 += pad; y1 += pad;
    if (x0 < 0) x0 = 0;
    if (y0 < 0) y0 = 0;
    if (x1 >= (int)w) x1 = (int)w - 1;
    if (y1 >= (int)h) y1 = (int)h - 1;
    x0 &= ~7; y0 &= ~7;
    *rx = x0; *ry = y0; *rr = x1 + 1; *rb = y1 + 1;
    return 1;
}

/* ---- [palma] update building (replaces Note5 v0's raw mode words) ------------------------------- */
static struct onyxfb_update_data g_upd[EPDC_MAX_UPD] __attribute__((aligned(64)));   /* under g_cmx */
static u32 g_marker;
static u32 next_marker(void) {                       /* under g_cmx; never 0, never the previous value */
    if (!g_marker) g_marker = 0x10000u + (((u32)mono_s() & 0xfff) << 4);
    if (++g_marker == 0) g_marker = 1;
    return g_marker;
}
static int wf_ok(u32 wf) { return wf == WF_AUTO || wf == 1 || wf == WF_GC || wf == WF_A2 || wf == 5; }
static void fill_upd(int l, int t, int r, int b, u32 wf, u32 um, u32 flags) {   /* under g_cmx */
    memset(g_upd, 0, sizeof g_upd);
    if (!wf_ok(wf)) { LOGW("waveform 0x%x not allowed, using 0xff", wf); wf = WF_AUTO; }
    if (flags & ~FLAGS_ALLOWED) {
        static u32 sn;
        if (++sn <= 5) LOGW("flags 0x%x stripped to 0x%x", flags, flags & FLAGS_ALLOWED);
        flags &= FLAGS_ALLOWED;
    }
    flags &= ~FLAG_SHUTDOWN;                         /* belt and braces: never latch display_shutdown */
    if (l < 0) l = 0;
    if (t < 0) t = 0;
    if (r > (int)g_W) r = (int)g_W;
    if (b > (int)g_H) b = (int)g_H;
    if (r <= l || b <= t) { l = 0; t = 0; r = (int)g_W; b = (int)g_H; }
    struct onyxfb_update_data *u = &g_upd[0];
    u->top = (u32)t; u->left = (u32)l; u->width = (u32)(r - l); u->height = (u32)(b - t);
    u->waveform_mode = wf; u->update_mode = um ? 1 : 0; u->update_marker = next_marker();
    u->temp = 20; u->flags = flags; u->pad = 0;
}

/* Request inspection relies on libdrm's internal drmModeAtomicReq layout. Checked once per request:
 * [palma] items have no cursor here; require non-zero object and property ids on the first and last item. */
static int req_sane(struct rreq *rq) {
    if (!rq->items || rq->cursor > rq->size || rq->size > 100000) return 0;
    if (rq->cursor && (!rq->items[0].obj || !rq->items[0].prop || !rq->items[rq->cursor - 1].obj || !rq->items[rq->cursor - 1].prop)) return 0;
    return 1;
}
/* Overwrite every (obj, prop) item already in the request (libsdmcore adds CNT=0 / its own ADDR on every
 * pipe), or add one. Overwriting does not depend on libdrm's duplicate-elimination order. */
static void req_set(void *req, u32 obj, u32 prop, u64 val) {
    struct rreq *rq = (struct rreq *)req;
    int found = 0;
    for (u32 i = 0; i < rq->cursor; i++)
        if (rq->items[i].obj == obj && rq->items[i].prop == prop) { rq->items[i].val = val; found = 1; }
    if (!found) drmModeAtomicAddProperty(req, obj, prop, val);
}

/* ---- [palma] state shared by the commit hook and the helper thread --------------------------------- */
typedef int (*commit_fn)(int, void *, u32, void *);
static commit_fn real_commit;
static volatile u32 g_frames, g_done;
static volatile u64 g_commit_us, g_last_upd_us;
static volatile int g_scheme = 2;                     /* applied /dev/ebc scheme, from sys.boox.epdc.scheme */
/* Pending full refresh (clean / forced / mode switch) and pending partial (rescan). */
static volatile int g_pend_clean, g_pend_upd;
static volatile u32 g_pend_flags;
static int u_l = 1 << 30, u_t = 1 << 30, u_r = -1, u_b = -1, u_n;   /* union of updates since last clean */
static long g_clean_s = -1000;
/* [palma] sys.boox.epdc.sleep=1 (set by the Palma app as the screen turns off): draw every frame, because the
 * deferred motion clean cannot be carried once the display is off and the sleep page would never reach the glass.
 * [palma] Motion: an update that follows the previous one within motion_ms (scrolling, dragging) is drawn
 * with a fast waveform (motion_wf, default 1 = DU, valid in the UI scheme). Once idle for motion_clean_ms,
 * the fast-drawn area is redrawn once with wf 2 (grays back, no flash unless motion_clean_um=1). */
static volatile int g_pend_mclean, g_mdirty;
static int m_l = 1 << 30, m_t = 1 << 30, m_r = -1, m_b = -1;   /* fast-drawn area, under g_cmx */
/* motion_wf 0 = skip: send nothing while moving; the motion clean then draws the end state in one update. */
static int motion_wf(void) { int w = prop_int("persist.boox.epdc.motion_wf", 0); return w == 0 || w == 1 || w == 2 || w == 5 ? w : 0; }

static void normal_wf(u32 *wf, u32 *flags) {
    if (g_scheme == 4) { *wf = WF_A2; *flags = 0x2000; }   /* stock speed modes */
    else { *wf = (u32)prop_int("persist.boox.epdc.wf", WF_AUTO); *flags = (u32)prop_int("persist.boox.epdc.flags", 0); }
}
/* Motion clean: a flashing wf 2 redraw when motion_clean_um=1, else the normal waveform (persist.boox.epdc.wf). */
static void mclean_wf(u32 *wf, u32 *um, u32 *fl) {
    *um = prop_int("persist.boox.epdc.motion_clean_um", 0) ? 1 : 0;
    if (*um) { *wf = WF_GC; *fl = 0; } else normal_wf(wf, fl);
}
static void pend_clean(u32 flags) { g_pend_flags = flags; __atomic_store_n(&g_pend_clean, 1, __ATOMIC_RELEASE); }

/* ---- [palma] optional, address-dependent: composer refresh trigger + W/H globals -------------------
 * Off by default (persist.boox.epdc.addr=0). Enabled only after the composer file's sha256 equals the
 * analysed build AND the code words below match in memory. Addresses: re/ghidra/composer-epdc.md. */
#define COMPOSER_SHA256 "d95db8f2f1f46b006eaf9e14ef752681bb948ca118204ba766462b78857bbd5f"
#define VA_REFRESH_SCREEN 0x5ad1cu   /* sdm::HWCSession::DisplayConfigImpl::RefreshScreen(this): this+0x18 = HWCSession* */
#define VA_SESSION_GUARD  0x98748u   /* HWCSession::GetInstance() static guard byte */
#define VA_SESSION_PTR    0x98750u   /* HWCSession::GetInstance() static instance */
#define VA_PANEL_W        0x99ee0u   /* u32, written in Init */
#define VA_PANEL_H        0x99ee8u
static const struct { u32 va, word; } CODE_CHECK[] = {
    {0x5ad1c, 0xa9be7bfd}, {0x5ad28, 0xb00001f4}, {0x5ad2c, 0x912f8294}, {0x5ad3c, 0xb9406288},
    {0x5ad58, 0xf9400e68}, {0x5ad60, 0x91076100}, {0x5ad64, 0x9400aaec},             /* RefreshScreen */
    {0x4b7fc, 0xb0000268}, {0x4b800, 0x911d2108}, {0x4b808, 0xb0000273}, {0x4b810, 0xf943aa60}, /* GetInstance */
    {0x49d74, 0xb90ee148}, {0x49d78, 0xb90ee969},                                      /* Init: W/H stores */
};
static int g_addr_ok;        /* 0 unchecked, 1 verified, -1 refused */
static uptr g_base;

/* compact SHA-256 */
struct sha { u32 h[8]; unsigned char b[64]; u64 n; u32 bl; };
static const u32 K256[64] = {
    0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,
    0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,
    0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,
    0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
    0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,
    0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2};
#define ROR(x, n) ((x) >> (n) | (x) << (32 - (n)))
static void sha_blk(struct sha *s, const unsigned char *p) {
    u32 w[64], a, b, c, d, e, f, g, h;
    for (int i = 0; i < 16; i++) w[i] = (u32)p[4 * i] << 24 | (u32)p[4 * i + 1] << 16 | (u32)p[4 * i + 2] << 8 | p[4 * i + 3];
    for (int i = 16; i < 64; i++) {
        u32 s0 = ROR(w[i - 15], 7) ^ ROR(w[i - 15], 18) ^ (w[i - 15] >> 3), s1 = ROR(w[i - 2], 17) ^ ROR(w[i - 2], 19) ^ (w[i - 2] >> 10);
        w[i] = w[i - 16] + s0 + w[i - 7] + s1;
    }
    a = s->h[0]; b = s->h[1]; c = s->h[2]; d = s->h[3]; e = s->h[4]; f = s->h[5]; g = s->h[6]; h = s->h[7];
    for (int i = 0; i < 64; i++) {
        u32 t1 = h + (ROR(e, 6) ^ ROR(e, 11) ^ ROR(e, 25)) + ((e & f) ^ (~e & g)) + K256[i] + w[i];
        u32 t2 = (ROR(a, 2) ^ ROR(a, 13) ^ ROR(a, 22)) + ((a & b) ^ (a & c) ^ (b & c));
        h = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2;
    }
    s->h[0] += a; s->h[1] += b; s->h[2] += c; s->h[3] += d; s->h[4] += e; s->h[5] += f; s->h[6] += g; s->h[7] += h;
}
static void sha_init(struct sha *s) {
    static const u32 iv[8] = {0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19};
    memcpy(s->h, iv, sizeof iv); s->n = 0; s->bl = 0;
}
static void sha_add(struct sha *s, const unsigned char *p, unsigned long n) {
    s->n += n;
    while (n--) { s->b[s->bl++] = *p++; if (s->bl == 64) { sha_blk(s, s->b); s->bl = 0; } }
}
static void sha_hex(struct sha *s, char out[65]) {
    u64 bits = s->n * 8;
    unsigned char one = 0x80, z = 0;
    sha_add(s, &one, 1);
    while (s->bl != 56) sha_add(s, &z, 1);
    for (int i = 7; i >= 0; i--) { unsigned char c = (unsigned char)(bits >> (8 * i)); sha_add(s, &c, 1); }
    static const char hx[] = "0123456789abcdef";
    for (int i = 0; i < 32; i++) { u32 v = s->h[i / 4] >> (24 - 8 * (i % 4)); out[2 * i] = hx[(v >> 4) & 15]; out[2 * i + 1] = hx[v & 15]; }
    out[64] = 0;
}

static int verify_composer(void) {
    if (g_addr_ok) return g_addr_ok;
    g_addr_ok = -1;
    int fd = open("/proc/self/exe", O_RDONLY | O_CLOEXEC);
    if (fd < 0) { LOGW("addr path: cannot open /proc/self/exe (%d): refused", errno); return -1; }
    struct sha s; sha_init(&s);
    static unsigned char buf[16384];
    long n;
    while ((n = read(fd, buf, sizeof buf)) > 0) sha_add(&s, buf, (unsigned long)n);
    close(fd);
    char hex[65]; sha_hex(&s, hex);
    if (n < 0 || strcmp(hex, COMPOSER_SHA256)) { LOGW("addr path: composer sha256 %s != analysed build: refused", hex); return -1; }
    uptr base = (uptr)getauxval(AT_PHDR) - 0x40;   /* PIE executable, e_phoff 0x40 */
    if (*(const u32 *)base != 0x464c457f) { LOGW("addr path: no ELF header at %p: refused", (void *)base); return -1; }
    for (unsigned i = 0; i < sizeof CODE_CHECK / sizeof *CODE_CHECK; i++)
        if (*(const u32 *)(base + CODE_CHECK[i].va) != CODE_CHECK[i].word) {
            LOGW("addr path: code word at 0x%x differs: refused", CODE_CHECK[i].va);
            return -1;
        }
    g_base = base;
    g_addr_ok = 1;
    LOGI("addr path: composer verified (sha256 + %u code words), base %p", (unsigned)(sizeof CODE_CHECK / sizeof *CODE_CHECK), (void *)base);
    return 1;
}
static void composer_globals(void) {
    if (g_addr_ok != 1 || g_comp_w) return;
    u32 w = *(volatile u32 *)(g_base + VA_PANEL_W), h = *(volatile u32 *)(g_base + VA_PANEL_H);
    if (w && h) { g_comp_w = w; g_comp_h = h; LOGI("composer panel globals %ux%u", w, h); }
}
/* What DisplayConfig::RefreshScreen does: locker_[0], then HWCCallbacks::Refresh(display 0), which makes
 * SurfaceFlinger present a new frame. Called with a fake DisplayConfigImpl whose +0x18 is the session.
 * NEVER call with g_cmx or g_lock held: the present thread takes them inside presentDisplay. */
static int composer_refresh(void) {
    if (g_addr_ok != 1) return -1;
    if (!(__atomic_load_n((const unsigned char *)(g_base + VA_SESSION_GUARD), __ATOMIC_ACQUIRE) & 1)) return -1;
    void *session = *(void *volatile *)(g_base + VA_SESSION_PTR);
    if (!session) return -1;
    struct { void *pad[3]; void *session; } fake = {{0, 0, 0}, session};
    int (*rs)(void *) = (int (*)(void *))(g_base + VA_REFRESH_SCREEN);
    return rs(&fake);
}

/* ---- [palma] optional, address-free: the shim's own EPDC-only commit (persist.boox.epdc.own_commit) */
static int own_commit(void) {
    if (!real_commit || g_drm_fd < 0) return -1;
    u32 obj = g_fb_obj ? g_fb_obj : g_epdc_first;
    struct plane *p = plane_of(obj);
    if (!p || !p->cnt || !p->addr) return -1;
    void *rq = drmModeAtomicAlloc();
    if (!rq) return -1;
    pthread_mutex_lock(&g_cmx);
    int clean = g_pend_clean, mclean = !clean && g_pend_mclean && m_r > m_l;
    u32 wf, fl, um = 0;
    if (clean) { wf = WF_GC; um = 1; fl = g_pend_flags; }
    else if (mclean) mclean_wf(&wf, &um, &fl);
    else normal_wf(&wf, &fl);
    if (mclean) fill_upd(m_l, m_t, m_r, m_b, wf, um, fl);
    else fill_upd(0, 0, (int)g_W, (int)g_H, wf, um, fl);
    drmModeAtomicAddProperty(rq, obj, p->addr, (u64)(uptr)g_upd);
    drmModeAtomicAddProperty(rq, obj, p->cnt, 1);
    int r = real_commit(g_drm_fd, rq, 0 /*blocking*/, 0);
    if (r == 0) {
        if (clean || mclean) { g_pend_mclean = 0; g_mdirty = 0; m_l = m_t = 1 << 30; m_r = m_b = -1; }
        if (clean) g_pend_clean = 0;
        g_pend_upd = 0;
    }
    u32 mk = g_upd[0].update_marker;
    pthread_mutex_unlock(&g_cmx);
    drmModeAtomicFree(rq);
    LOGI("own commit plane %u wf 0x%x um %u flags 0x%x marker %u -> %d", obj, wf, um, fl, mk, r);
    return r;
}

/* ---- helper thread: idle clean, rescan, mode switch, forced refresh ------------------------------ */
static void *epdc_thread(void *unused) {
    (void)unused;
    u32 idle_us = 0;
    int rescanned = 1, last_force = prop_int("sys.boox.epdc.force", 0), attempts = 0;
    u64 last_try = 0;
    for (;;) {
        u32 period = (u32)prop_int("persist.boox.epdc.period_us", 100000);
        if (period < 10000) period = 10000;
        usleep(period);
        if (!prop_int("persist.boox.epdc.enable", 1)) continue;
        if (prop_int("persist.boox.epdc.addr", 0) && verify_composer() == 1) composer_globals();

        /* [palma] scheme: service.sh applies persist.boox.epdc.speed with ebcctl and then publishes the
         * applied scheme in sys.boox.epdc.scheme. Waveforms follow the applied scheme; a change is
         * followed by one full refresh, as stock (flags 0x20 into speed, 0x1000 back to normal). */
        int sc = prop_int("sys.boox.epdc.scheme", 2) == 4 ? 4 : 2;
        if (sc != g_scheme) { g_scheme = sc; pend_clean(sc == 4 ? 0x20u : 0x1000u); LOGI("scheme %d: full refresh pending", sc); }

        int force = prop_int("sys.boox.epdc.force", 0);   /* bump to request one full refresh */
        if (force != last_force) { last_force = force; pend_clean((u32)prop_int("persist.boox.epdc.clean_flags", 0x1000)); }

        u32 f = g_frames;
        if (f != g_done) { g_done = f; idle_us = 0; rescanned = 0; attempts = 0; continue; }
        idle_us += period;

        /* Rescan (Note5): a commit can carry a buffer whose lower rows are not drawn yet. Once idle for
         * rescan_ms, diff the last committed buffer again; a change becomes a pending update. */
        if (!rescanned && g_safe && g_last_fb && prop_int("persist.boox.epdc.diff", 1) && prop_int("persist.boox.epdc.rescan", 1) &&
            idle_us >= (u32)prop_int("persist.boox.epdc.rescan_ms", 300) * 1000u) {
            rescanned = 1;
            int x = 0, y = 0, r = 0, b = 0, d = -1;
            lock();
            struct fbent *e = fb_lookup(g_last_fb);
            if (e) d = process_frame(e, prop_int("persist.boox.lut.enable", 0), &x, &y, &r, &b);
            if (d == 1) {
                if (x < g_pl_) g_pl_ = x;
                if (y < g_pt) g_pt = y;
                if (r > g_pr) g_pr = r;
                if (b > g_pb) g_pb = b;
            }
            unlock();
            if (d == 1) { g_pend_upd = 1; LOGI("rescan found [%d %d %d %d]", x, y, r, b); }
        }

        /* Idle clean: after clean_after gestures, idle clean_idle_ms, at most once per clean_min_s.
         * [palma] 0 (off) by default: without a carrier (own_commit or addr refresh) the clean would ride
         * on the first frame of the next gesture. */
        int clean_after = g_dark ? prop_int("persist.boox.epdc.dark_clean_after", 0) : prop_int("persist.boox.epdc.clean_after", 0);
        lock();
        int spaced = mono_s() - g_clean_s >= prop_int("persist.boox.epdc.clean_min_s", 60);
        if (clean_after > 0 && ((u_n >= clean_after && spaced) || g_flip) && u_r >= 0 &&
            idle_us >= (u32)prop_int("persist.boox.epdc.clean_idle_ms", 1500) * 1000u) {
            g_clean_s = mono_s();
            LOGI("clean pending [%d %d %d %d] after %d gestures", u_l, u_t, u_r, u_b, u_n);
            u_l = u_t = 1 << 30; u_r = u_b = -1; u_n = 0; g_flip = 0;
            unlock();
            pend_clean((u32)prop_int("persist.boox.epdc.clean_flags", 0x1000));
        } else unlock();

        /* [palma] Motion clean: the fast-drawn area gets one wf 2 redraw after motion_clean_ms idle. */
        if (g_mdirty && !g_pend_mclean && idle_us >= (u32)prop_int("persist.boox.epdc.motion_clean_ms", 400) * 1000u) {
            g_pend_mclean = 1;
            LOGI("motion clean pending [%d %d %d %d]", m_l, m_t, m_r, m_b);
        }

        /* Carrier for pending work while idle. Default: none (rides on the next real commit). */
        if ((g_pend_clean || g_pend_upd || g_pend_mclean) && idle_us >= (u32)prop_int("persist.boox.epdc.carrier_ms", 200) * 1000u &&
            attempts < 3 && mono_us() - last_try >= 500000) {
            last_try = mono_us();
            if (prop_int("persist.boox.epdc.own_commit", 0)) { attempts++; own_commit(); }
            else if (prop_int("persist.boox.epdc.addr", 0) && prop_int("persist.boox.epdc.addr_refresh", 1) && g_addr_ok == 1) {
                attempts++;
                int r = composer_refresh();
                LOGI("composer refresh requested -> %d", r);
            }
        }
    }
    return 0;
}

__attribute__((constructor)) static void init(void) {
    pthread_t t;
    pthread_attr_t a;
    pthread_attr_init(&a);
    pthread_attr_setdetachstate(&a, PTHREAD_CREATE_DETACHED);
    int r = pthread_create(&t, &a, epdc_thread, 0);
    pthread_attr_destroy(&a);
    LOGI("palma shim loaded (v0 props + v2 diff; thread %d)", r);
}

/* ---- the commit hook ---------------------------------------------------------------------------- */
int drmModeAtomicCommit(int fd, void *req, u32 flags, void *user) {
    if (!real_commit) real_commit = (commit_fn)dlsym(RTLD_NEXT, "drmModeAtomicCommit");
    if (!req || !prop_int("persist.boox.epdc.enable", 1)) return real_commit(fd, req, flags, user);
    struct rreq *rq = (struct rreq *)req;
    if (!req_sane(rq)) {
        static u32 bn;
        if (++bn <= 3) LOGE("unexpected drmModeAtomicReq layout: request passed through untouched");
        return real_commit(fd, req, flags, user);
    }
    g_drm_fd = fd;
    if (!g_nplanes) probe_planes(fd);
    geometry(fd);
    int test = (flags & DRM_MODE_ATOMIC_TEST_ONLY) != 0;

    u32 best = 0, best_area = 0, nfb = 0, bw = 0, bh = 0, best_obj = 0, first_fb_obj = 0;
    for (u32 i = 0; i < rq->cursor; i++) if (rq->items[i].val && is_fb_prop(rq->items[i].obj, rq->items[i].prop)) {
        struct fbent *e = fb_lookup((u32)rq->items[i].val);
        u32 area = e ? e->w * e->h : 0;
        nfb++;
        if (!first_fb_obj) first_fb_obj = rq->items[i].obj;
        if (area > best_area) { best_area = area; best = (u32)rq->items[i].val; bw = e->w; bh = e->h; best_obj = rq->items[i].obj; }
    }
    {   /* debug: setprop sys.boox.epdc.logcommits N logs the next N commits with their fbs */
        static int logged, want_seen;
        int want = prop_int("sys.boox.epdc.logcommits", 0);
        if (want != want_seen) { want_seen = want; logged = 0; }
        if (logged < want) {
            logged++;
            LOGI("commit flags=0x%x items=%u nfb=%u best=%u %ux%u panel %ux%u", flags, rq->cursor, nfb, best, bw, bh, g_W, g_H);
            for (u32 i = 0; i < rq->cursor; i++) if (is_fb_prop(rq->items[i].obj, rq->items[i].prop)) {
                struct fbent *e = fb_lookup((u32)rq->items[i].val);
                LOGI("  plane obj=%u fb=%llu %ux%u", rq->items[i].obj, (unsigned long long)rq->items[i].val, e ? e->w : 0, e ? e->h : 0);
            }
        }
    }

    int send = 0, x = 0, y = 0, r = 0, b = 0;
    if (best) {
        g_last_fb = best;
        g_fb_obj = best_obj;
        /* [palma] Note5 guard: exactly one fb of >= 1872x1404. Palma: exactly one fb covering the panel
         * mode (1648x824). The Note5 panics came from the software EPDC's conversion of narrow planes;
         * the Palma drives a Lattice TCON instead, but the guard also keeps the diff and tone pass on the
         * one client target, so it stays on by default. */
        u32 mw = (u32)prop_int("persist.boox.epdc.minw", 0), mh = (u32)prop_int("persist.boox.epdc.minh", 0);
        if (!mw) mw = g_W;
        if (!mh) mh = g_H;
        int full = nfb == 1 && bw >= mw && bh >= mh;
        g_safe = full;
        if (!full && prop_int("persist.boox.epdc.reject", 1)) {
            static u32 rn;
            if (++rn <= 5 || rn % 100 == 0)
                LOGW("reject commit flags=0x%x nfb=%u largest %ux%u, need one >= %ux%u (#%u)", flags, nfb, bw, bh, mw, mh, rn);
            return -EINVAL;
        }
        /* [palma] Note5 ran the diff/tone pass on TEST_ONLY validations too. Here it runs on real commits
         * only, because the rect it finds decides whether THIS commit carries an update. */
        if (!test) {
            if (full && prop_int("persist.boox.epdc.diff", 1)) {
                int fence = -1;
                for (u32 i = 0; i < rq->cursor; i++)
                    if (rq->items[i].obj == best_obj && is_fence_prop(rq->items[i].obj, rq->items[i].prop)) fence = (int)(long long)rq->items[i].val;
                if (fence >= 0) {
                    struct pollfd pf = {fence, POLLIN, 0};
                    u64 f0 = mono_us();
                    int pr = poll(&pf, 1, prop_int("persist.boox.epdc.fence_ms", 1000));
                    long ms = (long)((mono_us() - f0) / 1000);
                    if (pr == 0 || ms >= 50) flog(pr == 0 ? ANDROID_LOG_WARN : ANDROID_LOG_INFO, "fence %s after %ld ms", pr == 0 ? "TIMEOUT" : "slow", ms);
                }
                u64 t0 = mono_us();
                lock();
                struct fbent *e = fb_lookup(best);
                int d = e ? process_frame(e, prop_int("persist.boox.lut.enable", 0), &x, &y, &r, &b) : -1;
                if (d == 1) {   /* merge a pending rescan rect */
                    if (g_pl_ < x) x = g_pl_;
                    if (g_pt < y) y = g_pt;
                    if (g_pr > r) r = g_pr;
                    if (g_pb > b) b = g_pb;
                }
                g_pl_ = g_pt = 1 << 30; g_pr = g_pb = -1;
                unlock();
                send = d != 0;          /* d == -1 (cannot map): update anyway, full screen */
                if (d < 0) { x = 0; y = 0; r = (int)g_W; b = (int)g_H; }
                static u32 pn;
                if (++pn <= 5 || pn % 500 == 0 || prop_int("sys.boox.epdc.verbose", 0))
                    LOGI("frame fb=%u d=%d [%d %d %d %d] %llu us", best, d, x, y, r, b, (unsigned long long)(mono_us() - t0));
            } else {
                send = 1; x = 0; y = 0; r = (int)g_W; b = (int)g_H;   /* cannot diff: every new frame updates */
            }
        }
    } else if (nfb && !test) {
        send = 1; x = 0; y = 0; r = (int)g_W; b = (int)g_H;   /* untracked fb: update full screen */
    }

    /* [palma] the plane that carries the update: the frame's plane, else the first EPDC-capable plane */
    u32 obj = best_obj ? best_obj : first_fb_obj;
    struct plane *ep = plane_of(obj);
    if (!ep || !ep->cnt || !ep->addr) { obj = g_epdc_first; ep = plane_of(obj); }
    int clean = 0, mclean = 0, fast = 0;
    u32 wf = 0, um = 0, fl = 0, mk = 0;
    u64 t_now = mono_us();
    pthread_mutex_lock(&g_cmx);
    if (!test && ep && ep->cnt && ep->addr) {
        if (g_pend_clean) { clean = 1; send = 1; }
        else if (g_pend_mclean && m_r > m_l) {   /* redraw the fast-drawn area (plus this frame's change) */
            mclean = 1;
            if (send && r > x) { if (m_l < x) x = m_l; if (m_t < y) y = m_t; if (m_r > r) r = m_r; if (m_b > b) b = m_b; }
            else { x = m_l; y = m_t; r = m_r; b = m_b; }
            send = 1;
        }
        else if (g_pend_upd) { send = 1; if (r <= x) { x = 0; y = 0; r = (int)g_W; b = (int)g_H; } }
        else if (send && g_scheme == 2 && prop_int("persist.boox.epdc.motion", 1) && !prop_int("sys.boox.epdc.sleep", 0) && g_last_upd_us &&
                 t_now - g_last_upd_us < (u64)prop_int("persist.boox.epdc.motion_ms", 150) * 1000u)
            fast = 1;
        int skip = fast && motion_wf() == 0;   /* moving, skip mode: no update now, the motion clean draws it */
        if (skip) {
            req_set(req, obj, ep->cnt, 0);
        } else if (send) {
            if (clean) { wf = WF_GC; um = 1; fl = g_pend_flags; x = 0; y = 0; r = (int)g_W; b = (int)g_H; }
            else if (mclean) mclean_wf(&wf, &um, &fl);
            else if (fast) { wf = (u32)motion_wf(); fl = 0; }
            else normal_wf(&wf, &fl);
            fill_upd(x, y, r, b, wf, um, fl);
            mk = g_upd[0].update_marker;
            req_set(req, obj, ep->addr, (u64)(uptr)g_upd);
            req_set(req, obj, ep->cnt, 1);                  /* CNT in 1..8: always 1, entry 0 only */
        } else {
            req_set(req, obj, ep->cnt, 0);                  /* explicit: no update on this commit */
        }
    }
    int ret = real_commit(fd, req, flags, user);
    if (!test && send && ret == 0) {
        if (clean || mclean) { g_pend_mclean = 0; g_mdirty = 0; m_l = m_t = 1 << 30; m_r = m_b = -1; }
        if (fast) {
            if (x < m_l) m_l = x;
            if (y < m_t) m_t = y;
            if (r > m_r) m_r = r;
            if (b > m_b) m_b = b;
            g_mdirty = 1;
        }
        if (clean) g_pend_clean = 0;
        g_pend_upd = 0;
    }
    pthread_mutex_unlock(&g_cmx);

    if (!test) {
        u64 now = mono_us();
        if (send && ret == 0 && !clean) {
            lock();
            if (x < u_l) u_l = x;
            if (y < u_t) u_t = y;
            if (r > u_r) u_r = r;
            if (b > u_b) u_b = b;
            if (!u_n || now - g_last_upd_us >= (u64)prop_int("persist.boox.epdc.burst_gap_ms", 300) * 1000u) u_n++;   /* a new gesture */
            unlock();
            g_last_upd_us = now;
        }
        if (send) {
            static u32 n;
            if (++n <= 5 || n % 500 == 0 || clean || mclean || ret || prop_int("sys.boox.epdc.verbose", 0))
                LOGI("update #%u plane %u wf 0x%x um %u flags 0x%x marker %u [%d %d %d %d]%s -> %d",
                     n, obj, wf, um, fl, mk, x, y, r, b, clean ? " (full refresh)" : mclean ? " (motion clean)" : fast ? " (fast)" : "", ret);
        }
        g_commit_us = now;
        g_frames++;
    }
    return ret;
}
