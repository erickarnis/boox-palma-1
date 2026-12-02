#!/system/bin/sh
# palma: the panel scans landscape (1648x824); portrait needs rotation 3 (270 deg) on the tested unit.
# Re-applied at every boot because setup and some launchers reset it.
until [ "$(getprop sys.boot_completed)" = 1 ]; do sleep 2; done
wm user-rotation lock 3
# Launchers ask for the natural orientation, which is landscape on this panel: always use the user rotation.
wm fixed-to-user-rotation enabled
