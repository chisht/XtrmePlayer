# XtrmePlayer

An **alpha Android TV / Android phone IPTV player** for your own legitimate Xtream Codes provider. It includes no channels, streams, account details, or other media.

## Current features

- Xtream Codes account login and local catalogue storage
- TiviMate-compatible User-Agent by default, configurable in Settings
- Android TV remote-friendly channel groups, favourites, and programme labels
- Media3 live playback with channel up/down zapping
- Movies, series, seasons and episode playback
- A scrollable 24-hour XMLTV guide
- Streaming XMLTV parser with gzip support and timezone conversion
- Foreground manual/initial downloads and scheduled background updates every 12 hours using WorkManager
- Private on-device account storage (encrypted preferences with a private fallback for broken device keystores)
- Cleartext HTTP support for providers that do not offer HTTPS

## Requirements

Android 8.0 (API 26) or newer. A hardware video decoder and stable network are recommended. The app has a TV launcher and does not require a touchscreen.

## Build

Install JDK 21 and Android SDK 35, then:

```sh
./gradlew testDebugUnitTest assembleDebug
```

The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. GitHub Actions also runs unit tests and uploads a debug APK on every push and pull request. A debug APK is signed with Android's development key and can be installed after enabling installation from unknown sources.

## Use

1. Open **XtrmePlayer** and enter the provider base URL (for example `http://host:port`), username, and password.
2. Leave the User-Agent at its TiviMate-compatible default unless your provider requires another value.
3. Wait for the initial catalogue and EPG download. Large XMLTV guides can take several minutes.
4. Use **Live TV**, **TV Guide**, **Movies**, or **Series**. Hold Select/OK on a live channel to add or remove a favourite.
5. During live playback, use Up/Down or Channel Up/Down to zap. Back leaves playback.

No provider credentials are needed to compile or run the tests. Do not commit credentials or share logs/backups containing account URLs.

## Testing and limitations

Unit tests use a mock Xtream server and cover login, headers, API mapping, URL generation, errors, and XMLTV time parsing. The SQLite/EPG importer and WorkManager still need Android instrumented tests.

This is an early device-testing build: real-provider behaviour, hardware codec compatibility, remote focus order, background execution under vendor battery policies, and the guide on very large catalogues must be checked on a real TV/device. Live playback currently uses MPEG-TS. Catch-up, EPG search, recording, multiple profiles, and playback resume are not yet implemented.

Backend behaviour was informed by [plugin.video.xtreamcodes](https://github.com/chisht/plugin.video.xtreamcodes), independently implemented for Android rather than sharing Python code.

## Privacy

Credentials and catalogue data stay in app-private storage on your device. Provider URLs and media requests necessarily go to your configured provider. This project has no analytics or telemetry.
