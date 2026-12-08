package palma.pager;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Path;
import android.graphics.Rect;
import android.media.AudioManager;
import android.view.KeyEvent;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayDeque;
import java.util.List;

/**
 * Volume Down = one page forward, Volume Up = one page back, in the active app window.
 * First choice: the accessibility scroll action on the largest vertical scroller, which lists and
 * scroll views implement as one page. Fallback: a slow swipe that holds still before lifting, so it
 * doesn't fling. Volume keys pass through while audio plays or during a call.
 */
public class PagerService extends AccessibilityService {
    private static final int MAX_NODES = 2000;

    /** Per-app refresh: when another app comes to the front, apply its profile (or the default). */
    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || event.getPackageName() == null) return;
        String pkg = event.getPackageName().toString();
        if (pkg.equals("android") || pkg.equals("com.android.systemui") || isKeyboard(pkg)) return;
        Profiles.apply(this, pkg);
    }

    private boolean isKeyboard(String pkg) {
        String ime = android.provider.Settings.Secure.getString(getContentResolver(), android.provider.Settings.Secure.DEFAULT_INPUT_METHOD);
        return ime != null && ime.startsWith(pkg + "/");
    }
    @Override public void onInterrupt() {}

    /** At screen-off, put the e-ink clock page on top so it is what the panel shows at wake.
     *  Off with: adb shell pm disable palma.pager/.LockActivity */
    /**
     * At screen-off, put the clock page on the glass. Android powers the display down before any app can draw,
     * and e-ink keeps the last image, so a sleeping Palma would show whatever app was open. Palma opens the
     * clock page (marked asleep), wakes the display for a moment so it is drawn, and puts it back to sleep.
     * Off with: adb shell pm disable palma.pager/.LockActivity
     */
    static volatile boolean parking;   // the display is on only to draw the sleep page

    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (parking) { parking = false; listenForTap(); return; }   // the second, final screen-off
            ComponentName lock = new ComponentName(c, LockActivity.class);
            int st = getPackageManager().getComponentEnabledSetting(lock);
            if (st == PackageManager.COMPONENT_ENABLED_STATE_DISABLED || st == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER) { listenForTap(); return; }
            Intent a = new Intent().setComponent(lock)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            new Thread(() -> {
                parking = true;
                Root.run("setprop sys.boox.epdc.sleep 1");   // the shim draws every frame now (no motion skip)
                try { startActivity(a); } catch (RuntimeException e) { android.util.Log.w("palma-pager", "lock page not started", e); }
                Root.run("input keyevent WAKEUP");
                try { Thread.sleep(1400); } catch (InterruptedException ignored) { }   // the page draws and the panel finishes
                if (parking) Root.run("input keyevent SLEEP");
                else android.util.Log.i("palma-pager", "woken while drawing the sleep page");
            }).start();
        }
    };

    /** At screen-on, stop listening for taps and bring the touch chip back if Boox's kernel left it suspended. */
    private final BroadcastReceiver screenOn = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (parking) return;   // Palma woke the display only to draw the sleep page
            listening = false;
            new Thread(() -> {
                Root.run("setprop sys.boox.epdc.sleep 0");
                Root.stopWaitingForTouch();
                if (Root.wakeTouch()) android.util.Log.i("palma-pager", "touch chip was suspended: driver restarted");
            }).start();
        }
    };

    // ---- tap to wake: Android ignores touches while the screen is off, so listen to the chip directly ----

    private volatile boolean listening;

    private void listenForTap() {
        listening = true;
        new Thread(() -> {
            try { Thread.sleep(800); } catch (InterruptedException e) { return; }   // the press that turned it off
            if (!listening) return;
            android.util.Log.i("palma-pager", "screen off: listening for a tap");
            boolean touched = Root.waitForTouch();
            android.util.Log.i("palma-pager", "tap listener returned, touched=" + touched + " listening=" + listening);
            android.os.PowerManager pm = getSystemService(android.os.PowerManager.class);
            if (touched && listening && !pm.isInteractive()) {
                android.util.Log.i("palma-pager", "tap on the sleeping screen: waking");
                Root.run("input keyevent WAKEUP");
                // One tap wakes and opens: close the clock page so the last app is showing.
                try {
                    startActivity(new Intent(this, LockActivity.class).putExtra(LockActivity.EXTRA_CLOSE, true)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
                } catch (RuntimeException e) { /* clock page turned off: nothing to close */ }
            }
        }).start();
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF));
        registerReceiver(screenOn, new IntentFilter(Intent.ACTION_SCREEN_ON));
        addTopEdge();
        // Palma's notifications page replaces the system shade, and nothing pops up over the page you read.
        new Thread(() -> { Root.run("cmd statusbar send-disable-flag statusbar-expansion\nsettings put global heads_up_notifications_enabled 0"); Root.armGesture(); }).start();
    }

    @Override
    public void onDestroy() {
        try { unregisterReceiver(screenOff); } catch (IllegalArgumentException ignored) {}
        try { unregisterReceiver(screenOn); } catch (IllegalArgumentException ignored) {}
        android.view.WindowManager wm = getSystemService(android.view.WindowManager.class);
        try { if (edge != null) wm.removeView(edge); } catch (RuntimeException ignored) {}
        hideVolume.run();
        new Thread(() -> Root.run("cmd statusbar send-disable-flag none")).start();   // give the system shade back
        super.onDestroy();
    }

    // ---- swipe down from the top edge: Palma's notifications ------------------------------------

    private View edge;

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private void addTopEdge() {
        android.view.WindowManager wm = getSystemService(android.view.WindowManager.class);
        edge = new View(this);
        final float[] y0 = {0};
        final boolean[] fired = {false};
        edge.setOnTouchListener((v, ev) -> {
            int a = ev.getActionMasked();
            float dy = ev.getRawY() - y0[0];
            if (a == android.view.MotionEvent.ACTION_DOWN) { y0[0] = ev.getRawY(); fired[0] = false; }
            // SystemUI's own top-edge detector takes the touch over (CANCEL) once a swipe down starts,
            // so a cancel that has moved down counts as the gesture too.
            else if (!fired[0] && ((a == android.view.MotionEvent.ACTION_MOVE && dy > dp(36))
                    || (a == android.view.MotionEvent.ACTION_CANCEL && dy > dp(16)))) {
                fired[0] = true;
                openNotifications();
            }
            return true;
        });
        android.view.WindowManager.LayoutParams lp = new android.view.WindowManager.LayoutParams(
                android.view.WindowManager.LayoutParams.MATCH_PARENT, dp(14),
                android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                android.graphics.PixelFormat.TRANSPARENT);
        lp.gravity = android.view.Gravity.TOP;
        lp.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.setFitInsetsTypes(0);
        try { wm.addView(edge, lp); } catch (RuntimeException e) { android.util.Log.w("palma-pager", "top edge not added", e); edge = null; }
    }

    private void openNotifications() {
        try {
            startActivity(new Intent(this, SettingsActivity.class).putExtra(SettingsActivity.EXTRA_NOTIFS, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        } catch (RuntimeException ex) { android.util.Log.w("palma-pager", "notifications not opened", ex); }
    }

    // ---- volume: Palma's own level box instead of the system slider ----------------------------

    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private android.widget.LinearLayout volBox;
    private final Runnable hideVolume = () -> {
        if (volBox == null) return;
        try { getSystemService(android.view.WindowManager.class).removeView(volBox); } catch (RuntimeException ignored) {}
        volBox = null;
    };

    private void changeVolume(boolean up) {
        AudioManager am = getSystemService(AudioManager.class);
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, up ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, 0);
        showVolume(am.getStreamVolume(AudioManager.STREAM_MUSIC), am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
    }

    private void showVolume(int cur, int max) {
        android.view.WindowManager wm = getSystemService(android.view.WindowManager.class);
        if (volBox == null) {
            volBox = new android.widget.LinearLayout(this);
            volBox.setOrientation(android.widget.LinearLayout.VERTICAL);
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setColor(android.graphics.Color.WHITE);
            g.setStroke(1, android.graphics.Color.BLACK);
            volBox.setBackground(g);
            volBox.setPadding(dp(20), dp(16), dp(20), dp(20));
            android.view.WindowManager.LayoutParams lp = new android.view.WindowManager.LayoutParams(
                    android.view.WindowManager.LayoutParams.MATCH_PARENT, android.view.WindowManager.LayoutParams.WRAP_CONTENT,
                    android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    android.graphics.PixelFormat.OPAQUE);
            lp.gravity = android.view.Gravity.TOP;
            lp.y = dp(48);
            lp.horizontalMargin = 0.05f;
            try { wm.addView(volBox, lp); } catch (RuntimeException e) { volBox = null; return; }
        }
        volBox.removeAllViews();
        android.widget.TextView t = new android.widget.TextView(this);
        t.setTextColor(android.graphics.Color.BLACK);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 24);
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder("Volume");
        sb.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, 6, 0);
        sb.append(cur == 0 ? " is off." : " " + cur + " of " + max + ".");
        t.setText(sb);
        volBox.addView(t);
        android.widget.LinearLayout cells = new android.widget.LinearLayout(this);
        for (int i = 0; i < max; i++) {
            View c = new View(this);
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setColor(i < cur ? android.graphics.Color.BLACK : android.graphics.Color.WHITE);
            g.setStroke(1, android.graphics.Color.BLACK);
            c.setBackground(g);
            android.widget.LinearLayout.LayoutParams cl = new android.widget.LinearLayout.LayoutParams(0, dp(28), 1f);
            if (i > 0) cl.leftMargin = -1;
            cells.addView(c, cl);
        }
        android.widget.LinearLayout.LayoutParams ll = new android.widget.LinearLayout.LayoutParams(-1, -2);
        ll.topMargin = dp(12);
        volBox.addView(cells, ll);
        main.removeCallbacks(hideVolume);
        main.postDelayed(hideVolume, 2500);
    }

    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k != KeyEvent.KEYCODE_VOLUME_DOWN && k != KeyEvent.KEYCODE_VOLUME_UP) return false;
        AudioManager am = getSystemService(AudioManager.class);
        if (am == null || am.getMode() != AudioManager.MODE_NORMAL) return false;   // calls keep the system's own volume
        boolean pageKeys = getSharedPreferences("palma", MODE_PRIVATE).getBoolean("page_keys", true);
        if (pageKeys && inPalma()) return false;   // Palma turns its own pages
        if (!pageKeys || am.isMusicActive()) {     // the keys set the volume: show Palma's box, not the system slider
            if (e.getAction() == KeyEvent.ACTION_DOWN) changeVolume(k == KeyEvent.KEYCODE_VOLUME_UP);
            return true;
        }
        if (k == KeyEvent.KEYCODE_VOLUME_DOWN) {
            // A short press turns forward one page; a hold of 0.6 s opens Recent apps (decided on release).
            if (e.getAction() == KeyEvent.ACTION_UP) {
                if (e.getEventTime() - e.getDownTime() >= 600) openRecents();
                else page(true);
            }
            return true;
        }
        // Vol Up: a short press turns back one page, a hold of 0.6 s opens Palma (decided on release).
        if (e.getAction() == KeyEvent.ACTION_UP) {
            if (e.getEventTime() - e.getDownTime() >= 600) openPalma();
            else page(false);
        }
        return true;
    }

    private boolean inPalma() {
        AccessibilityNodeInfo r = getRootInActiveWindow();
        return r != null && getPackageName().contentEquals(r.getPackageName() == null ? "" : r.getPackageName());
    }

    private void openRecents() {
        try {
            startActivity(new Intent(this, SettingsActivity.class).putExtra(SettingsActivity.EXTRA_RECENTS, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        } catch (RuntimeException ex) { android.util.Log.w("palma-pager", "Recent apps not opened", ex); }
    }

    private void openPalma() {
        try {
            startActivity(new Intent(this, SettingsActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        } catch (RuntimeException ex) { android.util.Log.w("palma-pager", "Palma not opened", ex); }
    }

    private void page(boolean forward) {
        AccessibilityNodeInfo root = activeRoot();
        if (root == null) return;
        Rect screen = new Rect();
        root.getBoundsInScreen(screen);
        AccessibilityNodeInfo best = largestScroller(root, screen.height());
        int action = forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
        if (best != null && best.performAction(action)) return;
        Rect r = new Rect();
        if (best != null) best.getBoundsInScreen(r);
        else r.set(screen);
        swipe(forward, r);
    }

    /** Root of the active application window (a dialog counts); falls back to the active window. */
    private AccessibilityNodeInfo activeRoot() {
        List<AccessibilityWindowInfo> ws = getWindows();
        for (AccessibilityWindowInfo w : ws)
            if (w.isActive() && w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
                AccessibilityNodeInfo n = w.getRoot();
                if (n != null) return n;
            }
        return getRootInActiveWindow();
    }

    private static AccessibilityNodeInfo largestScroller(AccessibilityNodeInfo root, int screenH) {
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        AccessibilityNodeInfo best = null;
        long bestArea = 0;
        int seen = 0;
        Rect b = new Rect();
        while (!q.isEmpty() && seen++ < MAX_NODES) {
            AccessibilityNodeInfo n = q.poll();
            if (n.isScrollable() && n.isVisibleToUser() && vertical(n)) {
                n.getBoundsInScreen(b);
                long area = (long) b.width() * b.height();
                if (b.height() >= screenH / 4 && area > bestArea) { bestArea = area; best = n; }
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        return best;
    }

    /** Skip horizontal-only scrollers (carousels, tabs): one row with several columns. */
    private static boolean vertical(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo.CollectionInfo ci = n.getCollectionInfo();
        if (ci != null && ci.getRowCount() == 1 && ci.getColumnCount() > 1) return false;
        List<AccessibilityNodeInfo.AccessibilityAction> acts = n.getActionList();
        boolean hasLR = acts.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT)
                || acts.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT);
        boolean hasUD = acts.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP)
                || acts.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN);
        return hasUD || !hasLR;
    }

    /** Drag 3/4 of the area's height, then hold still for 150 ms before lifting: no fling. */
    private void swipe(boolean forward, Rect r) {
        float x = r.exactCenterX();
        float top = r.top + r.height() / 8f, bottom = r.bottom - r.height() / 8f;
        float from = forward ? bottom : top, to = forward ? top : bottom;
        Path move = new Path();
        move.moveTo(x, from);
        move.lineTo(x, to);
        final GestureDescription.StrokeDescription drag = new GestureDescription.StrokeDescription(move, 0, 300, true);
        Path hold = new Path();
        hold.moveTo(x, to);
        hold.lineTo(x + 1, to);
        final GestureDescription.StrokeDescription still = drag.continueStroke(hold, 0, 150, false);
        dispatchGesture(new GestureDescription.Builder().addStroke(drag).build(), new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription g) {
                dispatchGesture(new GestureDescription.Builder().addStroke(still).build(), null, null);
            }
        }, null);
    }
}
