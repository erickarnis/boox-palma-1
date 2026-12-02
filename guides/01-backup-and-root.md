# 1. Full backup over EDL, then Magisk root

Tested on a Boox Palma (1st gen), firmware 4.0.2, from macOS (Apple silicon). Linux works the same way.
Root takes one partition write (`boot` of the active slot). Everything else is reads.

> Risk: writing a wrong image to the wrong partition can stop the device booting. The full backup in step 3 is what lets you recover over EDL. Don't skip it.

## 0. Tools

```bash
brew install android-platform-tools libusb
git clone --recurse-submodules https://github.com/bkerler/edl.git ~/palma/tools/edl
python3.12 -m venv ~/palma/tools/venv
~/palma/tools/venv/bin/pip install ~/palma/tools/edl
```

- edl needs Python ≥ 3.10 (macOS's `/usr/bin/python3` is 3.9).
- edl commit `2ce7cf2` (2026-11-26) crashes at start (`NameError: name 'ModuleType' is not defined`). If you hit that, check out the commit before it: `git -C ~/palma/tools/edl checkout 2ce7cf2~1` and reinstall.

## 1. Learn the device (adb, read-only)

Turn on **Settings → Apps → USB Debug Mode**, plug in, and accept the prompt on the Palma.

```bash
adb shell getprop ro.boot.slot_suffix          # active slot, e.g. _b
adb shell getprop ro.boot.verifiedbootstate    # orange = unlocked
adb shell ls -l /dev/block/by-name             # partition names (readable without root)
```

The Boox version (e.g. 4.0.2) isn't in any property. Read it from Boox **Settings → About Device → Version**.

> Tip: `adb pull` of `/system/...` files fails silently on this firmware. Use `adb exec-out cat <file> > <local>` and compare `sha256sum`.

## 2. Enter EDL

```bash
adb reboot edl
```

No adb? Use the button combo in step 5's rollback notes.

The screen may go blank or keep its last image. The Mac should show a USB device `05c6:9008` ("QUSB_BULK…", Qualcomm CDMA Technologies MSM). It can take up to a minute to appear.

Check that edl connects. It picks the loader by itself:

```bash
cd ~/palma/tools/edl
~/palma/tools/venv/bin/python edl.py printgpt --memory=ufs > ~/palma/notes/edl-printgpt.txt
```

Expected: `CPU detected: "SDM662"`, "Possibly unfused device detected", loader `Loaders/qualcomm/factory/sdm662/0014d0e100000000_d40eee56f3194665_FHPRG.bin` (SHA-256 `ebe49143d97005bbc0e1d47560a461a8f6692367493084cfb378cdaa43094217`). No custom or forum loader is needed on the Palma 1.

## 3. Back up every partition except `userdata`

```bash
~/palma/tools/venv/bin/python edl.py rl ~/palma/backup --memory=ufs --skip=userdata --genxml
```

About 5.5 GB at ~35 MB/s. You get `lun0/`–`lun5/` with each partition, the main and backup GPT copies, and `rawprogramN.xml` for each LUN.

Make a separate copy of the active slot's boot image (a second, independent read):

```bash
~/palma/tools/venv/bin/python edl.py r boot_b /full/path/boot_b_stock.img --memory=ufs
shasum -a 256 ~/palma/backup/lun4/boot_b.bin /full/path/boot_b_stock.img   # must match
```

> Use full paths. A `~` after a comma in edl's `a,b` lists isn't expanded by the shell.

Write a manifest and keep a second copy somewhere private:

```bash
cd ~/palma/backup && find . -type f ! -name SHA256SUMS -print0 | sort -z | xargs -0 shasum -a 256 > SHA256SUMS
```

Leave EDL:

```bash
~/palma/tools/venv/bin/python edl.py reset      # no --memory flag here; it's rejected
```

A `USBError(5, 'Input/Output Error')` right after the reset is normal: the device dropped off USB.

## 4. Patch the boot image with Magisk

Get Magisk only from [topjohnwu/Magisk releases](https://github.com/topjohnwu/Magisk/releases) and check its SHA-256 against the digest GitHub shows for the release.

```bash
adb install Magisk-vXX.X.apk
adb push boot_b_stock.img /sdcard/Download/
```

In Magisk: **Install → Next → Select and Patch a File →** `boot_b_stock.img` **→ Let's Go**. Then:

```bash
adb exec-out cat /sdcard/Download/magisk_patched-*.img > boot_b_magisk.img
```

Sanity checks: the size equals the partition size (100,663,296 bytes), the header is `ANDROID!`, the kernel is byte-identical to stock, and the ramdisk contains `overlay.d/sbin/magisk.xz`.

The bootloader is already unlocked, so `vbmeta` needs no change.

## 5. Write the patched image to the active slot only

```bash
adb reboot edl
~/palma/tools/venv/bin/python edl.py w boot_b /full/path/boot_b_magisk.img --memory=ufs --lun=4
~/palma/tools/venv/bin/python edl.py r boot_b /full/path/readback.img --memory=ufs --lun=4
shasum -a 256 boot_b_magisk.img readback.img      # must match
~/palma/tools/venv/bin/python edl.py reset
```

Replace `boot_b` with `boot_a` if your active slot is `_a`. On the tested device `boot_b` is LUN 4, sector 162918, 24576 sectors.

**Rollback** (if it doesn't boot): get back into EDL and write `boot_b_stock.img` back with the same `edl.py w` command.
- If adb still works (for example, the device fell back to the other slot), use `adb reboot edl`.
- If adb doesn't work, use the **button combo** (tested on a Palma 1): plug the USB cable into the computer, hold **power** until the screen flashes and the device restarts, then immediately hold **Volume Up + Volume Down**. Within a few seconds the computer sees `05c6:9008`. The screen keeps showing the BOOX logo, because e-ink holds the last image.
- Leave EDL with `edl.py reset`.
- Try the combo once *before* you write anything, so you know it works on your unit.

## 6. Two Boox gotchas after rooting

1. **Boox auto-freezes new apps.** The launcher disables every newly installed app (`pm` shows `enabled=3`) shortly after you leave it. A frozen Magisk can't show its Grant prompt, so `su` is refused. Fix: long-press the app in the app list → **Do not freeze**, and consider turning off "Automatically enable freezing after installing an app". Apply this to every root tool you install.
2. **A denied first `su` sticks.** If you ran `su` while Magisk was frozen, Magisk may have saved a Deny for **Shell**. Open Magisk → Superuser and switch Shell on.

Check root:

```bash
adb shell su -c id      # uid=0(root) … context=u:r:magisk:s0
```

Firmware 4.1.x/4.2 needs the [boox-ams-fix](https://github.com/dynamicfire/boox-ams-fix) module for Magisk; 4.0.2 does not.

## OTA warning

A Boox update installs into the other slot and boots it unrooted. Block OTA ([guide 2](02-debloat-and-block.md)) or re-root after updating.
