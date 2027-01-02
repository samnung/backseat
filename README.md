<p align="center">
  <img src="docs/images/logo.svg" width="128" alt="Backseat logo: a car seat with a play triangle sitting in it">
</p>

<h1 align="center">Backseat</h1>

<p align="center"><strong>A video player for the child in the back seat, with a remote for the parent in the front.</strong></p>

Backseat turns a spare Android phone into a locked-down video player for a small child, and an iPhone or an Android phone into its remote control. The two phones talk directly over local Wi-Fi, such as a phone's personal hotspot, or over Bluetooth when they share no Wi-Fi. It needs no internet, no account and no server.

<p align="center">
  <img src="docs/images/remote-light.png" width="280" alt="The Backseat remote in light mode: the video's picture with a Camera button, its title and progress, then large keys for seeking, play and pause, volume, brightness, previous and next, Lock, Sleep and Videos">
  <img src="docs/images/remote-dark.png" width="280" alt="The same screen in dark mode">
</p>
<p align="center"><sub>The remote in light and dark; it follows the phone's setting. The picture is a placeholder drawing.</sub></p>

## Why

On a long drive, a two-year-old with a phone needs help every few minutes: the next video, the volume, a screen they have swiped away from. The parent who is driving cannot turn around to give it.

Backseat moves that help to the dashboard. The driver's phone sits in its mount and shows a handful of very large buttons, usable at a glance. The child's phone plays videos stored on it and can be locked so that small fingers change nothing. When the child falls asleep, one button darkens their screen and shows them on the remote through the phone's camera.

## Features

### Player (Android, the child's phone)

- **Plays local videos.** Everything in the phone's `Movies` folder, with each subfolder shown as a section and the last video watched offered first.
- **Familiar controls.** Play and pause, seek bar, 10 seconds back and forward, previous and next, volume and brightness. Each video resumes where it stopped.
- **Lock mode.** Touches do nothing and the child cannot leave the app. A parent unlocks from the remote, or on the phone by holding a screen corner for 3 seconds and entering a PIN.
- **Starts with the phone.** The app is the phone's home screen, so it is there after every boot.
- **Stops after so many episodes.** With **Limit** on the remote a parent says how many may still play: this one, 2, 3 or 5. A child tapping another video uses one up as well. After the last one the player shows a note, in the phone's language, locks, and goes dark after a minute. **Play** on the remote goes on with the next episode.
- **Pauses with the screen.** Pressing the power button pauses the video. While locked it carries on when the screen comes back on; unlocked, it waits for a tap.
- **Camera and Sleep.** The remote can switch on the phone's camera. Sleep pauses the video, blacks out the screen, locks it and starts the camera in one step. Nothing is recorded.
- **Seeing in the dark.** During Sleep the Light keys light up the child's screen in a warm white, from very dim to full; it shines only while someone is looking at the camera picture. **Night**, on the picture, lets the camera expose longer: brighter, but fewer pictures a second. It is offered only when the phone's camera can do it.
- **Sound from the car.** With **Sound** on, the remote plays what the player's microphone hears. Quiet sounds, such as breathing, are made louder, loud ones are not. It goes on when the parent's phone is locked or shows another app; only the picture, and with it the light in the car, rests until the remote is back. The microphone is open only while somebody listens.
- **Works without a remote.** Playback never depends on a connection.

### Remote (iPhone or Android, the parent's phone)

- **The same app on both.** The iPhone and the Android remote share every screen and behave the same; each follows the phone's light or dark setting.
- **Built for a dashboard mount.** Large buttons, no thin sliders, a haptic tick on every press. The main screen never scrolls, in portrait or landscape.
- **No setup per trip.** Open the app and it finds the player by itself, usually in about a second.
- **Shows what is happening.** The camera picture while the camera is on, otherwise the current video's thumbnail and title, with progress, volume and brightness.
- **Says when it hears nothing.** With Sound on, 10 seconds without anything from the car make the remote beep every 2 seconds until the sound is back or is turned off. It cannot beep during a phone call, with the volume turned all the way down, or once the app has been closed, by hand or by the system. With the volume all the way down the Sound button says **Phone muted**. On an iPhone that is locked or shows another app, a notification says when the phone is muted, when nothing is heard, and, within a minute, when the app itself stopped running; an Android remote says the first two in its ongoing notification. Sound is off again each time the app starts.
- **The player's battery.** How much charge the child's phone has left and whether it is plugged in, next to the connection's status; in the warning colour at 20 % or less while it is not charging.
- **Video picker.** The player's whole library with thumbnails, and a draggable seek bar, for when the car is stopped.
- **The same videos on both phones.** For when the player is not at hand: the iPhone keeps the player's videos too and plays them itself, without any connection. Videos are added on either phone, on the iPhone from Photos or Files, and copied to the other. It asks before the first copy, and from then on copies by itself while both phones are on the same Wi-Fi and the remote is open. It waits while a video plays, during Sleep, and while the camera or Sound is on; on the hotspot it waits until told to. Videos that would only fill up the iPhone can be left on the player, one by one or a whole folder at once, and one removed from the iPhone is not copied there again. Copying never deletes anything. (iPhone only so far.)
- **A player for small hands.** A video on the iPhone plays with nothing over the picture. A tap shows a few small keys for 4 seconds: pause, and the video before and after in the same folder. Only holding the cross in the corner for 3 seconds closes it, and a swipe from the edge of the screen has to be made twice to leave the app. A video left goes on where it was, until the app is closed.
- **Whole shows from a NAS.** Sign the player in to a NAS once and tick shows; it downloads them by itself, folders and all, and later their new episodes too. The remote is needed only for ticking. The player downloads on Wi-Fi that Android does not count as metered (a phone’s hotspot usually is), while nothing plays and the camera, Sound and Sleep are off, and only when it is charging or above 50 %. It goes on where it stopped, leaves 1 GB free, and never deletes a video; one deleted on the player is not downloaded again.
- **Several remotes at once.** Both parents can connect; everyone sees the same state.
- **Paired once, with a code.** A remote is paired with the player by a six-digit code. After that it works over Wi-Fi and over Bluetooth, and nobody else can control the player or see the camera.
- **Bluetooth when there is no Wi-Fi.** A paired remote connects over Bluetooth by itself, and moves to Wi-Fi as soon as the phones share one. Over Bluetooth every key and the video picker work; the camera picture, the sound and thumbnails need Wi-Fi.
- **Reconnects quietly** after a dropped connection, and says plainly when it cannot find the player.

### Languages

English, Czech, German, French, Spanish, Italian, Polish and Brazilian Portuguese. Both apps follow the phone's language, and use English for any other. iOS, and Android 13 or newer, can also set a language for one app in the system settings.

Only the main Czech words have been checked by a person who speaks the language. The other six languages were translated by an AI and read by nobody else, so corrections are very welcome, as an issue or a pull request.

## How it works

```mermaid
flowchart LR
    subgraph android["Child's phone (Android)"]
        player["Player<br/>Media3, CameraX"]
        server["Local server<br/>port 8765"]
        player --- server
    end
    subgraph iphone["Parent's phone (iPhone or Android)"]
        remote["Remote<br/>Compose Multiplatform"]
    end
    remote -- "sealed commands (WebSocket)" --> server
    server -- "sealed state, library, thumbnails, camera frames" --> remote
    remote -. "sealed commands (Bluetooth LE)" .-> player
    player -. "sealed state, library" .-> remote
```

The player runs a small server inside a foreground service. The remote is a client: it sends commands, and the player answers with its complete state after every change. Buttons on the remote show a new state only once the player has confirmed it.

"Sealed" means that every message after the first handshake is encrypted and checked with keys that only the paired remote and the player have. The keys come from the pairing; they are never sent.

The same service also offers the link over Bluetooth LE, with the same messages: commands one way, state and the library the other. The remote looks on Wi-Fi and on Bluetooth at the same time and uses whichever answers first. Wi-Fi wins whenever it is there; when it drops and Bluetooth is up, the remote carries on over Bluetooth without a gap. The header then says **Bluetooth** instead of **Connected**.

The remote looks for the player in three ways at the same time:

1. the address that worked last time;
2. the iPhone hotspot's address range (`172.20.10.2` to `.14`); the Android remote also tries every other address of the networks it is on itself, its Wi-Fi and its own hotspot (at most two /24 networks), so it finds the player whether it joined the player's network or the player joined its hotspot;
3. Bonjour (`_backseat._tcp`), which makes it work on any Wi-Fi both phones share.

The camera is sent as a stream of JPEG stills (about 640×480) on its own socket, so a slow picture never delays a button press. The sound has a socket of its own too: plain 16 kHz mono samples in pieces of 40 ms.

## Requirements

| | |
|---|---|
| **Child's phone** | Android 12 or newer. Developed on a Samsung Galaxy Note 20 with Android 13. Best on a phone given over to this use, because the app becomes its home screen. |
| **Parent's phone** | iPhone with iOS 18 or newer, or an Android phone with Android 8.0 or newer (Bluetooth needs Android 12 or newer). |
| **Network** | Both phones on the same Wi-Fi. In the car, the parent's phone's personal hotspot with the player joined to it. Or Bluetooth, once the remote is paired: everything but the camera picture, the sound and thumbnails. |
| **To build** | JDK 21 and the Android SDK (with Android SDK Platform 37.1, which the remote compiles against). For the iPhone also macOS, Xcode, [XcodeGen](https://github.com/yonaskolb/XcodeGen), and an Apple developer team for installing on a real iPhone. |

Backseat is not in the App Store or on Google Play. You build it and install it on your own phones.

## Getting started

### 1. Install the player

Connect the Android phone with USB debugging on, then:

```bash
./gradlew :child:installDebug
```

Open **Backseat**. The setup screen lists what it needs, each with a button that opens the right system screen:

| Item | Why |
|---|---|
| PIN | Unlocks the phone and opens parent settings |
| Videos | Shows the videos in the `Movies` folder |
| Camera | Lets the remote see the child |
| Microphone | Lets the remote hear the child |
| Display over other apps | Brings the app back if the child leaves it |
| Home app | Starts the app when the phone starts |
| Battery | Lets the remote reach the player while the screen is off |
| Bluetooth | Lets the remote work without Wi-Fi |

Restart the phone once after setup. The phone should have no lock-screen PIN or pattern, or it will stop at the lock screen after a restart.

### 2. Add videos

Copy video files into the phone's `Movies` folder, over USB or with any file manager. Subfolders become sections. Backseat plays what Android's own decoders can play, which covers MP4, MKV and WebM with common codecs. Videos can also be added on an iPhone remote, which copies them here; an iPhone itself plays MP4 and MOV, not MKV or WebM.

**From a NAS.** With a paired remote on Wi-Fi, open **Videos** and **From the NAS**. Pick the NAS or type its address, then the name of the shared folder, a user and the password. Open the folder that holds a folder for each show, tap **The shows are here**, and tick shows. The NAS has to offer SMB 2.1 or 3. Best make a user that can only read that folder; for a NAS open to everybody, leave the user and the password empty. While it downloads, one bar shows how much of all the ticked shows is on the player, and a thinner one the file on its way.

### 3. Install the remote

**On an iPhone:**

```bash
cp iosApp/Local.xcconfig.example iosApp/Local.xcconfig   # then set DEVELOPMENT_TEAM
cd iosApp && xcodegen
open iosApp.xcodeproj
```

Pick your iPhone and run the `iosApp` scheme. The first launch asks for Local Network permission, which the remote needs to find the player, and for Bluetooth, which it needs to work without Wi-Fi. Both can be changed later in the iPhone's Settings; without Bluetooth the remote works over Wi-Fi as before and never mentions it. Turning Sound on for the first time asks for notifications, which warn on the lock screen when the car cannot be heard; a Focus may hold them back.

**On an Android phone:** connect it with USB debugging on, then:

```bash
./gradlew :remote-android:installDebug
```

Open **Backseat Remote**. On Android 12 or newer the first launch asks once for "Nearby devices", which the remote needs to work over Bluetooth; it can be changed later in the app's settings. Without it, and on Android 8 to 11, the remote works over Wi-Fi and never mentions Bluetooth. Finding the player on Wi-Fi needs no permission. On Android 13 or newer, turning Sound on for the first time asks for notifications: while Sound is on, a notification says so and can turn it off. Sound works without it.

### 4. Connect

Join the player to the parent's phone's hotspot (an iPhone's, or an Android remote's own), or put both phones on the same Wi-Fi, and open **Backseat Remote**. Android remembers the hotspot, so on later trips the player joins by itself.

### 5. Pair the remote (once per remote phone)

A remote gets nothing from the player until it is paired. Pairing takes a minute and works over Wi-Fi or over Bluetooth, whichever the two phones have at that moment. One pairing covers both.

1. On the player, hold a corner for 3 seconds, enter the PIN, and tap **Add a remote**. The player shows a six-digit code for 2 minutes.
2. On the remote, open **Backseat Remote**. When it sees the player and is not paired, it says **Pair this phone**; once the player's pairing mode is open it shows a code entry instead.
3. Type the code shown on the player. The remote says **Pairing…**, and then connects.

The code is never sent between the phones. If you type it wrong, or pairing breaks off, the player shows a new code: type that one. After 3 failed tries, or 2 minutes, pairing mode closes; open **Add a remote** again.

To remove a remote, open **Remotes** in parent settings and tap **Remove** next to it, or tap **Forget all remotes**. A removed remote is cut off at once, on Wi-Fi and on Bluetooth, and shows **Pair this phone** again.

**Update both apps together.** The old protocol is gone, and it was not kept for older versions. An older app and a newer one do not connect, whichever way round they are. Over Wi-Fi, the older side asks for paths the newer one does not have, and the newer side asks for paths the older one does not have, so neither finds the other. Over Bluetooth, the service is the same, but the characteristics inside it have new ids, so a connection starts and then fails, and the remote tries again every couple of seconds. In none of these cases does the remote say "Update the app on both phones"; it just does not connect. If a remote cannot find a player that worked before, update both apps. Every remote has to be paired again after the update.

The system's own Bluetooth pairing between the phones is no longer used. If the phones were paired that way before, remove that pairing on both phones (Settings → Bluetooth, the other phone, Forget or Unpair): it is not used any more, and one that is removed on one phone only may keep an iPhone from connecting.

## Parent settings

Hold a corner of the player's screen for 3 seconds and enter the PIN. From there you can:

- change the PIN;
- choose the front or back camera;
- set the side margin, which keeps the controls clear of a holder's straps or clips;
- add a remote, see the remotes and remove one, or forget them all;
- turn on Bluetooth, when it is off;
- let the phone sleep while nothing goes on, or keep it awake (**Save battery when parked**);
- run setup again, change the home app, or open Android's settings.

## Development

### Project layout

| Path | What it is |
|---|---|
| `protocol/` | Messages and constants shared by both sides (Kotlin Multiplatform) |
| `child/` | The Android player: Jetpack Compose, Media3, CameraX, Ktor server |
| `remote/` | The remote: Compose Multiplatform for iOS and Android, plus a desktop build for development |
| `iosApp/` | The XcodeGen project that wraps `remote` for the iPhone |
| `remoteApp/` | The Android app (`:remote-android`) that wraps `remote`: one activity, the manifest and the icon |
| `docs/superpowers/` | The design documents and the connection test results |

### Tests

```bash
./gradlew :protocol:allTests :child:testDebugUnitTest :remote:jvmTest :remote:testAndroidHostTest
```

`:remote:testAndroidHostTest` runs the shared tests again on the Android build, plus the Android pieces' own. `:protocol:allTests` also runs on the iPhone simulator, so it needs Xcode; `:remote:compileKotlinIosSimulatorArm64` checks that the iPhone code builds. To check everything else the way a release would:

```bash
./gradlew :child:lintDebug :remote-android:lintDebug :child:assembleDebug :remote-android:assembleDebug
cd iosApp && xcodegen
xcodebuild -project iosApp.xcodeproj -scheme iosApp -sdk iphonesimulator \
  -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO build
```

`SmbNasTest` talks to a real SMB server and is skipped without one: set `BACKSEAT_TEST_NAS` to `host:port|share|user|password|folder`, where the folder is the shared one as this computer sees it. `BACKSEAT_TEST_NAS_GUEST` and `BACKSEAT_TEST_NAS_NAMELESS` (each `host:port`) add servers that share the same folder with everybody, as guests or only without a name.

A new text has to be written in all eight languages: `TranslationsTest` fails when one lacks it, or has other placeholders or plural forms. `LanguagesTest` lays out the remote's screens in every language, and in a made-up one 40 % longer than English, and fails when a text is cut off or a key covers another. The texts are in `remote/src/commonMain/composeResources`, `child/src/main/res`, `remoteApp/src/main/res` and `iosApp/iosApp/*.lproj`.

The player's state logic, the server, discovery and the remote's screens are all tested without phones. Hotspot behaviour can only be checked on real devices.

### Running without phones

Start the player on an Android emulator, forward its port, and run the remote as a desktop window:

```bash
./gradlew :child:installDebug
adb forward tcp:8765 tcp:8765
./gradlew :remote:run
```

The desktop remote connects to `127.0.0.1`, and has to be paired like any other remote; it keeps its pairing in `~/.backseat-remote-pairing.json`. In the iOS Simulator, set the `BACKSEAT_HOST` environment variable in the scheme to do the same.

The Android remote runs on a second emulator, which reaches the Mac (and so the forwarded player) at `10.0.2.2`. A debug build takes the host from the `backseat.host` extra; it is then the only host tried, and neither Bonjour nor Bluetooth runs (a release build ignores the extra):

```bash
./gradlew :remote-android:installDebug   # with only the second emulator selected, e.g. ANDROID_SERIAL=emulator-5556
adb -s emulator-5556 shell am start -S -n app.backseat.remote/.android.MainActivity --es backseat.host 10.0.2.2
```

Pin each `adb` command to the right emulator with `-s` when more than one device is attached.

Without the extra, the Android remote searches as on a phone. Two recent emulators (API 36 images, emulator 37.2) share a virtual Wi-Fi network and a virtual Bluetooth radio, so the remote finds the player on the other emulator by its sweep or by Bonjour, and can work over Bluetooth with Wi-Fi switched off (`adb -s … shell svc wifi disable`).

### Protocol

The player listens on port `8765`. The paths carry the protocol version, so a remote of an older version gets "not found":

| Endpoint | Who may use it | Purpose |
|---|---|---|
| `GET /v3/ping` | any device on the network | The protocol version, the player's id, and whether pairing mode is open. Used to find the player |
| `WS /v3/pair` | any device on the network | The pairing exchange, one at a time. Answers "closed" unless pairing mode is open |
| `WS /v3/control` | paired remotes | Sealed requests in (commands, library, thumbnails), sealed state and replies out |
| `WS /v3/camera` | paired remotes | Sealed camera frames, one JPEG of at most 64 KiB per message, before sealing |
| `WS /v3/files` | paired remotes | Sealed requests in and one sealed reply to each: the list of videos, a piece of a video of at most 256 KiB, or the SHA-256 of a whole one; and the other way, a video to take in, in pieces of at most 48 KiB |
| `WS /v3/nas` | paired remotes | Sealed requests in and one sealed reply to each: how the NAS and its shows stand, signing in, folders, ticking a show, forgetting it all. The password goes in only and is never in a reply |
| `WS /v3/audio` | paired remotes | Sealed sound: 16-bit little-endian samples, 16 kHz, mono, at most 8 KiB per message, before sealing. The microphone runs while this is open |

Over Bluetooth, the same messages run on a service with one characteristic to read, one to write and one to be notified on. The only thing a device can read without being paired is the info characteristic, which holds the same three facts as `/v3/ping` plus the Bluetooth link version.

`/v3/ping` and the Bluetooth info characteristic are the two places where a remote learns which protocol a player speaks. They keep their address and their shape in every later version: a later version only changes the number they answer with, and adds its own paths and characteristics beside them. A remote can say "Update the app on both phones" only while these two still answer; if they moved, a remote one version behind would just not find the player.

The messages are defined in [`protocol/`](protocol/src/commonMain/kotlin/app/backseat/protocol). The state holds the video, playback, volume, brightness, lock, Sleep, camera and sound, and the player phone's battery (`batteryPercent`, null when unknown, and `charging`). Every state message carries a protocol version. If a player answers with a protocol number that is not the remote's own, the remote says "Update the app on both phones" instead of misbehaving.

## Security and privacy

Backseat is made for a network you trust: your own hotspot or your home Wi-Fi. Pairing and encryption are there so that other people on that network cannot use it, not to make an open network safe.

- **A remote must be paired.** Only a parent adds a remote: behind the PIN, with a code shown on the player, for 2 minutes at a time. A device that is not paired can learn that a Backseat player is there, its id, and whether pairing mode is open. It gets no state, no video list, no thumbnails, no camera picture, no sound, and it cannot send a command.
- **Everything between a paired remote and the player is sealed**, on Wi-Fi and on Bluetooth: encrypted and checked, with a key from the pairing that is never sent. The code is not sent either. Someone who tries to guess it gets one try per code, and a failed try makes the code worthless.
- **Pairing is built from the phones' own system libraries.** No other cryptography is added.
- **The keys stay on the phones.** The player keeps its remotes' keys in the app's private storage, locked with a key in the Android Keystore; the iPhone remote keeps its pairing in the Keychain, on that device only.
- **The NAS password stays on the player.** The remote sends it sealed and forgets it. The player keeps it encrypted with a key in the Android Keystore, never sends it back and never logs it, and signs in only to the same NAS as the first time. Signing in (NTLM) does not send the password itself, but NTLM is old: a device on the network posing as your NAS during the first sign-in could try to guess the password from what it saw. The videos themselves cross the network as the NAS sends them, signed, and also encrypted if it speaks SMB 3. From a NAS used without a password they come neither signed nor encrypted: a device on the network posing as it could hand the player other videos.
- **What anyone in reach gets.** Over Wi-Fi only a device on the player's own network is answered; over Bluetooth, any device in range. Either way it learns only that a Backseat player is there, its id, whether pairing mode is open, and the version numbers (`/v3/ping`, or the Bluetooth info). Everything else needs a pairing. Nothing is sent to the internet.
- **Nothing is stored.** The camera picture and the sound are neither recorded nor saved. Over Bluetooth they are never sent. Android shows its own indicator on the player while the camera or the microphone is in use.
- **Pairing and new connections can be disturbed.** A device in range that keeps starting pairing attempts can make yours fail for as long as it keeps at it; it cannot pair itself. A device on the Wi-Fi can also hold the player's 8 places for connections in their handshake, and one in Bluetooth range the 4 places for phones without a session: for as long as it does, a remote that is already paired cannot connect anew over that link. A remote whose connection is up already is not affected.
- **No forward secrecy.** Someone who recorded the traffic and later takes the key out of an unlocked phone could read the recording.
- **The lock is a soft lock**, sized for a toddler. The app comes back to the front if it is left, but a determined older child could get out.

## Status

This is version 1 of a family tool, built for one family's phones and shared in case it is useful to others.

- The connection between an iPhone hotspot and a joined Android phone is confirmed on real devices. The full apps are still being tested on a real drive.
- A second iPhone joined to the same hotspot is untested.
- Pairing and the Bluetooth link work on real phones, an iPhone with an Android player. The automated tests use a simulated Bluetooth link, as the iOS Simulator has none.
- The Android remote has run on emulators only.
- The sound has been heard on a real iPhone. Its return after a phone call, the beep and the notifications are untested on a real one.
- The player lets the phone sleep ten minutes after the last thing that went on, and a remote wakes it by connecting. On the one phone this was tried on (Galaxy Note 20, Android 13, with an early version) that took 2 to 5 seconds after an hour in a parked car. It then used 17 % of the battery in 24 hours, against about 60 % before. If another phone does not wake, turn off **Save battery when parked** in parent settings.
- Copying videos between the phones has run in the iOS Simulator against emulators, not yet on real phones.
- Downloading from a NAS has run on an emulator against Samba, not yet on a real phone or with a NAS from a shop.
- There is no child role on iOS: the iPhone plays the videos in a player that is hard to close, but no app can keep a child from leaving it. For that, iOS has Guided Access (Settings, Accessibility).

The design, with the reasoning behind these choices, is in [`docs/superpowers/specs/2026-12-07-backseat-design.md`](docs/superpowers/specs/2026-12-07-backseat-design.md).

## License

Backseat is released under the [MIT License](LICENSE).

The remote bundles the [Rubik](https://github.com/googlefonts/rubik) font (weights 500, 600 and 700, made from the variable font in [google/fonts](https://github.com/google/fonts/tree/main/ofl/rubik)), which is licensed under the SIL Open Font License 1.1; see [`remote/src/commonMain/composeResources/font/OFL.txt`](remote/src/commonMain/composeResources/font/OFL.txt).
