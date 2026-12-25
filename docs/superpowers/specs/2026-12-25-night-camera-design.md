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

## Protocol

The command `SetNight(on)`, and `night` and `nightAvailable` in the player's state. While sleeping,
`brightness` is the light's level. The version stays 3: no app with version 3 is out yet.

## Not in this

Alerts for crying or movement.
