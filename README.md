<p align="center">
  <img src="docs/images/ensemble-hero-banner.jpg" alt="Ensemble — Android music player with Zeek DJ and Liquid Glass" width="100%">
</p>

<h1 align="center">Ensemble</h1>

<p align="center">
  <strong>Your music. Your flow.</strong><br>
  A community-built Android music player forked from Revera, featuring <strong>Zeek DJ</strong>, Liquid Glass UI, synced lyrics, AutoMix, and in-app auto-updates.
</p>

<p align="center">
  <a href="https://github.com/phronesis404-ai/Ensemble/releases/latest">
    <img src="https://img.shields.io/github/v/release/phronesis404-ai/Ensemble?style=flat-square&color=1ED760&label=Release" alt="Latest Release">
  </a>
  <a href="https://github.com/phronesis404-ai/Ensemble/releases/latest">
    <img src="https://img.shields.io/badge/Download-ARMv8%20APK-121212?style=flat-square&logo=android&logoColor=1ED760" alt="Download ARMv8 APK">
  </a>
  <a href="https://discord.gg/xJuu37Jtp">
    <img src="https://img.shields.io/badge/Discord-Join-5865F2?style=flat-square&logo=discord&logoColor=white" alt="Join Discord">
  </a>
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square" alt="GPL-3.0 License">
  </a>
</p>

<p align="center">
  <sub><em>Ensemble is an independent community fork — not affiliated with or endorsed by Revera or Spotify.</em></sub>
</p>

---

## Screenshots

<p align="center">
  <img src="docs/screenshots/ensemble-home-immersive.jpg" width="34%" alt="Ensemble Immersive Home with Zeek shortcut and Liquid Glass mini-player">
  &nbsp;&nbsp;&nbsp;
  <img src="docs/screenshots/ensemble-album-starboy.jpg" width="34%" alt="Ensemble Album view showing Starboy with Liquid Glass chrome">
</p>

<p align="center">
  <sub>Immersive Home with Liquid Glass &amp; Zeek DJ shortcut &nbsp;·&nbsp; Album view with dynamic cover tint &amp; floating controls</sub>
</p>

---

## Why Ensemble?

- **🎧 Zeek DJ 2.0** — Build and steer a live 8-track queue right inside the player with six mood modes (`Chill`, `Workout`, `Ascend`, `Descend`, `Night drive`, `Party`) plus your own **Custom Vibe Builder** (start/target BPM & energy curves, discovery bias, focus genres). See compact **"Why this track?"** reason pills, steer live toward more familiar or obscure picks, save any Zeek set straight to a Spotify playlist, share a 1080×1920 session recap card with its BPM flow arc, and link Sleep Timer wind-down to `Descend`.
- **🎙️ Zeek Voice Studio (`:zeek-voice`)** — Optional online DJ commentary with a dedicated Voice Studio sheet, conversational radio-host timing (anti-repeat, cooldowns, pause/seek suppression), and independent music ducking. Powered by Edge TTS (no key needed) with automatic fallback to Éist when configured.
- **🧩 Daily-driver launch hooks & Backup** — Upgraded resizable Now Playing widget (with `ZK` quick launch), compact 2×1 Zeek DJ widget, Android Quick Settings tile, launcher app shortcuts (`Start Zeek DJ`, `Liked Songs`, `Search`), toggleable time-aware Zeek Home hint, and local JSON Backup & Restore (excludes passwords, tokens, and media).
- **🪟 Two polished looks** — Switch anytime between **Immersive** (Liquid Glass tab bar & mini-player, album-tinted backdrops, ported from [BitChord](https://github.com/kushagrasinghx/BitChord)) and **Classic**.
- **⚡ Signed auto-updates** — Get update prompts right inside the app with release notes for every build and install updates in place without uninstalling (from `v1.0.4+`).
- **🎵 Full Spotify library & playback** — Home, Search, Browse, New releases, folders, playlists, podcasts & audiobooks, Spotify Connect, Jam, and Android Auto.
- **🎤 Synced lyrics & meanings** — Word-by-word and line-by-line synced lyrics with translations, custom sizing/tint, and Genius annotations.
- **🎚️ AutoMix & audio tools** — Beat/downbeat analysis (`Beat This!`), Camelot harmonic matching, dual-deck EQ/crossfade transitions for supported local and extension audio, 10-band EQ, per-output audio profiles, and Stats for Nerds.
- **🧩 Sandboxed extensions** — Optional third-party Rhino scripts for extra sources, lyrics, downloads, and Home shelves with explicit permission review.

> **Playback note:** AutoMix transitions apply to supported local and extension audio. Spotify tracks picked by Zeek hand off through normal Spotify playback.

---

## Download & Install

1. Open the [**Latest Release**](https://github.com/phronesis404-ai/Ensemble/releases/latest).
2. Download the APK for your device:
   - **`ARMv8`** — most modern 64-bit Android phones *(recommended)*
   - **`ARMv7`** — older 32-bit devices
   - **`universal`** — works on both architectures (larger file)
   - **`TV`** — Android TV build
3. Install it and sign in. Future updates download and install automatically inside Ensemble.

<details>
<summary><strong>More screenshots (Immersive & Classic)</strong></summary>

<br>

**Immersive**

| Home | Player |
|:---:|:---:|
| <img src="docs/screenshots/immersive-home.jpg" width="220" alt="Immersive home"> | <img src="docs/screenshots/immersive-player.jpg" width="220" alt="Immersive player"> |

**Classic**

| Home | Player | Artist | Album |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/home.jpg" width="200" alt="Classic home"> | <img src="docs/screenshots/player.jpg" width="200" alt="Classic player"> | <img src="docs/screenshots/artist.jpg" width="200" alt="Classic artist"> | <img src="docs/screenshots/album.jpg" width="200" alt="Classic album"> |

</details>

---

## Community & Changelog

- **Discord:** [discord.gg/xJuu37Jtp](https://discord.gg/xJuu37Jtp) — bug reports, feedback, and updates
- **Changelog:** [CHANGELOG.md](CHANGELOG.md) — full release-by-release notes (also shown in the in-app update dialog)
- **Web preview:** static landing page in [`site/`](site/) (`python3 -m http.server -d site 4173`)

---

<details>
<summary><strong>Build from source &amp; project modules</strong></summary>

<br>

### Prerequisites
- JDK 17+
- Android SDK with `compileSdk 37` (`minSdk 29`, `targetSdk 36`)
- Optional for rebuilding native Rust transport (`base/audio-transport-rust`): Android NDK `28.0.13004108` and Rust targets `aarch64-linux-android` & `armv7-linux-androideabi` *(prebuilt ARM libraries are already checked in under `base/engine-android/src/main/jniLibs/`)*

```sh
cd base
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

### Build metadata
- **Application IDs:** `app.ensemble.dev` (standard) · `app.ensemble.automixlab` (`-PautomixLab`)
- **CI & Releases:** `.github/workflows/android.yml` (PR checks & tests), `.github/workflows/release.yml` (signed R8-minified releases), `.github/workflows/nightly.yml` (nightly builds)
- **Docs:** [`CONTRIBUTING.md`](CONTRIBUTING.md) · [`docs/automix/README.md`](docs/automix/README.md) · [`docs/extensions/GUIDE.md`](docs/extensions/GUIDE.md) · [`docs/extensions/API.md`](docs/extensions/API.md)

### Modules (`base/`)

| Module | Role |
|---|---|
| `:app` | Compose UI (Immersive & Classic), Zeek DJ screens/replenisher, widgets/QS tile/shortcuts, Android TV UI |
| `:zeek-voice` | Online Zeek Voice Studio (`VoiceRepository`, Edge TTS & Éist providers, `ZeekCommentaryPolicy`, `VoiceAudioOutput`) |
| `:automix` | Pure Kotlin beat analysis, `DjSetPlanner` / `DjVibe` mood curves, cue planning |
| `:api` / `:api-spotify` / `:api-ytmusic` / `:api-web` | Shared contracts, Spotify Web Player API, YouTube Music, web bridge |
| `:host-android` / `:host-cdp` | Playback service, media session, Android Auto, desktop test harness |
| `:engine` / `:engine-android` | Native audio engine & checked-in ARM Rust transport libraries |
| `:extensions` / `:extensions-cli` | Rhino extension sandbox and desktop test runner |
| `:catalog` / `:wear` / `:pass` | Metadata search, Wear OS companion, local QR setup transfer |

</details>

---

## Privacy & License

- **No built-in download source & no DRM circumvention** — offline audio requires a user-installed extension.
- **On-device Zeek preferences** — likes, dislikes, and surfaced-track cooldown stay locally on your device.
- **Terms notice** — blocking ads goes against Spotify's Terms of Use and may put accounts at risk.
- **Affiliation** — *Ensemble is not affiliated with or endorsed by Revera or Spotify.* Spotify is a trademark of Spotify AB.

Licensed under **GPL-3.0** — see [`LICENSE`](LICENSE), [`FORK.md`](FORK.md), and [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

Fork lineage: [Myspoti](https://github.com/kota-zo/myspoti) → [Orpheon](https://github.com/kota-zo/Orpheon) → [Revera](https://github.com/caruno-git/Revera) → **Ensemble**.
Also built with [BitChord](https://github.com/kushagrasinghx/BitChord), [Spotui](https://github.com/Spotui/Spotui) / [Metrolist](https://github.com/MetrolistGroup/Metrolist), [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor), [Reorderable](https://github.com/Calvin-LL/Reorderable), Beat This! (MIT), and Inter & Manrope fonts.
