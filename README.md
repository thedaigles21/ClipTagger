# Sideline

Film with the normal Pixel Camera. The moment you stop recording, a small pop-up asks
**Keep this clip?** with **Delete** and **Keep**. If you don't tap anything it keeps the
clip and hides itself after a few seconds (adjustable, or off).

Deleted clips go to the Trash (cleared after 30 days) unless "Skip the Trash" is on.

## Install / update
- First install: download `Sideline.apk` from the latest release on GitHub and open it.
- After that: open Sideline and tap **Check for update**.

## Permissions
- **Videos** and **Display over other apps** (required)
- **All files access**: makes the pop-up instant
- **Media management**: delete without a confirmation each time
- **Notifications**: shows when Sideline is on

## Files
- `ClipWatcherService.kt`: spots each finished video
- `ClipPrompt.kt`: the Keep / Delete pop-up
- `MediaOps.kt` / `MediaActionActivity.kt`: deleting
- `MainActivity.kt`: setup screen
- `Updater.kt`: in-app updates from GitHub releases
