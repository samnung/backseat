<p align="center">
  <img src="docs/images/logo.svg" width="128" alt="Backseat logo: a car seat with a play triangle sitting in it">
</p>

<h1 align="center">Backseat</h1>

<p align="center"><strong>A video player for the child in the back seat, with a remote for the parent in the front.</strong></p>

Backseat turns a spare Android phone into a locked-down video player for a small child, and an iPhone into its remote control. The two phones talk directly over local Wi-Fi, such as the iPhone's personal hotspot. It needs no internet, no account and no server.

<p align="center">
  <img src="docs/images/remote-light.png" width="280" alt="The Backseat remote in light mode: the video's picture with a Camera button, its title and progress, then large keys for seeking, play and pause, volume, brightness, previous and next, Lock, Sleep and Videos">
  <img src="docs/images/remote-dark.png" width="280" alt="The same screen in dark mode">
</p>
<p align="center"><sub>The remote in light and dark; it follows the phone's setting. The picture is a placeholder drawing.</sub></p>

## Why

On a long drive, a two-year-old with a phone needs help every few minutes: the next video, the volume, a screen they have swiped away from. The parent who is driving cannot turn around to give it.

Backseat moves that help to the dashboard. The driver's iPhone sits in its mount and shows a handful of very large buttons, usable at a glance. The child's phone plays videos stored on it and can be locked so that small fingers change nothing. When the child falls asleep, one button darkens their screen and shows them on the remote through the phone's camera.

## Features

### Player (Android, the child's phone)

- **Plays local videos.** Everything in the phone's `Movies` folder, with each subfolder shown as a section and the last video watched offered first.
- **Familiar controls.** Play and pause, seek bar, 10 seconds back and forward, previous and next, volume and brightness. Each video resumes where it stopped.
- **Lock mode.** Touches do nothing and the child cannot leave the app. A parent unlocks from the remote, or on the phone by holding a screen corner for 3 seconds and entering a PIN.
- **Starts with the phone.** The app is the phone's home screen, so it is there after every boot.
- **Camera and Sleep.** The remote can switch on the phone's camera. Sleep pauses the video, blacks out the screen, locks it and starts the camera in one step. Picture only: no sound, and nothing is recorded.
- **Works without a remote.** Playback never depends on a connection.

### Remote (iPhone, the parent's phone)

- **Built for a dashboard mount.** Large buttons, no thin sliders, a haptic tick on every press. The main screen never scrolls, in portrait or landscape.
- **No setup per trip.** Open the app and it finds the player by itself, usually in about a second.
- **Shows what is happening.** The camera picture while the camera is on, otherwise the current video's thumbnail and title, with progress, volume and brightness.
- **Video picker.** The player's whole library with thumbnails, and a draggable seek bar, for when the car is stopped.
- **Several remotes at once.** Both parents can connect; everyone sees the same state.
- **Reconnects quietly** after a dropped connection, and says plainly when it cannot find the player.

## How it works

```mermaid
flowchart LR
    subgraph android["Child's phone (Android)"]
        player["Player<br/>Media3, CameraX"]
        server["Local server<br/>port 8765"]
        player --- server
    end
    subgraph iphone["Parent's phone (iPhone)"]
        remote["Remote<br/>Compose Multiplatform"]
    end
    remote -- "commands (WebSocket)" --> server
    server -- "state, library, thumbnails, camera frames" --> remote
```

The player runs a small server inside a foreground service. The remote is a client: it sends commands, and the player answers with its complete state after every change. Buttons on the remote show a new state only once the player has confirmed it.

The remote looks for the player in three ways at the same time:

1. the address that worked last time;
2. the iPhone hotspot's address range (`172.20.10.2` to `.14`);
3. Bonjour (`_backseat._tcp`), which makes it work on any Wi-Fi both phones share.

The camera is sent as a stream of JPEG stills (about 640×480) on its own socket, so a slow picture never delays a button press.

## Requirements

| | |
|---|---|
| **Child's phone** | Android 12 or newer. Developed on a Samsung Galaxy Note 20 with Android 13. Best on a phone given over to this use, because the app becomes its home screen. |
| **Parent's phone** | iPhone with iOS 18 or newer. |
| **Network** | Both phones on the same Wi-Fi. In the car, the iPhone's personal hotspot with the Android joined to it. |
| **To build** | macOS, Xcode, [XcodeGen](https://github.com/yonaskolb/XcodeGen), JDK 21, the Android SDK, and an Apple developer team for installing on a real iPhone. |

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
| Display over other apps | Brings the app back if the child leaves it |
| Home app | Starts the app when the phone starts |
| Battery | Keeps the remote connected while the screen is off |
| Bluetooth | Lets the remote work without Wi-Fi (the remote's side is still to come) |

Restart the phone once after setup. The phone should have no lock-screen PIN or pattern, or it will stop at the lock screen after a restart.

### 2. Add videos

Copy video files into the phone's `Movies` folder, over USB or with any file manager. Subfolders become sections. Backseat plays what Android's own decoders can play, which covers MP4, MKV and WebM with common codecs.

### 3. Install the remote

```bash
cp iosApp/Local.xcconfig.example iosApp/Local.xcconfig   # then set DEVELOPMENT_TEAM
cd iosApp && xcodegen
open iosApp.xcodeproj
```

Pick your iPhone and run the `iosApp` scheme. The first launch asks for Local Network permission, which the remote needs to find the player.

### 4. Connect

Join the Android phone to the iPhone's hotspot, or put both phones on the same Wi-Fi, and open **Backseat Remote**. Android remembers the hotspot, so on later trips the phone joins by itself.

## Parent settings

Hold a corner of the player's screen for 3 seconds and enter the PIN. From there you can:

- change the PIN;
- choose the front or back camera;
- set the side margin, which keeps the controls clear of a holder's straps or clips;
- add a Bluetooth remote, or forget the ones added;
- run setup again, change the home app, or open Android's settings.

## Development

### Project layout

| Path | What it is |
|---|---|
| `protocol/` | Messages and constants shared by both sides (Kotlin Multiplatform) |
| `child/` | The Android player: Jetpack Compose, Media3, CameraX, Ktor server |
| `remote/` | The remote: Compose Multiplatform for iOS, plus a desktop build for development |
| `iosApp/` | The XcodeGen project that wraps `remote` for the iPhone |
| `probe/` | A throwaway connection test from the start of the project, due to be removed |
| `docs/superpowers/` | The design document, the implementation plan and the connection test results |

### Tests

```bash
./gradlew :protocol:allTests :child:testDebugUnitTest :remote:jvmTest
```

The player's state logic, the server, discovery and the remote's screens are all tested without phones. Hotspot behaviour can only be checked on real devices.

### Running without phones

Start the player on an Android emulator, forward its port, and run the remote as a desktop window:

```bash
./gradlew :child:installDebug
adb forward tcp:8765 tcp:8765
./gradlew :remote:run
```

The desktop remote connects to `127.0.0.1`. In the iOS Simulator, set the `BACKSEAT_HOST` environment variable in the scheme to do the same.

### Protocol

The player listens on port `8765`:

| Endpoint | Purpose |
|---|---|
| `GET /ping` | Liveness check, used during discovery |
| `GET /library` | Sections and videos, with positions |
| `GET /thumb/{id}` | Thumbnail of one video |
| `WS /control` | Commands in, full player state out |
| `WS /camera` | Camera frames, one JPEG of at most 64 KB per message |

Commands and state are small JSON messages, defined in [`protocol/`](protocol/src/commonMain/kotlin/app/backseat/protocol). Every state message carries a protocol version. When the two apps are out of step, the remote says "Update the app on both phones" instead of misbehaving.

## Security and privacy

Backseat is made for a network you trust: your own hotspot or your home Wi-Fi.

- **No pairing, no login, no encryption.** Anyone on the same Wi-Fi who has the remote can control the player and see the camera. Do not use it on a public or shared network.
- **Local only.** The player answers only devices on its own network, and nothing is sent to the internet.
- **Nothing is stored.** The camera picture is neither recorded nor saved, and has no sound.
- **The lock is a soft lock**, sized for a toddler. The app comes back to the front if it is left, but a determined older child could get out.

## Status

This is version 1 of a family tool, built for one family's phones and shared in case it is useful to others.

- The connection between an iPhone hotspot and a joined Android phone is confirmed on real devices. The full apps are still being tested on a real drive.
- A second iPhone joined to the same hotspot is untested.
- The player keeps the phone awake while it runs, so an unplugged phone will drain between trips.
- There is no parent role on Android and no child role on iOS.

The design, with the reasoning behind these choices, is in [`docs/superpowers/specs/2026-12-07-backseat-design.md`](docs/superpowers/specs/2026-12-07-backseat-design.md).

## License

Backseat is released under the [MIT License](LICENSE).

The remote bundles the [Rubik](https://github.com/googlefonts/rubik) font (weights 500, 600 and 700, made from the variable font in [google/fonts](https://github.com/google/fonts/tree/main/ofl/rubik)), which is licensed under the SIL Open Font License 1.1; see [`remote/src/commonMain/composeResources/font/OFL.txt`](remote/src/commonMain/composeResources/font/OFL.txt).
