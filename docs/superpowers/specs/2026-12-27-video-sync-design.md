# The same videos on both phones: design

Issue #33. Approved by the owner on 2026-12-27. Builds on the branch `car-battery` (#38).

## Why

Sometimes the child needs a video and the Android phone is not around. The parent's iPhone should then
have the same videos and play them itself.

## Decided by the owner (2026-12-27)

- Videos sync automatically between the two phones: what is on one is copied to the other.
- Additive only, for now: syncing never deletes anything.
- The videos are MP4, a few GB in all.
- Some videos can be marked not to be sent to the parent's phone, so they do not fill its storage.

Everything else below was proposed with the design and approved with it.

## Approaches to the copying

- **The existing sealed link, a new path `/v3/files`. [decided]** Same pairing, same encryption, same
  discovery; nothing new to set up. iOS suspends the app soon after it leaves the screen, so copying
  goes on only while the remote is open.
- **System downloads (`URLSession` in the background).** They would go on with the iPhone locked, but
  the system makes the requests itself: they could not use the sealed link, and would need a second
  way of encrypting and authorising. Worth it only if keeping the remote open proves a nuisance.
- **A cloud folder.** Copies anywhere, but needs an account and the internet, and puts the family's
  videos on somebody's server. Against what Backseat is.

## What the parent sees

- **Videos** in the remote gets two places: **On the player**, as today, and **On this phone**.
- **On this phone** works without any connection. A tap plays the video full screen with the system's
  own player. **Add videos** picks them from Photos or Files. The folder is visible in the Files app.
- One quiet line tells how the sync stands: "Copying 2 of 7", "Same on both phones", or why it waits.
  No progress on the main screen, which is for driving.
- A switch, **Keep both phones the same**, on by default once the first copy is confirmed: the first
  time, the remote says how many videos and how much space, and asks.
- Below the videos of this phone is **Only on the player**: each video with its size and a box to tick, and a
  key for a whole folder. One without a tick stays on the player. It can be chosen before the first copy.
- A video removed from this phone loses its tick, so it is not copied again until the parent wants it.
- The player shows nothing new. New videos simply appear.

## When it copies

All of these hold, otherwise it waits and says why:

- the remote is open and connected over Wi-Fi (never over Bluetooth);
- nothing plays on the player, and neither Sleep, the camera nor the sound is on: copying must never
  make a video stutter or delay the picture of a sleeping child;
- not on the iPhone's hotspot, unless the parent taps **Copy now**: it uses no mobile data, but warms
  and drains both phones in the car;
- each phone is charging or above 20 %;
- the phone that receives keeps at least 1 GB free after the copy.

## What counts as the same video

- The content, not the name: the size and a SHA-256 of the first and last MiB. A video renamed or moved
  to another folder on one phone is therefore not copied again, and names are not synced.
- Two different videos with the same name and folder: the copy gets " (2)" in its name. As the content
  decides, both phones then have both, and the next sync finds nothing to do.
- Fingerprints are kept in memory with the file's path, size and time of change, and made again only when
  those change. Each needs only 2 MiB of the file, so after a restart they are simply made anew.
- The folder under `Movies` travels along, so sections are the same on both phones.

## How it copies

- The remote leads, as in everything else: it lists the player's videos with their fingerprints, works
  out what each side misses, and copies one video at a time, smallest first.
- One sealed socket, `/v3/files`: list, get from an offset in pieces of 256 KiB, put from an offset in
  pieces of 48 KiB (they stay under the 64 KiB the player takes in one message from anyone).
  The receiver acknowledges, so neither phone piles up data in memory.
- An interrupted copy goes on where it stopped. A file is shown and playable only when it is whole and
  the SHA-256 of all of it agrees; one that does not agree is thrown away and copied again once.
- **On the player** the video goes to `Movies` through Android's media store, hidden until it is whole.
  This needs no new permission.
- **On the iPhone** it goes to the app's documents, left out of the iCloud backup.
- The player tells in its state that it can sync (a field with a default). The protocol's version stays,
  and an older player simply gets no sync.
- The player takes a video from one remote at a time. A video on its way in is a pending entry of the media
  store; Android itself clears one away that nobody finished within a week.
- Which videos stay on the player is kept on this phone, by their fingerprints: it holds when a video is
  renamed, and another remote has its own choice. Skipping the video being copied stops it and drops what
  came of it. It is only about this phone: what only this phone has still goes to the player.
- Only names inside `Movies` are accepted: no `..`, no absolute path, video files only.

## Not now

- Deleting on both phones, and syncing how far a video was watched.
- Converting videos. One the iPhone cannot play (MKV, WebM) is copied and shown as "Can't play on this
  phone". Videos from the iPhone's camera are often MOV with HEVC; to be tried on the player.
- Copying with the iPhone locked.
- The Android remote. The shared code allows it; its player and storage would be a later step.
- Locking the iPhone for the child. iOS has Guided Access for that; the README will say how.

## Order of work

Each its own pull request, usable by itself:

1. **Player to iPhone**, and playing there. This alone solves the issue.
2. **iPhone to player**: adding videos on the iPhone, and the other direction.

## Needs real phones

The speed over the home Wi-Fi, a copy interrupted by locking the iPhone, a full phone, MOV files from
the iPhone on the player, and that a video playing on the player really does stop the copying.
