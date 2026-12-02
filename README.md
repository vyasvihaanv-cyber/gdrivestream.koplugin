# Google Drive Stream (`gdrivestream.koplugin`) for KOReader

Stream books directly from your **Google Drive** (entire Drive or a specific folder) on your **Kindle** (and Kobo / PocketBook / Linux KOReader) **without downloading anything to device storage**.

---

## How "Zero Storage Download" Works

KOReader's native reading engines (`crengine` for EPUB/MOBI/AZW3/FB2/TXT and `MuPDF` for PDF/CBZ) require a POSIX file path to render a book. To guarantee **zero book files ever touch your Kindle's flash storage (`/mnt/us`)**:

1. **Verified Kernel RAM (`tmpfs`) Only**: The plugin inspects `/proc/mounts` and streams books exclusively into a verified RAM-backed `tmpfs` mount (`/tmp/gdrivestream_ram/`). In **Strict RAM-Only Mode** (on by default), it refuses to write to flash storage.
2. **Pre-Flight RAM Safety Cap**: Before streaming, it checks free space on `/tmp` and enforces a configurable RAM cap (default `24 MB` with `4 MB` free headroom) plus a live byte-counting sink so large files never crash or OOM your Kindle.
3. **Single-Active-Book Budget & Instant Auto-Purge**:
   - Opening a new book immediately wipes any prior book from RAM.
   - Closing the book immediately wipes it from `/tmp` **and** scrubs the ephemeral `/tmp` path from KOReader's Read History.
   - Exiting KOReader (and optionally putting the Kindle to sleep) wipes the entire RAM buffer, and rebooting clears `tmpfs` automatically.
4. **Tiny Reading Progress (Optional)**: Book files are never stored on disk, while your reading position, bookmarks, and highlights (~1–4 KB) are preserved by Google Drive File ID (with optional sync to Drive's hidden `appDataFolder`, or disable **Remember Progress** for 100% stateless reading).

---

## Features

- **Link Entire Drive or Any Specific Folder**: Paste a Google Drive folder URL, raw Folder ID, or long-press any folder in the browser and tap **Pin as Linked Root Folder**.
- **Two Connection Modes**:
  - **Private Google Drive (OAuth 2.0)** with automatic access-token refresh (`drive.readonly` — strictly read-only!).
  - **Link-Shared Folder (API Key)** — zero OAuth login required for any folder shared as *"Anyone with the link → Viewer"*.
- **Built-in Wi-Fi Setup Portal + QR Code**: Tap **Connect via Phone / PC Browser (Wi-Fi + QR)** on your Kindle, scan the QR code on your phone or PC, and paste your folder link & credentials wirelessly—zero typing on e-ink.
- **Stream Google Docs as EPUBs**: Native Google Docs in your Drive are exported on the fly as EPUBs straight into RAM.
- **Supports Shortcuts, Shared Drives, Search, Pagination & Recently Streamed** (1-tap resume).
- **Gesture / Quick-Action Ready**: Registers `Google Drive Stream: Browse` and `Google Drive Stream: Purge RAM Buffer` in KOReader's `Dispatcher` (works with Gesture Manager and UI plugins like Paperos/AeraOS).

- **🎧 Audiobook Streaming** (v1.1–v1.2): play MP3 / OGG / FLAC / WAV / AAC / M4B straight from Drive with **no audio file ever stored on device flash** — native **[KinAMP](https://github.com/kbarni/KinAMP)** loopback streaming (or CLI stdin players) — see [Audiobooks](#audiobooks-streaming-v11v12).

---

## Installation on Kindle (KOReader)

### Option A: Direct ZIP Install (Recommended)
1. Download [`gdrivestream.koplugin.zip`](https://github.com/vyasvihaanv-cyber/gdrivestream.koplugin/raw/main/dist/gdrivestream.koplugin.zip) from this repo (or from the [Releases](https://github.com/vyasvihaanv-cyber/gdrivestream.koplugin/releases) page).
2. Extract it so you have the folder **`gdrivestream.koplugin/`** containing `_meta.lua`, `main.lua`, and `gds_*.lua`.
3. Copy **`gdrivestream.koplugin`** into your KOReader plugins directory:
   - **Kindle:** `/mnt/us/koreader/plugins/gdrivestream.koplugin/`
   - **Kobo:** `/mnt/onboard/.adds/koreader/plugins/gdrivestream.koplugin/`
   - **PocketBook:** `/mnt/ext1/applications/koreader/plugins/gdrivestream.koplugin/`
4. Restart KOReader and open **Tools → Google Drive Stream**.

### Option B: KOReader AppStore / Storefront
Install from URL: `https://github.com/vyasvihaanv-cyber/gdrivestream.koplugin` and restart KOReader.

---

## Connecting Your Google Drive

### Method 1: Private Google Drive or Private Folder (OAuth 2.0)

Google's TV/Device OAuth flow does not allow reading existing Drive files, so you authorize once on a computer and send the refresh token to your Kindle:

1. In [Google Cloud Console](https://console.cloud.google.com/):
   - Create a project and enable **Google Drive API**.
   - Go to **APIs & Services → OAuth consent screen**, choose **External** (Testing mode), and add your Google account email under **Test users**.
   - Go to **Credentials → Create Credentials → OAuth client ID → Desktop app**, then download the `client_secret_*.json` file.
2. On your Kindle, open **Tools → Google Drive Stream → Connect via Phone / PC Browser (Wi-Fi + QR)** to get the one-time local URL (e.g. `http://192.168.1.42:8765/?pin=123456`).
3. On your computer (Python 3, zero `pip install` needed), run:
   ```bash
   python3 tools/gdrive_auth.py \
     --client-secret-file client_secret.json \
     --folder "https://drive.google.com/drive/folders/YOUR_FOLDER_ID" \
     --push "http://192.168.1.42:8765/?pin=123456"
   ```
   *(Omit `--folder` to link your entire My Drive; omit `--push` to save `gdrivestream_auth.json` and either paste it in the browser portal or copy it to `koreader/settings/gdrivestream_auth.json` and tap **Import gdrivestream_auth.json**.)*

### Method 2: Link-Shared Folder Only (No OAuth)

If you prefer not to run OAuth:
1. Share a Google Drive folder as **Anyone with the link → Viewer** and copy its URL.
2. Create a free API Key in Google Cloud Console (with **Google Drive API** enabled).
3. On your Kindle, tap **Tools → Google Drive Stream → Connect via Phone / PC Browser (Wi-Fi + QR)**, select **Link-Shared Folder (API Key)**, paste the folder URL + API key, and click **Save to Kindle**.

---

## Audiobooks (streaming, v1.1–v1.2)

Audio is **never saved to device storage**. The plugin pulls the file from Drive in small HTTP `Range` chunks (default 256 KB) into a bounded in-memory read-ahead buffer (default 2 MB) and streams it to the player with **zero flash writes**:

- **With [KinAMP](https://github.com/kbarni/KinAMP) (Recommended on Kindle — auto-detected)**:
  - Runs or attaches to `KinAMP-minimal --idle` (`startkinamp_koreader.sh`) via `/tmp/kinamp_cmd` and streams **MP3, OGG, FLAC, WAV, AAC** straight over a local `127.0.0.1` loopback HTTP socket — **zero temporary files**, even for huge multi-hour audiobooks, with volume control and KinAMP's GStreamer `mixersink` Bluetooth output + keepalive.
  - **M4B / M4A with KinAMP**: KinAMP's MP4 decoder requires a seekable path, so small `.m4b`/`.m4a` files that fit inside the verified `/tmp` RAM `tmpfs` cap (`max_ram_mb`) are streamed strictly into RAM and auto-purged on stop; larger `.m4b` files are refused before downloading (convert to MP3/OGG/AAC or split chapters to stream with zero RAM limit).
- **With CLI stdin players** (`mpg123`, `mplayer`, `sox`/`play`, `ffplay` or a custom command): streams through a named pipe (FIFO) in `/tmp` RAM `tmpfs` (kernel pipe memory only).
- **What about [LARKPlayer](https://github.com/kbarni/LARKPlayer)?** LARK is a standalone GTK2 app with no background daemon, command FIFO, or HTTP streaming support, so KOReader cannot drive LARK directly without writing files to disk. On a Kindle that has both installed, this plugin uses **KinAMP** inside KOReader.

- **Tap an audio file** in a folder to play that folder as a playlist from that track, or use **🎧 Play folder as audiobook** (top of any folder with audio, or long-press a folder). Single files from search results play on their own.
- **Now Playing** dialog: play/pause, ±30 s skip (configurable), previous/next track, track list, volume (KinAMP) or speed (CLI players), sleep timer, *Stop & forget RAM*. Playback keeps going while you browse or read.
- **Resume**: positions are saved every minute and on pause/stop/suspend/exit, then offered the next time you open the book (with a small auto-rewind).
- **Gestures**: `Audiobook Play/Pause`, `Skip Back`, `Skip Forward`, `Now Playing` are registered with KOReader's Dispatcher.

### What you need (important)

KOReader has **no audio decoder or sound output of its own**, and Kindles have no speaker, so this feature needs:

1. A **jailbroken Kindle** with KOReader (and Wi-Fi on while playing).
2. **Bluetooth headphones/speaker** paired and routed for audio. Kindle audio output is Bluetooth-only; pairing is done outside this plugin (stock Bluetooth settings or KinAMP's Bluetooth menu — if Bluetooth disconnects after 20 min idle, connect via KinAMP's Bluetooth dialog once per session so `ensureBTconnection` is armed).
3. **[KinAMP](https://github.com/kbarni/KinAMP)** installed in `/mnt/us/KinAMP` or `koreader/kinamp/` (auto-detected first), **or** a stdin-capable CLI player (`mpg123`, `mplayer`, `sox`/`play`, `ffplay`) on `PATH` / `/mnt/us/bin` / `/opt/bin` / `/mnt/us/koreader/bin`. Use **Audiobook Settings → Check player & RAM** to verify what was found, or type `kinamp` / a custom command (placeholders `{ext}`, `{speed}`, `{ss}`).

### Format & feature notes

| Format | Seek / resume | Notes |
|---|---|---|
| MP3, AAC (ADTS), OGG | exact-ish (byte offset from bitrate, or KinAMP clock) | recommended; VBR MP3 with a Xing header gives accurate times |
| FLAC, WAV | restarts from start over HTTP (exact via `mplayer`/`sox`) | streams unlimited size over HTTP in KinAMP |
| M4B / M4A | **KinAMP**: exact `seek` if size ≤ RAM `tmpfs` limit; **CLI**: `mplayer`/`sox` | KinAMP cannot HTTP-stream MP4 containers; oversized M4B files are blocked safely before download |
| Opus | skipped cleanly by KinAMP → falls back to `mplayer`/`ffplay` | |

- Playback speed needs `mplayer`, `sox`, or `ffplay` (`KinAMP` and `mpg123` do not change speed, and instead KinAMP exposes Volume control in Now Playing).
- Time display uses KinAMP's decoded clock when available, or `file size ÷ bitrate` (read from MP3/M4B/WAV header, else *Fallback bitrate*).
- The device sleeping drops Wi-Fi, so playback stops (position is saved) on suspend. Raise KOReader's auto-suspend timeout if you listen with the screen idle.
- Strict RAM-Only mode applies: with no verified `tmpfs`, audio refuses to start.
- **Not verified on real hardware yet**: KinAMP loopback streaming, M4B RAM mode, and the core engine are covered by automated tests (including a real FIFO + child-process test on Linux), but KinAMP/Bluetooth/KOReader UI behaviour on an actual Kindle has not been hardware-tested. Please report issues.

---

## Supported Formats

`EPUB`, `PDF`, `CBZ`, `CBR`, `FB2` / `FB2.ZIP`, `MOBI`, `AZW`, `AZW3`, `PRC`, `DJVU`, `TXT`, `RTF`, `DOC`, `DOCX`, `HTML`, `MD`, `XPS`, `CHM`, `PDB`, plus **Google Docs** (exported to EPUB on the fly). **Audio** (streamed, see above): `MP3`, `M4B`, `M4A`, `AAC`, `OGG`, `OGA`, `OPUS`, `FLAC`, `WAV`.

---

## Development & Testing

```bash
python3 tests/run_tests.py
python3 scripts/package_plugin.py
```

## License

MIT — see [LICENSE](LICENSE).
