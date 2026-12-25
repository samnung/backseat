# Seeing and hearing a sleeping child: design

Issue #32. Approved by the owner on 2026-12-25.

## Why

The family gets home, the child sleeps on in the car outside the house, and in winter it is dark
early. Both phones reach the home Wi-Fi. Until now the parent left Sleep and played a muted video at
the lowest brightness, just to have some light for the camera.

Two parts, each its own pull request: the picture in the dark, then sound.

## Approaches to the picture

- **A light on the child's screen.** Known to work (it is what the muted video did), but it is light
  next to a sleeping child.
- **A longer camera exposure.** Disturbs nobody, but gives fewer, noisier pictures, depends on the
  phone's camera, and cannot help in complete darkness.
- **Both, switched separately from the remote. [decided]** The owner compares them in the car; what
  proves useless goes.

## The light

- Only during Sleep, with the remote's existing Light keys, which did nothing there. Every Sleep starts
  black.
- One warm white over the whole screen, ten levels, from the dimmest the screen goes to full; each
  step multiplies the brightness by the same factor, so the low steps are fine.
- It shines only while somebody watches the camera picture **[decided]**. It goes out 5 seconds after
  the last watcher left and fades back in, within a second, at the same level when one returns.
- Lighting up turns the screen on if it went off meanwhile. The video stays paused, the phone locked.
- Leaving Sleep restores the brightness from before; the light's level is not stored.

## Night

- A **Night** button on the picture while the camera is on, in the corner across from Camera. Not only during Sleep.
  The player remembers it.
- With manual exposure of at least 0.1 s, the player sets time and sensitivity itself: up to 0.4 s per
  frame, time before sensitivity, steered by the brightness of the pictures. The cap keeps the picture
  well inside the 3 seconds after which the remote calls it lost.
- Without it, the camera's own exposure at its slowest frame rate, if that is below 15 a second.
- With neither, the button is not shown.

## Sound

- A **Sound** button on the picture, turned on by hand and off again whenever the app starts. It needs the
  microphone permission on the player, a row of its own in the setup, and Wi-Fi.
- With it on, the car is heard with the phone locked, in another app and in silent mode, mixed with other
  apps' sound **[decided]**. A phone call interrupts it and it resumes afterwards.
- With the remote left, only the sound runs: the picture stops, and so does the light in the car. Both
  come back by themselves with the app **[decided]**.
- After 10 seconds in which the remote played nothing from the car it beeps, every 2 seconds, until it is back or Sound is
  turned off **[decided]**; it keeps reconnecting meanwhile. A closed app cannot beep. Quiet in the car is
  not silence on the link: the pieces keep coming. What counts is what the phone played, not what arrived,
  so a speaker that a phone call took and did not give back ends in the beep as well.
- The sound and the beep follow the media volume: turned all the way down, neither is heard. The first try
  on real phones ran into just that, so the Sound button then says "Phone muted".
- On an iPhone that is locked or shows another app, a notification says that the phone is muted or that
  nothing is heard, once that has lasted 3 seconds **[decided]**. Should iOS suspend or end the app, during
  a call for one, it can say nothing any more: while the sound is on, a notification that it stopped is
  always planned a minute ahead and put off every 20 seconds. The Android remote says the first two in the
  notification of its foreground service.
- The player makes quiet sounds up to 30 dB louder and holds loud ones at 70 % of full scale
  **[decided]**: the first real recording had a quiet room at -60 to -80 dB, too quiet to hear.
- The microphone is open only while somebody listens. Pieces Android hands over silenced, because another
  app took the microphone, are not passed on, so that too ends in the beep.
- Uncompressed: 32 kB/s is nothing on Wi-Fi, and it needs no codec on either side.
- The remote starts 160 ms behind against a jittery Wi-Fi. With a second waiting to be played it skips
  what arrives, so it never lags further behind.
- What it costs: background audio on the iPhone; a foreground service with a notification on the Android
  remote; the microphone in the privacy policy and in Google Play's review; battery with the car off.

## Protocol

The command `SetNight(on)`, and `night` and `nightAvailable` in the player's state. While sleeping,
`brightness` is the light's level.

Sound: `soundAvailable` in the player's state, and the socket `/v3/audio` with raw samples, 16 kHz mono
16-bit little-endian, 40 ms a message, sealed with a key of its own channel. The version stays 3: no app with version 3 is out yet.

## Not in this

Alerts for crying or movement.
