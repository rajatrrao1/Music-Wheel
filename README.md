# Music Wheel

The music player from the Two Tone launcher, as an app of its own, so it works with any launcher.
Personal, non-commercial. Same look (black on white, UNSCII 16 / UNSCII 8) and the same player:
click wheel with sound and optional vibration, songs / artists / albums / playlists, find,
album pages with dithered covers, scrubbing, shuffle, repeat, sleep timer, music-folder setting,
Bluetooth / headset / notification controls, and it picks up where you left off.

It installs as its own app (`com.hmj.musicwheel`), so it sits beside the launcher and never replaces it.
Playlists are shared with the Two Tone launcher (1.8 or later): make or change a playlist in either and it appears in the other. "Where you left off" stays per app.

## Getting the APK (same way as the launcher)

1. Make a new GitHub repository (for example `MusicWheel`) and upload everything in this folder,
   keeping the folder layout (including the hidden `.github` folder).
2. Open the repository's **Actions** tab. The build starts by itself on every push to `main`
   (or press "Run workflow"). It takes a few minutes.
3. When it is green, open **Releases** and download `musicwheel.apk`
   (or add the repository to Obtainium to get updates).
4. Install it, open it, and allow access to audio files when asked.

To make it your player: in your launcher, set the music shortcut or home-screen row to
"Music Wheel".

## What's different from the launcher's music section

- Opens as a normal app; "back" at the top level closes it.
- Settings has only the music settings (click sound, vibration, folder, shuffle, repeat, sleep timer).
- No launcher features: home screen, status bar, other sections.
- Volume keys stay volume keys.

## Controls and settings

- **Scroll with** (music settings): *touchwheel* (default), *touch* (swipe up or down to turn a whole
  page, like a Kindle; the wheel only shows on the now-playing page) or *both*.
- **Artists** open to their albums. Hold an album or an artist for: play, shuffle, play next, add to
  queue, add all to a playlist, go to artist, delete.
- **Hold the wheel's middle** (or hold a row) on a song: add to queue, play next, add to playlist,
  go to artist, go to album, delete song. On now playing, holding the middle scrubs.
- **Queue:** the "queue" row on the first page; tap to jump, hold to remove or clear what's next.
- **Fast turning** skips by letter and shows the letter in a box. Turning pages quickly does the same.
- **Wheel sensitivity:** low, normal, high, very high.
- **Gapless playback** (on by default).
- **Clean refresh** against E-ink ghosting: after other apps, and every 10 or 5 page turns.
- Going back returns you to the row you left.
- Nothing animates: pages flip with no scrolling animation, no end-of-list glow, no window transitions.

## Playlist folders and icon

- In **playlists**, choose **+ new folder** to make a folder (for example "run"). Open it to make playlists inside it, rename it, or delete it (its playlists move back to the main list).
- Open any playlist and choose **move to folder** to put it in a folder or take it out. The add-to-playlist pages open folders too.
- The app icon is the click wheel (it also has a themed single-colour version on Android 13+).
