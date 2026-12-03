package palma.pager;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Refresh profiles: a default (g_motion, g_wf) and optional per-app overrides (m:<pkg>, w:<pkg>).
 * motion: 0 = jump, 1 = black and white while moving. wf: 255 = standard, 5 = gentler.
 * PagerService calls apply() when the front app changes; it writes the shim's properties only on change.
 */
final class Profiles {
    private Profiles() {}

    private static final ExecutorService bg = Executors.newSingleThreadExecutor();
    private static int appliedMotion = -1, appliedWf = -1;

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("palma", Context.MODE_PRIVATE); }

    static int defMotion(Context c) { return prefs(c).getInt("g_motion", 0); }
    static int defWf(Context c) { return prefs(c).getInt("g_wf", 255); }

    /** -1 when the app follows the default. */
    static int appMotion(Context c, String pkg) { return prefs(c).getInt("m:" + pkg, -1); }
    static int appWf(Context c, String pkg) { return prefs(c).getInt("w:" + pkg, -1); }

    static boolean hasOwn(Context c, String pkg) { return appMotion(c, pkg) >= 0 || appWf(c, pkg) >= 0; }

    static int ownCount(Context c) {
        java.util.Set<String> apps = new java.util.HashSet<>();
        for (String k : prefs(c).getAll().keySet()) if (k.startsWith("m:") || k.startsWith("w:")) apps.add(k.substring(2));
        return apps.size();
    }

    static String describe(int motion, int wf) {
        String m = motion == 1 ? "black and white" : "jump";
        String w = wf == 5 ? "gentler" : "standard";
        return m.substring(0, 1).toUpperCase() + m.substring(1) + ", " + w;
    }

    /** The profile the shim should run for this app. */
    static int[] wanted(Context c, String pkg) {
        int m = pkg == null ? -1 : appMotion(c, pkg), w = pkg == null ? -1 : appWf(c, pkg);
        return new int[] {m >= 0 ? m : defMotion(c), w >= 0 ? w : defWf(c)};
    }

    /** Applies the app's profile if it differs from the one last applied. Off the main thread. */
    static void apply(Context c, String pkg) {
        if (!prefs(c).contains("g_motion") && !hasOwn(c, pkg) && appliedMotion < 0) return;   // nothing configured yet
        int[] w = wanted(c, pkg);
        synchronized (Profiles.class) {
            if (w[0] == appliedMotion && w[1] == appliedWf) return;
            appliedMotion = w[0];
            appliedWf = w[1];
        }
        bg.execute(() -> Root.profile(w[0], w[1]));
    }

    /** Called by the settings screen after it wrote the shim's properties itself. */
    static synchronized void noteApplied(int motion, int wf) { appliedMotion = motion; appliedWf = wf; }
}
