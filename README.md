# Resonance

A distraction-free YouTube and local audio music player for **Windows** and **Android** — featuring a Studio Hardware interface, real-time 60fps beat-reactive visualizers, an expanded Pro Audio Studio DSP rack (10-Band EQ, AutoEQ, Sub-Bass, Tube Warmth, Compressor, Slowed + Reverb, Nightcore, Crossfeed, Haas Spatial, 8D Orbit, Lo-Fi Cassette, Vocal Cut), procedural Atmosphere Deck, SponsorBlock auto-skip, Resonance Link (Windows ↔ Android sync & handoff), synced karaoke lyrics with full-script romanization & Studio Lyric Card Designer, live listening insights, and an optional Gemini AI Music Curator.

![Version](https://img.shields.io/badge/release-v1.1.1-FF4F17)
![Windows](https://img.shields.io/badge/Windows-10%2F11%20x64-0D0E10)
![Android](https://img.shields.io/badge/Android-8.0%2B-22C55E)
![License](https://img.shields.io/badge/license-MIT-blue)

---

## Download & Install

Grab the latest installers from the **[Releases](../../releases/latest)** page.

### Windows (10 / 11, 64-bit)

Choose either the installer or the portable version:

- **Installer — `Resonance-Setup-v1.1.1-win-x64.exe`** *(Recommended)*
  1. Download and double-click `Resonance-Setup-v1.1.1-win-x64.exe`.
  2. Click **Install** — no administrator permissions required. It creates Start Menu and Desktop shortcuts and preserves your existing playlists, favorites, hot cues, audio preferences, history, and settings whenever you upgrade.
- **Portable — `Resonance-v1.1.1-win-x64-portable.zip`**
  1. Extract the `.zip` archive to any folder.
  2. Double-click **`Resonance.exe`**.

**What happens on first launch:**
- Resonance checks whether its required media components are already installed on your PC. Anything already available on your system is reused automatically and **never downloaded again**.
- If any component is missing, a setup window downloads only what is needed while showing live progress (MB downloaded, percentage, and speed).
- Once ready, Resonance runs quietly in your **Windows System Tray** (right-click the tray icon to open the player, configure your AI key, check components, restart, or exit cleanly).

### Android (8.0 and newer)

- **Standalone App — `Resonance-v1.1.1-android.apk`**
  1. Download `Resonance-v1.1.1-android.apk` on your Android phone or tablet.
  2. Tap the downloaded file and allow **Install unknown apps** for your browser or file manager if prompted.
  3. Open **Resonance** — it runs completely standalone on your phone with background playback and lock-screen / Bluetooth media controls, and can optionally pair with your Windows PC over local Wi-Fi via **Resonance Link**.

> You can verify any download against the **`SHA256SUMS-v1.1.1.txt`** file included with the release.

---

## Features

### Studio Hardware Interface & Mobile Experience
- **Windows Desktop:** Matte Dark Chassis & Warm Light Stone themes, docked transport bar, collapsible Queue / Lyrics / Lore / AI drawer, fullscreen Listening Room stage, and `Ctrl + K` Command Palette.
- **Android Mobile:** Living album-art aurora backdrop, 3×3 swipeable **Listen Again** carousel (up to 3 pages of deduplicated recent tracks), mood filter pills, floating glassmorphic mini-player, and a YouTube-Music-style slide-up **Up Next / Lyrics / Related** sheet with precise 1:1 directional swipe controls.

### 6-Style Beat-Reactive Audio Visualizer & Live BPM Meter
Driven by real-time 60fps spectral analysis with live **BPM detection** across six visual styles (press `V` on desktop or switch directly inside the Android player):

| Style | Look & Feel |
|---|---|
| **SPECTRUM** | 28-band rounded LED frequency bars with floating gravity peak caps and frequency ruler |
| **PULSE** | Beat-reactive concentric radial rings and shockwaves that punch with every kick and snare |
| **SCOPE** | Real-time oscilloscope waveform with phosphor persistence trail |
| **MIRROR** | Symmetrical dual-mirror spectrum bars |
| **RIBBON** | Flowing multi-layered frequency waves |
| **VU METER** | Analog-style stereo ballistic meters with calibrated dB ticks and center LED bridge |

### Pro Audio Studio DSP Rack & AutoEQ
Shape any song in real time on both Windows and Android:
- **Presets & Pitch/Speed:** **Normal**, **Slowed + Reverb**, **Nightcore**, independent Speed (`0.5×` – `2.0×`), Voice Pitch (`-12` to `+12` semitones), **Tape Pitch Link**, adjustable **Reverb Mix / Room Size / Decay**, and Loudness Normalization.
- **10-Band Parametric EQ & Mastering:** Full 10-band equalizer (`32 Hz` – `16 kHz`) with curated genre presets, **Master Preamp** (`-12` to `+12 dB`), **Sub-Bass Enhancer**, **Vocal Presence & Air**, **Tube Warmth**, and **Mastering Compressor**.
- **AutoEQ Headphone Calibration:** 25+ curated headphone and IEM calibration profiles (Sony WH-1000XM4/XM5, AirPods Pro 2, Sennheiser HD 600/650/560S, ATH-M50x, DT 770/990, Moondrop Chu II/Aria, Galaxy Buds2 Pro, and more).
- **Spatial & Creative FX:** **Crossfeed** (with strength slider), **Haas Spatial Widener**, **Stereo Width** (`0%` – `200%`), **L/R Balance**, **Mono Downmix**, **Karaoke Vocal Cut** (with depth slider), **Lo-Fi Cassette** (with grit slider), and **8D Orbit** (with speed control).
- **Global Studio Presets & Per-Track Audio Memory:** Save and recall custom full-rack presets globally, or let Resonance automatically remember your FX/EQ/speed settings per song.
- **Smooth Crossfade, Sleep Timer & A-B Loop:** Configurable crossfade transitions (`0s / 2s / 4s / 6s`), fade-out sleep timer, and custom A-B section looping.

### Atmosphere Deck (Ambient Mixer)
Layer five live procedural ambient textures underneath any song — **Rain**, **Vinyl Crackle**, **Brown Noise**, **Fireplace**, and **Café** — with independent volume sliders. Pairs especially well with **Slowed + Reverb** and late-night listening.

### SponsorBlock for Music
Automatically detects and skips non-music video intros, skits, and silent outros on YouTube music videos, with amber markers directly on the scrubber bar and a one-click Undo option.

### Resonance Link (Windows ↔ Android over Wi-Fi)
Pair your Android phone with your Windows PC over local Wi-Fi with zero cloud accounts:
- **Remote Control:** Control Play/Pause, Next/Prev, Seek, and Volume on your PC right from your phone.
- **One-Tap Handoff:** **Pull from PC** or **Send to PC** to transfer the exact track, timestamp, queue, and audio effects between devices.
- **Two-Way Sync:** Sync Playlists, Favorites, Hot Cues, and Sonic Profiles bidirectionally.

### Hot Cue Moments & 20-Second Highlights Reel
- Pin up to **4 Hot Cue timestamps** per track with custom notes (e.g., *"Guitar solo"*, *"Drop"*) — jump instantly via pads or keys `1`–`4` on desktop.
- Play a **Highlights Reel** across any playlist or queue to preview 20-second highlights starting from each track's Cue 1 (or main drop).

### Synced Karaoke Lyrics, Full-Script Romanization & Studio Lyric Card Designer
- Multi-source synced and plain lyrics with click-to-seek, manual lyrics search, and a **`−0.5s / SYNC / +0.5s`** timing nudge pill.
- **Full-Script Romanization (`ROM`):** Full sentence-level phonetic reading lines for Japanese (Kanji + Kana), Korean (Hangul), Chinese (Pinyin), Cyrillic, Greek, and more — backed by an automatic contextual fallback with zero AI quota usage.
- **Studio Lyric Card Designer:** Organized **Content | Style | Elements** workspace supporting up to **6 lyric lines** (or a custom quote), **3 aspect ratios** (`4:5 Portrait`, `1:1 Square`, `9:16 Story`), **8 visual themes** plus custom background image upload with **Blur & Dim** sliders, custom accent color picker, **4 typography styles** with alignment & font-size controls, individual element toggles, custom footer signature, and one-click PNG copy/download/share.

### Hybrid Local Files & Offline Caching
- Import individual local **MP3, FLAC, WAV, M4A, OGG, and OPUS** files — or scan an entire music folder directly into your Local Vault — and mix them seamlessly with YouTube tracks in the same queue and playlists.
- **Cache Offline:** Save YouTube tracks locally on your PC or phone for instant offline playback during commutes and flights.

### Smart Auto-Mixes, Vault Digger Shuffle & Sonic Flow Sequencer
- **Vault Digger Shuffle:** Smart anti-repeat shuffle that tracks session history, skips duplicate titles, avoids back-to-back artists, and surfaces underplayed tracks.
- **Smart Auto-Mixes:** Automatically builds **Forgotten Gems**, **Late-Night Rotation**, **Heavy Rotation**, and **Fresh Discoveries** locally from your listening history.
- **Sonic Flow Sequencer:** Sorts any playlist or queue into a smooth **Energy Arc (Chill → Peak → Cool-down)**, **Warm-Up**, **Wind-Down**, or **Similar Vibe** using local acoustic fingerprints, remembering your active flow mode.

### Liner Notes, Discord Rich Presence & ListenBrainz Scrobbling
- **Liner Notes & Song Lore:** View verified release year, album, label, region, genres, and artist/song background summaries from MusicBrainz and Wikipedia.
- **Discord Rich Presence (Windows):** Displays your active track, BPM, and audio vibe (e.g., *Slowed + Reverb*) on Discord Desktop. Configure your free Discord Application ID in **Settings → Discord · ListenBrainz · Engine** with live connection status.
- **ListenBrainz Scrobbling (Windows & Android):** Optionally paste your free ListenBrainz token in Settings to scrobble your listening history.

### Live Listening Insights & Optional Gemini AI Curator
- **Listening Insights:** Updates live across **7 Days**, **30 Days**, and **All Time** with play counts, listening minutes, streaks, hourly/daily charts, top tracks, and one-click Top Mix.
- **AI Music Curator *(Optional)*:** Chat about moods or genres with Google Gemini and turn recommendations into playlists. Every other feature in Resonance uses **zero** AI quota.

---

## Setting Up the Optional AI Music Curator

Resonance works completely without an API key. If you want to enable the **AI Music Curator**:

1. Get a free API key from **[Google AI Studio](https://aistudio.google.com/apikey)**.
2. Open the key dialog directly inside Resonance:
   - **Windows / Web:** Click **AI Key / Settings** in the header (or right-click the Windows tray icon → **Configure Gemini API Key**).
   - **Android:** Tap the **Key** icon in the top bar or open the **AI** tab → **Set API Key**.
3. Paste your key and click **Save** — it takes effect immediately with no restart needed.

---

## Keyboard Shortcuts (Windows / Desktop)

| Shortcut | Action |
|---|---|
| `Space` | Play / Pause |
| `N` / `Shift + →` | Next track |
| `P` / `Shift + ←` | Previous track |
| `←` / `→` | Seek backward / forward 5 seconds |
| `↑` / `↓` | Volume up / down |
| `M` | Mute / Unmute |
| `L` | Cycle repeat mode (Off / All / One) |
| `S` | Toggle Shuffle |
| `1` – `4` | Jump to Hot Cue pads 1–4 |
| `F` | Toggle full-screen Listening Room stage |
| `V` | Switch visualizer style |
| `/` | Focus search bar |
| `Ctrl + K` | Open Command Palette |
| `Esc` | Close active overlay or modal |

---

## Privacy & Local Data

- **No account required** — Resonance never asks you to sign up or log in.
- **Stored on your device** — Playlists, favorites, hot cues, audio preferences, listening history, offline cache, and optional API/ListenBrainz tokens stay locally on your PC or phone.
- **Local-only sync** — Resonance Link communicates directly over your home Wi-Fi network with no cloud server in between.

---

## Troubleshooting

- **Windows SmartScreen says "Windows protected your PC":** Because the installer is independently published without a paid commercial certificate, click **More info** → **Run anyway**. You can also verify the file hash against `SHA256SUMS-v1.1.1.txt`.
- **Discord Rich Presence says "Needs Discord Application ID":** Create a free app at **[discord.com/developers/applications](https://discord.com/developers/applications)**, copy its 17–20 digit Application ID, paste it into **Settings → Discord · ListenBrainz · Engine**, and click **Save** while Discord Desktop is running.
- **Resonance Link can't connect from Android to PC:** Make sure your phone and PC are on the same Wi-Fi network, allow Node.js/Resonance through Windows Firewall on Private networks, and enter the `IP:3000` shown in the PC's **Link** modal.
- **Lyrics feel slightly early or late on a music video:** Tap **`−0.5s`** or **`+0.5s`** in the Lyrics panel to nudge sync timing immediately, or tap **Search Lyrics** to enter the clean song title.
- **Android blocks APK installation:** Open **Settings → Apps → Special app access → Install unknown apps** and enable permission for your browser or file manager.

---

## License

Released under the **MIT License**.
