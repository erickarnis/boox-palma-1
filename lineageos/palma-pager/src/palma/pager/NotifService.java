package palma.pager;

import android.app.Notification;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Keeps Palma's notifications page in step with the system. Enabled with
 * `cmd notification allow_listener palma.pager/palma.pager.NotifService`.
 */
public class NotifService extends NotificationListenerService {
    private static volatile NotifService instance;
    private static volatile Runnable onChange;

    static NotifService get() { return instance; }
    static void setOnChange(Runnable r) { onChange = r; }

    @Override public void onListenerConnected() { instance = this; changed(); }
    @Override public void onListenerDisconnected() { instance = null; }
    @Override public void onNotificationPosted(StatusBarNotification sbn) { changed(); }
    @Override public void onNotificationRemoved(StatusBarNotification sbn) { changed(); }

    private static void changed() { Runnable r = onChange; if (r != null) r.run(); }

    /** Newest first, without group summaries and Palma's own. */
    List<StatusBarNotification> list() {
        List<StatusBarNotification> out = new ArrayList<>();
        StatusBarNotification[] all;
        try { all = getActiveNotifications(); } catch (RuntimeException e) { return out; }
        if (all == null) return out;
        for (StatusBarNotification n : all) {
            if ((n.getNotification().flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
            if (n.getPackageName().equals(getPackageName())) continue;
            out.add(n);
        }
        out.sort((a, b) -> Long.compare(b.getPostTime(), a.getPostTime()));
        return out;
    }

    void clear(StatusBarNotification n) { cancelNotification(n.getKey()); }
    void clearAll() { cancelAllNotifications(); }

    static List<String> keys(List<StatusBarNotification> l) {
        String[] k = new String[l.size()];
        for (int i = 0; i < k.length; i++) k[i] = l.get(i).getKey() + "@" + l.get(i).getPostTime();
        return Arrays.asList(k);
    }
}
