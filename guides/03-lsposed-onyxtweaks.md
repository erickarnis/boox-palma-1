# 3. LSPosed (Vector) and OnyxTweaks on Android 11

Needs root ([guide 1](01-backup-and-root.md)).

## Vector (LSPosed)

JingMatrix's LSPosed fork is now called **Vector**: [releases](https://github.com/JingMatrix/Vector/releases). v2.2 supports Android 8.1–17 and works with Magisk's built-in Zygisk.

```bash
adb push Vector-v2.2-3080-Release.zip /data/local/tmp/vector.zip
adb shell su -c "magisk --sqlite \"REPLACE INTO settings (key,value) VALUES('zygisk',1)\""
adb shell su -c "magisk --install-module /data/local/tmp/vector.zip"
adb reboot
```

Check the zip's SHA-256 against the digest on the release page first. After the reboot, open the manager from the **Vector notification** (it has no app icon).

## OnyxTweaks: crashes on Android 11 without a patch

[OnyxTweaks](https://github.com/timschneeb/OnyxTweaks) targets the Go Color 7 on Android 12. On the Palma's Android 11, its settings app crashes at launch with:

```
Resources$NotFoundException: Resource ID #0x460600f8
```

**Cause:** `app/src/main/res/values/colors.xml` points six surface colours at Material's `m3_ref_palette_dynamic_neutral*`. Material only defines those on Android 12+ (API 31). The crash happens with or without Vector.

**Fix:** [`patches/onyxtweaks-android11.patch`](../patches/onyxtweaks-android11.patch).
- The dynamic colours move to `values-v31/colors.xml`, so Android 12+ behaves as before.
- The base file uses Material's static colours of the same tone (`m3_ref_palette_neutral*`).

Build it yourself (OnyxTweaks is GPL-3.0):

```bash
git clone https://github.com/timschneeb/OnyxTweaks && cd OnyxTweaks
git apply /path/to/onyxtweaks-android11.patch
echo "sdk.dir=$ANDROID_HOME" > local.properties     # Android SDK with platform 36 / build-tools 35
JAVA_HOME=/path/to/jdk21 ./gradlew :app:assembleRelease
```

The release build signs with your debug key when no release keystore is set. Uninstall the official APK first, because the signatures differ.

Verified: with the patch, OnyxTweaks v2.3.1's settings app opens on a Palma 1 (4.0.2) with no crash.

## Setting it up

1. Boox auto-freezes new apps: long-press OnyxTweaks in the app list → **Do not freeze**.
2. Vector manager → Modules → OnyxTweaks → enable.
3. Set the scope. On the tested Palma, Vector v2.2's manager **did not save scope ticks** (twice). Use Vector's own CLI instead. Vector names the system framework `system`:

   ```bash
   adb shell su -c "/data/adb/modules/zygisk_vector/cli scope set me.timschneeberger.onyxtweaks \
     system/0 com.android.systemui/0 com.android.settings/0 com.onyx/0 com.onyx.dict/0 com.onyx.kime/0 \
     com.onyx.mail/0 com.onyx.android.ksync/0 com.onyx.easytransfer/0 com.onyx.floatingbutton/0 \
     com.onyx.gallery/0 com.onyx.kreader/0 com.onyx.aiassistant/0 com.onyx.appmarket/0"
   adb shell su -c "/data/adb/modules/zygisk_vector/cli scope ls me.timschneeberger.onyxtweaks"
   ```

   This is OnyxTweaks' own recommended list, minus the OTA service and the Notes app (the Palma has none).
4. Give OnyxTweaks root: open it and accept the Magisk prompt, or switch it on under Magisk → Superuser. Its System config editor needs root to edit Boox apps' private MMKV stores. Check: `adb shell su -c "magisk --sqlite 'SELECT uid,policy FROM policies'"` should list OnyxTweaks' uid with `policy=2` (allow).
5. Reboot, then open OnyxTweaks. Changed settings apply after the target app restarts (or a reboot for System UI and the framework).

Check where it loaded: `adb shell su -c "grep -oE 'OT/[A-Za-z.]+' /data/adb/lspd/log/modules_*.log | sort | uniq -c"`.

**Result on a Palma 1 (4.0.2):** OnyxTweaks loads into system_server, System UI, Settings, the launcher and the Boox apps, with no crashes. Two mods log caught errors:
- `CompactQsPanel`: `com.android.systemui:bool/qs_panel_custom_bg` doesn't exist on this firmware. The mod only applies to ≥ 4.1 anyway.
- `AddLauncherSettingsMenu`: no `setWidth` method in the 4.0.2 launcher's desktop menu, so there's no OnyxTweaks entry in the launcher's long-press menu. Open the OnyxTweaks app instead.

## What to expect on the Palma (4.0.2, Android 11)

The checks below compare OnyxTweaks' hook targets against the Palma's framework, SystemUI and Boox APKs. No mod was run.
- 60 of 62 hooked class names exist.
  - Missing: `…statusbar.phone.fragment.CollapsedStatusBarFragment`. On Android 11 it lives at `…statusbar.phone.CollapsedStatusBarFragment`, so the status-bar clock mod won't attach.
  - Missing: `ForceUpgradeStateCheckAction`. Its mod skips itself below 4.1 anyway.
- Most version gates skip on *newer* firmware, so these run on 4.0.2: Regal and EAC restriction removal, the bw-mode fix, floating-button actions, the function-bar spacer, and extra QS tiles.
- System UI mods are hit-or-miss because Android 11's SystemUI differs from 12's.
- Each mod is wrapped in `runSafely`, so a hook that doesn't match logs an error instead of crashing.
