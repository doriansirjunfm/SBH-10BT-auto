package app.sphbuttons.crp;

/**
 * The stereo's hands-free link to this phone, separate from its music link. Smart Sync's Bluetooth
 * screen can tell the stereo to connect or disconnect either one ({@code 22 05 03}). With the phone
 * link off, calls stay on the phone (its microphone and loudspeaker) while music, this app's
 * connection and the stereo's buttons carry on. Android routes a phone call's sound and microphone to
 * the same device (it makes an exception only for hearing aids), so the app can't put only the sound
 * on the stereo. Smart Sync's "microphone" setting was for voice recognition, not for calls.
 */
public final class PhoneLink {
    /** One entry of the stereo's device list ({@code 31 01 E3}). */
    static final class Device {
        final String address, name;
        final boolean phoneConnected, audioConnected, thisPhone;

        Device(String address, String name, boolean phoneConnected, boolean audioConnected, boolean thisPhone) {
            this.address = address;
            this.name = name;
            this.phoneConnected = phoneConnected;
            this.audioConnected = audioConnected;
            this.thisPhone = thisPhone;
        }

        /** DATA: [1-2] request id, [3-4] index, [5..22] address, [24] connected, [25] flags, [26..] name. */
        static Device parse(byte[] d) {
            if (d.length < 27) return null;
            return new Device(ascii(d, 5), ascii(d, 26), (d[24] & 0x03) != 0, (d[24] & 0x04) != 0, (d[25] & 0x01) != 0);
        }
    }

    /** Which link a command changes: calls only, or music only. Never 0 (both). */
    public static final int CALLS = 1, MUSIC = 2;

    /** The stereo accepts connect/disconnect requests for phone links now. */
    volatile boolean allowed;
    /** The stereo accepts connect/disconnect requests for music links now. */
    volatile boolean musicAllowed;
    /** Hands-free phones connected: 0 none, 1 some, 2 full; -1 not reported. */
    volatile int handsFree = -1;
    /** Result of the last request: -1 none yet, 0 refused, 1 done. */
    volatile int lastResult = -1;
    /** In plain words, for settings and the log. */
    public volatile String status = "";
    /** The same for the music link. */
    public volatile String musicStatus = "";

    public int handsFreePhones() {
        return handsFree;
    }

    void parseStatus(byte[] d) {
        if (d.length < 5) return;
        allowed = (d[3] & 0x01) != 0;
        musicAllowed = (d[3] & 0x02) != 0;
        handsFree = (d[4] >> 2) & 0x03;
    }

    boolean handle(Frame f) {
        if (f.id == 0x11 && f.type == 0x02 && (f.d0() == 0x05 || f.d0() == 0xE5)) { // PHONE_SETTING_STATUS
            parseStatus(f.data);
            return true;
        }
        if (f.id == 0x23 && f.type == 0x05 && f.d0() == 0x03) {                     // PHONE_SERVICE_CONNECT_COMPLETE
            if (f.data.length >= 2) lastResult = f.data[1] & 0xFF;
            return true;
        }
        return false;
    }

    /** PHONE_SERVICE_CONNECT_COMMAND: [address (17 characters and a 0), 0 disconnect / 1 connect, 1 = phone only]. */
    static Frame command(String address, boolean connect) {
        return command(address, connect, CALLS);
    }

    /**
     * The same for either link. The music link is only ever connected from here, never disconnected
     * (that would stop the music and could take this app's connection with it).
     */
    static Frame command(String address, boolean connect, int which) {
        if (address.length() != 17) throw new IllegalArgumentException("not a Bluetooth address");
        if (which != CALLS && which != MUSIC) throw new IllegalArgumentException("calls or music");
        if (which == MUSIC && !connect) throw new IllegalArgumentException("the music link is never disconnected");
        int[] p = new int[20];
        for (int i = 0; i < 17; i++) p[i] = address.charAt(i);
        p[18] = connect ? 1 : 0;
        p[19] = which; // never 0 (both links); 2 (music) only to connect it
        return Frame.of(0x22, 0x05, 0x03, p);
    }

    private static String ascii(byte[] d, int at) {
        int end = at;
        while (end < d.length && d[end] != 0) end++;
        return new String(d, at, end - at, java.nio.charset.StandardCharsets.UTF_8);
    }
}
