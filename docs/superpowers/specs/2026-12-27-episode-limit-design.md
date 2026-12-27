# Stop after so many episodes: design

Issue #42. Approved by the owner on 2026-12-27. Builds on the branch `video-sync-both` (#40).

## Why

The player goes on to the next episode until the folder ends, and then, unless it is locked, the child can
simply start another video. A parent wants to say "two more" once and have it hold.

## Decided by the owner (2026-12-27)

- After the last episode the child can do nothing on the phone. Anything more is between child and parent.
- The player shows a note in the phone's language, and locks.
- The number is set on the remote, each time it is wanted.

Everything else was proposed with the design and approved with it.

## Approaches to setting the number

- **On the remote, each time. [decided]** Fits the day and can be changed on the way; has to be remembered.
- **A fixed rule in the player's settings.** Nothing to remember, but on a long drive somebody has to start
  it again and again.

## On the remote

- A small key in the picture area, bottom right, in the one corner no other key uses. A tap steps through
  **No limit, 1, 2, 3, 5** and round again. The number includes the episode that is playing: 1 is "after
  this one".
- While a limit is set the key is switched on and says **2 left**, on every remote. It works over Bluetooth.
  Where the picture is small the key has no word, only the number.
- Once the last episode is over the remote says **Episodes over** instead of the title. Play starts the next
  episode, without a limit, unless one was set again meanwhile: that is how to give "one more".
- The key is there only when the player can do it, so an older player simply shows none.

## What uses one up

- Every episode that starts, except one a parent starts from a remote. Going on by itself uses one, and so
  does a child's tap on another video. Going on with the same episode after a pause does not.
- When none is left, whatever would start another one ends it instead. So the last episode always plays to
  its end, unless the child leaves it: then that was the last one.
- A file that cannot be played uses nothing up.
- When the folder ends sooner, the player goes back to the list as today, and the rest of the limit stays.
- The limit is gone once it has been used, and when the player's app starts again.

## The end

- The note covers the screen and the player is locked in the same moment, so no tap gets in between.
- The note: a moon, and **To je konec. Zeptej se rodičů.** in Czech, **That's the end. Ask your parents.**
  in any other language. These are the player's first translated texts; the rest stays English for now.
- After a minute the screen goes black and, as nothing keeps it on, off. A touch or the power key shows the
  note again.
- A parent ends it from the remote (Play, or a video of their choice) or on the phone with the corner and the
  PIN. The lock then goes back to what it was before.
- Without a PIN nothing can be locked, so there is no limit either, as with Sleep.
- Sleep on top works as ever; when it ends the note is there again. After a restart of the phone the player
  is still locked, but without the note.

## Not now

- A limit in minutes, or a fixed daily one.
- Choosing the note's words.

## Needs a real phone

The note on the Note 20 after a minute and after the power key, and whether a two-year-old takes it.
