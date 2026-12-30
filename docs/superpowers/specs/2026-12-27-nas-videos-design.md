# Shows from the NAS: design

Issue #41. Approved by the owner on 2026-12-28. Builds on the branch `episode-limit` (#44), which holds the languages (#45).

## Why

New videos are on the NAS at home. To get them to the player, the owner takes the phone out of the car,
plugs it into the computer and copies them with OpenMTP: whole folders and whole shows, not single
episodes. The phone is on the home Wi-Fi while the car is parked at the house, so it can fetch them itself.

## Decided by the owner

- The unit is a whole show, a folder.
- Shows are ticked on the remote, and the player downloads them (approach A).
- Nothing is deleted automatically (from #33: additive only, for now).

Everything else below is proposed here.

## Approaches

- **A. Tick shows on the remote; the player downloads them. [decided]** Matches how the owner chooses, and
  shows sizes before the phone is full. Needs a sign-in and a new screen on the remote.
- **B. One folder on the NAS, all of which is downloaded.** Less to build, but each show is stored twice or
  has to be moved, and the remote does not show what fits or how far it is.
- **The iPhone's Files app**, which can open a NAS: the videos go through the iPhone, are picked by hand,
  and both apps stay open. It needs no work and stays possible.
- **Through the parent's phone, copied to the player on a drive.** Asked about by the owner on 2026-12-28.
  Needs no Wi-Fi at the parked car, but copying waits while a video plays, which is most of a drive; the
  parent's phone needs room for the show, and warms up with the hotspot on. Picking a whole folder on the
  iPhone could be added later, for when the car is not at home.

## What the parent sees

**From the NAS**, a key at the top of the player's videos on the remote, on iPhone and Android.

1. **Sign in, once.** The NAS (those found on the network are offered, or its address is typed), the shared
   folder's name, user name and password. A line advises a NAS user who can only read that folder.
2. **Choose the folder with the shows**, by opening folders.
3. **The shows.** Each folder inside is a row with a box:

```
From the NAS                12 GB free
[x] Krtek          49 videos   3.1 GB   On the player
[x] Bluey          52 videos   8.4 GB   Copying 14 of 52
[ ] Pat a Mat      90 videos   6.0 GB
```

- Folders inside a show (seasons) belong to it. Single videos lying beside the shows are not offered.
- The first tick that would not fit says so: "Needs 2 GB more". It can still be ticked: what fits is copied.
- One line says how it stands, or why it waits: a video is playing, the battery, no room, the NAS not
  found, the sign-in refused.
- Unticking stops the copying and deletes nothing. **Forget this NAS** removes the sign-in and all ticks.
- The app can be closed after ticking. Ticks are kept on the player, so both parents see the same ones.
- The player shows nothing new; the videos appear in its library as sections, as if copied by cable.

## When the player downloads

- On Wi-Fi that Android does not call metered, with the NAS in reach. Never over mobile data.
- Nothing plays, and Sleep, the camera and the sound are off, as with copying between the phones.
- Charging, or the battery above 50 %. Copying between the phones stops at 20 %; this runs unattended in a
  parked car, and must not leave an empty phone for the morning. The owner says the parked player is on the
  home Wi-Fi and slowly runs down (2026-12-28). It has charged on the way, so arriving home, when it joins the
  network, is the best moment, and the download starts then.
- At least 1 GB stays free.
- It looks for new episodes of ticked shows when it joins a network, after a tick, and every 3 hours.
- It gives way to a remote that is copying a video to the player, and goes on afterwards.

## What it copies

- To `Movies/<show>/<folders inside>/<file>`. Files whose type Android knows as video; others are skipped.
- One at a time, in the order of their names, so the first episodes are there first.
- **A video that is already on the player is not copied again**, those copied by cable included. The screen
  compares name and size; before a download the content decides, by the same fingerprint as between the phones.
- An episode that was downloaded and later removed from the player does not come back, until its show is
  unticked and ticked again.
- An interrupted download goes on where it stopped, also after a restart. A video appears only when it is
  whole: its size and fingerprint agree with the NAS, and the file there has not changed meanwhile.

## How

- **SMB on the player**, version 2.1 or newer, with signing required. Library: smbj 0.15.0 (Apache-2.0). It was
  reported to be slow on Android (6 MB/s), so it was tried first, on 2026-12-28, on an Android 13 emulator
  against Samba 4.21: 22 to 35 MB/s signed, 18 to 36 MB/s encrypted, the bytes identical to the original.
  Reading 1 MiB at a time, one after another, is fast enough. jcifs 3 was faster (85 MB/s), but is LGPL-2.1,
  and either is about as fast as the Wi-Fi or faster.
- Behind an interface of its own, so choosing and resuming are tested without a NAS.
- Videos go in through the existing inbox (`MediaStoreVideoInbox`); no new Android permission is needed.
- The remote asks over a new sealed Wi-Fi socket, `/v3/nas`, request by request, as `/v3/files` does. Not over
  Bluetooth. A new field in the player's state, with a default, says that it knows this; the protocol stays at 3.
- All new texts in the eight languages.

## The password

- Goes from the remote to the player over the sealed link only, and is not kept on the remote.
- On the player it is encrypted with a key in the Android Keystore, as the pairings are. It is never sent
  back to a remote and never logged.
- The player signs in only to a server that identifies itself as the same NAS as the first time. That keeps
  it from offering the login to whatever has the same address on another network. It does not stop
  somebody who deliberately imitates the NAS; hence the advice to use a user who can only read that folder.

## Added after the first try (30 December)

- **A NAS open to everybody.** User and password left empty: the player comes as a guest, and if that is
  refused, without any name. Such a session can be neither signed nor encrypted. With a password typed, being
  let in as a guest only is still refused.
- **Two bars.** The whole: what is here of all the ticked shows, by size, the half of the current video
  included; it does not shrink when the downloading waits. Under it the current file, by name.

## Not now

- **Remove from the player**, for a whole show, from the remote: the next step, its own pull request.
- Playing straight from the NAS, more than one NAS, reaching it from elsewhere.
- Converting videos. One the player cannot play is marked so in its library, as today.
- Choosing single episodes.

## Needs the real phone and NAS

The speed in the parked car, whether the phone stays on the Wi-Fi there overnight, how much battery a large
show takes, and signing in to the owner's NAS.
