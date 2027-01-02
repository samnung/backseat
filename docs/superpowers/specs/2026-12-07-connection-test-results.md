# Connection test results

Spec: `2026-12-07-backseat-design.md`, section 8.1. The report below comes from two
small test apps in `probe/`. They are gone, as the real apps can do nearly all of
the rest; the last commit that has them is `aa0eb1d`.

Global IPv6 prefixes are shortened to `2001:x` in this file; link-local and
hotspot IPv4 addresses are left as reported.

## Status

| Question | Result | Route that worked |
|---|---|---|
| Q1 Hotspot iPhone can open a connection to the Android (IPv4) | **PASS** | `172.20.10.2:8765`, answered in 0.08 s |
| Q2 Hotspot iPhone can find the Android by itself | **PASS** | both: sweep of `172.20.10.2…14`, and Bonjour `_backseat._tcp` |
| Q3 Joined iPhone reaches the Android over IPv4 | not run yet | needs the second iPhone |
| Q4 Joined iPhone reaches and finds it over IPv6 | not run yet | needs the second iPhone |
| Q5 Android joins by itself at trip start and stays up | not run yet | needs a drive; see the note below |

**Decision so far (spec 8.1):** Q1 and Q2 passed, so the local approach stands
and the link and remote can be built. The second parent's path waits for Q3/Q4.

## Still to run

With the real apps, the car set up as on a normal trip (CarPlay as usual) and
the hotspot settings screen left closed.

**Q5, on a drive.** Restart the Android, leave it alone and drive a normal trip.
Pass: the driver's remote, whenever it is opened on the way, connects over Wi-Fi
without the hotspot being touched on the iPhone.

**Q3, with the second iPhone** joined to the driver's hotspot and paired with the
player. Pass: its remote connects and the header does not say "Bluetooth". The
remote uses only IPv4 addresses on Wi-Fi, so this is always the IPv4 route. Then, with
both remotes open:

- both show the same state, and a change made on one appears on the other within
  a second;
- pressing buttons on both at once leaves the player in the state of the last
  press, with no hang;
- the camera picture shows on both at once;
- closing one remote does not disturb the other.

**Q4, only if Q3 fails.** The remote skips IPv6 addresses, so it cannot answer
this by itself. Either run the old test apps from `aa0eb1d` on both phones, or
start a development build from Xcode with `BACKSEAT_HOST` set to the Android's
global IPv6 address.

What follows from the results:

| Result | Then |
|---|---|
| Q3 passes | Nothing to change |
| Q3 fails, Q4 passes | The remote has to take the player's IPv6 addresses from Bonjour as well |
| Q3 and Q4 fail | The second parent has Bluetooth: the controls work, without camera and sound |
| Q5 fails | The owner decides whether one action on the iPhone per trip is acceptable |

## Run 1 — desk test, 2026-12-07

Setup: driver's iPhone 17 (iOS 27.2.1) with Personal Hotspot on, child's Galaxy
Note 20 (Android 13) joined to it, both on a desk. Not in the car, no CarPlay.

### Driver's iPhone (the hotspot)

```
Role: This phone is the hotspot
iOS: 27.2.1
Typed address: (none)

C1 IPv4 direct: PASS - 172.20.10.2 answered in 0.08 s (it saw us as 172.20.10.1)
C2 Found by Bonjour: PASS - "backseat" TXT: ll=fe80::f039:16ff:fe4a:523e v6=2001:x:f039:16ff:fe4a:523e,2001:x:ed2b:bfa0:7ec4:27b8
C3 Connect to Bonjour result: PASS - IPv6 [fe80::f039:16ff:fe4a:523e%bridge100]:8765 (it saw us as fe80::f82a:e2ff:fea3:e864%wlan0)
C4 Same, IPv6 only: PASS - IPv6 [fe80::f039:16ff:fe4a:523e%bridge100]:8765 (it saw us as fe80::f82a:e2ff:fea3:e864%wlan0)
C5 IPv6 literal: PASS - [2001:x:f039:16ff:fe4a:523e] answered (it saw us as 2001:x:4a6:4530:2967:85ee)
C6 Typed address: FAIL - no address typed

Q1 hotspot phone reaches the Android by IPv4 (C1): PASS
Q2 hotspot phone reaches the Android by IPv4 or Bonjour (C1 or C2): PASS
Q3 joined phone reaches the Android by IPv4 (C1): run this on the other iPhone
Q4 joined phone reaches the Android by IPv6 (C4 or C5): run this on the other iPhone
Q5 Android keeps serving while the screen is off: read the log on the Android
```

C6 "FAIL" only means no address was typed; it is not a failed route.

### Android log (read over USB), around the hotspot join

```
15:31:03 (boot+19764s) wifi lost                      <- left the home Wi-Fi
15:31:04 (boot+19765s) wifi joined
15:31:04 (boot+19765s) addresses: v4=[172.20.10.2] ll=[fe80::f039:16ff:fe4a:523e] v6=[] gateway=172.20.10.1
15:31:04 (boot+19765s) bonjour registering v6= ll=fe80::f039:16ff:fe4a:523e
15:31:04 (boot+19766s) addresses: v4=[172.20.10.2] ll=[fe80::…:523e] v6=[2001:x:f039:16ff:fe4a:523e, 2001:x:ed2b:bfa0:7ec4:27b8] gateway=172.20.10.1
15:31:04 (boot+19766s) bonjour unregistering
15:31:05 (boot+19766s) bonjour unregistered 'backseat'
15:31:05 (boot+19766s) bonjour registering v6=2001:x:…,2001:x:… ll=fe80::…:523e
15:31:06 (boot+19767s) bonjour registered as 'backseat' …
15:32:02 (boot+19823s) request GET /ping from 2001:x:4a6:4530:2967:85ee (v6)      <- first Run all
15:32:02 (boot+19823s) request GET /ping from fe80::f82a:e2ff:fea3:e864%wlan0 (v6)
15:32:05 (boot+19826s) request GET /ping from 172.20.10.1 (v4)                    <- second Run all
15:32:05 (boot+19826s) request GET /ping from 2001:x:4a6:4530:2967:85ee (v6)
15:32:05 (boot+19826s) request GET /ping from fe80::f82a:e2ff:fea3:e864%wlan0 (v6)
```

### What this run shows beyond Q1 and Q2

- The Android got `172.20.10.2`, the first client address; the IPv4 sweep found
  it in 0.08 s. A remembered address plus the sweep is enough for the driver's
  remote to connect well inside the one-second target.
- The hotspot hands the Android a **global IPv6 address** as well as link-local,
  and the hotspot iPhone can reach it both ways, through Network.framework and
  through URLSession. Whether a *joined* iPhone can do the same is Q4.
- The address burst on joining (first no IPv6, a second later two IPv6
  addresses) was handled: the Bonjour service re-registered once and kept the
  name `backseat`.
- The first `Run all` produced no IPv4 request on the Android and the second
  did. That fits the iOS Local Network prompt being answered between the two.
- The Android switched from the home Wi-Fi to the hotspot within a second of
  the hotspot appearing. That is encouraging for Q5 but is not the car test:
  the hotspot was switched on by hand.
