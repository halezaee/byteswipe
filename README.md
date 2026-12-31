# ByteSwipe

Clean up your phone's gallery like a card game.

- **Swipe right** → keep
- **Swipe left** → add to the delete list
- When you're done, review the list and **delete everything in one tap** (goes to Android's Trash, recoverable for 30 days)

Every photo **and** video on the phone, with the date, time, size, resolution, length and folder shown on each card.

![UI concept](design/ui-concept.png)

## Features
- Filter by type (photos / videos), sort by newest, oldest or largest, pick folders
- Videos play muted on the card, tap for sound
- Undo the last swipe
- Kept items never come back, and your delete list is saved if the app closes
- Fully native (no web view), with cards preloaded in the background for smooth swiping
- Everything stays on the phone, nothing is uploaded
- In-app updates: the app checks `version.json` and installs new releases in one tap

## Install
Download `byteswipe.apk` from the latest release and open it on your Android phone (Android 8.0+).

## Build
`VER=1.0 VC=1 ./build.sh` (needs JDK 17+, aapt2, zipalign, apksigner, Android 34 `android.jar` and `r8.jar`).

Made by Hale Irwin.
