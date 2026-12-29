package app.sphbuttons;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.Intent;

import java.util.List;

/**
 * The phone's two ordinary Bluetooth links to the stereo, as Android sees them: music (A2DP) and
 * calls (hands-free). Either one is enough for this app: the stereo is there, so the app keeps
 * trying to get its own connection until it has it. Shown at the top of the app, each with a way to
 * connect it when it's missing.
 */
public final class BtLinks {
    /** {@link BluetoothProfile} STATE_* for the stereo, or -1 while unknown. */
    public static volatile int music = -1, calls = -1;
    /** The stereo's address as last seen on either link. */
    static volatile String address = "";

    private static volatile BluetoothA2dp a2dp;
    private static volatile BluetoothHeadset headset;
    private static Runnable onChange;

    private BtLinks() {}

    public static boolean musicUp() {
        return music == BluetoothProfile.STATE_CONNECTED;
    }

    public static boolean callsUp() {
        return calls == BluetoothProfile.STATE_CONNECTED;
    }

    /** The phone is connected to the stereo for music, for calls, or both. */
    public static boolean anyUp() {
        return musicUp() || callsUp();
    }

    /** Asks Android for both links' current state; {@code changed} runs (main thread) whenever they change. */
    static void start(Context c, Runnable changed) {
        if (changed != null) onChange = changed;
        if (a2dp != null && headset != null) { // already open (the app's screen opened it first)
            refresh(c);
            return;
        }
        BluetoothAdapter a = adapter(c);
        if (a == null) return;
        BluetoothProfile.ServiceListener l = new BluetoothProfile.ServiceListener() {
            @Override
            public void onServiceConnected(int profile, BluetoothProfile proxy) {
                if (profile == BluetoothProfile.A2DP) a2dp = (BluetoothA2dp) proxy;
                if (profile == BluetoothProfile.HEADSET) headset = (BluetoothHeadset) proxy;
                refresh(c);
            }

            @Override
            public void onServiceDisconnected(int profile) {
                if (profile == BluetoothProfile.A2DP) a2dp = null;
                if (profile == BluetoothProfile.HEADSET) headset = null;
            }
        };
        try {
            a.getProfileProxy(c.getApplicationContext(), l, BluetoothProfile.A2DP);
            a.getProfileProxy(c.getApplicationContext(), l, BluetoothProfile.HEADSET);
        } catch (RuntimeException e) {
            AppLog.add("Can't read the Bluetooth links: " + e.getMessage());
        }
    }

    static void stop(Context c) {
        BluetoothAdapter a = adapter(c);
        try {
            if (a != null && a2dp != null) a.closeProfileProxy(BluetoothProfile.A2DP, a2dp);
            if (a != null && headset != null) a.closeProfileProxy(BluetoothProfile.HEADSET, headset);
        } catch (RuntimeException ignored) {
        }
        a2dp = null;
        headset = null;
        onChange = null;
    }

    /** Reads both links from Android again. */
    @SuppressLint("MissingPermission")
    static void refresh(Context c) {
        int m = stateOf(c, a2dp), h = stateOf(c, headset);
        boolean changed = m != music || h != calls;
        music = m;
        calls = h;
        if (changed) {
            AppLog.add("Bluetooth links to the stereo: music " + word(m) + ", calls " + word(h));
            Runnable r = onChange;
            if (r != null) r.run();
        }
        AppLog.notifyWatchers();
    }

    @SuppressLint("MissingPermission")
    private static int stateOf(Context c, BluetoothProfile p) {
        if (p == null) return -1;
        try {
            List<BluetoothDevice> up = p.getConnectedDevices();
            for (BluetoothDevice d : up) {
                if (CrpService.looksLikeStereo(c, d)) {
                    address = d.getAddress();
                    return BluetoothProfile.STATE_CONNECTED;
                }
            }
            BluetoothDevice d = stereo(c);
            return d == null ? BluetoothProfile.STATE_DISCONNECTED : p.getConnectionState(d);
        } catch (RuntimeException e) { // SecurityException without "Nearby devices"
            return -1;
        }
    }

    /** A2DP or hands-free CONNECTION_STATE_CHANGED: true if it was the stereo. */
    static boolean onBroadcast(Context c, Intent i) {
        BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
        if (!CrpService.looksLikeStereo(c, d)) return false;
        address = d.getAddress();
        int st = i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
        boolean isMusic = BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(i.getAction());
        int before = isMusic ? music : calls;
        if (isMusic) music = st;
        else calls = st;
        if (before != st && (st == BluetoothProfile.STATE_CONNECTED || st == BluetoothProfile.STATE_DISCONNECTED)) {
            AppLog.add("Stereo " + (isMusic ? "music" : "calls") + " link: " + word(st));
        }
        Runnable r = onChange;
        if (r != null) r.run();
        AppLog.notifyWatchers();
        return true;
    }

    /** The stereo's ACL link went down: neither profile can be up. */
    static void allDown() {
        if (music != -1) music = BluetoothProfile.STATE_DISCONNECTED;
        if (calls != -1) calls = BluetoothProfile.STATE_DISCONNECTED;
        AppLog.notifyWatchers();
    }

    /**
     * Tries to connect one link from the phone's side, with Android's own (hidden) connect call. Works
     * on some phones and Android versions; newer ones keep it for system apps, and then this returns false.
     */
    @SuppressLint("MissingPermission")
    static boolean connectFromPhone(Context c, boolean isMusic) {
        BluetoothProfile p = isMusic ? a2dp : headset;
        BluetoothDevice d = stereo(c);
        if (p == null || d == null) return false;
        try {
            Object r = p.getClass().getMethod("connect", BluetoothDevice.class).invoke(p, d);
            boolean ok = Boolean.TRUE.equals(r);
            AppLog.add("Asked Android to connect the stereo's " + (isMusic ? "music" : "calls") + " link: " + (ok ? "started" : "refused"));
            return ok;
        } catch (Throwable e) { // hidden API refused, or a permission only system apps have
            Throwable t = e.getCause() != null ? e.getCause() : e;
            AppLog.add("Android won't let the app connect the " + (isMusic ? "music" : "calls") + " link itself (" + t.getClass().getSimpleName() + ")");
            return false;
        }
    }

    /** The stereo as a Bluetooth device: the saved address, else the last one seen on a link. */
    static BluetoothDevice stereo(Context c) {
        String a = CrpService.stereoAddress(c);
        if (a.isEmpty()) a = address;
        BluetoothAdapter ad = adapter(c);
        if (a.isEmpty() || ad == null || !BluetoothAdapter.checkBluetoothAddress(a.toUpperCase())) return null;
        return ad.getRemoteDevice(a.toUpperCase());
    }

    private static BluetoothAdapter adapter(Context c) {
        BluetoothManager bm = c.getSystemService(BluetoothManager.class);
        return bm == null ? null : bm.getAdapter();
    }

    static String word(int st) {
        switch (st) {
            case BluetoothProfile.STATE_CONNECTED: return "connected";
            case BluetoothProfile.STATE_CONNECTING: return "connecting";
            case BluetoothProfile.STATE_DISCONNECTING: return "disconnecting";
            case BluetoothProfile.STATE_DISCONNECTED: return "not connected";
            default: return "unknown";
        }
    }

    /** For tests. */
    static void reset() {
        music = -1;
        calls = -1;
        address = "";
        a2dp = null;
        headset = null;
        onChange = null;
    }
}
