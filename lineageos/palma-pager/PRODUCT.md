# Product

<!-- impeccable:product-schema 1 -->

## Platform

android

## Users

One owner using a Boox Palma 1 (phone-sized e-ink device) as a daily companion for reading books, reading web articles, and quick notes and lists. Technical, privacy-minded, runs the device rooted on LineageOS. Reaches for settings briefly and often in the middle of reading: turn Wi-Fi on to fetch something, change the light, clean up ghosting, then go back to the book.

## Product Purpose

Palma (package `palma.pager`) is the e-ink system layer that LineageOS lacks on this device. It already provides volume-key page turns, a white-wallpaper setter, and the clock page shown at wake. The settings surface adds e-ink-native control of what the owner changes day to day, so the stock Android Settings app (phone-style scrolling UI) is needed only for rare tasks. Success: common changes take one or two taps, nothing animates or scrolls smoothly, and every screen reads cleanly on a grayscale panel.

## Positioning

Built for this exact panel and pipeline: it controls the Boox front light directly (the Android brightness slider drives a phantom backlight), the e-ink refresh behaviour of the composer shim, and the Palma's page-turn keys. No general Android settings app can do these.

## Operating Context

- Device: Boox Palma 1, Snapdragon 662, LineageOS 23.2 (Android 16) GSI on Boox's kernel and vendor, Magisk root.
- Display: 824 × 1648 portrait at density 260, grayscale e-ink. The composer shim draws nothing while content moves and then one update ("skip mode"), so any scrolling becomes jumps; layouts should page instead of scroll.
- Navigation: gesture navigation; Vol Up / Vol Down turn pages through the pager accessibility service.
- Home screen: inkOS (black-and-white text launcher). Lock: no PIN; the Palma clock page shows at wake.
- Settings open from an app entry in the launcher and from a long press of Vol Up anywhere (short presses still turn pages).

## Capabilities and Constraints

- First page, no tapping through: Wi-Fi and Bluetooth (on/off and the network or device in use), front light, refresh (full refresh now, scroll mode, waveform).
- Also covered: battery and sleep timeout, page-turn keys, rotation, clock page on/off, and links into Android Settings for everything else.
- Front light: `/sys/class/backlight/onyx_bl_br` brightness 0–28 and `/sys/class/backlight/onyx_bl_ct` warmth 0–24; root required.
- Refresh controls are `persist.boox.epdc.*` properties and `sys.boox.epdc.force` (one full refresh); root required. Never send scheme 3 or flag 0x200000 (handled inside the shim).
- Root via Magisk (`/debug_ramdisk/su`); the app asks Magisk once.
- Native Android Views in Java, built with the SDK build tools only (no Gradle, no Compose); minSdk 30, targetSdk 35.
- Wi-Fi on/off from a third-party app is restricted since Android 10; root (`svc wifi`, `svc bluetooth`) is the reliable path.

## Brand Commitments

- Name on the device: Palma.
- Must sit beside inkOS and the clock page as one system: black on white, flat and square, 1px rules, sentence-case labels.

## Evidence on Hand

- Clock page implementation: `src/palma/pager/LockActivity.java`.
- Device screenshots under `~/palma/gsi/` (inkOS onboarding `inkos1.png`, clock page `lock1.png`).
- No other users, metrics or testimonials; none should be invented.

## Product Principles

1. One or two taps for anything done more than once a week.
2. Pages, not scrolling: every screen fits the panel or turns pages with the volume keys.
3. Show state in words and numbers, never colour or motion.
4. Root powers stay inside small, explicit actions with allowlisted values.
5. Anything rare links to Android Settings instead of being rebuilt.

## Accessibility & Inclusion

Large touch targets for one-handed use on a 6.13-inch screen; text at body size or larger; no information carried by colour or animation.
