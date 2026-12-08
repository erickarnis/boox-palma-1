# epdcshim-palma: porting the boox-note5 e-ink shim to the Boox Palma

Port of `device/epdcshim`, `device/ebcctl` and the composer part of `device/boox-adb.rc.template` from
[jonaseck2/boox-note5](https://github.com/jonaseck2/boox-note5) (commit `accfe0e7`, Apache-2.0, see `LICENSE`
and `NOTICE`). Target: Boox Palma (1st gen), LineageOS 23.2 GSI (Android 16) over the stock Boox 4.0.2 vendor
(Android 11), kernel and Magisk boot. Built 2026-12-02 on the laptop. **Not installed and not run on the device.**

## Files

| Path | What |
|---|---|
| `epdcshim/epdcshim.c` | the shim. Changed blocks are marked `[palma]` |
| `epdcshim/exports.map` | exports only `drmIoctl` and `drmModeAtomicCommit` |
| `epdcshim/stubs/libdrm.txt` | libdrm names for the link stub |
| `ebcctl/ebcctl.c` | `/dev/ebc` control tool (rewrite) |
| `module/` | Magisk module `boox_epdc`: `module.prop`, `post-fs-data.sh`, `service.sh` |
| `init/boox-composer.rc` | Magisk `overlay.d` rc: runs the composer with `LD_PRELOAD` |
| `build.sh` | NDK build: `build/libbooxepdc.so`, `build/ebcctl`, `build/module/boox_epdc/`, `build/boox_epdc-palma.zip`, `build/SHA256SUMS` |
| `selfcheck.sh` | static checks against the Palma's vendor binaries, writes `build/selfcheck.txt` |
| `test/run.sh` | host logic test of the commit hook with mocked libdrm (ASan/UBSan) |

Build: `./build.sh && ./selfcheck.sh && test/run.sh`. NDK `30.0.16248370`, `aarch64-linux-android30`,
`-mno-outline-atomics`, linked against the NDK API 30 `libc`/`liblog`/`libdl` and a names-only `libdrm.so` stub.

## What changed vs the Note5, and why

| Note5 | Palma | Why |
|---|---|---|
| **v1** main path: a thread calls the composer's `setEpdcList` at `0x40248` | **Removed.** | The function does not exist in the Palma composer: `CommitEpdc` is inlined into `CommandReader::parse` and only appends to a vector (`re/ghidra/composer-epdc.md` Q4). `0x40248` is mid-function here |
| **v0** behind `persist.boox.epdc.raw=0`: raw mode words (2305, 257, 16777220) as `waveform_mode`, `update_mode=1`, every commit incl. TEST_ONLY, plane = first plane with EPDC props | **v0 is the default path, done the stock way.** On every real (non-`TEST_ONLY`) commit that carries a changed frame: `onyxfb_update_data` entry 0 built like the stock composer (waveform `0xff`, update_mode 0, flags 0, temp 20, fresh marker), `EPDC_UPDATE_PARMS_ADDR` = static 8×40-byte array, `EPDC_UPDATE_CNT` = 1, on the plane that carries the frame. Every other real commit gets `CNT=0`. TEST_ONLY commits are left alone | Kernel: ADDR copies a fixed 320 bytes at set time, CNT is read and zeroed per commit, no bounds check, same marker = dropped, only entry 0 is used (`re/kernel/kernel-epdc.md`). libsdmcore already adds `CNT=0` (and its own ADDR) on every pipe of every real commit under a GSI: the shim **overwrites those items in place** (adds them if absent), so it does not depend on libdrm's duplicate order |
| Note5 was a software EPDC (kernel converts RGB to 4-bit and panicked on narrow planes) | Palma is a Lattice TCON fed by DSI video. The kernel ignores the rect and temp; the TCON gets one I2C mode write per update | Rect is still filled (diff rect, clamped) for logs and parity with stock |
| Panic guard: exactly one fb ≥ 1872×1404 (`minw` prop 1872, height hard-coded) | Exactly one fb ≥ panel W×H; `persist.boox.epdc.minw/minh` (0 = panel) | Palma geometry. Kept on by default: the Palma panic cause may not apply (TCON), but the diff/tone pass need the single client target |
| Geometry hard-coded 1872×1404 (+1920 virtual) | Panel W×H from, in order: `persist.boox.epdc.panel_w/h`; the composer's `0x99ee0/0x99ee8` (only with the verified addr path); the active CRTC mode (`drmModeGetCrtc`); default **1648×824** | No address needed in the default path. The live trace shows native landscape 1648×824 |
| ADDFB2 exports a dmabuf for `width >= 1872` | for fbs of at least half the panel area | Geometry can be unknown at the first ADDFB2 |
| Plane/prop ids: probe by name, but only the first EPDC plane | One table of all planes: `FB_ID`, `IN_FENCE_FD`, `EPDC_UPDATE_CNT`, `EPDC_UPDATE_PARMS_ADDR`, by name (Palma live: obj 65, props 16/63/64; Note5: 69). Logged at start. libdrm property objects are freed now | No hard-coded ids |
| Diff/tone pass ran on TEST_ONLY validations too | Real commits only | Its result decides whether *this* commit carries an update |
| Thread sends updates after frames (flip_ms wait, `list_mode` 0x904) | Thread only handles idle work: rescan, idle clean, forced refresh, scheme change. Updates ride on the commit itself, as stock | Same-frame semantics; no extra commit |
| Idle clean `0x13` via setEpdcList, on by default (`clean_after` 10) | Full refresh = waveform 2, update_mode 1, flags `0x1000` (stock "to normal"). **Off by default** (`clean_after` 0) | Under v0 a clean needs a commit to carry it. Without a carrier (below) it would flash on the first frame of the next gesture |
| — | Scheme-aware waveforms: `sys.boox.epdc.scheme` 4 → waveform 4 + flags `0x2000` (A2, stock speed modes); 2 → `persist.boox.epdc.wf` (0xff). A scheme change queues one full refresh with flags `0x20` (into speed) or `0x1000` (back), as stock | Waveform 4 only works in scheme 4, and 0xff does nothing in scheme 4 |
| — | Safety filters in `fill_upd`: waveform allowlist {0xff, 1, 2, 4, 5}; flags allowlist `0xf0|0x1000|0x2000|0x4000|0x8000|0x400000`; `0x200000` cleared unconditionally; CNT is always 1 | `0x200000` latches display_shutdown until reboot; 0x40000/0x10000/0x20000/0x1000000 are kernel-internal paths |
| — | `persist.boox.epdc.enable=0` = full pass-through (request untouched). The request layout (libdrm `drmModeAtomicReq`, item cursor) is checked per commit; on mismatch the shim passes through | Safe off switch; boot guard uses it |
| v3 tone curve on by default | Kept unchanged, **off by default** (`persist.boox.lut.enable=0`) | Its constants (floor 76, curve knee) were camera-calibrated on the Note5's waveforms; the Palma TCON pipeline is different |
| `prop_int` = `atoi` | `strtol(…, 0)`: props accept `0x…` | waveform/flag props |
| Freestanding build, own libc declarations, Homebrew clang, pulled or stub libc/liblog/libdl/libdrm | NDK clang + NDK headers/sysroot; only libdrm stubbed; only the two hooks exported; full RELRO | NDK requested; fewer hand-written prototypes |
| `ebcctl.S`: syscall-only asm, sends `0x700b` (force waveform) | `ebcctl.c` rewrite: `scheme 2|4`, `turbo 0|1|2`, `regal`, `enhance`, `init`, `mode normal|speed [T]`, `get regal|antiflicker|turbo` | `0x700b` is a no-op on the Palma's TCON driver. Scheme/turbo are what stock SF sends |
| `service.sh`: SF 1008 loop, animations off, Wi-Fi adb, front light mirror (`onyx_bl_br`), touch/pen rebinding, event log | SF 1008 loop, animations off, boot-guard reset, **`ebcctl init` + speed-mode watcher** | The dropped parts use Note5-only sysfs paths (`2-0024`, `wacom_ts`, `onyx_bl_*`) not checked on the Palma |
| `post-fs-data.sh` | Same (noatsecure, `primary_mixer_stages=1`, crash lifecycle, pstore, boot guard). New: with no `.prev` shim, the 3rd bad boot sets `persist.boox.epdc.enable=0` | |
| `boox-adb.rc.template` (adb key + composer) | `init/boox-composer.rc`: composer part only | The adb part is user-specific |

## Default features

| Feature | Default | Prop |
|---|---|---|
| v0: EPDC props on real commits (stock struct, fresh marker, CNT 1/0) | **on** | `persist.boox.epdc.enable` (1) |
| v2: ADDFB2/RMFB tracking + frame diff (update only when pixels changed) | **on** | `persist.boox.epdc.diff` (1) |
| Rescan of the last buffer after idle | **on** (rides on next commit unless a carrier is on) | `persist.boox.epdc.rescan` (1), `rescan_ms` (300) |
| Reject guard (one full-panel fb only) | **on** | `persist.boox.epdc.reject` (1), `minw`/`minh` (0 = panel) |
| v3 tone curve | off | `persist.boox.lut.enable` (0); all Note5 `persist.boox.lut.*` knobs unchanged |
| Idle clean (full refresh) | off | `persist.boox.epdc.clean_after` (0), `dark_clean_after` (0), `clean_idle_ms` (1500), `clean_min_s` (60), `burst_gap_ms` (300), `clean_flags` (0x1000) |
| Own EPDC-only commit as idle carrier (address-free) | off | `persist.boox.epdc.own_commit` (0) |
| Composer refresh as idle carrier + W/H globals (address-dependent) | off | `persist.boox.epdc.addr` (0), `addr_refresh` (1) |

Other knobs: `persist.boox.epdc.wf` (0xff) and `.flags` (0) for normal updates in scheme 2; `.panel_w/.panel_h`
(0 = auto); `.pad` (8); `.fence_ms` (1000); `.period_us` (100000); `.carrier_ms` (200).
Runtime: `sys.boox.epdc.force` (bump → one full refresh), `sys.boox.epdc.scheme` (written by `service.sh`
after the ioctl, read by the shim), `sys.boox.epdc.logcommits N`, `sys.boox.epdc.verbose 1`.
User-facing speed mode: `persist.boox.epdc.speed` (0 normal / 1 A2) and `persist.boox.epdc.turbo` (0/1/2), applied
by `service.sh` → `ebcctl mode …` → `sys.boox.epdc.scheme`.

## Safety guards

- Kernel rules: CNT is only ever 1 (never > 8), on real commits only; marker never 0 and never repeated;
  `0x200000` can never be sent (flag allowlist + explicit clear); only known waveforms; ADDR points to a
  static 320-byte array (the kernel always copies 320 bytes).
- Scheme 3 can never be sent: `ebcctl` refuses it, and `ebcctl` has no `0x700c` path (so no handwrite flag
  `0x40000`, no `0x200000`). The shim itself never opens `/dev/ebc`.
- Pass-through on `persist.boox.epdc.enable=0` and on an unexpected `drmModeAtomicReq` layout.
- Address path: off by default; enabled only if `/proc/self/exe` sha256 = `d95db8f2…bd5f` **and** 13 code words at
  `RefreshScreen` (`0x5ad1c`), `GetInstance` (`0x4b7f0`) and the Init W/H stores (`0x49d74`) match. The refresh is
  called from the shim thread only, never under the shim's locks (the present thread holds the composer's
  locks while it calls `drmModeAtomicCommit`). At most 3 carrier attempts per idle period, 0.5 s apart.
- Kept from the Note5: boot guard (3 unhealthy boots → previous shim, or pass-through), `.new` + `mv` install
  (never overwrite the mapped `.so`), crash reboot instead of dump mode, pstore save.

## Install (documented, not done)

1. **Boot image.** Add `init/boox-composer.rc` to the Magisk-patched `boot_b` ramdisk as `overlay.d/boox-composer.rc`
   (`magiskboot unpack`, `magiskboot cpio ramdisk.cpio "add 0644 overlay.d/boox-composer.rc boox-composer.rc"`,
   `magiskboot repack`). Before that, compare its `class/user/group/socket/onrestart/writepid` lines with the Palma's
   `/vendor/etc/init/vendor.qti.hardware.display.composer-service.rc` (in `vendor_b` of `backup/lun0/super.bin`).
   The rc defines `boox_composer` (same binary, no `capabilities`, `setenv LD_PRELOAD /vendor/lib64/libbooxepdc.so`)
   and swaps it in when the stock service starts.
2. **Module.** `build/boox_epdc-palma.zip` (or `build/module/boox_epdc/`) as Magisk module `boox_epdc`:
   ```
   /data/adb/modules/boox_epdc/
     module.prop  post-fs-data.sh  service.sh  ebcctl
     system/vendor/lib64/libbooxepdc.so      (644, u:object_r:vendor_file:s0) -> overlays /vendor/lib64/
   ```
   The Note5's `install.sh` (push to `/data/local/tmp`, verify sha256, `cp` to `libbooxepdc.so.new`, `chcon`,
   `mv -f`, keep `.prev`) applies unchanged apart from the module name; a Magisk app zip install also works for
   the first install. `/data/adb/magisk/magiskpolicy` must exist (post-fs-data uses it).
3. **Boot.** post-fs-data: `noatsecure` rule (else the linker drops `LD_PRELOAD`), `primary_mixer_stages=1`.
   Composer starts as `boox_composer` with the shim. late_start: `ebcctl init`, SF 1008 loop, animations off.
4. **Check (when the device is available):** `logcat -s boox-epdc` should show the plane table
   (expect obj 65 with props 16/63/64), `panel 1648x824 (crtc … mode)`, and `update #… plane 65 wf 0xff …`.
   `cat /proc/$(pidof vendor.qti.hardware.display.composer-service)/maps | grep booxepdc`.

**Rollback:** `setprop persist.boox.epdc.enable 0` (live pass-through); remove `/data/adb/modules/boox_epdc`
and the overlay.d rc (flash the previous `boot_b`) to return to the stock composer service.

## Untested / risks

- Nothing ran on the device. The logic is covered only by `test/run.sh` (mocked libdrm).
- Note5's own v0 attempt left the panel white; the Palma analysis attributes that to raw mode words in
  `waveform_mode`. First-light depends on that being right.
- Whether the TCON refreshes from CNT=1 updates alone, as the stock trace suggests, under a GSI commit cadence.
- FB size of the GSI client target (expected 1648×824; a padded or portrait fb trips the reject guard → check
  `reject commit` logs; tune `minw/minh` or `reject 0`). The GSI may need
  `ro.surface_flinger.primary_display_orientation` for a portrait UI on the landscape panel.
- `/dev/ebc` access from the Magisk service context and SF 1008 on Android 16: not checked.
- Own commit (plane-only blocking commit) and the composer refresh trigger are untested designs.
- `drmPrimeHandleToFD` is not imported by any Palma vendor lib, so its presence in the vendor libdrm is assumed
  (same Boox build as the Note5, where it loaded).
- The rc lines come from the Note5 (same Boox build), not yet compared with the Palma's vendor rc.

## Found on the device (2026-12-02, LineageOS 23.2 GSI on a Palma 1)

1. **libdrm item layout.** The Palma's vendor `libdrm.so` (sha256 e8c718c2…) uses the older 16-byte atomic item
   `{object_id, property_id, value}` with no per-item cursor (`drmModeAtomicAddProperty` indexes with `lsl #4`).
   The Note5-derived `struct ritem` had a cursor, so `req_sane()` rejected every request and the shim passed all
   commits through untouched ("unexpected drmModeAtomicReq layout"). Fixed; the test mock follows.
2. **Label.** Magisk mounts module files as `system_file`; vendor processes only load `vendor_file`. post-fs-data
   now runs `chcon u:object_r:vendor_file:s0` on the library.
3. **Start at boot.** `init/boox-composer.rc` in the boot ramdisk (Magisk overlay.d) works with the module's
   `noatsecure` rule; composer runs as `boox_composer` (uid 1000, groups graphics/drmrpc,
   `hal_graphics_composer_default`).
4. **Testing without a boot image.** `tools/composer-launch` (static) sets the exec context to
   `hal_graphics_composer_default`, drops to uid 1000 + groups 1003/1026, and execs the composer with
   `LD_PRELOAD`. Needs `magiskpolicy --live "allow magisk hal_graphics_composer_default process { transition noatsecure }"`.
   Running as root (uid 0) aborts in libqservice (CFI) after a failed binder registration.
5. **Display asleep = no commits.** Keep the GSI display awake while testing (`svc power stayon true`).
6. **Logging.** logd prunes uid 1000 under the GSI's log flood; the shim also appends to
   `/data/local/tmp/boox-epdc.log` if that file exists and is writable
   (`magiskpolicy --live "allow hal_graphics_composer_default shell_data_file file { open append write getattr }"`).
7. **Kernel oops on small layers.** Onyx's `onyx_tcon_display_extbuf_backup_from_fb` copies a full panel
   (1664×824×4) from any framebuffer set on a plane; a smaller GSI layer oopses the kernel. Keep HWC overlays
   disabled (SurfaceFlinger 1008) from boot; the shim's reject guard also refuses non-panel commits.
   `vendor.display.primary_mixer_stages` does not exist in the Palma's vendor build.
8. **Result.** Full refresh (wf 0xff) then partial updates with fresh markers; panel 1648×824 from CRTC 75.

## Motion (scrolling) and idle refreshes

Added after testing on the panel (2026-12-02):

| Property | Default | What it does |
|---|---|---|
| `persist.boox.epdc.motion` | 1 | An update that arrives within `motion_ms` (150) of the previous one counts as motion |
| `persist.boox.epdc.motion_wf` | 0 | 0 = **skip**: send nothing while moving, then one update of the moved area. 1 = DU while moving (fast, black and white) |
| `persist.boox.epdc.motion_clean_ms` | 400 | Idle time before the moved area is drawn |
| `persist.boox.epdc.motion_clean_um` | 0 | 1 = draw it with a flashing full refresh (wf 2, update_mode 1) |
| `persist.boox.epdc.ignore_origin` | 1 | Ignore pixel (0,0) in the diff |
| `sys.boox.epdc.sleep` | 0 | 1 = draw every frame (no motion skip). The Palma app sets it while it draws the sleep page |
| `persist.boox.epdc.addr` | 0 | Set to **1** on the analysed composer build: lets the shim ask the composer for a frame when idle, so pending updates are drawn without waiting for the next touch |

What the panel taught us:
- **Partial updates only redraw pixels whose image changed.** After DU frames, a partial wf 2 update of the same image does nothing, so greys never come back. Skip mode avoids DU; DU mode needs `motion_clean_um 1` (a flash).
- **Pixel (0,0) changes after commits** even when nothing on screen changes. Without `ignore_origin`, the rescan sends a 1-pixel update every few seconds, and `clean_after` then counts each one and flashes the screen every `clean_min_s`.
- **REAGL (0x700a) does nothing** on the TCON path. `persist.boox.epdc.wf 5` (GL16-class) is the gentler alternative to the default 0xff.
