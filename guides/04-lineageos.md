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

**Turn off doze (ambient display).** LineageOS runs its doze service whenever the screen is off. Nothing shows on this panel, but it holds a `dream:doze` wake lock, so the processor never suspends (measured: over 3 hours awake with the screen off). Also turn off the charging screensaver:

```bash
for k in doze_enabled doze_always_on doze_pulse_on_pick_up doze_tap_gesture doze_double_tap_gesture doze_wake_screen_gesture doze_quick_pickup_gesture screensaver_enabled; do adb shell settings put secure $k 0; done
adb shell dumpsys power | grep mWakefulness    # screen off: Asleep, not Dozing
```

**Touch can die after the screen sleeps.** Boox's touch driver (`fts_ts`) suspends on Boox's power-state notifier when the system enters "mem" and resumes only when the state leaves it; with doze off that resume can be missed, and the screen wakes with touch dead (`/sys/bus/i2c/drivers/fts_ts/1-0008/fts_irq` shows `irq_depth:1`). Restarting the driver brings it back: `echo 1-0008 > /sys/bus/i2c/drivers/fts_ts/unbind; echo 1-0008 > /sys/bus/i2c/drivers/fts_ts/bind` (root). The Palma app does this by itself at every screen-on when it finds the chip suspended (or stuck in gesture mode).

**Sleep page.** Android powers the display down before any app can draw, and e-ink keeps the last image, so a sleeping Palma would show whatever app was open and look awake. At screen-off the Palma app sets `sys.boox.epdc.sleep 1` (the shim then draws every frame instead of deferring "motion"), opens the clock page marked "Asleep. Press the power button to wake.", wakes the display for about 1.4 s so the page is drawn, and sleeps again. The app ignores that second screen-on and screen-off.

**Tap to wake.** Android ignores touches while the screen is off, and e-ink still shows the last image, so the Palma looks awake when it is not. At screen-off the Palma app starts `getevent -qc 1` on the touchscreen (root); the first touch wakes the screen and closes the clock page, so one tap opens the last app. In deep sleep (on battery) the processor is off, so the app also arms the FocalTech gesture mode (`echo 1 > /sys/bus/i2c/drivers/fts_ts/1-0008/fts_gesture_mode`): Boox's suspend code then leaves the chip listening, and a double tap sends `KEY_POWER`.

While it is charging, the Palma never suspends anyway: Boox's kernel holds `onyx_charging_lock` and the USB controller stays awake. Measure standby on battery (`adb shell dumpsys batterystats` after reconnecting).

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

Wallpaper: set a plain white one through Android's own API, so it also recomputes the wallpaper colours (the lock screen then uses dark text). [`lineageos/palma-pager`](../lineageos/palma-pager) has a one-shot activity for this (install it in step 6):

```bash
adb shell am start -n palma.pager/.WhiteWallpaper
```

Lock screen: hide notifications, so it shows only the clock and date. Leave high-contrast text off: on Android 16 it draws black boxes behind text.

```bash
adb shell settings put secure lock_screen_show_notifications 0
```

`adb exec-out screencap` still shows colour: the grayscale filter is applied after the capture. The lock screen keeps a light grey tint (SystemUI's fixed scrim); there is no setting for it.

## 6. Scrolling, page turns and refresh

The e-ink module draws **nothing while the screen moves** and then one update of the area that moved, so scrolling becomes discrete jumps ("skip mode", the default). Two settings help:

```bash
adb shell /debug_ramdisk/su -c "setprop persist.boox.epdc.addr 1"   # composer build verified by sha256: lets the shim draw pending updates while idle
adb shell /debug_ramdisk/su -c "setprop persist.boox.epdc.wf 5"     # optional: GL16-class waveform, less dark flicker than the default 0xff (255)
```

All properties are in [`PORTING.md`](../lineageos/epdcshim/PORTING.md), "Motion (scrolling) and idle refreshes". Leave `clean_after` at 0 unless you want periodic full refreshes for ghosting.

**Volume keys turn pages:** [`lineageos/palma-pager`](../lineageos/palma-pager) is a small accessibility service. Vol Down = next page, Vol Up = previous page; while audio plays or in a call the keys change the volume as usual.

```bash
sh lineageos/palma-pager/build.sh          # Android SDK build-tools 35 + JDK 17+, no Gradle
adb install lineageos/palma-pager/palma-pager.apk
adb shell settings put secure enabled_accessibility_services palma.pager/.PagerService
adb shell settings put secure accessibility_enabled 1
```

The service starts once the phone is unlocked after boot. Keys injected with `adb shell input keyevent` skip it; test with the real buttons.

## 7. Apps that suit e-ink

Rather than patching phone apps, use apps made for e-ink:

| App | Source | Notes |
|---|---|---|
| [inkOS](https://github.com/gezimos/inkOS) | GitHub releases (check the asset's SHA-256 digest) | Home screen made for e-ink: text, paged, no internet permission. `adb shell cmd role add-role-holder android.app.role.HOME app.inkos 0` |
| [Olauncher](https://f-droid.org/packages/app.olauncher/) | F-Droid | Simpler text-only home screen (fallback) |
| [Fossify File Manager](https://f-droid.org/packages/org.fossify.filemanager/) | F-Droid | Files. Pick the black-and-white theme in its settings |
| [KOReader](https://f-droid.org/packages/org.koreader.launcher.fdroid/) | F-Droid (arm64 build) | Reader with real pages. See below |
| [EinkBro](https://f-droid.org/packages/info.plateaukao.einkbro/) | F-Droid | Browser with page buttons. Works as is |
| NeoReader, Dictionary | your own Boox system | See below |
| Boox Calculator, Clock, Music, Voice Recorder, Gallery | your own Boox system | Install as normal apps |

Check each F-Droid APK's SHA-256 against `https://f-droid.org/repo/index-v2.json` before installing.

**KOReader** asks for landscape, which is the natural orientation of this panel, so Android letterboxes it into a strip. Force portrait, and give it file access:

```bash
adb shell am compat enable OVERRIDE_ANY_ORIENTATION org.koreader.launcher.fdroid
adb shell am compat enable OVERRIDE_UNDEFINED_ORIENTATION_TO_PORTRAIT org.koreader.launcher.fdroid
adb shell appops set --uid org.koreader.launcher.fdroid MANAGE_EXTERNAL_STORAGE allow
```

**Boox apps.** Pull them from your device before you flash (`pm path`, then `adb exec-out cat`). They are Boox's software: keep them on your own machine and don't share them. What happens on LineageOS:
- `com.onyx` (Boox launcher, library, settings) and `com.onyx.android.ksync` can't be installed: they run as the system user and need Boox's platform key. So NeoReader has no library and no icon; open books in it with "Open with" from a file manager.
- Google Play Protect blocks the Boox apps for targeting an older Android. Turn off its adb scan while you install, then turn it back on: `adb shell settings put global verifier_verify_adb_installs 0` … `adb shell settings delete global verifier_verify_adb_installs`. Also pass `--bypass-low-target-sdk-block` to `adb install`.
- **NeoReader and Dictionary need repacking.** Their v1 signatures claim a v2 signature that isn't there (Android only checks this for non-system apps), and their APKs carry no native code: on Boox they ran 64-bit and loaded their libraries from `/system/lib64`. Repack each one: remove the `META-INF` signature files and `lib/armeabi-v7a/wrap.sh`, add the libraries it loads (the `System.loadLibrary` names plus their non-NDK `NEEDED` dependencies, taken from stock `system/lib64` in your `super` backup) under `lib/arm64-v8a/` stored uncompressed, then `zipalign -P 16` and sign with your own key. NeoReader needs 37 libraries (including Boox's `libc++.so`), Dictionary 20.
- Their Boox-specific e-ink calls find no Boox framework and are skipped; the e-ink module handles refresh for them like any other app.
- Reinstall [`modules/palma-hosts`](../modules/palma-hosts) ([guide 2](02-debloat-and-block.md)) before using them online: the LineageOS wipe removes it.

**Settings: Palma.** [`lineageos/palma-pager`](../lineageos/palma-pager) is also an e-ink settings app, "Palma" in the app list (or hold Vol Up anywhere). Each setting is one sentence of state with its buttons beside it, black on white, in pages turned with the volume keys:
- Page 1: Wi-Fi (on/off, choose a network and type its password), Bluetooth, front light (Boox brightness 0–28 and warmth 0–24, which Android's own brightness slider doesn't reach; tap a level in each scale, 1 is the dimmest before off, 24 the warmest; [`palma-gsi-fixes`](../lineageos/modules/palma-gsi-fixes) sets the light at boot from `persist.palma.light.br` / `.ct`, default 1 and 24), refresh (full refresh now).
- Page 2, sound and quiet: media volume (a scale, since the volume keys turn pages), Do Not Disturb, airplane mode.
- Page 3, refresh: the default scrolling mode (jump or black and white) and waveform, clean-up refresh, and **per-app refresh**: any app can have its own scrolling mode and waveform, switched by the pager service when that app comes to the front (Boox-style).
- Page 4, display and sleep: text size, display size, sleep timeout.
- Page 5, device: volume keys, screen upright or upside down, clock page on/off, links into Android settings (including Keyboard).

**App switcher:** hold Vol Down (or open "Recent apps" from the launcher) for Palma's Recent apps: four cards per page, most recent first, each with the top of the app's last screen in greyscale (Android's own task snapshot, read over root from `/data/system_ce/0/snapshots/`), its name, how long ago it was used and a Close strip; tap a card to switch. It reads `dumpsys activity recents` and closes with `am stack remove <task>` (root). Android's own swipe-up-and-hold recents still works but is an animated carousel; use the volume key instead.

**Notifications, power menu, volume and battery.** Palma replaces Android's versions, opened by the usual gestures:
- Swipe down from the top edge: Palma's notifications page (tap to open, Clear, Clear all). The pager service switches the system shade off with `cmd statusbar send-disable-flag statusbar-expansion` while it runs (and back on if it stops), and turns heads-up banners off. SystemUI's own top-edge detector cancels the touch partway down, so Palma counts a downward cancel as the swipe. Grant access once: `adb shell cmd notification allow_listener palma.pager/palma.pager.NotifService`.
- Hold power: Palma's power page (Sleep now, Restart, Power off, confirmed on the page; before power-off it draws an "off" page that the e-ink glass keeps). Setup: `adb shell cmd role add-role-holder android.app.role.ASSISTANT palma.pager 0` and `adb shell settings put global power_button_long_press 5` (5 = launch the assistant).
- Volume keys while audio plays (or with page turning off): Palma's level box instead of the animated system slider.
- Battery: Palma page 6.

**Keyboard:** [Simple Keyboard](https://f-droid.org/packages/rkr.simplekeyboard.inputmethod/) (F-Droid, no internet permission). In its settings turn off "Popup on keypress" (every pop-up is two more screen updates) and pick a light theme. `adb shell ime set rkr.simplekeyboard.inputmethod/.latin.LatinIME`.

**Testing note:** `adb shell am force-stop palma.pager` unbinds the pager service until accessibility settings change; re-enable it with the two `settings put secure ...` lines above.

It needs root: grant it in Magisk the first time. Every tap makes one screen update (no pressed states, no interim messages); turn off Magisk's toast for it (Magisk → Superuser → Palma → notifications off), since each toast is two more updates. The design is recorded in [`DESIGN.md`](../lineageos/palma-pager/DESIGN.md).

**Lock screen.** Android's lock screen can't be replaced by an app, so remove the PIN (Settings → Security → Screen lock → None), turn off the swipe screen too (`adb shell locksettings set-disabled true`), and use the clock page in [`palma-pager`](../lineageos/palma-pager): time, date and battery in black on white, tap to open. The pager service puts it on top when the screen turns off, so it is already there at wake. Turn it off with `adb shell pm disable palma.pager/.LockActivity`. With a PIN kept, it shows over Android's lock screen and a tap brings up the PIN pad.

**Don't launch apps with `adb shell monkey`** while testing: it turns auto-rotate back on. Use `adb shell am start -n <package>/<activity>`.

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

- **Lock screen with a PIN:** Android's own lock screen keeps its light grey scrim.
- **Battery and standby:** behaviour not measured yet.
- **NeoReader:** no library or icon without the Boox launcher.
