# XtrmePlayer

An **alpha Android TV / Android phone IPTV player** for your own legitimate Xtream Codes provider. It includes no channels, streams, account details, or other media.

## Current features

- Xtream Codes account login and local catalogue storage
- The app names itself in the User-Agent by default (`XtrmePlayer/<version> (Android <release>)`), configurable in Settings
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

## Download and install directly from the web

**Direct APK:** <https://github.com/chisht/XtrmePlayer/releases/download/latest/XtrmePlayer.apk>

This public URL downloads the installable APK directly—no GitHub sign-in, ZIP extraction, or Actions artifact page is needed. The `latest` prerelease is updated by the **Publish direct APK download** workflow.

### On an Android TV using Downloader

1. Install **Downloader by AFTVnews** from the TV's app store if it is not already installed.
2. Open Downloader, allow file access when requested, and enter this URL exactly:

   `https://github.com/chisht/XtrmePlayer/releases/download/latest/XtrmePlayer.apk`

   Alternatively, browse to <https://github.com/chisht/XtrmePlayer/releases/tag/latest> and select **XtrmePlayer.apk** (it is a pre-release, so GitHub's "latest release" page does not show it).
3. When the download finishes, select **Install**. If Android asks, allow Downloader to **install unknown apps**, go back, and select **Install** again.
4. Open **XtrmePlayer** from the TV launcher. You can turn off Downloader's unknown-app permission after installation.

### On a phone/tablet or another TV browser

Open the direct APK link above in the browser. Once downloaded, open the APK notification/file, allow that browser to install unknown apps when Android asks, and select **Install**. Browser download warnings are normal for an APK installed outside an app store; only use this project's official GitHub URL.

### Alternative transfer methods

Copy the APK to your Android TV/device using one of these methods:
   - **USB:** copy it to a USB drive, connect the drive, and open the APK with the TV's file manager.
   - **Send Files to TV:** install that app on both devices, send the APK to the TV, then open it there.
   - **Downloader/browser:** transfer the APK to your device and open the downloaded file from its file manager.
   - **ADB over the network:** enable Developer options and ADB/network debugging on the TV, then run the commands below from a computer on the same network.

   ```sh
   adb connect TV_IP_ADDRESS:5555
   adb install -r app-debug.apk
   ```

   Use the IP address and port shown by your device's debugging settings. Newer Android versions can display a separate wireless-debugging port; use that port instead of `5555` when shown.
4. If Android blocks installation, open **Settings → Apps → Special app access → Install unknown apps** (the wording varies by manufacturer), select your file manager/browser/ADB installer, and allow installation temporarily.
5. Open **XtrmePlayer** from the TV launcher or app list.

**Do not factory-reset or disable your normal security protections.** Turn off unknown-app installation and network ADB again when you have finished. This debug build uses Android's development signing key; it is for testing, not a Play Store release.

## Set up your provider

1. Enter the provider base URL (for example `http://host:port`), username, and password. A full M3U playlist URL is not required; the app removes `/get.php`, `/player_api.php`, and `/xmltv.php` if pasted.
2. Leave the User-Agent at its default (the app's own name, version and your Android release). Change it only if your provider requires another value.
3. Select **Save & connect**. Login is checked immediately, then the catalogue and EPG download starts.
4. Keep the app open during the first download. A large catalogue or XMLTV guide can take several minutes. Return to **Live TV** after it finishes and press **Refresh** if the lists have not updated.
5. If Android 13 or newer asks for notification permission, allow it to see download progress. Notifications are not required for scheduled updates, but they make progress and failures easier to observe.

The account is stored privately on the device. No provider credentials are needed to compile or run the tests. Do not commit credentials or share unredacted logs containing account URLs.

## On-device test checklist

Record your device model, Android version, app version, and result for each item.

1. **Login:** valid details connect successfully. Also check that a wrong password produces a readable error instead of a crash.
2. **Live catalogue:** channel groups and channels appear after the initial sync. Scroll through a large group and switch groups using the remote.
3. **Playback:** open several channels with different video formats. Check picture, sound, lip sync, buffering, and recovery after briefly disconnecting the network.
4. **Zapping:** while watching, use Up/Down and, if available, Channel Up/Down. Confirm the previous player closes before the next channel starts. Back must stop playback and release the provider connection.
5. **Favourites:** hold Select/OK on a live channel, open **Favourites**, and confirm it appears. Hold Select/OK again to remove it.
6. **TV Guide:** open **TV Guide**, confirm programme names/times match the provider, scroll horizontally and vertically, and select a current programme to play it. Check a provider with a large EPG if possible.
7. **Movies:** open **Movies**, switch categories, play a movie, seek forward/back, and leave playback cleanly.
8. **Series:** open **Series**, select a show, load its episodes, and play episodes from more than one season.
9. **Remote navigation:** repeat the main steps without a mouse/touchscreen. Every button, tab, category, channel, poster, and episode must be reachable with visible focus.
10. **Background EPG update:** note the current EPG and the **Updated** time, then leave the app. Scheduled updates run about every 12 hours when a network is available, not at an exact minute. To avoid waiting, return later and compare the EPG/updated time; alternatively use **Refresh** for an immediate foreground test.
11. **Restart/reboot:** close and reopen the app, then reboot the device. Confirm login, favourites, catalogue, and EPG remain available and scheduled updates still work.
12. **Battery policies:** if updates stop while the app is closed, check the manufacturer's battery optimization/background-app settings. Do not globally disable battery protections unless you understand the effect.

## Reporting a test problem

Open a GitHub issue or reply on the pull request with:

- Device/model, Android version, and app version (`0.1.0` for this build)
- The exact test step and what you expected versus what happened
- Whether the problem occurs on every channel/movie or only particular streams
- Approximate catalogue/EPG size if the problem concerns loading or performance
- A short screenshot or screen recording for navigation/layout issues

For a log, reproduce the problem once, then collect only the relevant app logs. Replace the server hostname, username, password, stream URLs, IP addresses, and account identifiers before sharing. **Never post provider credentials or an unredacted `adb bugreport`.** A full bugreport can contain unrelated private information.

No emulator is required for the supplied APK; real-device testing is the important remaining validation.

## Testing and limitations

Unit tests use a mock Xtream server and cover login, headers, API mapping, URL generation, errors, and XMLTV time parsing. The SQLite/EPG importer and WorkManager still need Android instrumented tests.

This is an early device-testing build: real-provider behaviour, hardware codec compatibility, remote focus order, background execution under vendor battery policies, and the guide on very large catalogues must be checked on a real TV/device. Live playback currently uses MPEG-TS. Catch-up, EPG search, recording, multiple profiles, and playback resume are not yet implemented.

Backend behaviour was informed by [plugin.video.xtreamcodes](https://github.com/chisht/plugin.video.xtreamcodes), independently implemented for Android rather than sharing Python code.

## Privacy

Credentials and catalogue data stay in app-private storage on your device. Provider URLs and media requests necessarily go to your configured provider. This project has no analytics or telemetry.

## Updating

Debug builds are signed with the fixed key in `app/debug.keystore`, so a newer build installs over the previous one and keeps your login. Builds made *before* this key was added were signed with a different, random key each time; Android will refuse to update those in place, so uninstall XtrmePlayer once, then install the new build.
