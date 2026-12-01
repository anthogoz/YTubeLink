# YTubeLink: technical notes (for contributors and Claude Code)

This file sums up the architecture, design choices and known pitfalls. The user-facing presentation is in `README.md`. Code and comments are in English; the app is available in English and French.

## Design choices

- A reliable YouTube remote for the TV that must work **everywhere**: Fire TV, Android TV / Google TV and youtube.com/tv.
- **No server**: the Android phone is the brain. Meant for the **local Wi-Fi** (no control from outside).
- **Lock screen controls and volume buttons are essential.** That's why it is a native Android app and not just a PWA.
- Ads are not a priority (designed for a YouTube Premium account on the TV); SponsorBlock (`music_offtopic` category) skips non-music parts.
- **Browsing**: the official YouTube app + "Share → TV: play now / next / at the end", plus a built-in search without an account. **No** personal feeds (home, subscriptions) and no cookie import: a Google sign-in would be fragile there (WebView blocked by Google, device-bound cookies with DBSC) and risky for the account.
- **Party mode**: guests open a web page on the Wi-Fi through a QR code, without installing anything, from Android or iPhone.

## Architecture

- Android app in Kotlin, without AndroidX. Dependencies: OkHttp 4.12.0, NanoHTTPD 2.3.1, ZXing core 3.5.3.
- `Core.kt`: the brain (singleton). It manages the paired TVs, the queue (saved as JSON in `filesDir`) and the sync with the TV.
  - **The real queue lives on the phone.** The TV only gets a sliding window: `setPlaylist` for the current video, then `addVideo` for the next one (`tvNext`, saved).
  - Reordering or removing videos does `removeVideo(old next)` then `addVideo(new one)`: the current video is never cut.
  - When the `nowPlaying` event matches `current + 1`, we move along with the TV.
  - If the TV plays a video unknown to the queue, the state is `external`: the interface offers "Resume my queue".
  - `pendingVideo` (8 s) ignores old events received right after a `setPlaylist`.
- `lounge/LoungeClient.kt`: client for YouTube's (unofficial) Lounge API, the protocol behind "Link with TV code".
  - Pairing: `pairing/get_screen` with `pairing_code`; token renewal: `pairing/get_lounge_token_batch`.
  - Session: `bc/bind` as POST (RID=1, VER=8, CVER=1), then long-polling GET (RID=rpc, TYPE=xmlhttp, AID = last event).
  - Commands: POST `count=1`, `ofs`, `req0__sc=<command>`, `req0_<param>`.
  - The response stream uses the BrowserChannel format (a line with a length, then a JSON array over several lines): see `parseChunks`.
  - Automatic reconnection with a growing delay. On HTTP 400/404/410 the session is reopened; on 401/403 the token is renewed.
  - Commands used: setPlaylist, addVideo, removeVideo, play, pause, seekTo(newTime), setVolume(volume), next, getNowPlaying, getVolume.
  - Events handled: nowPlaying, onStateChange (state 1 playing, 2 paused, 3 buffering, 0 ended, -1 nothing), onVolumeChanged, loungeStatus (`devices` field = JSON string, type `LOUNGE_SCREEN`), loungeScreenDisconnected.
- `lounge/Dial.kt`: SSDP/DIAL discovery of TVs on the Wi-Fi (screenId read from `additionalData`) and YouTube app launch. Only LAN addresses of the device that answered are followed (SSRF protection).
- `youtube/YouTubeData.kt`: search through InnerTube WEB (`youtubei/v1/search`, recursive parsing of `videoRenderer` and `lockupViewModel`), titles through oEmbed, video ID extraction from links. `hl` = interface language, `gl` = phone country.
- `web/WebServer.kt`: NanoHTTPD on **127.0.0.1:8765** (owner). It serves `assets/web` (HTML, CSS and JS, no build step) and the JSON API `/api/...` (state, add, control, queue/*, resume, search, suggest, tv/*, log, party/start, party/stop, settings, dpad, lists/*). The interface polls `/api/state` every second.
- `web/Party.kt`: party mode. A second `WebServer` (guest) listens on all interfaces, port **8766**, only while the mode is on. QR code (rendered as SVG) of `http://<ip>:8766/?k=<key>`. The key (random, recreated on every activation) is required in the `X-YTL-Key` header; the nickname arrives encoded in `X-YTL-Name` and is stored in `QueueItem.by`. Guests only reach state, add, control, search, suggest, resume and queue/* (no tv/*, log, party/* or settings). The mode is not saved: it stops if the app is killed.
- `Settings.kt` (settings.json): `radio` (default off), `fair` (on), `guestPerm` (`all` or `add`), `sponsorBlock` (on), `autoLaunch` (on), `noCaptions` (on), `updates` (on), `lang` (`auto`, `en` or `fr`). Route `/api/settings` {key, value}, owner only.
- Radio mode (`Core.maybeRadio`): as soon as the current video is the last of the queue, a suggestion from `YouTubeData.related` is taken (InnerTube `next` endpoint, preferably 1 to 15 min, never a video already in the queue or among the last 100 played) and added with `by = "Radio"`.
- Fair queue: `Fair.insertIndex` (tested in `FairTest`). Additions "at the end" are placed in turns between people (`QueueItem.by`, host = ""). Radio videos (and autoplay ones) always play after the humans' ones, even without the fair queue.
- `add` guest rights: only state, add (forced "at the end"), search, suggest, and queue/remove of their own upcoming videos (`Core.removeOwnUid`). A playlist imported by a guest is limited to 25 videos.
- YouTube playlists: a `?list=` link without a video (search, `/api/add` or Share menu) imports the playlist through `YouTubeData.playlist` (browse `VL<id>`, next pages through `continuationItemViewModel`, 200 videos at most; `RD…` mixes go through `next`). `Core.addMany` inserts them all.
- Saved playlists: `SavedLists.kt` (playlists.json), routes `lists/save|load|delete`; "Replace" clears the queue but keeps the current video.
- SponsorBlock (`youtube/SponsorBlock.kt`): `music_offtopic` category, query by hash prefix (4 characters). `Core.sbTick` runs every second and does `seekTo(end)` (or `next()` if the part goes to the end and a next video exists). Each part is skipped only once.
- YouTube relaunch (`Core.maybeLaunch`): when playing while the Lounge session is connected but without a screen, the YouTube app is launched through DIAL (address remembered in `Tv.dialUrl`, learned automatically when the screen comes back, or the only DIAL TV of the network), then the queue resumes 3 s after the screen is back.
- Subtitles: `setSubtitlesTrack` command (`videoId`, `languageCode`; empty = off), from pyytlounge. Event `onSubtitlesTrackChanged` (`languageCode`, `languageName`) kept in `pb.captions` / `pb.captionsName` (state `pb.cc` / `pb.ccName`). Setting `noCaptions`: `Core.ccTick` turns them off once per video as soon as it plays, and `onCaptionsChanged` turns them off again if the TV brings them back (at most every 3 s). CC button: `cc` action of `/api/control` = `Core.captionsToggle` (off if shown, otherwise on). To turn them on, the video's tracks are read with `YouTubeData.captionTracks` (InnerTube `player` as the **IOS** client: the WEB client gets UNPLAYABLE without a token) and `pickCaption` takes the first available among the last language seen on the TV, the app's and English (a real track before a generated one). A video turned on by the user (`ccWantedFor`) is left alone by the automatic turn-off. Turning on is not yet checked on a real TV.
- D-pad ("Remote" button of the Control screen, owner only: `#remoteBox` panel sliding up from the bottom): route `/api/dpad` {key}, Lounge command `dpadCommand` with `key` = UP, DOWN, LEFT, RIGHT, ENTER or BACK (from pyytlounge `DpadCommand`).
- Other Lounge features (from pyytlounge, **not yet tested on a real TV**):
  - Speed: `setPlaybackSpeed` command (`playbackSpeed`), `onPlaybackSpeedChanged` event (then `getNowPlaying` again). `pb.speed` is used to compute the position (phone, interface, lock screen). `speed` action of `/api/control`.
  - Mute: no command in pyytlounge. `mute` action of `/api/control`: `setVolume` to 0 with `muted=true`, then back to the previous volume with `muted=false` (unknown whether the TV reads `muted`). `onVolumeChanged.muted` is kept in `pb.muted`.
  - TV autoplay: `setAutoplayMode` command (`autoplayMode` = ENABLED or DISABLED), events `onAutoplayModeChanged` and `autoplayUpNext` (`videoId`). Switch in the Queue tab under radio mode (`.endq` block; route `/api/tv/autoplay` {on}, owner only), greyed out until the TV sends its setting, dimmed while radio mode is on. At the end of the queue, if the TV plays the `autoplayUpNext` video, it is added to the queue with `by = "autoplay"` (`Core.AUTOPLAY`, treated like the radio by the fair queue; the old value "Lecture auto" is migrated on load) instead of going `external`.
  - Connected devices: read from `loungeStatus.devices` (type `REMOTE_CONTROL`, except us), shown in the Settings tab (`remotes`, removed from the guests' state; the client type is turned into a label at display time). `remoteConnected` / `remoteDisconnected` are handled just in case, without confirmation that they exist.
  - Ads (useless with Premium): events `adPlaying` and `onAdStateChange`, banner "An ad is playing on the TV" with "Skip the ad" (`skipAd` command, `skipad` action).
- Channel badges in search (`SearchResult.badge` = artist, verified or empty): read from `ownerBadges` (`BADGE_STYLE_TYPE_VERIFIED_ARTIST`, `BADGE_STYLE_TYPE_VERIFIED`) for videoRenderer, and from the `attachmentRuns` of the channel name (`AUDIO_BADGE`, `CHECK_CIRCLE…`) for lockupViewModel.
- Party link sharing: native bridge `YTLNative.share(text)` (Android Share menu).
- Update check (`Updates.kt`): GitHub API `releases/latest` of anthogoz/YTubeLink, tag `v0.1.<versionCode>`, compared with the installed `versionCode`; checked 20 s after startup then every 6 h at most (setting `updates`, on), or by hand (Help → "Check for updates", route `update/check`). The owner's state carries `update` {version, url}: card at the top of Settings, dot on the Settings tab, toast once per version. "Download" goes through `YTLNative.openUrl`, which only opens links under `Updates.RELEASES`. `UpdatesTest` checks the parsing.
- Recently played (`History.kt`, history.json): the last 100 videos started (`Core.remember`), titles filled in when they arrive (`History.fill`); also seeds the radio's `recent` list at startup. Routes `history` and `history/clear` (owner only); clock button in the Queue tab header, `#recentBox` window with the search result rows (`addFromRow`).
- Quick Settings tile (`PlayTile.kt`, `TileService`): play/pause on the TV, label = current song, subtitle = state; without a TV, a tap opens the app.
- Search autocomplete: `YouTubeData.suggest` (`suggestqueries.google.com/complete/search`, `client=firefox&ds=yt`, JSON `[q, [suggestions…]]`), route `/api/suggest?q=` (guests too; on failure, an empty list without error). In `app.js`: 150 ms wait between keystrokes, previous request aborted, cache. Recent searches live in `localStorage` (`ytlHist`, 20 at most) and show up when the field is empty.
- Renaming a TV (Settings tab, pencil button: the row turns into a field): route `/api/tv/rename` {screenId, name} (40 characters at most), owner only. The name only lives in the app. `Tv.renamed` (in tvs.json) keeps the chosen name if the same TV is paired again.

## Languages (English and French)

- **App messages** (toasts, errors, statuses, notification, Android dialogs): `I18n.kt`, tables `EN` and `FR`, `I18n.t(key, args…)` with `String.format` placeholders. During a web request, the language is the requesting page's (header `X-YTL-Lang`, set by `WebServer.serve` with `I18n.withLang`), so each party guest gets messages in their own language. Elsewhere it is `I18n.appLang()`: the `lang` setting, or the phone language when `auto`.
- **Interface**: `assets/web/i18n.js`, tables `en` and `fr`, `t(key, {vars})` with `{placeholders}`. Static texts of `index.html` use `data-i18n` (text), `data-i18n-html` (trusted HTML with `<b>`) and `data-i18n-attr="attr:key,…"`. The owner's language follows the `lang` setting (remembered in `localStorage` `ytlLang` to avoid a flash), switches live through `setLang`; guests follow their browser language.
- **Android resources**: `res/values` (English) and `res/values-fr` for the Share menu entries; `res/xml/locales_config.xml` declares both languages for Android 13+'s per-app language setting. `AppLocale.apply()` aligns the app locale with the in-app setting when it changes (not at startup, so a choice made in Android's settings is kept while the setting is `auto`).
- `I18nTest` checks that both languages have the same keys and placeholders, and that every key used in Kotlin (`I18n.t("…")`), `app.js` (`t('…')`) and `index.html` (`data-i18n…`) exists. Adding a language = adding a table to `I18n.kt` and `i18n.js`, a `values-xx` folder and a `locale` line.
- The technical log (`Journal`) stays in English.

## Interface

- Control screen (`now`, the start screen): a full-screen player without a tab, like music apps. It hides the tab bar (`body[data-view="now"]`, `--tabs-h` 0) and the "YTubeLink" name; a chevron (`#playerClose`) goes back to the last tab (`lastTab`, Queue by default). It is opened from the mini player, shown on every tab as soon as there is a TV, even when nothing plays ("Nothing playing", `idle` class).
- Tabs: Queue, Search, Settings (`tv`, owner only, gear icon). Android's back button (`MainActivity.onBackPressed`, no `enableOnBackInvokedCallback` opt-in) calls `window.ytlBack()`: it first closes an open window (remote, playlists, recently played), then from a tab goes back to the Control screen; from the Control screen the app goes to the background (`moveTaskToBack`).
- Settings tab order: My TVs (+ connected devices if any), "Add a TV" (code and Wi-Fi; open by default without a TV, otherwise behind a button), battery (if needed), Party mode, Options (language first), Help (Share tip + log). Without a TV, the Control screen dims the controls (`notv` class); TV connected but nothing playing and empty queue: "Find a song to play" link.
- Video colours: `youtube/ThumbColor.kt` downloads the `mqdefault` thumbnail and computes its dominant vivid colour (24 hue families, `dominant()` tested in `ThumbColorTest`); `Core.colorFor` caches it (100 videos) and sends it in `now.color` ("#rrggbb", "" if the image is dull). In `app.js`, `setAccent` makes it vivid and light enough (HSL) for `--acc` (declared with `@property`, so it fades between hues) and picks `--on-acc` (black or white text on the accent); `--acc-soft` and `--acc-line` derive from it (`color-mix`). `setBackdrop` puts the blurred thumbnail in the background (`#bg`, two fading layers, dark veil): fully visible on Control (`body[data-view="now"]`), subtle elsewhere.
- Theme: translucent surfaces (`--panel`, `--panel2`, `--line`), frosted glass (`--glass` + `--blur`) for the header, tabs, search bar and mini player (floating card), opaque windows (`--surface`), pill buttons, active tab with a coloured pill behind the icon, white sliders. `--err` stays red for errors.
- Animations (end of `style.css`, `--ease` curve): opacity and small moves only. Tab change, mini player, banner, windows, rows coming in (`enter` class, cascade through `--i`) or leaving (`leaving`, 170 ms before the call), artwork fading in (`fadeImg`), play/pause icon (`setIcon`, `swap` class), outlines while searching (`skeleton()`). The `enter`, `swap` and `fresh` classes are removed at the end of the animation (so they don't replay when coming back to the tab). Everything is turned off if the phone asks for fewer animations (`prefers-reduced-motion`).
- Mobile comfort (`app.js`): search bar stuck under the header (`--top-h` measured), tabs and mini player hidden while the keyboard is open (`kbd` class; keyboard closed with "back" detected through `visualViewport`), scroll position kept per tab, green check mark after an addition, 16 px fields (otherwise the iPhone zooms).
- Guests: `app.js` detects a guest by the address (not 127.0.0.1). It keeps the key and nickname in `localStorage`, hides the Settings tab and shows "Access closed" on a 403 or after 4 failures in a row.

## Android side

- `MainActivity.kt`: WebView on the local server, edge to edge with system insets handled. The volume buttons control the TV. A `YTLNative` JS bridge handles the battery exemption, sharing and the version.
- `ShareActivity.kt` + three `activity-alias` (ShareNow, ShareNext, ShareEnd): the Share menu entries.
- `PlaybackService.kt`: foreground service of type `mediaPlayback`. MediaSession for the lock screen, MediaStyle notification, and a partial wake lock while playing.
  - Volume buttons (`updateVolumeRouting`, checked again on every screen off/on/unlock): phone locked or screen off → `setPlaybackToRemote(VolumeProvider)`, they control the TV; unlocked → `setPlaybackToLocal`, they control the phone (otherwise Android gave them to the app everywhere as soon as the TV played). App open: `MainActivity.dispatchKeyEvent` sends them to the TV.
  - Android only gives the volume to a "playing" session: `Core.nowInfo` only says "playing" if the TV is connected, present (`screenOnline`) and not silent since well after the end of the video (`Playback.isStale`, checked every 30 s while playing).
- `Journal.kt`: technical log in the app (Settings tab → Help → Show the log → Copy). It is used to debug the protocol on a real TV.

## Current state (v0.1.x)

- Builds with the real SDK (locally and on GitHub Actions). Used daily on a Pixel 8.
- **Tested and working** on Fire TV Stick 4K (TizenTube app) and youtube.com/tv (signed in to an account): pairing, playback, queue.
- Party mode tested and working with two Pixel 8 on the Fire TV. Not yet tried from an iPhone (Safari).
- Radio mode, fair queue, guest rights, link sharing, playlist import and saving, SponsorBlock, YouTube relaunch: unit tests (fair queue logic, real YouTube and SponsorBlock calls) and interface checked in a browser with a fake server. The DIAL relaunch isn't guaranteed with TizenTube.

## Build

- AGP 8.13.1, Kotlin 2.2.21, Gradle 9.2.0 through the `gradlew` wrapper (also works with a recent JDK, tested with JDK 25). compileSdk and targetSdk 35, minSdk 26, JVM target 17. The Android SDK path goes in `local.properties` (never committed).
- **Signing key: never in the repository** (`*.p12`, `*.jks`, `*.keystore` are ignored). `app/build.gradle.kts` reads it from the `YTL_KEYSTORE`, `YTL_KEYSTORE_PASSWORD`, `YTL_KEY_ALIAS`, `YTL_KEY_PASSWORD` variables, otherwise from `local.properties` (`ytl.keystore`, `ytl.storePassword`, `ytl.keyAlias`, `ytl.keyPassword`). Without a key, the APK is signed with Android's debug key. The same key must sign every published version, otherwise updates no longer install over the previous one.
- GitHub Actions workflow: `.github/workflows/build.yml`. It builds `assembleDebug`, runs the offline tests (`FairTest`, `ThumbColorTest`, `I18nTest`, `UpdatesTest`) and, if the `KEYSTORE_BASE64` (file in base64), `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD` secrets exist, publishes the signed APK in a GitHub Release (not for pull requests).
- Version number: `GITHUB_RUN_NUMBER + 14` (14 versions published before the code was opened; Android refuses to install a smaller `versionCode`). 1 locally: to install a local build over a published one, use `adb install -r -d`.
- Tests: `./gradlew :app:testDebugUnitTest`. `YouTubeDataTest` really queries YouTube and SponsorBlock: run it again when search, radio or import break (YouTube often changes its format).

## Next steps

1. Test on the Fire TV: subtitles (CC button on and off, "Always without subtitles", check in the log that the TV sends `onSubtitlesTrackChanged`), D-pad, and the newer Lounge features (speed, mute, autoplay, connected devices: read in the log what the TV sends back, `onPlaybackSpeedChanged`, `onAutoplayModeChanged`, `autoplayUpNext`, `loungeStatus`). DIAL relaunch with TizenTube.
2. Test party mode from an iPhone (Safari).
3. Keep testing: queue flow, reordering, lock screen, volume, both languages. Read the technical log when something goes wrong.
4. Later, optional: TV system volume through the manufacturer's API.

## Known pitfalls

- Some Samsung TVs refuse connections with `loungeScreenDisconnected` / `compromisedReceiver` (YouTube-side issue, since October 2026).
- The Lounge API is unofficial: YouTube can break it.
- youtube.com/tv on a computer needs an extension that makes the browser look like a TV. You also need to be **signed in to a Google account** there: without an account, pairing works but playback fails ("An error occurred. Please try again later", endless loading). Checked on 2026-11-30.
- Since YouTube's "companion mode" (September 2026), the official app plays on the phone by default. This app works around exactly that.
- Party mode on Android: the first time the link is opened, Chrome asks for permission to see "nearby devices" (local network access). It must be accepted, otherwise the page can't reach the host's phone. Checked on 2026-11-30 with two Pixel 8.
