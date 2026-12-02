---
version: 1
slug: "src-palma-pager-settingsactivity-java"
primary_target: "src/palma/pager/SettingsActivity.java"
related_targets: []
---

Scope: the Palma settings surface (`src/palma/pager/SettingsActivity.java` and its sub-pages). Mode: Operate.

Audience and job: the device owner, mid-reading, changing Wi-Fi, light or refresh in one or two taps and going back to the book.
Constraints: grayscale e-ink, 824 x 1648 portrait at 260 dpi, skip-mode refresh; no scrolling, no animation, no icons as sole labels, no small text; native Android Views, sp text, 48 dp targets, system Back works.

## Direction contract

THESIS: Settings as plain statements of state: each setting is one sentence ("Wi-Fi is on, connected to Home") with its two or three actions beside it. Refuses the category default of toggle switches, coloured accents and a long scrolling list.

OWN-WORLD: White ground, black ink only. One sans (system Roboto). 1px black rules between statements; buttons are square 1px-outlined rectangles; the active choice is a reversed black plate with white text. Levels are rows of square cells, the current one reversed. A fore-edge page rail on the right edge, one numbered segment per page, current segment reversed.

STORY: The owner opens Palma, reads the state of Wi-Fi, Bluetooth, light and refresh at a glance, changes one with a tap, turns pages with Vol Down for the rest, and leaves with Back.

FIRST VIEWPORT: Title "Palma" with battery and time under it, a rule, then four ruled statements filling the page: Wi-Fi (Turn off / Choose network), Bluetooth (Turn on / Devices), Front light (a nine-cell brightness scale from Off to 28, a nine-cell warmth scale), Refresh (Full refresh now / Modes). Footer "Page 1 of 3" and "Vol Down: next page". Rail on the right edge.

FORM: Status statements, position 3 of 7 on the grounded list; seed:3cebb728d7945230

FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance

Raises: timetable rack (rank by weight and reversal, never colour), airport signage (sign-scale numbers; retired 2026-12-02 when the light became a scale), manual tab board (fore-edge page rail).
