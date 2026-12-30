# Let the parked phone sleep: design

Approved by the owner on 2026-12-28, with the test on the phone first. Builds on the branch `nas-videos` (#46).

## Why

The player's phone usually stays in the parked car, on its battery and on the home Wi-Fi, and slowly runs
down. The player takes a wake lock and a high-performance Wi-Fi lock when it starts and holds both until it
is closed (`PlayerService.acquireLocks`), whether anything plays or not. So the processor never sleeps and
the Wi-Fi never saves power.

Measured on the player's phone, from its own battery statistics of 27–28 December: 2321 mAh in 21.8 hours
on battery, 2317 of them with the screen off, about 2.5 % of the battery an hour. The processor did not sleep
at all in that time, and the player's wake lock was held for all of it.

It also matters for the NAS: shows are downloaded only above 50 % or while charging.

## What must not get worse

- A remote reaches the parked phone, with the screen off, for a child asleep in the car in front of the house.
- Nothing changes while driving, during Sleep, or on a charger.

## What is known, and what is not

- An app left out of battery optimisation, which setup asks for, "can use the network and hold partial wake
  locks during Doze" (developer.android.com, Doze and App Standby).
- Android's documentation does not say whether an incoming connection wakes a sleeping phone. That is up to
  the phone's Wi-Fi and Bluetooth chips. Everything below depends on it.
- An emulator cannot tell: forced into deep Doze it answered every time, also without the exemption, and its
  processor never really sleeps.

## Approaches

- **Sleep, and be woken by a connection. [proposed]** With nothing going on the player lets go of both locks.
  A remote's connection, over Wi-Fi or Bluetooth, wakes it, and it stays awake from then on. Nothing for a
  parent to do. The first connection may take a few seconds longer, and it works only if the chips wake the
  phone.
- **Sleep deeper, Bluetooth only.** The Wi-Fi server stops too. Saves the most, but Bluetooth may not reach
  from the house to the car, which is the very case that matters.
- **Wake up every few minutes and look for a remote.** Does not depend on the chips, but a parent would wait
  minutes for the picture, and waking often costs what sleeping saves.
- **A switch a parent turns when parking.** Simple and certain, and forgotten on most days.

## First the phone, then the code

On the player's phone, before anything is built:

1. **Can it be woken?** A throwaway version of the player that holds both locks only while something goes on,
   and for 2 minutes after, and writes down when the phone slept and what woke it. Unplugged, screen off, left
   alone for an hour; then the remote is opened from inside the house, a few times.
   *Result, 28 December:* after an hour in the car the remote connected in 2 to 5 seconds, against almost at
   once before, every time. The phone wrote down that it had slept for
   96 % of the hour before the first of them. Wi-Fi woke it several times and Bluetooth once. In 4.5 hours on
   battery it used 145 mAh, about 0.75 % an hour, a third of what it used before.
2. **How fast does it drain now?** Measured, see above.

(Making the wake lock ineffective from outside, `appops set … WAKE_LOCK ignore`, was the first idea. Tried on
the phone: Android 13 goes on holding the processor awake, so that test would have proved nothing.)

If it does not wake, this design is not built, and we choose again.

3. After building: both again, with the real version.
   *Result, 30 December:* 17 % of the battery in 24 hours, against about 60 % before.

## When the player stays awake

While any of these holds, and for 10 minutes after the last of them:

- a video plays, or the screen is on;
- a remote is connected, or anything has just connected over Wi-Fi or Bluetooth;
- pairing is open (the camera and the microphone run only for a remote that is connected);
- something is copied from a phone or downloaded from the NAS;
- Sleep is on, but at most 4 hours after the last remote left, so that a forgotten Sleep does not cost a
  night. After that the phone can still be reached like a parked one;
- the phone is charging.

Otherwise both locks are let go. One small class decides from these facts and nothing else, so it is tested
without a phone.

## What has to change with it

- **The NAS.** Its "every 3 hours" is a timer that stands still while the phone sleeps. It becomes an alarm
  that Android delivers during Doze too, up to two hours late, set only while a show is ticked. The player stays awake for the look
  and the download.
  What the NAS needs does not count for the four hours of Sleep, and a NAS that does not answer is tried for
  a quarter of an hour and then left until the next alarm, or either would keep the phone awake all night.
- **Being found.** A sleeping phone may not answer Bonjour. The remote already tries the last address first,
  and Bluetooth beside it.
- **A way back.** Parent settings get a switch, **Save battery when parked**, on by default: if a phone turns
  out not to wake reliably, a parent turns it off and has today's behaviour.

## Not now

- A message on the remote that it is waking the player.
- Turning the phone off or on by itself, or anything that depends on noticing that the car is parked.
