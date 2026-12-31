# Mixcarver for Android

Cuts mixes into tracks and splits songs into stems, on the phone itself or with the help of your computer. The Android sibling of [Mixcarver for Windows](https://github.com/FossaBu/Mixcarver).

> [!NOTE]
> **Early version.** It has only been tried on one phone, a Pixel 7 Pro, and there is no ready-made download yet. The plan is to offer it on F-Droid.
>
> **Unofficial.** Not made, approved or supported by YouTube, Google or any other site it can read. Only download music you have the right to keep. YouTube's terms, and those of many other sites, generally don't allow downloading, and how you use this app is your responsibility.

<p>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="24%" alt="A mix and a song on the list, ready to save">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="24%" alt="Listening to a mix and marking the cuts">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" width="24%" alt="A song with its tags, cutting and stem options">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" width="24%" alt="Choosing the stem engine and the parts to keep">
</p>

- **Links and searches**: YouTube, SoundCloud, Mixcloud, the Internet Archive and more. Paste a link, share it to Mixcarver from another app, or type words to search.
- **Search**: songs and mixes on YouTube, SoundCloud, Mixcloud and HearThis.at, or playlists on YouTube and recordings in the Internet Archive. Switch each site on or off, and tap **Show more** under the results for the next ones. Your words only go to the sites that are on.
- **Hear how a song starts**: tap the play sign next to a song for its first 30 seconds. Only that part is downloaded, in low quality, usually less than 1 MB.
- **Find in this list**: type to see only the songs with your words in them, including tracks inside mixes.
- **Queue**: tap **Add to queue** to keep ticked songs with everything you chose, and save and split them later all at once. Start it yourself, or let it start when your computer is connected. With the app closed, it looks for the computer every 15 minutes or so. The queue survives closing the app and goes on where it was. After restarting the phone, open the app once.
- **Files**: music that is already on the phone, with cue sheets and tracklists next to it.
- **Cutting**: finds timestamps in chapters, descriptions, comments, tags, cue sheets and pasted text. Mixcloud's own track times are offered for you to check first. Without any, listen to the mix and tap where each track starts; if the page lists the songs, your cuts are named after them. A tag shows which mixes have track times or a tracklist. Comments that people left at a moment of the song show as dots on the lower picture; tap one to read it. Fades in and out for each track.
- **Stems**: vocals, drums, bass, other, and guitar and piano. [Your computer can do the work](#stems-on-your-computer), which is much faster. On the phone itself, choose Demucs for quality or Spleeter for speed. The app checks the phone first and warns if it isn't powerful enough, but the choice is yours.
- Tags, covers (its own, Deezer's or your picture), MP3, M4A or FLAC.
- No ads, no tracking, no account.

Needs Android 11 or newer and a 64-bit ARM phone. Music is saved in Download/Mixcarver unless you choose another folder. Each playlist gets its own folder there. Single songs, and songs picked from a search, go into Singles.

Bandcamp only answers web browsers at the moment, so its links may not work on a phone. Files bought there can be added like any other.

Only save music you have the right to.

## Stems on your computer

**Recommended if you have a computer.** Mixcarver on the computer splits the songs, and the stems are saved on the phone as usual. In one test, a 5-minute song at maximum quality took just under 2 minutes with an NVIDIA RTX 3090. On the phone it was estimated to take 4.5 hours.

1. Install the newest [Mixcarver on the computer](https://github.com/FossaBu/mixcarver/releases).
2. In Mixcarver there, tick **Split into stems** and press **Install**. This is a big download, but only once.
3. Connect the two: use the same Wi-Fi (the phone's hotspot works too), or a USB cable with **USB tethering** turned on in the phone's settings.
4. On the computer, press **Phone…** at the top right, then **Pair a phone**.
5. On the phone, open **Settings** and tap **Connect** next to *Computer*, under *Stems*.
6. Check that both show the same six digits, and press **Yes, the same** on both.

From then on, songs are sent to the computer whenever Mixcarver is open on it. You can still choose the phone for any song.

- **If the computer isn't found:** make sure Mixcarver is open on it. Some routers, and most guest and public Wi-Fi networks, keep devices apart. Use the cable there.
- **With USB tethering or the phone's hotspot**, the computer may use the phone's internet connection, and so its mobile data.
- **Privacy:** songs go straight to your computer, encrypted, and not over the internet. Only a computer you paired gets an answer from the phone.
- **To stop**, tap **Disconnect** on the phone, or **Remove** on the computer.

This is new: it has been tested over Wi-Fi and by cable, with one phone and a Windows PC.

## Building

Android Studio, or `gradlew assembleDebug`. The helper programs come from Maven Central and yt-dlp from PyPI while building, and yt-dlp is checked against a fixed checksum.

`gradlew assembleRelease` makes an unsigned app, or a signed one if `make-key.ps1` has made a key on this computer. Add `-PtestKey` to sign with the test key instead.

The texts and pictures for F-Droid are in `fastlane`, and a draft of its build recipe is in `fdroid`.

<sub>Music and covers in the pictures: *Ashes* and *The Shade From Our Trees* by [Josh Woodward](https://www.joshwoodward.com/), licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Josh Woodward isn't connected with this app.</sub>

## Licence

Mixcarver's own code is under the [MIT licence](LICENSE). It runs yt-dlp, Python, FFmpeg (GPL 3) and QuickJS as separate programs, which keep their own licences: see [licences.txt](app/src/main/assets/licences.txt).
