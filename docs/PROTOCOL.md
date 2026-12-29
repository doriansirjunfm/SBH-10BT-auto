# SPH-10BT phone protocol ("Car Remote Protocol")

Notes from decompiling Smart Sync (package `jp.pioneer.carsync`, code in `jp.pioneer.carsync.infrastructure.crp`).
Not yet checked against real traffic from the stereo.

## Connection

- Bluetooth classic RFCOMM (serial).
- **The phone is the server.** It publishes the service record `CarRemoteProtocol` with UUID
  `87301616-C0F8-48BB-AA38-5D79FAF3DE92`, and the stereo connects to it.
- During setup, Smart Sync also connects to the stereo's own service UUID
  `88b78d2a-13ec-4dbc-bab8-15d3c46533db`, apparently to prompt the stereo to connect back.
- Smart Sync also supports USB and a TCP debug port (12399), not used here.

## Framing

```
9F 02  ID TYPE D0 DATA... CHECKSUM  9F 03
```

- `9F 02` starts a frame and `9F 03` ends it.
- Between those markers, every `9F` byte is sent twice (`9F 9F`).
- `CHECKSUM` = ID xor TYPE xor every data byte, D0 included.
- ID, TYPE and D0 together name the packet. Requests from the phone use D0 `0x80`+, and the replies to them
  use D0 `0xE0`+. Notifications use D0 `0x00`+, and acknowledgments use D0 `0xC0`+. A reply's ID is usually the
  request's ID + 1.
- Simple replies are `[D0, 01]` for OK or `[D0, 00]` for refused.

## Handshake (phone → stereo, each one waits for its reply)

| Step | Sent | Reply |
|---|---|---|
| Start auth | `00 00 [00]` | `01 00 [C0 01]` |
| Class ID | `00 01 [80]` | `01 01 [E0 class]` with class 0x10 = DEH, 0x11 = SPH, 0x20 = marine |
| Protocol version | `00 02 [80]` | `01 02 [E0 major (minor)]` |
| Agree version | `00 02 [00 major (minor)]`, minor only for 3.0 and newer | `01 02 [C0 01]` |
| End auth | `00 00 [01]` | `01 00 [C1 01]` |
| Start comm | `00 10 [00]` | `01 10 [C0 01]` |
| Start device spec | `00 11 [00]` | `01 11 [C0 01]` |
| Device spec | `02 00 [80]` | `03 00 [E0 ...]` |
| Device status | `10 00 [80]` | `11 00 [E0 ...]` |
| Model name | `02 01 [80]` | `03 01 [E0 dest charset text 00]` |
| Bluetooth address | `02 01 [81]` | `03 01 [E1 ...]` |
| Firmware (4.1 only) | `02 01 [83]` | `03 01 [E3 ...]` |
| End device spec | `00 11 [01]` | `01 11 [C1 01]` |
| Start phone spec | `00 12 [00]` | `01 12 [C0 01]` |
| Phone spec | `04 00 [00 01 00 00]` | `05 00 [C0 01]` |
| Phone status | `12 00 [00 status 00 00 00 00]` | `13 00 [C0 01]` |
| Time | `04 01 [00 h m s day month yearHi yearLo]` | `05 01 [C0 01]` |
| End phone spec | `00 12 [01]` | `01 12 [C1 01]` |
| End comm | `00 10 [01]` | `01 10 [C1 01]` |
| Start session | `00 20 [00]` | `01 20 [C0 01]` |

Versions Smart Sync accepts: 4.1, 4.0, 3.0, 2. If the stereo reports anything else, it uses 4.0.
Each request is tried 3 times, waiting 3 seconds for each try. If a reply is "refused", the phone sends
`00 30 [00 replyID replyTYPE]` and closes the connection.

There is no encryption or key exchange.

## Keeping the session alive

- The phone sends its status `12 00 [00 status 00 00 00 00]` every 5 seconds.
  The status byte is `shuffle<<5 | repeat<<3 | playback`.
- Smart Sync closes the connection if nothing arrives from the stereo for 15 seconds.
- `13 00 [80]` from the stereo asks for the phone's status. The phone answers `12 00 [E0 status ...]`.
- About 30 status notifications from the stereo must be acknowledged with `ID-1, TYPE, [D0+0xC0]`.
  For example, USB status `11 01 [12 ...]` is acknowledged with `10 01 [D2]`.
  The full list is in `PacketNames.ACKS`.
- `21 F0 [00 ..]` means the stereo is disconnecting. The phone acknowledges with `20 F0 [C0]`.

## Button events (stereo → phone, no reply needed)

| Packet | Meaning |
|---|---|
| `21 00 [01 code status]` | Control button. Codes: 0 Back, 1 Music, 2 Navi, 3 Phone, 5 Mail, 6 Voice, 7 App (status 1 = AV). Status 1 = long press. |
| `21 00 [00 action count]` | Knob. Actions: 0 push, 1 clockwise, 2 counter-clockwise. |
| `21 01 [00 code]` | Media. Codes: 0 play/pause, 1 play, 2 pause, 3 next, 4 previous, 5 fast-forward, 6 rewind, 7 repeat, 8 shuffle. |
| `21 02 [00 charset text 00]` | The stereo asks the phone to start an app. |

## Stereo state

- **Device spec reply** `03 00 [E0 ...]`: byte 3 is the longest text the display takes; bytes 4 and 5 are the
  supported sources. In byte 4, bit n means source n (0 radio ... 7 Bluetooth audio). In byte 5, bit n means
  source 8+n (8 phone, 9 off, 10 Pandora, 11 Spotify, 12 App, 13 iPod, 14 traffic).
- **Device status** `11 00 [E0 ...]` (reply) and `11 00 [00 ...]` (sent by the stereo on any change, no ack):
  byte 2 is the current source. Protocol 4.1 adds the volume (byte 24) and maximum volume (byte 23).
- Source codes: 0 radio, 1 DAB, 2 SiriusXM, 3 HD Radio, 4 CD, 5 USB, 6 AUX, 7 Bluetooth audio, 8 phone, 9 off,
  10 Pandora, 11 Spotify, 12 App, 13 iPod, 14 traffic info, 15 speech (TTS), 16 voice.

## Commands the phone sends

| Command | Packet | Notes |
|---|---|---|
| Switch source | `20 00 [01 source]` | |
| Song details | `32 00 [00 0C field text... 00]` | Field: 0 title, 1 artist, 2 album, 3 genre. UTF-8, cut to the display's length. Smart Sync sends these only while the source is App (12), and sends "APP" instead of the real details for other apps' music. |
| Track time | `32 00 [10 0C durHi durLo posHi posLo]` | Seconds. |
| New message | `20 00 [04]` | Protocol 4 and newer. |
| Reading aloud | `20 00 [03 1]` start, `20 00 [03 0]` finish | Protocol 4 and newer. The stereo switches to its speech source (15) while the phone speaks, then back. Smart Sync speaks with audio usage "assistant". |
| Phone call | `20 00 [07 ...]` | Not used. |

## Sound settings (decoded from Smart Sync's packet handlers; used since 0.9)

Indexes count DATA from D0 = DATA[0]. All multi-byte numbers are big-endian; levels are signed bytes.

- **Which exist** (device spec reply): DATA[12] bit 1 = sound settings for the phone at all. DATA[14]: bit 0 equalizer,
  1 fader, 2 balance, 3 subwoofer, 4 subwoofer phase, 5 speaker level, 6 crossover, 7 listening position.
  DATA[15]: 0 time alignment, 1 auto EQ, 2 save, 3 load, 4 bass booster, 5 loudness, 6 ALC, 7 SLA.
  DATA[16] bit 3 sound retriever (protocol 4). DATA[18] bits 1-2: preset set (0 other, 1 Brazil, 2 India).
  DATA[8] bit 0: preset keys 1-6.
- **Open now** (device status): DATA[16] bit 1 (the sound menu). Smart Sync reads all sound settings only while
  this is set.
- **Sound FX** (smartphone receivers such as the SPH-10BT): spec DATA[13] bit 3, open now in status DATA[17]
  bit 3 (protocol 4). Smart Sync's equalizer screen for these uses Sound FX: it only needs the equalizer bit
  of the spec and of the audio setting status, and sends the same `22 01 00` / `22 01 01` changes. On the
  user's SPH-10BT, the sound menu bit is not set but Smart Sync still changes the EQ.
- **Audio setting status** `10 02 81` → `11 02 E1` (also sent as `11 02 01`, acked `10 02 C1`): DATA[1], DATA[2]
  repeat the bits of spec DATA[14], DATA[15] for what is open right now.
- **Read** `34 01 xx` → `35 01 (E0|xx)`; the stereo also sends `35 01 xx` after any change (no ack):

| Setting | Request | Reply DATA | Change |
|---|---|---|---|
| Equalizer | `34 01 80` | [1] preset, [2] special, [3] min, [4] max, [5..17] 13 bands | `22 01 00 [preset]` (protocol 4) |
| Custom EQ bands | | | `22 01 01 [0 custom1 / 1 custom2, 13 bands]` |
| Fader / balance | `34 01 81` | [1] fader min, [2] max, [3] balance min, [4] max, [5] fader, [6] balance | `22 01 02 [fader balance]` |
| Subwoofer | `34 01 82` | [1] 0 off / 1 on | `22 01 03 [on]` |
| Bass booster | `34 01 89` | [1] max, [2] min, [3] step, [4] level | `22 01 0F [level]` |
| Loudness | `34 01 8A` | [1] 0 off, 1 low, 2 mid, 3 high | `22 01 10 [level]` |
| Sound retriever | `34 01 92` | [1] 0 off, 1 mode 1, 2 mode 2 | `22 01 24 [mode]` |

Equalizer presets: 0 super bass, 1 powerful, 2 natural, 3 vocal, 10 flat, 11 custom 1, 12 custom 2, 15 vivid,
16 dynamic (others are regional). The "other" set is super bass, powerful, dynamic, natural, vocal, vivid,
custom 1, custom 2, flat. The 13 band labels (50 Hz ... 12.5 kHz) are assumed, not read from the stereo.

## All other settings (Smart Sync's settings screens; used since 0.10)

Read `34 TT req` → reply `35 TT (E0 | req & 1F)`; after a change the stereo sends `35 TT notif` (no ack).
Change `22 ST sd [prefix..., value]`. The full table (about 70 settings, with value positions, ranges and option
codes) is `app/src/main/java/app/sphbuttons/crp/StereoSettings.java`. Groups and their packet types:

| Group | Read type | Change type | Examples |
|---|---|---|---|
| System | `34 00 80-8D` | `22 00 00-0D` | beep, mute/attenuate, power save, BT audio, AUX, app auto start, steering remote, display off, distance unit |
| Sound and speakers | `34 01 83-91` | `22 01 04-21` | subwoofer phase, listening position, time alignment, auto EQ, ALC, SLA, beat blaster, speaker levels `[speaker, level]` |
| Illumination | `34 02 80-8E` | `22 02 00-0D` | colour (key/display `[target, colour]`, common), phone and message colours, dimmer, brightness `[min, max, current]` |
| Radio functions | `34 04 80` → `[source, BSM, local, FM, REG, TA, AF, news, alarm, PCH]` | `22 04 00 [source, function, value]` | local 0-4, FM music/standard/talk, TA, AF, BSM (function 0), PTY search (function 9) |
| Parking sensor | `34 05 8x` | `22 06 0x` | |
| Navigation voice | `34 06 8x` | `22 07 0x` | |
| Initial | `34 07 80-85` | `22 08 00-05` | FM/AM step, rear output, menu language, DAB antenna |
| Phone | `34 08 80-81` | `22 05 04-05` | auto answer, auto pairing |
| Sound FX | `34 09 80-85` | `22 09 00-05` | Super Todoroki 0-3, small car TA `[type, seat, 4 steps]`, live simulation `[field, effect]`, karaoke, mic volume, vocal cancel |

Notification d0s mostly equal `req & 1F`; illumination's are one lower from dimmer on (dimmer 03, brightness 04 ...).

## The stereo's phone-call link (used since 0.11)

The stereo keeps separate links to a phone for calls (HFP) and music (A2DP), and can switch the call link alone.
Protocol 3 and newer. Decoded from Smart Sync's Bluetooth screen; not yet confirmed on a real SPH-10BT.

1. `10 02 85` → `11 02 E5` (also sent as notification `11 02 05`, acked `10 02 C5`): [3] bit 0 phone link changes
   allowed, bit 1 music link changes allowed; [4] bits 2-3 phones connected for calls (0 none, 1 some, 2 full).
2. `30 01 82 [0, 0]` → `31 01 E2`: [3..4] number of paired devices.
3. `30 01 83 [request id (2), 0, 0, index from 1 (2)]` → `31 01 E3`: [5..22] Bluetooth address (text, 0-ended),
   [23] supports bit 0 calls, bit 1 music; [24] connected bits 0-1 calls, bit 2 music;
   [25] bit 0 **this phone (the one running this session)**, bit 1 last music device, bit 2 music in focus; [26..] name.
4. `22 05 03 [address (18), 0 disconnect / 1 connect, 1 calls / 2 music / 0 both]` → `23 05 C3`, then the result
   `23 05 03 [1] 1 done / 0 refused` (acked `22 05 C3`).

Since 0.12 the app also uses `2 music` with `1 connect` (never disconnect) for the Connect button next to a missing
music link; it checks [3] bit 1 first. Before the app's own connection is up none of this is reachable, so the app
then asks Android (hidden `connect()` on the A2DP / hands-free proxy, refused on newer Android) or opens Bluetooth settings.

## Radio and the stereo's keys

- **Keys** `20 00 00 [code]` (DEVICE_CONTROL_COMMAND): 0 band, 2 preset up, 3 preset down, 4 tune up one step,
  5 tune down one step, 6 volume up, 7 volume down, 14 mute, 16 ATT, 64-69 preset keys 1-6, 128 seek.
  Volume to a level: `20 00 0B [level]` (protocol 4.1).
- **Radio info** `31 00 20` (no ack): [1..4] min frequency, [5..8] max, [9..12] current (kHz), [13] unit
  (0 kHz, 1 MHz one decimal, 2 MHz two decimals), [14] band (1-3 FM1-3, 9-10 AM1-2, 11 AM, 12 MW, 13 LW,
  14-15 SW1-2), [15..16] RDS PI, [17..18] index, [19] interruption (0 none, 1 TA, 2 news, 3 alarm).
- **Radio text** `31 00 00` (no ack): [1] source (0 radio), [2] kind (0 station name, 1 programme type,
  2 artist, 3 title), [3] charset (0 UTF-8, 1 ASCII, 2 Latin-1, 3 UTF-16BE), text, 0.
- **Tuner status** `11 01 00` (acked `10 01 C0`): [1] source, [2] high nibble signal, low nibble maximum.

The full tables are in `PacketNames.java`, with about 250 outgoing and 230 incoming packet types. That includes
settings requests and changes for EQ, fader/balance, illumination color and more (`34 xx` / `22 xx`),
which are not used yet.
