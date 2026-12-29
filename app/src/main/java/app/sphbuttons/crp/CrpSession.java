package app.sphbuttons.crp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * One connection with the stereo: handshake, keep-alive, acknowledgments and button events.
 * Plain Java with no Android classes, so it can be tested on a computer.
 *
 * The sequence copies Smart Sync's own (InitialAuthTask, SessionStartTask, PeriodicCommTimerTask).
 */
public final class CrpSession {

    public interface Listener {
        void onLog(String line);

        void onState(String state);

        void onInfo(String key, String value);

        /** A button or knob event, by the names in {@link Buttons}. */
        void onButton(String name);

        void onAppStart(String text);

        /** The stereo changed source (radio, Bluetooth audio, App...). */
        default void onSourceChanged(int source) {}

        /** The handshake finished; commands can be sent now. */
        default void onSessionStarted(CrpSession session) {}

        /** Sound settings or the radio changed (see {@link CrpSession#audio}, {@link CrpSession#tuner}). */
        default void onStereoStateChanged() {}

        /** The stereo's hands-free (phone call) link changed: how many phones are connected for calls. */
        default void onHandsFreeChanged(CrpSession session, int phones) {}

        /** The stereo now lets the phone read and change its sound settings: request them. */
        default void onAudioAvailable(CrpSession session) {}
    }

    /** The stereo's sound settings, when it reports them. */
    public final AudioState audio = new AudioState();
    /** The stereo's radio, while the source is the tuner. */
    public final TunerState tuner = new TunerState();
    /** The stereo's other settings (Sound FX, illumination, radio functions, system...), as it answers them. */
    public final StereoSettings settings = new StereoSettings();
    /** The stereo's phone-call link to this phone. */
    public final PhoneLink phoneLink = new PhoneLink();
    private volatile int volume = -1, maxVolume = -1;

    /** Source codes used by the stereo. */
    public static final int SOURCE_RADIO = 0, SOURCE_USB = 5, SOURCE_AUX = 6, SOURCE_BT_AUDIO = 7,
            SOURCE_OFF = 9, SOURCE_APP = 12, SOURCE_TTS = 15;

    public static String sourceName(int code) {
        switch (code) {
            case 0: return "Radio";
            case 1: return "DAB";
            case 2: return "SiriusXM";
            case 3: return "HD Radio";
            case 4: return "CD";
            case 5: return "USB";
            case 6: return "AUX";
            case 7: return "Bluetooth audio";
            case 8: return "Phone";
            case 9: return "Off";
            case 10: return "Pandora";
            case 11: return "Spotify";
            case 12: return "App";
            case 13: return "iPod";
            case 14: return "Traffic info";
            case 15: return "Speech";
            case 16: return "Voice";
            default: return "Source " + code;
        }
    }

    /** Playback states for the phone status byte. */
    public static final int PLAYBACK_STOP = 0, PLAYBACK_PAUSE = 1, PLAYBACK_PLAY = 2,
            PLAYBACK_FAST_FORWARD = 3, PLAYBACK_REWIND = 4;

    public static final class Config {
        public long startDelayMs = 2000;      // Smart Sync waits 2 s after connecting
        public long responseTimeoutMs = 3000; // per try
        public int tries = 3;
        public long keepAliveMs = 5000;
        public long idleTimeoutMs = 15000;    // nothing received for this long: connection is dead
    }

    /** Protocol versions this app can speak, newest first, as Smart Sync lists them. */
    private static final int[][] SUPPORTED = {{4, 1}, {4, 0}, {3, 0}, {2, -1}};

    private final InputStream in;
    private final OutputStream out;
    private final Listener listener;
    private final Config config;

    private final LinkedBlockingQueue<Frame> responses = new LinkedBlockingQueue<>();
    private volatile int expectedKey = -1;
    private volatile boolean closed;
    private volatile boolean sessionStarted;
    private volatile long lastReceived = System.currentTimeMillis();
    private int major = 4, minor = 0;
    private volatile int playbackStatus = 0x10; // shuffle off, repeat all, stopped
    private volatile int currentSource = -1;
    private volatile int maxChars = 32;
    private final java.util.List<Integer> supportedSources = new java.util.concurrent.CopyOnWriteArrayList<>();

    public CrpSession(InputStream in, OutputStream out, Listener listener, Config config) {
        this.in = in;
        this.out = out;
        this.listener = listener;
        this.config = config;
    }

    /** Runs until the connection ends. Returns normally after a clean disconnect. */
    public void run() throws IOException, InterruptedException {
        Thread reader = new Thread(this::readLoop, "crp-reader");
        reader.setDaemon(true);
        reader.start();
        try {
            state("Connected, starting handshake");
            Thread.sleep(config.startDelayMs);
            handshake();
            sessionStarted = true;
            lastReceived = System.currentTimeMillis();
            state("Session started");
            listener.onSessionStarted(this);
            keepAliveLoop();
        } finally {
            closed = true;
            reader.interrupt();
        }
    }

    public void close() {
        closed = true;
        try { in.close(); } catch (IOException ignored) { }
        try { out.close(); } catch (IOException ignored) { }
    }

    // ---------------------------------------------------------------- handshake

    private void handshake() throws IOException, InterruptedException {
        // Authentication
        expectOk(Frame.of(0x00, 0x00, 0x00), 0x01, 0x00, 0xC0);           // START_INITIAL_AUTH
        Frame cls = request(Frame.of(0x00, 0x01, 0x80), 0x01, 0x01, 0xE0); // CLASS_ID_REQUEST
        int classId = cls.u(1);
        info("Device class", classId == 0x11 ? "SPH (0x11)" : classId == 0x10 ? "DEH (0x10)" : String.format("0x%02X", classId));
        Frame ver = request(Frame.of(0x00, 0x02, 0x80), 0x01, 0x02, 0xE0); // PROTOCOL_VERSION_REQUEST
        int devMajor = ver.u(1);
        int devMinor = ver.data.length >= 3 ? ver.u(2) : -1;
        info("Stereo protocol", devMajor + (devMinor >= 0 ? "." + devMinor : ""));
        pickVersion(devMajor, devMinor);
        info("Using protocol", major + (minor >= 0 ? "." + minor : ""));
        Frame verNote = atLeast(3, 0)
                ? Frame.of(0x00, 0x02, 0x00, major, minor)
                : Frame.of(0x00, 0x02, 0x00, major);
        expectOk(verNote, 0x01, 0x02, 0xC0);                                 // PROTOCOL_VERSION_NOTIFICATION
        expectOk(Frame.of(0x00, 0x00, 0x01), 0x01, 0x00, 0xC1);             // END_INITIAL_AUTH

        // Device information
        expectOk(Frame.of(0x00, 0x10, 0x00), 0x01, 0x10, 0xC0);             // START_INITIAL_COMM
        expectOk(Frame.of(0x00, 0x11, 0x00), 0x01, 0x11, 0xC0);             // START_GET_DEVICE_SPEC
        Frame spec = request(Frame.of(0x02, 0x00, 0x80), 0x03, 0x00, 0xE0); // DEVICE_SPEC_REQUEST
        info("Device spec", Frame.hex(spec.data));
        parseSpec(spec);
        Frame status = request(Frame.of(0x10, 0x00, 0x80), 0x11, 0x00, 0xE0); // DEVICE_STATUS_REQUEST
        parseStatus(status);
        Frame model = request(Frame.of(0x02, 0x01, 0x80), 0x03, 0x01, 0xE0); // DEVICE_MODEL_REQUEST
        info("Model", text(model.data, 2));
        Frame bd = request(Frame.of(0x02, 0x01, 0x81), 0x03, 0x01, 0xE1);   // DEVICE_BD_ADDRESS_REQUEST
        info("Bluetooth address data", Frame.hex(bd.data));
        if (atLeast(4, 1)) {
            Frame fw = request(Frame.of(0x02, 0x01, 0x83), 0x03, 0x01, 0xE3); // DEVICE_FARM_VERSION_REQUEST
            info("Firmware data", Frame.hex(fw.data));
        }
        expectOk(Frame.of(0x00, 0x11, 0x01), 0x01, 0x11, 0xC1);             // END_GET_DEVICE_SPEC

        // Phone information
        expectOk(Frame.of(0x00, 0x12, 0x00), 0x01, 0x12, 0xC0);             // START_SEND_SMART_PHONE_SPEC
        expectOk(Frame.of(0x04, 0x00, 0x00, 1, 0, 0), 0x05, 0x00, 0xC0);    // SMART_PHONE_SPEC_NOTIFICATION
        expectOk(statusFrame(0x00), 0x13, 0x00, 0xC0);                      // SMART_PHONE_STATUS_INITIAL_NOTIFICATION
        expectOk(timeFrame(), 0x05, 0x01, 0xC0);                            // TIME_NOTIFICATION
        expectOk(Frame.of(0x00, 0x12, 0x01), 0x01, 0x12, 0xC1);             // END_SEND_SMART_PHONE_SPEC
        expectOk(Frame.of(0x00, 0x10, 0x01), 0x01, 0x10, 0xC1);             // END_INITIAL_COMM

        expectOk(Frame.of(0x00, 0x20, 0x00), 0x01, 0x20, 0xC0);             // START_SESSION
    }

    private void pickVersion(int devMajor, int devMinor) {
        for (int[] v : SUPPORTED) {
            if (v[0] == devMajor && v[1] == devMinor) {
                major = v[0];
                minor = v[1];
                return;
            }
        }
        major = 4; // Smart Sync falls back to 4.0 when it does not know the stereo's version
        minor = 0;
    }

    private boolean atLeast(int maj, int min) {
        return major > maj || (major == maj && minor >= min);
    }

    private Frame statusFrame(int d0) {
        if (!atLeast(3, 0)) return Frame.of(0x12, 0x00, d0, playbackStatus, 0, 0, 0);
        return Frame.of(0x12, 0x00, d0, playbackStatus, 0, 0, 0, 0);
    }

    private static Frame timeFrame() {
        Calendar c = Calendar.getInstance();
        int y = c.get(Calendar.YEAR);
        return Frame.of(0x04, 0x01, 0x00,
                c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), c.get(Calendar.SECOND),
                c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.MONTH) + 1, (y >> 8) & 0xFF, y & 0xFF);
    }

    /** Sends a request and waits for the matching reply, retrying like Smart Sync does. */
    private Frame request(Frame f, int rid, int rtype, int rd0) throws IOException, InterruptedException {
        int key = PacketNames.key(rid, rtype, rd0);
        for (int attempt = 1; attempt <= config.tries; attempt++) {
            responses.clear();
            expectedKey = key;
            send(f);
            Frame r = responses.poll(config.responseTimeoutMs, TimeUnit.MILLISECONDS);
            if (r != null) {
                expectedKey = -1;
                return r;
            }
            if (closed) throw new IOException("connection closed");
            log("No reply to " + f.describe(false) + " (try " + attempt + " of " + config.tries + ")");
        }
        expectedKey = -1;
        throw new IOException("stereo did not answer " + PacketNames.outgoing(f.id, f.type, f.d0()));
    }

    /** Like request, for replies whose DATA[1] is 1 (OK) or 0 (refused). */
    private void expectOk(Frame f, int rid, int rtype, int rd0) throws IOException, InterruptedException {
        Frame r = request(f, rid, rtype, rd0);
        if (r.u(1) != 1) {
            String what = PacketNames.outgoing(f.id, f.type, f.d0());
            log("Stereo refused " + what + ": " + r.describe(true));
            send(Frame.of(0x00, 0x30, 0x00, rid, rtype));                   // AUTH_ERROR
            Thread.sleep(1000);
            throw new IOException("stereo refused " + what);
        }
    }

    // ---------------------------------------------------------------- after the handshake

    private void keepAliveLoop() throws IOException, InterruptedException {
        while (!closed) {
            send(statusFrame(0x00));                                          // SMART_PHONE_STATUS_NOTIFICATION
            long until = System.currentTimeMillis() + config.keepAliveMs;
            while (!closed && System.currentTimeMillis() < until) {
                Thread.sleep(100);
                if (System.currentTimeMillis() - lastReceived > config.idleTimeoutMs) {
                    throw new IOException("stereo went silent for " + config.idleTimeoutMs / 1000 + " s");
                }
            }
        }
    }

    private void readLoop() {
        FrameParser parser = new FrameParser(new FrameParser.Callback() {
            @Override
            public void onFrame(Frame frame) {
                lastReceived = System.currentTimeMillis();
                try {
                    handleIncoming(frame);
                } catch (Exception e) {
                    log("Error handling " + frame.describe(true) + ": " + e);
                }
            }

            @Override
            public void onBadFrame(String reason, byte[] raw) {
                log("Bad frame (" + reason + "): " + Frame.hex(raw));
            }
        });
        byte[] buf = new byte[1024];
        try {
            int n;
            while (!closed && (n = in.read(buf)) != -1) parser.feed(buf, n);
            if (!closed) log("Stereo closed the connection");
        } catch (IOException e) {
            if (!closed) log("Read failed: " + e.getMessage());
        } finally {
            closed = true;
        }
    }

    private void handleIncoming(Frame f) throws IOException, InterruptedException {
        log("<- " + f.describe(true));
        if (f.key() == expectedKey) {
            responses.offer(f);
            return;
        }
        int handsFree = phoneLink.handsFree;
        if (audio.handle(f) | tuner.handle(f) | settings.handle(f) | phoneLink.handle(f)) listener.onStereoStateChanged();
        if (phoneLink.handsFree != handsFree) listener.onHandsFreeChanged(this, phoneLink.handsFree);
        Integer ack = PacketNames.ACKS.get(f.key());
        if (ack != null) {
            int aid = (ack >> 16) & 0xFF, atype = (ack >> 8) & 0xFF, ad0 = ack & 0xFF;
            if (f.id == 0x1F && f.type == 0x01 && f.d0() == 0x00) {
                send(Frame.of(aid, atype, ad0, 1));                           // DEVICE_ERROR ack carries OK
            } else {
                send(Frame.of(aid, atype, ad0));
            }
            if (f.id == 0x21 && f.type == 0xF0) {                             // DISCONNECT_NOTIFICATION
                state("Stereo asked to disconnect");
                Thread.sleep(1000);
                close();
            }
            return;
        }
        if (f.id == 0x11 && f.type == 0x00 && f.d0() == 0x00) {               // DEVICE_STATUS_NOTIFICATION
            parseStatus(f);
            return;
        }
        if (f.id == 0x13 && f.type == 0x00 && f.d0() == 0x80) {               // SMART_PHONE_STATUS_REQUEST
            send(statusFrame(0xE0));
            return;
        }
        if (f.id == 0x21 && f.type == 0x00 && f.d0() == 0x01 && f.data.length >= 3) {
            listener.onButton(Buttons.control(f.u(1), f.u(2)));
        } else if (f.id == 0x21 && f.type == 0x00 && f.d0() == 0x00 && f.data.length >= 3) {
            String name = Buttons.rotary(f.u(1));
            int count = Math.max(1, f.u(2));
            for (int i = 0; i < (f.u(1) == 0 ? 1 : count); i++) listener.onButton(name);
        } else if (f.id == 0x21 && f.type == 0x01 && f.d0() == 0x00 && f.data.length >= 2) {
            listener.onButton(Buttons.media(f.u(1)));
        } else if (f.id == 0x21 && f.type == 0x02 && f.d0() == 0x00) {
            listener.onAppStart(text(f.data, 1));
        }
    }

    // ---------------------------------------------------------------- stereo state

    private void parseSpec(Frame spec) {
        audio.parseSpec(spec.data);
        tuner.parseSpec(spec.data);
        StringBuilder sound = new StringBuilder();
        if (audio.hasEq) sound.append("equalizer, ");
        if (audio.hasFader) sound.append("fader, ");
        if (audio.hasBalance) sound.append("balance, ");
        if (audio.hasSubwoofer) sound.append("subwoofer, ");
        if (audio.hasBassBoost) sound.append("bass boost, ");
        if (audio.hasLoudness) sound.append("loudness, ");
        if (audio.hasSoundRetriever) sound.append("sound retriever, ");
        info("Sound controls", sound.length() == 0 ? "none listed" : sound.substring(0, sound.length() - 2));
        info("Sound menu / Sound FX", (audio.audioMenu ? "yes" : "no") + " / " + (audio.soundFx ? "yes" : "no"));
        info("Preset keys", tuner.presetKeys ? "yes" : "no");
        info("Other features", otherFeatures(spec.data));
        if (spec.data.length >= 4 && spec.u(3) > 0) maxChars = spec.u(3);
        info("Max text length", String.valueOf(maxChars));
        if (spec.data.length >= 6) {
            int a = spec.u(4), b = spec.u(5);
            int[][] bits = {
                    {a, 0, 0}, {a, 1, 1}, {a, 2, 2}, {a, 3, 3}, {a, 4, 4}, {a, 5, 5}, {a, 6, 6}, {a, 7, 7},
                    {b, 0, 8}, {b, 1, 9}, {b, 2, 10}, {b, 3, 11}, {b, 4, 12}, {b, 5, 13}, {b, 6, 14},
            };
            supportedSources.clear();
            StringBuilder names = new StringBuilder();
            for (int[] bit : bits) {
                if (((bit[0] >> bit[1]) & 1) == 1) {
                    supportedSources.add(bit[2]);
                    if (names.length() > 0) names.append(", ");
                    names.append(sourceName(bit[2]));
                }
            }
            info("Sources", names.toString());
        }
    }

    /**
     * The stereo's other settings Smart Sync offers, from the device spec (bit layout from Smart Sync's
     * DeviceSpecResponsePacketHandler), so the log shows what this stereo has.
     */
    static String otherFeatures(byte[] d) {
        StringBuilder b = new StringBuilder();
        String[][] bits = {
                {"12", "2", "illumination"}, {"12", "4", "function settings"},
                {"13", "3", "Sound FX"},
                {"14", "4", "subwoofer phase"}, {"14", "5", "speaker level"}, {"14", "6", "crossover"}, {"14", "7", "listening position"},
                {"15", "0", "time alignment"}, {"15", "1", "auto EQ"}, {"15", "6", "ALC"}, {"15", "7", "SLA"},
                {"22", "0", "FM setting"}, {"22", "1", "BSM"}, {"22", "2", "regional"}, {"22", "3", "local"},
                {"22", "4", "TA"}, {"22", "5", "AF"}, {"22", "6", "news"}, {"22", "7", "alarm"},
                {"23", "1", "PTY search"},
                {"40", "0", "Super Todoroki"}, {"40", "1", "small car TA"}, {"40", "2", "live simulation"}, {"40", "3", "karaoke"},
        };
        for (String[] bit : bits) {
            int at = Integer.parseInt(bit[0]), n = Integer.parseInt(bit[1]);
            if (at < d.length && ((d[at] >> n) & 1) == 1) b.append(bit[2]).append(", ");
        }
        return b.length() == 0 ? "none listed" : b.substring(0, b.length() - 2);
    }

    private void parseStatus(Frame status) {
        if (status.data.length < 3) return;
        int source = status.u(2);
        if (status.data.length >= 26) {
            int v = status.u(24), m = status.u(23);
            if (v != volume || m != maxVolume) {
                volume = v;
                maxVolume = m;
                info("Volume", v + " of " + m);
                listener.onStereoStateChanged();
            }
        }
        if (audio.parseStatus(status.data)) {
            info("Sound settings", (audio.enabled ? "menu open" : "menu closed") + ", Sound FX " + (audio.soundFxEnabled ? "open" : "closed"));
            listener.onStereoStateChanged();
            if ((audio.enabled || audio.soundFxEnabled) && sessionStarted) listener.onAudioAvailable(this);
        }
        if (source != currentSource) {
            currentSource = source;
            info("Source", sourceName(source));
            listener.onSourceChanged(source);
        }
    }

    public int currentSource() {
        return currentSource;
    }

    /** The stereo's volume and its maximum (protocol 4.1), or -1 if not reported. */
    public int volume() {
        return volume;
    }

    public int maxVolume() {
        return maxVolume;
    }

    public boolean atLeastVersion(int maj, int min) {
        return atLeast(maj, min);
    }

    public java.util.List<Integer> supportedSources() {
        return supportedSources;
    }

    public boolean isStarted() {
        return sessionStarted && !closed;
    }

    private boolean v4() {
        return atLeast(4, 0);
    }

    // ---------------------------------------------------------------- commands (after the session starts)

    /** Updates the play/pause state the phone reports. Sent at once if it changed. */
    public void setPlayback(int playback, boolean shuffle, int repeat) throws IOException {
        int v = ((shuffle ? 1 : 0) << 5 & 0x20) | (repeat << 3 & 0x18) | (playback & 0x07);
        if (v == playbackStatus) return;
        playbackStatus = v;
        if (isStarted()) send(statusFrame(0x00));
    }

    /** Song details for the stereo's display. Smart Sync only sends these while the source is App. */
    public void sendNowPlaying(String title, String artist, String album, String genre) throws IOException {
        if (!isStarted()) return;
        String[] fields = {title, artist, album, genre};
        for (int i = 0; i < fields.length; i++) send(audioInfoFrame(i, fields[i]));
    }

    Frame audioInfoFrame(int infoType, String value) {
        String text = value == null ? "" : value;
        if (text.length() > maxChars) text = text.substring(0, maxChars);
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        b.write(SOURCE_APP);
        b.write(infoType);
        int budget = 1000;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            byte[] ch = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8);
            if ((budget -= ch.length) < 0) break;
            b.write(ch, 0, ch.length);
            i += Character.charCount(cp);
        }
        b.write(0);
        return Frame.of(0x32, 0x00, 0x00, b.toByteArray());
    }

    /** Track length and position in seconds. */
    public void sendPlaybackTime(int durationSec, int positionSec) throws IOException {
        if (!isStarted()) return;
        int d = Math.max(0, Math.min(0xFFFF, durationSec));
        int p = Math.max(0, Math.min(0xFFFF, positionSec));
        send(Frame.of(0x32, 0x00, 0x10, SOURCE_APP, d >> 8, d & 0xFF, p >> 8, p & 0xFF));
    }

    /** Tells the stereo a new message arrived (protocol 4 and newer). */
    public boolean sendNewMessage() throws IOException {
        if (!isStarted() || !v4()) return false;
        send(Frame.of(0x20, 0x00, 0x04));
        return true;
    }

    /** Asks the stereo to switch to (start) or leave (finish) its speech source, for reading aloud. */
    public boolean sendReading(boolean start) throws IOException {
        if (!isStarted() || !v4()) return false;
        if (start && currentSource == SOURCE_TTS) return true;
        if (!start && currentSource != SOURCE_TTS) return true;
        send(Frame.of(0x20, 0x00, 0x03, start ? 1 : 0));
        return true;
    }

    // ---------------------------------------------------------------- stereo keys, sound and radio

    /** Presses one of the stereo's keys (DEVICE_CONTROL_COMMAND; codes in {@link TunerState}). */
    public void control(int code) throws IOException {
        if (!isStarted()) return;
        send(Frame.of(0x20, 0x00, 0x00, code));
    }

    /** Sets the volume directly (protocol 4.1). */
    public boolean setVolume(int v) throws IOException {
        if (!isStarted() || !atLeast(4, 1)) return false;
        int level = Math.max(0, Math.min(v, maxVolume > 0 ? maxVolume : 0xFF));
        send(Frame.of(0x20, 0x00, 0x0B, level));
        volume = level;
        return true;
    }

    /**
     * Asks for every sound setting the stereo has, as Smart Sync does when the stereo opens its
     * sound settings to the phone. The replies arrive like notifications and update {@link #audio}.
     */
    public void requestAudioSettings() throws IOException, InterruptedException {
        if (!isStarted() || !(audio.usable() || audio.hasEq)) return;
        send(Frame.of(0x10, 0x02, 0x81));                                   // AUDIO_SETTING_STATUS_REQUEST
        Thread.sleep(150);
        if (audio.hasEq) { send(Frame.of(0x34, 0x01, 0x80)); Thread.sleep(150); }
        if (audio.hasFader || audio.hasBalance) { send(Frame.of(0x34, 0x01, 0x81)); Thread.sleep(150); }
        if (audio.hasSubwoofer) { send(Frame.of(0x34, 0x01, 0x82)); Thread.sleep(150); }
        if (audio.hasBassBoost) { send(Frame.of(0x34, 0x01, 0x89)); Thread.sleep(150); }
        if (audio.hasLoudness) { send(Frame.of(0x34, 0x01, 0x8A)); Thread.sleep(150); }
        if (audio.hasSoundRetriever && v4()) send(Frame.of(0x34, 0x01, 0x92));
    }

    /**
     * Asks for every other setting Smart Sync offers (about 60 requests, spaced out); the stereo answers
     * the ones it has, and only those are shown. Protocol 4 (most of these are protocol 4 packets).
     */
    public void requestAllSettings() throws IOException, InterruptedException {
        if (!isStarted() || !atLeast(2, 0)) return;
        int before = settings.answeredCount();
        for (int[] r : StereoSettings.requests()) {
            if (!isStarted()) return;
            send(Frame.of(0x34, r[0], r[1]));
            Thread.sleep(60);
        }
        Thread.sleep(500);
        info("Stereo settings answered", String.valueOf(settings.answeredCount() - before));
    }

    /**
     * Connects or disconnects only this phone's call link on the stereo, as Smart Sync's Bluetooth
     * screen does: ask whether it may, find this phone in the stereo's device list (the entry marked as
     * running this session), send the request, wait for the result. Runs on the sending thread.
     *
     * @return true if the stereo's call link is now as asked
     */
    public boolean setPhoneLink(boolean connect) throws IOException, InterruptedException {
        return setLink(PhoneLink.CALLS, connect);
    }

    /** Asks the stereo to connect its music link to this phone (it is never disconnected from here). */
    public boolean connectMusicLink() throws IOException, InterruptedException {
        return setLink(PhoneLink.MUSIC, true);
    }

    private boolean setLink(int which, boolean connect) throws IOException, InterruptedException {
        if (!isStarted()) return false;
        boolean music = which == PhoneLink.MUSIC;
        String done = music ? "Music connected" : connect ? "Calls use the stereo" : "Calls stay on the phone";
        if (!atLeast(3, 0)) return linkResult(which, false, music ? "This stereo can't connect its music link from the app" : "This stereo can't switch its phone link from the app");
        try {
            phoneLink.parseStatus(request(Frame.of(0x10, 0x02, 0x85), 0x11, 0x02, 0xE5).data);   // PHONE_SETTING_STATUS
            if (!(music ? phoneLink.musicAllowed : phoneLink.allowed)) return linkResult(which, false, music ? "The stereo isn't accepting music link changes right now" : "The stereo isn't accepting phone link changes right now");
            Frame list = request(Frame.of(0x30, 0x01, 0x82, 0, 0), 0x31, 0x01, 0xE2);            // paired devices: how many
            int count = list.data.length >= 5 ? list.u(3) << 8 | list.u(4) : 0;
            PhoneLink.Device me = null;
            for (int i = 1; i <= count && i <= 20 && me == null; i++) {
                PhoneLink.Device d = PhoneLink.Device.parse(
                        request(Frame.of(0x30, 0x01, 0x83, 0, i, 0, 0, i >> 8, i & 0xFF), 0x31, 0x01, 0xE3).data);
                if (d != null && d.thisPhone && d.address.length() == 17) me = d;
            }
            if (me == null) return linkResult(which, false, "The stereo's device list doesn't say which phone this is");
            if ((music ? me.audioConnected : me.phoneConnected) == connect) return linkResult(which, true, done);
            phoneLink.lastResult = -1;
            request(PhoneLink.command(me.address, connect, which), 0x23, 0x05, 0xC3);
            for (int i = 0; i < 100 && phoneLink.lastResult < 0 && isStarted(); i++) Thread.sleep(100);
            if (phoneLink.lastResult == 1) return linkResult(which, true, done);
            String what = music ? "music" : "phone";
            return linkResult(which, false, phoneLink.lastResult == 0 ? "The stereo refused to change its " + what + " link" : "The stereo didn't confirm the " + what + " link change");
        } catch (IOException e) {
            if (!isStarted()) throw e;
            return linkResult(which, false, music ? "The stereo didn't answer about its music link" : "The stereo didn't answer about its phone link");
        }
    }

    private boolean linkResult(int which, boolean ok, String status) {
        if (which == PhoneLink.CALLS) return phoneLinkResult(ok, status);
        phoneLink.musicStatus = status;
        info("Music link", status);
        listener.onStereoStateChanged();
        return ok;
    }

    private boolean phoneLinkResult(boolean ok, String status) {
        phoneLink.status = status;
        info("Phone calls", status);
        listener.onStereoStateChanged();
        return ok;
    }

    /** Changes one of {@link StereoSettings}' settings (or runs one of its actions). */
    public void changeSetting(StereoSettings.Def d, int value) throws IOException {
        if (!isStarted()) return;
        send(settings.changeFrame(d, value));
        settings.remember(d, value);
        listener.onStereoStateChanged();
    }

    /** Picks an equalizer preset (codes in {@link AudioState}). */
    public void setEqualizer(int eq) throws IOException {
        if (!isStarted()) return;
        send(Frame.of(0x22, 0x01, 0x00, eq));
        audio.eqType = eq;
    }

    /** Adjusts a custom equalizer's 13 bands (custom 1 or 2). */
    public void setCustomEqualizer(int eq, int[] bands) throws IOException {
        if (!isStarted() || bands.length != 13 || !AudioState.isCustom(eq)) return;
        int[] payload = new int[14];
        payload[0] = eq == AudioState.EQ_CUSTOM2 ? 1 : 0;
        for (int i = 0; i < 13; i++) payload[1 + i] = bands[i] & 0xFF;
        send(Frame.of(0x22, 0x01, 0x01, payload));
        audio.eqBands = bands.clone();
    }

    public void setFaderBalance(int fader, int balance) throws IOException {
        if (!isStarted()) return;
        send(Frame.of(0x22, 0x01, 0x02, fader & 0xFF, balance & 0xFF));
        audio.fader = fader;
        audio.balance = balance;
    }

    public void setSubwoofer(boolean on) throws IOException {
        if (!isStarted()) return;
        send(Frame.of(0x22, 0x01, 0x03, on ? 1 : 0));
        audio.subwoofer = on ? 1 : 0;
    }

    public void setBassBoost(int level) throws IOException {
        if (!isStarted()) return;
        send(Frame.of(0x22, 0x01, 0x0F, level));
        audio.bassBoost = level;
    }

    /** 0 off, 1 low, 2 mid, 3 high. */
    public void setLoudness(int level) throws IOException {
        if (!isStarted()) return;
        send(Frame.of(0x22, 0x01, 0x10, level));
        audio.loudness = level;
    }

    /** 0 off, 1 mode 1, 2 mode 2 (protocol 4). */
    public void setSoundRetriever(int mode) throws IOException {
        if (!isStarted() || !v4()) return;
        send(Frame.of(0x22, 0x01, 0x24, mode));
        audio.soundRetriever = mode;
    }

    /** Switches the stereo's source. */
    public void switchSource(int source) throws IOException {
        if (!isStarted()) return;
        send(Frame.of(0x20, 0x00, 0x01, source));
    }

    // ---------------------------------------------------------------- helpers

    private synchronized void send(Frame f) throws IOException {
        log("-> " + f.describe(false));
        out.write(f.encode());
        out.flush();
    }

    /** Text field: one charset byte (0 = UTF-8, 1 = ASCII, 2 = Latin-1) then bytes up to a 0. */
    static String text(byte[] data, int at) {
        if (at >= data.length) return "";
        int cs = data[at] & 0xFF;
        int start = at + 1;
        int end = start;
        while (end < data.length && data[end] != 0) end++;
        java.nio.charset.Charset charset = cs == 1 ? StandardCharsets.US_ASCII
                : cs == 2 ? StandardCharsets.ISO_8859_1 : StandardCharsets.UTF_8;
        return new String(data, start, end - start, charset).trim();
    }

    private void log(String s) {
        listener.onLog(s);
    }

    private void state(String s) {
        listener.onState(s);
        log("== " + s);
    }

    private void info(String k, String v) {
        listener.onInfo(k, v);
        log("   " + k + ": " + v);
    }
}
