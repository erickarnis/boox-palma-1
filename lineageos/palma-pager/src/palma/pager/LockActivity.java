package palma.pager;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.BatteryManager;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Date;

/**
 * E-ink lock/clock page: time, date and battery, black on white, no motion. Shown when the screen
 * turns off (by PagerService) so it is already on top at wake. Tap anywhere to open the last app.
 * Not a security screen: Android's own lock screen (PIN) still applies if one is set.
 */
public class LockActivity extends Activity {
    static final String EXTRA_CLOSE = "palma.close";
    private TextView time, date, status, hint;

    private final BroadcastReceiver updates = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (Intent.ACTION_BATTERY_CHANGED.equals(i.getAction())) battery = i;
            refresh();
        }
    };
    private Intent battery;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (getIntent().getBooleanExtra(EXTRA_CLOSE, false)) { close(); return; }
        setShowWhenLocked(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        int pad = dp(32);
        root.setPadding(pad, dp(96), pad, dp(48));

        time = text(104, Typeface.create("sans-serif", Typeface.NORMAL));
        time.setFontFeatureSettings("tnum");
        time.setIncludeFontPadding(false);
        date = text(24, Typeface.create("sans-serif", Typeface.NORMAL));
        date.setPadding(0, dp(8), 0, dp(24));

        View rule = new View(this);
        rule.setBackgroundColor(Color.BLACK);
        root.addView(time);
        root.addView(date);
        root.addView(rule, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1));

        status = text(20, Typeface.create("sans-serif", Typeface.NORMAL));
        status.setPadding(0, dp(16), 0, 0);
        root.addView(status);

        View spacer = new View(this);
        root.addView(spacer, new LinearLayout.LayoutParams(1, 0, 1f));

        hint = text(20, Typeface.create("sans-serif", Typeface.NORMAL));
        hint.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(hint, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        root.setOnClickListener(v -> close());
        setContentView(root);
        getWindow().setDecorFitsSystemWindows(false);
        WindowInsetsController ic = getWindow().getInsetsController();
        if (ic != null) {
            ic.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
            ic.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_TIME_TICK);
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        f.addAction(Intent.ACTION_BATTERY_CHANGED);
        battery = registerReceiver(updates, f);
        refresh();
    }

    @Override
    protected void onPause() {
        super.onPause();
        unregisterReceiver(updates);
    }

    @Override public void onBackPressed() { close(); }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (i.getBooleanExtra(EXTRA_CLOSE, false)) close();   // woken by a tap: go straight to the last app
    }

    private void close() {
        finish();
        overridePendingTransition(0, 0);
    }

    private void refresh() {
        // E-ink keeps this page on the glass while the Palma sleeps, so say which state it is in.
        boolean awake = getSystemService(android.os.PowerManager.class).isInteractive() && !PagerService.parking;
        hint.setText(awake ? "Tap to open" : "Asleep. Press the power button to wake.");
        Date now = new Date();
        time.setText(DateFormat.format(DateFormat.is24HourFormat(this) ? "H:mm" : "h:mm", now));
        date.setText(DateFormat.format("EEEE d MMMM", now));
        if (battery != null) {
            int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int st = battery.getIntExtra(BatteryManager.EXTRA_STATUS, 0);
            String s = "Battery " + (level * 100 / Math.max(scale, 1)) + "%";
            if (st == BatteryManager.BATTERY_STATUS_CHARGING) s += ", charging";
            else if (st == BatteryManager.BATTERY_STATUS_FULL) s += ", full";
            status.setText(s);
        }
    }

    private TextView text(int sp, Typeface tf) {
        TextView t = new TextView(this);
        t.setTextColor(Color.BLACK);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(tf);
        return t;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
