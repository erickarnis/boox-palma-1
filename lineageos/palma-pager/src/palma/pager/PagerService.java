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
    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            ComponentName lock = new ComponentName(c, LockActivity.class);
            int st = getPackageManager().getComponentEnabledSetting(lock);
            if (st == PackageManager.COMPONENT_ENABLED_STATE_DISABLED || st == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER) return;
            Intent a = new Intent().setComponent(lock)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            try { startActivity(a); } catch (RuntimeException e) { android.util.Log.w("palma-pager", "lock page not started", e); }
        }
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF));
    }

    @Override
    public void onDestroy() {
        try { unregisterReceiver(screenOff); } catch (IllegalArgumentException ignored) {}
        super.onDestroy();
    }

    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k != KeyEvent.KEYCODE_VOLUME_DOWN && k != KeyEvent.KEYCODE_VOLUME_UP) return false;
        AudioManager am = getSystemService(AudioManager.class);
        if (am != null && (am.isMusicActive() || am.getMode() != AudioManager.MODE_NORMAL)) return false;
        if (!getSharedPreferences("palma", MODE_PRIVATE).getBoolean("page_keys", true)) return false;
        if (inPalma()) return false;   // Palma turns its own pages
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
