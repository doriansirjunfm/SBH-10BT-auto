package app.sphbuttons;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import app.sphbuttons.crp.Frame;
import app.sphbuttons.crp.FrameParser;

/** A pretend SPH-10BT that answers the phone the way Smart Sync's code expects (protocol 4.1). */
class FakeStereo implements Runnable {
    final InputStream in;
    final OutputStream out;
    final List<Frame> received = Collections.synchronizedList(new ArrayList<>());
    volatile boolean sessionStarted;
    volatile int source = 7;

    /** With sound: the spec lists sound controls and the status opens them to the phone. */
    volatile boolean sound;
    /** Like an SPH: equalizer through Sound FX only, no sound menu for the phone. */
    volatile boolean soundFxOnly;
    volatile int eq = 1, fader = 0, balance = 0, sub = 1, bass = 2, loudness = 1, retriever = 0;
    final int[] bands = {0, 1, 2, 3, 2, 1, 0, -1, -2, -1, 0, 1, 2};
    volatile long frequency = 98100;

    /** Other settings this stereo answers, by request "TT dd" → reply payload (like an SPH: Sound FX, colours, system, radio). */
    final java.util.Map<String, int[]> settings = new java.util.concurrent.ConcurrentHashMap<>();
    /** Changes received: "ST sd" → payload. */
    final java.util.Map<String, int[]> changes = new java.util.concurrent.ConcurrentHashMap<>();

    {
        settings.put("09 80", new int[]{1});                       // Super Todoroki: low
        settings.put("09 81", new int[]{2, 0});                    // small car TA: standard, left seat
        settings.put("09 82", new int[]{0, 0});                    // live simulation off
        settings.put("02 8C", new int[]{9});                       // common colour: blue
        settings.put("02 84", new int[]{2, 0, 0, 0, 0});           // dimmer: on
        settings.put("02 85", new int[]{0, 40, 20});               // brightness 20 of 0..40
        settings.put("00 80", new int[]{1});                       // beep on
        settings.put("00 81", new int[]{0});                       // ATT/mute: mute
        settings.put("04 80", new int[]{0, 0, 1, 0, 0, 1, 1, 0, 0, 0}); // radio functions
    }
    volatile int band = 1;

    FakeStereo(InputStream fromPhone, OutputStream toPhone) {
        in = fromPhone;
        out = toPhone;
    }

    synchronized void send(Frame f) throws IOException {
        out.write(f.encode());
        out.flush();
    }

    List<Frame> snapshot() {
        synchronized (received) {
            return new ArrayList<>(received);
        }
    }

    boolean saw(int id, int type, int d0) {
        for (Frame f : snapshot()) if (f.id == id && f.type == type && f.d0() == d0) return true;
        return false;
    }

    public void run() {
        FrameParser p = new FrameParser(new FrameParser.Callback() {
            public void onFrame(Frame f) {
                received.add(f);
                try {
                    answer(f);
                } catch (IOException ignored) {
                }
            }

            public void onBadFrame(String reason, byte[] raw) {
                throw new AssertionError("phone sent a bad frame: " + reason);
            }
        });
        byte[] buf = new byte[256];
        try {
            int n;
            while ((n = in.read(buf)) != -1) p.feed(buf, n);
        } catch (IOException ignored) {
        }
    }

    void answer(Frame f) throws IOException {
        int id = f.id, type = f.type, d0 = f.d0();
        if (id == 0x00) {
            if (type == 0x30) return;
            if (type == 0x01 && d0 == 0x80) { send(Frame.of(0x01, 0x01, 0xE0, 0x11)); return; }
            if (type == 0x02 && d0 == 0x80) { send(Frame.of(0x01, 0x02, 0xE0, 4, 1)); return; }
            send(Frame.of(0x01, type, 0xC0 + d0, 1));
            if (type == 0x20) sessionStarted = true;
            return;
        }
        if (id == 0x02 && type == 0x00 && d0 == 0x80) {
            if (!sound) { send(Frame.of(0x03, 0x00, 0xE0, 0, 1, 24, 0x81, 0x12, 0, 0)); return; }
            int[] spec = new int[23];                // DATA[1..23]
            spec[1] = 1; spec[2] = 24; spec[3] = 0x81; spec[4] = 0x12;
            spec[7] = 0x01;                          // DATA[8] bit 0: preset keys
            spec[11] = soundFxOnly ? 0 : 0x02;       // DATA[12] bit 1: sound settings for the phone
            spec[12] = soundFxOnly ? 0x08 : 0;       // DATA[13] bit 3: Sound FX
            spec[13] = 0x0F;                         // DATA[14]: equalizer, fader, balance, subwoofer
            spec[14] = 0x30;                         // DATA[15]: bass boost, loudness
            spec[15] = 0x08;                         // DATA[16] bit 3: sound retriever
            send(Frame.of(0x03, 0x00, 0xE0, spec));
            return;
        }
        if (id == 0x10 && type == 0x00 && d0 == 0x80) { send(status(0xE0)); return; }
        if (id == 0x02 && type == 0x01 && d0 == 0x80) {
            byte[] name = "SPH-10BT".getBytes("US-ASCII");
            byte[] p = new byte[2 + name.length + 1];
            p[0] = 1;
            p[1] = 0;
            System.arraycopy(name, 0, p, 2, name.length);
            send(Frame.of(0x03, 0x01, 0xE0, p));
            return;
        }
        if (id == 0x02 && type == 0x01) { send(Frame.of(0x03, 0x01, 0xE0 + (d0 - 0x80), 1, 2, 3, 4, 5, 6)); return; }
        if (id == 0x04) { send(Frame.of(0x05, type, 0xC0, 1)); return; }
        if (id == 0x12 && d0 == 0x00) { send(Frame.of(0x13, 0x00, 0xC0, 1)); return; }
        if (id == 0x20 && type == 0x00 && d0 == 0x01) { // source switch
            source = f.u(1);
            send(status(0x00));
            if (source == 0) radio(true);
            return;
        }
        if (id == 0x20 && type == 0x00 && d0 == 0x00 && source == 0) { // the stereo's keys, on the radio
            int k = f.u(1);
            if (k == 4) frequency += 100;              // tune up
            else if (k == 5) frequency -= 100;         // tune down
            else if (k == 128) frequency += 400;       // seek
            else if (k >= 64 && k <= 69) frequency = 88100 + (k - 63) * 2000L;
            else if (k == 0) band = band == 1 ? 2 : band == 2 ? 3 : 1;
            radio(true);
            return;
        }
        if (id == 0x10 && type == 0x02 && d0 == 0x81) { send(Frame.of(0x11, 0x02, 0xE1, 0x0F, 0x30, 0x08, 0, 0)); return; }
        if (id == 0x10 && type == 0x02 && d0 == 0x85) { send(phoneStatus(0xE5)); return; }
        if (id == 0x30 && type == 0x01 && d0 == 0x82) { send(Frame.of(0x31, 0x01, 0xE2, 0, 0, 0, 2)); return; }
        if (id == 0x30 && type == 0x01 && d0 == 0x83) { send(device(f.u(1), f.u(2), f.u(5) << 8 | f.u(6))); return; }
        if (id == 0x22 && type == 0x05 && d0 == 0x03) {
            String addr = new String(f.data, 1, 17, "US-ASCII");
            phoneCommands.add(addr + " " + f.u(19) + " " + f.u(20) + (f.data[18] == 0 && f.data.length == 21 ? "" : " BAD"));
            send(Frame.of(0x23, 0x05, 0xC3, 1));
            if (addr.equals(THIS_PHONE) && f.u(20) == 2) musicConnected = f.u(19) == 1;
            else if (addr.equals(THIS_PHONE)) callsConnected = f.u(19) == 1;
            byte[] p = new byte[21];
            p[0] = 1; // OK
            System.arraycopy(f.data, 1, p, 1, 18);
            p[19] = f.data[19];
            p[20] = f.data[20];
            send(Frame.of(0x23, 0x05, 0x03, p));
            send(phoneStatus(0x05));
            return;
        }
        if (id == 0x34 && type == 0x01 && (d0 & 0x1F) <= 0x12 && java.util.Arrays.asList(0x00, 0x01, 0x02, 0x09, 0x0A, 0x12).contains(d0 & 0x1F)) {
            soundInfo(d0 & 0x1F, 0xE0);
            return;
        }
        if (id == 0x34) {
            int[] p = settings.get(String.format("%02X %02X", type, d0));
            if (p != null) send(Frame.of(0x35, type, 0xE0 | (d0 & 0x1F), p));
            return;
        }
        if (id == 0x22 && type != 0x01) {
            int[] p = new int[f.data.length - 1];
            for (int i = 1; i < f.data.length; i++) p[i - 1] = f.data[i];
            changes.put(String.format("%02X %02X", type, d0), p);
            // confirm like the stereo: a notification with the new value
            if (type == 0x09 && d0 == 0x00) { settings.put("09 80", new int[]{p[0] & 0xFF}); send(Frame.of(0x35, 0x09, 0x00, p[0] & 0xFF)); }
            if (type == 0x02 && d0 == 0x0B) { settings.put("02 8C", new int[]{p[0] & 0xFF}); send(Frame.of(0x35, 0x02, 0x0B, p[0] & 0xFF)); }
            return;
        }
        if (id == 0x22 && type == 0x01) {
            switch (d0) {
                case 0x00: eq = f.u(1); soundInfo(0x00, 0x00); break;
                case 0x01: for (int i = 0; i < 13; i++) bands[i] = f.data[2 + i]; soundInfo(0x00, 0x00); break;
                case 0x02: fader = f.data[1]; balance = f.data[2]; soundInfo(0x01, 0x00); break;
                case 0x03: sub = f.u(1); soundInfo(0x02, 0x00); break;
                case 0x0F: bass = f.u(1); soundInfo(0x09, 0x00); break;
                case 0x10: loudness = f.u(1); soundInfo(0x0A, 0x00); break;
                case 0x24: retriever = f.u(1); soundInfo(0x12, 0x00); break;
                default: break;
            }
            return;
        }
        if (id == 0x20 && type == 0x00 && d0 == 0x03) { // reading start/finish
            source = f.u(1) == 1 ? 15 : 7;
            send(status(0x00));
        }
    }

    // ---- the hands-free link: two paired phones, the second is the one running this session
    static final String OTHER_PHONE = "11:11:11:11:11:11", THIS_PHONE = "22:22:22:22:22:22";
    final List<String> phoneCommands = Collections.synchronizedList(new ArrayList<>());
    volatile boolean callsConnected = true, musicConnected = true, phoneLinkAllowed = true;

    Frame phoneStatus(int d0) {
        // the other phone stays connected for calls throughout, so the count never reaches 0 while it is there
        int phones = (otherPhoneConnected ? 1 : 0) + (callsConnected ? 1 : 0);
        return Frame.of(0x11, 0x02, d0, 0x01, 0, phoneLinkAllowed ? 0x03 : 0x00, phones << 2 | 1);
    }

    volatile boolean otherPhoneConnected;

    private Frame device(int idHi, int idLo, int index) throws IOException {
        boolean me = index == 2;
        byte[] addr = (me ? THIS_PHONE : OTHER_PHONE).getBytes("US-ASCII"), name = (me ? "My phone" : "Other phone").getBytes("US-ASCII");
        byte[] p = new byte[25 + name.length + 1];
        p[0] = (byte) idHi;
        p[1] = (byte) idLo;
        p[3] = (byte) index;
        System.arraycopy(addr, 0, p, 4, 17);
        p[22] = 0x03;                                                    // DATA[23]: supports calls and music
        p[23] = (byte) (me ? (musicConnected ? 0x04 : 0) | (callsConnected ? 1 : 0) : otherPhoneConnected ? 1 : 0); // DATA[24]: connected
        p[24] = (byte) (me ? 0x07 : 0);                                  // DATA[25]: this session
        System.arraycopy(name, 0, p, 25, name.length);
        return Frame.of(0x31, 0x01, 0xE3, p);
    }

    /** Device status; with sound, DATA[16] bit 1 opens the sound settings to the phone. */
    Frame status(int d0) {
        if (!sound) return Frame.of(0x11, 0x00, d0, 1, source, 0);
        int[] p = new int[17];
        p[0] = 1;
        p[1] = source;
        p[15] = soundFxOnly ? 0 : 0x02;            // DATA[16] bit 1: sound menu open
        p[16] = soundFxOnly ? 0x08 : 0;            // DATA[17] bit 3: Sound FX open
        return Frame.of(0x11, 0x00, d0, p);
    }

    /** A sound setting's info, as a reply (0xE0) or a notification after a change (0x00). */
    void soundInfo(int kind, int base) throws IOException {
        int d0 = base | kind;
        switch (kind) {
            case 0x00: {
                int[] p = new int[17];
                p[0] = eq; p[1] = 0; p[2] = -6; p[3] = 6;
                for (int i = 0; i < 13; i++) p[4 + i] = bands[i];
                send(Frame.of(0x35, 0x01, d0, p));
                break;
            }
            case 0x01: send(Frame.of(0x35, 0x01, d0, -7, 7, -7, 7, fader, balance)); break;
            case 0x02: send(Frame.of(0x35, 0x01, d0, sub)); break;
            case 0x09: send(Frame.of(0x35, 0x01, d0, 6, 0, 1, bass)); break;
            case 0x0A: send(Frame.of(0x35, 0x01, d0, loudness)); break;
            case 0x12: send(Frame.of(0x35, 0x01, d0, retriever)); break;
            default: break;
        }
    }

    /** Radio info, station name and signal, as the stereo sends them on the tuner. */
    void radio(boolean withName) throws IOException {
        long min = 87500, max = 108000;
        send(Frame.of(0x31, 0x00, 0x20, b(min, 3), b(min, 2), b(min, 1), b(min, 0), b(max, 3), b(max, 2), b(max, 1), b(max, 0),
                b(frequency, 3), b(frequency, 2), b(frequency, 1), b(frequency, 0), 1, band, 0x10, 0x01, 0, 1, 0));
        if (withName) {
            send(text(0, "KQED"));
            send(text(3, "Morning Edition"));
            send(Frame.of(0x11, 0x01, 0x00, 0, 0x45));
        }
    }

    private Frame text(int kind, String s) throws IOException {
        byte[] t = s.getBytes("US-ASCII");
        byte[] p = new byte[3 + t.length + 1];
        p[0] = 0;          // radio
        p[1] = (byte) kind;
        p[2] = 1;          // ASCII
        System.arraycopy(t, 0, p, 3, t.length);
        return Frame.of(0x31, 0x00, 0x00, p);
    }

    private static int b(long v, int byteIndex) {
        return (int) ((v >> (8 * byteIndex)) & 0xFF);
    }

    /** A button press as the stereo sends it. */
    void press(int code, boolean longPress) throws IOException {
        send(Frame.of(0x21, 0x00, 0x01, code, longPress ? 1 : 0));
    }
}
