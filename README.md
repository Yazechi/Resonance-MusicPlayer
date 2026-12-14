# Resonance

A distraction-free YouTube music player for **Windows** and **Android** — featuring a Studio Hardware interface, real-time beat-reactive visualizers, an adjustable Audio Studio (Slowed + Reverb, Nightcore, Pitch, Reverb, 5-Band EQ), synced lyrics, live listening insights, and an optional Gemini AI Music Curator.

![Version](https://img.shields.io/badge/release-v1.0.0-FF4F17)
![Windows](https://img.shields.io/badge/Windows-10%2F11%20x64-0D0E10)
![Android](https://img.shields.io/badge/Android-8.0%2B-22C55E)
![License](https://img.shields.io/badge/license-MIT-blue)

---

## Download & Install

Grab the latest installers from the **[Releases](../../releases/latest)** page.

### Windows (10 / 11, 64-bit)

Choose either the installer or the portable version:

- **Installer — `Resonance-Setup-v1.0.0-win-x64.exe`** *(Recommended)*
  1. Download and double-click `Resonance-Setup-v1.0.0-win-x64.exe`.
  2. Click **Install** — no administrator permissions required. It creates Start Menu and Desktop shortcuts and keeps your existing playlists, favorites, history, and settings whenever you upgrade.
- **Portable — `Resonance-v1.0.0-win-x64-portable.zip`**
  1. Extract the `.zip` archive to any folder.
  2. Double-click **`Resonance.exe`**.

**What happens on first launch:**
- Resonance checks whether its required media components are already installed on your PC. Anything already available on your system is reused automatically and **never downloaded again**.
- If any component is missing, a setup window downloads only what is needed while showing live progress (MB downloaded, percentage, and speed).
- Once ready, Resonance runs quietly in your **Windows System Tray** (right-click the tray icon to open the player, configure your AI key, check components, restart, or exit cleanly).

### Android (8.0 and newer)

- **Standalone App — `Resonance-v1.0.0-android.apk`**
  1. Download `Resonance-v1.0.0-android.apk` on your Android phone or tablet.
  2. Tap the downloaded file and allow **Install unknown apps** for your browser or file manager if prompted.
  3. Open **Resonance** — it runs completely standalone on your phone with no PC required, including background playback and lock-screen / Bluetooth media controls.

> You can verify any download against the **`SHA256SUMS-v1.0.0.txt`** file included with the release.

---

## Features

### Studio Hardware Interface
- Switch between **Dark Chassis** and **Light Stone** themes at any time.
- Clean docked playback bar, collapsible side drawer for **Queue**, **Lyrics**, and **AI Curator**, plus a full-screen **Listening Room** stage for distraction-free listening.
- Responsive layout with full touch support on phones and tablets.

### 6-Style Beat-Reactive Audio Visualizer
Reacts directly to live sub-bass, kick, snare, vocals, and treble across six visual styles (click the visualizer badge or press `V` on desktop to switch):

| Style | Look & Feel |
|---|---|
| **SPECTRUM** | Classic multi-band LED frequency bars with floating peak-hold caps |
| **PULSE** | Beat-reactive concentric radial rings that punch with every kick and snare |
| **SCOPE** | Stereo oscilloscope waveform driven by the live audio signal |
| **MIRROR** | Symmetrical dual-mirror spectrum bars |
| **RIBBON** | Flowing multi-layered frequency waves |
| **VU METER** | Analog-style left/right stereo level meters with peak markers |

### Audio Studio & Sound Effects
Shape any track in real time without restarting playback:
- **Presets:** Instant **Normal**, **Slowed + Reverb**, **Nightcore**, and **Studio** presets.
- **Independent Speed & Voice Pitch:** Adjust playback speed (`0.5×` – `2.0×`) and voice pitch (`-12` to `+12` semitones) independently, or toggle **Tape Link** to lock pitch to speed like vinyl/cassette.
- **Adjustable Reverb:** Fine-tune **Mix**, **Room Size**, and **Decay**.
- **5-Band Equalizer & Loudness Normalization:** Sculpt bass, mids, and highs (`60 Hz` – `14 kHz`) and keep volume consistent across tracks.
- **Sleep Timer & A-B Loop:** Fade out automatically after a timer or at the end of the current track, and loop any custom section (`A` → `B`) of a song.

### Synced Lyrics & Manual Search
- Automatically fetches time-synced karaoke lyrics (or plain lyrics when timed lines aren't available) from multiple free lyric sources.
- Click any lyric line to jump straight to that moment in the song.
- If a track has an unusual title, use the built-in **manual lyrics search** inside the Lyrics panel to find the exact song.

### Playlists, Favorites & Queue
- Search YouTube directly and play tracks immediately, or add them to your queue with **Play Next** / **Add to Queue**.
- Reorder songs in your queue and playlists with smooth **drag-and-drop** on both desktop and mobile touchscreens.
- **Favorites** heart button for one-click bookmarking.
- **Import & Export:** Import tracks straight from YouTube links or `.m3u` / `.json` files, and back up your playlists anytime.

### Live Listening Insights
- Updates automatically as you listen — filter across **7 Days**, **30 Days**, or **All Time**.
- View total plays, listening minutes, active streaks, discovery rate, daily/hourly/weekday charts, top tracks, top artists, and your listening persona.
- Launch your **Top Mix** or save your most-played songs as a playlist in one click.

### AI Music Curator *(Optional)*
- Chat naturally about your mood, genre, or favorite artists and get tailored song recommendations that take your listening history into account.
- Play any recommended track directly from chat or save an entire AI-curated set as a new playlist.

---

## Setting Up the AI Music Curator (Optional)

Resonance works completely without an API key. If you want to enable the **AI Music Curator**:

1. Get a free API key from **[Google AI Studio](https://aistudio.google.com/apikey)**.
2. Open the key dialog directly inside Resonance:
   - **Windows / Web:** Click the **AI Key** button in the header or inside the **AI Curator** panel (or right-click the Windows tray icon → **Configure Gemini API Key**).
   - **Android:** Open the **AI** tab and tap **Set API Key**.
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
| `F` | Toggle full-screen Listening Room stage |
| `V` | Switch visualizer style |
| `/` | Focus search bar |
| `Ctrl + K` | Open Command Palette |
| `Esc` | Close active overlay or modal |

---

## Privacy & Local Data

- **No account required** — Resonance never asks you to sign up or log in.
- **Stored on your device** — Your playlists, favorites, listening history, and optional Gemini API key are saved locally on your PC or phone.
- **Direct streaming** — Audio, lyrics, and optional AI chat requests go directly from your device to their respective services with no middleman server.

---

## Troubleshooting

- **Windows SmartScreen says "Windows protected your PC":** Because the installer is independently published without a paid commercial certificate, click **More info** → **Run anyway**. You can also verify the file hash against `SHA256SUMS-v1.0.0.txt`.
- **First launch takes a moment on Windows:** Resonance only downloads missing audio components once. Subsequent launches start in under a second.
- **A track doesn't find lyrics automatically:** Open the **Lyrics** panel and enter the clean artist and song title in the manual search bar.
- **AI Curator says API key is missing or invalid:** Open the **AI Key** dialog in the app, paste a valid Google AI Studio key, and click **Save**.
- **Android blocks APK installation:** Open **Settings → Apps → Special app access → Install unknown apps** and enable permission for the browser or file manager you used to download the `.apk`.

---

## License

Released under the **MIT License**.
