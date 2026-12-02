# Boox Palma (1st gen) — backup, root, and beyond

Notes, guides, and small tools for the **original Boox Palma** (2023/24, not the Palma 2). They come from rooting one device end to end, with every step checked.

**Long-term goal:** run a current Android (LineageOS GSI) on the Palma while keeping the useful parts of Boox's software: e-ink refresh control, NeoReader, and the per-app refresh modes.

## Device facts (verified on a Palma 1)

| | |
|---|---|
| SoC | Qualcomm SM6115 "bengal" (Snapdragon 662), HWID `0x0014d0e1` |
| Firmware | Boox 4.0.2 (`2025-06-17_20-38_4.0.2-rel_0617_d4b9d37036`), Android 11, patch 2024-02-01 |
| Storage | UFS (SK hynix), 6 LUNs, 4096-byte sectors |
| Partitions | A/B slots, dynamic partitions (`super`), no `init_boot`/`vendor_boot` |
| Bootloader | Ships **unlocked** (`verifiedbootstate=orange`, `flash.locked=0`) but has no fastboot flashing; EDL is the only write path |
| EDL entry | `adb reboot edl`, or without adb: hold power until it restarts, then hold Vol Up + Vol Down (USB plugged in). Fastboot's `reboot-edl` is accepted but just reboots |
| Secure boot | Unfused (Qualcomm test-key PK hash), so the stock bkerler SDM662 loader works |
| Display | 824×1648 e-ink, Onyx software EPDC (`CONFIG_FB_ONYX_SOFTWARE_EPDC_SDM662_PERF`) |

The original Palma never got Boox firmware 4.1 (Boox's 4.1 rollout named the Palma 2 / 2 Pro), so 4.0.2 is the last firmware.

## Status (2026-12-02)

Done on one Palma 1 (Boox 4.0.2):
- Full EDL backup; Magisk root; EDL entry with and without adb.
- Debloat, telemetry/OTA host block, Vector (LSPosed) + OnyxTweaks patched for Android 11.
- The e-ink path mapped end to end: app → SurfaceFlinger → composer → DRM plane properties → kernel TCON driver. Every `/dev/ebc` ioctl seen in use is named.

- **LineageOS 23.2 (Android 16) runs with a working e-ink screen** ([guide 4](guides/04-lineageos.md)): Boox kernel and vendor, a GSI system, and an e-ink composer shim ported from the Boox Note5 project.

Next: refresh-mode controls on LineageOS, Boox apps (NeoReader) on LineageOS, battery and standby.

## Guides

1. [Full backup over EDL, then Magisk root](guides/01-backup-and-root.md)
2. [Debloat and block telemetry](guides/02-debloat-and-block.md)
3. [LSPosed (Vector) and OnyxTweaks on Android 11](guides/03-lsposed-onyxtweaks.md)
4. [LineageOS 23.2 (Android 16) with a working e-ink screen](guides/04-lineageos.md)

## Research

- [How Boox drives the e-ink screen, the sleep screen, and network hosts](research/boox-internals.md)
- [Route to a newer Android](research/newer-android.md)
- [E-ink updates in the composer, and a live trace](research/eink-composer-and-trace.md)

## Files

- [`modules/palma-hosts/`](modules/palma-hosts) — Magisk module that blocks Boox/Tencent telemetry and the Boox OTA host
- [`patches/onyxtweaks-android11.patch`](patches/onyxtweaks-android11.patch) — makes OnyxTweaks' settings app start on Android 11
- [`tools/eink-uprobe.sh`](tools/eink-uprobe.sh) — traces the e-ink update path with kernel uprobes (rooted, 4.0.2 only)
- [`tools/ebctool/`](tools/ebctool) — sets the e-ink scheme/speed level through `/dev/ebc`, with an allowlist of safe values
- [`tools/lpinfo.py`](tools/lpinfo.py), [`tools/build_super.py`](tools/build_super.py), [`tools/bootimg_add.py`](tools/bootimg_add.py) — inspect `super`, build a GSI `super`, add files to a boot ramdisk
- [`lineageos/`](lineageos) — boot rc files, the e-ink composer shim (Apache-2.0, from boox-note5) and the GSI fixes module

## Ground rules

- Back up **every** partition except `userdata` before writing anything. The backup holds device-unique data (`persist`, `modemst1/2`, `fsg`, `devinfo`…). Keep it private.
- Never write the bootloader-chain partitions (`xbl*`, `abl*`, `tz*`, `rpm*`, `hyp*`, `devcfg*`…).
- Write one partition at a time, then read it back and compare hashes.
- Nothing here contains Boox's code. Research notes describe it in our own words.

## Credits

- [bkerler/edl](https://github.com/bkerler/edl) and its Loaders
- [topjohnwu/Magisk](https://github.com/topjohnwu/Magisk)
- [JingMatrix/Vector](https://github.com/JingMatrix/Vector) (formerly LSPosed)
- [timschneeb/OnyxTweaks](https://github.com/timschneeb/OnyxTweaks)
- [jdkruzr/BooxPalma2RootGuide](https://github.com/jdkruzr/BooxPalma2RootGuide) — same method on the Palma 2
- [jonaseck2/boox-note5](https://github.com/jonaseck2/boox-note5) — LineageOS on a Note5, same SoC and Boox build

## License

MIT (see [LICENSE](LICENSE)), except:
- [`patches/onyxtweaks-android11.patch`](patches/onyxtweaks-android11.patch) modifies [OnyxTweaks](https://github.com/timschneeb/OnyxTweaks) and is under its license, GPL-3.0.
- [`lineageos/epdcshim/`](lineageos/epdcshim) is derived from [jonaseck2/boox-note5](https://github.com/jonaseck2/boox-note5) and stays Apache-2.0 (its own LICENSE and NOTICE).
