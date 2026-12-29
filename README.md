# SPH Buttons

An Android app that talks to a Pioneer SPH-10BT stereo in place of Smart Sync, built to work with
whatever apps you already use:

- The stereo's buttons (Navi, Music, Phone, Voice, Messages, Back, App) open the apps you choose.
- Your music app (Spotify unless changed): the stereo's media buttons control it, play starts it when it's
  closed, and the stereo can show its song details. Other apps with media sessions (Teams, browsers) are ignored.
- Any texting or chat app: new messages alert the stereo and can be read aloud through the car speakers.
- Google Assistant with the phone's microphone by default (stereo microphone optional).
- Phone calls on the car screen with the phone app's own buttons (Settings > Voice > Phone calls), the display
  kept sideways, and a choice of the stereo or the phone for calls.
- Connects automatically when the phone's Bluetooth connects to the stereo, for music only, calls only or both,
  and keeps trying (nudging the stereo and reopening its listening socket) for as long as the phone stays
  connected to it, so a stereo that doesn't open the app's connection the first time gets it a little later.
- Icons at the top show what's connected: music, calls and the app's own link. Tap a faded one (or Connect on
  the status card) to connect it: the stereo is asked to connect its missing link as Smart Sync's Bluetooth
  screen does, or, before the app is connected, Android is asked (or Bluetooth settings open where it won't).
- A car screen in the spirit of Android Auto: navigation, now playing and messages at a glance, a rail of
  large buttons, voice replies through each messaging app's own reply action, favorite contacts, and
  your chosen car apps. Apps open full screen; an optional car bar (off by default, since the stereo's
  buttons do the same) can stay on the screen edge over them, folding into a small tab. If you put the
  car screen in split screen yourself, it shows only a bar of buttons.
- The stereo's own controls on the car screen (Stereo) and in settings: source, volume, the radio
  (frequency, station name, tune, seek, presets, band) and sound settings (equalizer presets and the
  13-band custom EQ, fader/balance, bass boost, loudness, sound retriever, subwoofer), decoded from Smart
  Sync. Only what the stereo reports it supports is shown.
- All of Smart Sync's stereo settings (Settings > Stereo settings, and the car screen's Stereo panel):
  Sound FX (Super Todoroki, small car time alignment, live simulation, karaoke), illumination colours,
  dimmer and brightness, radio functions (local, TA, AF, regional, BSM, PTY search), system options, phone,
  speaker setup. The app asks the stereo for all of them and shows the ones it answers.
- Nothing runs between drives (by default): Android wakes the app when the phone's Bluetooth connects to the
  stereo, and it stops again when the stereo goes, so there is no notification while you're away from the car.
  This needs the app's battery limits off; otherwise a "tap to connect" notification appears instead.
- A settings profile: the stereo's volume and sound settings (EQ and custom bands, fader/balance, subwoofer,
  bass boost, loudness, sound retriever) and the phone's call and music volume are saved as they change and set
  again each time the stereo connects, so turning the car off resets nothing. Radio presets can't be written
  over the protocol; if the stereo forgets those, check that its yellow (memory) wire has constant 12 V.
- Each stereo button can have a double-press action as well as a hold (the stereo times holds itself).
- When the stereo's Bluetooth disconnects, the app closes its screens at once, and comes back by itself
  the next time the stereo connects.

Personal, unofficial project. Not affiliated with Pioneer. Contains no Pioneer code; the protocol notes
in `docs/PROTOCOL.md` were worked out from the Smart Sync app for compatibility with a stereo I own.

## Layout

- `app/src/main/java/app/sphbuttons/crp/`: the protocol (framing, handshake, keep-alive, events). Plain Java.
- `app/src/main/java/app/sphbuttons/`: the Android service, button actions, music, messages and voice (Java),
  and the screens (Kotlin, Jetpack Compose, Material 3 Expressive):
  `MainActivity.kt` (settings), `CarActivity.kt` (car screen), `CarBar.kt` (floating toolbar over other apps).
- `app/src/main/java/app/sphbuttons/ui/`: theme (wallpaper colors on Android 12+), state bridge, shared pieces.
- `test/SimulatedStereoTest.java`: runs the protocol code against a simulated stereo on a computer.
- `app/src/test/`: Robolectric tests of the whole app (buttons, messages, music, car screen) against a
  simulated stereo, and renders of the car screen to `build/shots/`.
- Icons are from Google's Material icons (Apache License 2.0, see `docs/MATERIAL-ICONS-LICENSE.txt`).
- `docs/PROTOCOL.md`: what is known about the protocol.

## Design decisions

- **No driving lock-out.** Passengers use the car screen too, so nothing is limited while the car is
  moving (no shortened lists, hidden text or disabled buttons), even though the stereo reports the
  parking brake.
- **Phone microphone by default.** The stereo has no microphone connected; the stereo mic is an option.
- **Calls: the stereo or the phone, not half and half.** Car speakers with the phone's microphone was asked for
  and looked into. Android picks one device for a call's sound and microphone and offers "phone's microphone"
  only for hearing aids; Smart Sync has no call audio code (its microphone setting is for voice recognition).
  "On the phone" tells the stereo to drop only its hands-free link to this phone, as Smart Sync's Bluetooth
  screen can; music, this app and the stereo's buttons stay connected. If the stereo reconnects calls by
  itself, the app lets go again up to three times per connection. With calls on the stereo, it handles its own
  buttons during a call; with calls on the phone, the Phone button answers, ends and (held) rejects.
- **No embedding, no automatic split screen.** Android doesn't let an ordinary app show another app's
  screen inside its own (Android Auto can because it's part of the system). Opening apps beside the car
  screen in split screen was tried (0.7) and dropped: the divider looks poor and no app can set the
  ratio. A "Map + music" split button (0.7.1 to 0.7.5) was removed too: Android didn't split reliably.
  Apps open full screen; the stereo's buttons get around, and the car bar over apps is optional.
- **Assistant: the phone's default assistant.** Google Assistant was replaced by Gemini in 2026; on Samsung
  Gemini lives inside the Google app, whose old voice entries now open its feed. The mic buttons open a
  moment's invisible screen that calls Activity.showAssist (Android only accepts it from the app on
  screen), which shows the default assistant just like holding the side button. Settings > Voice can pin
  another assistant app; the Google app and Android's "choose an app" list are never used.
- **No navigation card with Waze.** Waze doesn't put its directions in its notification (checked on the
  user's phone) and its partner SDK is closed, so with Waze the car screen shows navigation only as a
  sidebar button. Google Maps shares the next turn, so its card stays.
- **Spotify only by default.** Following "whichever app has a media session" picked up Microsoft Teams;
  the car screen follows the chosen music app, with "any music app" as an option.
- **Knob support stays hidden** unless the stereo ever sends a knob event: it is part of Pioneer's shared
  protocol for models that have one, and the SPH-10BT has none.
- **Jetpack Compose with Material 3 Expressive** for every screen, with the phone's wallpaper colors.
  The car screen and car bar are always dark.

## Testing at home with the PC stereo simulator

`tools/stereo_sim.py` pretends to be the SPH-10BT over Wi-Fi (Python 3, nothing to install).

1. On the phone: SPH Buttons > Testing > turn on **Test stereo over Wi-Fi**. It shows the command to run.
2. On a PC on the same Wi-Fi: `python stereo_sim.py <phone's address>`
3. Type `help`. For example `navi`, `music hold`, `knob right 2`, `source app`, `next`, `mail hold`.
   The phone's replies (song details, message alerts, source switches) are printed.
4. Turn the switch off afterwards. It also turns off when the app stops, and a real stereo connecting
   takes over from the simulator.

## Build and test

```
# protocol code against a simulated stereo (plain Java, no Android needed)
# (the app tests below also fuzz the protocol code and run tools/stereo_sim.py over a real socket)
javac -d build/test app/src/main/java/app/sphbuttons/crp/*.java test/SimulatedStereoTest.java
java -cp build/test SimulatedStereoTest

# the whole app against a simulated stereo over simulated Bluetooth (Robolectric), on Android 17
./gradlew testDebugUnitTest
# ... on Android 8, 9, 11, 12, 13, 15, 16 and 17
./gradlew testDebugUnitTest -Psdks=26,28,30,31,33,35,36,37
# ... on Android 14 (needs the older Robolectric)
./gradlew testDebugUnitTest -Psdks=34 -ProbolectricVersion=4.17

./gradlew assembleRelease   # APK in app/build/outputs/apk/release/
```

The Gradle wrapper (`./gradlew`, or `gradlew.bat` on Windows) downloads the right Gradle by itself.
Needs JDK 17 or newer and the Android SDK with platform 37.1 (Android 17), which current Compose requires;
the app itself still runs on Android 8 and newer.

## Signing

Release builds are signed with a key kept outside the repository, in a folder next to it:

```
sph-buttons/                 this repository
sph-buttons-signing/         never committed; keep a backup
    sph-buttons-release.jks
    keystore.properties
```

Every update must be signed with the same key, or Android refuses to install it over the old version.
For GitHub Actions, add repository secrets `SPH_KEYSTORE_BASE64` (the .jks file, base64-encoded),
`SPH_KEYSTORE_PASSWORD`, `SPH_KEY_ALIAS` and `SPH_KEY_PASSWORD`; each push then builds a signed APK,
and pushing a tag such as `v0.5` publishes it on the Releases page.

All tests use a stereo simulated from Smart Sync's code, so they show the app follows Smart Sync's
behavior, not that a real stereo accepts it.
