# YTubeLink

A YouTube remote for your TV, with a real queue managed from your Android phone.

The app is available in **English and French** (it follows your phone's language, or pick one in Settings → Options).

<p align="center">
  <img src="docs/screenshots/control.png" width="23%" alt="Playback controls and dynamic theme" />
  <img src="docs/screenshots/queue.png" width="23%" alt="Queue with party guests and radio mode" />
  <img src="docs/screenshots/search.png" width="23%" alt="Built-in YouTube search: tap a song to add it" />
  <img src="docs/screenshots/party.png" width="23%" alt="Paired TVs and Party mode QR code" />
</p>

## Features

- **Pair a TV** with YouTube's TV code or by finding it on the Wi-Fi. The connection repairs itself (sleep, network loss, expired token).
- **Queue managed by the phone**: play now, next or at the end, reorder with your finger, remove, clear, shuffle, repeat (the queue or one song). It is saved, and the video playing is never cut when you reorder.
- **Your queue comes first**: if the TV starts one of its own suggestions (autoplay) while songs are still waiting, the app goes straight back to your next song. The TV's autoplay only takes over once the queue is empty.
- **Built-in YouTube search**, no account needed, with autocomplete and more results as you scroll. Tap a song to add it to the queue (the message tells you when it will play); the ⋮ button gives the other choices in words: play next, play now, radio. Import YouTube playlists, save your own playlists in the app and edit them (rename, reorder, remove songs).
- **From the YouTube app**: Share → "TV: play now", "TV: play next" or "TV: add to the end".
- **Party mode**: guests scan a QR code (and first, if you want, a QR code that connects them to your Wi-Fi) and control the music from their phone's browser (Android or iPhone), without installing anything. Fair queue (everyone takes turns), detailed guest rights (add, play next, pause, skip, volume, reorder, remove…), guests promoted to admin, votes to skip a song and 👍 to move a song up.
- **Radio of a song** (⋮ menu of a search result): the song plays now, followed by about 25 similar songs (YouTube's mix), after the songs already waiting.
- **Radio mode**: similar songs are added when the queue ends. TV autoplay setting.
- **Lock screen and notification** controls, plus a **Quick Settings tile** (play/pause from the panel at the top of the screen); the phone's **volume buttons** control the TV (app open or phone locked).
- **Recently played**: the last 100 songs, kept even after the queue is cleared, to play one again in a tap.
- Mute, subtitles (on/off in a tap, or always off if you want), and a D-pad to move around the TV's YouTube app (remote icon in the bottom right corner of the player).
- **Updates**: the app tells you when a new version is out on GitHub and installs it after you confirm (the check can be turned off).
- **SponsorBlock**: skips the non-music parts of music videos.
- Feels like a music app: the player slides up from the mini player, swipe the mini player to change song, swipe a song away to remove it, "Undo" after a mistake, and shortcuts on the app icon (remote, search, party mode).
- Interface tinted with the colours of the video being played.

## Compatibility

- **Phone**: Android 8.0 or newer.
- **TV**: any YouTube app offering "Link with TV code": Android TV and Google TV, Fire TV, and youtube.com/tv in a browser (with an extension that makes it look like a TV, and a Google account signed in).
- Tested on Fire TV Stick 4K and youtube.com/tv. Party mode needs guests on the same Wi-Fi as the phone.

## Install

1. On your phone, open the [Releases](../../releases/latest) page and download the `.apk` file.
2. Open it and allow installs from your browser. Play Protect may show a warning, since the app doesn't come from the Play Store.
3. Later updates: the app tells you when a new version is out (Settings) and installs it itself, after you confirm.

## Getting started

1. Allow notifications: they carry the lock screen controls.
2. **Settings** tab → **Add a TV**: type the code shown by the TV's YouTube app (Settings → Link with TV code), or tap **Search the Wi-Fi**.
3. Allow running in the background, so the connection holds with the screen off.
4. Look for a song in **Search** and tap it to add it to the queue, or share a video from the YouTube app.

If something goes wrong: **Settings** → **Help** → **Show the log** → **Copy**, and attach this log to your report.

## Privacy

- No account, no ads, no usage statistics.
- TV connection tokens, the queue and the settings stay on the phone.
- The app only talks to YouTube (TV connection, search, thumbnails, subtitle languages), to SponsorBlock (with a hash prefix of the video ID, not the ID itself) and to GitHub (to look for a new version; can be turned off in Settings → Options).
- Party mode is only reachable on the local Wi-Fi, with a key recreated on every activation.

## Build it yourself

You need JDK 17 (or newer) and the Android SDK (compileSdk 35).

```sh
./gradlew :app:assembleDebug        # APK: app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest    # tests (YouTubeDataTest really queries YouTube)
```

Without any setup, the APK is signed with Android's debug key. To sign with your own key (PKCS12), add to `local.properties`:

```properties
ytl.keystore=/path/to/my-key.p12
ytl.storePassword=…
ytl.keyAlias=…
ytl.keyPassword=…
```

On GitHub Actions, the same values come from the `KEYSTORE_BASE64` (the file in base64), `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD` secrets. With these secrets, every push to `main` publishes a signed APK in the Releases.

## How it works

- Android app in Kotlin, without AndroidX. Dependencies: OkHttp, NanoHTTPD and ZXing (QR code).
- The interface is a local web page (`app/src/main/assets/web`) served by NanoHTTPD and shown in a WebView. Party mode opens a second server, protected by a key, for guests.
- Connection to the TV through YouTube's "Lounge" API, the protocol behind "Link with TV code". Discovery on the Wi-Fi through DIAL.
- The real queue lives on the phone: the TV only gets the current video and the next one. If the TV wanders off (its autoplay), the app brings it back to the queue.
- Search, suggestions and playlists through youtube.com's internal API (InnerTube), without an account.
- Translations: `I18n.kt` for the app's messages, `assets/web/i18n.js` for the interface. Adding a language means adding a table to both (a test checks that every text exists in every language).

Detailed technical notes are in [CLAUDE.md](CLAUDE.md).

## Disclaimer

Independent project, **not affiliated with YouTube or Google**. YouTube is a trademark of Google LLC. The app uses unofficial APIs (Lounge, InnerTube) that may change or stop working at any time.

## Thanks

- [pyytlounge](https://github.com/FabioGNR/pyytlounge), a precious reference for the Lounge protocol.
- [SponsorBlock](https://sponsor.ajay.app) and its community database.
- [OkHttp](https://square.github.io/okhttp/), [NanoHTTPD](https://github.com/NanoHttpd/nanohttpd) and [ZXing](https://github.com/zxing/zxing).

## License

[GNU GPL v3](LICENSE): you can use, modify and redistribute the app, as long as modified versions stay under the same license.
