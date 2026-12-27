# Backseat in eight languages: design

Issue #43. Approved by the owner on 2026-12-27, the Czech words included. Builds on the branch `episode-limit` (#44).

## Why

The family uses Czech and English. Once the apps are in the stores, more people can use them in a language
of their own, above all parents reading a warning and somebody setting up the player for the first time.

## Decided by the owner (2026-12-27)

- All major languages now, not only Czech.

Everything else was proposed with the design and approved with it.

## Approaches

- **All languages now. [decided]** Ready for the stores; every new text is then written in all of them.
- **Czech now, the rest shortly before publishing.** Fewer texts to keep up while they still change.

## The languages

English, Czech, German, French, Spanish, Italian, Polish and Portuguese (Brazilian, which readers in
Portugal understand). Any other language gets English. The bundled font has every letter of these; writing
from right to left, and scripts it lacks, are not part of this.

The apps follow the phone. There is no switch inside them: iOS and Android 13 and newer let the owner
choose a language for one app, and both apps are listed there.

## How

- **The remote** keeps its texts with the shared code, as Compose resources: one set for iPhone, Android and
  desktop. Numbers use the language's own plural forms (Czech: 1 díl, 2 díly, 5 dílů).
- **The player and the Android remote's notifications** use Android's own string files.
- **The iPhone's** permission questions and notifications: the questions in `InfoPlist.strings` files, the
  notifications from the shared texts.
- Decimal commas where the language has them (3,2 GB). Names people gave (folders, videos) are never
  translated. Nor are Backseat, Wi-Fi, Bluetooth and PIN.
- What screen readers say is translated like everything else.
- Log lines, and what the phones say to each other, stay as they are.

## Tone

Formal to parents where a language makes the difference (vykání, Sie, vous, Lei), except Spanish, Polish and
Portuguese, whose apps mostly avoid or drop it. The child's note is informal everywhere.

## Keeping them right

- A test fails when a language lacks a text, has one too many, or a different set of placeholders or plural
  forms. New texts therefore cannot be forgotten.
- The layout tests of the remote run in every language, and in a made-up one 40 % longer than English. Short
  words on keys may shrink a little, but are never cut off.
- The Czech is checked by the owner. The other six are translated by Claude and read by nobody else: the
  README says so and asks for corrections.

## Czech words

| English | Czech |
|---|---|
| player, remote | přehrávač, ovladač |
| Connected, Searching…, Not connected | Připojeno, Hledám…, Nepřipojeno |
| Camera, Night, Sound, Limit | Kamera, Noc, Zvuk, Limit |
| 2 left | Ještě 2 |
| Volume, Light | Hlasitost, Jas |
| Lock, Locked | Zámek, Zamčeno |
| Sleep, Sleeping | Spánek, Spí |
| Videos | Videa |
| No sound, Phone muted | Není zvuk, Ztlumeno |
| Nothing playing, Episodes over | Nic nehraje, Díly skončily |
| Pair this phone | Spárujte tento telefon |
| Parent settings, Add a remote | Nastavení pro rodiče, Přidat ovladač |
| On the player, On this phone | V přehrávači, V telefonu |
| Only on the player | Jen v přehrávači |
| Copy, Not now, Turn off, Keep | Kopírovat, Teď ne, Vypnout, Ponechat |
| Copy all, Copy none | Vše, Nic |
| That's the end. Ask your parents. | To je konec. Zeptej se rodičů. |

Warnings, as whole sentences:

- "No sound from the car" – "Z auta není nic slyšet"
- "This phone's volume is off" – "Tento telefon má vypnutou hlasitost"
- "You can hear neither the car nor the alarm. Turn the volume up." – "Neuslyšíte auto ani upozornění.
  Přidejte hlasitost."
- "Not listening to the car any more" – "Auto už není slyšet, poslech skončil"
- "Open Backseat Remote and turn Sound on again." – "Otevřete Backseat Remote a znovu zapněte Zvuk."

## Not now

- The README, the privacy policy and the store pages.
- A language switch inside the apps.

## Needs real phones

Both apps in Czech on the Note 20 and the iPhone, and a permission question in Czech.
