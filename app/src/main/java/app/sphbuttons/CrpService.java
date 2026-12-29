package app.sphbuttons;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.io.IOException;
import java.util.UUID;

import app.sphbuttons.crp.CrpSession;

/**
 * Waits for the stereo to connect (the phone is the server, as with Smart Sync),
 * runs the protocol session, and turns button events into actions.
 * Meant to run all the time: listening costs almost no battery.
 */
public class CrpService extends Service {
    /** The service the stereo looks for on the phone. */
    static final UUID PHONE_SERVICE_UUID = UUID.fromString("87301616-C0F8-48BB-AA38-5D79FAF3DE92");
    static final String SERVICE_NAME = "CarRemoteProtocol";
    /** A service on the stereo that Smart Sync connects to during setup, to ask the stereo to connect back. */
    static final UUID STEREO_NUDGE_UUID = UUID.fromString("88b78d2a-13ec-4dbc-bab8-15d3c46533db");

    static final String ACTION_NUDGE = "app.sphbuttons.NUDGE";
    static final String ACTION_STEREO_SEEN = "app.sphbuttons.STEREO_SEEN";
    /** From the app's screen: try to connect to the stereo again right now. */
    static final String ACTION_RETRY = "app.sphbuttons.RETRY";
    static final String EXTRA_ADDRESS = "address";
    /**
     * Minimum importance: no sound, no status bar icon, folded at the bottom of the notification shade.
     * (A channel's importance can't be lowered once created, hence a new id; "status" was the old one.)
     */
    static final String CHANNEL = "listener";
    private String lastNotified = "";

    public static volatile boolean running;
    /** "Test stereo over Wi-Fi": on only until the service stops; never saved. */
    static volatile boolean testServerOn;
    static final int TEST_PORT = 12399; // the port Smart Sync uses for the same purpose
    static final String ACTION_TEST_SERVER = "app.sphbuttons.TEST_SERVER";
    static final String EXTRA_ON = "on";
    /** The listening socket, for tests. */
    static volatile BluetoothServerSocket listening;
    /** Settings for new sessions (tests shorten the timings). */
    static volatile CrpSession.Config sessionConfig = new CrpSession.Config();

    private final Handler main = new Handler(Looper.getMainLooper());
    private Thread acceptThread;
    private volatile boolean stopping;
    private final Object bluetoothOn = new Object();
    private volatile boolean nudging;
    private volatile BluetoothServerSocket server;
    private volatile BluetoothSocket socket;
    private volatile CrpSession session;
    private Thread testThread;
    private volatile java.net.ServerSocket testServer;

    /**
     * True (the default): the service runs only while the phone is with the stereo. It's started when
     * the phone's Bluetooth connects to the stereo and stops when it disconnects, so nothing runs (and
     * no notification shows) between drives. False: it listens all the time.
     */
    static boolean onDemand(Context c) {
        return !"always".equals(Actions.prefs(c).getString("listen_mode", "connected"));
    }

    /** The phone's Bluetooth is connected to the stereo (as far as this service has seen). */
    private volatile boolean stereoLinkUp;
    private volatile int lastSource = -2;

    public static void start(Context c) {
        c.startForegroundService(new Intent(c, CrpService.class));
    }

    public static void stop(Context c) {
        c.stopService(new Intent(c, CrpService.class));
    }

    /** The stereo's Bluetooth address, once known. */
    static String stereoAddress(Context c) {
        return Actions.prefs(c).getString("stereo_address", "");
    }

    static boolean looksLikeStereo(Context c, BluetoothDevice d) {
        if (d == null) return false;
        String saved = stereoAddress(c);
        if (!saved.isEmpty()) return saved.equalsIgnoreCase(d.getAddress());
        try {
            String name = d.getName();
            return name != null && name.toUpperCase().contains("SPH");
        } catch (SecurityException e) {
            return false;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        AppLog.init(this);
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Waiting for the stereo", NotificationManager.IMPORTANCE_MIN);
        ch.setDescription("Android requires this while the app listens for the stereo. Turn it off if you like: the app keeps working.");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        nm.deleteNotificationChannel("status");
        IntentFilter f = new IntentFilter();
        f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        f.addAction(BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED);
        f.addAction(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED);
        f.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        f.addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(events, f, Context.RECEIVER_EXPORTED); // system broadcasts
        } else {
            registerReceiver(events, f);
        }
        // the stereo may already be connected for music or calls (the app started after it, or missed the event)
        BtLinks.start(this, () -> main.post(this::linksChanged));
    }

    /**
     * Music or calls connected or disconnected. Either one means the stereo is there: keep trying to get
     * the app's own connection until it comes, whichever of the two the phone has.
     */
    private void linksChanged() {
        if (!running) return;
        if (BtLinks.anyUp()) {
            if (!stereoLinkUp) AppLog.add("Stereo connected for " + (BtLinks.musicUp() && BtLinks.callsUp() ? "music and calls" : BtLinks.musicUp() ? "music only" : "calls only") + ": connecting the app");
            stereoLinkUp = true;
            main.removeCallbacks(idleCheck);
            String a = BtLinks.address.isEmpty() ? stereoAddress(this) : BtLinks.address;
            if (session == null && !retrying()) scheduleAutoNudge(a);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (Build.VERSION.SDK_INT >= 31
                && checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            // Without "Nearby devices" Android won't let this service run; the app asks when opened.
            AppLog.add("Can't start: 'Nearby devices' permission is off");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, notification("Waiting for the stereo"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } else {
            startForeground(1, notification("Waiting for the stereo"));
        }
        running = true;
        if (acceptThread == null) {
            stopping = false;
            acceptThread = new Thread(this::acceptLoop, "crp-accept");
            acceptThread.start();
        }
        String action = intent == null ? null : intent.getAction();
        if (onDemand(this)) {
            // started by hand or at boot without the stereo nearby: don't stay for nothing
            main.removeCallbacks(idleCheck);
            main.postDelayed(idleCheck, IDLE_STOP_MS);
        }
        if (ACTION_NUDGE.equals(action)) {
            String addr = intent.getStringExtra(EXTRA_ADDRESS);
            if (addr != null) Actions.prefs(this).edit().putString("stereo_address", addr).apply();
            nudgeAsync(addr);
        } else if (ACTION_RETRY.equals(action)) {
            retryNow();
        } else if (ACTION_STEREO_SEEN.equals(action)) {
            stereoLinkUp = true;
            AppLog.add("Phone's Bluetooth connected to the stereo: listening");
            scheduleAutoNudge(intent.getStringExtra(EXTRA_ADDRESS));
        } else if (ACTION_TEST_SERVER.equals(action)) {
            testServerOn = intent.getBooleanExtra(EXTRA_ON, false);
            if (testServerOn) startTestServer();
            else stopTestServer();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopping = true;
        running = false;
        try {
            unregisterReceiver(events);
        } catch (IllegalArgumentException ignored) {
        }
        main.removeCallbacksAndMessages(null);
        BtLinks.stop(this);
        closeQuietly();
        if (acceptThread != null) acceptThread.interrupt();
        acceptThread = null;
        testServerOn = false;
        stopTestServer();
        Hub.session = null;
        AppLog.state = "Not running";
        AppLog.notifyWatchers();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ------------------------------------------------------------------ Bluetooth events

    private final BroadcastReceiver events = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            if (a == null) return;
            BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            switch (a) {
                case BluetoothDevice.ACTION_ACL_CONNECTED:
                    if (looksLikeStereo(c, d)) {
                        stereoLinkUp = true;
                        AppLog.add("Phone's Bluetooth connected to the stereo");
                        scheduleAutoNudge(d.getAddress());
                    }
                    break;
                case BluetoothDevice.ACTION_ACL_DISCONNECTED:
                    if (looksLikeStereo(c, d)) {
                        stereoLinkUp = false;
                        cancelRetry();
                        BtLinks.allDown();
                        AppLog.add("Phone's Bluetooth disconnected from the stereo");
                        stereoGone("stereo's Bluetooth disconnected");
                    }
                    break;
                case BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED:
                case BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED:
                    BtLinks.onBroadcast(c, i); // linksChanged follows
                    break;
                case BluetoothAdapter.ACTION_STATE_CHANGED: {
                    int st = i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
                    if (st == BluetoothAdapter.STATE_TURNING_OFF || st == BluetoothAdapter.STATE_OFF) stereoGone("Bluetooth turned off");
                    if (st == BluetoothAdapter.STATE_ON) {
                        synchronized (bluetoothOn) {
                            bluetoothOn.notifyAll();
                        }
                    }
                    break;
                }
                case BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED: {
                    int st = i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                    String what = st == BluetoothHeadset.STATE_AUDIO_CONNECTED ? "OPEN (stereo mic and speakers in use)"
                            : st == BluetoothHeadset.STATE_AUDIO_DISCONNECTED ? "closed (phone mic in use)" : "connecting";
                    AppLog.add("Bluetooth voice link: " + what);
                    if (st == BluetoothHeadset.STATE_AUDIO_CONNECTED) main.postDelayed(() -> Profile.callAudioOpened(c), 700);
                    break;
                }
                case AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED: {
                    int st = i.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1);
                    if (st == AudioManager.SCO_AUDIO_STATE_CONNECTED) AppLog.add("This app's voice link: open");
                    break;
                }
            }
        }
    };

    /**
     * The phone lost its Bluetooth link to the stereo (the car was switched off, or Bluetooth was
     * turned off): end the session and close the app's screens at once, unless the user prefers
     * the old minute's grace. A Wi-Fi test session is left alone. Listening carries on, so the
     * app comes back by itself when the stereo connects again.
     */
    void stereoGone(String why) {
        if (!Actions.prefs(this).getBoolean("quit_on_disconnect", true)) return;
        if (socket != null) { // a Bluetooth session (a Wi-Fi test session is left running)
            CrpSession cs = session;
            if (cs != null) cs.close();
            BluetoothSocket s = socket;
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        CarMode.quit(this, why);
        stopIfOnDemand();
    }

    /** How long a service started without the stereo nearby waits for it before stopping (on demand). */
    static final long IDLE_STOP_MS = 3 * 60_000;

    private final Runnable idleCheck = () -> {
        if (session == null && !stereoLinkUp && !BtLinks.anyUp() && !testServerOn && onDemand(this)) {
            AppLog.add("The stereo isn't connected: stopping until the phone's Bluetooth connects to it");
            stopSelf();
        }
    };

    /** On demand: once the stereo is gone, stop entirely (the notification goes with it). */
    void stopIfOnDemand() {
        if (!onDemand(this) || testServerOn) return;
        main.postDelayed(() -> {
            if (session == null && !testServerOn && !BtLinks.anyUp()) {
                AppLog.add("Stopped until the phone's Bluetooth connects to the stereo again");
                stopSelf();
            }
        }, 1000);
    }

    private volatile int phoneLinkTries;

    /**
     * Applies "Phone calls" from settings to the stereo: on the phone = the stereo lets go of its call
     * link (music and this app stay connected); on the stereo = reconnect it if this app took it off.
     */
    static void applyCallAudio(Context c) {
        android.content.SharedPreferences p = Actions.prefs(c);
        boolean onPhone = !"stereo".equals(CallScreen.callAudio(c));
        if (!onPhone && !p.getBoolean("phone_link_off", false)) return;
        Hub.send("Phone link", s -> {
            if (s.setPhoneLink(!onPhone)) p.edit().putBoolean("phone_link_off", onPhone).apply();
        });
    }

    /**
     * "Connect" next to a missing link at the top of the app. With the app connected, the stereo is
     * asked to connect it (as Smart Sync's Bluetooth screen does); otherwise Android is asked, where it
     * allows apps to. Returns what happened in plain words, or null if neither could: the caller then
     * opens Bluetooth settings.
     */
    static String connectLink(Context c, boolean music) {
        android.content.SharedPreferences p = Actions.prefs(c);
        String note = "";
        if (!music && !"stereo".equals(CallScreen.callAudio(c))) {
            p.edit().putString("call_audio", "stereo").apply(); // asking for calls on the stereo overrides "on the phone"
            note = " (Phone calls set to: on the stereo)";
        }
        if (Hub.connected()) {
            if (music) Hub.send("Music link", CrpSession::connectMusicLink);
            else Hub.send("Phone link", s -> {
                if (s.setPhoneLink(true)) p.edit().putBoolean("phone_link_off", false).apply();
            });
            return "Asking the stereo to connect " + (music ? "music" : "calls") + note;
        }
        if (BtLinks.connectFromPhone(c, music)) return "Connecting the stereo for " + (music ? "music" : "calls") + note;
        return null;
    }

    // ------------------------------------------------------------------ stereo buttons

    /** How long after a short press a second one counts as a double press. */
    static final long DOUBLE_PRESS_MS = 400;
    private final java.util.Map<String, Runnable> waitingForSecond = new java.util.HashMap<>();

    /**
     * A button event, on the main thread. Holding is timed by the stereo itself (it sends one "held"
     * event), so the app can't shorten it; a double press is the faster alternative. Only buttons with a
     * double-press action wait briefly for a second press; the others act at once.
     */
    /** Remembers which buttons this stereo has (it sends their codes); settings list those first. */
    static void noteButton(Context c, String name) {
        String base = baseButton(name);
        java.util.Set<String> seen = new java.util.HashSet<>(Actions.prefs(c).getStringSet("seen_buttons", java.util.Collections.emptySet()));
        if (seen.add(base)) Actions.prefs(c).edit().putStringSet("seen_buttons", seen).apply();
    }

    static String baseButton(String name) {
        if ("AV".equals(name)) return "APP";
        return name.replace("_LONG", "").replace("_DOUBLE", "");
    }

    void pressed(String name) {
        noteButton(this, name);
        String dbl = Actions.doubleOf(name);
        if (dbl != null && !"none".equals(Actions.actionFor(this, dbl))) {
            Runnable first = waitingForSecond.remove(name);
            if (first != null) {
                main.removeCallbacks(first);
                act(dbl);
                return;
            }
            Runnable single = () -> {
                waitingForSecond.remove(name);
                act(name);
            };
            waitingForSecond.put(name, single);
            main.postDelayed(single, DOUBLE_PRESS_MS);
            return;
        }
        act(name);
    }

    private void act(String name) {
        // While calls go through the stereo it handles its own buttons in a call. With calls on the phone it
        // doesn't know about them, so the Phone button does here what Pioneer's manual says it does there.
        String result = CallWatcher.active() ? CallWatcher.phoneButton(this, name) : null;
        if (result == null) result = Actions.run(this, name);
        AppLog.lastButton = name;
        AppLog.lastAction = result;
        AppLog.add("BUTTON " + name + " -> " + result);
        if (Actions.failed(result)) {
            android.widget.Toast.makeText(this, MainActivity.buttonName(name) + ": " + result, android.widget.Toast.LENGTH_LONG).show();
        }
    }

    /**
     * Retrying while the phone is connected to the stereo (for music, calls or both) but the stereo
     * hasn't opened the app's own connection: nudge it after a few seconds, then again and again, more
     * slowly, for as long as the phone stays connected to it. Every third try also reopens the app's
     * listening socket, in case the stereo can't reach the old one.
     */
    static long retryDelay(int tries) {
        return tries <= 0 ? 6_000 : tries == 1 ? 10_000 : tries <= 3 ? 20_000 : tries <= 9 ? 30_000 : 60_000;
    }

    private int tries;
    private volatile boolean retryScheduled;

    private void postRetry(long delay) {
        main.removeCallbacks(retry);
        retryScheduled = true;
        main.postDelayed(retry, delay);
    }

    private void cancelRetry() {
        main.removeCallbacks(retry);
        retryScheduled = false;
    }
    private volatile String retryAddress;

    private final Runnable retry = new Runnable() {
        @Override
        public void run() {
            retryScheduled = false;
            String addr = retryAddress;
            if (!running || stopping || session != null || addr == null) return;
            if (!stereoLinkUp && !BtLinks.anyUp()) return;
            tries++;
            if (tries % 3 == 0 && !nudging) {
                AppLog.add("Stereo still hasn't connected (try " + tries + "): reopening the app's listening socket, then nudging");
                reopenListening();
                main.postDelayed(() -> {
                    if (session == null) nudgeAsync(addr);
                }, 3000);
            } else {
                AppLog.add("Stereo hasn't connected yet (try " + tries + "): nudging it");
                nudgeAsync(addr);
            }
            postRetry(retryDelay(tries));
        }
    };

    private boolean retrying() {
        return retryScheduled;
    }

    /** When the phone connects to the stereo, give the stereo a few seconds, then keep nudging it until it connects. */
    private void scheduleAutoNudge(String address) {
        if (address == null || address.isEmpty() || !Actions.prefs(this).getBoolean("auto_nudge", true)) return;
        retryAddress = address;
        tries = 0;
        if (session == null) postRetry(retryDelay(0));
        else cancelRetry();
    }

    /** "Connect now" in the app: reopen listening and nudge at once, then keep trying as above. */
    private void retryNow() {
        if (session != null) {
            AppLog.add("Already connected to the stereo");
            return;
        }
        String addr = BtLinks.address.isEmpty() ? stereoAddress(this) : BtLinks.address;
        if (addr.isEmpty()) {
            AppLog.add("Connect now: the stereo isn't known yet; pick it with Connect to stereo");
            return;
        }
        AppLog.add("Connect now: reopening the app's listening socket and nudging the stereo");
        reopenListening();
        main.postDelayed(() -> {
            if (session == null) nudgeAsync(addr);
        }, 2500);
        retryAddress = addr;
        tries = 0;
        postRetry(retryDelay(1));
    }

    /** Closes the listening socket; the accept loop opens a fresh one (and a fresh service record) within seconds. */
    private void reopenListening() {
        if (session != null) return;
        reopening = true;
        closeServer();
    }

    private volatile boolean reopening;

    // ------------------------------------------------------------------ connection

    private BluetoothAdapter adapter() {
        BluetoothManager bm = getSystemService(BluetoothManager.class);
        return bm == null ? null : bm.getAdapter();
    }

    @SuppressLint("MissingPermission") // checked in MainActivity before starting
    private void acceptLoop() {
        while (!stopping) {
            try {
                BluetoothAdapter a = adapter();
                if (a == null || !a.isEnabled()) {
                    closeServer();
                    setState("Bluetooth is off");
                    // no polling: sleep until Android says Bluetooth is on (or a minute, as a safety net)
                    synchronized (bluetoothOn) {
                        bluetoothOn.wait(60_000);
                    }
                    continue;
                }
                if (server == null) {
                    server = a.listenUsingRfcommWithServiceRecord(SERVICE_NAME, PHONE_SERVICE_UUID);
                    listening = server;
                }
                reopening = false;
                setState(BtLinks.anyUp() ? "Phone connected to the stereo: waiting for it to connect the app" : "Waiting for the stereo to connect");
                BluetoothSocket s = server.accept();
                CrpSession testing = session;
                if (testing != null) {
                    AppLog.add("Real stereo connected: ending the test session");
                    testing.close();
                    for (int i = 0; i < 50 && session != null; i++) Thread.sleep(20);
                }
                socket = s;
                BluetoothDevice dev = s.getRemoteDevice();
                Actions.prefs(this).edit().putString("stereo_address", dev.getAddress()).apply();
                AppLog.info.setLength(0);
                AppLog.add("Stereo connected: " + dev.getName() + " " + dev.getAddress());
                runSession(s);
            } catch (InterruptedException e) {
                return;
            } catch (IOException | SecurityException e) {
                if (stopping) return;
                if (reopening) AppLog.add("Listening again");
                else AppLog.add("Listening failed: " + e.getMessage());
                closeServer();
                try {
                    Thread.sleep(reopening ? 300 : 2000);
                } catch (InterruptedException ie) {
                    return;
                }
            }
        }
    }

    private void runSession(BluetoothSocket s) throws InterruptedException {
        try {
            runSession(s.getInputStream(), s.getOutputStream(), s);
        } catch (IOException e) {
            AppLog.add("Session could not start: " + e.getMessage());
            try {
                s.close();
            } catch (IOException ignored) {
            }
        } finally {
            socket = null;
        }
    }

    /** One session over any connection: Bluetooth from the stereo, or Wi-Fi from the test simulator. */
    private void runSession(java.io.InputStream in, java.io.OutputStream out, java.io.Closeable conn) throws InterruptedException {
        try {
            CrpSession cs = new CrpSession(in, out, new CrpSession.Listener() {
                @Override
                public void onLog(String line) {
                    AppLog.add(line);
                }

                @Override
                public void onState(String state) {
                    setState(state);
                }

                @Override
                public void onInfo(String key, String value) {
                    if (!"Volume".equals(key)) AppLog.info.append(key).append(": ").append(value).append('\n');
                    AppLog.notifyWatchers();
                }

                @Override
                public void onButton(String name) {
                    if (name.startsWith("KNOB_") && !Actions.prefs(CrpService.this).getBoolean("knob_seen", false)) {
                        // Shared Pioneer protocol: only some models have a knob. Show its settings once one is used.
                        Actions.prefs(CrpService.this).edit().putBoolean("knob_seen", true).apply();
                        AppLog.add("This stereo has a knob: its settings are now shown");
                    }
                    if (name.startsWith("KNOB_") && Actions.prefs(CrpService.this).getBoolean("knob_screen", true)
                            && CarActivity.visibleInstance() != null) {
                        // the knob drives the car screen while it is open
                        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                            CarActivity a = CarActivity.visibleInstance();
                            String r = a == null ? "car screen closed" : a.rotary(name);
                            AppLog.lastButton = name;
                            AppLog.lastAction = r;
                            AppLog.add("BUTTON " + name + " -> " + r);
                        });
                        return;
                    }
                    main.post(() -> pressed(name));
                }

                @Override
                public void onAppStart(String text) {
                    AppLog.add("Stereo asked the phone to start an app: '" + text + "'");
                    onButton("APP_REQUEST");
                }

                @Override
                public void onSourceChanged(int source) {
                    AppLog.notifyWatchers();
                    int before = lastSource;
                    lastSource = source;
                    if (source == CrpSession.SOURCE_APP) {
                        MediaBridge.refresh();
                        // The stereo's source button landed on App (the phone's music, as with Smart Sync):
                        // play the music app. Not when coming back from reading a message aloud.
                        if (before != CrpSession.SOURCE_TTS
                                && Actions.prefs(CrpService.this).getBoolean("app_source_plays", true)) {
                            main.postDelayed(() -> {
                                String r = Actions.perform(CrpService.this, "play");
                                AppLog.add("Stereo switched to App: " + r);
                            }, 300);
                        }
                    }
                }

                @Override
                public void onStereoStateChanged() {
                    Profile.save(CrpService.this, session);
                    AppLog.notifyWatchers();
                }

                @Override
                public void onHandsFreeChanged(CrpSession s, int phones) {
                    // The stereo connected for calls again (it does that by itself): let go again, but don't fight it.
                    if (phones <= 0 || !s.isStarted() || "stereo".equals(CallScreen.callAudio(CrpService.this)) || phoneLinkTries >= 3) return;
                    phoneLinkTries++;
                    main.postDelayed(() -> applyCallAudio(CrpService.this), 2000);
                }

                @Override
                public void onAudioAvailable(CrpSession s) {
                    Hub.send("Sound settings", x -> {
                        x.requestAudioSettings();
                        Profile.restoreSound(CrpService.this, x);
                    });
                    Hub.send("Stereo settings", CrpSession::requestAllSettings);
                }

                @Override
                public void onSessionStarted(CrpSession started) {
                    PhoneListener.wake(CrpService.this);
                    // car mode first, so anything that sees the session connected also sees car mode on
                    CarMode.onStereoConnected(CrpService.this);
                    Hub.session = started;
                    cancelRetry();
                    phoneLinkTries = 0;
                    applyCallAudio(CrpService.this); // first: the settings below take a few seconds
                    if (CallWatcher.active()) CallScreen.onCall(CrpService.this, true); // got in the car on a call
                    Hub.send("Volume restore", x -> Profile.restoreVolume(CrpService.this, x));
                    Hub.send("Sound settings", x -> {
                        x.requestAudioSettings();
                        Profile.restoreSound(CrpService.this, x);
                    });
                    main.post(() -> Profile.startWatchingVolume(CrpService.this));
                    Hub.send("Stereo settings", CrpSession::requestAllSettings);
                    MediaBridge.refresh();
                    if (!MediaBridge.hasAccess(CrpService.this)) {
                        AppLog.add("Tip: allow notification access so music and messages work with the stereo");
                    }
                }
            }, sessionConfig);
            session = cs;
            cs.run();
            AppLog.add("Session ended");
        } catch (IOException e) {
            AppLog.add("Session ended: " + e.getMessage());
        } finally {
            boolean wasStarted = Hub.session != null;
            Hub.session = null;
            Profile.sessionEnded(this);
            session = null;
            if (wasStarted) {
                if (conn instanceof BluetoothSocket && !stopping && Actions.prefs(this).getBoolean("quit_on_disconnect", true)) {
                    CarMode.quit(this, "the stereo's connection ended");
                    // keep listening while the Bluetooth link is still up (the stereo may reconnect); stop once it's gone
                    if (!stereoLinkUp && !BtLinks.anyUp()) stopIfOnDemand();
                    else main.post(() -> scheduleAutoNudge(stereoAddress(this))); // still connected: get the app back
                } else {
                    CarMode.onStereoDisconnected(this);
                }
            }
            try {
                conn.close();
            } catch (IOException ignored) {
            }
            AppLog.notifyWatchers();
        }
    }

    // ------------------------------------------------------------------ test stereo over Wi-Fi

    private synchronized void startTestServer() {
        if (testThread != null) return;
        testThread = new Thread(this::testLoop, "crp-test-server");
        testThread.start();
    }

    private synchronized void stopTestServer() {
        java.net.ServerSocket ss = testServer;
        if (ss != null) try {
            ss.close();
        } catch (IOException ignored) {
        }
        testThread = null;
    }

    /** Accepts the PC simulator over Wi-Fi and runs the same session code as a real stereo. */
    private void testLoop() {
        try (java.net.ServerSocket ss = new java.net.ServerSocket(TEST_PORT)) {
            testServer = ss;
            AppLog.add("Test stereo: listening on Wi-Fi port " + TEST_PORT);
            while (testServerOn && !stopping) {
                java.net.Socket sock = ss.accept();
                if (session != null) {
                    AppLog.add("Test stereo refused: a stereo is already connected");
                    sock.close();
                    continue;
                }
                sock.setTcpNoDelay(true);
                AppLog.info.setLength(0);
                AppLog.add("Test stereo connected from " + sock.getInetAddress().getHostAddress());
                try {
                    runSession(sock.getInputStream(), sock.getOutputStream(), sock);
                } catch (InterruptedException e) {
                    return;
                }
            }
        } catch (IOException e) {
            if (testServerOn && !stopping) AppLog.add("Test stereo listener stopped: " + e.getMessage());
        } finally {
            testServer = null;
            synchronized (this) {
                if (testThread == Thread.currentThread()) testThread = null;
            }
            AppLog.add("Test stereo: stopped listening");
        }
    }

    private void nudgeAsync(String address) {
        if (nudging || address == null) return;
        nudging = true;
        new Thread(() -> {
            try {
                nudge(address);
            } finally {
                nudging = false;
            }
        }, "crp-nudge").start();
    }

    /** Connects briefly to the stereo's setup service, which may prompt it to connect to the phone. */
    @SuppressLint("MissingPermission")
    private void nudge(String address) {
        BluetoothAdapter a = adapter();
        if (a == null) return;
        BluetoothSocket s = null;
        try {
            BluetoothDevice d = a.getRemoteDevice(address);
            AppLog.add("Nudging " + d.getName() + " " + address);
            s = d.createRfcommSocketToServiceRecord(STEREO_NUDGE_UUID);
            s.connect();
            AppLog.add("Nudge connected; waiting for the stereo to connect back");
            for (int i = 0; i < 200 && session == null && !stopping; i++) Thread.sleep(100);
        } catch (IOException | SecurityException | InterruptedException e) {
            AppLog.add("Nudge failed: " + e.getMessage());
        } finally {
            if (s != null) try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void closeQuietly() {
        CrpSession cs = session;
        if (cs != null) cs.close();
        BluetoothSocket s = socket;
        if (s != null) try {
            s.close();
        } catch (IOException ignored) {
        }
        closeServer();
    }

    private void closeServer() {
        BluetoothServerSocket sv = server;
        server = null;
        if (sv != null) try {
            sv.close();
        } catch (IOException ignored) {
        }
    }

    private void setState(String s) {
        if (s.equals(AppLog.state)) return;
        AppLog.state = s;
        AppLog.notifyWatchers();
        // only when the text changes, so the notification isn't re-posted for nothing
        if (running && !s.equals(lastNotified)) getSystemService(NotificationManager.class).notify(1, notification(s));
    }

    private Notification notification(String text) {
        lastNotified = text;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_car)
                .setContentTitle(text)
                .setContentIntent(open)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .build();
    }
}
