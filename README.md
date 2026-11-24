# MediathekView Smartphone

Android phone version of the MediathekView TV app (sibling project `mediathekview-tv`): it searches the
existing mediathekviewweb.de server and plays the streams with ExoPlayer. The UI is a bundled web page
(German), tuned for touch; search and playback go through a native bridge.

Features: search with filters (channels, length, sort), favorites, playlist, saved searches, quality choice,
watch progress, list / tile / image-list views, live TV with logos and "on now" info, kids timer with PIN.

Build: `gradle :app:assembleDebug` (JDK 17, Android SDK 34). Release: `gradle :app:assembleRelease`; signing reads
`keystore.properties` (git-ignored, points to `~/.android/mediathekview-tv-release.jks`), without it the APK is unsigned.
Install over Wi-Fi: `adb connect <ip>:<port>` (wireless debugging, port from the phone) and `adb install -r dist/mediathekview-smartphone-release.apk`.

Debug builds use the application id suffix `.dev`, so they never touch the real app's data (PIN, timer, favorites).

## Touch
- Tap plays; holding an entry for half a second opens its menu (favorite, playlist, ...).
- The menu row under the title scrolls sideways; the last button switches between list, tiles and image list.
- Player: landscape; the controls hide after a few seconds. Live streams: skip-back goes to the start of the shown
  programme and, pressed again, to the one before it.

## Kids timer
The "Timer" tab limits how long videos can be watched (real playback time). First start asks for a 4-digit PIN
(stored salted and hashed). When the time is up playback stops and the app is locked until the PIN is entered,
at the latest after 12 hours. Rules live in `TimerStore` (unit tested). This only guards this app.

## Data sources
Search: mediathekviewweb.de API. Preview images: og:image of the broadcaster pages (`Preview`). Live programme:
ARD program API plus a community XMLTV file for ZDF/ORF/Sport1 (`Epg`). Live stream URLs and logos are in
`index.html` / `assets/logos` and can go stale.
