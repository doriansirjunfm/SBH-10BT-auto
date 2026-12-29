package app.sphbuttons;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

/**
 * Car mode: on while the phone is with the stereo (or turned on by hand). While it is on,
 * the car screen opens when the stereo connects and the car bar stays over other apps.
 */
public final class CarMode {
    private CarMode() {}

    public static volatile boolean active;
    private static volatile Context appContext;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Runnable stopLater = () -> {
        if (!Hub.connected() && appContext != null) stop(appContext);
    };

    public static void start(Context c, boolean openScreen, String reason) {
        appContext = c.getApplicationContext();
        main.removeCallbacks(stopLater);
        if (!active) {
            AppLog.add("Car mode on (" + reason + ")");
            AutoReply.reset();
        }
        active = true;
        if (openScreen) CarActivity.open(c, null);
        main.post(() -> CarBar.update(appContext));
        AppLog.notifyWatchers();
    }

    public static void stop(Context c) {
        appContext = c.getApplicationContext();
        main.removeCallbacks(stopLater);
        if (active) AppLog.add("Car mode off");
        AutoReply.reset();
        active = false;
        main.post(() -> {
            CarBar.update(appContext);
            CarActivity.finishIfOpen();
        });
        AppLog.notifyWatchers();
    }

    /**
     * The stereo's Bluetooth link is gone: car mode off now, and every screen of this app closes
     * (car screen, car bar, settings); anything being read aloud stops.
     */
    public static void quit(Context c, String why) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastQuit < 5000) return; // the socket closing and Bluetooth's notice both arrive
        lastQuit = now;
        AppLog.add("Closing the app: " + why + ". Only the listener for the stereo keeps running.");
        Messages.stopSpeaking();
        stop(c);
        Conversations.clear();
        NavWatcher.clear();
        main.post(() -> {
            CarActivity.finishIfOpen();
            MainActivity.finishIfOpen();
            CallScreen.quit(appContext);
            // stop watching notifications (music, messages, navigation) until the stereo is back
            PhoneListener.sleep();
        });
    }

    static long lastQuit = -10_000;

    /** The stereo connected: turn car mode on and show the car screen, if the user wants that. */
    public static void onStereoConnected(Context c) {
        if (!Actions.prefs(c).getBoolean("car_auto", true)) return;
        start(c, !active || !CarActivity.visible, "stereo connected");
    }

    /** The stereo went away: end car mode unless it comes back within a minute (a restart, a tunnel...). */
    public static void onStereoDisconnected(Context c) {
        appContext = c.getApplicationContext();
        if (!active) return;
        main.removeCallbacks(stopLater);
        main.postDelayed(stopLater, 60_000);
    }
}
