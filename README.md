# Mixcarver for Android

Cuts mixes into tracks and splits songs into stems, on the phone itself. The Android sibling of [Mixcarver for Windows](https://github.com/FossaBu/Mixcarver).

> [!NOTE]
> **Early version.** It has only been tried on one phone, a Pixel 7 Pro, and there is no ready-made download yet. The plan is to offer it on F-Droid.
>
> **Unofficial.** Not made, approved or supported by YouTube, Google or any other site it can read. Only download music you have the right to keep. YouTube's terms, and those of many other sites, generally don't allow downloading, and how you use this app is your responsibility.

- **Links and searches**: YouTube, SoundCloud, Mixcloud, the Internet Archive and more. Paste a link, or share it to Mixcarver from another app.
- **Files**: music that is already on the phone, with cue sheets and tracklists next to it.
- **Cutting**: finds timestamps in chapters, descriptions, comments, tags, cue sheets and pasted text. Without any, listen to the mix and tap where each track starts. Fades in and out for each track.
- **Stems**: vocals, drums, bass, other, and guitar and piano. Demucs for quality or Spleeter for speed. The app checks the phone first and warns if it isn't powerful enough, but the choice is yours.
- Tags, covers (its own, Deezer's or your picture), MP3, M4A or FLAC.
- No ads, no tracking, no account.

Needs Android 11 or newer and a 64-bit ARM phone. Music is saved in Download/Mixcarver unless you choose another folder.

Bandcamp only answers web browsers at the moment, so its links may not work on a phone. Files bought there can be added like any other.

Only save music you have the right to.

## Building

Android Studio, or `gradlew assembleDebug`. The helper programs are downloaded and checked while building.

## Licence

Mixcarver's own code is under the [MIT licence](LICENSE). It runs yt-dlp, Python, FFmpeg (GPL 3) and QuickJS as separate programs, which keep their own licences: see [licences.txt](app/src/main/assets/licences.txt).
