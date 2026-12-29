package app.sphbuttons;

import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.WindowManager;

/**
 * What the app does when a call starts or ends while driving: shows the car screen with the call,
 * keeps the display sideways if it was sideways (the phone app's call screen is portrait-only), and,
 * if chosen, asks Android to keep the call on the phone instead of the stereo.
 */
final class CallScreen {
    private CallScreen() {}

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static View hold;
    private static volatile long sidewaysAt = -1; // when the car screen was last seen sideways

    /** The car screen was in front, sideways: a call placed from it counts as started sideways. */
    static void sawSideways() {
        sidewaysAt = android.os.SystemClock.elapsedRealtime();
    }

    /** On the main thread: a call started ({@code on}) or ended. */
    static void onCall(Context c, boolean on) {
        Context app = c.getApplicationContext();
        main.post(() -> {
            if (on) {
                if (!CarMode.active && !Hub.connected()) return; // calls outside the car are none of this app's business
                boolean sideways = app.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE
                        || sidewaysAt >= 0 && android.os.SystemClock.elapsedRealtime() - sidewaysAt < 20_000;
                if (Actions.prefs(app).getBoolean("calls_on_car_screen", true)) CarActivity.open(app, CarActivity.HOME);
                if (sideways && Actions.prefs(app).getBoolean("call_keep_sideways", true)) holdSideways(app);
                keepOnPhone(app);
            } else {
                release(app);
            }
        });
    }

    /** An invisible, untouchable window that asks for a sideways display; Android applies it to every app. */
    private static void holdSideways(Context c) {
        if (hold != null || !Settings.canDrawOverlays(c)) return;
        View v = new View(c);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSPARENT);
        lp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
        lp.screenOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
        try {
            c.getSystemService(WindowManager.class).addView(v, lp);
            hold = v;
            AppLog.add("Call: keeping the display sideways");
        } catch (RuntimeException e) {
            AppLog.add("Call: couldn't keep the display sideways: " + e.getMessage());
        }
    }

    static boolean holding() {
        return hold != null;
    }

    /** The app is closing (the car went off, perhaps mid-call): never leave the display held sideways. */
    static void quit(Context c) {
        CallWatcher.clear();
        sidewaysAt = -1;
        release(c.getApplicationContext());
    }

    private static void release(Context c) {
        View v = hold;
        hold = null;
        if (v != null) try {
            c.getSystemService(WindowManager.class).removeView(v);
        } catch (RuntimeException ignored) {
        }
        if (Build.VERSION.SDK_INT >= 31 && !"stereo".equals(callAudio(c))) c.getSystemService(AudioManager.class).clearCommunicationDevice();
    }

    static String callAudio(Context c) {
        String v = Actions.prefs(c).getString("call_audio", "stereo");
        return v == null ? "stereo" : v;
    }

    /**
     * "Keep calls on the phone": the stereo has been asked to let go of its call link (CrpService), so the
     * call is on the phone already; this picks its loudspeaker or earpiece. Android's phone app owns a
     * call's audio and may ignore the request; the log says what happened.
     */
    private static void keepOnPhone(Context c) {
        String want = callAudio(c);
        if ("stereo".equals(want)) return;
        ask(c, want);
        main.postDelayed(() -> { if (CallWatcher.active()) ask(c, want); }, 1500); // the phone app routes the call as it connects
        main.postDelayed(() -> report(c, want), 3000);
    }

    @SuppressWarnings("deprecation")
    private static void ask(Context c, String want) {
        AudioManager am = c.getSystemService(AudioManager.class);
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                int type = "earpiece".equals(want) ? AudioDeviceInfo.TYPE_BUILTIN_EARPIECE : AudioDeviceInfo.TYPE_BUILTIN_SPEAKER;
                for (AudioDeviceInfo d : am.getAvailableCommunicationDevices()) {
                    if (d.getType() == type) {
                        am.setCommunicationDevice(d);
                        return;
                    }
                }
            } else {
                if (am.isBluetoothScoOn()) am.setBluetoothScoOn(false);
                am.setSpeakerphoneOn("speaker".equals(want));
            }
        } catch (RuntimeException e) {
            AppLog.add("Call: couldn't ask for the phone's " + want + ": " + e.getMessage());
        }
    }

    private static void report(Context c, String want) {
        if (!CallWatcher.active() || Build.VERSION.SDK_INT < 31) return;
        AudioDeviceInfo d = c.getSystemService(AudioManager.class).getCommunicationDevice();
        int t = d == null ? -1 : d.getType();
        boolean onPhone = t == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE || t == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER;
        boolean asAsked = t == ("earpiece".equals(want) ? AudioDeviceInfo.TYPE_BUILTIN_EARPIECE : AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
        AppLog.add(asAsked ? "Call: on the phone's " + want + ", as asked"
                : onPhone ? "Call: on the phone, but Android didn't switch to its " + want
                : "Call: Android reports it on another device (type " + t + "). To keep calls on the phone, turn off Calls for the stereo in Bluetooth settings.");
    }
}
