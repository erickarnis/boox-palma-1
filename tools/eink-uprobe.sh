#!/system/bin/sh
# Trace the Boox e-ink path on a rooted Palma 1 (Boox 4.0.2) with tracefs uprobes: composer CommitUpd (dumps onyxfb_update_data), e-ink DRM plane props, SurfaceFlinger /dev/ebc ioctls.
# Offsets are for firmware 4.0.2 (2025-06-17 build) only. Removes its probes after $1 seconds (default 300).
# Usage: adb push eink-uprobe.sh /data/local/tmp/ && adb shell su -c "sh /data/local/tmp/eink-uprobe.sh 120"; results in /data/local/tmp/eink-trace3/
T=/sys/kernel/tracing; D=${1:-300}; OUT=/data/local/tmp/eink-trace3; EV="upd_cnt upd_parms hw_commitupd db_commitupd drm_addprop sf_ioctl"
mkdir -p $OUT
cleanup() { echo 0 > $T/tracing_on; for e in $EV; do echo 0 > $T/events/uprobes/$e/enable 2>/dev/null; done; echo > $T/uprobe_events; }
cleanup 2>/dev/null
echo 0 > $T/trace; echo 16384 > $T/buffer_size_kb
W=""; for i in $(seq 0 15); do W="$W w$i=+$((i*4))(%x2):x32"; done
V=""; for i in $(seq 0 23); do V="$V w$i=+$((i*4))(%x1):x32"; done
echo "p:upd_cnt /vendor/lib64/libsdedrm.so:0x3e1e0 cnt=%x2:u32" >> $T/uprobe_events
echo "p:upd_parms /vendor/lib64/libsdedrm.so:0x3e104 addr=%x2:x64$W" >> $T/uprobe_events
echo "p:hw_commitupd /vendor/lib64/libsdmcore.so:0x7f844 data=%x1:x64 n=%x2:s32$V" >> $T/uprobe_events
echo "p:db_commitupd /vendor/lib64/libsdmcore.so:0x454fc data=%x1:x64 n=%x2:s32$V" >> $T/uprobe_events
echo "p:drm_addprop /vendor/lib64/libsdedrm.so:0x53c70 obj=%x1:u32 prop=%x2:u32 val=%x3:x64" >> $T/uprobe_events
echo "p:sf_ioctl /system/lib64/libsurfaceflinger.so:0x5092c0 fd=%x0:s32 cmd=%x1:x32 a0=+0(%x2):x32" >> $T/uprobe_events
echo "prop==52||prop==63||prop==64" > $T/events/uprobes/drm_addprop/filter
for e in $EV; do echo 1 > $T/events/uprobes/$e/enable; done
echo 1 > $T/tracing_on; date +%s > $OUT/start.txt
sleep $D
echo 0 > $T/tracing_on
for e in $EV; do cat $T/events/uprobes/$e/format > $OUT/format-$e.txt 2>/dev/null; done
cat $T/trace > $OUT/trace.txt
cleanup
echo done > $OUT/done.txt
