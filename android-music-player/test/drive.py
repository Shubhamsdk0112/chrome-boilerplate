"""Taps through the app on an emulator, checks what can be checked, and saves a screenshot of every screen.

    python3 drive.py APK PACKAGE WORK_DIR [step ...]      no names = every step

WORK_DIR holds what songs.py made. Needs an emulator image that allows root (google_apis does). Steps that lean on
YouTube write down what it answered instead of failing: it often turns GitHub's machines away.
"""
import hashlib
import io
import json
import math
import os
import random
import re
import subprocess
import sys
import threading
import time
import xml.etree.ElementTree as ET
from datetime import datetime, timedelta
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import quote

APK, PK, WORK, ONLY = sys.argv[1], sys.argv[2], Path(sys.argv[3]), sys.argv[4:]
DEBUG = PK.endswith(".debug")
SHOTS = WORK / "shots"
SHOTS.mkdir(parents=True, exist_ok=True)
X = "org.akanework.gramophone.extras"
DATA = f"/data/data/{PK}"
WEB = "http://10.0.2.2:8000/"  # this machine, seen from the emulator
failed, notes, count = [], [], 0


# ---------------------------------------------------------------- the phone

def adb(*args, timeout=90, raw=False):
    out = subprocess.run(["adb", *map(str, args)], capture_output=True, timeout=timeout).stdout
    return out if raw else out.decode(errors="replace")


def sh(command, **kw):
    return adb("shell", command, **kw)


def shot(name):
    global count
    count += 1
    (SHOTS / f"{count:02d}-{name}.png").write_bytes(adb("exec-out", "screencap", "-p", raw=True))


def tree():
    """What is on screen. A screen that never stands still cannot be read; that gives an empty list."""
    for _ in range(6):
        sh("rm -f /sdcard/u.xml; uiautomator dump /sdcard/u.xml")
        text = adb("exec-out", "cat", "/sdcard/u.xml")
        try:
            nodes = list(ET.fromstring(text[text.index("<"):]).iter("node"))
        except (ValueError, ET.ParseError):
            time.sleep(0.6)
            continue
        # A slow emulator's own launcher hangs while it starts, and its message lies on top of the app.
        hangs = next((n.get("text") for n in nodes if "isn't responding" in n.get("text", "")), None)
        if hangs and "Gramophone" not in hangs and (button := find("^Close app$", nodes)) is not None:
            print(f"   (closing: {hangs})", flush=True)
            hit(button)
            continue
        return nodes
    return []


def box(node):
    return [int(v) for v in re.findall(r"-?\d+", node.get("bounds"))]


def words(nodes=None):
    nodes = tree() if nodes is None else nodes
    return list(dict.fromkeys(v.replace("\n", " ") for n in nodes for v in (n.get("text"), n.get("content-desc")) if v))


def find(text, nodes=None, exact=False):
    for n in tree() if nodes is None else nodes:
        for v in (n.get("text"), n.get("content-desc")):
            if v and (v == text if exact else re.search(text, v)) and box(n)[3] > box(n)[1]:
                return n
    return None


def wait(text, seconds=15, exact=False):
    """The first thing on screen matching the pattern, or None after so many seconds."""
    end = time.time() + seconds
    while True:
        node = find(text, exact=exact)
        if node is not None or time.time() > end:
            return node
        time.sleep(0.5)


def field():
    """The text box on screen."""
    return next(n for n in tree() if n.get("class", "").endswith("EditText"))


def see(text, seconds=15):
    node = wait(text, seconds)
    if node is None:
        raise AssertionError(f'"{text}" is not on screen')
    return node


def hit(node, pause=1.0):
    a = box(node)
    sh(f"input tap {(a[0] + a[2]) // 2} {(a[1] + a[3]) // 2}")
    time.sleep(pause)


def tap(text, seconds=15, pause=1.0):
    hit(see(text, seconds), pause)


def swipe(x1, y1, x2, y2, ms=300):
    sh(f"input swipe {int(W * x1)} {int(H * y1)} {int(W * x2)} {int(H * y2)} {ms}")
    time.sleep(0.8)


def pull_up(y, to):
    """A finger that takes hold of what is at y and pulls it up. The steps of `input swipe` are as long as the machine
    is slow. With its first one it may be above the thing already, and Android looks for it where the finger is."""
    way = [y - 0.015, y - 0.03] + [y + (to - y) * part for part in (0.25, 0.5, 0.75, 1)]
    events = [("DOWN", y)] + [("MOVE", at) for at in way] + [("UP", to)]
    sh("; ".join(f"input motionevent {event} {int(W * 0.4)} {int(H * at)}" for event, at in events))
    time.sleep(2)


def down(times=1):
    for _ in range(times):
        swipe(0.5, 0.72, 0.5, 0.34)


def top():
    for _ in range(4):
        swipe(0.5, 0.35, 0.5, 0.8, 150)


def reach(text, tries=14):
    """Scrolls down until it is on screen and clear of the player bar, or cannot be scrolled any further."""
    last = None
    for _ in range(tries):
        node = find(text)
        if node is not None and (box(node)[3] < H * 0.84 or box(node) == last):
            return node
        last = box(node) if node is not None else None
        down()
    raise AssertionError(f'could not scroll to "{text}"')


def in_strip(title):
    """That title in Gramophone's strip at the bottom. Home may show it as well, further up."""
    here = [n for n in tree() if n.get("text") == title and box(n)[1] > H * 0.75]
    if not here:
        raise AssertionError(f"{title} is not in the strip")
    return here[-1]


def back(times=1):
    for _ in range(times):
        sh("input keyevent 4")
        time.sleep(0.9)


def typed(text):
    sh("input text '" + text.replace(" ", "%s") + "'")
    time.sleep(0.8)


def launch():
    """The main screen, on top of whatever was open."""
    sh(f"am start -W -n {PK}/org.akanework.gramophone.ui.MainActivity --activity-clear-top --activity-single-top")
    time.sleep(2.5)


def restart():
    sh(f"am force-stop {PK}")
    launch()


def screen(name, extra=""):
    """Opens one of the extras' screens directly, which root may."""
    sh(f"am start -W -n {PK}/{X}.{name} {extra}")
    time.sleep(1.8)


def rows(where, columns):
    """Rows of a MediaStore audio query as dicts."""
    out = sh(f"content query --uri content://media/external/audio/media --projection {':'.join(columns)} --where \"{where}\"")
    found = []
    for line in out.splitlines():
        if line.startswith("Row:"):
            values = re.split(r", (?=(?:%s)=)" % "|".join(columns), line.split(" ", 2)[2])
            found.append(dict(v.split("=", 1) for v in values))
    return found


def scan():
    sh("content call --uri content://media/ --method scan_volume --arg external_primary")


def ask(what, **extras):
    """Debug builds only: see TestReceiver."""
    sh(f"rm -f {DATA}/files/test-out.json")
    flags = {int: "--ei", str: "--es"}
    more = " ".join(f"--el song {v}" if k == "song" else f"{flags[type(v)]} {k} {v}" for k, v in extras.items())
    sh(f"am broadcast -n {PK}/{X}.debug.TestReceiver --es do {what} {more}")
    for _ in range(60):
        out = sh(f"cat {DATA}/files/test-out.json 2>/dev/null").strip()
        if out:
            return json.loads(out)
        time.sleep(0.5)
    raise AssertionError(f"no answer to {what}")


def job(url, seconds=240):
    """Waits for the download of that address to end; returns how it ended."""
    end, line = time.time() + seconds, ""
    while time.time() < end:
        line = next((j for j in reversed(ask("jobs")["jobs"].split("\n")) if j.startswith(url + " ")), "")
        if re.search(r"Done|Failed|Cancelled", line):
            return line
        time.sleep(2)
    raise AssertionError(f"still going after {seconds} s: {line}")


def level(seconds=6):
    """How loud the phone plays, in dBFS."""
    return ask("level", seconds=seconds)["rms"]


def play(title):
    """Plays a song from the Songs tab, from its start."""
    songs()
    hit(reach(f"^{re.escape(title)}$"), pause=3)


def songs():
    """The Songs tab, scrolled to its top."""
    launch()
    tap("^Songs$")
    for _ in range(3):
        swipe(0.5, 0.4, 0.5, 0.75, 150)


def session():
    """What the phone's list of players says about ours. Others are in it too, Bluetooth for one."""
    found = re.search(rf"package={re.escape(PK)}\s(.*?)(?=\n\s+package=|\Z)", sh("dumpsys media_session"), re.S)
    return found[1] if found else ""


def playback():
    """("PLAYING", 12345) and the like."""
    found = re.search(r"state=PlaybackState \{state=(?:([A-Z_]+)\(\d+\)|(\d+)), position=(\d+)", session())
    return (found[1] or found[2], int(found[3])) if found else ("none", 0)


def note(text):
    notes.append(text)
    print("   note:", text, flush=True)


def close(a, b, by, what):
    if abs(a - b) > by:
        raise AssertionError(f"{what}: {a:.1f}, expected {b:.1f} (±{by})")
    print(f"   {what}: {a:.1f}, expected {b:.1f}", flush=True)


# ---------------------------------------------------------------- before the app starts

def prepare():
    global W, H, SONG, LUFS
    adb("root")
    time.sleep(2)
    adb("wait-for-device")
    if sh("id -u").strip() != "0":
        sys.exit("this emulator does not allow root")
    W, H = map(int, re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1])
    sh(f"wm density {W * 160 // 360}")  # as narrow as many phones are, so that whatever does not fit shows
    time.sleep(3)
    sh("svc power stayon true; input keyevent 82; mkdir -p /sdcard/Music/Test")
    # No "Pixel Launcher isn't responding" on top of the app. What goes wrong in the app itself is read from the log.
    # The phone looks at this again when its appearance changes.
    sh("settings put global hide_error_dialogs 1; cmd uimode night yes; cmd uimode night no")
    sh("cmd media_session volume --stream 3 --set 15")
    for f in sorted((WORK / "songs").iterdir()):
        adb("push", f, f"/sdcard/Music/Test/{f.name}")
    scan()
    print(adb("install", "-r", "-g", APK, timeout=300).strip())
    SONG = {r["title"]: r for r in rows("is_music=1", ["_id", "title", "artist", "album", "duration", "_data"])}
    LUFS = {s["title"]: s["lufs"] for s in json.loads((WORK / "songs.json").read_text())}
    print(f"{len(SONG)} songs on the phone:", ", ".join(SONG))
    seed()
    adb("logcat", "-c")


def seed():
    """Three months of listening, so the look back has something to look at."""
    pick = random.Random(7)
    now = datetime.fromtimestamp(int(sh("date +%s")))
    names = ["Blinding Lights", "bad guy", "Levitating", "As It Was", "Shape of You", "Starboy", "Someone Like You"]
    weights = [30, 18, 14, 11, 8, 6, 5]
    plays, listened, last, times = [], {}, {}, {}
    for days in range(95, -1, -1):
        day = (now - timedelta(days=days)).replace(hour=0, minute=0, second=0, microsecond=0)
        # "Someone Like You" is new this week, and this week has more music than the one before.
        known = names if days < 3 else names[:-1]
        todays = sorted(day + timedelta(minutes=pick.choice([pick.randint(1080, 1430), pick.randint(480, 1430)]))
                        for _ in range(pick.randint(9, 16) if days < 7 else pick.randint(4, 9)))
        todays = [t for t in todays if t < now]
        for at in todays:
            title = pick.choices(known, weights[:len(known)])[0]
            s = SONG[title]
            plays.append({"t": int(at.timestamp() * 1000), "id": f"MediaStore:{s['_id']}", "title": title, "artist": s["artist"], "album": s["album"]})
            listened[f"{at:%Y-%m-%d}"] = listened.get(f"{at:%Y-%m-%d}", 0) + int(s["duration"])
            last[title], times[title] = int(at.timestamp() * 1000), times.get(title, 0) + 1
    history = [{
        "mediaId": f"MediaStore:{SONG[t]['_id']}", "uri": f"content://media/external/audio/media/{SONG[t]['_id']}", "title": t,
        "artist": SONG[t]["artist"], "album": SONG[t]["album"], "durationMs": int(SONG[t]["duration"]), "playCount": times[t], "lastPlayedAt": last[t],
        "artworkUri": f"content://{PK}.albumart/song/{SONG[t]['_id']}?songFile={quote(SONG[t]['_data'], safe='')}",
    } for t in times]
    files = {
        "extras_plays.jsonl": "\n".join(map(json.dumps, plays)) + "\n",
        "extras_listened.json": json.dumps(listened),
        "extras_history.json": json.dumps(history),
    }
    owner = sh(f"stat -c %u {DATA}").strip()
    sh(f"mkdir -p {DATA}/files")
    for name, text in files.items():
        (WORK / name).write_text(text, encoding="utf-8")
        adb("push", WORK / name, f"{DATA}/files/{name}")
    # The label holds the app's own category, without which it may not open them.
    sh(f"chown -R {owner}:{owner} {DATA}/files; chcon -R $(stat -c %C {DATA}) {DATA}/files")


# ---------------------------------------------------------------- the steps

def home():
    launch()
    see("^Your (last )?week$", 40)
    shot("home")
    reach("^Your most played$")
    shot("home-lower")
    for _ in range(4):  # looked up online after the start
        try:
            reach("^Suggested for you$", 5)
            down()
            return shot("home-suggested")
        except AssertionError:
            time.sleep(8)
            restart()
    note("no suggestions on Home: " + " | ".join(words()[:20]))


def heart():
    """A song started from Home must be able to become a favourite, and find its lyrics."""
    restart()
    tap("^bad guy$", pause=3)
    full_player("bad guy")
    shot("player")
    if favourite():
        raise AssertionError("a favourite before the heart was tapped")
    tap("^Favourites$", pause=2)
    if find("^Allow$") is not None:
        shot("heart-android-asks")
        tap("^Allow$", pause=2)
    if not favourite():
        shot("heart-not-set")
        raise AssertionError("the heart did not stay on")
    shot("heart")
    tap("^Lyrics$", pause=2.5)
    shot("lyrics")
    back(2)
    restart()
    full_player("bad guy")
    if not favourite():
        raise AssertionError("the heart was forgotten")
    back()


def full_player(title):
    bar = [n for n in tree() if n.get("text") == title and box(n)[1] > H * 0.8]
    if not bar:
        raise AssertionError(f"{title} is not in the player bar")
    hit(bar[-1], pause=2)
    sh("input keyevent 127")  # pause: the line under a playing song moves, and a moving screen cannot be read
    time.sleep(1)


def favourite():
    return see("^Favourites$").get("checked") == "true"


def plays():
    """Every kind of file has to make it through the player, one straight after the other."""
    for title in ("As It Was", "Levitating", "bad guy", "Someone Like You"):
        play(title)
        sounding(title)
    shot("playing")
    sh("input keyevent 87")  # next song
    sounding("the next song")


def sounding(what):
    """Still playing some seconds after it started."""
    started = time.time()
    while playback()[0] in ("none", "NONE", "0", "CONNECTING", "8", "BUFFERING", "6") and time.time() - started < 20:
        time.sleep(1)
    time.sleep(3)
    state, at = playback()
    print(f"   {what}: {state} at {at / 1000:.0f} s", flush=True)
    if state not in ("PLAYING", "3"):
        shot("does-not-play")
        raise AssertionError(f"{what} does not play: {state}")
    return at


def streams():
    """Listening without downloading, but from this machine: the kinds of files YouTube sends, without YouTube."""
    if not DEBUG:
        return
    launch()
    ask("stream", url=",".join(f"{WEB}{f}" for f in ("stream-1.m4a", "stream-2.webm")))
    sounding("a stream, AAC")
    shot("stream")
    sh("input keyevent 90")  # 15 seconds ahead: now the player asks for the middle of the file
    if (at := sounding("further on in it")) < 14_000:
        raise AssertionError(f"could not jump ahead in a stream: {at} ms")
    sh("input keyevent 87")
    sounding("the next stream, Opus")
    full_player("Stream 2")
    shot("stream-player")
    back()


def stats():
    screen("history.ui.StatsActivity")
    see("^Your week$")
    shot("stats-week")
    for chip, title in (("Month", "^Your [A-Z]"), ("Year", r"^Your 20\d\d$"), ("All time", "^All time$")):
        tap(f"^{chip}$")
        see(title)
        shot("stats-" + chip.lower().replace(" ", "-"))
    tap("^Week$")
    tap("^Earlier$")
    see("^Your last week$")
    shot("stats-last-week")


def wrapped():
    screen("history.ui.StatsActivity")
    # With animations off, as here, the story must not rush through its cards.
    tap("^Open your Wrapped$", pause=5)
    if find("^Share$") is not None:
        raise AssertionError("the story ran to its end by itself")
    back()
    sh("settings put global animator_duration_scale 1")
    tap("^Open your Wrapped$", pause=2.5)
    shot("wrapped-1")
    time.sleep(6)  # it goes on by itself
    shot("wrapped-2-by-itself")
    right = lambda: (sh(f"input tap {int(W * .85)} {int(H * .55)}"), time.sleep(3))
    for i in range(3, 9):
        right()
        shot(f"wrapped-{i}")
    see("^Share$")
    # The last card stays, and holding does nothing there; going back does.
    sh(f"input tap {int(W * .1)} {int(H * .55)}")
    time.sleep(2.5)
    shot("wrapped-one-back")
    right()
    tap("^Share$", pause=4)
    shot("wrapped-share")
    name = sh(f"ls {DATA}/cache/extras_share").strip()
    if not name.endswith(".png"):
        raise AssertionError(f"no picture to share: {name}")
    adb("pull", f"{DATA}/cache/extras_share/{name}", SHOTS / "wrapped-shared-picture.png")
    back(2)
    sh("settings put global animator_duration_scale 0")


def smart():
    """Smart playlists lie in the Playlists tab like one's own and play like them. Switched off, none is left."""
    def files():
        return [f for f in sh('ls "/sdcard/Music/Smart playlists" 2>/dev/null').splitlines() if f.strip()]

    def playlists():
        restart()
        row = box(see("^Songs$", 40))
        y = (row[1] + row[3]) / 2 / H
        for _ in range(4):
            if find("^Playlists$") is not None:
                break
            swipe(0.85, y, 0.25, y)
        tap("^Playlists$", pause=2)

    screen("library.ui.LibraryToolsActivity")
    hit(reach("^Update now$"), pause=4)
    see("^Updated just now$")
    shot("smart")
    if len(files()) < 2:
        raise AssertionError(f"smart playlists on the phone: {files()}")
    playlists()
    shot("smart-in-playlists")
    tap("^Most played this month$", pause=2)
    see("^Blinding Lights$")
    shot("smart-playlist")
    tap("^Blinding Lights$", pause=3)
    sounding("a smart playlist")

    def switch():
        screen("library.ui.LibraryToolsActivity")
        reach("^Smart playlists$")
        hit([n for n in tree() if n.get("checkable") == "true"][-1], pause=4)

    switch()
    shot("smart-off")
    if files():
        raise AssertionError(f"switched off, but still there: {files()}")
    playlists()
    shot("smart-gone")
    if find("^Most played this month$") is not None:
        raise AssertionError("switched off, but still in the Playlists tab")
    switch()
    if len(files()) < 2:
        raise AssertionError(f"switched on again, but on the phone: {files()}")
    restart()


def measured():
    """The app's own measurements against ffmpeg on this machine."""
    screen("library.ui.UpgradeActivity")
    shot("upgrade-first")
    if not DEBUG:
        end = time.time() + 300
        while find(r"^Checked \d+ of") is not None and time.time() < end:
            time.sleep(3)
        return
    started, reports = time.time(), all_measured()
    print(f"   everything measured after {time.time() - started:.0f} s")
    for s in json.loads((WORK / "songs.json").read_text()):
        got = reports[s["title"]]
        print("  ", s["title"], got)
        close(got["lufs"], s["lufs"], 0.4, f"loudness of {s['title']}")
        if s["grade"] and got["grade"] != s["grade"]:
            raise AssertionError(f"{s['title']} graded {got['grade']}, expected {s['grade']} (treble ends at {got.get('cutoff')})")
    time.sleep(2)
    shot("upgrade-measured")


def all_measured(seconds=300):
    """Waits until the app has listened to every song; returns what it found. The steps after this rely on it."""
    end, reports = time.time() + seconds, {}
    for title, song in SONG.items():
        while "grade" not in (got := ask("report", song=int(song["_id"]))):
            if time.time() > end:
                raise AssertionError(f"{title} was not measured within {seconds} s")
            time.sleep(1)
        reports[title] = got
    return reports


def podcasts():
    """Apple's directory lists some shows twice. Two rows with the same address used to take the app down."""
    screen("podcast.ui.PodcastsActivity")
    hit(field())
    typed("Dr. K")
    sh("input keyevent 66")
    if wait("^HealthyGamerGG$", 30) is None:
        note("podcasts: Apple's directory did not find HealthyGamerGG: " + " | ".join(words()[:12]))
        return
    time.sleep(3)
    shot("podcast-search")
    nodes = tree()
    videos = find("^On YouTube$", nodes)  # its channel is called the same
    seen = [n for n in nodes if n.get("text") == "HealthyGamerGG" and (videos is None or box(n)[1] < box(videos)[1])]
    if len(seen) != 1:
        raise AssertionError(f"HealthyGamerGG is listed {len(seen)} times")
    # Looking at a show and listening to it, without following it first.
    hit(seen[0])
    if wait("^Oldest first$", 40) is None:
        note("podcasts: could not open HealthyGamerGG: " + " | ".join(words()[:12]))
    else:
        shot("podcast-show")
        reach("^Play$")
        tap("^Play$")
        started = time.time()
        while (state := playback())[0] not in ("PLAYING", "3", "ERROR", "7") and time.time() - started < 40:
            time.sleep(2)
        note(f"an episode from a real host: {state} after {time.time() - started:.0f} s")
        sh("input keyevent 127")
        time.sleep(1)
        shot("podcast-show-playing")
        hit(strip(), pause=2)
        see("^Close the player$")
        shot("podcast-real-player")
        back(2)
    reach("^On YouTube$", 25)
    down()
    shot("podcast-search-youtube")


def strip():
    """The player strip under the podcast and audiobook screens: whatever stands beside its button to go back."""
    nodes = tree()
    button = find("^Back 10 seconds$", nodes)
    if button is None:
        return None
    middle = (box(button)[1] + box(button)[3]) // 2
    beside = [n for n in nodes if n.get("text") and box(n)[2] <= box(button)[0] and abs((box(n)[1] + box(n)[3]) // 2 - middle) < H * 0.03]
    return beside[0] if beside else None


def episode_player(title):
    """From the strip to the whole screen. Paused, because a moving screen cannot be read."""
    sounding(title)
    sh("input keyevent 127")
    time.sleep(1)
    hit(strip(), pause=2)
    see("^Close the player$")
    see(f"^{re.escape(title)}$")


def where():
    """The second the player stands at. Only right while it is paused."""
    time.sleep(0.8)
    return playback()[1] / 1000


def go_to(digits):
    tap("^Go to time$")
    typed(digits)
    tap("^Go$")


def player():
    """The player for podcasts: every way to move around in something long, and finding the place again."""
    sh("mkdir -p /sdcard/Podcasts")
    adb("push", WORK / "long/A long recording.m4a", "/sdcard/Podcasts/")
    scan()
    time.sleep(2)
    screen("podcast.ui.PodcastsActivity")
    reach("^On this phone$")
    shot("podcasts")
    hit([n for n in tree() if n.get("text") == "On this phone"][-1])  # the first one is the heading
    tap("^A long recording$")
    episode_player("A long recording")
    shot("player-no-chapters")
    at = where()
    tap(r"^\+5 min$")
    close(where() - at, 300, 1, "5 minutes ahead")
    tap("^.5 min$")
    close(where() - at, 0, 1, "and 5 back")
    # Headphones and the notification. An episode is alone in its queue: "next" must not start it over.
    sh("input keyevent 87")
    close(where() - at, 30, 1, '"next" on the headphones')
    sh("input keyevent 88")
    close(where() - at, 20, 1, '"previous" on the headphones')
    sh("cmd statusbar expand-notifications")
    time.sleep(2)
    shot("player-notification")
    tap("^Forward 30 seconds$")
    close(where() - at, 50, 1, "30 ahead in the notification")
    tap("^Back 10 seconds$")
    close(where() - at, 40, 1, "10 back in the notification")
    sh("cmd statusbar collapse")
    time.sleep(1)
    if not DEBUG:
        return  # the test's web server has no certificate, which only the debug version puts up with

    screen("podcast.ui.PodcastsActivity")
    hit(field())
    typed(WEB + "feed.xml")
    sh("input keyevent 66")
    see("^Two people who cannot stop talking", 30)
    tap("^Follow$")
    shot("show")
    tap("^All about chapters$")
    episode_player("All about chapters")
    shot("player")
    at = where()
    tap("^Forward 30 seconds$")
    close(where() - at, 30, 1, "30 seconds ahead")
    tap("^Back 10 seconds$")
    close(where() - at, 20, 1, "and 10 back")
    tap("^Position$")
    close(where(), 750, 15, "a tap in the middle of the line")
    see(r"^Back to 0:\d\d$")
    shot("player-jumped")
    tap(r"^Back to 0:\d\d$")
    close(where() - at, 20, 1, "taken back")
    for button, second in (("Next", 300), ("Next", 720), ("Previous", 300)):
        tap(f"^{button}$")
        close(where(), second, 1, f"chapter with {button}")
    tap("^Chapters$", pause=1.5)
    shot("player-chapters")
    tap("^Letters$", pause=1.5)
    close(where(), 720, 1, "a chapter from the list")
    tap("^1×$")
    tap(r"^1\.5×$")
    shot("player-speed")
    back()
    at = where()
    sh("input keyevent 126")
    time.sleep(10)
    sh("input keyevent 127")
    if not 12.5 < where() - at < 20:
        raise AssertionError(f"10 seconds at 1.5× went {where() - at:.1f} s")
    tap("^Go to time$")
    typed("2000")
    shot("player-go-to")
    tap("^Go$")
    close(where(), 1200, 1, "20:00 typed")
    tap("^Download$")
    see("^Downloaded$", 90)
    shot("player-downloaded")
    sh("settings put system accelerometer_rotation 0; settings put system user_rotation 1")
    time.sleep(3)
    shot("player-sideways")
    sh("settings put system user_rotation 0; cmd uimode night yes")
    time.sleep(3)
    shot("player-dark")
    sh("cmd uimode night no")

    # It has been streaming so far. Without a connection it has to go on from the download.
    asked = Web.asked.count("/talk-1.mp3")
    sh("cmd connectivity airplane-mode enable")
    try:
        time.sleep(2)
        go_to("500")
        sh("input keyevent 126")
        sounding("without a connection")
        sh("input keyevent 127")
        close(where(), 306, 9, "went on from the file")
    finally:
        sh("cmd connectivity airplane-mode disable")
        shot("player-offline")
    go_to("2000")

    # It was paused at 20:00 when the app went away. That is where it has to go on, and from the file.
    restart()
    see("^Continue listening$", 40)
    shot("home-continue")
    close(where(), 1200, 1, "found again after a restart")
    # Gramophone's own strip knows what it holds, and leads to the right player.
    tap("^Forward 30 seconds$")
    close(where(), 1230, 1, "30 ahead in Gramophone's strip")
    hit(in_strip("All about chapters"), pause=2)
    see("^Close the player$")
    sh("input keyevent 126")
    sounding("after a restart")
    sh("input keyevent 127")
    close(where(), 1240, 12, "went on where it was")

    # Android throws the app out of memory. Later somebody presses "play" on the headphones.
    at = where()
    sh("input keyevent 3")
    time.sleep(2)
    sh(f"kill -9 $(pidof {PK})")
    time.sleep(5)
    sh("input keyevent 126")
    sounding("play on the headphones while the app is gone")
    sh("input keyevent 127")
    close(where() - at, 10, 12, "went on where it was")

    # The card on Home, which lies half behind the strip until the page is scrolled.
    launch()
    reach("^Continue listening$")
    swipe(0.5, 0.7, 0.5, 0.4)
    shot("home-continue-lower")
    hit(min((n for n in tree() if n.get("text") == "All about chapters"), key=lambda n: box(n)[1]), pause=1)
    sounding("the card on Home")
    sh("input keyevent 127")
    if Web.asked.count("/talk-1.mp3") > asked:
        raise AssertionError("played from the net although it is on the phone")
    # Pulled up instead of tapped, the strip has to lead there too, and be back afterwards.
    launch()
    pull_up(box(in_strip("The Long Talk Show"))[1] / H, 0.25)
    shot("strip-pulled-up")
    tap("^Close the player$", pause=2)
    in_strip("All about chapters")
    if find("^Repeat mode$") is not None:
        raise AssertionError("the song player is open behind the episode player")
    screen("podcast.ui.EpisodePlayerActivity")
    see("^Close the player$")
    go_to("2455")
    sh("input keyevent 126")
    time.sleep(9)
    shot("player-ended")
    tap("^The Long Talk Show$", pause=2)
    see("Finished")
    shot("show-finished")
    tap("^All about chapters$")
    episode_player("All about chapters")
    if (at := where()) > 40:
        raise AssertionError(f"a finished episode starts at {at:.0f} s instead of its beginning")
    play("Levitating")
    sounding("a song afterwards")
    speed = re.search(r"speed=([\d.]+)", session())
    if float(speed[1]) != 1:
        raise AssertionError(f"the song plays at {speed[1]}×")
    sh("input keyevent 127")
    pull_up(box(in_strip("Dua Lipa"))[1] / H, 0.25)
    see("^Repeat mode$")  # a song's strip still leads to Gramophone's own player


def books():
    """Audiobooks: what a search and a page tell about one, and a book of three parts from beginning to end."""
    screen("podcast.ui.AudiobooksActivity")
    see("^Find something new$")
    shot("books-empty")
    tap("^Sherlock Holmes$")
    if wait("views", 40) is None:
        shot("books-search")
        note("audiobook search: " + " | ".join(words()))
    else:
        shot("books-search")
        down(3)
        shot("books-search-lower")
        top()
        tap("^Playlists$", pause=8)
        shot("books-playlists")
        if (row := find("views|parts")) is not None:
            hit(row)
            see("^Listen$", 30)
            time.sleep(8)
            shot("book-page-playlist")
            down(2)
            shot("book-page-playlist-lower")
            back()
        tap("^Most watched$", pause=2)
        hit(see("views", 40))
        see("^Listen$", 30)
        wait("What listeners say|Top comments", 15)
        shot("book-page")
        down()
        shot("book-page-lower")
        down(3)
        shot("book-page-end")
        top()
        tap("^Audiobooks$")
        see("^In Audiobooks$")
        tap("^Listen$", pause=2)
        started = time.time()
        while (state := playback())[0] not in ("PLAYING", "3", "ERROR", "7") and time.time() - started < 60:
            time.sleep(2)
        shot("book-page-listening")
        note(f"listening to an audiobook: {state} after {time.time() - started + 2:.0f} s")
        sh("input keyevent 127")
        tap("^In Audiobooks$", pause=2)
        shot("book-added")
        back()
        shot("books-shelf")
    if not DEBUG:
        return

    # Shuffle and "repeat one" are for music. A book would play its parts in any order, or one of them for ever.
    play("Levitating")
    full_player("Levitating")
    tap("^Shuffle$")
    tap("^Repeat mode$")
    tap("^Repeat mode$")
    shot("music-modes")
    back()

    ask("book", url=",".join(f"{WEB}part-{i}.mp3" for i in (1, 2, 3)), seconds=60, cover=WEB + "cover.jpg")
    screen("podcast.ui.AudiobooksActivity", "--es book yt:book:TESTBOOK")
    see("^The Lighthouse Keeper$")
    shot("book")
    tap("^Listen$")
    episode_player("Chapter 1")
    see("^Part 1 of 3")
    shot("book-player")
    tap("^Parts$", pause=1.5)
    shot("book-parts")
    back()
    go_to("55")
    sh("input keyevent 126")
    time.sleep(8)
    sounding("the next part, by itself")
    sh("input keyevent 127")
    see("^Chapter 2$")
    shot("book-part-2")
    at = where()
    asked = sum("/part-" in p for p in Web.asked)
    restart()
    see("^Continue listening$", 40)
    see("^Chapter 2$")  # in the strip, which once stayed away after a start
    shot("home-book")
    if sum("/part-" in p for p in Web.asked) > asked:
        raise AssertionError("fetched the audio before anybody pressed play")
    sh("input keyevent 126")
    sounding("play on the headphones after a restart")
    sh("input keyevent 127")
    close(where() - at, 8, 12, "went on where it was")
    screen("podcast.ui.AudiobooksActivity")
    see("^Part 2 of 3")
    shot("books-shelf-begun")
    tap("^The Lighthouse Keeper$")
    see("heard, .* left$")
    shot("book-begun")

    # Streamed to the very end, and the app closed after that: "play" starts the last part over.
    tap("^Chapter 3$")
    episode_player("Chapter 3")
    go_to("57")
    sh("input keyevent 126")
    time.sleep(7)
    restart()
    see("^Chapter 3$", 40)
    sh("input keyevent 126")
    sounding("a stream that had ended, after a restart")
    sh("input keyevent 127")
    close(where(), 6, 10, "it started over")

    screen("podcast.ui.AudiobooksActivity")
    tap("^The Lighthouse Keeper$")
    tap("^Download all$")
    see("^Downloaded$", 90)
    shot("book-downloaded")
    tap("^More$")
    shot("book-menu")
    tap("^Start over$")
    episode_player("Chapter 1")
    if (at := where()) > 40:
        raise AssertionError(f"started over, but at {at:.0f} s")

    play("Levitating")
    full_player("Levitating")
    shot("music-modes-again")
    # Tapping "repeat one" turns it off; "repeat all" would become "repeat one".
    for button in ("Shuffle", "Repeat mode"):
        if see(f"^{button}$").get("checked") != "true":
            raise AssertionError(f"{button} did not come back after the book")
        tap(f"^{button}$")
        if see(f"^{button}$").get("checked") == "true":
            raise AssertionError(f"{button} is not what it was before the book")


def levels():
    """Same volume: the quiet and the loud song must come out alike, and not when it is off."""
    if not DEBUG:
        return
    all_measured()
    heard = {}
    for state in ("on", "off"):
        if state == "off":
            settings("Audio")
            shot("settings-audio")
            hit(reach("^Same volume for every song$"))
            shot("same-volume-off")
        for title in ("Quiet Room", "Loud Room"):
            play(title)
            heard[state, title] = level()
            print(f"   same volume {state}, {title}: {heard[state, title]:.1f} dBFS", flush=True)
    settings("Audio")
    hit(reach("^Same volume for every song$"))
    close(heard["on", "Loud Room"] - heard["on", "Quiet Room"], 0, 1.5, "loud minus quiet with same volume")
    apart = LUFS["Loud Room"] - LUFS["Quiet Room"]
    close(heard["off", "Loud Room"] - heard["off", "Quiet Room"], apart, 1.5, "loud minus quiet without it")


def settings(page):
    launch()
    tap("^More options$")
    tap("^Settings$", pause=1.5)
    hit(reach(f"^{page}$"), pause=1.5)


def headphones():
    if not DEBUG:
        screen("player.ui.HeadphoneActivity")
        see("^Headphone sound$")
        return shot("headphones")
    all_measured()
    ask("cable")
    screen("player.ui.HeadphoneActivity")
    see("^Wired headphones$")
    shot("headphones-none")
    hit(field())
    typed("hd 600")
    shot("headphones-search")
    before = {}
    for title in ("Deep Tone", "Middle Tone"):
        play(title)
        before[title] = level()
    screen("player.ui.HeadphoneActivity")
    if find("^Sennheiser HD 600$") is None:
        hit(field())
        typed("hd 600")
    tap("^Sennheiser HD 600$", pause=2)
    see("^Change model$")
    shot("headphones-chosen")
    # Computed by hand from AutoEq's published filters for this model, preamp included.
    for title, hz in (("Deep Tone", 40), ("Middle Tone", 1000)):
        play(title)
        close(level() - before[title], correction(hz), 0.7, f"headphone correction at {hz} Hz")
    screen("player.ui.HeadphoneActivity")
    tap("^Remove$")


def correction(hz, rate=48000):
    filters = "L105,6.5,0.7;P125,-2.7,0.55;P8445,3.3,1.61;P522,0.7,1.02;P1298,-1.2,2.14;H10000,-3.1,0.7;P3158,-1.8,3.67;P2166,0.9,3.32;P6639,2.2,5.82;P5433,-1.2,5.7"
    total = -6.3
    for f in filters.split(";"):
        kind, (fc, gain, q) = f[0], map(float, f[1:].split(","))
        a, w = 10 ** (gain / 40), 2 * math.pi * fc / rate
        alpha, c = math.sin(w) / (2 * q), math.cos(w)
        s = 2 * math.sqrt(a) * alpha
        if kind == "P":
            b, d = (1 + alpha * a, -2 * c, 1 - alpha * a), (1 + alpha / a, -2 * c, 1 - alpha / a)
        else:
            m = 1 if kind == "L" else -1
            b = a * ((a + 1) - m * (a - 1) * c + s), 2 * m * a * ((a - 1) - m * (a + 1) * c), a * ((a + 1) - m * (a - 1) * c - s)
            d = (a + 1) + m * (a - 1) * c + s, -2 * m * ((a - 1) + m * (a + 1) * c), (a + 1) + m * (a - 1) * c - s
        z = complex(math.cos(2 * math.pi * hz / rate), -math.sin(2 * math.pi * hz / rate))
        total += 20 * math.log10(abs((b[0] + b[1] * z + b[2] * z * z) / (d[0] + d[1] * z + d[2] * z * z)))
    return total


def swap():
    """Upgrade and undo on a real file: the one thing here that changes somebody's music."""
    if not DEBUG:
        return
    web = WEB
    ask("import", url=web + "mine.mp3")
    print("   import:", job(web + "mine.mp3"))
    mine = rows("_data LIKE '%Gramophone/%'", ["_id", "_data", "title"])[-1]
    path, song = mine["_data"], int(mine["_id"])
    # The importer named it after the address; give it back its own tags and cover. Written into the same file, so
    # that Android goes on seeing it as the app's own.
    adb("push", WORK / "web/mine.mp3", "/data/local/tmp/mine.mp3")
    sh(f"cat /data/local/tmp/mine.mp3 > '{path}'")
    scan()
    time.sleep(3)
    tags = ["title", "artist", "album"]
    before = file_of(path, "before.mp3")
    print("   before:", before)

    for name, seconds, why in (("worse.mp3", 60, "not better"), ("long.mp3", 60, "wrong length")):
        ask("upgrade", song=song, url=web + name, seconds=seconds)
        end = job(web + name)
        if "Failed" not in end or file_of(path, "still.mp3")["hash"] != before["hash"]:
            raise AssertionError(f"a copy that is {why} must be refused and change nothing: {end}")
        print(f"   {why}: {end[-110:]}")

    ask("upgrade", song=song, url=web + "better.mp3", seconds=60)
    end = job(web + "better.mp3")
    after = file_of(path, "after.mp3")
    print("   after:", after)
    if "Done" not in end or after["hash"] == before["hash"]:
        raise AssertionError(f"not upgraded: {end}")
    if any(after[t] != before[t] for t in tags) or not after["cover"] or after["kbps"] < 200:
        raise AssertionError(f"the upgrade lost something: {before} became {after}")
    now = rows(f"_id={song}", ["_id", "_data", "title"])
    if [r["_data"] for r in now] != [path]:
        raise AssertionError(f"the library lost the song: {now}")

    screen("library.ui.UpgradeActivity")
    reach("^Put back$")
    shot("upgraded-can-be-put-back")
    print("   undo:", ask("undo", song=song))
    if file_of(path, "undone.mp3")["hash"] != before["hash"]:
        raise AssertionError("undo did not give back the same file")

    # The app dies while the new sound is being written: half a file, and a note that it was busy.
    ask("upgrade", song=song, url=web + "better-again.mp3", seconds=60)
    print("   again:", job(web + "better-again.mp3"))
    sh(f"am force-stop {PK}")
    journal = f"{DATA}/files/extras_upgrades.json"
    sh(f"sed 's/\"interrupted\":false/\"interrupted\":true/' {journal} > /data/local/tmp/journal; cat /data/local/tmp/journal > {journal}")
    sh(f"truncate -s 200000 '{path}'")
    launch()
    screen("library.ui.UpgradeActivity")
    see("was cut off")
    shot("upgrade-interrupted")
    tap("^Put back$", pause=2)
    if find("^Allow$") is not None:
        shot("upgrade-android-asks")
        tap("^Allow$", pause=3)
    if file_of(path, "repaired.mp3")["hash"] != before["hash"]:
        raise AssertionError("the interrupted song was not repaired")
    shot("upgrade-repaired")


def file_of(path, name):
    local = WORK / name
    adb("pull", path, local)
    probe = json.loads(subprocess.run(["ffprobe", "-v", "error", "-of", "json", "-show_format", "-show_streams", str(local)], capture_output=True).stdout)
    audio = next(s for s in probe["streams"] if s["codec_type"] == "audio")
    known = {k.lower(): v for k, v in probe["format"].get("tags", {}).items()}
    return {
        "hash": hashlib.sha256(local.read_bytes()).hexdigest()[:16], "kbps": int(audio.get("bit_rate", 0)) // 1000,
        "seconds": round(float(probe["format"]["duration"])), "cover": any(s["codec_type"] == "video" for s in probe["streams"]),
        **{t: known.get(t) for t in ("title", "artist", "album", "comment")},
    }


def upgrade():
    """Straight after the first start, when the app has not listened to the songs yet: one tap has to do."""
    launch()
    screen("library.ui.LibraryToolsActivity")
    shot("library-tools")
    tap("^Upgrade my library$", pause=2)
    tap("^Find better versions$", pause=1)
    shot("upgrade-looking")
    if find("^Find better versions$") is not None:
        raise AssertionError("the button did nothing")
    print("   first thing to see:", [w for w in words() if re.search("listens to every|Looking|Checked", w)])
    if wait("songs? can be better|Nothing to improve|Could not reach", 240) is None:
        raise AssertionError("the look through the library never ended")
    shot("upgrade-found")
    if find("Look again") is not None:
        raise AssertionError("it did not wait for all the songs")
    if find("can be better") is None:
        return note("upgrade look: " + " | ".join(words()))
    tap("^Blinding Lights$")
    tap("^Upgrade 1$", pause=2.5)
    shot("upgrade-permission")
    tap("^Allow$", pause=1)
    back(3)  # the permission has to outlive the screen that asked for it
    screen("library.ui.UpgradeActivity")
    if DEBUG:
        end, line = time.time() + 240, ""
        while not re.search("Done|Failed", line) and time.time() < end:
            time.sleep(4)
            line = ask("jobs")["jobs"].split("\n")[-1]
        note("upgrade of a song another app made: " + line)
        if "did not allow" in line:
            raise AssertionError("the permission did not reach the download service")
    shot("upgrade-after")


def similar():
    songs()
    row = box(reach("^Blinding Lights$"))
    more = next(n for n in tree() if n.get("content-desc") == "More" and box(n)[1] < row[3] and box(n)[3] > row[1])
    hit(more)
    shot("song-menu")
    tap("^Similar songs$", pause=2)
    end = time.time() + 45
    while find("Popular by|Goes well|does not know|Could not reach") is None and time.time() < end:
        time.sleep(1)
    shot("similar")
    if find("Popular by|Goes well") is None:
        return note("similar songs: " + " | ".join(words()))
    popular = box(reach("^Popular by"))
    # One that is not on the phone, or it would simply play from there: those have a download button.
    button = next(n for n in tree() if n.get("content-desc") == "Download" and box(n)[1] > popular[3])
    middle = (box(button)[1] + box(button)[3]) // 2
    song = next(n for n in tree() if n.get("text") and box(n)[0] < W / 2 and abs(box(n)[1] - middle) < H * 0.03)
    print("   tapping", song.get("text"))
    hit(song, pause=3)
    shot("similar-starting")
    started = time.time()
    while (state := playback())[0] not in ("PLAYING", "3", "ERROR", "7") and time.time() - started < 60:
        time.sleep(2)
    shot("similar-playing")
    note(f"listening without downloading: {state} after {time.time() - started + 3:.0f} s")
    down(2)
    shot("similar-lower")


def downloader():
    screen("importer.ui.DownloaderActivity")
    see("^Search|Paste|YouTube")
    shot("downloader")
    hit(field())
    typed("blinding lights")
    sh("input keyevent 66")
    if wait("^Official songs$", 25) is None:
        note("no official songs: " + " | ".join(words()))
    shot("downloader-official")
    end = time.time() + 90
    while find("^Videos$|bot|error|Error") is None and time.time() < end:
        time.sleep(3)
    shot("downloader-results")
    down(2)
    shot("downloader-results-lower")
    launch()
    screen("importer.ui.DownloaderActivity")
    hit(max((n for n in tree() if n.get("clickable") == "true" and box(n)[3] < H * 0.14), key=lambda n: box(n)[2]))
    see("Album version instead of music video")
    shot("downloader-menu")
    back()


STEPS = [
    home, plays, heart, stats, wrapped, smart, measured, levels, headphones, podcasts, player, books, swap, upgrade, streams, similar, downloader,
]


def troubles():
    """What the app did wrong without falling over: hanging, or reading files where the screen is drawn."""
    log = adb("logcat", "-d", timeout=120)
    with open(WORK / "logcat.txt", "a", encoding="utf-8") as f:
        f.write(log)
    adb("logcat", "-c")
    found = [line[31:] for line in log.splitlines() if f"ANR in {PK}" in line]
    lines = [re.sub(r"^.{31}", "", line) for line in log.splitlines() if " StrictMode: " in line]
    for i, line in enumerate(lines):
        if "policy violation" in line and "UntaggedSocket" not in line:
            stack = []
            for below in lines[i + 1:]:
                if "\tat " not in below:
                    break
                stack.append(below)
            ours = next((s for s in stack if "gramophone.extras" in s), None)
            if ours:
                found.append(line.split("strictmode.")[-1] + " " + ours.strip())
    return list(dict.fromkeys(found))


class Web(SimpleHTTPRequestHandler):
    """Python's own web server, plus sending only a part of a file, which the player asks for."""

    asked = []

    def log_message(self, *_):
        pass

    def send_head(self):
        self.asked.append(self.path)
        part = re.fullmatch(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
        path = Path(self.translate_path(self.path))
        if not part or not path.is_file():
            return super().send_head()
        data = path.read_bytes()
        first, last = int(part[1]), min(int(part[2] or len(data) - 1), len(data) - 1)
        self.send_response(206)
        self.send_header("Content-Type", self.guess_type(str(path)))
        self.send_header("Content-Range", f"bytes {first}-{last}/{len(data)}")
        self.send_header("Content-Length", str(last + 1 - first))
        self.end_headers()
        return io.BytesIO(data[first:last + 1])


def main():
    prepare()
    web = ThreadingHTTPServer(("0.0.0.0", 8000), partial(Web, directory=str(WORK / "web")))
    web.handle_error = lambda *_: None  # yt-dlp hangs up as soon as it has seen what kind of file it is
    threading.Thread(target=web.serve_forever, daemon=True).start()
    launch()
    for step in STEPS:
        if ONLY and step.__name__ not in ONLY:
            continue
        print(f"== {step.__name__}", flush=True)
        started = time.time()
        try:
            step()
        except Exception as e:  # noqa: BLE001 - one broken screen must not hide the others
            failed.append(f"{step.__name__}: {type(e).__name__}: {e}")
            print("   FAILED:", e, "\n   on screen:", " | ".join(words()[:40]), flush=True)
            shot(f"FAILED-{step.__name__}")
        crash = sh(f"logcat -d -b crash | grep -A12 '{PK}'").strip()
        if crash:
            failed.append(f"{step.__name__}: the app crashed\n{crash[:1800]}")
            print(crash[:3000])
            adb("logcat", "-b", "crash", "-c")
        for trouble in troubles():
            failed.append(f"{step.__name__}: {trouble}")
            print("   FAILED:", trouble, flush=True)
        print(f"   {time.time() - started:.0f} s", flush=True)
        sh(f"am start -n {PK}/org.akanework.gramophone.ui.MainActivity --activity-clear-top")
    print(sh(f"dumpsys meminfo {PK} | grep -E 'TOTAL PSS|Native Heap|Dalvik Heap'"))
    print("\nNotes:", *notes, sep="\n  ")
    print("\nFailed:" if failed else "\nEverything passed.", *failed, sep="\n  ")
    sys.exit(bool(failed))


main()
