package app.sphbuttons;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.os.Build;
import android.service.notification.StatusBarNotification;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Phone calls, from the phone app's call notification: who, whether it's ringing, and its own
 * buttons (Answer, Decline, Hang up, Speaker...). The car screen shows them, so the phone app's
 * portrait-only call screen isn't needed while driving. Pressing a button sends the phone app's own
 * action, which needs no call permission.
 */
public final class CallWatcher {
    private CallWatcher() {}

    public enum Role { ANSWER, END, OTHER }

    public static final class Action {
        public final String title;
        public final Role role;
        final PendingIntent intent;

        Action(String title, Role role, PendingIntent intent) {
            this.title = title;
            this.role = role;
            this.intent = intent;
        }
    }

    private static volatile String key = "";
    public static volatile String caller = "";
    public static volatile String status = "";
    public static volatile boolean ringing;
    public static volatile long since; // when the call was answered (elapsed clock), 0 if unknown
    private static volatile List<Action> actions = Collections.emptyList();

    public static boolean active() {
        return !key.isEmpty();
    }

    public static List<Action> actions() {
        return actions;
    }

    static boolean isCall(Notification n) {
        if (n == null) return false;
        if (Notification.CATEGORY_CALL.equals(n.category)) return true;
        String template = n.extras.getString("android.template");
        return template != null && template.contains("CallStyle");
    }

    /** Returns true if this was a call notification. */
    static boolean onPosted(Context c, StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        if (!isCall(n) || sbn.getPackageName().equals(c.getPackageName())) return false;
        boolean starting = !active();
        caller = first(text(n.extras.getCharSequence(Notification.EXTRA_TITLE)), "Phone call");
        String text = text(n.extras.getCharSequence(Notification.EXTRA_TEXT));
        List<Action> list = new ArrayList<>();
        // CallStyle keeps its buttons in extras (Android 12 and newer)
        addExtra(list, n, "android.answerIntent", "Answer", Role.ANSWER);
        addExtra(list, n, "android.declineIntent", "Decline", Role.END);
        addExtra(list, n, "android.hangUpIntent", "Hang up", Role.END);
        if (n.actions != null) {
            for (Notification.Action a : n.actions) {
                String t = text(a.title);
                if (a.actionIntent == null || t.isEmpty()) continue;
                boolean have = false;
                for (Action x : list) if (x.title.equalsIgnoreCase(t) || a.actionIntent.equals(x.intent)) have = true;
                if (!have) list.add(new Action(t, roleOf(t), a.actionIntent));
            }
        }
        int type = n.extras.getInt("android.callType", 0); // CallStyle: 1 incoming, 2 ongoing, 3 screening
        boolean ring = type == 1 || type == 3 || (type == 0 && find(list, Role.ANSWER) != null);
        if (ringing && !ring) since = android.os.SystemClock.elapsedRealtime(); // answered
        else if (starting && !ring) since = n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false) && n.when > 0
                ? android.os.SystemClock.elapsedRealtime() - Math.max(0, System.currentTimeMillis() - n.when)
                : android.os.SystemClock.elapsedRealtime();
        ringing = ring;
        status = ring ? "Incoming call" : first(text, "In a call");
        actions = Collections.unmodifiableList(list);
        key = sbn.getKey();
        AppLog.notifyWatchers();
        if (starting) {
            AppLog.add("Call: " + (ring ? "incoming" : "in progress") + ", buttons " + titles(list)); // no names or numbers in the log
            CallScreen.onCall(c, true);
        }
        return true;
    }

    static void onRemoved(Context c, StatusBarNotification sbn) {
        if (!sbn.getKey().equals(key)) return;
        clear();
        AppLog.add("Call ended");
        CallScreen.onCall(c, false);
    }

    /** Presses one of the call's own buttons. */
    public static String press(Context c, Action a) {
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                a.intent.send(c, 0, null, null, null, null,
                        android.app.ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                                android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle());
            } else {
                a.intent.send();
            }
            return "call: " + a.title;
        } catch (PendingIntent.CanceledException e) {
            return "couldn't press " + a.title + " (the call may have ended)";
        }
    }

    static void clear() {
        key = "";
        caller = "";
        status = "";
        ringing = false;
        since = 0;
        actions = Collections.emptyList();
        AppLog.notifyWatchers();
    }

    private static Role roleOf(String title) {
        String t = title.toLowerCase(java.util.Locale.ROOT);
        if (t.contains("answer") || t.contains("accept")) return Role.ANSWER;
        if (t.contains("hang up") || t.contains("end call") || t.equals("end") || t.contains("decline") || t.contains("reject")) return Role.END;
        return Role.OTHER;
    }

    private static Action find(List<Action> list, Role role) {
        for (Action a : list) if (a.role == role) return a;
        return null;
    }

    /**
     * The stereo's Phone button during a call, as Pioneer's manual has it: press answers a ringing call
     * or ends one in progress; hold rejects. Null for other buttons, or if the phone app gave no such button.
     */
    static String phoneButton(Context c, String button) {
        boolean press = "PHONE".equals(button), held = "PHONE_LONG".equals(button);
        if (!press && !held) return null;
        Action a = find(actions, press && ringing ? Role.ANSWER : Role.END);
        return a == null ? Actions.perform(c, "car_home") : press(c, a);
    }

    /** Forgets a call whose notification is gone (it ended while this app wasn't watching). */
    static void clearIfGone(Context c, StatusBarNotification[] all) {
        if (!active()) return;
        for (StatusBarNotification s : all) if (s.getKey().equals(key)) return;
        clear();
        CallScreen.onCall(c, false);
    }

    private static void addExtra(List<Action> list, Notification n, String extra, String title, Role role) {
        Object v = n.extras.get(extra);
        if (v instanceof PendingIntent) list.add(new Action(title, role, (PendingIntent) v));
    }

    private static String titles(List<Action> list) {
        List<String> t = new ArrayList<>();
        for (Action a : list) t.add(a.title);
        return t.isEmpty() ? "(none)" : String.join(", ", t);
    }

    private static String text(CharSequence s) {
        return s == null ? "" : s.toString().trim();
    }

    private static String first(String a, String b) {
        return a.isEmpty() ? b : a;
    }
}
