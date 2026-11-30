# Sideline

(Formerly ClipTagger.)

You film with the normal Pixel Camera. Each time you stop recording, a small panel pops up over the camera:

- **Tag buttons** you set up ahead of time (kids' names, sports, Goal, Save…). The last clip's tags come pre-selected.
- **Extra words** (optional), for a one-off like an opponent's name.
- **Save** renames the clip, e.g. `2026-11-29 091402 Emma Soccer Goal.mp4`
- **Skip** leaves it as is.
- **Discard** sends it to the Trash (emptied automatically after 30 days), or deletes it right away if you turn that on.

If you record again while the panel is still open, the new clip waits its turn.

To find clips later in Google Photos, search with quotes, e.g. `"Emma"` or `"Soccer"`.

---

## Install it on your phone (one-time, about 20 minutes)

### 1. Install Android Studio
Download it free from developer.android.com/studio and install with the default options.

### 2. Open the project
Unzip `ClipTagger.zip`. In Android Studio choose **File › Open** and pick the `ClipTagger` folder.
The first sync downloads the build tools and takes a few minutes. If Studio offers to upgrade the Android Gradle Plugin, you can accept or decline.

### 3. Turn on Developer options on the Pixel
- **Settings › About phone**, tap **Build number** 7 times.
- **Settings › System › Developer options**, turn on **USB debugging** (or **Wireless debugging**).

### 4. Run it
Plug the phone in by USB and tap **Allow** on the phone's debugging prompt.
In Android Studio, pick your Pixel in the device menu at the top and press the green ▶ **Run** button. The app installs and opens.

### 5. Set it up in the app
Grant the permissions in the list:

| Permission | Why |
|---|---|
| **Videos** (required) | To see new clips. Choose **Allow all**, not "limited". |
| **Display over other apps** (required) | To show the panel over the camera. |
| Notifications | Shows a "ClipTagger is on" notification with a Turn off button. |
| Media management | Rename and discard without a confirm dialog each time. |
| All files access (optional) | Lets it rename without briefly interrupting the camera (see below). |

The special-access pages may say "Restricted setting" for sideloaded apps. If so, open **Settings › Apps › ClipTagger**, tap ⋮ in the top corner, choose **Allow restricted settings**, then try again.

Then add your tags and flip **Ask me to tag new videos** on.

---

## Things to test on your first day

1. **Camera interruption.** Without *All files access*, each Save or Discard briefly opens an invisible helper screen, and the camera may pause for a moment. If that bothers you, grant All files access and the helper isn't needed.
2. **Google Photos backup race.** If Photos backs a clip up *before* you tap Save, Photos may keep the old `PXL_…` name. Record a test clip, tag it right away, wait a few minutes, then search for the tag in Photos. If it doesn't show up, tell me and we'll add a "hold until tagged" step.
3. **Discard and Photos.** If a clip was already backed up, discarding it on the phone may not remove the cloud copy. Discarding quickly avoids this.

## Notes

- It only reacts to videos saved in `DCIM` (where Pixel Camera saves). Photos are ignored.
- The watcher stops if you restart the phone. Open ClipTagger once and it turns itself back on.
- Battery use is very low. It waits for Android to say "a new video exists" and doesn't poll.
- Requires Android 12 or newer.

## Files

- `ClipWatcherService.kt`: watches for new finished videos
- `TagPanel.kt`: the pop-up panel
- `MediaOps.kt` / `MediaActionActivity.kt`: renaming and discarding
- `ClipNamer.kt`: how filenames are built
- `MainActivity.kt`: setup screen
- `Prefs.kt`: saved tags and settings
