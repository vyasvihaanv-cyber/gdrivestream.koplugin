# Google Drive Stream (`gdrivestream.koplugin`) for KOReader

Link your **Google Drive** (entire My Drive or a single folder) to **KOReader** on Kindle (plus Kobo, PocketBook, and Linux) and **stream ebooks and audiobooks without downloading files to device storage**.

> **Honest status note:** All modules are verified by an automated LuaJIT + Python test suite using mocks and Linux loopback/FIFO tests (`python3 tests/run_tests.py`), **not yet on physical Kindle hardware**. UI rendering, Bluetooth routing, and KinAMP interaction on a real device may need minor tweaks.

---

## How "Zero Storage Download" Works

- **Ebooks & Google Docs (`/tmp` kernel RAM `tmpfs` only):** KOReader's engines (`crengine`, `MuPDF`, `DjVuLibre`) require a POSIX file path. Before streaming a book, the plugin checks `/proc/mounts` to confirm `/tmp` (or `/dev/shm`) is RAM-backed `tmpfs` and enforces a strict byte cap (`24 MB` default, `4 MB` free headroom). Opening a new book replaces the old one, and closing the book, exiting KOReader, or tapping **Purge RAM Buffer Now** deletes it from RAM and scrubs the `/tmp` path from KOReader's Read History. Flash storage (`/mnt/us`) never holds book files.
- **Audiobooks (KinAMP loopback HTTP / RAM FIFO — zero temp files):** Audio files are too big for `/tmp` RAM, so they are pulled in `256 KB` HTTP `Range` chunks into a `2 MB` in-memory queue and streamed over a `127.0.0.1` loopback socket to **[KinAMP](https://github.com/kbarni/KinAMP)** (or a FIFO pipe to a CLI stdin player). Even a 500 MB audiobook writes **0 bytes** to flash or `/tmp` *(exception: small `.m4b`/`.m4a` chapters in KinAMP; see Step 4)*.
- **Tiny optional state only:** When enabled, only Drive-ID-keyed metadata (~1–4 KB of reading position, bookmarks, highlights, and audiobook timestamps) is saved in `koreader/settings/` (and optionally synced to Drive's hidden `appDataFolder`).

---

## Capabilities Summary

| Area | Capabilities |
|---|---|
| **Drive Access** | Private Drive via **OAuth 2.0 PKCE** (`drive.readonly`, automatic token refresh) or **API Key** for any *"Anyone with the link → Viewer"* shared folder; supports shortcuts, Shared Drives, pagination, search, sorting by Name or Modified Date, and **Pin as Linked Root Folder**. |
| **Library Tab** | Shows virtual **Books** and **Audiobooks** folders directly inside KOReader's Library / Home folder alongside your Kindle library folder (selected via an interactive Google Drive folder picker or long-press). |
| **Setup** | Built-in **PIN-protected Wi-Fi Portal + QR Code** (`http://<ip>:8765/?pin=...`), **Quick Paste** / `--push` from computer, USB import of `gdrivestream_auth.json`, or on-device dialogs. |
| **Ebooks** | Streams 21+ formats (`EPUB`, `PDF`, `CBZ`, `CBR`, `FB2`, `MOBI`, `AZW3`, `DJVU`, `TXT`, etc.) + exports native **Google Docs to EPUB** on the fly; preserves bookmarks/annotations per Drive File ID; **Recently Streamed Books** for 1-tap re-stream. |
| **Web Reader** | The hosted PWA / LAN page doubles as a desktop-class reader for **EPUB, PDF, MOBI/AZW3, FB2, CBZ, TXT, Markdown & HTML** with TOC, themes, text controls, keyboard navigation and two-way position sync with the Kindle. |
| **Phone App & PWA** | Material 3 Android app & PWA (`System`/`Dark`/`AMOLED`/`Light` themes, pure tonal surfaces, and drifting radial ambient backdrop) with interactive spring-drag **Now Playing** sheet (`248 dp` breathing cover art, squircle Play/Pause morph, directional track transitions, double-tap skip, segmented drawers), spring-animated **Floating Pill Mini-Player**, calm **Home** feature & streak summary, **Library** Cover Grid / Pull-to-Refresh / plain breadcrumbs, and `2:3` portrait **Books & Notes** (`HighlightsSheet` + Quote Card PNG/Markdown export). |
| **Audiobooks** | Auto-detects **KinAMP** (`MP3`, `OGG`, `FLAC`, `WAV`, `AAC` over loopback HTTP; small `M4B`/`M4A` in verified RAM `tmpfs`) or stdin CLI players (`mpg123`, `mplayer`, `sox`/`play`, `ffplay`, custom commands); folder playlists in natural track order; **Now Playing** controls (play/pause, ±30 s skip, next/prev track, chapter skip + chapter list with timestamps, track picker, KinAMP volume / CLI speed, sleep timer to a duration, **end of track** or **end of chapter**); **bookmarks with optional notes** (add, edit, jump, delete, `.md` export); resume with rewind; **Recent Audiobooks**; keeps playing while you read. |
| **Gestures** | Registers actions in KOReader's **Dispatcher**: Browse, Open Library Books Folder, Open Library Audiobooks Folder, Purge RAM Buffer, Audiobook Play/Pause, Skip Back, Skip Forward, Now Playing, Sleep Screen. |

---

## Step-by-Step Guide

### Step 1: Install the Plugin

1. Download [`gdrivestream.koplugin.zip`](https://github.com/vyasvihaanv-cyber/gdrivestream.koplugin/raw/main/dist/gdrivestream.koplugin.zip) (or the full [`GDriveStream-release.zip`](https://github.com/vyasvihaanv-cyber/gdrivestream.koplugin/raw/main/dist/GDriveStream-release.zip) if you also want the `tools/gdrive_auth.py` OAuth helper script).
   *(Alternatively, on KOReader AppStore / Storefront, install from `https://github.com/vyasvihaanv-cyber/gdrivestream.koplugin`.)*
2. Unzip it so you have a single folder named **`gdrivestream.koplugin/`** containing `_meta.lua`, `main.lua`, and `gds_*.lua`.
3. Copy **`gdrivestream.koplugin/`** into KOReader's `plugins/` folder:
   - **Kindle:** `/mnt/us/koreader/plugins/gdrivestream.koplugin/`
   - **Kobo:** `/mnt/onboard/.adds/koreader/plugins/gdrivestream.koplugin/`
   - **PocketBook:** `/mnt/ext1/applications/koreader/plugins/gdrivestream.koplugin/`
   - **Linux / Desktop:** `~/.config/koreader/plugins/gdrivestream.koplugin/`
4. Restart KOReader. You will see **Tools → Google Drive Stream**.

---

### Step 2: Connect Your Google Drive

Choose **Method A** (private Drive — recommended) or **Method B** (quick API key for a link-shared folder).

#### Method A: Private Google Drive or Private Folder (OAuth 2.0)

Google's TV/Device OAuth flow does not permit reading existing Drive files, so you authorize once on your computer (Python 3 standard library only — no `pip install` needed) and send the refresh token to your Kindle.

1. **Create OAuth credentials in Google Cloud Console (one-time, free):**
   1. Open [Google Cloud Console](https://console.cloud.google.com/) and create (or select) a project.
   2. Go to **APIs & Services → Library**, search for **Google Drive API**, and click **Enable**.
   3. Go to **APIs & Services → OAuth consent screen**:
      - Select **External** → fill app name & support email.
      - Under **Test users**, add your own Google account email (required while the app is in Testing mode).
   4. Go to **APIs & Services → Credentials → Create Credentials → OAuth client ID**:
      - **For Android App Native Account Picker (`Log in with Google` popup):**
        1. Create an **Android** OAuth client with Package Name `com.gdrivestream.audio` and the APK SHA-1 shown inside the app's **OAuth Setup** box (`F7:BA:BD:A6:8C:95:6E:D1:F1:0A:6B:67:D4:98:30:D9:77:92:83:90` for [`dist/GDriveStream-Audio.apk`](https://github.com/vyasvihaanv-cyber/gdrivestream.koplugin/raw/main/dist/GDriveStream-Audio.apk)).
        2. Create a **Web application** OAuth client in the same project (so the app can exchange Play Services auth codes for an offline `refresh_token` for your Kindle) and load/paste its `client_id` & `client_secret` once under **OAuth Setup** — *or follow [`docs/PUBLISHER_SETUP.md`](docs/PUBLISHER_SETUP.md) to deploy the stateless Cloudflare Worker broker + verified public build so end users never touch Google Cloud Console!*
      - **For Classic Browser / Desktop / Python (`gdrive_auth.py`):** choose **Desktop app**, click **Create**, and download `client_secret_*.json`.
2. **Sign in & Link to Your Kindle (3 Options):**
   - **Option 1 — Android App Phone-First Link (Fastest, Same Wi-Fi):**
     1. Open **GDriveStream Audio** ([`dist/GDriveStream-Audio.apk`](https://github.com/vyasvihaanv-cyber/gdrivestream.koplugin/raw/main/dist/GDriveStream-Audio.apk)) on your phone and tap **Log in with Google** (opens Android's native account-chooser popup for device accounts once Web+Android OAuth is configured, or use **Browser OAuth** / **API Key**).
     2. On your Kindle, open **Tools → Google Drive Stream → Link via Phone App or Browser (Wi-Fi + QR)** and tap **Show Setup QR (Phone App or Camera)**.
     3. In the phone app under **Step 2 · Link Your Kindle (QR)**, tap **Scan Kindle QR to Give Drive Access** — your Kindle immediately receives Google Drive access and opens your Drive.
   - **Option 2 — Classic Phone / PC Browser Portal (No App or Python required):**
     1. In KOReader, open **Tools → Google Drive Stream → Link via Phone App or Browser (Wi-Fi + QR)** and open `http://<kindle-ip>:8765/?pin=...` (or scan the QR code with your camera) in any browser.
     2. Under **Load JSON File**, pick your downloaded `client_secret_*.json` (or paste its contents).
     3. Click **1. Open Google Sign-In** and approve access. Google will redirect to a `http://127.0.0.1:1/callback?code=...` error page (*expected!*).
     4. Copy the **full URL** from that error tab's address bar, paste it into **2. Redirected URL**, and click **Complete Sign-In & Save to Kindle**. Your Kindle exchanges the code directly and opens your Drive.
   - **Option 3 — Computer Python helper (`tools/gdrive_auth.py`):**
     ```bash
     python3 tools/gdrive_auth.py \
       --client-secret-file client_secret.json \
       --push "http://192.168.1.42:8765/?pin=123456"
     ```
     - Add `--folder "https://drive.google.com/drive/folders/YOUR_FOLDER_ID"` to link a single folder only, or `--sync-progress` to enable hidden `appDataFolder` sync.
     - If your terminal/OS cannot auto-open a browser (or you run `--no-browser`), copy the printed URL into any browser and paste the redirected `http://127.0.0.1:.../callback?code=...` URL back into the terminal.
     - Without `--push`, it saves `gdrivestream_auth.json`: load that file in the Wi-Fi Setup page, or copy it to `koreader/settings/gdrivestream_auth.json` and tap **Setup & Settings… → Import gdrivestream_auth.json from Device**. *(Note: Google's raw `client_secret_*.json` alone does not contain a sign-in token — you must authorize first.)*

#### Method B: Link-Shared Public Folder Only (API Key — No OAuth)

1. In Google Drive on your phone or PC, right-click the folder you want → **Share** → **General access: Anyone with the link (Viewer)**, and copy the folder link.
2. In [Google Cloud Console](https://console.cloud.google.com/), enable **Google Drive API** on a project and create an **API Key** under **Credentials → Create Credentials → API key** (copy `AIza...`).
3. Use **Shared Folder (API Key)** inside the Android app (Step 1 → Step 2 Scan Kindle QR), OR open **Tools → Google Drive Stream → Link via Phone App or Browser (Wi-Fi + QR)** on your Kindle, switch **Connection Mode** to **Link-Shared Folder (API Key)**, paste the folder URL + API key, and click **Save to Kindle** (or enter them directly on-device via **Setup & Settings… → Shared Folder Mode (API Key)**).

---

### Step 3: Browse & Stream Ebooks (Zero Flash Storage)

1. Open **Tools → Google Drive Stream → Browse Google Drive (Stream)** (or tap your selected **Books** / **Audiobooks** folders right in KOReader's Library tab!).
2. **Pin Books & Audiobooks in KOReader's Library Tab:**
   - Open **Tools → Google Drive Stream → Library Tab Folders (Books & Audio)…** (or long-press any folder in the Drive browser and choose **Set as Library Books Folder** / **Set as Library Audiobooks Folder**).
   - Pick any folder from your Google Drive (or paste its URL/ID). Both folders immediately appear inside KOReader's Home / Library folder alongside your Kindle library folder.
   - Long-press either folder inside KOReader's Library tab anytime to change the linked Google Drive folder, jump to Now Playing, or hide it.
3. **Navigate:** Tap folders to open them, tap `.. (Parent Folder)` to go up, or tap the top-left hamburger icon (`≡`) for the **Actions Menu** (*Recently Streamed Books*, *Search Google Drive*, *Library Tab Folders…*, *Go to Linked Root Folder*, *Refresh*, *Purge RAM Buffer Now*, *Settings & Connection…*).
4. **Pin a root folder:** Long-press any folder and choose **Pin as Linked Root Folder** to make it your Drive browser home folder (you can also paste a new folder link anytime under **Setup & Settings… → Link Specific Folder URL / ID**).
5. **Open a book:** Tap any supported ebook (or Google Doc — exported as EPUB automatically).
   - The plugin verifies `/tmp` is `tmpfs` and checks free space against your **Max RAM Stream Cap** (default `24 MB`).
   - It streams the book straight into `/tmp/gdrivestream_ram/<id>/`, restores any saved progress/bookmarks, and opens KOReader's reader.
   - Long-press a book for **Download Book to Device** (optional offline save to your configured download/Library folder; **audiobooks remain streaming-only**), **Book Details**, or **Clear Saved Reading Progress**.
6. **Close a book:** When you close a RAM-streamed book, KOReader's Read History entry and the `/tmp` file are automatically wiped while your reading position & bookmarks remain saved by Drive File ID. (Books explicitly downloaded via **Download Book to Device** remain stored in your download folder for offline reading.)
7. **Resume later:** Tap **Tools → Google Drive Stream → Recently Streamed Books** for a 1-tap list of your last 25 streamed books.

---

### Step 4: Stream Audiobooks (KinAMP Recommended on Kindle)

#### Prerequisites

KOReader has no audio decoder or speaker driver, and Kindles have no internal speaker, so audiobook streaming requires:

1. A **jailbroken Kindle** with Wi-Fi enabled while listening.
2. **Bluetooth headphones or speaker** paired and connected (Kindle audio is Bluetooth-only).
3. **[KinAMP](https://github.com/kbarni/KinAMP)** installed (recommended — unzip `kinamp.zip` to your Kindle's USB root so `/mnt/us/KinAMP/` or `koreader/kinamp/` contains `KinAMP-minimal` and `startkinamp_koreader.sh`; note that `koreader/plugins/kinamp.koplugin` alone only contains the KOReader UI without the audio binary), **or** a stdin-capable command-line player (`mpg123`, `mplayer`, `sox`/`play`, or `ffplay` in `PATH`, `/mnt/us/bin`, `/opt/bin`, or `/mnt/us/koreader/bin`).
   - *Note about [LARKPlayer](https://github.com/kbarni/LARKPlayer):* LARK is a standalone GTK2 app with no background daemon, command FIFO, or HTTP stream support, so KOReader cannot drive LARK directly without saving audio files to flash. If you have both KinAMP and LARK installed, this plugin uses **KinAMP** inside KOReader.

#### Verify Detection First

1. Open **Tools → Google Drive Stream → Audiobook Settings… → Check player & RAM**.
2. Confirm **`RAM dir: /tmp/gdrivestream_ram (tmpfs, RAM-backed)`** and **`KinAMP: /mnt/us/KinAMP/startkinamp_koreader.sh`** (or `running`, or a CLI player).
3. *(Tip for 20-minute Bluetooth drops on Kindle)*: If your headphones disconnect after 20 minutes idle, connect them once per session via KinAMP's Bluetooth menu (`kinamp.koplugin`) so `ensureBTconnection` is armed. Also set KOReader's auto-suspend timeout higher (or disable it while listening) because putting the Kindle to sleep disconnects Wi-Fi and pauses/stops streaming.

#### Start Listening

1. Connect your Bluetooth headphones, then open **Tools → Google Drive Stream → Browse Google Drive (Stream)** and navigate to an audiobook file or folder (audio rows show `🎧`).
2. Start playback using any of these:
   - **Tap **🎧 Play folder as audiobook**** at the top of any folder containing audio files (plays all tracks in natural order as one playlist).
   - **Tap any audio file** inside a folder (loads that folder's playlist starting from that track).
   - **Long-press any folder** → **🎧 Play folder as audiobook** (plays without opening the folder first).
   - **Long-press a track** → **🎧 Play this track only (stream)** or **Play folder from here**.
   - Tap an audio file from **Search Google Drive** to stream that single track.
3. If you've listened before, you'll be prompted to **Resume** (with a configurable 10 s rewind) or **Start from the beginning**.
4. You can tap **Close** on the **Now Playing** dialog and read ebooks or browse KOReader normally while the audiobook continues playing in the background. Re-open **Now Playing** anytime from **Tools → Google Drive Stream → Audiobook: Now Playing**, the browser's `≡` menu, or a gesture.

#### Now Playing Controls & Audiobook Settings

- **Now Playing buttons:** `⏮` (previous track), `⏪ 30s`, `⏸ Pause` / `▶ Play`, `30s ⏩`, `⏭` (next track), **Vol %** (with KinAMP) or **Speed ×** (with `mplayer`/`sox`/`ffplay`), **Sleep timer** (15–90 min), **Tracks…**, **Refresh**, **Stop & forget RAM** (saves position and stops player), **Close** (keeps playing in background), and **Sleep screen** (turns off the frontlight and temporarily pauses Kindle's magnetic sleep cover sensor so you can close the cover while listening; displays `"Playing audio"` over KOReader's default wallpaper — your configured screensaver image, or the bundled KOReader image — with all unlock/feature behaviour unchanged, and unlocks when you press **Power** or tap the **4 corner buttons in order `1 → 2 → 3 → 4`** clockwise from Top-Left, restoring the frontlight and magnetic cover).
- **Audiobook Settings…:** Check player & RAM, override player command (leave empty for auto-detect, enter `kinamp` to force KinAMP, or enter a custom stdin command with `{ext}`, `{speed}`, `{ss}`), RAM read-ahead (`512–8192 KB`), Skip step (`10–60 s`), Resume rewind (`0–30 s`), Fallback bitrate (`32–192 kbps`).

#### Format Behavior

| Format | With KinAMP (Auto-Detected) | With CLI Players (`mpg123`/`mplayer`/`sox`/`ffplay`) |
|---|---|---|
| **MP3, AAC (ADTS), OGG** | Streams unlimited size over `127.0.0.1` HTTP (zero temp files). Seek/resume uses Range byte offset + KinAMP clock. | Streams via `/tmp` RAM FIFO (zero temp files). Seek/resume uses Range byte offset. |
| **FLAC, WAV** | Streams unlimited size over `127.0.0.1` HTTP (no mid-file HTTP seek; plays from start). | Streams via `/tmp` RAM FIFO (`mplayer`/`sox` can skip to timestamp). |
| **M4B / M4A** | KinAMP's MP4 decoder requires a seekable path, so tracks ≤ **Max RAM Stream Cap** stream into `/tmp` RAM `tmpfs` (exact `seek` & duration, auto-purged on stop); larger `.m4b` files are refused cleanly before downloading. | Streams via FIFO (`mplayer`/`sox` can skip to timestamp if fast-start; otherwise starts at 0:00). |
| **Opus** | KinAMP does not decode Opus — automatically falls back to `mplayer`/`ffplay` if installed. | Supported by `mplayer` / `ffplay`. |

---

### Listening on Your Phone & Two-Way Kindle Sync

1. Open **Tools → Google Drive Stream → Phone Player & Sync (Wi-Fi + QR)…** on your Kindle.
2. **Option A — Native Android App ([`android/`](android/)):**
   - Install [`GDriveStream-Audio.apk`](https://github.com/vyasvihaanv-cyber/gdrivestream.koplugin/releases/latest/download/GDriveStream-Audio.apk) from [GitHub Releases](https://github.com/vyasvihaanv-cyber/gdrivestream.koplugin/releases/latest) (or build from source in `android/`).
   - Tap **Scan Kindle QR Code** in **Sync / Pair** to scan either the Same-Wi-Fi QR or the Anywhere QR from your Kindle (or import `gdrivestream_auth.json` / `client_secret_*.json` directly).
   - Uses Android **Media3 ExoPlayer (`MediaSessionService`)** for genuine background playback, lock-screen & Bluetooth headset media controls, continuous speed slider (`0.50×–2.00×`), sleep timer, smart rewind, bookmarks (+ `.md` export), and automatic 2-way sync over Kindle Wi-Fi LAN or Google Drive `appDataFolder`. Folder listings are cached in memory (5-minute freshness, stale-while-revalidate) with a bounded prefetch of the next folders, and **Continue Listening** shows percent, time left in track, and when you last played each book.
3. **Option B — Any Phone Browser / PWA (iOS & Android):**
   - **At home on the same Wi-Fi:** Scan **Show QR: Listen on Same Wi-Fi** (or open `http://<kindle-ip>:8776/?pin=...`) on iPhone/Android to browse Drive folders, stream audio (`HTTP 206 Range`, zero Kindle flash writes), take over what's playing on Kindle, and 2-way sync listening positions, bookmarks, playback speed, and `Done +` finished badges.
   - **Away from home (anywhere via Google Drive):** Enable **GitHub Pages** (`Settings → Pages → Deploy from a branch: main /docs`) on your fork/repo, then scan **Show QR: Pair Phone for Anywhere (PWA)** (`https://<user>.github.io/<repo>/#pair=...`). The pairing payload lives only in the URL `#` fragment (never sent to GitHub), stores in your phone browser's `localStorage`, streams directly from Google Drive API via [`docs/sw.js`](docs/sw.js), supports lock-screen MediaSession controls, and syncs positions, bookmarks, and finished state through Google Drive's hidden `appDataFolder` (`gdrivestream_audio_index.json` + per-audiobook snapshots).

### Reading Books in the Browser (Phone, Tablet & Desktop)

The same PWA is a full ebook reader — no native app required. Open the hosted
site (Cloudflare Pages, GitHub Pages, or the Kindle LAN URL), pair as above,
then tap **Read → Browse Books** (or the **Books** filter in **Library**).

- **Formats:** EPUB, PDF, MOBI/AZW3, FB2, CBZ, TXT, Markdown and HTML. CBR
  (RAR) is detected but must be converted to CBZ because browsers cannot unpack
  RAR. Book files are downloaded into memory only; nothing is persisted except
  a tiny position snapshot.
- **Reading & Notes UI:** shelf filters (**All**, **Reading**, **Queue**, **Completed**, **Notes**), table of contents, paginated or scrolled flow, dark/light/sepia themes, text size, line spacing, justification, keyboard navigation (`←`/`→`, `PageUp`/`PageDown`, `t` for contents, `Esc` to close), a **Highlights & Notes** viewer with `.md` export, **7-Day Listening Stats**, and **Save Offline** audiobook caching via the Service Worker (`CACHE_OFFLINE` with HTTP `206` range slicing).
- **Local & Apple Files / iCloud Picker:** Apple iCloud Drive has no third-party REST API; use **Open Local / iCloud** in the PWA (or Android library picker / rclone WebDAV preset) to play local or Files-synced books directly.
- **Sync:** position, reading queue, and listening stats sync across Kindle LAN, Google Drive `appDataFolder`, Dropbox, OneDrive, and WebDAV (`Nextcloud`, `Synology`, `Koofr`, `pCloud`, or custom `rclone` presets). When a web snapshot is newer, KOReader jumps to that percentage on open; when you read on the Kindle, its crengine position wins and the browser resumes there.
- **Hosting:** deploy `docs/` to **Cloudflare Pages** (recommended) with the
  existing `tools/cloudflare-oauth-worker` token broker, or use GitHub Pages.
  All reader assets are vendored under `docs/vendor/foliate/`, so the page works
  offline after the first load.

---

### Step 5: Bind Touch Gestures (Optional)

In KOReader, go to **⚙ Settings → Taps and gestures → Gesture manager** (or QuickMenu) and bind any of these actions:

- `Google Drive Stream: Browse`
- `Google Drive Stream: Purge RAM Buffer`
- `Google Drive Stream: Audiobook Play/Pause`
- `Google Drive Stream: Audiobook Skip Back`
- `Google Drive Stream: Audiobook Skip Forward`
- `Google Drive Stream: Audiobook Now Playing`
- `Google Drive Stream: Cycle Sleep Timer`
- `Google Drive Stream: Reading Queue`

---

## Settings Reference & Troubleshooting

### RAM & Streaming Preferences (**Tools → Google Drive Stream → Setup & Settings… → RAM & Streaming Preferences…**)

| Setting | Default | Meaning |
|---|---|---|
| **Strict RAM-Only (`/tmp` `tmpfs`)** | `ON` | Refuses to stream books or M4B files unless `/tmp` or `/dev/shm` is verified `tmpfs`/`ramfs` in `/proc/mounts`. Keep `ON` to guarantee zero flash writes. |
| **Max RAM Stream Cap** | `24 MB` | Maximum size for a single streamed ebook (or RAM-buffered `.m4b` track). Safe values: `16–24 MB` on 256–512 MB Kindles, `32–64 MB` on newer Kindles. |
| **Remember Progress & Bookmarks** | `ON` | Stores compact reading state keyed by Drive File ID in `koreader/settings/gdrivestream_progress/`. Turn `OFF` for stateless reading. |
| **Sync Progress to Drive AppData** | `OFF` | Syncs ebook reading progress to Drive's hidden `appDataFolder` (requires OAuth authorized with `--sync-progress`). |
| **Reopen Drive Browser on Close** | `ON` | Reopens the Drive browser right after closing a streamed book. |
| **Sort By / Show All Files** | `Name` / `OFF` | Sort folders/files by Name or Modified Time; toggle showing unsupported file types. |
| **Purge RAM on Device Sleep** | `OFF` | Automatically purges `/tmp/gdrivestream_ram/` whenever the Kindle goes to sleep. |

### Common Issues

- **"File exceeds safe RAM stream limit (24 MB)":** Large PDFs/EPUBs/M4Bs won't fit safely in Kindle `/tmp` RAM. Either raise **Max RAM Stream Cap** slightly if your `/tmp` has free space, or for audiobooks convert M4B → MP3/OGG/AAC (which streams at unlimited size over HTTP with KinAMP).
- **"Access blocked / Error 403: access_denied" during OAuth:** Add your Google account email under **OAuth consent screen → Test users** in Google Cloud Console.
- **No sound or KinAMP starts silently:** Make sure Bluetooth headphones are connected *before* hitting play, and confirm `KinAMP` is detected under **Audiobook Settings → Check player & RAM**, or run **Tools → Google Drive Stream → Run Self-Diagnostics (Tier 1)…**.
- **Audio stops when screen sleeps:** Kindles drop Wi-Fi on sleep, so `onSuspend` stops playback and saves your position cleanly. Increase KOReader's auto-suspend timeout while listening.

---

## Supported Formats

- **Ebooks & Documents (RAM `tmpfs`):** `EPUB`, `PDF`, `CBZ`, `CBR`, `FB2` / `FB2.ZIP`, `MOBI`, `AZW`, `AZW3`, `PRC`, `DJVU`, `TXT`, `RTF`, `DOC`, `DOCX`, `HTML`, `HTM`, `MD`, `XPS`, `CHM`, `PDB`, `ZIP`, plus **Google Docs** (exported to EPUB on the fly).
- **Audiobooks (Streamed):** `MP3`, `M4B`, `M4A`, `AAC`, `OGG`, `OGA`, `OPUS`, `FLAC`, `WAV`.

---

## Development & Testing

```bash
python3 tests/run_tests.py       # compiles all Lua modules, runs LuaJIT tests 1-43 + Python tests + ZIP check
python3 scripts/package_plugin.py
```

No device lab? [`TESTING.md`](TESTING.md) covers the three-tier strategy:
on-device self-diagnostics + physical checks, the emulator matrix in CI, and
community beta reports (via the beta issue template).

UI conventions, design tokens, and the per-surface checklist live in
[`DESIGN.md`](DESIGN.md). Shared e-ink tokens live in `gds_theme.lua` and icons
come from [google/material-design-icons](https://github.com/google/material-design-icons)
rendered through `gds_icons.lua` with text fallbacks.

## License

MIT — see [LICENSE](LICENSE).
