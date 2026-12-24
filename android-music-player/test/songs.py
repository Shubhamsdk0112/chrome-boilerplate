"""Makes the songs test/drive.py puts on the emulator: noise with real songs' names, lengths, loudness and quality.

    python3 songs.py OUT_DIR

Writes the files, a tagged and cover-carrying pair for the upgrade test, and songs.json with what ffmpeg on
this machine measured, so the app's own measurements can be checked against it.
"""
import json
import re
import shutil
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

NOISE = "anoisesrc=color=pink:amplitude=0.3:sample_rate=44100:seed={seed}:duration={seconds}"
MP3, AAC, OPUS, FLAC = ["-c:a", "libmp3lame"], ["-c:a", "aac"], ["-c:a", "libopus"], ["-c:a", "flac"]

# file, title, artist, album, seconds, LUFS, encoder, treble ends at, the grade the app should give, comment
SONGS = [
    ("weak-1.mp3", "Blinding Lights", "The Weeknd", "After Hours", 200, -9, MP3 + ["-b:a", "96k"], 11000, "WEAK", None),
    ("weak-2.m4a", "Shape of You", "Ed Sheeran", "÷ (Deluxe)", 234, -10, AAC + ["-b:a", "64k"], 11000, "WEAK", None),
    ("video.m4a", "Starboy", "The Weeknd", "Starboy", 273, -11, AAC + ["-b:a", "128k"], 15900, "AS_GOOD", "https://youtu.be/34Na4j8AVgA"),
    ("good.m4a", "Levitating", "Dua Lipa", "Future Nostalgia", 203, -12, AAC + ["-b:a", "128k"], 15900, "AS_GOOD", None),
    ("best.mp3", "As It Was", "Harry Styles", "Harry's House", 167, -8, MP3 + ["-b:a", "320k"], None, "BETTER", None),
    ("lossless.flac", "bad guy", "Billie Eilish", "WHEN WE ALL FALL ASLEEP, WHERE DO WE GO?", 194, -13, FLAC, None, "LOSSLESS", None),
    ("other.opus", "Someone Like You", "Adele", "21", 285, -14, OPUS + ["-b:a", "48k"], 9000, "WEAK", None),
    ("quiet.m4a", "Quiet Room", "Test Tones", "Levels", 120, -30, AAC + ["-b:a", "192k"], None, None, None),
    ("loud.m4a", "Loud Room", "Test Tones", "Levels", 120, -8, AAC + ["-b:a", "192k"], None, None, None),
]


WEB = "http://10.0.2.2:8000/"  # this machine, seen from the emulator
FEED = f"""<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel>
<title>The Long Talk Show</title><itunes:author>The Test Band</itunes:author>
<itunes:image href="{WEB}cover.jpg"/>
<description>Two people who cannot stop talking.</description>
<item><title>All about chapters</title><guid>talk-1</guid><pubDate>Mon, 21 Dec 2026 08:00:00 +0000</pubDate>
<itunes:duration>25:00</itunes:duration>
<description><![CDATA[<p>What we talk about:</p><p>(00:00) Hello<br>(05:00) Sleep<br>(12:00) Letters</p>]]></description>
<enclosure url="{WEB}talk-1.mp3" type="audio/mpeg" length="6000000"/></item>
<item><title>One long story</title><guid>talk-2</guid><pubDate>Mon, 14 Dec 2026 08:00:00 +0000</pubDate>
<itunes:duration>25:00</itunes:duration><description>No chapters in this one.</description>
<enclosure url="{WEB}talk-2.mp3" type="audio/mpeg" length="6000000"/></item>
</channel></rss>
"""


def ffmpeg(*args):
    done = subprocess.run(["ffmpeg", "-hide_banner", "-nostdin", "-y", *map(str, args)], capture_output=True, text=True, errors="replace")
    if done.returncode:
        sys.exit(f"ffmpeg {args}\n{done.stderr[-1500:]}")
    return done.stderr


def loudness(path):
    log = ffmpeg("-i", path, "-map", "0:a:0", "-af", "ebur128=peak=sample:framelog=verbose", "-f", "null", "-")
    return float(re.findall(r"\bI:\s+(\S+) LUFS", log)[-1])


def picture(out, seed):
    """An album cover: two colours running into each other, different for every song."""
    colours = [f"0x{(seed * 7919 * k + 0x3060A0 * k) % 0xFFFFFF:06X}" for k in (3, 11)]
    path = out.parent / f"covers/{seed}.jpg"
    ffmpeg("-f", "lavfi", "-i", f"gradients=size=600x600:c0={colours[0]}:c1={colours[1]}:n=2:seed={seed}:duration=1:rate=1",
           "-frames:v", "1", "-q:v", "3", path)
    return path


def make(out, seed, name, title, artist, album, seconds, lufs, encoder, lowpass, grade, comment):
    source = NOISE.format(seed=seed, seconds=seconds)
    chain = [f"volume={lufs - RAW:.2f}dB"] + ([f"lowpass=f={lowpass}:p=2"] * 6 if lowpass else []) + ["alimiter=limit=0.97:level=0"]
    args = ["-f", "lavfi", "-i", source]
    if name.endswith(("mp3", "m4a", "flac")) and not name.startswith("stream"):  # ffmpeg cannot put a picture into Opus
        args += ["-i", picture(out, seed), "-map", "0:a", "-map", "1:v", "-c:v", "copy", "-disposition:v:0", "attached_pic"]
    args += ["-af", ",".join(chain), "-ac", "2", *encoder]
    for key, value in {"title": title, "artist": artist, "album": album, "comment": comment}.items():
        args += ["-metadata", f"{key}={value}"] if value else []
    args += ["-id3v2_version", "3"] if name.endswith("mp3") else []
    ffmpeg(*args, out / name)
    return {"file": name, "title": title, "artist": artist, "album": album, "seconds": seconds, "lufs": loudness(out / name), "grade": grade}


if __name__ == "__main__":
    out = Path(sys.argv[1])
    for folder in ("songs", "web", "covers"):
        (out / folder).mkdir(parents=True, exist_ok=True)

    # How loud the noise is by itself; every song is a gain on top of it.
    ffmpeg("-f", "lavfi", "-i", NOISE.format(seed=1, seconds=20), "-ac", "2", out / "raw.wav")
    RAW = loudness(out / "raw.wav")

    with ThreadPoolExecutor(4) as pool:
        made = list(pool.map(lambda job: make(out / "songs", job[0] + 10, *job[1]), enumerate(SONGS)))

    # Two tones the headphone correction treats very differently.
    ffmpeg("-f", "lavfi", "-i", "sine=frequency=40:sample_rate=48000:duration=120", "-af", "volume=-6dB", "-ac", "2", *FLAC,
           "-metadata", "title=Deep Tone", "-metadata", "artist=Test Tones", "-metadata", "album=Levels", out / "songs/deep.flac")
    ffmpeg("-f", "lavfi", "-i", "sine=frequency=1000:sample_rate=48000:duration=120", "-af", "volume=-6dB", "-ac", "2", *FLAC,
           "-metadata", "title=Middle Tone", "-metadata", "artist=Test Tones", "-metadata", "album=Levels", out / "songs/middle.flac")

    # For the upgrade test: a weak song with tags and a cover, better copies of it, and copies that must be refused.
    weak = ("Paper Boats", "The Test Band", "Harbour", 60, -10)
    make(out / "web", 5, "mine.mp3", *weak, MP3 + ["-b:a", "96k"], 11000, None, "https://youtu.be/AAAAAAAAAAA")
    make(out / "web", 5, "better.mp3", "x", "x", "x", 60, -10, MP3 + ["-b:a", "256k"], None, None, None)
    shutil.copy(out / "web/better.mp3", out / "web/better-again.mp3")
    make(out / "web", 5, "worse.mp3", "x", "x", "x", 60, -10, MP3 + ["-b:a", "64k"], 8000, None, None)
    make(out / "web", 5, "long.mp3", "x", "x", "x", 90, -10, MP3 + ["-b:a", "256k"], None, None, None)
    # What YouTube sends when a song is only listened to: AAC in pieces with a table in front, and Opus in WebM.
    pieces = ["-movflags", "empty_moov+default_base_moof+global_sidx", "-frag_duration", "5000000"]
    make(out / "web", 6, "stream-1.m4a", "x", "x", "x", 60, -10, AAC + ["-b:a", "128k", *pieces], None, None, None)
    make(out / "web", 7, "stream-2.webm", "x", "x", "x", 60, -10, OPUS + ["-b:a", "128k"], None, None, None)
    # For the player of podcasts and audiobooks: a show, the three parts of a book, and a long file on the phone.
    # One tone with few bits, so that 25 minutes are made in a second or two.
    (out / "long").mkdir(exist_ok=True)
    talk = lambda path, seconds, tone, *encoder: ffmpeg(
        "-f", "lavfi", "-i", f"sine=frequency={tone}:sample_rate=22050:duration={seconds}", "-ac", "1", *encoder,
        "-metadata", f"title={path.stem}", "-metadata", "artist=The Test Band", path)
    with ThreadPoolExecutor(4) as pool:
        list(pool.map(lambda job: talk(*job), [
            (out / "web/talk-1.mp3", 1500, 300, *MP3, "-b:a", "32k"), (out / "web/talk-2.mp3", 1500, 400, *MP3, "-b:a", "32k"),
            (out / "long/A long recording.m4a", 1500, 500, *AAC, "-b:a", "32k"),
            *((out / f"web/part-{i}.mp3", 60, 300 + 50 * i, *MP3, "-b:a", "32k") for i in (1, 2, 3)),
        ]))
    shutil.copy(picture(out / "web", 21), out / "web/cover.jpg")
    (out / "web/feed.xml").write_text(FEED, encoding="utf-8")

    (out / "songs/lossless.lrc").write_text("".join(f"[00:{s:02d}.00]Line {s // 3 + 1} of the test lyrics\n" for s in range(0, 60, 3)))
    (out / "songs.json").write_text(json.dumps(made, indent=1))
    for m in made:
        print(f"{m['file']:15} {m['lufs']:6.1f} LUFS  {m['title']}")
