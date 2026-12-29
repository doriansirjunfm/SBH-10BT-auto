package app.sphbuttons.crp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The stereo's other settings, as Smart Sync offers them: system, illumination, radio functions,
 * Sound FX, phone, speaker setup and more. One table entry per setting, decoded from Smart Sync's
 * OutgoingPacketBuilder (changes) and *SettingInfoPacketProcessor classes (values):
 * <ul>
 * <li>read: {@code 34 TT req} → reply {@code 35 TT (E0 | req & 1F)}; the stereo also sends
 * {@code 35 TT notif} after any change (no ack);</li>
 * <li>change: {@code 22 ST sd [prefix..., value]}.</li>
 * </ul>
 * The app asks for every setting once connected and shows only those the stereo answers.
 */
public final class StereoSettings {

    public enum Kind { SWITCH, CHOICE, LEVEL, ACTION }

    public static final String SOUND_FX = "Sound FX", SPEAKERS = "Sound and speakers", ILLUMINATION = "Illumination",
            RADIO = "Radio", SYSTEM = "System", PHONE = "Phone", INITIAL = "Initial settings", PARKING = "Parking sensor",
            NAVI = "Navigation voice";

    /** Groups in display order. */
    public static final String[] GROUPS = {SOUND_FX, SPEAKERS, ILLUMINATION, RADIO, SYSTEM, PHONE, INITIAL, PARKING, NAVI};

    public static final class Def {
        public final String id, group, title;
        public final Kind kind;
        final int reqType, reqD0, notifD0;    // read: 34 reqType reqD0; reply 35 reqType (E0|req&1F); notification 35 reqType notifD0
        final int setType, setD0;             // change: 22 setType setD0
        final int[] prefix;                    // bytes before the value in a change
        final int index;                       // where the value is in the reply (DATA index)
        int minIndex = -1, maxIndex = -1;      // LEVEL: where min / max are; else fixed range below
        int fixedMin, fixedMax;
        boolean signed;
        int needSource = -1;                   // reply DATA[1] must be this source (radio functions)
        public final int[] codes;              // CHOICE / ACTION choices
        public final String[] labels;
        int special;                           // 1 small car TA type, 2 small car TA seat, 3 live simulation

        Def(String id, String group, String title, Kind kind, int reqType, int reqD0, int notifD0, int setType, int setD0,
            int[] prefix, int index, int[] codes, String[] labels) {
            this.id = id;
            this.group = group;
            this.title = title;
            this.kind = kind;
            this.reqType = reqType;
            this.reqD0 = reqD0;
            this.notifD0 = notifD0;
            this.setType = setType;
            this.setD0 = setD0;
            this.prefix = prefix;
            this.index = index;
            this.codes = codes;
            this.labels = labels;
        }

        int replyD0() {
            return 0xE0 | (reqD0 & 0x1F);
        }

        public String label(int code) {
            if (codes != null) for (int i = 0; i < codes.length; i++) if (codes[i] == code) return labels[i];
            return String.valueOf(code);
        }
    }

    /** Current value of a setting, with its range for levels. */
    public static final class Value {
        public final int current, min, max;

        Value(int current, int min, int max) {
            this.current = current;
            this.min = min;
            this.max = max;
        }
    }

    public static final List<Def> ALL;
    private static final int[] NONE = new int[0];

    // ---------------------------------------------------------------- the table

    private static Def sw(String id, String group, String title, int reqType, int req, int notif, int setType, int setD0) {
        return new Def(id, group, title, Kind.SWITCH, reqType, req, notif, setType, setD0, NONE, 1, null, null);
    }

    private static Def choice(String id, String group, String title, int reqType, int req, int notif, int setType, int setD0, String options) {
        String[] parts = options.split(",");
        int[] codes = new int[parts.length];
        String[] labels = new String[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String[] kv = parts[i].split("=", 2);
            codes[i] = Integer.parseInt(kv[0].trim());
            labels[i] = kv[1].trim();
        }
        return new Def(id, group, title, Kind.CHOICE, reqType, req, notif, setType, setD0, NONE, 1, codes, labels);
    }

    private static Def level(String id, String group, String title, int reqType, int req, int notif, int setType, int setD0,
                             int index, int minIndex, int maxIndex, boolean signed) {
        Def d = new Def(id, group, title, Kind.LEVEL, reqType, req, notif, setType, setD0, NONE, index, null, null);
        d.minIndex = minIndex;
        d.maxIndex = maxIndex;
        d.signed = signed;
        return d;
    }

    private static Def prefixed(Def d, int... prefix) {
        Def p = new Def(d.id, d.group, d.title, d.kind, d.reqType, d.reqD0, d.notifD0, d.setType, d.setD0, prefix, d.index, d.codes, d.labels);
        p.minIndex = d.minIndex;
        p.maxIndex = d.maxIndex;
        p.signed = d.signed;
        p.needSource = d.needSource;
        p.special = d.special;
        return p;
    }

    private static Def at(Def d, int index) {
        Def p = new Def(d.id, d.group, d.title, d.kind, d.reqType, d.reqD0, d.notifD0, d.setType, d.setD0, d.prefix, index, d.codes, d.labels);
        p.minIndex = d.minIndex;
        p.maxIndex = d.maxIndex;
        p.signed = d.signed;
        p.needSource = d.needSource;
        p.special = d.special;
        return p;
    }

    private static Def radio(Def d, int functionType) {
        Def p = prefixed(d, CrpSession.SOURCE_RADIO, functionType);
        p.needSource = CrpSession.SOURCE_RADIO;
        return p;
    }

    private static final String COLORS = "0=White,1=Red,2=Amber,3=Orange,4=Yellow,5=Pure green,6=Green,7=Turquoise,8=Light blue,9=Blue,10=Purple,11=Pink,12=Scan (cycle)";
    private static final String COLORS_OFF = "0=Off,1=White,2=Red,3=Amber,4=Orange,5=Yellow,6=Pure green,7=Green,8=Turquoise,9=Light blue,10=Blue,11=Purple,12=Pink";

    static {
        List<Def> a = new ArrayList<>();
        // Sound FX (smartphone receivers): 34 09 8n / 35 09 0n / 22 09 0n
        a.add(choice("super_todoroki", SOUND_FX, "Super Todoroki (bass)", 0x09, 0x80, 0x00, 0x09, 0x00, "0=Off,1=Low,2=High,3=Max"));
        Def ta = choice("small_car_ta", SOUND_FX, "Small car time alignment", 0x09, 0x81, 0x01, 0x09, 0x01,
                "0=Off,1=Compact,2=Standard,3=Intermediate,4=SUV & premium");
        ta.special = 1;
        a.add(ta);
        Def seat = at(choice("small_car_ta_seat", SOUND_FX, "Time alignment for", 0x09, 0x81, 0x01, 0x09, 0x01, "0=Left seat,1=Right seat"), 2);
        seat.special = 2;
        a.add(seat);
        Def live = choice("live_simulation", SOUND_FX, "Live simulation (sound field)", 0x09, 0x82, 0x02, 0x09, 0x02,
                "0=Off,1=Club,2=Cafe,5=Concert hall,6=Open air");
        live.special = 3;
        a.add(live);
        a.add(sw("karaoke", SOUND_FX, "Karaoke", 0x09, 0x83, 0x03, 0x09, 0x03));
        a.add(level("mic_volume", SOUND_FX, "Karaoke mic volume", 0x09, 0x84, 0x04, 0x09, 0x04, 3, 1, 2, false));
        a.add(sw("vocal_cancel", SOUND_FX, "Vocal cancel", 0x09, 0x85, 0x05, 0x09, 0x05));

        // Sound and speakers (the ones not on the main sound page): 34 01 8n / 35 01 0n / 22 01 xx
        a.add(choice("subwoofer_phase", SPEAKERS, "Subwoofer phase", 0x01, 0x83, 0x03, 0x01, 0x04, "0=Normal,1=Reverse"));
        a.add(choice("listening_position", SPEAKERS, "Listening position", 0x01, 0x86, 0x06, 0x01, 0x09,
                "0=Off,1=Front left,2=Front right,3=Front,4=All"));
        a.add(choice("time_alignment", SPEAKERS, "Time alignment", 0x01, 0x87, 0x07, 0x01, 0x0A, "0=Initial,1=Auto TA,2=Custom,3=Off"));
        a.add(choice("auto_eq", SPEAKERS, "Auto EQ correction", 0x01, 0x88, 0x08, 0x01, 0x0C, "0=Off,1=On"));
        a.add(choice("alc", SPEAKERS, "Auto level control (ALC)", 0x01, 0x8B, 0x0B, 0x01, 0x11, "0=Off,1=Mode 1,2=Mode 2"));
        a.add(level("sla", SPEAKERS, "Source level adjuster", 0x01, 0x8C, 0x0C, 0x01, 0x12, 3, 2, 1, true));
        a.add(choice("beat_blaster", SPEAKERS, "Beat blaster", 0x01, 0x90, 0x10, 0x01, 0x20, "0=Off,1=Low,2=High"));
        a.add(level("eq_level", SPEAKERS, "Equalizer level", 0x01, 0x91, 0x11, 0x01, 0x21, 3, 2, 1, false));
        String[] speakers = {"Front left speaker", "Front right speaker", "Rear left speaker", "Rear right speaker", "Subwoofer level"};
        for (int i = 0; i < 5; i++) {
            a.add(prefixed(level("speaker_" + i, SPEAKERS, speakers[i], 0x01, 0x84, 0x04, 0x01, 0x05, 3 + i, 2, 1, true), i));
        }

        // Illumination: 34 02 8n / 35 02 xx / 22 02 xx
        a.add(choice("common_color", ILLUMINATION, "Key and display colour", 0x02, 0x8C, 0x0B, 0x02, 0x0B, COLORS));
        a.add(prefixed(choice("key_color", ILLUMINATION, "Key colour", 0x02, 0x80, 0x00, 0x02, 0x00, COLORS), 0));
        a.add(prefixed(choice("disp_color", ILLUMINATION, "Display colour", 0x02, 0x81, 0x01, 0x02, 0x00, COLORS), 1));
        a.add(choice("sph_phone_color", ILLUMINATION, "Colour for phone calls", 0x02, 0x8B, 0x0A, 0x02, 0x0A, COLORS_OFF));
        a.add(choice("message_color", ILLUMINATION, "Colour for new messages", 0x02, 0x8E, 0x0D, 0x02, 0x0D, COLORS_OFF));
        a.add(choice("phone_color", ILLUMINATION, "Phone call flashing", 0x02, 0x86, 0x05, 0x02, 0x05,
                "0=Flashing,1=Pattern 1,2=Pattern 2,3=Pattern 3,4=Pattern 4,5=Pattern 5,6=Pattern 6,7=Off"));
        a.add(choice("dimmer", ILLUMINATION, "Dimmer", 0x02, 0x84, 0x03, 0x02, 0x02, "0=With headlights,1=With the clock,2=On,3=Off,4=Manual"));
        a.add(level("brightness", ILLUMINATION, "Brightness", 0x02, 0x85, 0x04, 0x02, 0x04, 3, 1, 2, false));
        a.add(prefixed(level("key_brightness", ILLUMINATION, "Key brightness", 0x02, 0x88, 0x07, 0x02, 0x07, 3, 1, 2, false), 0));
        a.add(prefixed(level("display_brightness", ILLUMINATION, "Display brightness", 0x02, 0x89, 0x08, 0x02, 0x07, 3, 1, 2, false), 1));
        a.add(sw("illumination_effect", ILLUMINATION, "Illumination effect", 0x02, 0x87, 0x06, 0x02, 0x06));
        a.add(sw("level_meter_linked", ILLUMINATION, "Light follows the music level", 0x02, 0x8A, 0x09, 0x02, 0x09));

        // Radio functions: 34 04 80 → 35 04 E0 [source, BSM, local, FM tuner, REG, TA, AF, news, alarm, PCH]; 22 04 00 [source, type, value]
        a.add(at(radio(choice("radio_local", RADIO, "Local seek (strong stations only)", 0x04, 0x80, 0x00, 0x04, 0x00,
                "0=Off,1=Level 1,2=Level 2,3=Level 3,4=Level 4"), 1), 3));
        a.add(at(radio(choice("radio_fm_tuner", RADIO, "FM sound", 0x04, 0x80, 0x00, 0x04, 0x00, "0=Music,1=Standard,2=Talk"), 2), 4));
        a.add(at(radio(sw("radio_reg", RADIO, "Regional (stay on regional programmes)", 0x04, 0x80, 0x00, 0x04, 0x00), 3), 5));
        a.add(at(radio(sw("radio_ta", RADIO, "Traffic announcements (TA)", 0x04, 0x80, 0x00, 0x04, 0x00), 4), 6));
        a.add(at(radio(sw("radio_af", RADIO, "Alternative frequencies (AF)", 0x04, 0x80, 0x00, 0x04, 0x00), 5), 7));
        a.add(at(radio(sw("radio_news", RADIO, "News interruption", 0x04, 0x80, 0x00, 0x04, 0x00), 6), 8));
        a.add(at(radio(sw("radio_alarm", RADIO, "Emergency alarm", 0x04, 0x80, 0x00, 0x04, 0x00), 7), 9));
        a.add(at(radio(choice("radio_pch", RADIO, "Knob/arrow keys tune by", 0x04, 0x80, 0x00, 0x04, 0x00, "0=Manual frequency,1=Preset channel"), 8), 10));
        Def bsm = radio(new Def("radio_bsm", RADIO, "Store the strongest stations as presets (BSM)", Kind.ACTION, 0x04, 0x80, 0x00,
                0x04, 0x00, NONE, 2, new int[]{1}, new String[]{"Start"}), 0);
        a.add(bsm);
        a.add(radio(new Def("radio_pty", RADIO, "Search by programme type (PTY)", Kind.ACTION, 0x04, 0x80, 0x00, 0x04, 0x00, NONE, 1,
                new int[]{0, 1, 2, 3}, new String[]{"News and info", "Popular", "Classics", "Others"}), 9));

        // System: 34 00 8n / 35 00 0n / 22 00 0n
        a.add(sw("beep", SYSTEM, "Beep tone", 0x00, 0x80, 0x00, 0x00, 0x00));
        a.add(choice("att_mute", SYSTEM, "Phone calls and mute", 0x00, 0x81, 0x01, 0x00, 0x01, "0=Mute,1=Attenuate"));
        a.add(sw("demo", SYSTEM, "Demo mode", 0x00, 0x82, 0x02, 0x00, 0x02));
        a.add(sw("power_save", SYSTEM, "Power save", 0x00, 0x83, 0x03, 0x00, 0x03));
        a.add(sw("bt_audio", SYSTEM, "Bluetooth audio source", 0x00, 0x84, 0x04, 0x00, 0x04));
        a.add(sw("pandora", SYSTEM, "Pandora source", 0x00, 0x85, 0x05, 0x00, 0x05));
        a.add(sw("spotify", SYSTEM, "Spotify source", 0x00, 0x86, 0x06, 0x00, 0x06));
        a.add(sw("aux", SYSTEM, "AUX source", 0x00, 0x87, 0x07, 0x00, 0x07));
        a.add(sw("app_auto_start", SYSTEM, "Start the phone app automatically", 0x00, 0x88, 0x08, 0x00, 0x08));
        a.add(sw("usb_auto", SYSTEM, "USB auto", 0x00, 0x89, 0x09, 0x00, 0x09));
        a.add(choice("steering_remote", SYSTEM, "Steering wheel remote", 0x00, 0x8A, 0x0A, 0x00, 0x0A,
                "0=Off,1=Pioneer,2=Toyota,3=Honda,4=Suzuki,5=Subaru 1,6=Subaru 2,7=Subaru 3,8=Subaru 4,9=Mazda,"
                        + "10=Nissan 1,11=Nissan 2,12=Nissan 3,13=Nissan 4,14=Mitsubishi,15=Hyundai,16=Daihatsu"));
        a.add(sw("auto_pi", SYSTEM, "Auto PI (follow the station)", 0x00, 0x8B, 0x0B, 0x00, 0x0B));
        a.add(sw("display_off", SYSTEM, "Display off", 0x00, 0x8C, 0x0C, 0x00, 0x0C));
        a.add(choice("distance_unit", SYSTEM, "Distance unit", 0x00, 0x8D, 0x0D, 0x00, 0x0D, "0=Feet and miles,1=Metres and kilometres"));

        // Phone: 34 08 8n / 35 08 0n / 22 05 04-05
        a.add(sw("auto_answer", PHONE, "Answer calls automatically", 0x08, 0x80, 0x00, 0x05, 0x04));
        a.add(sw("auto_pairing", PHONE, "Pair automatically", 0x08, 0x81, 0x01, 0x05, 0x05));

        // Initial settings: 34 07 8n / 35 07 0n / 22 08 0n
        a.add(choice("fm_step", INITIAL, "FM tuning step", 0x07, 0x80, 0x00, 0x08, 0x00, "0=50 kHz,1=100 kHz"));
        a.add(choice("am_step", INITIAL, "AM tuning step", 0x07, 0x81, 0x01, 0x08, 0x01, "0=9 kHz,1=10 kHz"));
        a.add(choice("rear_preout", INITIAL, "Rear and pre-out", 0x07, 0x82, 0x02, 0x08, 0x02,
                "0=Rear / rear,1=Rear / subwoofer,2=Subwoofer / subwoofer"));
        a.add(choice("rear_output", INITIAL, "Rear output", 0x07, 0x83, 0x03, 0x08, 0x03, "0=Rear speakers,1=Subwoofer"));
        a.add(choice("menu_language", INITIAL, "Menu language", 0x07, 0x84, 0x04, 0x08, 0x04,
                "0=English,1=Brazilian Portuguese,2=Russian,3=Turkish,4=French,5=German,6=Spanish (South America),7=French (Canada)"));
        a.add(sw("dab_antenna", INITIAL, "DAB antenna power", 0x07, 0x85, 0x05, 0x08, 0x05));

        // Parking sensor and navigation voice (other Pioneer models)
        a.add(sw("parking_sensor", PARKING, "Parking sensor", 0x05, 0x80, 0x00, 0x06, 0x00));
        a.add(level("alarm_volume", PARKING, "Alarm volume", 0x05, 0x82, 0x02, 0x06, 0x02, 3, 1, 2, false));
        a.add(sw("navi_voice", NAVI, "Navigation voice guidance", 0x06, 0x80, 0x00, 0x07, 0x00));
        a.add(choice("navi_voice_volume", NAVI, "Navigation voice volume", 0x06, 0x81, 0x01, 0x07, 0x01,
                "0=Minimum,1=Small,2=Medium,3=Large,4=Maximum"));
        ALL = Collections.unmodifiableList(a);
    }

    // ---------------------------------------------------------------- state

    private final Map<String, Value> values = new ConcurrentHashMap<>();

    public Value value(String id) {
        return values.get(id);
    }

    /** Whether the stereo has answered for any setting of this group. */
    public boolean hasGroup(String group) {
        return groupAnswered(group);
    }

    private boolean groupAnswered(String group) {
        for (Def d : ALL) if (d.group.equals(group) && d.kind != Kind.ACTION && values.containsKey(d.id)) return true;
        return false;
    }

    /** The settings to show: those the stereo answered, and a group's actions once the group answered. */
    public List<Def> shown(String group) {
        List<Def> out = new ArrayList<>();
        boolean answered = groupAnswered(group);
        for (Def d : ALL) {
            if (!d.group.equals(group)) continue;
            if (d.kind == Kind.ACTION ? answered : values.containsKey(d.id)) out.add(d);
        }
        return out;
    }

    public int answeredCount() {
        return values.size();
    }

    /** The read requests, once each: {type, d0}. */
    static List<int[]> requests() {
        Map<Integer, int[]> unique = new LinkedHashMap<>();
        for (Def d : ALL) unique.putIfAbsent((d.reqType << 8) | d.reqD0, new int[]{d.reqType, d.reqD0});
        return new ArrayList<>(unique.values());
    }

    /** Takes a reply or notification from the stereo. Returns true if it was one of these settings. */
    boolean handle(Frame f) {
        if (f.id != 0x35) return false;
        boolean any = false;
        for (Def d : ALL) {
            if (f.type != d.reqType || d.kind == Kind.ACTION) continue;
            if (f.d0() != d.replyD0() && f.d0() != d.notifD0) continue;
            byte[] data = f.data;
            if (d.needSource >= 0 && (data.length < 2 || (data[1] & 0xFF) != d.needSource)) continue;
            if (d.index >= data.length) continue;
            int v = d.signed ? data[d.index] : data[d.index] & 0xFF;
            int min = 0, max = 1;
            if (d.kind == Kind.LEVEL) {
                if (d.minIndex < 0 || d.maxIndex < 0 || Math.max(d.minIndex, d.maxIndex) >= data.length) continue;
                min = d.signed ? data[d.minIndex] : data[d.minIndex] & 0xFF;
                max = d.signed ? data[d.maxIndex] : data[d.maxIndex] & 0xFF;
                if (min > max) { int t = min; min = max; max = t; }
            }
            values.put(d.id, new Value(v, min, max));
            any = true;
        }
        return any;
    }

    /** The packet that changes a setting to {@code value}. */
    Frame changeFrame(Def d, int value) {
        int[] payload;
        if (d.special == 1 || d.special == 2) {
            // small car time alignment: [type, seat, 4 step values for that seat]
            Value t = values.get("small_car_ta"), s = values.get("small_car_ta_seat");
            int type = d.special == 1 ? value : t == null ? 0 : t.current;
            int seat = d.special == 2 ? value : s == null ? 0 : s.current;
            int[] steps = smallCarSteps(type, seat);
            payload = new int[]{type, seat, steps[0], steps[1], steps[2], steps[3]};
        } else if (d.special == 3) {
            payload = new int[]{value, 0};                                  // live simulation: sound field, no effect
        } else {
            payload = new int[d.prefix.length + 1];
            System.arraycopy(d.prefix, 0, payload, 0, d.prefix.length);
            payload[d.prefix.length] = value;
        }
        for (int i = 0; i < payload.length; i++) payload[i] &= 0xFF;
        return Frame.of(0x22, d.setType, d.setD0, payload);
    }

    /** Smart Sync's SmallCarTaSettingType step values (left seat, right seat). */
    static int[] smallCarSteps(int type, int seat) {
        int[][] left = {{0, 0, 0, 0}, {46, 59, 41, 52}, {48, 62, 42, 56}, {50, 66, 42, 60}, {52, 70, 42, 63}};
        int[][] right = {{0, 0, 0, 0}, {59, 46, 52, 41}, {62, 48, 56, 42}, {66, 50, 60, 42}, {70, 52, 63, 42}};
        int t = Math.max(0, Math.min(4, type));
        return seat == 1 ? right[t] : left[t];
    }

    /** Applies a change locally until the stereo confirms it. */
    void remember(Def d, int value) {
        Value old = values.get(d.id);
        if (d.kind != Kind.ACTION) values.put(d.id, new Value(value, old == null ? 0 : old.min, old == null ? 1 : old.max));
    }

    public static Def find(String id) {
        for (Def d : ALL) if (d.id.equals(id)) return d;
        return null;
    }
}
