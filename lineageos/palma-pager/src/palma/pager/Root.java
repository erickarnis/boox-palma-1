package palma.pager;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * The only place Palma uses root. Every command is built here from fixed text plus checked values;
 * user text (Wi-Fi name and password) is single-quoted. Runs through Magisk's su, which asks once.
 */
final class Root {
    private Root() {}

    static final String BL_BR = "/sys/class/backlight/onyx_bl_br/brightness";   // 0..28
    static final String BL_CT = "/sys/class/backlight/onyx_bl_ct/brightness";   // 0..24 (warmth)
    static final int BR_MAX = 28, CT_MAX = 24;

    /** Runs a script as root; returns stdout, or null when su is missing or refused. */
    static String run(String script) {
        for (String su : new String[] {"su", "/debug_ramdisk/su", "/system/bin/su"}) {
            try {
                Process p = new ProcessBuilder(su).redirectErrorStream(true).start();
                try (OutputStream o = p.getOutputStream()) {
                    o.write((script + "\nexit\n").getBytes(StandardCharsets.UTF_8));
                }
                String out = read(p.getInputStream());
                int rc = p.waitFor();
                return rc == 0 ? out : null;   // refused by Magisk, or the command failed
            } catch (Exception ignored) {
                // try the next su path
            }
        }
        return null;
    }

    private static String read(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return b.toString("UTF-8");
    }

    static String q(String s) { return "'" + s.replace("'", "'\\''") + "'"; }

    /** One root call that reads everything the main pages show, as key=value lines. */
    static Map<String, String> status() {
        String out = run(
                "echo wifi=$(settings get global wifi_on)\n" +
                "echo ssid=$(cmd wifi status 2>/dev/null | sed -n 's/.*SSID: \"\\([^\"]*\\)\".*/\\1/p' | head -1)\n" +
                "echo bt=$(settings get global bluetooth_on)\n" +
                "echo br=$(cat " + BL_BR + ")\n" +
                "echo ct=$(cat " + BL_CT + ")\n" +
                "echo motion=$(getprop persist.boox.epdc.motion)\n" +
                "echo motion_wf=$(getprop persist.boox.epdc.motion_wf)\n" +
                "echo wf=$(getprop persist.boox.epdc.wf)\n" +
                "echo clean_after=$(getprop persist.boox.epdc.clean_after)\n" +
                "echo rotation=$(settings get system user_rotation)\n" +
                "echo airplane=$(settings get global airplane_mode_on)\n" +
                "echo zen=$(settings get global zen_mode)\n" +
                "echo font=$(settings get system font_scale)\n" +
                "echo density=$(wm density | sed -n 's/Override density: //p')\n" +
                "echo density0=$(wm density | sed -n 's/Physical density: //p')\n");
        Map<String, String> m = new HashMap<>();
        if (out == null || !out.contains("wifi=")) return m;
        for (String line : out.split("\n")) {
            int i = line.indexOf('=');
            if (i > 0) m.put(line.substring(0, i).trim(), line.substring(i + 1).trim());
        }
        m.put("root", "1");
        return m;
    }

    static boolean wifi(boolean on) { return run("svc wifi " + (on ? "enable" : "disable")) != null; }
    static boolean bluetooth(boolean on) { return run("svc bluetooth " + (on ? "enable" : "disable")) != null; }

    static boolean light(int br, int ct) {
        br = Math.max(0, Math.min(BR_MAX, br));
        ct = Math.max(0, Math.min(CT_MAX, ct));
        return run("echo " + br + " > " + BL_BR + "\necho " + ct + " > " + BL_CT) != null;
    }

    /** Shim properties: only these names and these values. */
    static boolean prop(String name, int value) {
        boolean ok;
        switch (name) {
            case "persist.boox.epdc.motion_wf": ok = value == 0 || value == 1; break;
            case "persist.boox.epdc.motion_clean_um": ok = value == 0 || value == 1; break;
            case "persist.boox.epdc.wf": ok = value == 255 || value == 5; break;
            case "persist.boox.epdc.clean_after": ok = value == 0 || value == 10; break;
            default: ok = false;
        }
        return ok && run("setprop " + name + " " + value) != null;
    }

    static boolean fullRefresh() {
        return run("setprop sys.boox.epdc.force $(( $(getprop sys.boox.epdc.force) + 1 ))") != null;
    }

    static boolean sleepAfter(int minutes) {
        if (minutes != 1 && minutes != 2 && minutes != 5 && minutes != 10 && minutes != 30) return false;
        return run("settings put system screen_off_timeout " + (minutes * 60000)) != null;
    }

    /** 3 = upright portrait on this panel, 1 = upside down. Kept across boots by palma-gsi-fixes. */
    static boolean rotation(int r) {
        if (r != 1 && r != 3) return false;
        return run("setprop persist.palma.rotation " + r + "\nwm user-rotation lock " + r) != null;
    }

    static boolean airplane(boolean on) { return run("cmd connectivity airplane-mode " + (on ? "enable" : "disable")) != null; }
    static boolean dnd(boolean on) { return run("cmd notification set_dnd " + (on ? "on" : "off")) != null; }

    static final int[] FONT_PCT = {85, 100, 115, 130, 150};
    static boolean fontScale(int pct) {
        for (int f : FONT_PCT) if (f == pct) return run("settings put system font_scale " + (pct / 100) + "." + String.format(java.util.Locale.ROOT, "%02d", pct % 100)) != null;
        return false;
    }

    static final int[] DENSITY = {220, 240, 260, 280, 300};
    static boolean density(int d) {
        for (int v : DENSITY) if (v == d) return run("wm density " + d) != null;
        return false;
    }

    /** One app's refresh profile: scroll mode (0 jump, 1 black and white) and waveform (255 standard, 5 gentler). */
    static boolean profile(int motion, int wf) {
        if ((motion != 0 && motion != 1) || (wf != 255 && wf != 5)) return false;
        return run("setprop persist.boox.epdc.motion_wf " + motion + "\nsetprop persist.boox.epdc.motion_clean_um " + motion +
                "\nsetprop persist.boox.epdc.wf " + wf) != null;
    }

    /** A task's snapshot (the image Android's own recents shows), or null. Read as bytes, never stored. */
    static byte[] snapshot(int taskId) {
        if (taskId <= 0) return null;
        for (String su : new String[] {"su", "/debug_ramdisk/su"}) {
            try {
                Process p = new ProcessBuilder(su, "-c", "cat /data/system_ce/0/snapshots/*/" + taskId + "_reduced.jpg").start();
                java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                try (java.io.InputStream in = p.getInputStream()) { while ((n = in.read(buf)) > 0) b.write(buf, 0, n); }
                p.waitFor();
                return b.size() > 0 ? b.toByteArray() : null;
            } catch (Exception ignored) { }
        }
        return null;
    }

    /**
     * Boox kernel bug: with the screen off, each failed system-suspend attempt (always, on the charger)
     * moves Boox's power state to "mem" and suspends the touch chip, and nothing resumes it. If the
     * chip is still suspended after the screen comes on, restart its driver. Returns true if it did.
     */
    static boolean wakeTouch() {
        // Suspended (interrupt off) or still in gesture mode (register 0xD0 set): restart, then re-arm the gesture.
        String out = run("D=/sys/bus/i2c/drivers/fts_ts; T=$D/1-0008; "
                + "if grep -q 'irq_depth:1' $T/fts_irq 2>/dev/null || grep -q 'Reg(0xD0)=1' $T/fts_gesture_mode 2>/dev/null; then "
                + "echo 1-0008 > $D/unbind; echo 1-0008 > $D/bind; sleep 0.5; echo restarted; fi; echo 1 > $T/fts_gesture_mode");
        return out != null && out.contains("restarted");
    }

    /** Double tap on the sleeping screen: the touch chip's gesture mode sends KEY_POWER from deep sleep. */
    static void armGesture() { run("echo 1 > /sys/bus/i2c/drivers/fts_ts/1-0008/fts_gesture_mode"); }

    private static final String TOUCH_NODE = "for d in /sys/class/input/event*; do [ \"$(cat $d/device/name 2>/dev/null)\" = fts_ts ] && N=/dev/input/${d##*/}; done; ";

    /** Blocks until the touchscreen reports anything (a tap on the sleeping screen). Returns false if stopped. */
    static boolean waitForTouch() {
        String out = run(TOUCH_NODE + "[ -n \"$N\" ] || exit 1; echo $$ > /dev/palma_tap.pid; getevent -qc 1 $N > /dev/null && echo touched; rm -f /dev/palma_tap.pid");
        return out != null && out.contains("touched");
    }

    static void stopWaitingForTouch() {
        run("P=$(cat /dev/palma_tap.pid 2>/dev/null); [ -n \"$P\" ] && pkill -P $P getevent; rm -f /dev/palma_tap.pid");
    }

    /** "sleep", "restart" or "off". */
    static boolean power(String what) {
        switch (what) {
            case "sleep": return run("input keyevent 223") != null;
            case "restart": return run("svc power reboot") != null;
            case "off": return run("svc power shutdown") != null;
            default: return false;
        }
    }

    static String recents() { return run("dumpsys activity recents"); }
    static boolean closeTask(int id) { return id > 0 && run("am stack remove " + id) != null; }

    static String scan() {
        return run("cmd wifi start-scan >/dev/null 2>&1; sleep 3; cmd wifi list-scan-results");
    }

    /** security: "open", "wpa2" or "wpa3". */
    static String connect(String ssid, String security, String password) {
        if (!security.equals("open") && !security.equals("wpa2") && !security.equals("wpa3")) return null;
        String cmd = "cmd wifi connect-network " + q(ssid) + " " + security + (security.equals("open") ? "" : " " + q(password));
        return run(cmd + " 2>&1");
    }
}
