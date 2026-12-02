#!/system/bin/sh
# Boox Palma e-ink glue, late_start. Adapted from boox-note5 device/epdcshim/module/service.sh
# (Apache-2.0). [palma] Kept: GPU composition, boot-guard reset, animations off. New: /dev/ebc scheme via
# ebcctl. Dropped (Note5-only sysfs paths): front light mirror, touch/pen rebinding, Wi-Fi adb, event log.
M=${0%/*}
EBC=$M/ebcctl

# 1) Force GPU composition (SurfaceFlinger "disable HW overlays"). SF resets it on restart, so re-apply
#    every 10 s (idempotent).
( while true; do service call SurfaceFlinger 1008 i32 1 >/dev/null 2>&1; sleep 10; done ) &

# 2) /dev/ebc: stock defaults (scheme 2 = normal, never 3), then follow persist.boox.epdc.speed
#    (0 normal, 1 A2) and persist.boox.epdc.turbo (0 Balanced, 1 Fast, 2 Ultrafast). After each applied
#    change, publish the scheme in sys.boox.epdc.scheme: the shim switches waveforms (0xff <-> 4/0x2000)
#    from that value and sends one full refresh.
$EBC init && setprop sys.boox.epdc.scheme 2
( last=; while true; do
    s=$(getprop persist.boox.epdc.speed); t=$(getprop persist.boox.epdc.turbo)
    case "$t" in 0|1|2) ;; *) t=0 ;; esac
    if [ "$s" = 1 ]; then want="speed $t"; else want=normal; fi
    if [ "$want" != "$last" ]; then
      if [ "$want" = normal ]; then $EBC mode normal && setprop sys.boox.epdc.scheme 2
      else $EBC mode speed $t && setprop sys.boox.epdc.scheme 4; fi
      log -t boox-epdc "ebcctl mode $want -> $?"
      last=$want
    fi
    sleep 1
  done ) &

until [ "$(getprop sys.boot_completed)" = 1 ]; do sleep 2; done

# Boot guard: this boot is healthy after 60 s of uptime past boot_completed (see post-fs-data.sh).
( sleep 60; echo 0 > /data/adb/boox_boot_count ) &

# 3) Animations off: animation frames leave ghost traces on e-ink.
settings put global window_animation_scale 0
settings put global transition_animation_scale 0
settings put global animator_duration_scale 0
