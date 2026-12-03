#!/bin/sh
# Back up the working LineageOS setup on the Palma over adb (root via Magisk). Read-only on the device.
# Usage: sh backup_los.sh <out-dir>
set -eu
OUT=${1:?out dir}
SU=/debug_ramdisk/su
mkdir -p "$OUT/apks" "$OUT/state"
r() { adb exec-out "$SU -c '$1'"; }

echo "boot and vbmeta (slot b)"
r "dd if=/dev/block/by-name/boot_b bs=4M 2>/dev/null" > "$OUT/boot_b.img"
r "dd if=/dev/block/by-name/vbmeta_b bs=1M 2>/dev/null" > "$OUT/vbmeta_b.img"

echo "Magisk, modules and Palma's own data"
r "tar -cf - -C /data adb" > "$OUT/state/data-adb.tar"
r "tar -cf - -C /data/data palma.pager" > "$OUT/state/palma.pager-data.tar"
r "tar -cf - -C /data/system/users/0 wallpaper wallpaper_orig wallpaper_info.xml" > "$OUT/state/wallpaper.tar"
r "tar -cf - -C /sdcard koreader --exclude koreader/cache" > "$OUT/state/koreader-settings.tar" || true

echo "settings and properties"
for ns in system secure global; do adb shell settings list $ns > "$OUT/state/settings-$ns.txt"; done
r "getprop" | grep -E '^\[persist\.(boox|palma|sys\.usb)' > "$OUT/state/props.txt" || true
adb shell cmd overlay list > "$OUT/state/overlays.txt"
adb shell ime list -s > "$OUT/state/ime.txt"
adb shell cmd role get-role-holders android.app.role.HOME > "$OUT/state/home-role.txt"
adb shell settings get secure enabled_accessibility_services > "$OUT/state/a11y.txt"
adb shell wm density > "$OUT/state/density.txt"

echo "apps"
adb shell pm list packages -3 -f -U > "$OUT/state/apps-user.txt"
adb shell pm list packages -f -U > "$OUT/state/apps-all.txt"
sed -n 's/^package:\(.*\.apk\)=\([^ ]*\) .*/\2 \1/p' "$OUT/state/apps-user.txt" | while read pkg path; do
  adb exec-out cat "$path" > "$OUT/apks/$pkg.apk" < /dev/null
done

echo "checksums"
(cd "$OUT" && find . -type f ! -name SHA256SUMS -print0 | sort -z | xargs -0 shasum -a 256 > SHA256SUMS)
du -sh "$OUT"
