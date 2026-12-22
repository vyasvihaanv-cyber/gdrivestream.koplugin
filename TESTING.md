# Testing GDriveStream without a device lab

You only need **one** Kindle and **one** Android phone to own the critical path.
Everything else is covered by virtual devices, simulated profiles, and
structured beta feedback.

## Coverage tiers

| Tier | What it proves | How |
|---|---|---|
| **1. Your hardware** | Real e-ink, real battery/sleep, real cloud accounts | Manual checklist below on your Kindle + phone |
| **2. Virtual devices** | Install, launch, navigation, layout at multiple sizes/API levels | `ci.yml` emulator matrix + Compose smoke tests |
| **3. Community betas** | Kobo, PocketBook, other Kindles, Android e-ink | Public pre-releases + issue template + on-device diagnostics |

A release is shippable when **Tier 1 passes on your hardware** and **Tier 2 is
green in CI**. Tier 3 findings are triaged into the next beta; they do not block
a release unless they are data-loss or crash bugs.

## Tier 2 — what CI covers

Workflow: `.github/workflows/ci.yml` (runs on every push to `main` and on PRs).

| Job | Covers |
|---|---|
| `lua-tests` | LuaJIT compile of every plugin file, the full mocked unit/integration suite (`tests/run_tests.lua`), OAuth helper, packaging |
| `android-unit` | Pure Kotlin/JVM logic: sync engine, sorting, pairing parser, listening stats, providers |
| `android-ui-smoke` | Instrumented Compose tests on **API 29 low-end phone**, **API 34 phone**, and **API 34 tablet** |

The emulator job runs `android/app/src/androidTest/.../MainActivitySmokeTest.kt`:
app launches, welcome screen renders, drawer opens, Settings is reachable, and
Back returns. Add a test to that file whenever you add a new top-level screen.

### Why these three emulator profiles

- **API 29 / Nexus 4** — smallest supported Android, low memory, older
  rendering. Catches accidental API 30+ assumptions.
- **API 34 / Pixel 2** — current Android on a small phone; catches edge-to-edge
  and notification-permission regressions.
- **API 34 / 10.1in tablet** — large-screen layout; approximates e-ink tablets
  where the app is also installed.

### Running Tier 2 locally

```bash
# Linux/macOS or WSL; needs an Android SDK + emulator installed
cd android
gradle testDebugUnitTest
gradle connectedDebugAndroidTest   # with an AVD running
```

The Lua suite needs LuaJIT:

```bash
sudo apt-get install -y luajit python3
python3 tests/run_tests.py
```

## Tier 1 — on-device checklist (run before every release)

Copy this into the release PR/issue and tick each line. Run it on the **Kindle**
and the **phone**; note the plugin/app version in the title.

### Kindle (KOReader plugin)

- [ ] Fresh install from the release ZIP; plugin appears in the menu.
- [ ] Sign in / folder browse works; covers and file list render.
- [ ] Open an EPUB: streams to RAM, no file written to user storage
      (`/tmp` only), back/forward and resume work.
- [ ] Open an audiobook: Now Playing shows icons (or readable text fallback),
      play/pause, ±skip, track next/prev, volume, speed.
- [ ] Sleep screen: shows the KOReader wallpaper + status box; four-corner
      unlock works; power button wakes; magnetic cover does not lock it out.
- [ ] Sleep timer ends playback as configured.
- [ ] Reboot the Kindle; no stale lock, no leftover files in the plugin folder.
- [ ] Low-battery / no-network: the UI reports an error instead of hanging.

### Android phone

- [ ] Fresh install; welcome screen renders and the drawer opens.
- [ ] Sign in via Google / QR pairing; library and Continue load.
- [ ] Play an audiobook: notification controls, lock-screen controls, seek,
      speed, sleep timer.
- [ ] Transient messages appear as Snackbars (success and error styles), and
      dismiss or auto-hide.
- [ ] Rotate the phone and resize/split-screen: no clipping, no lost playback.
- [ ] Kill the app mid-track, reopen: position is restored.
- [ ] Sign out: accounts cleared, history kept, no crash.

### On-device Self-Diagnostics (redacted Markdown report)

Before logging a Tier 1 or Tier 3 report, run the built-in software readiness
check (redacts all OAuth tokens, API keys, and passwords):

- **KOReader:** **Tools → Google Drive Stream → Run Self-Diagnostics (Tier 1)…**
  (writes `koreader/settings/gdrivestream_diagnostics.md`).
- **Android:** **Settings → On-Device Self-Diagnostics (Tier 1) → Run Self-Check**,
  then tap **Copy Report**.

### Every release

- [ ] `ci.yml` is green on `main` (LuaJIT tests 1–43 + Android unit & instrumentation matrix).
- [ ] Release notes list known issues and which Tier 2 profiles were exercised.

## Tier 3 — community beta program

Because you cannot buy one of every e-reader, let volunteers do it:

1. **Ship betas as GitHub pre-releases**, e.g. `v1.18.0-beta.1`. The Android
   workflow attaches the APK automatically; plugin ZIPs come from
   `scripts/package_plugin.py`.
2. **Ask for one report per device** using the *Beta test report* issue
   template (`.github/ISSUE_TEMPLATE/beta-test-report.yml`). It asks for the
   exact model, KOReader/Android version, storage type, and which checklist
   items failed.
3. **Collect diagnostics up front**:
   - KOReader: On-device **Run Self-Diagnostics (Tier 1)…**, `Settings → Help → About`,
     plus `koreader/crash.log` / `koreader/crash.log.old` if present.
   - Android: **Run Self-Check → Copy Report**, `Settings → About phone`, and
     `adb logcat -d > log.txt` filtered by `com.gdrivestream.audio`.
4. **Label issues** `beta`, `device:kobo`, `device:pocketbook`, etc. Fix the
   blocker, then ask the reporter to re-test the next beta.

Beta releases are allowed to have known issues; the stable release must not
have open `crash` or `data-loss` labels.

## Adding coverage without new hardware

- New top-level Android screen → extend `MainActivitySmokeTest`.
- New plugin feature → add a numbered test in `tests/run_tests.lua` (currently
  Tests 1–43); mock the KOReader widget it needs (see existing `ImageWidget` /
  `OverlapGroup` mocks).
- New device-specific behaviour → gate it behind a capability check and unit
  test the branch, don't rely on owning the device.
