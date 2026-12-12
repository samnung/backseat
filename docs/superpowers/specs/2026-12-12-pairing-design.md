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

## 4. Anti-goals

- A second kind of pairing next to this one (the system's Bluetooth pairing must go, not stay as an
  alternative).
- Cryptography written from scratch: no own implementation of a cipher or hash. Only the phones'
  system libraries, plus one well-known big-number library for the pairing arithmetic.
- Anything that makes a paired remote slower to reconnect in the car in a way a parent notices.

## 5. Approaches

The owner chose pairing by a code, once for both links. Within that, three ways were considered:

1. **A code checked by a password-authenticated key exchange (SRP), then one app-level encrypted
   session on both links; system Bluetooth pairing removed.** The six-digit code is never sent and
   cannot be worked out from the exchange: an attacker gets one guess per attempt, and the player
   allows three. Both links run the same session protocol with the same key, so pairing over either
   one covers both. More to build than 2.
2. **A code checked by a plain challenge (a keyed hash of the code), then the same session.** Simpler:
   no big-number arithmetic. But someone who actively sits between the two phones during the two
   minutes of pairing can find the code by trying all million values offline, and then pair their own
   device.
3. **Keep the system's Bluetooth pairing, add code pairing for Wi-Fi only.** Least change to Bluetooth,
   but it is two pairings, keeps the system dialog and the changing-address problem. It contradicts
   what the owner asked for.

**Chosen: 1 [call].** This is how AirPlay and HomeKit pair with a code on a screen. 3 is out by the
owner's decision; 2 saves perhaps a fifth of the work and leaves a real hole in an app that carries a
camera picture of a child.

## 6. How pairing works for the parent

### 6.1 On the player

- Parent settings (behind the PIN, as today) get one row **Add a remote**, replacing "Add a Bluetooth
  remote". It opens a screen with the six-digit code in large digits, the line "Open Backseat Remote on
  your phone and enter this code.", the time left, and Cancel.
- Pairing mode lasts 2 minutes (as the Bluetooth one does today). It ends early when one remote has
  paired, after 3 wrong codes, or on Cancel. Then the code is thrown away; opening the row again makes a
  new one.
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
- Wrong code → **That code did not match.** and the entry is empty again.
- Pairing mode closed meanwhile (time, three wrong codes) → back to **Pair this phone**.
- Success → the remote connects as usual.

No player in reach: unchanged (**Searching…**, **Not connected**).

A paired remote whose player answers "not known" (it was removed there) forgets its pairing and shows
**Pair this phone** again.

## 7. The secure link

One protocol, used on every connection of both links. It lives in `:protocol`, so the player and all
remotes share one implementation and its tests.

### 7.1 Building blocks **[call]**

- SHA-256, HMAC-SHA-256, HKDF (RFC 5869, built on HMAC), AES-256 in counter mode, secure random bytes.
  From the system on each platform: `javax.crypto`/`java.security` on the JVM and Android, CommonCrypto
  and `SecRandomCopyBytes` on iOS. Behind one small `expect`/`actual` interface.
- Messages are sealed with AES-256-CTR, then HMAC-SHA-256 over the ciphertext (encrypt-then-MAC), tag
  cut to 16 bytes, separate keys for encryption and for the MAC. Not AES-GCM: CommonCrypto does not
  offer it to Kotlin, and this construction is available from the system on all platforms and can be
  unit-tested on all of them.
- Using only the system's cryptography keeps the App Store's export-compliance answer at "no"
  (`ITSAppUsesNonExemptEncryption = false`).
- Pairing uses SRP-6a (RFC 5054) with the 3072-bit group and SHA-256. It needs big-number modular
  exponentiation, which iOS has no system API for from Kotlin: use `com.ionspin.kotlin:bignum` in
  common code on every platform (one code path). Check the RFC 5054 test vectors (they use SHA-1 and
  the 1024-bit group, so hash and group are parameters).

### 7.2 Pairing exchange

Runs only while pairing mode is open, one exchange at a time. SRP identity is the fixed text
`backseat`, the password is the six digits as text, the salt is 16 random bytes made by the player with
the code.

1. Remote → player: its public value `A`.
2. Player → remote: `salt`, its public value `B`.
3. Remote → player: proof `M1`.
4. Player → remote: proof `M2`.

Both then hold the SRP key. From it (HKDF, info `backseat pairing v1`) they derive the **pairing key**
(32 bytes) and a key to seal the two closing messages:

5. Player → remote, sealed: the player's id, the id it gives this remote (random, 16 hex characters).
6. Remote → player, sealed: the remote's name (6.1).

The player stores the remote only after message 6 arrived; the remote stores the pairing after message
5 and treats a failure of 6 as "pair again".

Rules: the usual SRP checks (`A`, `B` not zero modulo N, `u` not zero; abort otherwise). A wrong `M1`
counts as a wrong code; the player then answers with an error, and a new exchange may start with the
same code until three have failed. An exchange that stops half-way does not count, but only one runs at
a time and a new start replaces the old one.

The player's id is 16 random hex characters, made once and kept; a remote uses it to recognise its
player among several.

### 7.3 Session, on every connection

1. Remote → player: `Hello` with its remote id and 32 random bytes.
2. Player → remote: `Welcome` with 32 random bytes — or `Error not_paired` when it does not know the
   id, and the connection ends.
3. Both derive four keys with HKDF from the pairing key, salt = both random values, info naming the
   channel (`control`, `camera`, `ble`) and the direction: encryption and MAC key each way.
4. Remote → player: an empty sealed message (`Ready`). Only when it verifies does the player treat the
   connection as a remote: send state, take commands, count a camera watcher. A wrong one ends the
   connection.
5. From then on every message either way is sealed. Each direction counts its messages from zero; the
   counter is the cipher's nonce and is covered by the MAC. A message that does not verify, or is out
   of order, ends the connection.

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
- A new WebSocket `/pair` carries the pairing exchange.
- The paths change (for example under `/v3/`) so that an old remote gets a plain "not found" **[call]**.
- `PROTOCOL_VERSION` becomes 3.

### 7.5 Over Bluetooth

- The data characteristics no longer require an encrypted link, so the system never asks to pair. They
  get new UUIDs (the service UUID stays), and `BLE_LINK_VERSION` becomes 2 **[call]**: a phone that
  cached the old ones cannot mix them up.
- The info characteristic also carries the player's id.
- The same pairing exchange and session run over the existing fragment framing. Before a session
  exists the player accepts only pairing and handshake messages.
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
- Tests: the cryptographic pieces against published vectors on JVM and iOS; pairing and session
  end-to-end with the fake Bluetooth port and the in-process server; wrong code, three wrong codes,
  expiry, removed remote, tampered message, replayed handshake.

## 10. Things to prove early

- SRP with the 3072-bit group in pure Kotlin on a real iPhone and on the player's phone: one pairing
  should take well under two seconds. If it does not, fall back to the 2048-bit group.
- Pairing over Bluetooth: the exchange is about 1 KB each way, through the existing framing.
- Whether an iPhone still connects quickly over Bluetooth to characteristics that need no encryption
  when an old system bond exists.

## 11. Open items for the owner

- Encryption is included (section 2). Say so if it should be authentication only.
- Remote names are the kind of phone, not a personal name (6.1).
