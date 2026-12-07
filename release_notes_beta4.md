## GDriveStream v1.15.0-beta.4

### New Features & Improvements
- **Queue Reorder (Android):** Added `PlaylistOrder` utility with unit tests and `PlayerControllerViewModel.moveTrack()` supporting real-time Media3 item reordering and optimistic UI updates. Added 48 dp overflow menu button on every track row in the Tracks tab with an interactive dialog (`Play`, `Move Up`, `Move Down`, `Cancel`).
- **Queue Reorder (KOReader):** Added `Audio:moveTrack()` supporting playlist reordering while preserving current track index and progress, plus menu hold (`onMenuHold`) with `ButtonDialog` options (`Play`, `Move up`, `Move down`).
- **Lua Testing:** Added TEST 38 covering `moveTrack` behavior.
- **Version Bump:** Updated plugin metadata to `1.15.0-beta.4` and Android app to version 12 (`1.15.0-beta.4`).
