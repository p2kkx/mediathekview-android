# MediathekView Smartphone

> **Original project:** [MediathekView](https://mediathekview.de), the desktop application for Windows, macOS and
> Linux ([source](https://github.com/mediathekview/MediathekView)). The search uses
> [MediathekViewWeb](https://github.com/mediathekview/mediathekviewweb). This is an independent, unofficial client.

**[Download the latest APK](https://github.com/p2kkx/mediathekview-android/releases/latest/download/mediathekview-smartphone-release.apk)**

Android phone version of the MediathekView TV app (sibling project `mediathekview-tv`): it searches the
existing mediathekviewweb.de server and plays the streams with ExoPlayer. The UI is a bundled web page
(German), tuned for touch; search and playback go through a native bridge.

Features: search with filters (channels, length, sort), favorites, playlist, recent searches (dropdown of the search field), watch progress, list / tile / image-list views, live TV with logos and "on now" info, kids timer with PIN.

Build: `gradle :app:assembleDebug` (JDK 17, Android SDK 34). Release: `gradle :app:assembleRelease`; signing reads
`keystore.properties` (git-ignored, points to `~/.android/mediathekview-tv-release.jks`), without it the APK is unsigned.
Install over Wi-Fi: `adb connect <ip>:<port>` (wireless debugging, port from the phone) and `adb install -r dist/mediathekview-smartphone-release.apk`.

Debug builds use the application id suffix `.dev`, so they never touch the real app's data (PIN, timer, favorites).

## Updates
On start the app looks for a newer GitHub release, shows its notes and installs it after you confirm.

## Cast to the TV
The cast button in the player first looks for the TV app `mediathekview-tv` (open on the TV, same network; paired once
with a code). The TV's kids timer stays in force. If no such TV answers, Google Cast is offered; it does not know the
TV's kids timer. The app speaks the Cast protocol itself, so no Google Play services are needed. Casting is off while
the phone's timer runs.

## Touch
- Tap plays; holding an entry for half a second opens its menu (favorite, playlist, ...).
- Bottom navigation: search, live TV, favorites, playlist. The view button (list, tiles, image list) sits next to the title
  or the search field; "play all" sits above the navigation and plays what the tab shows.
- Search field: recent searches (arrow inside), search button, and next to it the filter (channels, length, sort, reset).
- Holding an entry also offers "Herunterladen" (video files only, not HLS streams); saved to Downloads.
- "Alle abspielen" is the bar at the bottom. Videos play in HD where available.
- Player: landscape; the controls hide after a few seconds. Live streams: skip-back goes to the start of the shown
  programme and, pressed again, to the one before it.
- Player: the pin button pins the app to the screen (Android screen pinning); tapping it again unpins it.
- Tapping a search result (or favorite) plays only that one. The autoplay button in the player (remembered) lets it
  continue with the next entries of that list (up to 100).

## Kids timer
The timer button in the player (not on the main screen) limits how long videos can be watched (real playback
time); tapped again while it runs it ends the timer with the PIN. First use asks for a 4-digit PIN
(stored salted and hashed). When the time is up playback stops and the app is locked until the PIN is entered,
at the latest after 12 hours. Rules live in `TimerStore` (unit tested). This only guards this app.

## Data sources
Search: mediathekviewweb.de API. Preview images: og:image of the broadcaster pages (`Preview`). Live programme:
ARD program API plus a community XMLTV file for ZDF/ORF/Sport1 (`Epg`). Live stream URLs and logos are in
`index.html` / `assets/logos` and can go stale.

Ready-made APKs are attached to the [releases](https://github.com/p2kkx/mediathekview-android/releases). Web version:
<https://p2kkx.github.io/mediathekview-web/> ([source](https://github.com/p2kkx/mediathekview-web)).

## Licence and credits

Licensed under the [GNU General Public License v3.0](LICENSE).

- **Origin:** this app is a client of the existing [MediathekViewWeb](https://github.com/mediathekview/mediathekviewweb) service (`https://mediathekviewweb.de/api/query`) and of the film list that the [MediathekView](https://github.com/mediathekview/MediathekView) project collects from the public broadcasters' media libraries. Both projects are licensed under the **GPL-3.0**, as is this app. No source code of them is copied here; their API is used and their idea is credited. Thanks to the MediathekView team.
- **Content:** the films, streams and programme data belong to the broadcasters (ARD, ZDF, ARTE, 3sat, ORF, SRF and others); they are only linked and played, never stored. The programme information of the live view comes from the ARD programme API and a community XMLTV file ([epgshare01.online](https://epgshare01.online/)).
- **Logos:** the channel logos in `app/src/main/assets/logos` are trademarks of the respective broadcasters and are shown only to identify the channels. They are not covered by the GPL; if you redistribute the app, check their terms of use.
- **Libraries:** AndroidX Media3 / ExoPlayer (Apache-2.0); JUnit (EPL-1.0) and org.json (tests only).
