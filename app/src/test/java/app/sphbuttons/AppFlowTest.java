package app.sphbuttons;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothSocket;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Looper;
import android.os.Process;
import android.service.notification.StatusBarNotification;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBluetoothDevice;
import org.robolectric.shadows.ShadowPackageManager;
import org.robolectric.shadows.ShadowTelephony;

import java.util.function.BooleanSupplier;

import app.sphbuttons.crp.AudioState;
import app.sphbuttons.crp.CrpSession;
import app.sphbuttons.crp.StereoSettings;
import app.sphbuttons.crp.TunerState;
import app.sphbuttons.crp.Frame;
import app.sphbuttons.ui.AppState;

/**
 * Runs the real app (service, actions, message handling) against a pretend stereo
 * connected through Robolectric's simulated Bluetooth.
 */
@RunWith(RobolectricTestRunner.class)

public class AppFlowTest {
    private static final String MAPS = "com.google.android.apps.maps";
    private static final String SPOTIFY = "com.spotify.music";
    private static final String SMS = "com.samsung.android.messaging";
    private static final String GOOGLE = "com.google.android.googlequicksearchbox";

    private Application app;
    private boolean withSound, soundFxOnly, phoneLinkAllowed = true;
    private ServiceController<CrpService> service;
    private FakeStereo stereo;

    @Before
    public void setUp() throws Exception {
        TestReset.all();
        app = RuntimeEnvironment.getApplication();
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS);
        ShadowPackageManager spm = shadowOf(app.getPackageManager());
        launcherApp(spm, MAPS);
        launcherApp(spm, SPOTIFY);
        launcherApp(spm, SMS);
        launcherApp(spm, Voice.GEMINI_APP);
        ComponentName voice = new ComponentName(GOOGLE, GOOGLE + ".Voice");
        spm.addActivityIfNotPresent(voice);
        IntentFilter vf = new IntentFilter(Intent.ACTION_VOICE_COMMAND);
        vf.addCategory(Intent.CATEGORY_DEFAULT);
        spm.addIntentFilterForActivity(voice, vf);
        ShadowTelephony.ShadowSms.setDefaultSmsPackage(SMS);

        BluetoothAdapter adapter = app.getSystemService(BluetoothManager.class).getAdapter();
        shadowOf(adapter).setEnabled(true);

        CrpSession.Config cfg = new CrpSession.Config();
        cfg.startDelayMs = 50;
        cfg.keepAliveMs = 300;
        cfg.idleTimeoutMs = 10_000;
        CrpService.sessionConfig = cfg;
        CrpService.listening = null;
        AppLog.init(app);
    }

    @After
    public void tearDown() {
        if (service != null) service.destroy();
        Hub.session = null;
    }

    private static void launcherApp(ShadowPackageManager spm, String pkg) throws PackageManager.NameNotFoundException {
        ComponentName cn = new ComponentName(pkg, pkg + ".Main");
        spm.addActivityIfNotPresent(cn);
        IntentFilter f = new IntentFilter(Intent.ACTION_MAIN);
        f.addCategory(Intent.CATEGORY_LAUNCHER);
        spm.addIntentFilterForActivity(cn, f);
    }

    private static void waitFor(String what, BooleanSupplier cond) throws InterruptedException {
        long until = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle();
            if (cond.getAsBoolean()) return;
            Thread.sleep(20);
        }
        throw new AssertionError("timed out waiting for " + what);
    }

    /** Starts the service and lets the pretend stereo connect to it. */
    private void connectStereo() throws Exception {
        service = Robolectric.buildService(CrpService.class).create().startCommand(0, 1);
        waitFor("listening socket", () -> CrpService.listening != null);
        BluetoothDevice dev = ShadowBluetoothDevice.newInstance("00:11:22:33:44:55");
        shadowOf(dev).setName("SPH-10BT");
        BluetoothSocket sock = shadowOf(CrpService.listening).deviceConnected(dev);
        stereo = new FakeStereo(shadowOf(sock).getOutputStreamSink(), shadowOf(sock).getInputStreamFeeder());
        stereo.sound = withSound || soundFxOnly;
        stereo.soundFxOnly = soundFxOnly;
        stereo.phoneLinkAllowed = phoneLinkAllowed;
        Thread t = new Thread(stereo, "fake-stereo");
        t.setDaemon(true);
        t.start();
        waitFor("session start", () -> stereo.sessionStarted && Hub.connected());
    }

    private Intent nextActivity() throws InterruptedException {
        final Intent[] got = new Intent[1];
        waitFor("an app to open", () -> (got[0] = shadowOf(app).getNextStartedActivity()) != null);
        return got[0];
    }

    private void drainActivities() {
        while (shadowOf(app).getNextStartedActivity() != null) { }
    }

    @Test
    public void testStereoOverWifiRunsTheSameSession() throws Exception {
        service = Robolectric.buildService(CrpService.class).create().startCommand(0, 1);
        Intent on = new Intent(app, CrpService.class).setAction(CrpService.ACTION_TEST_SERVER).putExtra(CrpService.EXTRA_ON, true);
        service.withIntent(on).startCommand(0, 2);
        java.net.Socket sock = null;
        long until = System.currentTimeMillis() + 10_000;
        while (sock == null && System.currentTimeMillis() < until) {
            try {
                sock = new java.net.Socket("127.0.0.1", CrpService.TEST_PORT);
            } catch (java.io.IOException notYet) {
                Thread.sleep(50);
            }
        }
        assertNotNull("listening on the test port", sock);
        stereo = new FakeStereo(sock.getInputStream(), sock.getOutputStream());
        Thread t = new Thread(stereo, "wifi-stereo");
        t.setDaemon(true);
        t.start();
        waitFor("session over Wi-Fi", () -> stereo.sessionStarted && Hub.connected());
        drainActivities();
        stereo.press(1, false); // Music
        Intent i = nextActivity();
        assertEquals(SPOTIFY, i.getComponent() != null ? i.getComponent().getPackageName() : i.getPackage());

        // turning it off stops the listener
        Intent off = new Intent(app, CrpService.class).setAction(CrpService.ACTION_TEST_SERVER).putExtra(CrpService.EXTRA_ON, false);
        service.withIntent(off).startCommand(0, 3);
        sock.close();
        waitFor("listener closed", () -> {
            try (java.net.Socket probe = new java.net.Socket("127.0.0.1", CrpService.TEST_PORT)) {
                return false;
            } catch (java.io.IOException refused) {
                return true;
            }
        });
    }

    @Test
    public void knobDrivesTheCarScreenWhileItIsOpen() throws Exception {
        connectStereo();
        CarActivity a = Robolectric.buildActivity(CarActivity.class).setup().visible().get();
        shadowOf(Looper.getMainLooper()).idle();
        drainActivities();
        stereo.send(Frame.of(0x21, 0x00, 0x00, 1, 2)); // knob right, two clicks
        waitFor("focus moved by the knob", () -> a.knobFocus() != null && AppLog.lastAction.startsWith("highlighted"));
        assertEquals("knob events do not run their normal action", null, shadowOf(app).getNextStartedActivity());
    }

    @Test
    public void stereoConnectOpensCarScreen() throws Exception {
        CarMode.active = false;
        connectStereo();
        assertTrue(CarMode.active);
        Intent i = nextActivity();
        assertEquals(CarActivity.class.getName(), i.getComponent().getClassName());
    }

    @Test
    public void stereoBluetoothDisconnectClosesTheApp() throws Exception {
        connectStereo();
        org.robolectric.android.controller.ActivityController<CarActivity> car = Robolectric.buildActivity(CarActivity.class).setup().visible();
        org.robolectric.android.controller.ActivityController<MainActivity> settings = Robolectric.buildActivity(MainActivity.class).setup();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(CarMode.active);

        BluetoothDevice dev = ShadowBluetoothDevice.newInstance("00:11:22:33:44:55");
        app.sendBroadcast(new Intent(BluetoothDevice.ACTION_ACL_DISCONNECTED).putExtra(BluetoothDevice.EXTRA_DEVICE, dev));
        waitFor("car mode off at once", () -> !CarMode.active);
        waitFor("car screen closed", () -> car.get().isFinishing());
        waitFor("settings closed", () -> settings.get().isFinishing());
        waitFor("session ended", () -> !Hub.connected());
        assertTrue(AppLog.recent(50).contains("Closing the app: stereo's Bluetooth disconnected"));
    }

    @Test
    public void onDemandTheServiceStopsWhenTheStereoLeaves() throws Exception {
        connectStereo();
        BluetoothDevice dev = ShadowBluetoothDevice.newInstance("00:11:22:33:44:55");
        app.sendBroadcast(new Intent(BluetoothDevice.ACTION_ACL_DISCONNECTED).putExtra(BluetoothDevice.EXTRA_DEVICE, dev));
        waitFor("service stopped itself, notification gone", () -> {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1100)); // its 1 s delay
            return shadowOf(service.get()).isStoppedBySelf();
        });
        assertTrue(AppLog.recent(50).contains("Stopped until the phone's Bluetooth connects to the stereo again"));
    }

    @Test
    public void alwaysListeningKeepsTheServiceRunning() throws Exception {
        Actions.prefs(app).edit().putString("listen_mode", "always").apply();
        connectStereo();
        BluetoothDevice dev = ShadowBluetoothDevice.newInstance("00:11:22:33:44:55");
        app.sendBroadcast(new Intent(BluetoothDevice.ACTION_ACL_DISCONNECTED).putExtra(BluetoothDevice.EXTRA_DEVICE, dev));
        waitFor("closed", () -> !CarMode.active);
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3));
        assertTrue(!shadowOf(service.get()).isStoppedBySelf());
    }

    @Test
    public void onDemandNothingStartsAtBootOnlyWhenTheStereoConnects() {
        while (shadowOf(app).getNextStartedService() != null) { }
        new BootReceiver().onReceive(app, new Intent(Intent.ACTION_BOOT_COMPLETED));
        assertNull("nothing at boot", shadowOf(app).getNextStartedService());
        Actions.prefs(app).edit().putString("stereo_address", "00:11:22:33:44:55").apply();
        BluetoothDevice dev = ShadowBluetoothDevice.newInstance("00:11:22:33:44:55");
        new BootReceiver().onReceive(app, new Intent(BluetoothDevice.ACTION_ACL_CONNECTED).putExtra(BluetoothDevice.EXTRA_DEVICE, dev));
        Intent i = shadowOf(app).getNextStartedService();
        assertNotNull("started when the stereo connects", i);
        assertEquals(CrpService.ACTION_STEREO_SEEN, i.getAction());
    }

    @Test
    public void onDemandOpeningTheAppDoesNotStartTheService() {
        while (shadowOf(app).getNextStartedService() != null) { }
        Robolectric.buildActivity(MainActivity.class).setup();
        assertNull(shadowOf(app).getNextStartedService());
    }

    @Test
    public void doublePressRunsItsOwnActionAndSingleStillWorks() throws Exception {
        Actions.prefs(app).edit().putString("map_NAVI_DOUBLE", "navigate_home").putString("nav_package", "com.waze").apply();
        connectStereo();
        drainActivities();
        stereo.press(2, false);
        stereo.press(2, false); // Navi twice, quickly
        Intent i = nextActivity();
        assertEquals("Waze's own saved Home (no address set in the app)", "https://waze.com/ul?favorite=home&navigate=yes", i.getDataString());
        waitFor("double logged", () -> "NAVI_DOUBLE".equals(AppLog.lastButton));
        // one press: after the double-press window, the normal action
        drainActivities();
        stereo.press(2, false);
        waitFor("single after the wait", () -> {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(CrpService.DOUBLE_PRESS_MS + 50));
            return "NAVI".equals(AppLog.lastButton);
        });
    }

    @Test
    public void stereoSwitchingToAppPlaysTheMusicApp() throws Exception {
        connectStereo();
        stereo.send(Frame.of(0x11, 0x00, 0x00, 1, CrpSession.SOURCE_APP, 0)); // the source button reached App
        waitFor("music started", () -> {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(400));
            return AppLog.recent(30).contains("Stereo switched to App: play");
        });
    }

    @Test
    public void pressedButtonsAreRemembered() throws Exception {
        connectStereo();
        stereo.press(2, true); // Navi held
        waitFor("seen", () -> Actions.prefs(app).getStringSet("seen_buttons", java.util.Collections.emptySet()).contains("NAVI"));
        assertEquals("APP", CrpService.baseButton("AV"));
    }

    @Test
    public void buttonsWithoutADoublePressActAtOnce() throws Exception {
        connectStereo();
        drainActivities();
        stereo.press(1, false); // Music: no double-press action
        Intent i = nextActivity();
        assertEquals(SPOTIFY, i.getComponent() != null ? i.getComponent().getPackageName() : i.getPackage());
    }

    @Test
    public void aFailedButtonActionSaysWhy() throws Exception {
        Actions.prefs(app).edit().putString("nav_package", "com.example.nav").apply();
        connectStereo();
        stereo.press(2, true); // Navi held: navigate home, but no address and an app without a saved Home
        waitFor("toast", () -> org.robolectric.shadows.ShadowToast.getTextOfLatestToast() != null
                && org.robolectric.shadows.ShadowToast.getTextOfLatestToast().contains("set a home address first"));
    }

    @Test
    public void otherBluetoothDevicesDisconnectingChangeNothing() throws Exception {
        connectStereo();
        BluetoothDevice buds = ShadowBluetoothDevice.newInstance("AA:BB:CC:DD:EE:FF");
        app.sendBroadcast(new Intent(BluetoothDevice.ACTION_ACL_DISCONNECTED).putExtra(BluetoothDevice.EXTRA_DEVICE, buds));
        shadowOf(Looper.getMainLooper()).idle();
        Thread.sleep(200);
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(CarMode.active);
        assertTrue(Hub.connected());
    }

    @Test
    public void closingOnDisconnectCanBeTurnedOff() throws Exception {
        Actions.prefs(app).edit().putBoolean("quit_on_disconnect", false).apply();
        connectStereo();
        app.sendBroadcast(new Intent(BluetoothAdapter.ACTION_STATE_CHANGED).putExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_TURNING_OFF));
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue("old behavior: a minute's grace", CarMode.active);
    }

    @Test
    public void waitingNotificationIsQuiet() throws Exception {
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("status", "old", NotificationManager.IMPORTANCE_LOW));
        service = Robolectric.buildService(CrpService.class).create().startCommand(0, 1);
        NotificationChannel ch = nm.getNotificationChannel(CrpService.CHANNEL);
        assertEquals("no icon, no sound, folded away", NotificationManager.IMPORTANCE_MIN, ch.getImportance());
        assertEquals("the old, louder channel is gone", null, nm.getNotificationChannel("status"));
    }

    @Test
    public void soundSettingsAreReadAndChanged() throws Exception {
        withSound = true;
        connectStereo();
        AudioState a = Hub.session.audio;
        assertTrue("sound open to the phone", a.enabled);
        waitFor("equalizer read", () -> a.eqType == 1 && a.eqBands != null);
        waitFor("everything read", () -> a.fader == 0 && a.balance == 0 && a.subwoofer == 1 && a.bassBoost == 2
                && a.loudness == 1 && a.soundRetriever == 0);
        assertTrue(a.eqOpen() && a.faderOpen() && a.balanceOpen() && a.bassBoostOpen() && a.loudnessOpen());
        assertEquals(6, a.eqMax);
        assertEquals(-6, a.eqMin);
        assertEquals(-1, a.eqBands[7]);
        assertTrue(AppLog.info.toString(), AppLog.info.toString().contains("Sound controls: equalizer, fader, balance, subwoofer, bass boost, loudness, sound retriever"));

        Hub.send("test", s -> s.setEqualizer(AudioState.EQ_CUSTOM1));
        waitFor("custom 1 picked on the stereo", () -> stereo.eq == 11);
        int[] mine = {6, 5, 4, 3, 2, 1, 0, -1, -2, -3, -4, -5, -6};
        Hub.send("test", s -> s.setCustomEqualizer(AudioState.EQ_CUSTOM1, mine));
        waitFor("bands on the stereo", () -> stereo.bands[0] == 6 && stereo.bands[12] == -6);
        Hub.send("test", s -> s.setFaderBalance(-3, 4));
        waitFor("fader/balance", () -> stereo.fader == -3 && stereo.balance == 4);
        Hub.send("test", s -> s.setLoudness(3));
        Hub.send("test", s -> s.setBassBoost(5));
        Hub.send("test", s -> s.setSubwoofer(false));
        Hub.send("test", s -> s.setSoundRetriever(2));
        waitFor("the rest", () -> stereo.loudness == 3 && stereo.bass == 5 && stereo.sub == 0 && stereo.retriever == 2);
        // the stereo's notifications come back and update the app
        waitFor("app updated", () -> a.loudness == 3 && a.bassBoost == 5 && a.subwoofer == 0 && a.soundRetriever == 2
                && a.fader == -3 && a.balance == 4 && a.eqBands[0] == 6);
    }

    @Test
    public void sphStyleEqualizerThroughSoundFx() throws Exception {
        // The SPH-10BT case: no sound menu for the phone, but Smart Sync changes its EQ through Sound FX.
        soundFxOnly = true;
        connectStereo();
        AudioState a = Hub.session.audio;
        assertTrue("Sound FX", a.soundFx && a.soundFxEnabled);
        assertTrue(!a.enabled);
        assertTrue("equalizer offered", a.eqUsable());
        waitFor("equalizer read", () -> a.eqType == 1 && a.eqBands != null);
        Hub.send("test", s -> s.setEqualizer(AudioState.EQ_VOCAL));
        waitFor("vocal on the stereo", () -> stereo.eq == 3);
        waitFor("and back in the app", () -> a.eqType == 3);
        // fader and balance too, as the stereo lists them
        assertTrue(a.faderOpen() && a.balanceOpen());
        waitFor("fader asked for", () -> stereo.saw(0x34, 0x01, 0x81));
        Hub.send("test", s -> s.setFaderBalance(2, -3));
        waitFor("fader/balance on the stereo", () -> stereo.fader == 2 && stereo.balance == -3);
        waitFor("and back in the app", () -> a.fader == 2 && a.balance == -3);
    }

    @Test
    public void allStereoSettingsAreReadAndChanged() throws Exception {
        soundFxOnly = true;
        connectStereo();
        StereoSettings st = Hub.session.settings;
        waitFor("settings answered", () -> st.value("radio_af") != null && st.value("beep") != null);
        assertEquals(1, st.value("super_todoroki").current);
        assertEquals(2, st.value("small_car_ta").current);
        assertEquals(9, st.value("common_color").current);
        assertEquals(20, st.value("brightness").current);
        assertEquals(40, st.value("brightness").max);
        assertEquals(1, st.value("radio_ta").current);
        assertEquals(0, st.value("radio_reg").current);
        assertTrue(st.hasGroup(StereoSettings.SOUND_FX));
        assertTrue(st.hasGroup(StereoSettings.ILLUMINATION));
        assertTrue(st.hasGroup(StereoSettings.RADIO));
        assertTrue(st.hasGroup(StereoSettings.SYSTEM));
        assertTrue("not answered: not shown", !st.hasGroup(StereoSettings.PHONE));
        assertNull(st.value("key_color"));
        assertTrue("radio actions shown with the group",
                st.shown(StereoSettings.RADIO).contains(StereoSettings.find("radio_bsm")));

        change("super_todoroki", 3);
        waitFor("Super Todoroki on the stereo and back", () -> st.value("super_todoroki").current == 3
                && java.util.Arrays.equals(stereo.changes.get("09 00"), new int[]{3}));
        change("common_color", 5);
        waitFor("colour", () -> java.util.Arrays.equals(stereo.changes.get("02 0B"), new int[]{5}));
        change("radio_local", 2);
        waitFor("radio local", () -> java.util.Arrays.equals(stereo.changes.get("04 00"), new int[]{0, 1, 2}));
        change("radio_bsm", 1);
        waitFor("BSM", () -> java.util.Arrays.equals(stereo.changes.get("04 00"), new int[]{0, 0, 1}));
        change("small_car_ta", 3);
        waitFor("small car TA with Smart Sync's steps", () -> java.util.Arrays.equals(stereo.changes.get("09 01"), new int[]{3, 0, 50, 66, 42, 60}));
        change("live_simulation", 5);
        waitFor("live simulation", () -> java.util.Arrays.equals(stereo.changes.get("09 02"), new int[]{5, 0}));
        change("key_brightness", 7);
        waitFor("key brightness with its target", () -> java.util.Arrays.equals(stereo.changes.get("02 07"), new int[]{0, 7}));
        change("att_mute", 1);
        waitFor("system", () -> java.util.Arrays.equals(stereo.changes.get("00 01"), new int[]{1}));
    }

    private void change(String id, int value) {
        StereoSettings.Def d = StereoSettings.find(id);
        Hub.send("test", s -> s.changeSetting(d, value));
    }

    @Test
    public void callsOnThePhoneMakeTheStereoLetGoOfThisPhonesCallLinkOnly() throws Exception {
        Actions.prefs(app).edit().putString("call_audio", "speaker").apply();
        connectStereo();
        waitFor("call link off", () -> !stereo.callsConnected);
        assertEquals("only this phone, disconnect, calls only (1, never 0 = both or 2 = music)",
                java.util.Collections.singletonList(FakeStereo.THIS_PHONE + " 0 1"), new java.util.ArrayList<>(stereo.phoneCommands));
        waitFor("said so", () -> "Calls stay on the phone".equals(Hub.session.phoneLink.status));
        waitFor("remembered", () -> Actions.prefs(app).getBoolean("phone_link_off", false));

        // back to the stereo: reconnected, once
        Actions.prefs(app).edit().putString("call_audio", "stereo").apply();
        CrpService.applyCallAudio(app);
        waitFor("call link back", () -> stereo.callsConnected);
        assertEquals(FakeStereo.THIS_PHONE + " 1 1", stereo.phoneCommands.get(1));
        waitFor("forgotten", () -> !Actions.prefs(app).getBoolean("phone_link_off", true));
    }

    @Test
    public void connectOnTheMusicChipAsksTheStereoToConnectItsMusicLinkOnly() throws Exception {
        connectStereo();
        stereo.musicConnected = false; // the stereo dropped its music link; the app's own connection is up
        waitFor("startup requests done", () -> AppLog.recent(200).contains("Stereo settings answered"));
        assertEquals("Asking the stereo to connect music", CrpService.connectLink(app, true));
        waitFor("music link back", () -> stereo.musicConnected);
        assertEquals("only this phone, connect, music only",
                java.util.Collections.singletonList(FakeStereo.THIS_PHONE + " 1 2"), new java.util.ArrayList<>(stereo.phoneCommands));
        assertTrue("calls left alone", stereo.callsConnected);
        waitFor("said so", () -> "Music connected".equals(Hub.session.phoneLink.musicStatus));

        // already connected: nothing more is sent
        CrpService.connectLink(app, true);
        Thread.sleep(800);
        assertEquals(1, stereo.phoneCommands.size());
    }

    @Test
    public void connectOnTheCallsChipPutsCallsBackOnTheStereo() throws Exception {
        Actions.prefs(app).edit().putString("call_audio", "speaker").apply();
        connectStereo();
        waitFor("call link off", () -> !stereo.callsConnected);
        String r = CrpService.connectLink(app, false);
        assertTrue(r, r.startsWith("Asking the stereo to connect calls"));
        assertEquals("stereo", CallScreen.callAudio(app));
        waitFor("call link back", () -> stereo.callsConnected);
        assertEquals(FakeStereo.THIS_PHONE + " 1 1", stereo.phoneCommands.get(stereo.phoneCommands.size() - 1));
    }

    @Test
    public void byDefaultTheStereosCallLinkIsLeftAlone() throws Exception {
        connectStereo();
        waitFor("settings asked for", () -> stereo.saw(0x34, 0x09, 0x80));
        assertTrue(stereo.phoneCommands.isEmpty());
        assertTrue(!stereo.saw(0x10, 0x02, 0x85));
    }

    @Test
    public void aStereoThatKeepsReconnectingCallsIsNotFoughtForever() throws Exception {
        Actions.prefs(app).edit().putString("call_audio", "speaker").apply();
        connectStereo();
        waitFor("off", () -> !stereo.callsConnected);
        waitFor("startup requests done", () -> AppLog.recent(200).contains("Stereo settings answered"));
        for (int i = 0; i < 3; i++) {
            stereoReconnectsCalls();
            waitFor("let go again", () -> {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1));
                return !stereo.callsConnected;
            });
        }
        for (int i = 0; i < 2; i++) {
            stereoReconnectsCalls();
            for (int t = 0; t < 10; t++) {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1));
                Thread.sleep(50);
            }
            stereo.send(stereo.phoneStatus(0x05));
        }
        assertEquals("the first time, then three more", 4, stereo.phoneCommands.size());
        assertTrue("then left connected", stereo.callsConnected);
    }

    /** The stereo connects for calls by itself, and reports it (after reporting the disconnect). */
    private void stereoReconnectsCalls() throws Exception {
        waitFor("disconnect reported", () -> Hub.session.phoneLink.handsFreePhones() == 0 || stereo.callsConnected);
        stereo.callsConnected = true;
        stereo.send(stereo.phoneStatus(0x05));
    }

    @Test
    public void aStereoThatWontChangeItsCallLinkSaysSo() throws Exception {
        Actions.prefs(app).edit().putString("call_audio", "speaker").apply();
        phoneLinkAllowed = false;
        connectStereo();
        waitFor("explained", () -> Hub.session.phoneLink.status.contains("isn't accepting"));
        assertTrue(stereo.phoneCommands.isEmpty());
        assertTrue(!Actions.prefs(app).getBoolean("phone_link_off", false));
    }

    @Test
    public void connectionEndingClosesTheAppAtOnce() throws Exception {
        connectStereo();
        org.robolectric.android.controller.ActivityController<CarActivity> car = Robolectric.buildActivity(CarActivity.class).setup().visible();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(CarMode.active);
        Hub.session.close(); // the car was switched off: the stereo's connection just ends
        waitFor("car mode off without waiting a minute", () -> !CarMode.active);
        waitFor("car screen closed", () -> car.get().isFinishing());
        assertTrue(AppLog.recent(50).contains("Closing the app: the stereo's connection ended"));
    }

    @Test
    public void stereoWithoutSoundForThePhoneSaysSo() throws Exception {
        connectStereo();
        assertTrue(AppLog.info.toString().contains("Sound controls: none listed"));
        assertTrue(!Hub.session.audio.enabled);
        assertTrue(!Hub.session.audio.eqUsable());
        Thread.sleep(500);
        assertTrue(!stereo.saw(0x34, 0x01, 0x80));
    }

    @Test
    public void radioIsShownAndTuned() throws Exception {
        withSound = true;
        connectStereo();
        TunerState t = Hub.session.tuner;
        assertTrue(t.presetKeys);
        Hub.send("test", s -> s.switchSource(CrpSession.SOURCE_RADIO));
        waitFor("radio info", () -> "98.1 MHz".equals(t.frequencyText()) && "KQED".equals(t.station) && t.signal == 4);
        assertEquals("FM1", TunerState.bandName(t.band));
        assertEquals("Morning Edition", t.title);
        Hub.send("test", s -> s.control(TunerState.SEEK_UP));
        waitFor("seek", () -> "98.5 MHz".equals(t.frequencyText()));
        Hub.send("test", s -> s.control(TunerState.MANUAL_DOWN));
        waitFor("tune down", () -> "98.4 MHz".equals(t.frequencyText()));
        Hub.send("test", s -> s.control(TunerState.presetKey(3)));
        waitFor("preset 3", () -> "94.1 MHz".equals(t.frequencyText()));
        Hub.send("test", s -> s.control(TunerState.BAND));
        waitFor("band", () -> "FM2".equals(TunerState.bandName(t.band)));
        assertTrue("the stereo's key command", stereo.saw(0x20, 0x00, 0x00));
    }

    @Test
    public void stereoConnectsAndIsRemembered() throws Exception {
        connectStereo();
        assertEquals("00:11:22:33:44:55", Actions.prefs(app).getString("stereo_address", ""));
        assertEquals(7, Hub.session.currentSource());
        assertTrue(AppLog.info.toString().contains("Model: SPH-10BT"));
        assertTrue(AppLog.state, AppLog.state.contains("Session started"));
    }

    @Test
    public void buttonsOpenTheRightApps() throws Exception {
        connectStereo();
        drainActivities();

        stereo.press(2, false); // Navi
        Intent i = nextActivity();
        assertEquals(MAPS, i.getComponent() != null ? i.getComponent().getPackageName() : i.getPackage());

        stereo.press(1, false); // Music
        i = nextActivity();
        assertEquals(SPOTIFY, i.getComponent() != null ? i.getComponent().getPackageName() : i.getPackage());

        stereo.press(5, false); // Messages
        i = nextActivity();
        assertEquals(SMS, i.getComponent() != null ? i.getComponent().getPackageName() : i.getPackage());

        stereo.press(3, false); // Phone
        i = nextActivity();
        assertEquals(Intent.ACTION_DIAL, i.getAction());

        stereo.press(6, false); // Voice: the phone's default assistant, through the invisible AssistActivity
        i = nextActivity();
        assertEquals(AssistActivity.class.getName(), i.getComponent().getClassName());
        // the action text is written just after the app opens, on the stereo's thread
        waitFor("voice action logged", () -> AppLog.lastAction.contains("phone mic"));
    }

    @Test
    public void navigateHomeUsesChosenApp() throws Exception {
        Actions.prefs(app).edit().putString("home_address", "1 Main St").apply();
        connectStereo();
        drainActivities();
        stereo.press(2, true); // Navi long press
        Intent i = nextActivity();
        assertEquals(MAPS, i.getPackage());
        assertTrue(i.getDataString(), i.getDataString().startsWith("google.navigation:q=1%20Main%20St"));
    }

    @Test
    public void newMessageAlertsTheStereo() throws Exception {
        connectStereo();
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("c", "c", NotificationManager.IMPORTANCE_DEFAULT));
        Notification n = new Notification.Builder(app, "c")
                .setSmallIcon(android.R.drawable.sym_def_app_icon)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setContentTitle("Alex")
                .setContentText("On my way")
                .build();
        StatusBarNotification sbn = new StatusBarNotification("com.whatsapp", "com.whatsapp", 1, null,
                Process.myUid(), 0, 0, n, Process.myUserHandle(), System.currentTimeMillis());
        Messages.onPosted(app, sbn);
        assertEquals("Alex", Messages.latestFrom);
        assertEquals("On my way", Messages.latestText);
        waitFor("new-message alert to reach the stereo", () -> stereo.saw(0x20, 0x00, 0x04));

        // the same notification again (apps often repost) does not alert twice
        int before = count(0x20, 0x00, 0x04);
        Messages.onPosted(app, sbn);
        Thread.sleep(200);
        assertEquals(before, count(0x20, 0x00, 0x04));
    }

    @Test
    public void sourceButtonsSwitchTheStereo() throws Exception {
        connectStereo();
        Hub.send("test", s -> s.switchSource(CrpSession.SOURCE_RADIO));
        waitFor("stereo on radio", () -> Hub.session.currentSource() == CrpSession.SOURCE_RADIO);
    }

    @Test
    public void unmappedButtonDoesNothing() throws Exception {
        connectStereo();
        drainActivities();
        stereo.send(Frame.of(0x21, 0x00, 0x00, 1, 1)); // knob turn, not mapped
        waitFor("knob logged", () -> "KNOB_RIGHT".equals(AppLog.lastButton));
        assertEquals("no action set", AppLog.lastAction);
        assertEquals(null, shadowOf(app).getNextStartedActivity());
    }

    @Test
    public void screenOpensWithStereoConnected() throws Exception {
        connectStereo();
        MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
        assertNotNull(a);
        AppState.bump();
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test
    public void musicAppIsFollowed() throws Exception {
        connectStereo();
        // stereo on radio before music starts
        Hub.send("test", s -> s.switchSource(CrpSession.SOURCE_RADIO));
        waitFor("stereo on radio", () -> Hub.session.currentSource() == CrpSession.SOURCE_RADIO);

        android.media.session.MediaSession ms = new android.media.session.MediaSession(app, "test");
        android.media.session.MediaController mc = new android.media.session.MediaController(app, ms.getSessionToken());
        shadowOf(mc).setPackageName(SPOTIFY);
        shadowOf(mc).setMetadata(new android.media.MediaMetadata.Builder()
                .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, "Song Title")
                .putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, "Some Artist")
                .putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, 200_000)
                .build());
        android.media.session.PlaybackState paused = new android.media.session.PlaybackState.Builder()
                .setState(android.media.session.PlaybackState.STATE_PAUSED, 1000, 1f).build();
        shadowOf(mc).setPlaybackState(paused);
        android.media.session.MediaSessionManager msm = app.getSystemService(android.media.session.MediaSessionManager.class);
        shadowOf(msm).addController(mc);
        MediaBridge.attach(app);
        waitFor("music app followed", () -> SPOTIFY.equals(MediaBridge.followedApp()));

        // music starts: stereo is moved off the radio to Bluetooth audio
        android.media.session.PlaybackState playing = new android.media.session.PlaybackState.Builder()
                .setState(android.media.session.PlaybackState.STATE_PLAYING, 5000, 1f).build();
        shadowOf(mc).setPlaybackState(playing);
        shadowOf(mc).executeOnPlaybackStateChanged(playing);
        waitFor("auto switch to Bluetooth audio", () -> Hub.session.currentSource() == CrpSession.SOURCE_BT_AUDIO);
        waitFor("playing state reported", () -> {
            for (Frame f : stereo.snapshot()) if (f.id == 0x12 && f.d0() == 0x00 && (f.u(1) & 7) == 2) return true;
            return false;
        });

        // stereo switches to its App source: song details are sent
        stereo.send(Frame.of(0x11, 0x00, 0x00, 1, CrpSession.SOURCE_APP, 0));
        waitFor("song title sent", () -> {
            for (Frame f : stereo.snapshot()) {
                if (f.id == 0x32 && f.d0() == 0x00 && f.u(2) == 0) {
                    String t = new String(f.data, 3, f.data.length - 4, java.nio.charset.StandardCharsets.UTF_8);
                    if (t.equals("Song Title")) return true;
                }
            }
            return false;
        });
        waitFor("track time sent", () -> stereo.saw(0x32, 0x00, 0x10));

        // stereo media button controls the followed app
        stereo.send(Frame.of(0x21, 0x01, 0x00, 3)); // next
        waitFor("next routed", () -> "MEDIA_NEXT".equals(AppLog.lastButton));
        assertTrue(AppLog.lastAction, AppLog.lastAction.contains(SPOTIFY));
        MediaBridge.detach();
        shadowOf(Looper.getMainLooper()).idle();
    }

    private int count(int id, int type, int d0) {
        int c = 0;
        for (Frame f : stereo.snapshot()) if (f.id == id && f.type == type && f.d0() == d0) c++;
        return c;
    }
}
