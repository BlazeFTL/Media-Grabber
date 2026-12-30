<p align="center">
  <img src="docs/banner.png" alt="Media Grabber: Browse. Detect. Download." width="100%">
</p>

<p align="center">
  <a href="https://github.com/BlazeFTL/Media-Grabber/releases/latest"><img src="https://img.shields.io/github/v/release/BlazeFTL/Media-Grabber?style=for-the-badge&label=Release&color=6237C8" alt="Latest release"></a>
  <a href="https://github.com/BlazeFTL/Media-Grabber/releases"><img src="https://img.shields.io/github/downloads/BlazeFTL/Media-Grabber/total?style=for-the-badge&label=Downloads&color=9C6BFF" alt="Total downloads"></a>
  <a href="https://github.com/BlazeFTL/Media-Grabber/actions/workflows/build.yml"><img src="https://img.shields.io/github/actions/workflow/status/BlazeFTL/Media-Grabber/build.yml?style=for-the-badge&label=Build" alt="Build status"></a>
  <br>
  <img src="https://img.shields.io/badge/Android-11%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 11+">
  <img src="https://img.shields.io/badge/ABI-arm64%20%7C%20armv7%20%7C%20x86__64-455A64?style=flat-square" alt="arm64-v8a, armeabi-v7a, x86_64">
  <img src="https://img.shields.io/badge/Kotlin-2.1-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin 2.1">
  <img src="https://img.shields.io/badge/Jetpack_Compose-Material_3-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose">
</p>

<p align="center">
  An Android browser with built-in ad blocking and a fast video downloader.
</p>

<p align="center">
  <a href="https://github.com/BlazeFTL/Media-Grabber/releases/latest"><b>Download APK</b></a> ·
  <a href="#screenshots"><b>Screenshots</b></a> ·
  <a href="#features"><b>Features</b></a> ·
  <a href="#build"><b>Build</b></a>
</p>

---

<h2 id="screenshots"><img src="docs/icons/screens.svg" width="28" align="top" alt=""> Screenshots</h2>

<p align="center">
  <img src="docs/screenshots/home.png" width="32%" alt="Home screen">
  <img src="docs/screenshots/browser.png" width="32%" alt="Media detected on a page">
  <img src="docs/screenshots/download.png" width="32%" alt="Quality picker">
</p>
<p align="center"><sub><b>Home</b> · <b>Detection</b> · <b>Quality picker</b></sub></p>

<p align="center">
  <img src="docs/screenshots/menu.png" width="32%" alt="Browser menu">
  <img src="docs/screenshots/themes.png" width="32%" alt="Themes and popup blocker">
  <img src="docs/screenshots/settings.png" width="32%" alt="Download settings">
</p>
<p align="center"><sub><b>Menu</b> · <b>Themes</b> · <b>Download settings</b></sub></p>

<h2 id="features">Features</h2>

### <img src="docs/icons/detect.svg" width="28" align="top" alt=""> Media detection

- Finds MP4, WEBM and HLS streams as you browse, with a live count on the download button
- Shows resolution, size, format, duration and thumbnail before you download
- Sort by quality or size, and hide tiny files
- Detects subtitles and saves them next to the video
- Switch engines: built-in **Grab** (**NewPipe** on YouTube) or **yt-dlp**

### <img src="docs/icons/download.svg" width="28" align="top" alt=""> Downloader

- 1 to 64 connections per download, up to 10 downloads at once
- Pause, resume and automatic retries, also from the notification
- Merges HLS (including AES-128) and separate audio/video tracks
- Speed limit, custom folder and rename before saving

### <img src="docs/icons/shield.svg" width="28" align="top" alt=""> Blocking

- **uBlock Origin** built in
- Popup and redirect blocker with per-site allow/block rules, can be turned off
- Asks before a page opens another app

### <img src="docs/icons/browser.svg" width="28" align="top" alt=""> Browser

- **GeckoView** engine, the core of Firefox
- Long-press links: open in new tab, copy link, copy link text, share
- History, bookmarks, desktop site and DuckDuckGo search
- Clear history, cookies and cache
- One-tap shortcuts to YouTube, Facebook, Instagram, TikTok, X, Reddit and more

### <img src="docs/icons/tabs.svg" width="28" align="top" alt=""> Tabs

- Swipe right to close, swipe left to pin
- Long press to select a range
- Search, recently closed and close duplicates

### <img src="docs/icons/theme.svg" width="28" align="top" alt=""> Personalization

- 16 themes: 8 solid and 8 gradient
- In-app updates from GitHub Releases: weekly, 15 days or monthly

<h2 id="install"><img src="docs/icons/install.svg" width="28" align="top" alt=""> Install</h2>

1. Get the APK for your device (`arm64-v8a` for most phones) from [Releases](https://github.com/BlazeFTL/Media-Grabber/releases/latest).
2. Allow installs from your browser or file manager.
3. Allow **All files access** so downloads can be saved to your chosen folder.

> [!NOTE]
> Requires Android 11 or newer on an `arm64-v8a`, `armeabi-v7a` or `x86_64` device. DRM-protected streams are not supported.

<h2 id="build"><img src="docs/icons/build.svg" width="28" align="top" alt=""> Build</h2>

**GitHub Actions:** open **Actions → Build APK → Run workflow**.

| Option | Effect |
| --- | --- |
| `release` | Publish a GitHub release |
| `bump` | Increase the version in `version.txt` |
| `shrink` | Shrink the APK with R8 |

<details>
<summary><b>Build locally</b></summary>
<br>

Needs JDK 17, Gradle 8.11.1 and Android SDK 36. uBlock Origin is not stored in the repo, so add it first:

```sh
git clone https://github.com/BlazeFTL/Media-Grabber
cd Media-Grabber
gh release download -R gorhill/uBlock -p '*.firefox.signed.xpi' -O ubo.xpi
unzip -qo ubo.xpi -d app/src/main/assets/ubo
gradle assembleRelease
```

</details>

<h2><img src="docs/icons/heart.svg" width="28" align="top" alt=""> Built with</h2>

[GeckoView](https://mozilla.github.io/geckoview/) ·
[uBlock Origin](https://github.com/gorhill/uBlock) ·
[youtubedl-android](https://github.com/yausername/youtubedl-android) ·
[yt-dlp](https://github.com/yt-dlp/yt-dlp) ·
[NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) ·
[Media3](https://github.com/androidx/media) ·
[Jetpack Compose](https://developer.android.com/compose)

---

<p align="center"><sub>Download only content you have the right to save.</sub></p>
