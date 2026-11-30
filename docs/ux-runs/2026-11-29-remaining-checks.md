# Remaining checks on the TV (2026-11-29, 23:00–23:12)

Debug build 0.1.2 (Cindercast). StbEmu not running. Family-friendly channels and a G-rated film only; nothing on demand played
longer than about 10 s, so no history was saved. Screenshots were taken with the debug capture switch and deleted; the log was
scanned (no addresses, MACs or tokens) and deleted; the stick was put back to sleep.

| Check | Result |
|---|---|
| Live TV: Sort A to Z | **Pass.** KIDS (46 channels) loaded and sorted ("24/7 ..." first, then A, B ...); set back to Number. |
| Live player banner with guide data | **Pass.** STARZ KIDS & FAMILY: programme, times, "1 min left", progress bar, next programme. |
| Live player: Left list, Down, Select | **Pass.** Switched to the next channel (one new stream link); the banner updated. |
| VOD position bar | **Pass** after a fix (below): marker at 0:00, "-1:32:12 of 1:32:12", hint "Left / Right: skip". |
| TV Guide: Back from a channel opened in the grid | **Pass.** Focus returns to the same programme cell. |

## Bug found and fixed
**A movie opened from the Movies grid would not play** ("This title is not available."), although create_link answered HTTP 200.
When a player opened, the app dropped the browse list of every tab except the screen the player was opened from. That screen was
the movie's page, so the Movies list was dropped, and the player reads the title from that list. Now the lists of all tabs still
on the back stack are kept. This also explains the one-off "not available" seen on the fake portal on 2026-11-21 (docs/TODO.md).
Checked: Monsters, Inc. from DISNEY+ | ENGLISH MOVIES played (first frame 2.2 s); Back returned to Play.

## Notes
- Live channels this evening ran about 2:10 to 2:30 behind live by the stream's own clock ("-2:11 behind live · can go back
  0:22"). The stream holds only about 22 s, so the rest of the delay is upstream at the provider.
- Not checked: channel logos (still empty placeholders), the Profiles manager Back button (needs the PIN), a preview stress test.
