package palma.pager;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.format.DateFormat;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Palma settings for the e-ink panel: each setting is a statement of its state with its actions
 * beside it. Pages instead of scrolling (Vol Down / Vol Up, or tap the rail), no colour, no motion.
 */
public class SettingsActivity extends Activity {
    private static final int MAIN = 0, NETWORKS = 1, PASSWORD = 2, APPS = 3, APP = 4, RECENTS = 5, NOTIFS = 6, POWER = 7, OFF = 8;
    static final String EXTRA_NOTIFS = "palma.notifications";
    private static final int NOTIF_ROWS = 5;
    static final String EXTRA_RECENTS = "palma.recents";
    private static final int RECENT_ROWS = 4;   // cards per page (2 x 2)
    private static final int MAIN_PAGES = 6, ROWS_PER_PAGE = 9, APP_ROWS = 8;
    private static final String[] TITLES = {"Palma", "Sound and quiet", "Refresh", "Display and sleep", "Device", "Battery"};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private SharedPreferences prefs;

    private LinearLayout content, rail;
    private TextView footLeft, footRight;
    private int mode = MAIN, page = 0;
    private Map<String, String> st;            // last status read; null until the first read lands
    private String notice;                     // one line of feedback under the title
    private Intent battery;

    private List<String[]> apps;               // launchable apps: {label, package}, by label
    private String[] appSel;                   // the app whose profile is open
    private List<Net> nets;                    // scan results, strongest first; null while scanning
    private Net joining;
    private boolean showPassword;

    private static final class Net { String ssid, security; int rssi; }

    private final BroadcastReceiver ticks = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (Intent.ACTION_BATTERY_CHANGED.equals(i.getAction())) battery = i;
            if (mode == MAIN) render();
        }
    };

    // ---- lifecycle ---------------------------------------------------------------------------

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("palma", MODE_PRIVATE);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.WHITE);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(24), dp(28), dp(20), dp(20));
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        page.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout foot = new LinearLayout(this);
        footLeft = text(18, false);
        footRight = text(18, false);
        footRight.setGravity(Gravity.END);
        foot.addView(footLeft, new LinearLayout.LayoutParams(0, -2, 1f));
        foot.addView(footRight, new LinearLayout.LayoutParams(0, -2, 1f));
        page.addView(foot);

        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(-1, -1);
        pl.rightMargin = dp(28);
        root.addView(page, pl);

        rail = new LinearLayout(this);
        rail.setOrientation(LinearLayout.VERTICAL);
        FrameLayout.LayoutParams rl = new FrameLayout.LayoutParams(dp(48), -1, Gravity.END);   // 48 dp to touch, 28 dp drawn
        root.addView(rail, rl);

        setContentView(root);
        root.setOnApplyWindowInsetsListener((v, in) -> {
            android.graphics.Insets s = in.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(0, 0, 0, s.bottom);
            return WindowInsets.CONSUMED;
        });
        getWindow().getInsetsController().hide(WindowInsets.Type.statusBars());
        route(getIntent(), true);
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        route(i, false);
    }

    /** Recent apps (hold Vol Down, "Recent apps" entry), notifications (swipe down), power (hold power = assist). */
    private void route(Intent i, boolean fresh) {
        if (i != null && Intent.ACTION_ASSIST.equals(i.getAction())) { mode = POWER; confirm = null; page = 0; render(); }
        else if (i != null && i.getBooleanExtra(EXTRA_NOTIFS, false)) openNotifs();
        else if (wantsRecents(i)) openRecents();
        else if (fresh || mode == RECENTS || mode == NOTIFS || mode == POWER) { mode = MAIN; page = 0; render(); }
    }

    /** The switcher opens from hold Vol Down (extra) or the "Recent apps" launcher entry (alias). */
    private static boolean wantsRecents(Intent i) {
        return i != null && (i.getBooleanExtra(EXTRA_RECENTS, false)
                || (i.getComponent() != null && i.getComponent().getClassName().endsWith(".RecentsAlias")));
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter f = new IntentFilter(Intent.ACTION_TIME_TICK);
        f.addAction(Intent.ACTION_BATTERY_CHANGED);
        battery = registerReceiver(ticks, f);
        refreshStatus();
    }

    @Override
    protected void onPause() {
        super.onPause();
        unregisterReceiver(ticks);
    }

    @Override
    protected void onDestroy() {
        NotifService.setOnChange(null);
        bg.shutdownNow();
        super.onDestroy();
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_VOLUME_DOWN) { turn(1); return true; }
        if (code == KeyEvent.KEYCODE_VOLUME_UP) { turn(-1); return true; }
        return super.onKeyDown(code, e);
    }

    @Override
    public void onBackPressed() {
        if (mode == PASSWORD) { mode = NETWORKS; render(); }
        else if (mode == NETWORKS) { mode = MAIN; page = 0; render(); }
        else if (mode == APP) { mode = APPS; page = appsPage; render(); }
        else if (mode == APPS) { mode = MAIN; page = 2; render(); }
        else if (mode == RECENTS || mode == NOTIFS) { finish(); overridePendingTransition(0, 0); }
        else if (mode == POWER) { if (confirm != null) { confirm = null; render(); } else { finish(); overridePendingTransition(0, 0); } }
        else if (mode == OFF) { /* shutting down */ }
        else { finish(); overridePendingTransition(0, 0); }
    }

    private void turn(int d) {
        int n = pageCount(), p = Math.max(0, Math.min(n - 1, page + d));
        if (p == page) return;
        if (mode == MAIN && p == 5) {
            bg.execute(() -> { Map<String, String> b = readBattery(); ui.post(() -> { batt = b; page = p; render(); }); });
            return;
        }
        if (mode == RECENTS && tasks != null) {
            List<Task> list = tasks;
            bg.execute(() -> { loadThumbs(list, p); ui.post(() -> { page = p; render(); }); });
            return;
        }
        page = p;
        render();
    }

    private int pageCount() {
        if (mode == MAIN) return MAIN_PAGES;
        if (mode == NETWORKS) return nets == null ? 1 : Math.max(1, (nets.size() + ROWS_PER_PAGE - 1) / ROWS_PER_PAGE);
        if (mode == APPS) return apps == null ? 1 : Math.max(1, (apps.size() + APP_ROWS - 1) / APP_ROWS);
        if (mode == NOTIFS) return notifs == null ? 1 : Math.max(1, (notifs.size() + NOTIF_ROWS - 1) / NOTIF_ROWS);
        if (mode == POWER || mode == OFF) return 1;
        if (mode == RECENTS) return tasks == null ? 1 : Math.max(1, (tasks.size() + RECENT_ROWS - 1) / RECENT_ROWS);
        return 1;
    }

    // ---- state ---------------------------------------------------------------------------------

    private static Map<String, String> last;   // last status read in this process, drawn at once on reopen

    private void refreshStatus() {
        if (st == null && last != null) { st = last; render(); }
        bg.execute(() -> {
            Map<String, String> s = Root.status();
            ui.post(() -> {
                boolean changed = st == null || !st.equals(s);
                st = s;
                if (!s.isEmpty()) {
                    last = s;
                    if (!prefs.contains("g_motion")) {   // first run: the current shim settings become the default
                        prefs.edit().putInt("g_motion", num("motion_wf", 0) == 1 ? 1 : 0).putInt("g_wf", num("wf", 255) == 5 ? 5 : 255).apply();
                    }
                }
                if (changed) render();
            });
        });
    }

    /** Runs a root action off the main thread, rereads status, and redraws once. */
    private void act(java.util.function.BooleanSupplier r) {
        notice = null;
        bg.execute(() -> {
            boolean ok = r.getAsBoolean();
            Map<String, String> s = Root.status();
            ui.post(() -> { st = s; last = s; notice = ok ? null : "That did not work. Check Palma's root access in Magisk."; render(); });
        });
    }

    private int num(String k, int dflt) {
        try { return Integer.parseInt(st.get(k)); } catch (Exception e) { return dflt; }
    }

    private boolean rootOk() { return st != null && "1".equals(st.get("root")); }

    // ---- rendering ---------------------------------------------------------------------------

    private void render() {
        content.removeAllViews();
        int n = pageCount();
        if (page >= n) page = n - 1;
        if (mode == MAIN) renderMain();
        else if (mode == NETWORKS) renderNetworks();
        else if (mode == APPS) renderApps();
        else if (mode == APP) renderApp();
        else if (mode == RECENTS) renderRecents();
        else if (mode == NOTIFS) renderNotifs();
        else if (mode == POWER) renderPower();
        else if (mode == OFF) renderOff();
        else renderPassword();
        footLeft.setText(n > 1 ? "Page " + (page + 1) + " of " + n : "");
        footRight.setText(mode == OFF ? "" : n > 1 && page < n - 1 ? "Vol Down: next page" : mode == MAIN ? "" : "Back: return");
        renderRail(n);
    }

    private void renderRail(int n) {
        rail.removeAllViews();
        if (n < 2) return;   // a single page needs no rail
        for (int i = 0; i < n; i++) {
            FrameLayout cell = new FrameLayout(this);
            TextView t = text(16, false);
            t.setGravity(Gravity.CENTER);
            t.setText(String.valueOf(i + 1));
            boolean cur = i == page;
            t.setTextColor(cur ? Color.WHITE : Color.BLACK);
            t.setBackground(cur ? border(true) : border(false));
            cell.addView(t, new FrameLayout.LayoutParams(dp(28), -1, Gravity.END));
            final int target = i;
            cell.setOnClickListener(v -> { page = target; render(); });
            rail.addView(cell, new LinearLayout.LayoutParams(-1, 0, 1f));
        }
    }

    private void header(String title) {
        TextView h = text(34, false);
        h.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        h.setText(title);
        content.addView(h);
        TextView sub = text(20, false);
        sub.setText(notice != null ? notice : batteryLine() + ", " + DateFormat.format(DateFormat.is24HourFormat(this) ? "H:mm" : "h:mm", new Date()));
        sub.setPadding(0, dp(4), 0, dp(16));
        content.addView(sub);
        content.addView(rule());
    }

    private String batteryLine() {
        if (battery == null) return "Battery";
        int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        return "Battery " + (level * 100 / Math.max(scale, 1)) + "%";
    }

    private void renderMain() {
        header(TITLES[page]);
        if (st == null) { statement(null, "Reading settings."); return; }
        if (!rootOk()) {
            statement(null, "Palma needs root to change these settings. Allow it in Magisk, then come back.");
            row(button("Open Magisk", false, v -> launch(getPackageManager().getLaunchIntentForPackage("com.topjohnwu.magisk"))),
                button("Try again", false, v -> refreshStatus()));
            return;
        }
        if (page == 0) pageOne(); else if (page == 1) pageSound(); else if (page == 2) pageTwo(); else if (page == 3) pageText(); else if (page == 4) pageThree(); else pageBattery();
    }

    private void pageOne() {
        boolean wifi = "1".equals(st.get("wifi")) || "2".equals(st.get("wifi"));
        String ssid = st.get("ssid");
        boolean bt = "1".equals(st.get("bt"));
        statement("Wi-Fi", !wifi ? " is off." : ssid == null || ssid.isEmpty() ? " is on, not connected." : " is on, connected to " + ssid + ".");
        if (wifi) row(button("Turn off", false, v -> act(() -> Root.wifi(false))),
                      button("Choose network", false, v -> openNetworks()));
        else row(button("Turn on", false, v -> act(() -> Root.wifi(true))));
        content.addView(rule());

        statement("Bluetooth", bt ? " is on." : " is off.");
        row(bt ? button("Turn off", false, v -> act(() -> Root.bluetooth(false)))
               : button("Turn on", false, v -> act(() -> Root.bluetooth(true))),
            button("Devices", false, v -> launch(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS))));
        content.addView(rule());

        int br = num("br", 0), ct = num("ct", 0);
        statement("Front light", br == 0 ? " is off." : " is on, level " + br + " of " + Root.BR_MAX + ".");
        scale(new int[] {0, 1, 2, 3, 5, 8, 12, 18, 28}, br, v -> setLight(v, ct), "Off", null);
        statement("Warmth", " " + ct + " of " + Root.CT_MAX + ".");
        scale(new int[] {0, 3, 6, 9, 12, 15, 18, 21, 24}, ct, v -> setLight(br, v), null, null);
        LinearLayout ends = new LinearLayout(this);
        TextView cool = text(18, false), warmer = text(18, false);
        cool.setText("Cooler");
        warmer.setText("Warmer");
        warmer.setGravity(Gravity.END);
        ends.addView(cool, new LinearLayout.LayoutParams(0, -2, 1f));
        ends.addView(warmer, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams el = new LinearLayout.LayoutParams(-1, -2);
        el.topMargin = dp(6);
        el.bottomMargin = dp(20);
        content.addView(ends, el);
        content.addView(rule());

        boolean jumps = num("motion_wf", 0) == 0;
        statement("Refresh", jumps ? ": the screen jumps when content moves." : ": moving content draws in black and white.");
        row(button("Full refresh now", false, v -> act(Root::fullRefresh)),
            button("Refresh modes", false, v -> { page = 2; render(); }));
    }

    private void setLight(int br, int ct) {
        int b = Math.max(0, Math.min(Root.BR_MAX, br)), c = Math.max(0, Math.min(Root.CT_MAX, ct));
        if (b > 0) prefs.edit().putInt("last_br", b).putInt("last_ct", c).apply();
        act(() -> Root.light(b, c));
    }

    private void pageTwo() {
        int dm = Profiles.defMotion(this), dw = Profiles.defWf(this);
        boolean jumps = dm == 0;
        statement("While scrolling", jumps ? ", the screen jumps to where content stops." : ", content draws in black and white, then once more in full.");
        row(button("Jump", jumps, v -> setDefault(0, dw)),
            button("Black and white", !jumps, v -> setDefault(1, dw)));
        content.addView(rule());

        boolean gentle = dw == 5;
        statement("Updates", gentle ? " use the gentler waveform: less flashing, a little more ghosting." : " use the standard waveform.");
        row(button("Standard", !gentle, v -> setDefault(dm, 255)),
            button("Gentler", gentle, v -> setDefault(dm, 5)));
        content.addView(rule());

        int own = Profiles.ownCount(this);
        statement("Per-app refresh", own == 0 ? ": every app uses the settings above." : ": " + own + (own == 1 ? " app has its own." : " apps have their own."));
        row(button("Choose apps", false, v -> openApps()));
        content.addView(rule());

        boolean clean = num("clean_after", 0) > 0;
        statement("Clean-up refresh", clean ? " flashes the screen after 10 updates, to clear ghosting." : " is off. Use Full refresh now when ghosting builds up.");
        row(button("Off", !clean, v -> act(() -> Root.prop("persist.boox.epdc.clean_after", 0))),
            button("After 10 updates", clean, v -> act(() -> Root.prop("persist.boox.epdc.clean_after", 10))));
    }

    private void pageThree() {
        boolean keys = prefs.getBoolean("page_keys", true);
        statement("Volume keys", keys ? " turn pages. Hold Vol Up for Palma, hold Vol Down for recent apps." : " change the volume.");
        row(button("Turn pages", keys, v -> { prefs.edit().putBoolean("page_keys", true).apply(); render(); }),
            button("Volume", !keys, v -> { prefs.edit().putBoolean("page_keys", false).apply(); render(); }));
        content.addView(rule());

        boolean up = num("rotation", 3) != 1;
        statement("Screen", up ? " is upright." : " is upside down.");
        row(button("Upright", up, v -> act(() -> Root.rotation(3))),
            button("Upside down", !up, v -> act(() -> Root.rotation(1))));
        content.addView(rule());

        ComponentName lock = new ComponentName(this, LockActivity.class);
        int ls = getPackageManager().getComponentEnabledSetting(lock);
        boolean clock = ls != PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        statement("Clock page", clock ? " shows when the screen wakes." : " is off.");
        row(button("On", clock, v -> setComponent(lock, true)),
            button("Off", !clock, v -> setComponent(lock, false)));
        content.addView(rule());

        statement(null, "Everything else is in Android settings.");
        row(button("All settings", false, v -> launch(new Intent(Settings.ACTION_SETTINGS))),
            button("Display", false, v -> launch(new Intent(Settings.ACTION_DISPLAY_SETTINGS))),
            button("Battery", false, v -> launch(new Intent(Intent.ACTION_POWER_USAGE_SUMMARY))),
            button("Apps", false, v -> launch(new Intent(Settings.ACTION_APPLICATION_SETTINGS))),
            button("Keyboard", false, v -> launch(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))));
    }

    private void setDefault(int motion, int wf) {
        prefs.edit().putInt("g_motion", motion).putInt("g_wf", wf).apply();
        Profiles.noteApplied(motion, wf);   // Palma itself runs the default
        act(() -> Root.profile(motion, wf));
    }

    private void pageSound() {
        android.media.AudioManager am = getSystemService(android.media.AudioManager.class);
        int max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC), cur = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
        statement("Volume", cur == 0 ? " is off." : " " + cur + " of " + max + ".");
        int[] steps = new int[9];
        for (int i = 0; i < 9; i++) steps[i] = Math.round(i * max / 8f);
        scale(steps, cur, v -> { am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, v, 0); render(); }, "Off", null);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-1, dp(20));
        content.addView(new View(this), gap);
        content.addView(rule());

        boolean dnd = num("zen", 0) != 0;
        statement("Do Not Disturb", dnd ? " is on. Notifications stay silent." : " is off.");
        row(button("On", dnd, v -> act(() -> Root.dnd(true))),
            button("Off", !dnd, v -> act(() -> Root.dnd(false))));
        content.addView(rule());

        boolean air = num("airplane", 0) == 1;
        statement("Airplane mode", air ? " is on. Wi-Fi and Bluetooth stay off unless you turn them on." : " is off.");
        row(button("On", air, v -> act(() -> Root.airplane(true))),
            button("Off", !air, v -> act(() -> Root.airplane(false))));
    }

    private void pageText() {
        int pct = 100;
        try { pct = Math.round(Float.parseFloat(st.get("font")) * 100); } catch (Exception ignored) {}
        statement("Text size", " " + pct + "%.");
        final int curPct = pct;
        scale(Root.FONT_PCT, curPct, v -> act(() -> Root.fontScale(v)), null, null);
        captions("Smaller", "Larger");
        content.addView(rule());

        int d = num("density", 0), d0 = num("density0", 300);
        if (d == 0) d = d0;
        statement("Display size", " " + d + (d == d0 ? ", the panel's own." : ". The panel's own is " + d0 + "."));
        scale(Root.DENSITY, d, v -> act(() -> Root.density(v)), null, null);
        captions("More fits", "Larger");
        content.addView(rule());

        int min = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, 300000) / 60000;
        statement("Screen sleeps", " after " + min + (min == 1 ? " minute." : " minutes."));
        int[] opts = {1, 2, 5, 10, 30};
        View[] bs = new View[opts.length];
        for (int i = 0; i < opts.length; i++) {
            final int m = opts[i];
            bs[i] = button(m + " min", m == min, v -> act(() -> Root.sleepAfter(m)));
        }
        row(bs);
    }

    private void captions(String left, String right) {
        LinearLayout ends = new LinearLayout(this);
        TextView l = text(18, false), r = text(18, false);
        l.setText(left);
        r.setText(right);
        r.setGravity(Gravity.END);
        ends.addView(l, new LinearLayout.LayoutParams(0, -2, 1f));
        ends.addView(r, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams el = new LinearLayout.LayoutParams(-1, -2);
        el.topMargin = dp(6);
        el.bottomMargin = dp(20);
        content.addView(ends, el);
    }

    // ---- per-app refresh -----------------------------------------------------------------------

    private int appsPage;

    private void openApps() {
        if (apps == null) {
            Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            Map<String, String> byPkg = new HashMap<>();
            for (android.content.pm.ResolveInfo r : getPackageManager().queryIntentActivities(i, 0)) {
                String pkg = r.activityInfo.packageName;
                if (pkg.equals(getPackageName())) continue;
                byPkg.put(pkg, r.loadLabel(getPackageManager()).toString());
            }
            apps = new ArrayList<>();
            for (Map.Entry<String, String> e : byPkg.entrySet()) apps.add(new String[] {e.getValue(), e.getKey()});
            apps.sort((a, b) -> a[0].compareToIgnoreCase(b[0]));
            Map<String, Integer> seen = new HashMap<>();
            for (String[] a : apps) seen.merge(a[0].toLowerCase(), 1, Integer::sum);
            for (String[] a : apps) if (seen.get(a[0].toLowerCase()) > 1) a[0] = a[0] + " (" + source(a[1]) + ")";
        }
        mode = APPS;
        page = 0;
        render();
    }

    private static String source(String pkg) {
        if (pkg.startsWith("com.onyx")) return "Boox";
        if (pkg.startsWith("org.lineageos")) return "LineageOS";
        if (pkg.startsWith("com.android") || pkg.startsWith("com.google")) return "Android";
        return pkg;
    }

    private void renderApps() {
        header("Per-app refresh");
        statement(null, "An app set here switches refresh when it opens. The rest use the defaults.");
        int from = page * APP_ROWS, to = Math.min(apps.size(), from + APP_ROWS);
        LinearLayout.LayoutParams top = new LinearLayout.LayoutParams(-1, dp(16));
        content.addView(new View(this), top);
        content.addView(rule());
        for (int i = from; i < to; i++) {
            String[] a = apps.get(i);
            LinearLayout r = new LinearLayout(this);
            r.setGravity(Gravity.CENTER_VERTICAL);
            TextView name = text(22, false);
            name.setText(a[0]);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            TextView s = text(18, false);
            int[] w = Profiles.wanted(this, a[1]);
            s.setText(Profiles.hasOwn(this, a[1]) ? Profiles.describe(w[0], w[1]) : "Default");
            r.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
            r.addView(s);
            r.setOnClickListener(v -> { appSel = a; appsPage = page; mode = APP; render(); });
            content.addView(r, new LinearLayout.LayoutParams(-1, dp(64)));
            content.addView(rule());
        }
    }

    private void renderApp() {
        header(appSel[0]);
        String pkg = appSel[1];
        int m = Profiles.appMotion(this, pkg), w = Profiles.appWf(this, pkg);
        statement("While scrolling", m < 0 ? ", this app follows the default." : m == 1 ? ", this app draws in black and white." : ", this app jumps.");
        row(button("Default", m < 0, v -> setOwn("m:" + pkg, -1)),
            button("Jump", m == 0, v -> setOwn("m:" + pkg, 0)),
            button("Black and white", m == 1, v -> setOwn("m:" + pkg, 1)));
        content.addView(rule());
        statement("Updates", w < 0 ? " follow the default." : w == 5 ? " use the gentler waveform." : " use the standard waveform.");
        row(button("Default", w < 0, v -> setOwn("w:" + pkg, -1)),
            button("Standard", w == 255, v -> setOwn("w:" + pkg, 255)),
            button("Gentler", w == 5, v -> setOwn("w:" + pkg, 5)));
    }

    private void setOwn(String key, int value) {
        if (value < 0) prefs.edit().remove(key).apply(); else prefs.edit().putInt(key, value).apply();
        render();
    }

    private void setComponent(ComponentName c, boolean on) {
        getPackageManager().setComponentEnabledSetting(c,
                on ? PackageManager.COMPONENT_ENABLED_STATE_DEFAULT : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP);
        render();
    }

    // ---- Wi-Fi networks ------------------------------------------------------------------------

    private static final Pattern SCAN = Pattern.compile("^\\s*([0-9a-fA-F:]{17})\\s+(\\d+)\\s+(-?\\d+)\\S*\\s+\\S+\\s+(.*?)\\s+(\\[.*\\])\\s*$");

    private void openNetworks() {
        mode = NETWORKS;
        page = 0;
        nets = null;
        notice = null;
        render();
        bg.execute(() -> {
            String out = Root.scan();
            Map<String, Net> best = new LinkedHashMap<>();
            if (out != null) for (String line : out.split("\n")) {
                Matcher m = SCAN.matcher(line);
                if (!m.matches()) continue;
                Net n = new Net();
                n.ssid = m.group(4).trim();
                n.rssi = Integer.parseInt(m.group(3));
                String flags = m.group(5);
                n.security = flags.contains("EAP") ? "enterprise" : flags.contains("PSK") ? "wpa2" : flags.contains("SAE") ? "wpa3" : "open";
                if (n.ssid.isEmpty()) continue;
                Net old = best.get(n.ssid);
                if (old == null || n.rssi > old.rssi) best.put(n.ssid, n);
            }
            List<Net> list = new ArrayList<>(best.values());
            list.sort((a, b) -> b.rssi - a.rssi);
            ui.post(() -> { nets = list; render(); });
        });
    }

    private void renderNetworks() {
        header("Choose network");
        if (nets == null) { statement(null, "Looking for networks."); return; }
        if (nets.isEmpty()) {
            statement(null, "No networks found.");
            row(button("Look again", false, v -> openNetworks()));
            return;
        }
        String cur = st == null ? null : st.get("ssid");
        int from = page * ROWS_PER_PAGE, to = Math.min(nets.size(), from + ROWS_PER_PAGE);
        for (int i = from; i < to; i++) {
            Net n = nets.get(i);
            LinearLayout r = new LinearLayout(this);
            r.setGravity(Gravity.CENTER_VERTICAL);
            TextView name = text(22, false);
            name.setText(n.ssid);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            TextView s = text(18, false);
            s.setText(n.ssid.equals(cur) ? "Connected" : n.security.equals("open") ? "Open" : n.security.equals("enterprise") ? "Work login" : "Locked");
            r.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
            r.addView(s);
            if (!n.ssid.equals(cur)) r.setOnClickListener(v -> pick(n));
            content.addView(r, new LinearLayout.LayoutParams(-1, dp(64)));
            content.addView(rule());
        }
        row(button("Look again", false, v -> openNetworks()),
            button("Android Wi-Fi", false, v -> launch(new Intent(Settings.ACTION_WIFI_SETTINGS))));
    }

    private void pick(Net n) {
        if (n.security.equals("enterprise")) { launch(new Intent(Settings.ACTION_WIFI_SETTINGS)); return; }
        if (n.security.equals("open")) { join(n, ""); return; }
        joining = n;
        showPassword = false;
        mode = PASSWORD;
        render();
    }

    private void renderPassword() {
        header("Join network");
        statement(joining.ssid, " needs a password.");
        EditText pw = new EditText(this);
        pw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        pw.setTextColor(Color.BLACK);
        pw.setBackground(border(false));
        pw.setPadding(dp(14), dp(12), dp(14), dp(12));
        pw.setSingleLine(true);
        pw.setInputType(InputType.TYPE_CLASS_TEXT | (showPassword ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD : InputType.TYPE_TEXT_VARIATION_PASSWORD));
        pw.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        GradientDrawable caret = new GradientDrawable();
        caret.setColor(Color.BLACK);
        caret.setSize(dp(2), 1);
        pw.setTextCursorDrawable(caret);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(60));
        lp.topMargin = dp(12);
        content.addView(pw, lp);
        row(button("Connect", false, v -> join(joining, pw.getText().toString())),
            button(showPassword ? "Hide password" : "Show password", false, v -> { showPassword = !showPassword; String t = pw.getText().toString(); render(); restore(t); }),
            button("Cancel", false, v -> onBackPressed()));
        pw.requestFocus();
    }

    private void restore(String t) {
        for (int i = 0; i < content.getChildCount(); i++)
            if (content.getChildAt(i) instanceof EditText) { EditText e = (EditText) content.getChildAt(i); e.setText(t); e.setSelection(t.length()); }
    }

    private void join(Net n, String password) {
        mode = MAIN;
        page = 0;
        notice = "Connecting to " + n.ssid;
        render();
        bg.execute(() -> {
            Root.connect(n.ssid, n.security, password);
            Map<String, String> s = null;
            for (int i = 0; i < 10; i++) {
                try { Thread.sleep(1500); } catch (InterruptedException e) { return; }
                s = Root.status();
                if (n.ssid.equals(s.get("ssid"))) break;
            }
            final Map<String, String> fin = s;
            ui.post(() -> {
                st = fin;
                notice = fin != null && n.ssid.equals(fin.get("ssid")) ? "Connected to " + n.ssid : "Could not connect to " + n.ssid + ". Check the password.";
                render();
            });
        });
    }

    // ---- building blocks -------------------------------------------------------------------

    /** Bold label followed by its state, as one sentence. */
    private void statement(String label, String rest) {
        TextView t = text(24, false);
        SpannableStringBuilder s = new SpannableStringBuilder();
        if (label != null) {
            s.append(label);
            s.setSpan(new StyleSpan(Typeface.BOLD), 0, label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        s.append(rest);
        t.setText(s);
        t.setLineSpacing(0, 1.15f);
        t.setPadding(0, dp(20), 0, 0);
        content.addView(t);
    }

    private void row(View... buttons) {
        FlowRow r = new FlowRow(this, dp(10));
        for (View b : buttons) r.addView(b);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(14);
        lp.bottomMargin = dp(20);
        content.addView(r, lp);
    }

    /** A row of square cells, one per level; the current level is the reversed plate. One tap sets it. */
    private void scale(int[] values, int current, java.util.function.IntConsumer pick, String zeroLabel, String unused) {
        LinearLayout r = new LinearLayout(this);
        for (int i = 0; i < values.length; i++) {
            final int v = values[i];
            TextView c = text(20, false);
            c.setText(v == 0 && zeroLabel != null ? zeroLabel : String.valueOf(v));
            c.setGravity(Gravity.CENTER);
            c.setFontFeatureSettings("tnum");
            c.setSelected(v == current);
            c.setTextColor(v == current ? Color.WHITE : Color.BLACK);
            c.setBackground(border(v == current));
            c.setOnClickListener(x -> pick.accept(v));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(56), 1f);
            if (i > 0) lp.leftMargin = -1;   // share the 1px rule between cells
            r.addView(c, lp);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(14);
        content.addView(r, lp);
    }

    private TextView button(String label, boolean selected, View.OnClickListener l) {
        TextView b = text(20, false);
        b.setText(label);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(52));
        b.setMinWidth(dp(52));
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setSelected(selected);
        b.setBackground(pressable());
        b.setTextColor(new ColorStateList(
                new int[][] {{android.R.attr.state_selected}, {}},
                new int[] {Color.WHITE, Color.BLACK}));
        b.setOnClickListener(l);
        b.setLayoutParams(new ViewGroup.LayoutParams(-2, dp(52)));
        return b;
    }

    /** Outlined; black when selected (the reversed plate). No pressed state: each would be an extra e-ink update. */
    private StateListDrawable pressable() {
        StateListDrawable d = new StateListDrawable();
        d.addState(new int[] {android.R.attr.state_selected}, new ColorDrawable(Color.BLACK));
        d.addState(new int[] {}, border(false));
        d.setExitFadeDuration(0);
        d.setEnterFadeDuration(0);
        return d;
    }

    private GradientDrawable border(boolean filled) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(filled ? Color.BLACK : Color.WHITE);
        g.setStroke(1, Color.BLACK);
        return g;
    }

    private View rule() {
        View v = new View(this);
        v.setBackgroundColor(Color.BLACK);
        v.setLayoutParams(new LinearLayout.LayoutParams(-1, 1));
        return v;
    }

    private TextView text(int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setTextColor(Color.BLACK);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        return t;
    }

    private void launch(Intent i) {
        if (i == null) return;
        try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (RuntimeException e) { notice = "Not available on this device"; render(); }
    }

    // ---- recent apps (the e-ink app switcher) ---------------------------------------------------

    private static final class Task { int id; String pkg, cls, label; long idleSec; }
    private List<Task> tasks;
    private final Map<Integer, android.graphics.Bitmap> thumbs = new HashMap<>();

    private static final Pattern RECENT = Pattern.compile("^\\s*\\* Recent #\\d+: Task\\{\\S+ #(\\d+) type=(\\S+)");
    private static final Pattern IDLE = Pattern.compile("inactive for (\\d+)s");

    private void openRecents() {
        mode = RECENTS;
        page = 0;
        tasks = null;
        notice = null;
        render();
        thumbs.clear();
        bg.execute(() -> {
            List<Task> list = readRecents();
            loadThumbs(list, 0);
            ui.post(() -> { tasks = list; render(); });
        });
    }

    /** Loads the snapshot (or a grey icon) for every card on one page; off the main thread. */
    private void loadThumbs(List<Task> list, int pg) {
        int from = pg * RECENT_ROWS, to = Math.min(list.size(), from + RECENT_ROWS);
        for (int i = from; i < to; i++) {
            Task t = list.get(i);
            if (thumbs.containsKey(t.id)) continue;
            android.graphics.Bitmap b = null;
            byte[] jpg = Root.snapshot(t.id);
            if (jpg == null && i == 0) {   // the app just left is written a moment after it leaves
                try { Thread.sleep(800); } catch (InterruptedException e) { return; }
                jpg = Root.snapshot(t.id);
            }
            if (jpg != null) b = android.graphics.BitmapFactory.decodeByteArray(jpg, 0, jpg.length);
            if (b == null) b = iconBitmap(t.pkg);
            if (b != null) synchronized (thumbs) { thumbs.put(t.id, grey(b)); }
        }
    }

    private android.graphics.Bitmap iconBitmap(String pkg) {
        try {
            android.graphics.drawable.Drawable d = getPackageManager().getApplicationIcon(pkg);
            int size = dp(96);
            android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(size * 2, size * 2, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(b);
            c.drawColor(Color.WHITE);
            d.setBounds(size / 2, size / 2, size * 3 / 2, size * 3 / 2);
            d.draw(c);
            return b;
        } catch (Exception e) { return null; }
    }

    private static android.graphics.Bitmap grey(android.graphics.Bitmap src) {
        android.graphics.Bitmap out = android.graphics.Bitmap.createBitmap(src.getWidth(), src.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(out);
        android.graphics.ColorMatrix m = new android.graphics.ColorMatrix();
        m.setSaturation(0);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
        p.setColorFilter(new android.graphics.ColorMatrixColorFilter(m));
        c.drawBitmap(src, 0, 0, p);
        return out;
    }

    private List<Task> readRecents() {
        List<Task> list = new ArrayList<>();
        String out = Root.recents();
        if (out == null) return list;
        Task t = null;
        boolean keep = false;
        for (String line : out.split("\n")) {
            Matcher m = RECENT.matcher(line);
            if (m.find()) {
                if (t != null && keep && t.pkg != null) list.add(t);
                t = new Task();
                t.id = Integer.parseInt(m.group(1));
                keep = m.group(2).equals("standard") || m.group(2).equals("undefined");
                continue;
            }
            if (t == null) continue;
            int i = line.indexOf("mActivityComponent=");
            if (i >= 0 && t.pkg == null) {
                String c = line.substring(i + 19).trim();
                int slash = c.indexOf('/');
                if (slash > 0) { t.pkg = c.substring(0, slash); t.cls = c.substring(slash + 1); if (t.cls.startsWith(".")) t.cls = t.pkg + t.cls; }
            }
            Matcher idle = IDLE.matcher(line);
            if (idle.find() && line.contains("lastActiveTime")) t.idleSec = Long.parseLong(idle.group(1));
        }
        if (t != null && keep && t.pkg != null) list.add(t);
        List<Task> shown = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Task k : list) {
            if (k.pkg.equals(getPackageName()) || k.pkg.equals("com.android.launcher3") || !seen.add(k.pkg)) continue;
            try { k.label = getPackageManager().getApplicationInfo(k.pkg, 0).loadLabel(getPackageManager()).toString(); }
            catch (Exception e) { continue; }   // uninstalled
            shown.add(k);
        }
        return shown;
    }

    private void renderRecents() {
        header("Recent apps");
        if (tasks == null) return;   // the cards arrive in one draw
        if (tasks.isEmpty()) { statement(null, "No recent apps."); return; }
        int from = page * RECENT_ROWS, to = Math.min(tasks.size(), from + RECENT_ROWS);
        LinearLayout rowView = null;
        for (int i = from; i < to; i++) {
            if ((i - from) % 2 == 0) {
                rowView = new LinearLayout(this);
                LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
                rl.topMargin = dp(i == from ? 20 : 12);
                content.addView(rowView, rl);
            }
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, -2, 1f);
            if ((i - from) % 2 == 1) cl.leftMargin = dp(12);
            rowView.addView(card(tasks.get(i)), cl);
        }
        if ((to - from) % 2 == 1) {   // keep a lone last card at half width
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(0, 1, 1f);
            sl.leftMargin = dp(12);
            rowView.addView(new View(this), sl);
        }
        row(button("Close all", false, v -> closeTasks(new ArrayList<>(tasks))));
    }

    /** One app: the top of its last screen (or its icon), its name and age, and a Close strip. */
    private View card(Task t) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(border(false));
        c.setPadding(1, 1, 1, 1);

        android.widget.ImageView img = new android.widget.ImageView(this);
        android.graphics.Bitmap bmp;
        synchronized (thumbs) { bmp = thumbs.get(t.id); }
        img.setBackgroundColor(Color.WHITE);
        if (bmp != null) {
            img.setImageBitmap(bmp);
            img.setScaleType(android.widget.ImageView.ScaleType.MATRIX);
            img.addOnLayoutChangeListener((v, l, tp, r, bt, ol, ot, or, ob) -> topCrop(img, bmp));
        }
        img.setOnClickListener(v -> switchTo(t));
        c.addView(img, new LinearLayout.LayoutParams(-1, dp(230)));
        c.addView(rule());

        LinearLayout label = new LinearLayout(this);
        label.setOrientation(LinearLayout.VERTICAL);
        label.setPadding(dp(12), dp(10), dp(12), dp(10));
        TextView name = text(20, false);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        name.setText(t.label);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView when = text(18, false);
        when.setText(ago(t.idleSec));
        label.addView(name);
        label.addView(when);
        label.setOnClickListener(v -> switchTo(t));
        c.addView(label);
        c.addView(rule());

        TextView close = text(20, false);
        close.setText("Close");
        close.setGravity(Gravity.CENTER);
        close.setOnClickListener(v -> closeTasks(java.util.Collections.singletonList(t)));
        c.addView(close, new LinearLayout.LayoutParams(-1, dp(52)));
        return c;
    }

    /** Scale the picture to the card's width and show its top. */
    private static void topCrop(android.widget.ImageView v, android.graphics.Bitmap b) {
        if (v.getWidth() == 0 || b.getWidth() == 0) return;
        float s = (float) v.getWidth() / b.getWidth();
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.setScale(s, s);
        v.setImageMatrix(m);
    }

    private static String ago(long s) {
        if (s < 60) return "Now";
        if (s < 3600) return (s / 60) + " min ago";
        if (s < 86400) return (s / 3600) + " h ago";
        return (s / 86400) + (s < 172800 ? " day ago" : " days ago");
    }

    private void switchTo(Task t) {
        boolean moved = false;
        try {
            getSystemService(android.app.ActivityManager.class).moveTaskToFront(t.id, 0);
            moved = true;
        } catch (RuntimeException ignored) { }
        if (!moved && t.cls != null) {
            try {
                startActivity(new Intent().setClassName(t.pkg, t.cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
                moved = true;
            } catch (RuntimeException ignored) { }
        }
        if (!moved) {
            Intent i = getPackageManager().getLaunchIntentForPackage(t.pkg);
            if (i != null) startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        finish();
        overridePendingTransition(0, 0);
    }

    private void closeTasks(List<Task> list) {
        bg.execute(() -> {
            for (Task t : list) Root.closeTask(t.id);
            List<Task> fresh = readRecents();
            int pg = Math.min(page, Math.max(0, (fresh.size() - 1) / RECENT_ROWS));
            loadThumbs(fresh, pg);
            ui.post(() -> { tasks = fresh; page = pg; render(); });
        });
    }

    // ---- notifications (replaces the system shade) ------------------------------------------------

    private List<android.service.notification.StatusBarNotification> notifs;

    private void openNotifs() {
        mode = NOTIFS;
        page = 0;
        notice = null;
        notifs = null;
        NotifService.setOnChange(() -> ui.post(this::refreshNotifs));
        refreshNotifs();
        if (notifs == null) render();
    }

    private void refreshNotifs() {
        NotifService s = NotifService.get();
        List<android.service.notification.StatusBarNotification> l = s == null ? new ArrayList<>() : s.list();
        boolean changed = notifs == null || !NotifService.keys(notifs).equals(NotifService.keys(l));
        notifs = l;
        if (changed && mode == NOTIFS) render();
    }

    private void renderNotifs() {
        header("Notifications");
        if (NotifService.get() == null) {
            statement(null, "Palma cannot see notifications yet. Turn on its notification access.");
            row(button("Notification access", false, v -> launch(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))));
            return;
        }
        if (notifs == null || notifs.isEmpty()) {
            statement(null, "No notifications.");
            row(button("Palma settings", false, v -> { mode = MAIN; page = 0; render(); }));
            return;
        }
        int from = page * NOTIF_ROWS, to = Math.min(notifs.size(), from + NOTIF_ROWS);
        boolean anyClear = false;
        for (android.service.notification.StatusBarNotification n : notifs) anyClear |= n.isClearable();
        for (int i = from; i < to; i++) {
            android.service.notification.StatusBarNotification n = notifs.get(i);
            android.os.Bundle x = n.getNotification().extras;
            CharSequence title = x.getCharSequence(android.app.Notification.EXTRA_TITLE);
            CharSequence body = x.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT);
            if (body == null) body = x.getCharSequence(android.app.Notification.EXTRA_TEXT);

            LinearLayout r = new LinearLayout(this);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(0, dp(14), 0, dp(14));
            LinearLayout words = new LinearLayout(this);
            words.setOrientation(LinearLayout.VERTICAL);
            TextView app = text(18, false);
            app.setText(appLabel(n.getPackageName()) + ", " + ago((System.currentTimeMillis() - n.getPostTime()) / 1000).toLowerCase());
            words.addView(app);
            if (title != null) {
                TextView t = text(22, false);
                t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                t.setText(title);
                t.setSingleLine(true);
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                t.setPadding(0, dp(4), 0, 0);
                words.addView(t);
            }
            if (body != null) {
                TextView b = text(20, false);
                b.setText(body);
                b.setMaxLines(3);
                b.setEllipsize(android.text.TextUtils.TruncateAt.END);
                b.setPadding(0, dp(2), 0, 0);
                words.addView(b);
            }
            r.addView(words, new LinearLayout.LayoutParams(0, -2, 1f));
            if (n.isClearable()) {
                View c = button("Clear", false, v -> { NotifService s = NotifService.get(); if (s != null) s.clear(n); });
                LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, dp(52));
                cl.leftMargin = dp(12);
                r.addView(c, cl);
            }
            r.setOnClickListener(v -> openNotif(n));
            content.addView(r);
            content.addView(rule());
        }
        if (anyClear) row(button("Clear all", false, v -> { NotifService s = NotifService.get(); if (s != null) s.clearAll(); }),
                          button("Palma settings", false, v -> { mode = MAIN; page = 0; render(); }));
        else row(button("Palma settings", false, v -> { mode = MAIN; page = 0; render(); }));
    }

    private String appLabel(String pkg) {
        try { return getPackageManager().getApplicationInfo(pkg, 0).loadLabel(getPackageManager()).toString(); }
        catch (Exception e) { return pkg; }
    }

    private void openNotif(android.service.notification.StatusBarNotification n) {
        android.app.PendingIntent pi = n.getNotification().contentIntent;
        boolean ok = false;
        if (pi != null) {
            try {
                android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
                o.setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                pi.send(this, 0, null, null, null, null, o.toBundle());
                ok = true;
            } catch (Exception ignored) { }
        }
        if (!ok) {
            Intent i = getPackageManager().getLaunchIntentForPackage(n.getPackageName());
            if (i != null) { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); ok = true; }
        }
        if (ok && (n.getNotification().flags & android.app.Notification.FLAG_AUTO_CANCEL) != 0) {
            NotifService s = NotifService.get();
            if (s != null) s.clear(n);
        }
        finish();
        overridePendingTransition(0, 0);
    }

    // ---- power (replaces the system power menu) -------------------------------------------------

    private String confirm;   // null, "restart" or "off"

    private void renderPower() {
        header("Power");
        if (confirm == null) {
            statement("Sleep now", " turns the screen off.");
            row(button("Sleep now", false, v -> { finish(); overridePendingTransition(0, 0); bg.execute(() -> Root.power("sleep")); }));
            content.addView(rule());
            statement("Restart", " starts the Palma again.");
            row(button("Restart", false, v -> { confirm = "restart"; render(); }));
            content.addView(rule());
            statement("Power off", " shuts the Palma down. The screen keeps showing that it is off.");
            row(button("Power off", false, v -> { confirm = "off"; render(); }));
            content.addView(rule());
            row(button("Cancel", false, v -> { finish(); overridePendingTransition(0, 0); }));
        } else {
            boolean off = confirm.equals("off");
            statement(null, off ? "Power off the Palma?" : "Restart the Palma?");
            row(button(off ? "Power off" : "Restart", false, v -> {
                    mode = OFF;
                    render();
                    ui.postDelayed(() -> bg.execute(() -> Root.power(off ? "off" : "restart")), 1500);   // let the panel draw this page first
                }),
                button("Cancel", false, v -> { confirm = null; render(); }));
        }
    }

    /** The last image before power-off: e-ink keeps it on the glass while the Palma is off. */
    private void renderOff() {
        boolean off = "off".equals(confirm);
        content.addView(new View(this), new LinearLayout.LayoutParams(-1, dp(260)));
        TextView t = text(34, false);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setText("Palma");
        content.addView(t);
        TextView s = text(24, false);
        s.setText(off ? "Off. Hold the power button to start." : "Restarting.");
        s.setPadding(0, dp(12), 0, 0);
        content.addView(s);
    }

    // ---- battery --------------------------------------------------------------------------------

    private Map<String, String> batt;

    private Map<String, String> readBattery() {
        Map<String, String> m = new HashMap<>();
        String out = Root.run("dumpsys batterystats");
        if (out == null) return m;
        List<String[]> wakers = new ArrayList<>();
        Pattern kernel = Pattern.compile("^\\s*Kernel Wake lock (.+?): (.+?) \\(\\d+ times\\) realtime");
        for (String line : out.split("\n")) {
            String l = line.trim();
            for (String key : new String[] {"Time on battery:", "Time on battery screen off:", "Discharge:", "Screen off discharge:", "Screen on discharge:", "Estimated battery capacity:"}) {
                if (l.startsWith(key) && !m.containsKey(key)) m.put(key, l.substring(key.length()).trim());
            }
            Matcher k = kernel.matcher(line);
            if (k.find() && wakers.size() < 50) wakers.add(new String[] {k.group(1), k.group(2)});
        }
        wakers.sort((a, b) -> Long.compare(seconds(b[1]), seconds(a[1])));
        StringBuilder w = new StringBuilder();
        for (int i = 0; i < Math.min(3, wakers.size()); i++) {
            if (seconds(wakers.get(i)[1]) < 60) break;
            if (w.length() > 0) w.append("; ");
            w.append(wakers.get(i)[0]).append(", ").append(span(seconds(wakers.get(i)[1])));
        }
        m.put("wakers", w.toString());
        return m;
    }

    /** "1h 2m 3s 456ms" (first token group) to seconds. */
    private static long seconds(String d) {
        long s = 0;
        Matcher m = Pattern.compile("(\\d+)(d|h|m|s|ms)\\b").matcher(d.split(" realtime")[0].split("\\(")[0]);
        while (m.find()) {
            long v = Long.parseLong(m.group(1));
            switch (m.group(2)) { case "d": s += v * 86400; break; case "h": s += v * 3600; break; case "m": s += v * 60; break; case "s": s += v; break; default: break; }
        }
        return s;
    }

    private static String span(long s) {
        if (s < 60) return "under a minute";
        if (s < 3600) return (s / 60) + " min";
        return (s / 3600) + " h " + ((s % 3600) / 60) + " min";
    }

    private static int mah(String v) {
        try { return Integer.parseInt(v.replaceAll("[^0-9]", "")); } catch (Exception e) { return 0; }
    }

    private void pageBattery() {
        int level = battery == null ? -1 : battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / Math.max(1, battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100));
        int plugged = battery == null ? 0 : battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        int status = battery == null ? 0 : battery.getIntExtra(BatteryManager.EXTRA_STATUS, 0);
        statement("Battery", " " + level + "%" + (plugged != 0 ? (status == BatteryManager.BATTERY_STATUS_FULL ? ", full, on the charger." : ", charging.") : ", on battery."));
        if (batt == null || batt.isEmpty()) { statement(null, "Reading battery use."); return; }
        long onBatt = seconds(batt.getOrDefault("Time on battery:", "")), off = seconds(batt.getOrDefault("Time on battery screen off:", ""));
        int cap = mah(batt.getOrDefault("Estimated battery capacity:", ""));
        if (cap == 0) cap = 3950;
        int used = mah(batt.getOrDefault("Discharge:", "")), usedOff = mah(batt.getOrDefault("Screen off discharge:", "")), usedOn = mah(batt.getOrDefault("Screen on discharge:", ""));
        if (onBatt < 600) {
            statement("Since the last full charge", ", it has been on the charger. Use it on battery for a while to see how much it uses.");
        } else {
            statement("Since the last full charge", ": " + span(onBatt) + " on battery, " + Math.round(used * 100f / cap) + "% used.");
            content.addView(rule());
            long on = Math.max(0, onBatt - off);
            if (off >= 600) statement("Asleep", " " + span(off) + ", about " + String.format(java.util.Locale.ROOT, "%.1f", usedOff * 100f / cap / (off / 3600f)) + "% an hour.");
            if (on >= 600) statement("In use", " " + span(on) + ", about " + String.format(java.util.Locale.ROOT, "%.1f", usedOn * 100f / cap / (on / 3600f)) + "% an hour.");
            String w = batt.get("wakers");
            if (w != null && !w.isEmpty()) { content.addView(rule()); statement("Keeping it awake", ": " + w + "."); }
        }
        row(button("Android battery details", false, v -> launch(new Intent(Intent.ACTION_POWER_USAGE_SUMMARY))));
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
