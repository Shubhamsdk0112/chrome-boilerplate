# Gramophone + extras

A fork of [Gramophone](https://github.com/AkaneTan/Gramophone) — a native
Android music player (Kotlin, Material 3, MediaStore) — with one extra Gradle
module, `:extras`, that adds what a phone music library is missing in 2026:

| | |
|---|---|
| **Add from YouTube** | Share a link from the YouTube app (or paste one). yt-dlp downloads the audio, real album art is found, the file is tagged and lands in your library. Batches are paced so YouTube does not rate-limit you; a stale yt-dlp updates itself; the queue survives the app being killed. |
| **Podcasts** | Search shows by name, or paste an RSS feed or a YouTube link. Listen right away or download, in a full-screen player made for long recordings: **chapters**, 10 seconds back and 30 ahead, any speed, go to a time, take a jump back. Every episode goes on where you left it, and none of them is ever mixed with songs. |
| **Audiobooks** | Free audiobooks and storybooks from YouTube. Before you add one you see how often it was watched, how many liked it, how many listeners are still there at the last part and what they say about the voice, and you can listen to a bit of it. The parts play one after the other. |
| **Filter library** | Hides WhatsApp voice notes, call recordings, ringtones, videos and other non-music from the library — with the reason and a Keep button per file. Optional AI pass (your OpenRouter key) for anything the rules cannot place. |
| **Similar songs** | From any song: the rest of its album, the artist's most played songs and a mix that goes well with it. Listen without downloading, or keep the ones you like. |
| **Best source** | Search shows the official songs first, and a music video is swapped for the album version, without the intro talk and sound effects. |
| **Upgrade my library** | Listens to every song you have, finds the weak ones and offers a better version. Nothing changes until you tick it; title, cover, playlists and play counts stay, and the old sound can be put back for two weeks. |
| **Same volume** | Every song plays equally loud. The files are not touched. |
| **Headphone sound** | A ready-made correction for 6,028 headphone models, remembered per pair ([AutoEq](https://github.com/jaakkopasanen/AutoEq)). |
| **Your stats and Wrapped** | Minutes, top songs and artists, when you listen; and a story of any week, month or year, whenever you want it. |
| **Library tools** | Smart playlists that keep themselves up to date, missing covers, fade between songs, backup. |
| **Look** | One curated palette across the whole app (black + green), pull-to-refresh, back arrows everywhere. |

Everything else — playback, playlists, albums, artists, folders, lyrics,
equaliser — is upstream Gramophone, untouched.

## Install

Grab the latest APK from the [Releases](../../releases) page. Install the
**arm64-v8a** one on a phone. Minimum Android 7.0.

## Build

Upstream is not vendored. `setup.sh` clones it at a pinned commit and
`integrate/integrate.py` applies its anchored patches on top:

```bash
./setup.sh                 # Git Bash on Windows
cd build/Gramophone
./gradlew :app:assembleDebug
```

Needs JDK 21, the Android SDK and NDK. See [CLAUDE.md](CLAUDE.md) for the
full state of the project, every gotcha found on the way, and how release
builds are signed and published.

`./verify.sh` runs the unit tests without an SDK. On every push GitHub runs
them too, builds the app and taps through it on an emulator (`test/drive.py`);
the screenshots are kept with the run.

## Layout

```
extras/                       the module: importer/, youtube/, podcast/, filter/, history/, library/, player/, suggest/, home/, ui/
integrate/integrate.py        wires :extras into an upstream checkout (anchored patches)
integrate/palette.py          the colour palette, applied to upstream and Compose alike
setup.sh · verify.sh          bootstrap and SDK-free tests
test/                         the emulator test: songs.py makes its music, drive.py runs it
```

## Licence

GPL-3.0, like Gramophone and yt-dlp's Android wrapper.
