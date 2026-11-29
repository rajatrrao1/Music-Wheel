# Music Wheel

The music player from the Two Tone launcher, as an app of its own, so it works with any launcher.
Personal, non-commercial. Same look (black on white, UNSCII 16 / UNSCII 8) and the same player:
click wheel with sound and optional vibration, songs / artists / albums / playlists, find,
album pages with dithered covers, scrubbing, shuffle, repeat, sleep timer, music-folder setting,
Bluetooth / headset / notification controls, and it picks up where you left off.

It installs as its own app (`com.hmj.musicwheel`), so it sits beside the launcher and never replaces it.
Playlists and "where you left off" start fresh, because they are stored per app.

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
