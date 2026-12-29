package app.sphbuttons;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;

import app.sphbuttons.crp.AudioState;
import app.sphbuttons.crp.CrpSession;

/**
 * The settings profile: the stereo's volume and sound settings, and the phone's call and music volume,
 * saved as they change and pushed back after each reconnect, so turning the car off resets nothing.
 *
 * Each session restores first and only then starts saving, so a stereo that comes back with factory
 * values can't overwrite the profile before it is restored. Radio presets aren't included: the
 * protocol can press preset keys but can't store a station in one.
 */
final class Profile {
    private Profile() {}

    static final String KEY_ON = "profile_on", KEY_VOLUME = "profile_volume", KEY_SOUND = "profile_sound",
            KEY_PHONE = "profile_phone_volume";
    private static final String P = "prof_";
    private static final int UNSET = Integer.MIN_VALUE;

    /** The session whose volume / sound has been restored (saving is allowed for that session only). */
    private static volatile CrpSession volumeDone, soundDone;
    private static BroadcastReceiver volumeWatcher;

    private static SharedPreferences prefs(Context c) {
        return Actions.prefs(c);
    }

    private static boolean on(Context c, String key) {
        return prefs(c).getBoolean(KEY_ON, true) && prefs(c).getBoolean(key, true);
    }

    static boolean hasSaved(Context c) {
        for (String k : prefs(c).getAll().keySet()) if (k.startsWith(P)) return true;
        return false;
    }

    static void forget(Context c) {
        SharedPreferences.Editor e = prefs(c).edit();
        for (String k : prefs(c).getAll().keySet()) if (k.startsWith(P)) e.remove(k);
        e.apply();
        AppLog.add("Settings profile forgotten");
    }

    /** One line for Settings: what is saved. */
    static String summary(Context c) {
        SharedPreferences p = prefs(c);
        StringBuilder b = new StringBuilder();
        int v = p.getInt(P + "volume", UNSET);
        if (v != UNSET) b.append("Volume ").append(v).append(", ");
        int eq = p.getInt(P + "eq", UNSET);
        if (eq != UNSET) b.append("EQ ").append(AudioState.eqName(eq)).append(", ");
        if (p.contains(P + "fader")) b.append("fader/balance, ");
        if (p.contains(P + "sub") || p.contains(P + "bass") || p.contains(P + "loud") || p.contains(P + "sr")) b.append("bass/loudness, ");
        if (p.contains(P + "call_vol") || p.contains(P + "music_vol")) b.append("phone volumes, ");
        return b.length() == 0 ? "Nothing saved yet" : "Saved: " + b.substring(0, b.length() - 2);
    }

    // ------------------------------------------------------------------ session lifecycle

    /** The session started: restore the volume, then watch the phone's volumes. Runs on the sender thread. */
    static void restoreVolume(Context c, CrpSession s) throws Exception {
        if (on(c, KEY_VOLUME) && s.atLeastVersion(4, 1)) {
            int saved = prefs(c).getInt(P + "volume", UNSET);
            int max = s.maxVolume();
            if (saved != UNSET && s.volume() >= 0 && saved != s.volume()) {
                int v = max > 0 ? Math.min(saved, max) : saved;
                s.setVolume(v);
                AppLog.add("Profile: volume restored to " + v);
            }
        }
        volumeDone = s;
    }

    /**
     * After the sound settings were requested: push the saved ones the stereo has open now, then start
     * saving. Does nothing until the stereo opens its sound settings to the phone. Runs on the sender thread.
     */
    static void restoreSound(Context c, CrpSession s) throws Exception {
        if (soundDone == s) return;
        AudioState a = s.audio;
        if (!a.usable() && !a.hasEq) return;
        Thread.sleep(800); // the replies to the requests arrive like notifications
        if (on(c, KEY_SOUND)) {
            SharedPreferences p = prefs(c);
            StringBuilder done = new StringBuilder();
            if (a.eqOpen()) {
                for (int custom : new int[]{AudioState.EQ_CUSTOM1, AudioState.EQ_CUSTOM2}) {
                    int[] bands = bands(p.getString(P + "bands_" + custom, null));
                    boolean current = a.eqType == custom && a.eqBands != null;
                    if (bands != null && !(current && java.util.Arrays.equals(bands, a.eqBands))) {
                        s.setCustomEqualizer(custom, bands);
                        done.append(AudioState.eqName(custom)).append(" bands, ");
                        Thread.sleep(150);
                    }
                }
                int eq = p.getInt(P + "eq", UNSET);
                if (eq != UNSET && eq != a.eqType) {
                    s.setEqualizer(eq);
                    done.append("EQ ").append(AudioState.eqName(eq)).append(", ");
                    Thread.sleep(150);
                }
            }
            if (a.faderOpen() || a.balanceOpen()) {
                int f = p.getInt(P + "fader", UNSET), b = p.getInt(P + "balance", UNSET);
                if (f != UNSET && b != UNSET && (f != a.fader || b != a.balance)) {
                    s.setFaderBalance(f, b);
                    done.append("fader/balance, ");
                    Thread.sleep(150);
                }
            }
            int sub = p.getInt(P + "sub", UNSET);
            if (a.subwooferOpen() && sub != UNSET && sub != a.subwoofer) {
                s.setSubwoofer(sub == 1);
                done.append("subwoofer, ");
                Thread.sleep(150);
            }
            int bass = p.getInt(P + "bass", UNSET);
            if (a.bassBoostOpen() && bass != UNSET && bass != a.bassBoost) {
                s.setBassBoost(bass);
                done.append("bass boost, ");
                Thread.sleep(150);
            }
            int loud = p.getInt(P + "loud", UNSET);
            if (a.loudnessOpen() && loud != UNSET && loud != a.loudness) {
                s.setLoudness(loud);
                done.append("loudness, ");
                Thread.sleep(150);
            }
            int sr = p.getInt(P + "sr", UNSET);
            if (a.soundRetrieverOpen() && sr != UNSET && sr != a.soundRetriever) {
                s.setSoundRetriever(sr);
                done.append("sound retriever, ");
            }
            if (done.length() > 0) AppLog.add("Profile: restored " + done.substring(0, done.length() - 2));
        }
        soundDone = s;
        save(c, s); // anything the stereo has that the profile didn't
    }

    /** The stereo reported a change: save it, once this session's restore is done. Any thread. */
    static void save(Context c, CrpSession s) {
        if (s == null || !prefs(c).getBoolean(KEY_ON, true)) return;
        SharedPreferences.Editor e = prefs(c).edit();
        boolean any = false;
        if (volumeDone == s && s.volume() >= 0) {
            e.putInt(P + "volume", s.volume());
            any = true;
        }
        if (soundDone == s) {
            AudioState a = s.audio;
            if (a.eqType >= 0) {
                e.putInt(P + "eq", a.eqType);
                int[] bands = a.eqBands;
                if (AudioState.isCustom(a.eqType) && bands != null && bands.length == 13) {
                    e.putString(P + "bands_" + a.eqType, join(bands));
                }
            }
            if (a.fader != Integer.MIN_VALUE && a.balance != Integer.MIN_VALUE) {
                e.putInt(P + "fader", a.fader);
                e.putInt(P + "balance", a.balance);
            }
            if (a.subwoofer >= 0) e.putInt(P + "sub", a.subwoofer);
            if (a.bassBoost >= 0) e.putInt(P + "bass", a.bassBoost);
            if (a.loudness >= 0) e.putInt(P + "loud", a.loudness);
            if (a.soundRetriever >= 0) e.putInt(P + "sr", a.soundRetriever);
            any = true;
        }
        if (any) e.apply();
    }

    /** The session ended: the next one restores again before saving. */
    static void sessionEnded(Context c) {
        volumeDone = null;
        soundDone = null;
        stopWatchingVolume(c);
    }

    // ------------------------------------------------------------------ the phone's own volumes

    /** Starts saving the phone's call and music volume while they play through the stereo, and restores music. */
    static void startWatchingVolume(Context c) {
        Context app = c.getApplicationContext();
        AudioManager am = app.getSystemService(AudioManager.class);
        if (am == null) return;
        if (on(app, KEY_PHONE) && a2dpActive(am)) {
            int saved = prefs(app).getInt(P + "music_vol", UNSET);
            if (saved != UNSET) setStream(am, AudioManager.STREAM_MUSIC, saved, "music");
        }
        synchronized (Profile.class) {
            if (volumeWatcher != null) return;
            volumeWatcher = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent i) {
                    if (!on(app, KEY_PHONE) || !Hub.connected()) return;
                    int stream = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
                    int value = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
                    if (value < 0) return;
                    if ((stream == AudioManager.STREAM_VOICE_CALL || stream == 6 /* bluetooth SCO */) && callActive(am)) {
                        prefs(app).edit().putInt(P + "call_vol", value).apply();
                    } else if (stream == AudioManager.STREAM_MUSIC && a2dpActive(am)) {
                        prefs(app).edit().putInt(P + "music_vol", value).apply();
                    }
                }
            };
            IntentFilter f = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(volumeWatcher, f, Context.RECEIVER_EXPORTED);
            else app.registerReceiver(volumeWatcher, f);
        }
    }

    private static void stopWatchingVolume(Context c) {
        synchronized (Profile.class) {
            if (volumeWatcher == null) return;
            try {
                c.getApplicationContext().unregisterReceiver(volumeWatcher);
            } catch (IllegalArgumentException ignored) {
            }
            volumeWatcher = null;
        }
    }

    /** A call's audio opened on the stereo: set the saved call volume. */
    static void callAudioOpened(Context c) {
        if (!on(c, KEY_PHONE) || !Hub.connected()) return;
        int saved = prefs(c).getInt(P + "call_vol", UNSET);
        if (saved == UNSET) return;
        AudioManager am = c.getSystemService(AudioManager.class);
        if (am != null) setStream(am, AudioManager.STREAM_VOICE_CALL, saved, "call");
    }

    private static void setStream(AudioManager am, int stream, int value, String what) {
        try {
            int v = Math.max(am.getStreamMinVolume(stream), Math.min(value, am.getStreamMaxVolume(stream)));
            if (am.getStreamVolume(stream) == v) return;
            am.setStreamVolume(stream, v, 0);
            AppLog.add("Profile: phone " + what + " volume restored to " + v);
        } catch (SecurityException e) {
            AppLog.add("Profile: couldn't set the phone's " + what + " volume (Do Not Disturb?)");
        }
    }

    private static boolean a2dpActive(AudioManager am) {
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) return true;
        }
        return false;
    }

    private static boolean callActive(AudioManager am) {
        int m = am.getMode();
        return m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_IN_COMMUNICATION;
    }

    // ------------------------------------------------------------------ helpers

    static String join(int[] v) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < v.length; i++) b.append(i == 0 ? "" : ",").append(v[i]);
        return b.toString();
    }

    static int[] bands(String s) {
        if (s == null || s.isEmpty()) return null;
        String[] parts = s.split(",");
        if (parts.length != 13) return null;
        int[] v = new int[13];
        try {
            for (int i = 0; i < 13; i++) v[i] = Integer.parseInt(parts[i].trim());
        } catch (NumberFormatException e) {
            return null;
        }
        return v;
    }
}
