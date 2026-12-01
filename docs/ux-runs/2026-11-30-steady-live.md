# Steady live playback and the Sports re-search (2026-11-30, 18:08–18:18)

Debug build after 62e751d, during a live NFL game the household was watching (they agreed to one interruption).
StbEmu not running. Read only through the focus dump, uiautomator text and the redacted player log; no screenshots.

## Before
- The game's channel stalled 5 times in the session before the log rolled over (about 3 s each). The log showed the provider
  sometimes publishing the next 7-second segment a few seconds late, and the player stalling about 2 s later: the player had
  almost no video downloaded ahead.
- The Sports games list on the stick was from Wednesday's pass (all ended), so the NFL tab looked empty.

## Steady live
- Channel opened in 1.4 s. `reserve: ahead=2720ms toEdge=24558ms window=24558ms target=57073`: playback starts at the oldest
  segment of the 24.5 s window, so the whole window can be downloaded ahead. The stream is about 57 s behind live.
- Two minutes after: no stalls, no errors (no BEHIND_LIVE_WINDOW). The picture changed between 1280x720 and 1920x1080 on its
  own; that is the provider's stream.

## Sports search
- Opening Sports started a new pass; with the saved list all ended, results showed as they were found (NFL RedZone first).
- The status line still said "Updated 8:31 PM" (Wednesday, no day); fixed to say "Looking for games … · last full check
  Wed 8:31 PM" during such a pass, and to show the day on "Updated". Not yet seen on the TV.
- Not finished during the run (108 of 498 channels after about 2 min).

## Why the Panthers game was never in Sports
It was on a team channel ("NFL: CAROLINA PANTHERS") whose guide is empty. The search skips team channels with no guide
(they say "No details available" all week), so a game on one is never listed. Open question: list the team channels in the
NFL tab anyway, with the live preview showing which carry a game.
