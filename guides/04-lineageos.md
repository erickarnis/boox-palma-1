# 4. LineageOS 23.2 (Android 16) with a working e-ink screen

Working on a Palma 1 (Boox 4.0.2), 2026-12-02. LineageOS draws on the panel through Boox's own e-ink kernel driver, fed by a composer shim ported from [jonaseck2/boox-note5](https://github.com/jonaseck2/boox-note5).

> **Destructive.** This replaces the Boox system and erases `userdata`. You need the full EDL backup from [guide 1](01-backup-and-root.md), working EDL entry **without adb** (power until it restarts, then Vol Up + Vol Down), and a Magisk-patched `boot_b`. Everything below is for slot `_b`; check `ro.boot.slot_suffix`.

## What runs where

| Piece | Comes from |
|---|---|
| Kernel, vendor partition, e-ink driver, TCON firmware, waveform | Boox 4.0.2 (unchanged) |
| System | [MisterZtr LineageOS 23.2 GSI](https://sourceforge.net/projects/misterztr-gsi/files/LineageOS/Android%2016/), `20260524-GAPPS-EXT4` (EXT4, because the 4.19 kernel can't mount EROFS) |
| Boot | Magisk-patched `boot_b` plus three init files in `overlay.d` ([`lineageos/boot/`](../lineageos/boot)) |
| E-ink | [`lineageos/epdcshim/`](../lineageos/epdcshim): an `LD_PRELOAD` library inside the vendor composer, installed as a Magisk module |

## 1. Build the images (on a computer, nothing touches the device)

```bash
# super: keep vendor_b byte-identical, give system_b the GSI (fits: ~3.5 GiB free, GSI image 3.21 GiB)
python3 tools/lpinfo.py backup/lun0/super.bin
python3 tools/build_super.py backup/lun0/super.bin LineageOS-23.2-20260524-GAPPS-EXT4-GSI.img super_gsi.img

# vbmeta_b with verification off: flags (big-endian u32 at offset 120) = 3
python3 -c "import struct;d=bytearray(open('backup/lun4/vbmeta_b.bin','rb').read());struct.pack_into('>I',d,120,3);open('vbmeta_b_off.img','wb').write(d)"

# boot_b: Magisk boot + adb rc (with your ~/.android/adbkey.pub) + overlay-off rc + composer rc
python3 tools/bootimg_add.py boot_b_magisk.img b1.img overlay.d/palma-adb.rc palma-adb.rc
python3 tools/bootimg_add.py b1.img b2.img overlay.d/palma-gsi.rc lineageos/boot/palma-gsi.rc
python3 tools/bootimg_add.py b2.img boot_b_lineage.img overlay.d/boox-composer.rc lineageos/epdcshim/init/boox-composer.rc

# e-ink shim + module (Android NDK, API 30)
sh lineageos/epdcshim/build.sh && sh lineageos/epdcshim/test/run.sh
```

What the three rc files do:
- **`palma-adb.rc`** turns adb on and pre-authorizes your computer, so you can reach a fresh system with a blank screen. Test it on stock Boox across two boots before relying on it.
- **`palma-gsi.rc`** keeps hardware overlays off with SurfaceFlinger debug code 1008. Boox's kernel driver copies a full panel from any framebuffer put on a display plane, and **oopses the kernel** on the smaller layers LineageOS would use.
- **`boox-composer.rc`** swaps the stock composer for one started with the e-ink library preloaded.

## 2. Flash (EDL)

```bash
adb reboot edl
edl.py w boot_b boot_b_lineage.img --memory=ufs --lun=4
edl.py w super super_gsi.img --memory=ufs --lun=0
edl.py w vbmeta_b vbmeta_b_off.img --memory=ufs --lun=4
edl.py e metadata --memory=ufs --lun=0
edl.py e userdata --memory=ufs --lun=0
edl.py reset
```

Read back `boot_b`, `vbmeta_b` and the first 8 MiB of `super`, and compare hashes, before the reset.

Notes from the first boot:
- **The screen keeps the last Boox image** until the e-ink module is installed (step 3). Use adb and `adb exec-out screencap -p` to see what LineageOS shows.
- **Boox recovery after a failed first boot:** if it shows "Try again / Factory reset", try again once, then factory reset.
- **Crash-dump mode:** if the Mac sees `05c6:900e` (Qualcomm crash dump), the kernel panicked. `edl memorydump --pid=0x900e` saves the RAM, and the kernel log is in it.
- **Slot `_a` stops working.** Virtual A/B shares the space in `super`, so there's no automatic fallback; rollback is the EDL restore.

## 3. Magisk and the e-ink module (adb)

```bash
adb install Magisk.apk                       # then open it: "Requires additional setup" → OK (reboots)
adb shell /debug_ramdisk/su -c "magisk --install-module /data/local/tmp/boox_epdc-palma.zip"
(cd lineageos/modules && COPYFILE_DISABLE=1 tar -cf - palma-gsi-fixes) | adb shell /debug_ramdisk/su -c "tar -xf - -C /data/adb/modules"   # see below
adb reboot
```

After the reboot, `init.svc.boox_composer` should be `running`, and the composer's `/proc/<pid>/maps` should list `libbooxepdc.so`. The screen updates: a full refresh first, then partial updates.

[`palma-gsi-fixes`](../lineageos/modules/palma-gsi-fixes) does two things:
- **Fingerprint:** hides the fingerprint feature in **both** `/vendor/etc/permissions` and `/system/etc/permissions` (the GSI ships its own copy). The Palma 1 has no sensor; the vendor fingerprint service crash-loops and floods the log.
- **Portrait at every boot:** `wm user-rotation lock 3` and `wm fixed-to-user-rotation enabled`. Launchers ask for the natural orientation, which is landscape on this panel.

On macOS, set `COPYFILE_DISABLE=1` for `tar`. Otherwise hidden `._*` files end up in the module and get mounted too.

## 4. Settings

```bash
adb shell wm user-rotation lock 3                # 270°: upright portrait on the tested unit (1 is upside down)
adb shell wm fixed-to-user-rotation enabled      # ignore apps asking for the natural (landscape) orientation
adb shell wm density 260                          # 300 dpi leaves dialogs wider than the 439 dp portrait screen
adb shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural   # gesture nav: the 3-button bar sits on the left in this rotation and pushes apps right
adb shell svc power stayon true                   # optional while testing: no commits while the display sleeps
```

## 5. E-ink theme

Grayscale, a light theme, a plain white wallpaper and no animations. All of it stays after a reboot.

```bash
adb shell settings put secure accessibility_display_daltonizer 0          # 0 = monochromacy (grayscale)
adb shell settings put secure accessibility_display_daltonizer_enabled 1
adb shell cmd uimode night no                                              # light theme: dark text on white
adb shell settings put global window_animation_scale 0                     # the e-ink module already sets these three
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
```

Wallpaper: `cmd wallpaper` can't set an image, so copy a white PNG (portrait, 824×1648) into place as root. Write it as **both** `wallpaper_orig` and `wallpaper` (the crop file); the original alone does nothing. Then restart SystemUI.

```bash
python3 -c "import zlib,struct;w,h=824,1648;c=lambda t,d:struct.pack('>I',len(d))+t+d+struct.pack('>I',zlib.crc32(t+d));open('white.png','wb').write(b'\x89PNG\r\n\x1a\n'+c(b'IHDR',struct.pack('>IIBBBBB',w,h,8,0,0,0,0))+c(b'IDAT',zlib.compress((b'\x00'+b'\xff'*w)*h))+c(b'IEND',b''))"
adb push white.png /data/local/tmp/white.png
adb shell /debug_ramdisk/su -c "'cd /data/system/users/0 && for f in wallpaper_orig wallpaper; do cp /data/local/tmp/white.png \$f && chown system:system \$f && chmod 600 \$f && chcon u:object_r:wallpaper_file:s0 \$f; done && kill \$(pidof com.android.systemui)'"
```

`adb exec-out screencap` still shows colour: the grayscale filter is applied after the capture.

## What was fixed to get here

See [`lineageos/epdcshim/PORTING.md`](../lineageos/epdcshim/PORTING.md), "Found on the device". In short:
- **libdrm item layout:** the Palma's libdrm uses 16-byte atomic items (no cursor), so the Note5 code passed every frame through untouched.
- **Label:** the module library has to be labelled `vendor_file`.
- **How the composer runs:** as uid 1000 in its own SELinux domain.
- **Overlays:** kept off from boot, to avoid the kernel oops.

## Rollback to Boox

```bash
edl.py w super backup/lun0/super.bin --memory=ufs --lun=0
edl.py w metadata backup/lun0/metadata.bin --memory=ufs --lun=0
edl.py w vbmeta_b backup/lun4/vbmeta_b.bin --memory=ufs --lun=4
edl.py w boot_b <your Magisk or stock boot_b> --memory=ufs --lun=4
edl.py e userdata --memory=ufs --lun=0
edl.py reset
```

## Not done yet

- **Launcher:** LineageOS's Launcher3 draws a broken home screen on this panel (icons in a top row, cut off, no search bar). It lays out for the landscape natural orientation even with rotation allowed. **[Olauncher](https://f-droid.org/packages/app.olauncher/)** (F-Droid, text-only) works in portrait and suits e-ink: `adb install app.olauncher_114.apk && adb shell cmd role add-role-holder android.app.role.HOME app.olauncher 0`.
- **Refresh modes:** speed modes and ghosting tuning have no UI; set them with the `persist.boox.epdc.*` properties.
- **Boox apps:** NeoReader and the other Boox apps are untested on LineageOS.
- **Battery and standby:** behaviour not measured yet.
