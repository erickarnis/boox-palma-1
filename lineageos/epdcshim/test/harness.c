#include "../epdcshim/epdcshim.c"
#include <assert.h>
#include <stdio.h>
#include <sys/stat.h>
static struct { const char *k; char v[92]; } P[32]; static int np;
void setp(const char *k, const char *v) { for (int i = 0; i < np; i++) if (!strcmp(P[i].k, k)) { strcpy(P[i].v, v); return; } P[np].k = k; strcpy(P[np++].v, v); }
int __system_property_get(const char *n, char *v) { for (int i = 0; i < np; i++) if (!strcmp(P[i].k, n)) { strcpy(v, P[i].v); return (int)strlen(v); } v[0] = 0; return 0; }
/* libdrm mocks: plane 65 (FB_ID 16, IN_FENCE 17, ADDR 63, CNT 64), plane 70 (FB_ID 20, CNT 71, ADDR 72) */
static u32 planes[2] = {65, 70};
struct plane_res *drmModeGetPlaneResources(int fd) { static struct plane_res r = {2, planes}; return &r; }
void drmModeFreePlaneResources(struct plane_res *p) {}
static u32 pp65[4] = {16, 17, 63, 64}, pp70[3] = {20, 71, 72};
struct obj_props *drmModeObjectGetProperties(int fd, u32 o, u32 t) { static struct obj_props a = {4, pp65, 0}, b = {3, pp70, 0}; return o == 65 ? &a : &b; }
void drmModeFreeObjectProperties(struct obj_props *p) {}
struct prop_res *drmModeGetProperty(int fd, u32 id) {
    struct prop_res *p = calloc(1, sizeof *p); p->prop_id = id;
    strcpy(p->name, id == 16 || id == 20 ? "FB_ID" : id == 17 ? "IN_FENCE_FD" : id == 63 || id == 72 ? "EPDC_UPDATE_PARMS_ADDR" : "EPDC_UPDATE_CNT");
    return p; }
void drmModeFreeProperty(struct prop_res *p) { free(p); }
static u32 crtcs[1] = {90};
struct drm_res *drmModeGetResources(int fd) { static struct drm_res r; r.count_crtcs = 1; r.crtcs = crtcs; return &r; }
void drmModeFreeResources(struct drm_res *r) {}
struct drm_crtc *drmModeGetCrtc(int fd, u32 id) { static struct drm_crtc c = {90, 0, 0, 0, 1648, 824, 1}; return &c; }
void drmModeFreeCrtc(struct drm_crtc *c) {}
void *drmModeAtomicAlloc(void) { struct rreq *r = calloc(1, sizeof *r); r->size = 64; r->items = calloc(64, sizeof(struct ritem)); return r; }
void drmModeAtomicFree(void *r) {}
int drmModeAtomicAddProperty(void *req, u32 o, u32 p, u64 v) { struct rreq *r = req; r->items[r->cursor] = (struct ritem){o, p, v}; r->cursor++; return (int)r->cursor; }
static int fbfd[256];
int drmPrimeHandleToFD(int fd, u32 h, u32 fl, int *out) { char n[64]; sprintf(n, "%s/epdcshim-fb%u", getenv("TMPDIR") ? getenv("TMPDIR") : "/tmp", h); int f = open(n, O_RDWR | O_CREAT | O_TRUNC, 0600); ftruncate(f, 1664 * 4 * 824); *out = f; fbfd[h] = f; return 0; }
static int mock_ioctl(int fd, unsigned long r, void *a) { return 0; }
static int last_cnt, last_cnt_obj; static u64 last_addr; static int commits;
static int mock_commit(int fd, void *req, u32 fl, void *u) {
    struct rreq *r = req; commits++; last_cnt = -1; last_addr = 0;
    for (u32 i = 0; i < r->cursor; i++) {
        if (r->items[i].prop == 64 || r->items[i].prop == 71) { if (r->items[i].val) { last_cnt = (int)r->items[i].val; last_cnt_obj = r->items[i].obj; } else if (last_cnt < 0) last_cnt = 0; }
        if ((r->items[i].prop == 63 || r->items[i].prop == 72) && r->items[i].val == (u64)(uptr)g_upd) last_addr = r->items[i].val;
    }
    return 0; }
static struct rreq *sdm_req(u32 fb, int with_cnt0) { struct rreq *r = drmModeAtomicAlloc(); drmModeAtomicAddProperty(r, 65, 16, fb); if (with_cnt0) { drmModeAtomicAddProperty(r, 65, 63, 0xdead0000); drmModeAtomicAddProperty(r, 65, 64, 0); } return r; }
static void addfb(u32 id, u32 h, u32 w, u32 hh) { struct fb_cmd2 c = {0}; c.fb_id = id; c.width = w; c.height = hh; c.handles[0] = h; c.pitches[0] = 1664 * 4; drmIoctl(3, DRM_IOCTL_MODE_ADDFB2, &c); }
static void draw(u32 h, int x, int y, u32 v) { unsigned char *m = mmap(0, 1664*4*824, PROT_READ|PROT_WRITE, MAP_SHARED, fbfd[h], 0); ((u32 *)(m + y * 1664 * 4))[x] = v; munmap(m, 1664*4*824); }
int main(void) {
    real_commit = mock_commit; real_drm_ioctl = (ioctl_fn)mock_ioctl;
    setp("persist.boox.epdc.period_us", "20000");
    setp("persist.boox.epdc.motion", "0");   /* tests 1-14 send frames back to back */
    addfb(100, 1, 1648, 824);
    assert(fb_lookup(100) && fb_lookup(100)->dfd >= 0);
    int r = drmModeAtomicCommit(3, sdm_req(100, 0), 0x500, 0);   /* TEST_ONLY */
    assert(r == 0 && last_cnt == -1); printf("ok 1 TEST_ONLY: no EPDC props added\n");
    r = drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    assert(r == 0 && last_cnt == 1 && last_cnt_obj == 65 && last_addr); u32 m1 = g_upd[0].update_marker;
    assert(g_upd[0].waveform_mode == 0xff && g_upd[0].update_mode == 0 && g_upd[0].flags == 0 && g_upd[0].temp == 20 && g_W == 1648 && g_H == 824);
    printf("ok 2 first real frame: CNT 0->1 overwritten, ADDR=g_upd, wf 0xff marker %u rect %u,%u %ux%u\n", m1, g_upd[0].left, g_upd[0].top, g_upd[0].width, g_upd[0].height);
    r = drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    assert(last_cnt == 0); printf("ok 3 unchanged frame: CNT=0\n");
    draw(1, 500, 300, 0xff123456);
    r = drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    assert(last_cnt == 1 && g_upd[0].update_marker == m1 + 1 && g_upd[0].left <= 500 && g_upd[0].left + g_upd[0].width > 500 && g_upd[0].top <= 300 && g_upd[0].top + g_upd[0].height > 300);
    printf("ok 4 changed pixel: update rect %u,%u %ux%u marker %u\n", g_upd[0].left, g_upd[0].top, g_upd[0].width, g_upd[0].height, g_upd[0].update_marker);
    r = drmModeAtomicCommit(3, sdm_req(100, 0), 0x600, 0);
    assert(last_cnt == 0); printf("ok 5 no SDM CNT item, unchanged: explicit CNT=0 added\n");
    addfb(101, 2, 824, 1648);   /* portrait-sized buffer alone: not panel shape -> reject */
    r = drmModeAtomicCommit(3, sdm_req(101, 1), 0x500, 0);
    assert(r == -EINVAL); printf("ok 6 portrait 824x1648 fb rejected (reject guard)\n");
    struct rreq *two = sdm_req(100, 1); drmModeAtomicAddProperty(two, 70, 20, 101);
    r = drmModeAtomicCommit(3, two, 0x600, 0); assert(r == -EINVAL); printf("ok 7 two fbs rejected\n");
    setp("persist.boox.epdc.flags", "0x200020"); draw(1, 10, 10, 0xff000000);
    r = drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    assert(last_cnt == 1 && g_upd[0].flags == 0x20); printf("ok 8 flags 0x200020 stripped to 0x%x\n", g_upd[0].flags); setp("persist.boox.epdc.flags", "0");
    setp("sys.boox.epdc.scheme", "4"); usleep(200000);
    r = drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    assert(last_cnt == 1 && g_upd[0].waveform_mode == 2 && g_upd[0].update_mode == 1 && g_upd[0].flags == 0x20 && g_upd[0].width == 1648);
    printf("ok 9 scheme 4: full refresh wf 2 um 1 flags 0x20\n");
    draw(1, 20, 20, 0xff00ff00);
    r = drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    assert(last_cnt == 1 && g_upd[0].waveform_mode == 4 && g_upd[0].flags == 0x2000); printf("ok 10 scheme 4 updates: wf 4 flags 0x2000\n");
    setp("sys.boox.epdc.force", "1"); usleep(200000);
    r = drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    assert(g_upd[0].waveform_mode == 2 && g_upd[0].update_mode == 1 && g_upd[0].flags == 0x1000); printf("ok 11 forced refresh flags 0x1000\n");
    setp("persist.boox.epdc.wf", "3"); setp("sys.boox.epdc.scheme", "2"); usleep(200000);
    drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0); draw(1, 30, 30, 0xff0000ff);
    drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    assert(g_upd[0].waveform_mode == 0xff); printf("ok 12 disallowed wf 3 -> 0xff\n"); setp("persist.boox.epdc.wf", "255");
    setp("persist.boox.epdc.enable", "0"); r = drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0); assert(last_cnt == 0 && !last_addr); printf("ok 13 enable=0 passes through untouched\n");
    setp("persist.boox.epdc.enable", "1");
    setp("persist.boox.epdc.own_commit", "1"); setp("sys.boox.epdc.force", "2"); int c0 = commits; usleep(600000);
    assert(commits > c0 && last_cnt == 1 && g_upd[0].update_mode == 1); printf("ok 14 idle own_commit carries the pending full refresh\n");
    setp("persist.boox.epdc.own_commit", "0"); usleep(300000);
    setp("persist.boox.epdc.motion", "1"); setp("persist.boox.epdc.motion_clean_ms", "100"); setp("persist.boox.epdc.motion_wf", "1");
    draw(1, 100, 100, 0xff111111); drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    assert(last_cnt == 1 && g_upd[0].waveform_mode == 0xff); printf("ok 15 first frame of a gesture: normal wf 0xff\n");
    draw(1, 120, 400, 0xff222222); drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    assert(last_cnt == 1 && g_upd[0].waveform_mode == 1 && g_upd[0].flags == 0 && g_mdirty); u32 fl_ = g_upd[0].left, ft = g_upd[0].top, fr = fl_ + g_upd[0].width, fb = ft + g_upd[0].height;
    printf("ok 16 next frame within motion_ms: fast wf 1 rect %u,%u-%u,%u\n", fl_, ft, fr, fb);
    usleep(300000); assert(g_pend_mclean);
    drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    assert(last_cnt == 1 && g_upd[0].waveform_mode == 0xff && g_upd[0].update_mode == 0 && g_upd[0].left == fl_ && g_upd[0].top == ft && g_upd[0].left + g_upd[0].width == fr && !g_pend_mclean && !g_mdirty);
    printf("ok 17 after idle: motion clean normal wf um 0 on the fast-drawn rect\n");
    usleep(200000); drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0); assert(last_cnt == 0); printf("ok 18 then quiet: CNT=0\n");
    setp("sys.boox.epdc.scheme", "4"); usleep(200000); drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    draw(1, 140, 140, 0xff333333); drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    assert(g_upd[0].waveform_mode == 4 && !g_mdirty); printf("ok 19 scheme 4: A2 as before, no motion path\n");
    setp("sys.boox.epdc.scheme", "2"); setp("persist.boox.epdc.motion_wf", "0"); usleep(300000);
    drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);   /* scheme change: full refresh */
    usleep(300000); draw(1, 200, 200, 0xff444444); drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    assert(last_cnt == 1 && g_upd[0].waveform_mode == 0xff); u32 mk0 = g_upd[0].update_marker;
    draw(1, 300, 600, 0xff555555); drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    assert(last_cnt == 0 && g_mdirty && g_upd[0].update_marker == mk0); printf("ok 20 skip mode: moving frame sends CNT=0, area remembered\n");
    usleep(300000); assert(g_pend_mclean); setp("persist.boox.epdc.wf", "5");
    drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    assert(last_cnt == 1 && g_upd[0].waveform_mode == 5 && g_upd[0].update_mode == 0 && g_upd[0].left <= 300 && g_upd[0].left + g_upd[0].width > 300 && g_upd[0].top <= 600 && g_upd[0].top + g_upd[0].height > 600 && !g_mdirty);
    printf("ok 21 skip mode: one update (normal wf, here 5) of the skipped area after idle\n");
    usleep(300000); draw(1, 0, 0, 0xff777777); drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    assert(last_cnt == 0); printf("ok 22 pixel (0,0) change ignored\n");
    setp("persist.boox.epdc.ignore_origin", "0"); usleep(300000); draw(1, 0, 0, 0xff888888); drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    assert(last_cnt == 1); printf("ok 23 ignore_origin=0: pixel (0,0) updates again\n"); setp("persist.boox.epdc.ignore_origin", "1");
    setp("persist.boox.epdc.motion", "1"); setp("persist.boox.epdc.motion_wf", "0"); setp("sys.boox.epdc.scheme", "2"); usleep(300000);
    draw(1, 210, 210, 0xff121212); drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    setp("sys.boox.epdc.sleep", "1"); draw(1, 220, 620, 0xff343434); drmModeAtomicCommit(3, sdm_req(100, 1), 0x600, 0);
    assert(last_cnt == 1); printf("ok 24 sleep=1: a quick second frame is drawn, not skipped\n"); setp("sys.boox.epdc.sleep", "0");
    printf("ALL OK (%d commits)\n", commits); return 0; }
