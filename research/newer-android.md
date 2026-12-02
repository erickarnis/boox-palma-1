# Route to a newer Android

**Update 2026-12-02: done. See [guide 4](../guides/04-lineageos.md).** The notes below are the planning that led there.

Goal: a current Android on the Palma 1, keeping what's useful from Boox.

## Facts that shape the options

- Boox shipped no Android 12+ firmware for the Palma 1, and no other Boox device on the same chip platform has been found with one. The Go Color 7 is Snapdragon 665, the Note Air 3 C is 680, and the Palma 2 is reportedly 690.
- The **Boox Note5 has the same SoC (HWID `0x0014d0e1`) and the same Boox build** as the Palma 1. [jonaseck2/boox-note5](https://github.com/jonaseck2/boox-note5) runs a LineageOS 23.2 GSI (Android 16) on it:
  - It keeps Boox's kernel, vendor partition and a Magisk-patched boot.
  - It writes `super` and `vbmeta_b` over EDL.
  - It drives e-ink with an `LD_PRELOAD` shim in the vendor composer.
  - Its notes say DSU fails, fastboot can't flash, and Google GSIs crash on the old kernel.
- On the Palma, Boox's e-ink control lives in the **system** partition (framework + SurfaceFlinger) and in the vendor composer. A GSI replaces the system side, so the e-ink "brain" has to be rebuilt. See [boox-internals.md](boox-internals.md).

## Porting the Note5 shim to the Palma

| | Note5 | Palma 1 |
|---|---|---|
| Panel | 1872×1404 | 824×1648 portrait UI; native scan 1648×824 |
| `/dev/ebc` | 10:53 | 10:61 |
| EPDC DRM props | in `libsdedrm.so` | in `libsdedrm.so` (same) |
| Composer EPDC command | `0x08020000` | `0x08020000` (same) |
| `setEpdcList` entry point | at `0x40248` | inlined; replacement proposed in [eink-composer-and-trace.md](eink-composer-and-trace.md) |

The shim's raw-DRM, frame-diff and tone-curve logic should carry over. Its direct entry point won't.

## Keeping Boox software on LineageOS

| Part | Outlook |
|---|---|
| Kernel, vendor, waveform, TCON, front light, touch | Kept as-is (same partitions) |
| NeoReader, dict, floatingbutton, other Boox apps | Install as normal apps. They reach Boox APIs by reflection and skip missing ones, so they should run but lose e-ink control until a compat layer provides those APIs. Untested |
| Per-app refresh modes | Rebuild: a small privileged service that applies a mode per foreground app (first step: `/dev/ebc` mode ioctl) |
| Launcher, settings, sleep screen (`com.onyx`), ksync | Need Boox's platform key and Boox framework classes. Signing can be worked around (re-sign with the GSI's key if it uses AOSP test keys, a signature-check bypass module, or stripping `sharedUserId`). The framework dependency is the real blocker |

## Next steps

1. ~~Ghidra on the Palma composer~~ and ~~live trace~~: done, see [eink-composer-and-trace.md](eink-composer-and-trace.md).
2. ~~Pin the `0x7024` mode mapping~~ and ~~identify prop 52~~ (done).
3. ~~Kernel source~~: not published; the Palma's own kernel was analysed instead (see [eink-composer-and-trace.md](eink-composer-and-trace.md)).
4. Test NeoReader on a GSI with no compat layer.
