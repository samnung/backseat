# Pairing with a code, one secure link for Wi-Fi and Bluetooth — design

Date: 2026-12-12. Issue: #10 (store release list: #25). Builds on `2026-12-07-backseat-design.md` and its
Bluetooth amendment.

Marks: **[decided]** = the owner said so; **[call]** = the writer's choice, open to correction.

## 1. Intent

Backseat is about to be published. Today the player answers every device on its network: anyone on the
same Wi-Fi can control playback and watch the camera picture of the child. Bluetooth already needs
pairing, but through the phones' system pairing, which is a second, different procedure, shows a system
dialog on both phones, and recognises a remote by a Bluetooth address that iPhones change.

The owner wants **one pairing, by a code, done once, valid for both links** **[decided]**.

## 2. Goals

- A remote that was never paired gets nothing from the player beyond what it needs to find it and to
  start pairing: no state, no commands, no video list, no pictures, no camera.
- Pairing is one act: the parent opens "Add a remote" on the player, the player shows a six-digit code,
  the parent types it into the remote. After that the remote works over Wi-Fi and over Bluetooth with
  no further step **[decided]**.
- Pairing works over whichever link is there at that moment (Wi-Fi or Bluetooth).
- Everything between a paired remote and the player is encrypted and authenticated on both links
  **[call]**: the camera picture of a child should not be readable by someone else who has the Wi-Fi
  password. The owner was asked and left this open; it is included because the same key that proves
  who the remote is also encrypts, at little extra cost.
- A parent can see the paired remotes on the player and remove one or all of them.
- No system Bluetooth pairing dialog any more, and a remote is recognised by what it knows (its key),
  not by its Bluetooth address.

## 3. Non-goals

- Forward secrecy. Someone who records the traffic and later extracts the key from one of the phones
  can decrypt the recording. Accepted: it needs both a recording and access to an unlocked phone's
  private storage.
- One remote paired with several players at once. A remote remembers one player, as today; pairing with
  another replaces it.
- Working with the versions before this change. Nobody but the owner has them; both apps are updated
  together and paired once again.
- Hiding that a player exists. A device on the network or in Bluetooth range can still find out that a
  Backseat player is there and whether its pairing mode is open.
- Protection against someone who holds the unlocked player and knows the parent PIN: they can add a
  remote. That is what the PIN is for.
- Pairing that cannot be disturbed. A device on the same network or in Bluetooth range that keeps
  starting pairing attempts can make the parent's attempt fail for as long as it keeps at it. It cannot
  pair itself, and paired remotes are not affected.

## 4. Anti-goals

- A second kind of pairing next to this one (the system's Bluetooth pairing must go, not stay as an
  alternative).
- Cryptographic algorithms that do not come from the phones' own system libraries: no own or
  third-party implementation of a cipher, hash or key agreement. Besides being safer, this keeps the
  App Store's encryption question at "only the operating system's" (no French encryption declaration,
  no export paperwork).
- Anything that makes a paired remote slower to reconnect in the car in a way a parent notices.

## 5. Approaches

The owner chose pairing by a code, once for both links. Within that, four ways were considered:

1. **The system's key agreement (ECDH), the code confirmed digit by digit with commitments, then one
   app-level encrypted session on both links; system Bluetooth pairing removed.** This is how
   Bluetooth's own passkey pairing works, built here from system pieces only. The code is never sent.
   Someone who interferes can learn a digit only by making an attempt at the player fail, and a
   failed attempt makes the code worthless (the player makes a new one), so their chance stays at one
   in a million per code.
2. **A password-authenticated key exchange (SRP, as AirPlay and HomeKit use), then the same session.**
   Slightly stronger on paper and the code can survive a typing mistake. But SRP is not in the system
   libraries: it needs big-number arithmetic from a third-party library in the app, which makes the
   app "use a standard encryption algorithm not provided by the operating system" — the App Store
   then wants a French encryption declaration (or France left out), and it is unproven how fast that
   arithmetic is on an iPhone.
3. **A code checked by a plain challenge (a keyed hash of the code), then the same session.** Simplest.
   But someone who actively sits between the two phones during pairing can find the code by trying
   all million values offline, and then pair their own device.
4. **Keep the system's Bluetooth pairing, add code pairing for Wi-Fi only.** Least change to Bluetooth,
   but it is two pairings, keeps the system dialog and the changing-address problem. It contradicts
   what the owner asked for.

**Chosen: 1 [call].** 4 is out by the owner's decision; 3 leaves a real hole in an app that carries a
camera picture of a child; 2 was the first draft's choice and was dropped after review for the
paperwork and the extra library. The price of 1 is that a wrong code cannot be retried: the parent
types the new one the player shows.

## 6. How pairing works for the parent

### 6.1 On the player

- Parent settings (behind the PIN, as today) get one row **Add a remote**, replacing "Add a Bluetooth
  remote". It opens a screen with the six-digit code in large digits, the line "Open Backseat Remote on
  your phone and enter this code.", the time left, and Cancel.
- Pairing mode lasts 2 minutes (as the Bluetooth one does today). It ends early when one remote has
  paired, after 3 failed attempts, or on Cancel.
- A code is good for one attempt. After a failed attempt (a wrong code, or an exchange that broke off
  after the player had revealed anything, see 7.2) the screen shows a new code at once, with a short
  note that the last one did not match.
- On success the screen says the remote was added and returns to parent settings.
- **Remotes: N** opens a list: each remote with a name and the date it was added, and a way to remove
  it; **Forget all remotes** stays. These replace "Bluetooth remotes: N" and "Forget Bluetooth remotes".
  A removed remote is cut off at once on both links.
- "Turn on Bluetooth" stays as it is. Pairing does not need Bluetooth.
- A remote's name is what the remote reports: its kind of phone ("iPhone", "Android phone"); two
  with the same name are told apart by the date **[call]**. No personal device name is read.

### 6.2 On the remote

While it has no pairing, or its player says it does not know it:

- A player is in reach and its pairing mode is closed → headline **Pair this phone**, detail **On the
  player, open parent settings and tap “Add a remote”.** (today's text, without "Bluetooth").
- A player is in reach and its pairing mode is open → the remote shows a code entry: six digits, a
  number pad, **Enter the code shown on the player**. The sixth digit starts the exchange (**Pairing…**).
- Wrong code → **That code did not match.** / **Enter the code the player shows now.** and the
  entry is empty again. (After a real mistake the player shows a new code; the text must not promise
  one, because a remote cannot be sure the failure reached the real player.)
- Pairing mode closed meanwhile (time, three failed attempts) → back to **Pair this phone**.
- Success → the remote connects as usual.

No player in reach: unchanged (**Searching…**, **Not connected**).

A paired remote whose player answers "not known" (it was removed there) shows **Pair this phone**
again, but keeps its stored pairing and keeps trying it, until a new pairing succeeds and replaces it.
The "not known" answer is not authenticated (the player no longer has that remote's key), so anyone
could fake it; it must never make a remote throw its key away.

## 7. The secure link

One protocol, used on every connection of both links. It lives in `:protocol`, so the player and all
remotes share one implementation and its tests.

### 7.1 Building blocks **[call]**

- SHA-256, HMAC-SHA-256, HKDF (RFC 5869, built on HMAC), AES-256 in counter mode, ECDH on P-256 with
  fresh key pairs, secure random bytes. All from the system on each platform: `javax.crypto` and
  `java.security` on the JVM and Android; CommonCrypto, the Security framework (`SecKey`) and
  `SecRandomCopyBytes` on iOS. Behind one small `expect`/`actual` interface. No other source.
  On iOS the ECDH result must be the raw shared secret (`kSecKeyAlgorithmECDHKeyExchangeStandard`),
  as the JVM's `KeyAgreement("ECDH")` gives; the X9.63 variants hash it first and would not match.
- Public keys travel as uncompressed points (65 bytes). A point the system refuses ends the exchange;
  on the JVM, where the system does not check on import, the code checks that the point is on the
  curve. Key pairs are fresh for every pairing.
- Messages are sealed with AES-256-CTR, then HMAC-SHA-256 over counter and ciphertext
  (encrypt-then-MAC), tag cut to 16 bytes, separate keys for encryption and for the MAC, separate keys
  for each direction. Not AES-GCM: CommonCrypto does not offer it to Kotlin, and this construction is
  available from the system on all platforms and can be unit-tested on all of them.
- The 16-byte counter block of AES-CTR is: the message's number in the upper 8 bytes, the block number
  within the message in the lower 8 bytes, both starting at zero. Never the message number alone: the
  key streams of neighbouring messages would overlap.

### 7.2 Pairing exchange

Modelled on the passkey entry of Bluetooth LE Secure Connections (Bluetooth Core Specification, Vol 3,
Part H, 2.3.5.6.3), with one round per decimal digit instead of per bit **[call]**. It runs only while
pairing mode is open, and one exchange at a time: a second one is refused until the first has finished,
failed, or gone 5 seconds without a message.

1. Remote → player: its public key `PKr`. Player → remote: its public key `PKp`. Both compute the
   ECDH secret.
2. For each of the six digits `d1..d6`, in order:
   - the remote draws 32 random bytes `Nr`, sends the commitment
     `HMAC(key = Nr, "r" | PKr | PKp | round | digit)`;
   - the player draws `Np`, sends `HMAC(key = Np, "p" | PKp | PKr | round | digit)`;
   - the player sends `Np`; the remote checks the player's commitment with its own digit, and on a
     mismatch stops without sending `Nr` (it says so, so the player need not wait for the timeout);
   - the remote sends `Nr`; the player checks likewise, and on a mismatch stops.
   The player reveals first, always. From the moment it has sent an `Np`, anything but a complete,
   correct exchange is a failed attempt and costs the code.
3. Both derive, with HKDF from the ECDH secret (salt: a hash of everything sent so far; info
   `backseat pairing v1` and the six digits), the **pairing key** (32 bytes) and keys to seal the
   closing messages, per direction. With the digits in the derivation, the closing messages only
   verify between two sides that used the same code, whatever their state machines did.
4. Player → remote, sealed: the player's id, and the id it gives this remote (random, 16 hex
   characters).
5. Remote → player, sealed: the remote's name (6.1).

The player stores the remote only after message 5 verified; the remote stores the pairing after
message 4 verified and treats a failure of 5 as "pair again". A sealed message that does not verify is
a failed attempt.

Details that matter: `Nr` and `Np` are exactly 32 bytes; the commitment is the full 32-byte HMAC, not
shortened; round and digit are one byte each; commitments and tags are compared in constant time.

Why it holds: neither side shows a digit before the other has committed to it, so whoever does not
know the code must guess each digit before learning it (one in ten per round, one in a million for
all six). The order of the reveals decides who can learn a digit by failing: it is the side talking
to the real player, and the player notices that failure and throws the code away (6.1). A device
that pretends to be the player towards a real remote learns nothing, because the remote reveals only
after the other side has shown it knew the digit. The reverse order would be broken: such a device
would learn one digit per try while the real player, seeing nothing, kept its code.

The player's id is 16 random hex characters, made once and kept; a remote uses it to recognise its
player among several.

### 7.3 Session, on every connection

1. Remote → player: `Hello` with its remote id and 32 random bytes.
2. Player → remote: `Welcome` with 32 random bytes — or `Error not_paired` when it does not know the
   id, and the connection ends (see 6.2 for what the remote does with that).
3. Both derive four keys with HKDF from the pairing key, salt = both random values, info naming the
   channel (`control`, `camera`, `ble`) and the direction: encryption and MAC key each way.
4. Remote → player: an empty sealed message (`Ready`). Only when it verifies does the player treat the
   connection as a remote: send state, take commands, count a camera watcher. A wrong one ends the
   connection.
5. From then on every message either way is sealed. Each direction numbers its messages from zero;
   the number goes into the counter block (7.1) and under the MAC, and is not sent: both ends count. A
   message that does not verify ends the connection.

A handshake that is not finished within 5 seconds ends the connection.

### 7.4 Over Wi-Fi

- `GET /ping` stays open to any device on the network (the existing network rule still applies first)
  and now answers JSON: protocol version, the player's id, whether pairing mode is open. The search
  for a player uses it as before.
- `/control` and `/camera` stay WebSockets; each starts with the session handshake, then carries sealed
  messages as binary frames.
- `GET /library` and `GET /thumb/{id}` go away. The video list and the small pictures are asked for
  and answered inside the `/control` session. A picture must not hold up state messages for long:
  one request at a time is enough.
- A new WebSocket `/pair` carries the pairing exchange; it is refused while pairing mode is closed.
- The paths change (for example under `/v3/`) so that an old remote gets a plain "not found" **[call]**.
- `PROTOCOL_VERSION` becomes 3.

### 7.5 Over Bluetooth

- The data characteristics no longer require an encrypted link, so the system never asks to pair. They
  get new UUIDs (the service UUID stays), and `BLE_LINK_VERSION` becomes 2 **[call]**: a phone that
  cached the old ones cannot mix them up.
- The info characteristic also carries the player's id.
- The same pairing exchange and session run over the existing fragment framing. Before a session
  exists the player accepts only pairing and handshake messages. Pairing is about 26 small messages;
  several may share one write or notification if that is needed for speed.
- The player's allow-list of Bluetooth addresses and the check for a system bond go away; the remote
  list of 6.1 replaces them. A remote is known by its id and key.
- As today: no camera and no small pictures over Bluetooth; the video list is sent.
- The remote keeps its current rule: Wi-Fi and Bluetooth are tried together, Wi-Fi wins, Bluetooth
  stays as standby.

### 7.6 Where the keys are kept **[call]**

- Player: remote ids, names, dates and keys, in the app's private storage, with the keys encrypted by
  a key held in the Android Keystore. Not in backups (the app already has backups off).
- iPhone remote: the pairing (player id, remote id, key) in the Keychain, this device only, readable
  after first unlock.
- Android remote: as the player.
- Desktop remote (a development tool): a plain file is enough.

## 8. Moving from today's versions

- The stored Bluetooth allow-list on the player and the remembered Bluetooth player on the remote are
  dropped on first start of the new version.
- The system bond between the owner's phones becomes meaningless; it can be removed in each phone's
  Bluetooth settings by hand. The apps do not touch it.
- Player and remotes must be updated together, then paired once.

## 9. Left to the builder

- Message encoding of the pairing and handshake messages, and how sealed messages are laid out.
- How video-list and picture requests share the `/control` session with state and commands.
- Whether Wi-Fi and Bluetooth now share one request/reply message set (they are nearly the same) or
  keep two.
- Exact screens and wording beyond the texts quoted here, in the existing "Daylight" style; the code
  entry should be usable with one thumb.
- Limits against misuse by an unpaired device: handshake attempts per connection, connections kept
  open without a session.
- Tests: the cryptographic pieces against published vectors on JVM and iOS (HMAC, HKDF, AES-CTR; ECDH
  between the JVM and iOS implementations with fixed keys); pairing and session end-to-end with the
  fake Bluetooth port and the in-process server; wrong code at each digit, a remote that never
  reveals, a "player" that commits without knowing the digit, a new code after a failure,
  three failures, expiry, a second exchange refused, removed remote, faked "not known", tampered
  message, replayed handshake, a public key that is not on the curve.

## 10. Things to prove early

- The system's ECDH from Kotlin on iOS (`SecKeyCreateRandomKey`, `SecKeyCopyKeyExchangeResult`), in
  the app and in the simulator's unit tests, and that its result equals the JVM's for the same keys.
- Pairing over Bluetooth: six rounds through the existing framing should take no more than a few
  seconds on real phones.
- Whether an iPhone still connects quickly over Bluetooth to characteristics that need no encryption
  when an old system bond exists.

## 11. Open items for the owner

- Encryption is included (section 2). Say so if it should be authentication only.
- A code is good for one attempt: after a typing mistake the parent enters the new code the player
  shows (6.1). The alternative that allows retries (approach 2) brings App Store paperwork.
- Remote names are the kind of phone, not a personal name (6.1).

## 12. As built

This section says where the code settled a choice that the sections above left open, and where it differs
from them. Where it disagrees with the text above, this section is right.

1. **One message set for both links** (the choice left open in section 9). Wi-Fi and Bluetooth use the same
   `Request` and `Reply` messages, the same pairing messages and the same handshake. `PROTOCOL_VERSION` is 3 and
   `BLE_LINK_VERSION` is 2. Each message is one WebSocket binary frame, or one message of the Bluetooth framing.
   The first byte of an unsealed message is its type. Pairing: `0x01` RemoteKey, `0x02` PlayerKey, `0x03`
   RemoteCommit, `0x04` PlayerCommitReveal (the player sends its commitment and its reveal in one message),
   `0x05` RemoteReveal, `0x06` PlayerClosing, `0x07` RemoteClosing, `0x08` Failed. Handshake: `0x10` Hello,
   `0x11` Welcome, `0x12` NotPaired. The first sealed message of a session is Ready, sealed with number 0 by the
   remote. After it, every message is sealed and has no type byte: the plain text is the JSON of a `Request` or a
   `Reply`, or, on `/v3/camera`, one JPEG. The exact layouts are in `Session.kt`, `PairingExchange.kt` and
   `Messages.kt` in `:protocol`. The paths are `/v3/ping`, `/v3/pair`, `/v3/control` and `/v3/camera`; the
   old ones answer 404.
2. **The counter block of the seal** is the message's number in 8 bytes followed by 8 zero bytes. The cipher
   counts up in the low 8 bytes, and a message would need 2^64 blocks to carry out of them, so it never does.
   This matters because CommonCrypto's counter mode carries only in the low 64 bits and the JVM carries into
   the high half too: a layout that could carry out of the low half would give different results on an iPhone
   and on Android. (`Seal.kt`, `SystemCrypto.kt`.)
3. **The limits chosen.** Pairing mode lasts 2 minutes and closes after 3 failed attempts; an exchange with no
   message for 5 seconds is over (`PairingDesk`). A session handshake that is not finished in 5 seconds ends
   the connection. On Wi-Fi at most 8 sockets may be in a handshake at once; one more is closed at once. Over
   Bluetooth at most 4 phones may be connected without a session. A message from a remote to the player may be
   at most 64 KiB on Wi-Fi; over Bluetooth a message is at most 128 KiB either way, as sealed. A camera frame is
   at most 64 KiB before sealing (16 bytes more on the wire). The remote accepts a message from the player of up to 16 MiB on
   `/v3/control`.
4. **A failed write of the player's list of remotes fails closed.** If the list cannot be stored, the stored
   entry is removed. After a restart the worst case is that remotes have to pair again; a remote that was
   removed never comes back.
5. **Over Bluetooth, a refusal does not end the connection.** A "not paired" answer, and a handshake not
   finished in 5 seconds, leave the connection open, because the remote still needs it to read the info and to
   pair on it. (On Wi-Fi they end the socket.) The fifth refusal or failed handshake on one connection
   disconnects the phone.
6. **Making room for a new phone** over Bluetooth drops the oldest idle phone without a session first. A phone
   in the middle of pairing, or waiting for its Ready, goes only when no idle one is left.
7. **Retries over Bluetooth.** On one connection the remote tries a stored pairing that the player refused at
   most four times, ten seconds apart. Then it stays on the connection as unpaired, so that the code entry
   stays on the screen. A pairing it has not tried on that connection yet still gets one try, and a new
   connection starts afresh. On Wi-Fi it keeps trying, since every try is a new socket.
8. **Another player in reach.** When only another player is in reach, the remote stays with it, so that it can
   be paired. It leaves when its own player appears, but never while a code is being tried.
9. **The player knows a phone over Bluetooth only from its connect event.** A phone that was already connected
   when the player app restarted is ignored until it connects again.
10. **Not built, on purpose:** a limit per device on sockets in a handshake; a confirmation before "Forget all
    remotes"; entering the code from a hardware keyboard.
11. **A device posing as the player does learn something** (7.2 says it "learns nothing"): one "not this digit"
    per try the parent makes, the digit of the round where the remote stopped. The real player's code does not
    change, because the player never saw that try. It is harmless: about five tries per digit would be needed,
    each one a parent typing the same code again after "The code did not match", within the 2 minutes the code
    lasts.
12. **A phone the player has let go over Bluetooth is answered with an error.** Android's GATT server may keep
    a connection it was asked to drop. While the player holds a phone, every write of it is answered with
    success; once it has let the phone go (pushed out, five refusals, its remote removed), or for a phone it
    never saw connect, a write or a subscription is answered "write not permitted", which the remote's system
    reports as a failed write: the remote ends that connection and makes a new one. A pairing step the player
    does not answer at all ends the remote's connection too.
13. **The two places a remote learns the protocol never move.** `/v3/ping` and the Bluetooth info
    characteristic (in the same service) keep their address and their shape in every later version. A later
    version changes the number they answer with, and adds its new paths and characteristics beside them. "Update
    the app on both phones" can be shown only while these two answer: if they moved, a remote one version behind
    would show "Searching…" and nothing else.
