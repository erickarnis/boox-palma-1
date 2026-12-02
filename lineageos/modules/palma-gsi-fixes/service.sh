#!/system/bin/sh
# palma: the panel scans landscape (1648x824); portrait needs rotation 3 (270 deg) on the tested unit.
# Re-applied at every boot because setup and some launchers reset it.
until [ "$(getprop sys.boot_completed)" = 1 ]; do sleep 2; done
# 3 = upright portrait on this panel, 1 = upside down (set from the Palma app)
rot=$(getprop persist.palma.rotation); [ "$rot" = 1 ] || rot=3
wm user-rotation lock $rot
# Launchers ask for the natural orientation, which is landscape on this panel: always use the user rotation.
wm fixed-to-user-rotation enabled
# Front light at boot: brightness 0-28 and warmth 0-24 from persist.palma.light.br / .ct
# (defaults: the dimmest level and the warmest mix).
br=$(getprop persist.palma.light.br); case "$br" in ''|*[!0-9]*) br=1 ;; esac; [ "$br" -le 28 ] || br=1
ct=$(getprop persist.palma.light.ct); case "$ct" in ''|*[!0-9]*) ct=24 ;; esac; [ "$ct" -le 24 ] || ct=24
echo "$br" > /sys/class/backlight/onyx_bl_br/brightness
echo "$ct" > /sys/class/backlight/onyx_bl_ct/brightness
