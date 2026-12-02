#!/system/bin/sh
# Boox Palma e-ink glue, post-fs-data. Adapted from boox-note5 device/epdcshim/module/post-fs-data.sh
# (Apache-2.0). [palma] changes: comments, no Note5-only paths. See PORTING.md.

# noatsecure: without it the init -> hal_graphics_composer_default transition sets AT_SECURE and the
# linker drops LD_PRELOAD (boox-note5 docs/runbooks/eink-interface.md).
/data/adb/magisk/magiskpolicy --live "allow init hal_graphics_composer_default process noatsecure"
# One hardware blend stage: frames with more than one layer are GPU-composited into one full-size client
# target. The shim's reject guard, frame diff and tone pass expect exactly that. Must be set before the
# composer starts.
/data/adb/magisk/magisk resetprop vendor.display.primary_mixer_stages 1

M=${0%/*}

# Crash lifecycle (generic Qualcomm): a kernel panic reboots after 10 s instead of parking the SoC in
# crash-dump mode (USB 05c6:900e). The kernel log in pstore is kept.
echo 0 > /sys/module/msm_poweroff/parameters/download_mode 2>/dev/null
echo 10 > /proc/sys/kernel/panic
echo 1 > /proc/sys/kernel/panic_on_oops
if ls /sys/fs/pstore/dmesg-ramoops-* >/dev/null 2>&1; then
  h=$(cat /sys/fs/pstore/dmesg-ramoops-* | sha256sum | cut -d' ' -f1)
  if [ "$h" != "$(cat /data/adb/boox_crash/.last 2>/dev/null)" ]; then
    D=/data/adb/boox_crash/$(date +%Y%m%d-%H%M%S)
    mkdir -p $D && cp /sys/fs/pstore/* $D/ 2>/dev/null
    echo $h > /data/adb/boox_crash/.last
    echo "$(date) pstore panic record saved to $D" >> /data/adb/boox_guard.log
  fi
fi
ls -1d /data/adb/boox_crash/2* 2>/dev/null | sort -r | tail -n +21 | xargs rm -rf 2>/dev/null

# Boot guard: count boots that never reach 60 s after boot_completed (service.sh resets the counter).
# At the 3rd, restore the previous shim. With no previous shim, set persist.boox.epdc.enable=0: the shim
# stays loaded but passes every commit through untouched (no e-ink updates, but no shim side effects).
# Full removal: PORTING.md "Rollback".
C=/data/adb/boox_boot_count
L=$M/system/vendor/lib64/libbooxepdc.so
# [palma] vendor processes may only load vendor_file-labelled libraries; Magisk mounts module files as system_file.
chcon u:object_r:vendor_file:s0 $L 2>/dev/null
n=$(cat $C 2>/dev/null || echo 0)
n=$((n + 1))
echo $n > $C
if [ $n -ge 3 ]; then
  if [ -f $L.prev ]; then
    cp $L $L.bad
    mv -f $L.prev $L
    chcon u:object_r:vendor_file:s0 $L
    echo "$(date) boot guard: $n unhealthy boots, restored previous shim" >> /data/adb/boox_guard.log
  else
    setprop persist.boox.epdc.enable 0
    echo "$(date) boot guard: $n unhealthy boots, no previous shim: persist.boox.epdc.enable=0" >> /data/adb/boox_guard.log
  fi
  echo 0 > $C
fi
