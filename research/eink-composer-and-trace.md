# E-ink updates in the composer, and a live trace

Palma 1, Boox 4.0.2 (2025-06-17 build). Two sources:
- static analysis of the vendor composer in Ghidra 12.2, done locally;
- a live trace with kernel uprobes ([`tools/eink-uprobe.sh`](../tools/eink-uprobe.sh)).

No Boox code is reproduced here. Addresses are file virtual addresses in `vendor.qti.hardware.display.composer-service` (SHA-256 `d95db8f2…bd5f`) and only apply to this build.

## Path of one e-ink update

1. **Request:** an app's view marks a dirty rectangle with a refresh mode. SurfaceFlinger collects these and sends them to the composer as HWC command **`0x08020000`**: a count, then `{left, top, right, bottom, mode}` int32 items (20 bytes each).
2. **Queue:** the composer's command parser (`0x3be4c`) appends the items to a global `std::vector` (`0x98538`) guarded by a mutex (`0x96930`).
3. **Commit:** on the next present of the primary display (`presentDisplay`, `0x44d5c`), the composer:
   - takes the list;
   - merges it into one full-screen update if a full-refresh mode is involved;
   - clips each item to the panel size (globals `0x99ee0` / `0x99ee8`);
   - fills an array of up to 8 **`onyxfb_update_data`** entries (40 bytes each).
4. **Kernel:** the array's address and count go to the kernel as DRM plane properties (`EPDC_UPDATE_PARMS_ADDR`, `EPDC_UPDATE_CNT`) on real, not test-only, atomic commits.

### `onyxfb_update_data` (as observed live)

| Field | Values seen |
|---|---|
| top, left, width, height | full screen = `0, 0, 1648, 824`, plus small partial rectangles |
| waveform | `0xff` auto (normal mode), `0x4` (speed modes), `0x2` (full refresh after a mode switch) |
| update_mode | `0` partial, `1` full |
| marker | increments by one per update |
| temp | always `20` |
| flags | `0x0` normal, `0x2000` speed modes, `0x1000` / `0x20` on the full refresh after switching to normal / speed |

**The panel's native scan is landscape 1648×824.** The portrait UI (824×1648) is rotated before the composer.

### SurfaceFlinger's `/dev/ebc` ioctls

During normal use and mode switches, SurfaceFlinger sent **only** control ioctls to `/dev/ebc`. No per-frame update went that way. Each takes a single int:

| ioctl | Values | Meaning (observed) |
|---|---|---|
| `0x7006` | 2 / 4 | 2 = normal (HD), 4 = speed modes. In HD mode it also flips to 4 briefly while scrolling (guess: automatic fast-while-scrolling) |
| `0x7024` | 0 / 1 / 2 | speed level: **0 = Balanced, 1 = Fast, 2 = Ultrafast**. Per-frame waveform and flags are the same for all three (`0x4` / `0x2000`), so the level is applied in the driver |
| `0x700a` | 0 / 1 | unknown |
| `0x7025`, `0x7009` | 1/0/3, 0 | unknown |
| `0x720f`, `0x7211`, `0x7210`, `0x7310` | 1, 0x80, 0 | unknown, sent around mode changes |

### DRM plane properties per frame (plane object 65)

| Prop id | Content |
|---|---|
| 16 | framebuffer (two buffers alternate) |
| 63 | pointer to the `onyxfb_update_data` array (likely `EPDC_UPDATE_PARMS_ADDR`) |
| 64 | entry count: 1, or 0 on frames without an e-ink update (likely `EPDC_UPDATE_CNT`) |
| 52 | `excl_rect_v1`: Qualcomm's standard plane exclusion rectangle, set by `DRMPlane::SetExclRect` (confirmed by tracing the caller). Re-sent when the layer setup changes; not e-ink related |

Property ids are assigned by the kernel at boot, so look them up by name rather than hard-coding them.

## What this means for the Note5 shim on the Palma

[jonaseck2/boox-note5](https://github.com/jonaseck2/boox-note5) runs LineageOS on a Note5, which has the same SoC and Boox build. Its shim has four hook points:

| Hook | On the Palma |
|---|---|
| v0: wrap `drmModeAtomicCommit`, add the e-ink plane props | Works as-is, but must build proper `onyxfb_update_data` entries (waveform/flags as above), skip test-only commits, and reset the count |
| v1: call the composer's `setEpdcList` at `0x40248` | **Doesn't exist on the Palma**: it's inlined. Proposed replacement (untested): add items to the vector at `0x98538` under the mutex at `0x96930`, then request a refresh the way the composer's own refresh routine does |
| v2: track framebuffers via `drmIoctl` ADDFB2/RMFB, diff frames | Works as-is |
| v3: tone curve before commit | Works as-is |

Constants to change for the Palma: panel 1648×824 (the composer keeps its own copy at `0x99ee0`/`0x99ee8`), and plane object 65 instead of the Note5's 69. Plane ids may vary by boot.

## Open questions

- Whether the kernel clears the update count between commits.
- What the composer command `0x08010000` is for (it stores a 64-bit value).
