---
name: Palma
description: The e-ink system layer for a Boox Palma 1; settings and the clock page, black ink on white paper.
colors:
  ink: "#000000"
  paper: "#FFFFFF"
typography:
  clock:
    fontFamily: "sans-serif (system Roboto)"
    fontSize: "104sp"
    fontWeight: 400
  scale:
    fontFamily: "sans-serif (system Roboto)"
    fontSize: "20sp"
    fontWeight: 400
    fontFeature: "tnum"
  title:
    fontFamily: "sans-serif-medium (system Roboto Medium)"
    fontSize: "34sp"
    fontWeight: 500
  statement:
    fontFamily: "sans-serif (system Roboto)"
    fontSize: "24sp"
    fontWeight: 400
    lineHeight: 1.15
  list-item:
    fontFamily: "sans-serif (system Roboto)"
    fontSize: "22sp"
    fontWeight: 400
  label:
    fontFamily: "sans-serif (system Roboto)"
    fontSize: "20sp"
    fontWeight: 400
  caption:
    fontFamily: "sans-serif (system Roboto)"
    fontSize: "18sp"
    fontWeight: 400
  rail:
    fontFamily: "sans-serif (system Roboto)"
    fontSize: "16sp"
    fontWeight: 400
rounded:
  none: "0dp"
spacing:
  xxs: "4dp"
  xs: "10dp"
  sm: "12dp"
  md: "14dp"
  lg: "20dp"
  xl: "24dp"
  xxl: "28dp"
components:
  button:
    backgroundColor: "{colors.paper}"
    textColor: "{colors.ink}"
    typography: "{typography.label}"
    rounded: "{rounded.none}"
    padding: "0 12dp"
    height: "52dp"
  button-selected:
    backgroundColor: "{colors.ink}"
    textColor: "{colors.paper}"
    typography: "{typography.label}"
    rounded: "{rounded.none}"
    padding: "0 12dp"
    height: "52dp"
  rail-segment:
    backgroundColor: "{colors.paper}"
    textColor: "{colors.ink}"
    typography: "{typography.rail}"
    rounded: "{rounded.none}"
    width: "28dp"
  rail-segment-current:
    backgroundColor: "{colors.ink}"
    textColor: "{colors.paper}"
    typography: "{typography.rail}"
    rounded: "{rounded.none}"
    width: "28dp"
  text-field:
    backgroundColor: "{colors.paper}"
    textColor: "{colors.ink}"
    typography: "{typography.statement}"
    rounded: "{rounded.none}"
    padding: "12dp 14dp"
    height: "60dp"
  list-row:
    backgroundColor: "{colors.paper}"
    textColor: "{colors.ink}"
    typography: "{typography.list-item}"
    height: "64dp"
---

# Design System: Palma

## Overview

**Creative North Star: "The Printed Notice"**

Palma reads like a notice printed on the page of the book you were just reading: black ink, white paper, plain sentences that say how things stand, and a few ruled boxes to change them. It is built for one panel (Boox Palma 1, grayscale e-ink, 824 x 1648 px at density 260, so 507 x 1014 dp in portrait) and one pipeline that draws nothing while content moves and then one update. Every visual decision follows from that: no motion, no scrolling, no pressed states, no colour, because each of those costs a visible e-ink flash or carries meaning the panel cannot show.

The system must sit beside the inkOS launcher and the clock page as one world: flat, square, 1px rules, sentence-case labels. Density is generous: large type (body never below 18sp), 52dp-tall buttons, one setting per ruled band. A screen that does not fit becomes a numbered page, turned with Vol Down or by tapping the fore-edge rail.

Rank is carried by size, weight and reversal (a black plate with white type), never by colour or shade. Levels are chosen, not stepped: the front light is a row of square cells, one per level, and the current level is the reversed cell.

**Key Characteristics:**
- Two inks only: black (#000000) on white (#FFFFFF). No grays, no tints.
- System Roboto only: regular for text, medium for titles, bold for the label that opens a statement.
- State is a sentence: bold label plus its state in words ("Bluetooth is off.").
- Square, 1px-outlined buttons; the active choice is reversed.
- Pages, not scrolling: a right-edge page rail and a "Page n of N" footer. A screen that fits on one page shows no rail.
- Even the text caret is ink: 2dp black, never the system accent.
- No animation, no pressed state, no transitions: one redraw per action.

## Colors

A two-ink palette: printed black on paper white, with reversal as the only emphasis.

### Primary
- **Printed Ink** (`ink`): all text, every 1px rule and outline, and the fill of a reversed plate (selected button, current rail segment).

### Neutral
- **Paper White** (`paper`): the window background, button and field fills, and the text colour inside a reversed plate.

### Named Rules
**The Two-Ink Rule.** Only #000000 and #FFFFFF appear. A grayscale panel turns any tint into a muddy gray and any hue into nothing; emphasis is reversal, weight or size.

**The Reversal Rule.** A black plate with white type means "this is the current one": the selected option in a choice row, the current page on the rail. It is never used for decoration or for a call to action.

## Typography

**Display Font:** system Roboto Medium (`sans-serif-medium`)
**Body Font:** system Roboto (`sans-serif`)

**Character:** The device's own sans, used as plain print. Medium for headings, regular for everything else, bold only for the label that opens a statement. All sizes are in sp so system font scaling still works.

### Hierarchy
- **Clock** (regular, 104sp, font padding off): the time on the clock page only.
- **Scale** (regular, 20sp, tabular figures): the numbers in a level scale's cells.
- **Title** (medium, 34sp): the page title ("Palma", "Refresh and sleep", "Device", "Choose network", "Join network").
- **Statement** (regular, 24sp, line height 1.15, label in bold): one setting stated as a sentence. Also the date on the clock page and the password field text.
- **List item** (regular, 22sp, single line, ellipsized): a network name in the network list.
- **Label** (regular, 20sp): button labels, the status line under the title (battery and time), the clock page status and hint.
- **Caption** (regular, 18sp): footer ("Page 1 of 3", "Vol Down: next page", "Back: return"), "of 28" under the level, the state word at the end of a list row.
- **Rail** (regular, 16sp): page numbers on the fore-edge rail. The smallest size in the system.

### Named Rules
**The Sentence Rule.** A setting is written as one sentence in sentence case: the setting name in bold, then its state in regular weight ("**Wi-Fi** is on, connected to Home."). No title-case labels, no all-caps, no small labels above values.

**The 16sp Floor.** Nothing is set below 16sp, and only the rail numbers go that small; running text starts at 18sp.

## Layout

One fixed device, portrait, 507 x 1014 dp. The status bar is hidden; the window is padded to the navigation bar inset at the bottom.

- **Page frame:** content inset 24dp left, 28dp top, 20dp right and bottom, with a further 28dp kept clear on the right for the page rail.
- **Header:** title, then the status line with 4dp above and 16dp below, then a full-width rule.
- **Statement band:** statement with 20dp above; its button row 14dp below it and 20dp of space after; a 1px rule closes the band. Related sub-settings (Warmth under Front light) share one band without a rule between them.
- **Button rows:** a wrapping flow row with 10dp gaps horizontally and between wrapped lines. Buttons size to their label; they never stretch to fill.
- **Level row:** the minus-side button, the centred number, the plus-side button, 12dp below the statement.
- **Lists:** fixed 64dp rows with a rule under each, 9 rows per page.
- **Footer:** pinned to the bottom of the frame; page position on the left, the next key on the right.
- **Clock page:** 32dp side margins, 96dp top, 48dp bottom; time, date (8dp above, 24dp below), rule, status (16dp above), then the hint pinned at the bottom.

### Named Rules
**The Page Rule.** A screen never scrolls. When content does not fit, it splits into numbered pages: Vol Down and Vol Up turn them, the rail jumps to one, the footer says where you are.

## Elevation & Depth

Fully flat. There are no shadows, no layers, no overlays and no tonal steps. Separation comes from 1px black rules between bands and 1px outlines around controls; emphasis comes from reversal.

### Named Rules
**The One Redraw Rule.** Every user action produces exactly one redraw. No pressed state, no hover, no ripple, no fade, no window animation (the window animation style is null and drawable fade durations are 0). An extra visual state is an extra e-ink flash.

## Shapes

Square everything: 0 radius on buttons, fields and rail segments. Lines are 1 device pixel, not 1dp: full-width rules between bands and outlines on every control. Nothing is clipped, masked or drawn as an icon; every control is a rectangle with a word in it.

## Components

### Buttons
Plain ruled boxes with a word in them, like boxes on a printed form.
- **Shape:** square (0 radius), 1px black outline, white fill.
- **Default:** 20sp label in black, 52dp tall, at least 52dp wide, 12dp side padding, label centred.
- **Selected:** reversed plate, black fill and white label. Used only in choice rows where one option is current (Jump / Black and white, Standard / Gentler, sleep minutes, On / Off).
- **Pressed / Hover / Focus:** none, by design (The One Redraw Rule).
- **Labels:** verbs or named options in sentence case ("Turn off", "Choose network", "Full refresh now", "Refresh modes"). Never glyphs or icons as labels.

### Statements
The core pattern: one 24sp sentence with a bold label stating a setting's state, followed by its action row and closed by a 1px rule. A statement with no label is plain guidance ("Everything else is in Android settings.").

### Inputs / Fields
- **Style:** square, 1px black outline, white fill, 24sp black text, 60dp tall, 12dp / 14dp padding, full width.
- **Focus / Error:** no focus treatment beyond the system caret; errors are written as a sentence in the status line under the title.

### Lists
- **Network row:** 64dp tall, name at 22sp on the left (single line, ellipsized), state word at 18sp on the right ("Connected", "Open", "Locked", "Work login"), 1px rule under each. The whole row is the touch target.

### Navigation
- **Page rail (signature):** a fore-edge tab strip on the right edge, like the thumb tabs of a manual. One segment per page, filling the height equally, drawn 28dp wide inside a 48dp touch cell; each segment is a 1px-outlined box with its page number at 16sp, and the current page is reversed. Shown only when a screen has more than one page.
- **Footer:** caption-size "Page n of N" on the left and the next key on the right ("Vol Down: next page", or "Back: return" on the last page of a sub-screen).
- **Back:** the system Back gesture always works; sub-screens return to the main pages.

### Clock Page
The wake screen in the same world: time at 104sp, date at 24sp, a full-width rule, a 20sp status line, and "Tap to open" at the bottom. No decoration.

## Do's and Don'ts

### Do:
- **Do** use only #000000 and #FFFFFF, and show emphasis by weight, size or a reversed plate.
- **Do** write each setting as one sentence: bold label, then its state in words and numbers.
- **Do** draw controls as square 1px-outlined boxes, at least 52dp tall, with a word as the label.
- **Do** separate bands with full-width 1px black rules.
- **Do** split overflow into numbered pages with the right-edge rail and the "Page n of N" footer.
- **Do** set text in sp, system Roboto, 18sp or larger for running text.
- **Do** make one redraw per action.

### Don't:
- **Don't** use grays, tints, colour or gradients: the panel renders them as mud.
- **Don't** scroll; don't animate; don't add pressed, hover, ripple or fade states.
- **Don't** use toggle switches, sliders or icons as the only label; state is written in words.
- **Don't** round corners or add shadows.
- **Don't** use the reversed plate for anything but the current choice or the current page.
- **Don't** use title case, all caps, or small labels stacked above values.

### Level scale

A row of square cells (nine for light and volume, five for text and display size) sharing 1px rules, each at least 48dp wide and 56dp tall, numbered in 20sp tabular figures. One tap sets that level; the current level is the reversed cell (Reversal Rule). Steps are bunched where the eye notices change: brightness Off, 1, 2, 3, 5, 8, 12, 18, 28; warmth 0 to 24 in threes, with "Cooler" and "Warmer" captions under the ends. Replaced the Dimmer/Brighter buttons around a 64sp number (2026-12-02): stepping by twos was tedious and skipped level 1.

### Sub-page list rows

Networks and per-app refresh share one row: name at 22sp on the left, state at 18sp on the right ("Connected", "Locked", "Default", "Black and white, gentler"), 64dp tall, a 1px rule under each, paged (no scrolling). Duplicate app names carry their source in brackets ("Calculator (Boox)").

### Recent apps (app switcher)

Replaces Android's animated screenshot carousel. The one place Palma uses cards, because the owner asked for a picture of each app: a 2 x 2 grid per page, 12dp gaps. Each card is a 1px black outline, square, no shadow, holding:
- the top of the app's last screen, from Android's own task snapshot, scaled to the card width and shown in greyscale (230dp tall); the app's icon centred on white when there is no snapshot;
- a 1px rule, then the name (20sp medium) and how long ago it was used (18sp: "Now", "12 min ago", "4 h ago");
- a 1px rule and a full-width 52dp "Close" strip.
Tapping the picture or the name switches to the app; the switcher leaves without animation. "Close all" follows the grid. A page's pictures load before it is drawn, so turning a page is one redraw. Opened by holding Vol Down (0.6 s) or the "Recent apps" launcher entry. Snapshots are read over root and never stored.

### System replacements

Palma replaces four of Android's own surfaces, each opened by the usual gesture:
- **Notifications** (swipe down from the top edge): a 14dp touch strip over the top edge, with the system shade switched off (`statusbar-expansion` disable flag) and heads-up banners off. Each notification is a ruled block: "App, 12 min ago" (18sp), title (22sp medium, one line), text (20sp, up to three lines), and a "Clear" button when clearable; tapping the block opens it. Five per page, then "Clear all" and "Palma settings".
- **Power** (hold power; Palma holds the assistant role and `power_button_long_press` is 5): Sleep now, Restart, Power off as statements with their buttons, and Cancel. Restart and Power off ask again on the same page ("Power off the Palma?"), never in a dialog.
- **Off screen**: before shutting down, Palma draws "Palma" and "Off. Hold the power button to start." and waits 1.5 s, so the e-ink glass keeps it while the Palma is off.
- **Volume** (the volume keys while audio plays, or when page turning is off): a white box with a 1px outline near the top, "**Volume** 9 of 15." over a row of cells, one per step, filled black up to the level. It does not take touches and goes away 2.5 s after the last press.
- **Battery** (Palma page 6): charge and charger state, then use since the last full charge, asleep and in use per hour, and what kept it awake, all as statements.

### Clock page states

E-ink keeps the last image on the glass while the Palma sleeps, so asleep and awake look alike. Tapping works either way: awake, a tap on the clock page opens the last app; asleep, Palma listens to the touch chip directly and one tap wakes the Palma and opens the last app, skipping the clock page. In deep sleep on battery only the chip's own gesture can wake the system, which is a double tap. At screen-off Palma always puts the clock page on the glass, marked "Asleep. Press the power button to wake.": Android powers the display down before an app can draw, so Palma opens the page, wakes the display for about a second while the e-ink shim draws every frame, and sleeps again. Awake, the line reads "Tap to open".
