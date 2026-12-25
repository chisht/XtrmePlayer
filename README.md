# XtrmePlayer

An **Android TV / Google TV (and phone) IPTV player** for your own legitimate Xtream Codes provider. It is built for a remote control: live TV with a mini player, a TV guide, catch-up, movies, series and search. It includes no channels, streams or account details; you bring your own subscription.

Status: alpha. It works on real TVs but is still changing quickly.

## Contents

[Features](#features) · [Install](#download-and-install-directly-from-the-web) · [First start](#first-start) · [Using the app](#using-the-app) · [Remote keys](#remote-keys) · [Settings](#settings) · [Troubleshooting](#troubleshooting) · [Reporting a problem](#reporting-a-test-problem) · [Build](#build) · [Privacy](#privacy)

## Features

- **Live TV** with channel groups, a mini player beside the list, favourites, recent channels, hidden groups and a numeric channel entry
- **TV Guide**: scrollable grid with now/next, programme details and a mini player
- **Catch-up / replay** for channels and programmes your provider archives
- **Movies and Series** with posters, details pages (plot, cast, rating), seasons, resume and Continue Watching
- **Search** across channels, programmes on now, catch-up, movies and series, with live preview and voice search
- **Full-screen player** with channel bar, audio/subtitle choice, stream info, picture size and optional frame-rate matching
- Several **providers** (switch, add, rename, remove), optional **Trakt** sync, **Google TV home** Continue Watching, backup and restore
- Adult content filter, themes/skins, remappable remote keys
- Private on-device storage; no analytics or telemetry

Requirements: Android 8.0 (API 26) or newer, a stable network, a hardware video decoder recommended. It is made for a remote control; on a phone or tablet everything also works by touch.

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
If Android blocks installation, open **Settings → Apps → Special app access → Install unknown apps** (the wording varies by manufacturer), select your file manager/browser/ADB installer, and allow installation temporarily.
Then open **XtrmePlayer** from the TV launcher or app list.

### Updating
**Settings → Updates → Check for a new version of the app** compares with the published build and installs it over the old one. The app only checks when you press it.

**Do not factory-reset or disable your normal security protections.** Turn off unknown-app installation and network ADB again when you have finished. Unless the project's owner has set up a private key (below), the published build is signed with the public development key in this repository.

### Signing with a private key (project owner)
Anyone can sign an update with the public key, so a private one is safer. Create one, keep a backup of the file and its password, and add these repository secrets (**Settings → Secrets and variables → Actions**): `KEYSTORE_BASE64` (the file, base64), `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` if it differs.

```sh
keytool -genkeypair -keystore release.keystore -alias xtrme -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 release.keystore
```

**Android will not install a build signed with a new key over the old one.** Everybody has to export a backup, uninstall, install again, sign in and restore, once.

## First start

1. Open **XtrmePlayer**. On first run you get the setup screen.
2. Enter your provider's base URL (for example `http://host:port`), username and password. A full M3U link is not needed; `/get.php`, `/player_api.php` and `/xmltv.php` are stripped if pasted.
3. Leave the User-Agent at its default unless your provider requires another value.
4. Select **Save & connect**. The login is checked, then channels, movies, series and the TV guide download. A large catalogue can take several minutes; keep the app open the first time. Notification permission (Android 13+) only shows progress.
5. When it finishes you land on the home screen (hub). Pick **Live TV**, **TV Guide**, **Movies**, **Series** or **Search**.

Catalogue and guide then refresh automatically about every 12 hours. **Settings → Updates → Update channels and guide now** refreshes immediately.

## Using the app

### Live TV
- The left column lists groups, the middle the channels, and a mini player plays the highlighted channel (after a short delay, configurable).
- **OK** on a channel plays it in the mini player. **OK** again on the playing channel goes full screen.
- **Hold OK** (or the Options key) opens the channel menu: add or remove favourite, hide channel or group, open in guide, other versions of this channel, catch-up programmes, **Manage groups**.
- **Left** moves to the group list. Groups include *All channels*, *Favourites*, *Recent channels* and *Continue watching*. Use **Manage groups** to hide several groups at once.
- Type a channel number with the number keys to jump to it.
- Live TV starts on the last non-adult channel you watched (a Settings option).

### Touch (phones and tablets)
- Tap the section name at the top (**☰**) to open the groups. Drag the TV guide in any direction; hold a channel or programme for its options.
- Full screen, live TV: **tap** shows the channel bar, **swipe up/down** changes channel, **double tap** pauses, **hold** opens the options.
- Full screen, movies: **tap** shows the controls, **double tap** on the left or right side jumps back or forward, **hold** opens the options.
- Leaving the app while something plays keeps it in a small window (can be turned off in Settings → Playback).

### Full-screen player
- **Up/Down** (or channel keys) change channel; **OK** shows the channel bar with the current and next programme, group name and a *Catch-up* badge when available. **Back** first removes the bar, then leaves full screen.
- **Hold OK** or the Subtitles key opens the options menu: audio and subtitle tracks (with counts), picture size (Fit / Zoom / Stretch), stream info, favourite, other versions, and **Start this programme from the beginning** where catch-up exists.
- Picture size only changes anything for video that is not 16:9, or has black bars in the picture.
- **Pause** works on live TV: the channel keeps downloading while it is paused (up to 1 GB, or a third of the free space, deleted afterwards) and carries on from there. **Back to live** is in the options. This needs MPEG-TS; a channel played as HLS can only be paused as far back as the provider keeps it.
- A channel that will not play as MPEG-TS is tried as HLS (Settings → Playback → *Live channel format* fixes one).
- **Info** shows channel and stream information (resolution, codec, bitrate).

### TV Guide
- A time grid of channels. Move with the arrows; **Page keys** jump rows. **OK** on a programme that is on now plays it; selecting a future programme only shows its details; selecting a past programme with catch-up plays the replay.
- The guide keeps about three days of past programmes, so catch-up browsing works back as far as your provider's archive and what was imported.

### Catch-up
Available only for channels your provider archives (shown as a *Catch-up* badge with the days kept). Open a channel's menu → catch-up, or select a past programme in the guide, or choose **Start this programme from the beginning** while watching live.

### Movies and Series
Browse categories, open a title for its details page (plot, cast, rating, trailer info when the provider supplies it), then play. Playback resumes where you stopped, and started titles appear under **Continue watching**. Series show seasons and episodes, and the next episode starts by itself when one ends (a Settings option). With your own free TMDB API key (Settings) missing plots, cast, pictures and trailers are filled in. Hold OK for the options menu.

### Parental PIN
**Settings → Live TV and groups → Parental PIN** asks for a PIN before adult content is switched on, hidden groups are shown, or a backup is restored. It keeps children out of the menus; clearing the app's data in Android removes it along with the logins.

### Search
Type with the on-screen keyboard or press the microphone for voice search. Results cover channels, programmes on now, catch-up, movies and series, with the group each channel belongs to. Selecting a channel result previews it live; **Up/Down** walks the results; **OK** goes full screen.

### Providers
**Settings → Providers** lets you add, switch, rename and remove providers. With two or more you can be asked which to use at start-up.

## Remote keys

| Key | Browsing | Full screen |
|---|---|---|
| OK | play / full screen | show channel bar |
| Hold OK | options menu | options menu |
| Up / Down | move | change channel |
| Back | up one level | hide bar, then leave |
| Channel/Page up and down | page the list | change channel |
| Number keys | jump to channel number | jump to channel number |
| Subtitles key | | audio and subtitle menu |
| Info | | stream info |

Every function can be reassigned in **Settings → Remote keys**; the colour and media keys can be given jobs such as favourite, group list, recall (previous channel), open search or guide.

## Settings

Settings are grouped as follows.

- **Account**: provider details, subscription check (expiry and connections), sign out.
- **Providers**: manage several providers.
- **Appearance**: theme/skin, text size, animations.
- **Live TV and groups**: mini-player preview and delay, start on last channel, manage and reveal hidden groups (off, 1 hour, 8 hours or always), hide adult content.
- **Playback**: connection-limit handling, buffer mode, picture size, frame-rate matching.
- **Updates**: refresh now, background refresh.
- **Trakt** (optional): create your own Trakt app, enter its Client ID/Secret, link, sync watched history.
- **Google TV**: Continue Watching on the home screen.
- **Backup**: save settings and favourites to a file, restore from one.
- **Problem report**: diagnostics you can read and clear, safe to share after redacting URLs; a connection-reporting test and a Continue Watching test.

Adult categories and channels stay hidden while the adult switch is on, and are never revealed by the "show hidden groups" option.

## Troubleshooting

- **Black screen or slow start**: some streams take a few seconds to buffer. Try another buffer mode in Playback; check **Settings → Account → Check subscription** that you are not over your connection limit (previews use a connection each; turn off preview or enable the connection-limit option).
- **Two streams / connection-limit errors**: leaving a catch-up or movie stops it immediately; if the provider still reports a limit, wait a few seconds and retry.
- **Guide empty or short**: run **Update channels and guide now**. Providers only archive some days back; see the *Guide history after import* line in the Problem report.
- **No catch-up**: only channels showing the Catch-up badge have it.
- **Audio slightly out of sync**: usually the stream itself; try another version of the channel.
- **Not on Google TV home**: enable it in Settings → Google TV; Android decides when the home screen shows entries, and may need *Customize channels* turned on.
- **Install blocked or cannot update**: see Install and Updating below.

## Reporting a test problem

Open a GitHub issue or reply on the pull request with:

- Device/model, Android version, and app version (`0.1.0` for this build)
- The exact test step and what you expected versus what happened
- Whether the problem occurs on every channel/movie or only particular streams
- Approximate catalogue/EPG size if the problem concerns loading or performance
- A short screenshot or screen recording for navigation/layout issues

For a log, reproduce the problem once, then collect only the relevant app logs. Replace the server hostname, username, password, stream URLs, IP addresses, and account identifiers before sharing. **Never post provider credentials or an unredacted `adb bugreport`.** A full bugreport can contain unrelated private information.

No emulator is required for the supplied APK; real-device testing is the important remaining validation.

## Build

Install JDK 21 and Android SDK 35, then:

```sh
./gradlew testDebugUnitTest assembleDebug
```

The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. GitHub Actions runs unit tests, lint and an emulator end-to-end test (with a fake provider, `tools/fake_provider.py`, driven by `tools/e2e.py`) on every push and pull request. A debug APK is signed with Android's development key and can be installed after allowing unknown sources.

## Testing and limitations

Unit tests use a mock Xtream server and cover login, API mapping, URL generation, errors and XMLTV parsing. Real-provider behaviour, hardware codec compatibility, battery policies and very large catalogues still need a real TV. Live playback uses MPEG-TS. Not implemented: recording, Stalker portals, multiple profiles.

Backend behaviour was informed by [plugin.video.xtreamcodes](https://github.com/chisht/plugin.video.xtreamcodes), independently implemented for Android rather than sharing Python code.

## Privacy

Credentials and catalogue data stay in app-private storage on your device. Provider URLs and media requests go to your configured provider. This project has no analytics or telemetry.

## Updating

Debug builds are signed with the fixed key in `app/debug.keystore`, so a newer build installs over the previous one and keeps your login. Builds made *before* this key was added used a random key; Android refuses to update those in place, so uninstall once, then install the new build.
