package app.sphbuttons;

import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * With notification access, Android lets this app see which music app is playing
 * and read new message notifications. Nothing leaves the phone except what is sent to the stereo.
 */
public class PhoneListener extends NotificationListenerService {
    private static volatile PhoneListener instance;
    /** What the last look at the phone's notifications found, for Settings > Navigation check. */
    public static volatile String lastScan = "";

    public static boolean connected() {
        return instance != null;
    }

    /** Stops watching notifications until {@link #wake} (the stereo disconnected). */
    public static void sleep() {
        PhoneListener l = instance;
        if (l == null) return;
        try {
            l.requestUnbind();
            AppLog.add("Notification watching paused until the stereo connects");
        } catch (RuntimeException e) {
            AppLog.add("Couldn't pause notification watching: " + e.getMessage());
        }
    }

    /** Starts watching notifications again (the stereo connected, or the app was opened). */
    public static void wake(android.content.Context c) {
        if (instance != null || !MediaBridge.hasAccess(c)) return;
        try {
            requestRebind(MediaBridge.listenerName(c));
        } catch (RuntimeException e) {
            AppLog.add("Couldn't resume notification watching: " + e.getMessage());
        }
    }

    @Override
    public void onListenerConnected() {
        AppLog.init(this);
        instance = this;
        MediaBridge.attach(this);
        rescan();
    }

    @Override
    public void onListenerDisconnected() {
        instance = null;
        MediaBridge.detach();
    }

    /**
     * Looks at the notifications already showing, so navigation that started before this app was
     * listening (or before the car screen opened) shows up straight away, not at its next update.
     */
    public static void rescan() {
        PhoneListener l = instance;
        if (l == null) return;
        try {
            StatusBarNotification[] all = l.getActiveNotifications();
            if (all == null) {
                lastScan = "Android returned no notifications";
                return;
            }
            boolean found = false;
            CallWatcher.clearIfGone(l, all);
            java.util.TreeMap<String, Integer> byApp = new java.util.TreeMap<>();
            for (StatusBarNotification sbn : all) {
                CallWatcher.onPosted(l, sbn);
                found |= NavWatcher.onPosted(l, sbn);
                byApp.merge(sbn.getPackageName(), 1, Integer::sum);
            }
            lastScan = android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis()) + ": "
                    + all.length + " notifications showing" + (all.length == 0 ? "" : " (" + byApp.toString().replaceAll("[{}]", "") + ")")
                    + (found ? "; navigation found" : "; no navigation found");
            AppLog.notifyWatchers();
            if (!found) NavWatcher.clearIfGone(all);
        } catch (RuntimeException e) {
            AppLog.add("Couldn't read current notifications: " + e.getMessage());
        }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (CallWatcher.onPosted(this, sbn)) return;
        NavWatcher.onPosted(this, sbn);
        Messages.onPosted(this, sbn);
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        CallWatcher.onRemoved(this, sbn);
        NavWatcher.onRemoved(sbn);
    }
}
