# Car video player with parent remote — design

Date: 2026-12-07
Status: draft, waiting for approval

Throughout this document, **[decided]** marks something the owner said or chose.
**[call]** marks a choice made by the designer; the owner has seen most of them
and did not object, but they are open to correction.

## 1. Intent

A child sits in the back of the car with an Android phone that plays videos
stored on it. The parent who is driving has an iPhone in a dashboard mount and
uses it as a remote: to control playback, volume and brightness, to lock the
child's screen, and, when the child falls asleep on the way home, to see the
child through the Android's camera without turning around.

The second parent, sitting in the car as a passenger, can use their own phone
as a second remote at the same time.

Everything works inside the car with no internet: the driver's iPhone creates
a personal hotspot and the Android joins it.

It is a private family tool, installed directly on the family's phones. It is
not published in any store. **[call]**

## 2. Goals

1. The Android plays videos stored on it, with a full set of player controls on
   its own screen. **[decided]**
2. The same controls are available on the parent's phone. **[decided]**
3. The parent can lock the child's screen so touches do nothing and the child
   cannot leave the app. **[decided]**
4. The parent can see a live picture from the Android's camera. **[decided]**
   Daytime only. **[decided]**
5. The Android app is up by itself after the phone boots, with no steps by an
   adult. **[decided: "ideally"]**
6. Several parent phones can be remotes at the same time. **[decided]**
7. The remote is something you open for a moment, use, and leave. It is not
   kept open. It must be usable about a second after opening. **[decided: "we
   will not have the app constantly open"; the one-second target is a call]**
8. The driver can operate the remote at a glance: few, very large buttons.
   **[decided: dashboard mount, driving; the layout is a call]**

## 3. Non-goals (first version)

- Any internet service, VPS relay, accounts or login. (The owner offered a VPS;
  it was set aside because the second parent is in the car.)
- Publishing to the App Store or Google Play.
- Pairing codes or per-device permission. Anyone on the family's
  password-protected hotspot who has the app can control the player. **[call]**
- Camera sound, recording, snapshots, or a night mode.
- Alerts or notifications on the parent's phone while the remote is closed.
  **[call]**
- Playing the videos on the parent's phone, or copying / deleting / managing
  videos from the remote. Videos get onto the Android by the usual means (USB
  copy, file manager).
- Subtitles and audio-track selection.
- CarPlay.
- A child role on iOS, or a parent role on Android. The remote's code is shared
  so a parent role on Android is cheap to add later, but it is not built now.

## 4. Anti-goals

The app has failed, even if it technically works, if:

- the driver has to look at the phone for more than a glance, or aim at small
  targets, to do a common action;
- playback on the Android depends on a remote being connected, or on internet;
- the child can get out of lock mode;
- a trip needs setup steps (pairing, typing an address, starting a server).

## 5. Constraints found during design

- **The hotspot link is not promised by Apple.** An app on the hotspot iPhone
  can reach a device joined to that hotspot today, but an Apple engineer has
  said this is not guaranteed
  (https://developer.apple.com/forums/thread/79141).
- **Two phones joined to an iPhone hotspot are reportedly kept apart over
  IPv4.** One developer reports that IPv6 between joined devices works on
  iOS 18 (https://developer.apple.com/forums/thread/773086). This is
  unconfirmed and decides how the second parent connects. See section 8.
- **Family Sharing hotspot auto-join** lets a family member's iPhone join the
  hotspot with no password and no tapping
  (https://support.apple.com/109321). This removes the "joining is a hassle"
  objection for the second parent. The second parent has an iPhone 15.
  **[decided]** **Assumption:** it is in the same Family Sharing group as the
  driver's iPhone. If not, it joins once with the password and iOS remembers
  the hotspot.
- **The driver's iPhone always creates the hotspot. [decided]** The second
  parent's phone is never the hotspot, so the driver is never on the
  unconfirmed path.
- **The Android already joins the driver's hotspot by itself today.**
  **[reported by owner]** Whether wireless CarPlay is in use on that iPhone is
  not known; the connection test is run with the car set up as on a normal
  trip.
- **The phones.** Child: Samsung Galaxy Note 20 (SM-N980F) on Android 13
  (One UI 5.1), read from the phone itself on 2026-12-07. The owner had said
  "Note 10"; the rest of this document and the plan still call it that.
  Samsung's battery management is known for
  stopping apps in the background, which bears on staying reachable with the
  screen off. Parents: two iPhones, the second an iPhone 15. A paid Apple
  developer account is available for installing on both. **[decided]**
- **The child is two years old. [decided]** This sets how firm the lock has to
  be (section 6.3).
- **Android does not let an app open itself after boot.** The dependable way is
  for the app to be the phone's home screen (launcher). That also handles the
  Home button in lock mode.
- **The Android must have no PIN / pattern lock screen**, or it stops at the
  lock screen after boot.
- **iOS suspends apps in the background.** The remote cannot hold a connection
  while closed. Every opening is a fresh connect, so connecting must be fast
  and the Android must send the full current state on connect.
- **iOS asks once for Local Network permission.** The app needs the usual
  entries for local networking and plain (non-HTTPS) local connections.
- The Android phone is treated as **a device dedicated to this use**, since the
  app becomes its home screen. **Assumption**; there is a parent-only way out
  to normal Android (section 6.5).

## 6. The child's side (Android)

### 6.1 Library

- Shows the videos in the phone's `Movies` folder and its subfolders. Each
  subfolder is a section. **[call]**
- A grid of large thumbnails with titles (file name without extension). Tap to
  play. **[decided: child can touch and choose]**
- The video last watched is shown first as "continue". **[call]**
- Plays whatever the platform player can play (MP4, MKV, WebM with common
  codecs). Files it cannot play are shown greyed out, not hidden.

### 6.2 Player

On-screen controls **[decided: "classic controls" on both sides]**:

- play / pause
- seek bar with elapsed and total time
- back 10 s, forward 10 s
- previous video, next video
- volume
- brightness
- back to library

Behaviour **[call]**:

- Controls fade after a few seconds; a tap brings them back.
- Remembers the position in every video and resumes from it.
- At the end of a video, plays the next one in the same section. At the end of
  the section, stops on the library.
- Always landscape, full screen.
- Volume is the phone's media volume. Brightness is the brightness of the app's
  own window (no system permission needed, and it resets when the app is left).

### 6.3 Lock mode **[decided]**

- When locked: all touches are ignored, player controls are not shown, and the
  child cannot leave the app (Home, Back, Recents, notification shade).
- Locked and unlocked from any remote. **[call]**
- Parent-only unlock on the Android itself, for when no remote is connected:
  press and hold a screen corner for 3 seconds, then enter a 4-digit PIN.
  **[call]** The PIN is set in the Android app's parent settings.
- Lock state survives app restarts and reboots.
- A small lock icon shows briefly when a locked screen is touched, so an adult
  understands why nothing responds.

**How firm the lock is.** Android offers a truly escape-proof lock only to an
app set up as "device owner", which needs a one-time setup from a computer on
a phone with no accounts on it. Android's ordinary app pinning is not used
either: it shows a confirmation on the child's phone every time, which would
break locking from a remote and Sleep.

The first version is a **silent soft lock**, sized for a two-year-old
**[call, from the owner's answer that the child is two]**:

- locking and unlocking from a remote happens with nothing shown on the
  Android and no tap needed there;
- touches inside the app do nothing;
- Home returns to the app, because the app is the home screen;
- the app runs full screen with system bars hidden;
- if the app is left anyway while locked (Recents, notification shade, another
  app), it brings itself back to the front within about a second. This needs a
  one-time "display over other apps" permission granted on the Android;
- the power button is not blocked. If the screen is turned off, the video
  pauses, and a playback command from a remote turns it back on. When the
  screen comes back on by any other way, the video carries on if the phone is
  locked (the child cannot press play) and stays paused if it is not. A pause
  from a remote always wins **[decided 2026-12-25, issue #31]**.

"The child can get out of lock mode" in section 4 is judged against this
child: a two-year-old must not be able to end up outside the app or change
what is playing. A determined older child could. The firm lock (device owner)
is a later hardening step; the builder keeps the lock behind one interface so
it can be swapped in, but does not build it now.

### 6.4 Camera and Sleep **[decided, details are calls]**

- The camera is switched on and off from a remote. Front camera by default (the
  phone faces the child); a setting switches to the back camera.
- Picture only. No sound, nothing recorded or stored.
- The camera can run while a video is playing. The child's screen does not
  change when it starts.
- **Sleep** (one button on the remote): pauses the video, turns the Android's
  screen black at minimum brightness, locks it, and starts the camera. Leaving
  Sleep restores the screen and brightness, stops the camera, and keeps the
  video paused. Lock stays as it was before Sleep.
- The camera stops by itself when no remote has been watching for 30 seconds.

### 6.5 Start-up and staying reachable

- The app is the phone's home screen, so it is on screen after boot.
  **[call, shown to owner]**
- After boot it shows the library; it does not start playing by itself.
  **[call]**
- A "play" from a remote when nothing is loaded resumes the last video.
- The Android keeps listening for remotes while its screen is off, and a
  playback command from a remote wakes the screen. **[call]**
- Joining the hotspot is left to Android's own saved Wi-Fi networks. The app
  does not manage Wi-Fi.
- Parent settings on the Android (behind the same corner-hold + PIN): set PIN,
  choose camera, exit to normal Android / change home screen.

## 7. The parent's side (iPhone remote)

### 7.1 Main screen — built for driving **[call, shown to owner]**

```
┌──────────────────────────┐
│ ┌──────────────────────┐ │
│ │   camera picture     │ │
│ │   or current video   │ │
│ │   thumbnail + title  │ │
│ └──────────────────────┘ │
│  ━━━━━━●─────────  12:40 │   progress, display only
│ ┌──────┐┌────────┐┌──────┐
│ │ ⏪10 ││   ⏯    ││ 10⏩ │
│ └──────┘└────────┘└──────┘
│ ┌─────┐┌─────┐┌─────┐┌─────┐
│ │ 🔉− ││ 🔊+ ││ ☀−  ││ ☀+  │
│ └─────┘└─────┘└─────┘└─────┘
│ ┌─────┐┌─────┐┌─────┐┌─────┐
│ │  ⏮  ││  ⏭  ││ 🔒  ││ 😴  │
│ └─────┘└─────┘└─────┘└─────┘
│        [ Videos ]        │
└──────────────────────────┘
```

- Very large buttons, no thin sliders. Volume and brightness move one step per
  tap, and the current level is shown.
- Each press gives a haptic tick, and the button shows the new state only after
  the Android confirms it.
- The top area shows the camera picture whenever the camera is on, otherwise
  the current video's thumbnail and title. Tapping it turns the camera on or
  off.
- Lock and Sleep buttons show clearly whether they are on.
- Works in portrait and landscape. Keeps the iPhone's screen awake while open.
- A plain status line when not connected: "Searching…", or "Not connected —
  is the hotspot on?".

### 7.2 Videos screen — for when stopped **[call]**

- The Android's library as a list with big rows (thumbnail, title, a mark for
  partly watched), in the same sections. Tap to play.
- A draggable seek bar for the current video lives here, not on the main
  screen.

### 7.3 Connecting

- No setup. On opening, the remote tries the address that worked last time
  first, then looks for the Android on the hotspot. Target: controls usable
  about one second after opening when the address has not changed.
- On connect, the Android sends its complete current state. From then on it
  sends changes, and the playback position about once a second.
- If the connection drops, the remote retries quietly and shows the status
  line.

### 7.4 Several remotes **[decided]**

- The Android accepts any number of remotes at once. All see the same state.
- Commands are applied in the order they arrive; the last one wins. No
  "who is in control" concept.
- The camera picture goes to every remote that has it open.

## 8. Connection — approaches considered

| | How | Second parent gets | Trade-off |
|---|---|---|---|
| **A. Wi-Fi only** | Android runs a small local server. Driver's iPhone (the hotspot) connects directly. Second parent's phone auto-joins the hotspot via Family Sharing and reaches the Android over IPv6. | Controls and camera | Simplest: one connection type. Depends on the unconfirmed IPv6 path between joined devices. |
| **B. Bluetooth for controls** | As A for the driver. The Android also accepts controls over Bluetooth LE; the second parent's phone uses that. | Controls, no camera, no thumbnails | Works with no hotspot joining at all. A second connection type to build and test. |
| **C. VPS relay** | Second parent's phone and the Android both connect out to the owner's server. | Controls and camera | Needs mobile signal, uses data in both directions, needs login and encryption for a camera pointed at a child, and adds a third thing to deploy and run. |

**Chosen: A, with B as the fallback for the second parent only. [decided]**
C is out unless the family later wants to look in from outside the car.

### 8.1 Connection test comes first

Before anything else is built, a small throwaway test on the family's real
phones answers five questions:

1. Can an app on the hotspot iPhone open a connection to the Android (IPv4)?
2. Can it find the Android by itself (service discovery and/or trying the
   hotspot's small address range)?
3. Can an app on a second iPhone joined to the hotspot reach the Android over
   IPv4?
4. If not, can it reach it over IPv6, and can it find it?
5. At the start of a trip, with the car set up as usual (including CarPlay if
   the family uses it), does the Android join the hotspot with no action on
   the iPhone, and does the link stay up for a whole drive?

The owner has the phones; the builder works on the owner's Mac. The test apps
are installed from that Mac and must explain themselves on screen: each shows
plainly which of the questions passed and failed, so the owner can run them in
the car and report back. **[call]**

Outcomes:

- 1 or 2 fail → stop and come back to the owner; the whole local approach
  needs rethinking.
- 5 fails → come back to the owner with what was seen. One action on the
  iPhone per trip may be acceptable to them; that is their decision.
- 3 or 4 pass → the second parent uses approach A.
- 3 and 4 fail → the second parent uses approach B. The driver's side is
  unaffected, because the driver's iPhone is always the hotspot.

So that B stays cheap, commands and state are defined as small messages that do
not assume Wi-Fi. B's own design is written only if the test calls for it.

### 8.2 Shape of the link **[call]**

- The Android is the server; remotes are clients.
- One channel for commands and state (small text messages).
- A separate channel for camera pictures, so a slow picture never delays a
  button press.
- The camera is sent as a stream of still pictures, about 10 per second at
  roughly 640×480. This is enough to see whether a child is asleep, is simple
  to build on both sides, and avoids video-call machinery.
- Thumbnails and the library list are fetched on request.
- No encryption or login on the link; the hotspot's password is the boundary.
- Messages carry a version number, so a remote and an Android app that are out
  of step can say so instead of misbehaving.
- The state also carries the player phone's battery (`batteryPercent`, null
  when unknown, and `charging`, meaning plugged in), which the remote shows in
  its header. Both fields have defaults, so they came without a version bump:
  an older remote ignores them and a state from an older player has none.

## 9. Tools — approaches considered

| | What | Trade-off |
|---|---|---|
| **Kotlin Multiplatform** | Child side is a fully native Android app. The remote (screens, connection, messages) is shared Kotlin with Compose Multiplatform, running on iPhone. | The hard parts (boot, kiosk, player, camera, server) are all on Android, where native is strongest. Remote can later run on Android too. Shared-UI tooling on iOS is newer than the alternatives. |
| Flutter | One codebase for everything. | Mature, but the Android-only hard parts need native code bridged in anyway. |
| Two native apps (Kotlin + Swift) | Nothing shared but the message format. | Best native feel on iPhone; the message format is written twice and no path to a remote on Android. |
| Web page as remote | The Android serves a page; parents open it in Safari. | No iPhone app to build or install, but finding the Android from a browser is brittle and it feels less like an app. |

**Chosen: Kotlin Multiplatform. [call — the owner asked for "multiplatform"
and did not object when this was proposed]**

## 10. Left to the builder

- Libraries, module layout, port numbers, message format details.
- Exact discovery method(s), guided by the connection test.
- Minimum OS versions. The Android target is exactly the child's phone
  (Galaxy Note 20, Android 13); nothing older needs supporting. For iOS, whatever the two
  iPhones currently run.
- Step sizes for volume and brightness.
- Visual styling. Keep it plain: dark, high contrast, large type. The child's
  grid should be friendly; the remote should be legible in daylight on a
  dashboard.
- How the Android stays reachable with the screen off, and how it wakes.
- Test approach. The message handling and player state logic should be
  testable without phones; the hotspot behaviour can only be checked on real
  devices.

## 11. Build order

1. Connection test on real phones (section 8.1). Decides the second parent's
   path.
2. Android: library and player with on-screen controls.
3. Link and iPhone remote: main screen, Videos screen, several remotes.
4. Lock mode, home-screen role, start after boot, parent settings.
5. Camera and Sleep.
6. Second parent: confirm approach A on real phones, or design and build B.

Each step leaves something usable in the car.

## 12. Open items for the owner

Answered: child's age, the Android model, the second parent's phone, who
creates the hotspot, that the Android joins it by itself, and the Apple
developer account.

Still assumed, to be confirmed when reading this:

- The Note 10 is dedicated to this: the app becomes its home screen and it has
  no lock-screen PIN. It does not need to be wiped for the first version.
- Both iPhones are in the same Family Sharing group.
- Whether wireless CarPlay is used on the driver's iPhone is unknown; the
  connection test covers it either way.

## Amendment 2026-12-07: any shared Wi-Fi

The owner asked for the remote to work on any Wi-Fi both phones share, not only the hotspot.
On such a network the remote finds the player by its Bonjour name (`backseat`, `_backseat._tcp`).
The hotspot path is unchanged: remembered address first, then the sweep of the hotspot range.
Anyone on the same Wi-Fi who runs the remote can control the player, as there is no pairing; the
owner accepted this for the hotspot, and it now holds for the home Wi-Fi too.

## Amendment 2026-12-10: Bluetooth LE link

The owner asked for the remote to work when the phones share no Wi-Fi. Decided with the owner: Wi-Fi
and Bluetooth are tried together; pairing happens once per parent phone, with the system's prompt;
afterwards the remote connects by itself. Written from the code: `protocol/.../Ble.kt` and
`BleFraming.kt`, `child/.../ble/`, `remote/.../ble/` and `RemoteViewModel.kt`.

**Roles.** The player is the GATT server and advertises one service (`83c7cd39-…`, connectable, no
device name). The remote is a central. Nothing goes through Android's or iOS's "Bluetooth devices"
lists beyond the bond itself.

**What goes over it.** Three characteristics:

- *info* (plain read, no encryption): `{"link":1,"protocol":2,"pairing":false}`: the link version, the
  protocol version, and whether the player is in pairing mode. The only thing a stranger can read.
- *to player* (write with response, encrypted): `Cmd` (any command, exactly as over Wi-Fi) and
  `GetLibrary`.
- *from player* (notify, encrypted, its descriptor too): `State` (the full player state, at once on
  subscribing, on every change and at least every 2 s), `Library` (the answer to `GetLibrary`, the
  same JSON as `GET /library`), and `Error` (`bad_message`, `too_large`, `not_paired`).

Messages are UTF-8 JSON of at most 128 KiB, cut into fragments of one header byte (index 0-127,
wrapping; bit 7 marks the last) plus payload. A fragment fits one write or notification (ATT MTU − 3;
the player refuses prepared writes, so on iOS the fragment size is `maximumWriteValueLength(for:
.withoutResponse)`). Because the index wraps, a sender never abandons a message part-way: a fragment
that cannot be sent ends the connection.

**What does not go over it.** The camera picture, thumbnails, and `/ping`. A Bluetooth remote does not
bring the camera back during Sleep and does not count as a camera watcher. Over Bluetooth the remote
shows "No picture over Bluetooth" where the picture would be; every key and the Videos screen (without
thumbnails) work.

**Pairing and the allow-list (player).** The data characteristics need an encrypted link, so the
first write or subscription of a phone without a bond brings up the system pairing prompt on both
phones. A bond is not enough: the player keeps its own list of remotes (by Bluetooth address) and
serves only bonded phones on it. Only a parent adds to it: parent settings → "Add a Bluetooth remote"
opens pairing mode for 2 minutes, and the first bonded phone that writes or subscribes meanwhile is
added; pairing mode then closes. Anything else is refused with ATT error 0x08 (insufficient
authorization) and sent nothing, so a pairing accepted on the player by mistake gives a stranger a
bond, never control. "Forget Bluetooth remotes" empties the list; a subscribed remote is sent
`not_paired` and disconnected. Android lets no app remove a bond, so a forgotten phone can be added
again without a new prompt.

**Never a prompt by accident (remote).** The remote reads *info* first, and subscribes (the step that
can prompt) only when it paired with that player before (it remembers the peripheral's identifier next
to the remembered Wi-Fi host) or *info* says pairing mode is open. Otherwise, once Wi-Fi has had its
first try, it shows "Pair this phone" with the way to open pairing mode, and keeps reading *info*
every second. While it subscribes to a player in pairing mode it shows "Pairing…". A refusal (0x08)
while pairing mode is open is tried again up to five times a second apart (the player may still be
finishing the bond); otherwise, and on `not_paired`, the remote forgets that player and goes back to
the hint. A pairing that fails or is declined is not asked for again for 10 s. Another link or
protocol version in *info* is "Update the app on both phones", unless Wi-Fi is connected.

**Wi-Fi wins (remote).** The Wi-Fi search runs exactly as before, and the Bluetooth link beside it, all
the time the app is in front. The link in use is Wi-Fi whenever Wi-Fi has a matching state, otherwise
Bluetooth when it has one; so a remote connects over whichever answers first, moves to Wi-Fi as soon
as it is found, and falls back to Bluetooth at once when Wi-Fi drops (the Bluetooth link was kept up
meanwhile). The screen shows only the state last reported on the link in use; a command goes over the
link in use only, so none is sent twice. The header says "Bluetooth" instead of "Connected". The same
6-second silence rule closes a dead link; over Bluetooth any fragment counts, since a long library
holds the states back while it is sent. The library is fetched over the link in use when its revision
changes; a new Wi-Fi link fetches it afresh, Bluetooth only when the revision is not the one shown.

**Quiet without Bluetooth.** Bluetooth off, permission denied, or no Bluetooth at all (the desktop
build, the simulator): the remote behaves exactly as before and says nothing. The power alert is
switched off; iOS asks for the permission once, when the remote first starts. No background modes and
no state restoration: Bluetooth runs only while the app is in front, like everything else.

## Amendment 2026-12-10: the parent's remote on Android

The parent role on Android, listed in section 3 as a non-goal for the first version, has been added.
"Backseat Remote" for Android (`remoteApp/`, Gradle `:remote-android`, Android 8.0 / API 26 or newer)
runs the same shared remote as the iPhone: the same screens, view model, discovery and links, from
`remote/` (which gained an Android target); only the platform pieces differ (preferences, the view's
haptic tick, keeping the screen on, Bonjour through `NsdManager`, Bluetooth LE through
`BluetoothGatt`). Like the iPhone it runs only while it is in front.

**How it finds the player.** The same three ways at once as on the iPhone: the address that worked
last time, a sweep, and Bonjour (`_backseat._tcp`, IPv4 addresses only). An Android remote may be
joined to an iPhone's hotspot, be the hotspot the player joined, or share a Wi-Fi with it, so its
sweep is wider: the iPhone hotspot range `172.20.10.2`–`.14`, plus every other host of each private
IPv4 /24 the phone has an address in, read again at every search: its Wi-Fi network and its own
hotspot or tethering interface, at most two networks (at most 13 + 2 × 254 hosts), never mobile
data. All of them are pinged at once, within the same 1.5 s window and 2.2 s bound as before.

**Bluetooth** needs Android 12 or newer ("Nearby devices", asked for once at the first start). Below
12, without the permission, or without Bluetooth LE, the remote is Wi-Fi only and says nothing about
it. The rules are the shared ones; the remembered player is the address Android reports for it,
which stays the same once the phones are bonded.
