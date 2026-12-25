#!/usr/bin/env python3
"""End-to-end test: drives the installed XtrmePlayer through an emulator against tools/fake_provider.py.

CI runs this inside an emulator (see .github/workflows/android.yml). Needs `adb` on PATH, the debug APK
installed, the fake provider listening on 0.0.0.0:8080 (the emulator reaches the host as 10.0.2.2) and its
request log in $PROVIDER_LOG. It checks what is actually on screen (uiautomator dump), what the player
asked the provider for, and that decoded video really reaches the display. Screenshots and screen dumps
go to ./e2e-out for the CI artifact.
"""
import os, re, subprocess, sys, time
import xml.etree.ElementTree as ET

PKG = "app.xtrmeplayer"
OUT = "e2e-out"
LOG = os.environ.get("PROVIDER_LOG", "provider.log")
os.makedirs(OUT, exist_ok=True)
failures = []
shot_no = 0


def adb(*args, check=True, text=True, timeout=60):
    return subprocess.run(["adb", *args], capture_output=True, text=text, check=check, timeout=timeout).stdout


def shell(*args, **kw):
    return adb("shell", *args, **kw)


def screenshot(name):
    global shot_no
    shot_no += 1
    path = os.path.join(OUT, "%02d-%s.png" % (shot_no, name))
    with open(path, "wb") as f:
        f.write(adb("exec-out", "screencap", "-p", text=False))
    return path


def dump():
    for _ in range(4):
        shell("uiautomator", "dump", "/sdcard/ui.xml", check=False)
        xml = adb("exec-out", "cat", "/sdcard/ui.xml", check=False)
        if xml.strip().startswith("<?xml"):
            return ET.fromstring(xml)
        time.sleep(1)
    return ET.fromstring("<hierarchy/>")


def nodes(root=None):
    return list((root if root is not None else dump()).iter("node"))


def texts(root=None):
    return [n.get("text", "") for n in nodes(root) if n.get("text")]


def rid(n):
    return n.get("resource-id", "").replace(PKG + ":id/", "")


def find(root, rid_=None, text=None, contains=None):
    for n in nodes(root):
        if rid_ and rid(n) != rid_:
            continue
        if text is not None and n.get("text") != text:
            continue
        if contains is not None and contains.lower() not in n.get("text", "").lower():
            continue
        return n
    return None


def center(n):
    l, t, r, b = map(int, re.findall(r"\d+", n.get("bounds")))
    return (l + r) // 2, (t + b) // 2


class Abort(Exception):
    pass


def tap(n):
    if n is None:
        raise Abort("tried to tap an element that is not on screen")
    x, y = center(n)
    shell("input", "tap", str(x), str(y))


def screen_size():
    m = re.search(r"(\d+)x(\d+)", shell("wm", "size", check=False))
    return (int(m.group(1)), int(m.group(2))) if m else (1920, 1080)


def hide_keyboard():
    """The soft keyboard covers the lower half of a TV-sized screen; BACK only dismisses it when it is up."""
    if "mInputShown=true" in shell("dumpsys", "input_method", check=False):
        key(4)
        time.sleep(0.7)


def describe(limit=70):
    """One line per visible element (id, text, bounds, clickable) - what a screenshot would have shown."""
    lines = []
    for n in nodes():
        if rid(n) or n.get("text"):
            lines.append("  %-18s %-34r %s%s" % (rid(n), n.get("text", "")[:34], n.get("bounds"), " click" if n.get("clickable") == "true" else ""))
    return "\n".join(lines[:limit])


def reveal(rid_, tries=6, text=None):
    """Find an element, scrolling the page until it comes into view (off-screen nodes are not in the dump).
    Scrolls down first, then back up, so it works wherever the page was left."""
    w, h = screen_size()
    for start, end in ((.75, .25), (.25, .75)):
        for _ in range(tries):
            root = dump()
            n = find(root, rid_)
            if n is None and text is not None:
                n = find(root, text=text)
            if n is not None:
                return n
            shell("input", "swipe", str(w // 2), str(int(h * start)), str(w // 2), str(int(h * end)), "300")
            time.sleep(0.6)
    return None


def key(code):
    shell("input", "keyevent", str(code))


def to_hub():
    """Press Back until the main menu shows (Back from every section returns to it)."""
    for _ in range(8):
        r = dump()
        if find(r, "hubLive") is not None:
            return r
        key(4)
        time.sleep(1.2)
    raise Abort("could not get back to the main menu")


def open_section(tile):
    tap(find(to_hub(), tile))
    time.sleep(1.5)


def show_groups():
    """Live TV: Left from the channel list shows the group list in its place."""
    key(184)  # the green key (KEYCODE_PROG_GREEN) opens the group list wherever the cursor is
    time.sleep(1.0)
    for _ in range(5):
        if find(dump(), "title", text="Sports") is not None:
            return
        key(21)
        time.sleep(0.8)
        if find(dump(), "title", text="Sports") is None:
            key(20)  # nothing had focus yet: this gives the list focus, then Left again
            time.sleep(0.5)


def wait_for(description, predicate, timeout=60, interval=1.5):
    end = time.time() + timeout
    last = None
    while time.time() < end:
        root = dump()
        last = predicate(root)
        # An ElementTree node with no children is falsy, so compare explicitly.
        if last is not None and last is not False:
            return root, last
        time.sleep(interval)
    return None, None


def check(name, ok, detail=""):
    print(("PASS  " if ok else "FAIL  ") + name + (("  -- " + detail) if detail and not ok else ""), flush=True)
    if not ok:
        failures.append(name)


def open_streams():
    """How many live streams the fake provider has open right now (-1 if it cannot be asked)."""
    import urllib.request
    try:
        return int(urllib.request.urlopen("http://127.0.0.1:8080/_open", timeout=5).read())
    except Exception:
        return -1


def provider_log():
    try:
        return open(LOG).read()
    except OSError:
        return ""


def diagnostics(title):
    """Evidence for a failed step: what the provider was asked for and what the app logged."""
    print("---- diagnostics: %s ----" % title)
    lines = [l for l in provider_log().splitlines() if "/live/" in l or "player_api" in l]
    print("provider requests (last 12):\n  " + "\n  ".join(lines[-12:]))
    out = shell("logcat", "-d", check=False)
    keep = [l for l in out.splitlines() if re.search(r"PlayerActivity|ExoPlayer|AndroidRuntime|FATAL", l, re.I) and "uiautomator" not in l]
    focus = [l.strip() for l in shell("dumpsys", "window", "displays", check=False).splitlines() if "mCurrentFocus" in l or "mFocusedApp" in l]
    print("window focus: " + " | ".join(focus[:3]))
    print("app log (last 25):\n  " + "\n  ".join(keep[-25:]))
    print("---- end diagnostics ----", flush=True)


def save_dump(name):
    with open(os.path.join(OUT, name + ".txt"), "w") as f:
        f.write("\n".join(texts()))


def video_brightness(path, crop=None):
    """Average luma of part of a screenshot, via ffmpeg; the test card is bright, black is ~16.
    `crop` is a uiautomator bounds string like "[10,20][300,200]"; by default the upper half of the screen."""
    if crop:
        l, t, r, b = map(int, re.findall(r"\d+", crop))
        region = "crop=%d:%d:%d:%d" % (r - l, b - t, l, t)
    else:
        region = "crop=iw:ih/2:0:0"
    r = subprocess.run(["ffmpeg", "-v", "info", "-i", path, "-vf", region + ",signalstats,metadata=print", "-f", "null", "-"],
                       capture_output=True, text=True)
    m = re.search(r"YAVG=([\d.]+)", r.stderr)
    return float(m.group(1)) if m else -1.0


def run():
    # ---------------------------------------------------------------- setup / login
    shell("settings", "put", "global", "window_animation_scale", "0", check=False)
    shell("settings", "put", "global", "transition_animation_scale", "0", check=False)
    shell("settings", "put", "global", "animator_duration_scale", "0", check=False)
    shell("pm", "grant", PKG, "android.permission.POST_NOTIFICATIONS", check=False)
    shell("am", "start", "-n", PKG + "/.ui.SetupActivity")
    root, _ = wait_for("setup screen", lambda r: find(r, "server"), 30)
    check("setup screen opens", root is not None)
    screenshot("setup")

    for field, value in (("server", "http://10.0.2.2:8080"), ("username", "u"), ("password", "p@ss")):
        tap(reveal(field))
        shell("input", "text", value.replace(" ", "%s"))
        hide_keyboard()
    shell("input", "keyevent", "111", check=False)  # dismiss IME if one showed
    screenshot("setup-filled")
    tap(reveal("connect", text="Save & connect"))

    root, _ = wait_for("main menu", lambda r: find(r, "hubLive"), 120)
    check("login succeeds and the main menu opens", root is not None, "; ".join(texts())[:300])
    def tile_width(n):
        l, t, r, b = map(int, re.findall(r"\d+", n.get("bounds")))
        return r - l
    tiles = ["hubLive", "hubGuide", "hubMovies", "hubSeries", "hubSearch", "hubRefresh", "hubSettings"]
    check("the main menu shows every section and fits on screen",
          root is not None and all(find(root, t) is not None and tile_width(find(root, t)) > 100 for t in tiles),
          "; ".join(t for t in tiles if root is None or find(root, t) is None))
    screenshot("main-menu")
    open_section("hubLive")
    root, _ = wait_for("home with channels", lambda r: find(r, "title", text="News One"), 120)
    check("Live TV opens with the channel list", root is not None, "; ".join(texts())[:300])
    time.sleep(3)  # let the guide import and the status line settle
    root = dump()
    screenshot("home")
    save_dump("home")
    seen = texts(root)

    # Channels with a catch-up archive say so in the list, with the number of days (News One has 3 in the fake provider).
    root = dump()
    badges = [n.get("text", "") for n in nodes(root) if rid(n) == "catchup" and n.get("text")]
    check("channels with catch-up show a badge with the number of days", any("3d" in b for b in badges), "badges: %s" % badges)

    # ---------------------------------------------------------------- Right from the channel list opens the programme list
    tap(find(dump(), "title", text="News One"))
    time.sleep(1.5)
    # A tap leaves the screen in touch mode: the first arrow key only gives the list focus. Move down and back up
    # first (as a D-pad device, like a real remote), then press Right.
    # (The list wraps around now, so walk Down until the cursor is on News One rather than pressing Up.)
    def on_news_one():
        node = next((n for n in nodes(dump()) if n.get("focused") == "true"), None)
        return node is not None and any(d.get("text") == "News One" for d in node.iter())
    for _ in range(70):
        shell("input", "dpad", "keyevent", "20", check=False)
        time.sleep(0.4)
        if on_news_one(): break
    shell("input", "dpad", "keyevent", "22", check=False)  # RIGHT
    root, _ = wait_for("programme list", lambda r: find(r, "time") is not None and find(r, "detailTitle") is None, 15)
    check("Right from the channel list opens the programme list (replays and what is next)", root is not None, "; ".join(texts())[:250])
    # Up on the first programme stays in the list (it used to jump to a channel row).
    for _ in range(12):
        shell("input", "dpad", "keyevent", "19", check=False)
        time.sleep(0.3)
    time.sleep(0.8)
    check("Up past the first programme stays in the programme list", find(dump(), "time") is not None and find(dump(), "detailTitle") is None, "; ".join(texts())[:200])
    shell("input", "dpad", "keyevent", "21", check=False)  # LEFT
    root, _ = wait_for("details again", lambda r: find(r, "detailTitle") is not None, 10)
    check("Left closes the programme list and shows the details again", root is not None, "; ".join(texts())[:250])
    # ... and the cursor is back on the channel it came from (News One), not on a row level with the programme list.
    time.sleep(1.5)
    focused = next((n for n in nodes(dump()) if n.get("focused") == "true"), None)
    names = [d.get("text", "") for d in focused.iter()] if focused is not None else []
    check("closing the programme list returns the cursor to the channel it came from", "News One" in names, "focused row: %s" % names[:3])

    # ---------------------------------------------------------------- adult hiding (the add-on's rules)
    check("adult channels are hidden by default", "Hot XXX" not in seen and "Flagged" not in seen)
    # The group list is not a permanent column in Live TV any more: the Live TV tab shows it in place of the channel list.
    show_groups()
    groups = texts(dump())
    check("the Live TV tab shows the group list", "Sports" in groups and "News" in groups, "; ".join(groups)[:300])
    check("adult group is not listed", not any("ADULTS" in t for t in groups))
    # "Adult Swim" is a group of cartoons: its channel is listed and the group itself is not mistaken for adult.
    # Back from the group list leaves Live TV for the main menu (it used to go back to the channel list first).
    key(4)
    root, _ = wait_for("main menu from the group list", lambda r: find(r, "hubLive") is not None, 10)
    check("Back from the group list goes to the main menu", root is not None, "; ".join(texts())[:200])
    open_section("hubLive")
    show_groups()
    check("'Adult Swim' cartoons are NOT treated as adult", "Cartoons" in seen and "Adult Swim" in groups, "channels: %s; groups: %s" % ("Cartoons" in seen, "; ".join(groups)[:200]))

    # ---------------------------------------------------------------- fast keys in the channel list
    # Reported on a real TV: fast Up/Down in Live TV sometimes jumped the cursor to a tab or to Search/Refresh/Settings.
    # Give the list focus, then fire bursts of key presses and check the cursor is still on a channel row every time.
    chrome = {"hubLive", "hubGuide", "hubMovies", "hubSeries", "hubSearch", "hubRefresh", "hubSettings"}

    def focused_row(r):
        for n in nodes(r):
            if n.get("focused") == "true":
                return n
        return None

    root, _ = wait_for("Bulk group", lambda r: find(r, "title", text="Bulk"), 20)
    tap(find(root, "title", text="Bulk"))
    root, _ = wait_for("Bulk channels", lambda r: find(r, "title", text="Bulk 01"), 20)
    tap(find(root, "title", text="Bulk 01"))
    time.sleep(1.5)
    sequence = [("20", 30), ("19", 12), ("20", 30), ("19", 20), ("20", 25), ("19", 8)]
    lost = []
    for code, count in sequence:
        shell("input", "keyevent", *([code] * count))
        time.sleep(1.0)
        node = focused_row(dump())
        names = [d.get("text", "") for d in node.iter()] if node is not None else []
        where = rid(node) if node is not None else "nothing"
        on_row = any(t.startswith("Bulk") for t in names)
        if where in chrome or not on_row:
            lost.append("%s x%s -> focus on %s %s" % ("down" if code == "20" else "up", count, where, names[:3]))
    check("fast Up/Down keeps the cursor in the channel list (never jumps to a tab or Search)", not lost, "; ".join(lost))
    screenshot("fast-keys")
    # Show the group list again, as the rest of the run expects.
    show_groups()

    # ---------------------------------------------------------------- guide status and now/next
    check("now/next shown for a channel matched by guide id", any("news1.uk show" in t.lower() for t in seen))
    check("now/next shown for a channel matched only by name", any("news2.uk show" in t.lower() for t in seen))
    # Sport Two is the only channel in "Sports" and the XMLTV has nothing for it.
    tap(find(dump(), "title", text="Sports"))
    root, _ = wait_for("provider fallback", lambda r: any("Live now on 107" in t for t in texts(r)), 30)
    check("channel with no guide data falls back to the provider's own listing", root is not None, "; ".join(texts())[:300])
    screenshot("home-sports-fallback")

    # ---------------------------------------------------------------- zapping stays in the group
    show_groups()  # groups are hidden again after choosing one
    time.sleep(1.5)
    tap(find(dump(), "title", text="News"))
    time.sleep(2)
    root = dump()
    names = [n.get("text") for n in nodes(root) if rid(n) == "title" and n.get("text")]
    check("choosing the News group lists only its channels", "News One" in names and "Cartoons" not in names, str(names))
    # Up from the first channel wraps to the last, and Down from the last wraps back (like the full-screen player).
    def focused_names():
        node = next((n for n in nodes(dump()) if n.get("focused") == "true"), None)
        return [d.get("text", "") for d in node.iter()] if node is not None else []
    shell("input", "dpad", "keyevent", "20", check=False)  # a tap leaves touch mode: this arrow only focuses the first row
    time.sleep(1)
    shell("input", "dpad", "keyevent", "19", check=False)  # UP from the first channel
    time.sleep(1.5)
    up_names = focused_names()
    check("Up from the first channel in the list goes to the last", any("News Two" in t for t in up_names), "focused: %s" % up_names[:3])
    shell("input", "dpad", "keyevent", "20", check=False)  # DOWN from the last channel
    time.sleep(1.5)
    down_names = focused_names()
    check("Down from the last channel goes back to the first", "News One" in down_names, "focused: %s" % down_names[:3])
    # First OK on a channel plays it in the mini player beside the list; OK again goes full screen.
    tap(find(root, "title", text="News One"))
    end = time.time() + 25
    while time.time() < end and "/live/u/p%40ss/101.ts" not in provider_log():
        time.sleep(1)
    time.sleep(6)
    root = dump()
    frame = find(root, "miniFrame")
    mini_shot = screenshot("mini-player")
    mini_luma = video_brightness(mini_shot, crop=frame.get("bounds") if frame is not None else None)
    check("the mini player plays live video beside the channel list",
          "/live/u/p%40ss/101.ts" in provider_log() and mini_luma > 40, "mean luma %.1f, frame %s" % (mini_luma, frame is not None))
    check("the selected channel's schedule is shown beside the mini player", any("News1.uk show" in t for t in texts(root)))
    check("one stream is open while the preview plays", open_streams() == 1, "open streams: %s" % open_streams())
    tap(find(root, "title", text="News One"))
    root, _ = wait_for("player", lambda r: find(r, "playerView"), 30)
    check("pressing OK on the playing channel goes full screen", root is not None)
    time.sleep(6)
    check("one stream is open after the preview hands over to full screen (no leftover connection)", open_streams() == 1, "open streams: %s" % open_streams())
    shot = screenshot("player-101")
    brightness = video_brightness(shot)
    check("video is decoded and drawn on screen", brightness > 40, "mean luma %.1f" % brightness)
    def zapped_to_106():
        return "/live/u/p%40ss/106.ts" in provider_log()

    def wait_zap(seconds):
        end = time.time() + seconds
        while time.time() < end and not zapped_to_106():
            time.sleep(1)
        return zapped_to_106()

    # 1. `input keyevent` injects a *keyboard-only* source. Informational: a real remote's arrow keys normally
    #    carry both keyboard and D-pad sources, which is what step 2 sends.
    key(19)
    by_keyboard = wait_zap(8)
    print("info  UP injected as a keyboard-only source zapped to 106: %s" % by_keyboard)
    if not by_keyboard:
        diagnostics("keyboard-source UP did not request channel 106")
        # 2. the arrow key as a D-pad device sends it
        shell("input", "dpad", "keyevent", "19", check=False)
        wait_zap(20)
    zapped = zapped_to_106()
    check("channel up from the first channel wraps to the last channel of the SAME group (106, not an earlier/adult one)", zapped)
    if not zapped:
        diagnostics("channel up did not request channel 106")
        key(166)  # KEYCODE_CHANNEL_UP
        print("info  CHANNEL_UP zapped to 106: %s" % wait_zap(12))
    overlay = find(dump(), "channelTitle")
    print("info  overlay text: %s" % (overlay.get("text") if overlay is not None else "(already hidden)"))
    screenshot("player-106")
    time.sleep(4)
    log = provider_log()
    check("player requested channel 101 and 106", "/live/u/p%40ss/101.ts" in log and "/live/u/p%40ss/106.ts" in log)
    bad = [i for i in ("103", "105", "104", "107") if f"/live/u/p%40ss/{i}.ts" in log]
    check("player never requested an adult (or out-of-group) channel", not bad, str(bad))
    resumed = shell("dumpsys", "activity", "activities", check=False)
    check("player activity is on screen", "PlayerActivity" in resumed)
    # The subtitles button opens the options menu, which starts with the subtitle and audio choices (the test stream has no
    # subtitle track, so subtitles say Off) and also has the channel entries and the fixed Settings / Back to main menu.
    key(175)  # KEYCODE_CAPTIONS
    root, _ = wait_for("options menu with subtitles", lambda r: find(r, None, contains="Subtitles: Off") is not None, 10)
    check("the subtitles button opens the options menu with the subtitle and audio entries", root is not None and
          any("favourite" in t.lower() for t in texts(root)) and any(t == "Back to main menu" for t in texts(root)), "; ".join(texts())[:250])
    key(4)  # closes the menu, not the player
    time.sleep(1)
    def leave_full_screen():
        # The first Back only removes the channel bar when it is showing; a second one leaves full screen.
        key(4)
        time.sleep(1.2)
        if find(dump(), "playerView") is not None:
            key(4)
    leave_full_screen()  # back
    time.sleep(1)

    # ---------------------------------------------------------------- the sequence that showed "2 of 2" on a real TV
    # Full screen, Back, Down, OK, OK: the connection count must stay at one stream the whole way.
    def dpad(code):
        shell("input", "dpad", "keyevent", str(code), check=False)
    # The Back that left full screen was pressed just above; the stream should have gone back to the preview.
    root, _ = wait_for("back on Live TV", lambda r: find(r, "miniFrame") is not None, 15)
    time.sleep(3)
    check("Back from full screen leaves one stream open", open_streams() == 1, "open streams: %s" % open_streams())
    dpad(20)
    time.sleep(1)
    dpad(23)
    time.sleep(5)
    check("choosing another channel keeps one stream open", open_streams() == 1, "open streams: %s" % open_streams())
    dpad(23)
    root, _ = wait_for("full screen again", lambda r: find(r, "playerView"), 20)
    time.sleep(6)
    check("OK on it again goes full screen with one stream open", root is not None and open_streams() == 1,
          "player: %s, open streams: %s" % (root is not None, open_streams()))
    # Pausing live TV: the stream stays open while it is paused, and carries on without being asked for again.
    asked = provider_log().count("/live/")
    key(127)  # KEYCODE_MEDIA_PAUSE
    time.sleep(12)
    check("live TV stays connected while it is paused", open_streams() == 1, "open streams: %s" % open_streams())
    key(126)  # KEYCODE_MEDIA_PLAY
    time.sleep(5)
    check("live TV carries on after a pause without starting over", provider_log().count("/live/") == asked and open_streams() == 1,
          "requests before %d, after %d; open streams %s" % (asked, provider_log().count("/live/"), open_streams()))
    brightness = video_brightness(screenshot("player-after-pause"))
    check("video is on screen after the pause", brightness > 40, "mean luma %.1f" % brightness)
    leave_full_screen()
    time.sleep(2)

    # ---------------------------------------------------------------- guide screen (grid + mini player)
    # The guide opens on the channel played last, not on the first channel of the group: play the last one (News Two).
    open_section("hubLive")
    show_groups()
    tap(find(dump(), "title", text="News"))
    root, _ = wait_for("News channels", lambda r: find(r, "title", text="UK | News Two HD") is not None, 15)
    tap(find(root, "title", text="UK | News Two HD"))
    time.sleep(2)
    open_section("hubGuide")
    root, _ = wait_for("guide on the last played channel", lambda r: find(r, "guideTime", contains="News Two") is not None, 25)
    check("the TV guide opens on the channel that was played last, not the first of the group", root is not None, "; ".join(texts())[:250])
    # The rest of the guide steps start from News One.
    open_section("hubLive")
    show_groups()
    tap(find(dump(), "title", text="News"))
    root, _ = wait_for("News channels", lambda r: find(r, "title", text="News One") is not None, 15)
    tap(find(root, "title", text="News One"))
    time.sleep(2)
    open_section("hubGuide")
    root, _ = wait_for("guide", lambda r: find(r, "guideTime", contains="News One") is not None and find(r, "guideTitle", contains="show") is not None, 25)
    check("guide opens on the channel that was played last, with its current programme", root is not None, "; ".join(texts())[:300])
    screenshot("guide")
    save_dump("guide")
    group_button = find(root, "groupButton") if root is not None else None
    check("guide opens in the group that was being browsed (News), not the whole lineup",
          group_button is not None and "News" in group_button.get("text", ""), group_button.get("text", "") if group_button is not None else "no group button")
    # moving around the grid
    key(20)  # DOWN: next channel
    root, _ = wait_for("next channel", lambda r: find(r, "guideTime", contains="Sport") is not None, 15)
    check("moving down the grid selects the next channel", root is not None, "; ".join(texts())[:300])
    before = find(root, "guideTitle").get("text") if root is not None and find(root, "guideTitle") is not None else ""
    key(22)  # RIGHT: next programme
    root, _ = wait_for("next programme", lambda r: find(r, "guideTitle") is not None and find(r, "guideTitle").get("text") != before, 15)
    check("moving right selects the next programme", root is not None, before)
    key(21)  # LEFT: back to the programme that is on now
    time.sleep(1.5)
    key(23)  # OK on a programme that is on now: plays that channel in the mini player
    end = time.time() + 25
    while time.time() < end and "/live/u/p%40ss/102.ts" not in provider_log():
        time.sleep(1)
    time.sleep(6)
    root = dump()
    mini_frame = find(root, "guideMiniFrame")
    guide_shot = screenshot("guide-mini-player")
    guide_luma = video_brightness(guide_shot, crop=mini_frame.get("bounds") if mini_frame is not None else None)
    check("OK on a programme plays its channel in the guide's mini player",
          "/live/u/p%40ss/102.ts" in provider_log() and guide_luma > 40, "mean luma %.1f, frame %s" % (guide_luma, mini_frame is not None))
    # Left at the start of a row no longer opens the group list (Left is kept for catch-up); the Group button does.
    for _ in range(4):
        key(21)
        time.sleep(0.5)
    root = dump()
    check("pressing left at the start of the row does not open the group list", find(root, "title", text="Sports") is None, "; ".join(texts(root))[:200])
    tap(find(root, "groupButton"))
    root, _ = wait_for("group list", lambda r: find(r, "title", text="Sports") is not None, 10)
    check("the Group button opens the group list", root is not None, "; ".join(texts())[:200])
    screenshot("guide-groups")
    tap(find(root, "title", text="Sports"))
    root, _ = wait_for("sport two row", lambda r: find(r, "guideTitle", contains="Live now on 107") is not None, 25)
    check("guide shows the provider's listing for a channel with no XMLTV data", root is not None, "; ".join(texts())[:300])
    screenshot("guide-provider-listing")
    key(4)
    time.sleep(1)

    # ---------------------------------------------------------------- movies and series
    # Reported on a real TV: movie groups were listed but opening one showed nothing, and there was no series.
    open_section("hubMovies")
    root, _ = wait_for("movie groups", lambda r: find(r, "title", text="Action"), 20)
    check("movie groups are listed", root is not None, "; ".join(texts())[:300])
    if root is not None:
        tap(find(root, "title", text="Action"))
        root, _ = wait_for("movies", lambda r: find(r, "title", text="Beach Movie (2021)") is not None, 20)
        check("opening a movie group lists its movies", root is not None, "; ".join(texts())[:300])
        shown = texts(root) if root is not None else []
        check("a film called 'Sexy Beast' is not treated as adult", "Sexy Beast (2000)" in shown)
        check("movies in an adult group stay hidden", "Blue film" not in shown)
        screenshot("movies")
        # A movie opens its details page first: plot, cast, and the Play and Trailer buttons.
        tap(find(root, "title", text="Beach Movie (2021)"))
        root, _ = wait_for("movie details", lambda r: find(r, "detailsPlot", contains="quiet film about a beach") is not None, 20)
        check("a movie opens a details page with the provider's plot", root is not None, "; ".join(texts())[:300])
        if root is not None:
            check("the details page has Play and Trailer buttons and the cast",
                  find(root, "playButton") is not None and find(root, "trailerButton") is not None and find(root, "detailsPeople", contains="Ann Actor") is not None,
                  "; ".join(texts(root))[:300])
            screenshot("movie-details")
        key(4)  # Back from the details page to the movie list
        time.sleep(1)
    key(4)  # Back from Movies returns to the main menu
    root, _ = wait_for("main menu after Movies", lambda r: find(r, "hubLive"), 10)
    check("Back from a section returns to the main menu", root is not None, "; ".join(texts())[:200])
    open_section("hubSeries")
    root, _ = wait_for("series", lambda r: find(r, "title", text="Beach Show"), 20)
    check("series are listed", root is not None, "; ".join(texts())[:300])
    screenshot("series")

    # ---------------------------------------------------------------- search
    def clear_query():
        tap(find(dump(), "query"))
        key(123)  # move to end
        shell("input", "keyevent", *(["67"] * 24))  # backspace

    open_section("hubSearch")
    root, _ = wait_for("search screen", lambda r: find(r, "query"), 15)
    check("search screen opens", root is not None)
    tap(find(root, "query"))
    shell("input", "text", "news")
    # Only channels match "news", so the Channels list opens straight away (with its heading).
    root, _ = wait_for("channel hit", lambda r: find(r, "resultTitle", contains="News One") is not None, 20)
    check("searching 'news' finds channels", root is not None, "; ".join(texts())[:300])
    screenshot("search-channels")
    clear_query()
    shell("input", "text", "beach")
    root, _ = wait_for("movie and series sections", lambda r: find(r, "resultTitle", contains="Movies (") is not None and find(r, "resultTitle", contains="Series (") is not None, 20)
    check("searching 'beach' lists Movies and Series sections", root is not None, "; ".join(texts())[:300])
    hide_keyboard()
    time.sleep(1)
    tap(find(dump(), "resultTitle", contains="Movies ("))
    root, _ = wait_for("movie hit", lambda r: find(r, "resultTitle", contains="Beach Movie") is not None, 20)
    check("the Movies section lists the movie", root is not None, "; ".join(texts())[:300])
    key(4)
    root, _ = wait_for("back to sections", lambda r: find(r, "resultTitle", contains="Series (") is not None, 10)
    tap(find(root, "resultTitle", contains="Series ("))
    root, _ = wait_for("series hit", lambda r: find(r, "resultTitle", contains="Beach Show") is not None, 20)
    check("the Series section lists the series", root is not None, "; ".join(texts())[:300])
    clear_query()
    shell("input", "text", "xxx")
    time.sleep(3)
    check("search never lists adult channels", find(dump(), "resultTitle", contains="Hot XXX") is None)
    # programme search in the TV guide
    # Switch to the guide search and make sure the tab really is selected before typing (a tap can land while the
    # keyboard is still animating away; a wrong mode would silently search movies instead of programmes).
    for _ in range(4):
        hide_keyboard()
        tap(find(dump(), "searchGuide"))
        time.sleep(1.5)
        pill = find(dump(), "searchGuide")
        if pill is not None and pill.get("selected") == "true":
            break
    pill = find(dump(), "searchGuide")
    check("the TV guide search tab is selected", pill is not None and pill.get("selected") == "true",
          "pill: %s" % (pill.attrib if pill is not None else None))
    clear_query()
    shell("input", "text", "show")
    root, _ = wait_for("programme hits", lambda r: find(r, "resultTitle", contains="On now") is not None, 25)
    check("guide search lists programmes that are on now", root is not None, "; ".join(texts())[:300])
    check("guide search lists programmes coming up (the Future section)", root is not None and find(root, "resultTitle", contains="Future") is not None or
          any("Future" in t for t in texts()))
    screenshot("search-guide")
    hide_keyboard()
    key(4)
    time.sleep(1)

    # ---------------------------------------------------------------- settings: adult toggle
    open_section("hubSettings")
    root, _ = wait_for("settings", lambda r: find(r, "server"), 15)
    screenshot("settings")
    info = reveal("syncInfo")
    status = info.get("text", "") if info is not None else ""
    check("settings reports the guide: 81 programmes and 3 matched channels (of 67)", "Guide: 81 programmes, 3 of 67 channels matched" in status, status)
    # Choices are lists to pick from, not buttons that step through values.
    tap(reveal("startIn"))
    root, _ = wait_for("start-screen choices", lambda r: find(r, None, text="Live TV") is not None, 10)
    check("'Open the app on' opens a list of choices", root is not None, "; ".join(texts())[:200])
    if root is not None:
        tap(find(root, None, text="Live TV"))
        time.sleep(1)
        button = reveal("startIn")
        check("choosing Live TV changes the setting", button is not None and "Live TV" in button.get("text", ""), button.get("text", "") if button is not None else "")
        tap(button)
        root, _ = wait_for("start-screen choices again", lambda r: find(r, None, text="The main menu") is not None, 10)
        if root is not None:
            tap(find(root, None, text="The main menu"))
            time.sleep(1)
    tap(reveal("previewDelay"))
    root, _ = wait_for("delay choices", lambda r: find(r, None, text="8 seconds") is not None, 10)
    check("'Wait before playing' opens a list of choices", root is not None, "; ".join(texts())[:200])
    if root is not None:
        tap(find(root, None, text="8 seconds"))
        time.sleep(1)
        button = reveal("previewDelay")
        check("choosing 8 seconds changes the setting", button is not None and "8 s" in button.get("text", ""), button.get("text", "") if button is not None else "")
    check("settings shows the problem report section", reveal("problemReport") is not None)
    # Android only updates an app in place when it is signed with the same key. The key in the repository must be
    # the one on the installed build, or every release would need an uninstall first.
    expected = ""
    try:
        listing = subprocess.run(["keytool", "-list", "-v", "-keystore", "app/debug.keystore", "-storepass", "android"],
                                 capture_output=True, text=True).stdout
        m = re.search(r"SHA256:\s*((?:[0-9A-F]{2}:){7})", listing)
        expected = m.group(1).rstrip(":") if m else ""
    except Exception:
        pass
    build = reveal("buildInfo")
    info_text = build.get("text", "") if build is not None else ""
    print("info  build line: %s  (expected key %s)" % (info_text, expected))
    check("the installed build is signed with the repository's fixed key (so updates install in place)",
          bool(expected) and ("signing key " + expected) in info_text, info_text)
    tap(reveal("hideAdult"))
    time.sleep(1)
    screenshot("settings-toggled")
    tap(reveal("close"))
    # The News group is still selected from the zapping test, so open the group list and look for the adult group that should now be listed.
    open_section("hubLive")
    show_groups()
    root, _ = wait_for("adult group listed", lambda r: find(r, "title", contains="ADULTS"), 30)
    check("turning the setting off lists the adult group again", root is not None, "; ".join(texts())[:300])
    if root is not None:
        tap(find(root, "title", contains="ADULTS"))
        root, _ = wait_for("adult channel listed", lambda r: "Hot XXX" in texts(r), 20)
        check("and its channels", root is not None, "; ".join(texts())[:300])
    screenshot("home-adult-shown")
    # ---------------------------------------------------------------- a second provider
    open_section("hubSettings")
    wait_for("settings again", lambda r: find(r, "server"), 15)
    tap(reveal("providers"))
    root, _ = wait_for("providers screen", lambda r: find(r, "resultTitle", contains="Add a provider"), 15)
    check("the providers screen lists the current provider and Add", root is not None and find(root, "resultTitle", contains="Provider 1") is not None,
          "; ".join(texts())[:200])
    tap(find(root, "resultTitle", contains="Add a provider"))
    root, _ = wait_for("add-provider form", lambda r: find(r, "providerName"), 15)
    tap(find(root, "providerName"))
    shell("input", "text", "Second")
    hide_keyboard()
    for field, value in (("server", "http://10.0.2.2:8080"), ("username", "u"), ("password", "p@ss")):
        tap(reveal(field))
        shell("input", "text", value.replace(" ", "%s"))
        hide_keyboard()
    tap(reveal("connect", text="Save & connect"))
    root, _ = wait_for("main menu with the provider tile", lambda r: find(r, "hubProvider") is not None, 90)
    check("a second provider adds a Provider tile to the main menu and switches to it",
          root is not None and "Second" in find(root, "hubProvider").get("text", ""), "; ".join(texts())[:200])
    screenshot("two-providers")
    tap(find(root, "hubProvider"))
    root, _ = wait_for("provider picker", lambda r: find(r, None, contains="Provider 1") is not None, 10)
    check("the provider tile opens a list of providers", root is not None, "; ".join(texts())[:200])
    if root is not None:
        tap(find(root, None, contains="Provider 1"))
        root, _ = wait_for("back on Provider 1", lambda r: find(r, "hubProvider") is not None and "Provider 1" in find(r, "hubProvider").get("text", ""), 60)
        check("choosing Provider 1 switches back to it", root is not None, "; ".join(texts())[:200])
    # ---------------------------------------------------------------- colour skins
    open_section("hubSettings")
    wait_for("settings for skins", lambda r: find(r, "server"), 15)
    tap(reveal("skinButton"))
    root, _ = wait_for("skin choices", lambda r: find(r, None, contains="Ocean") is not None, 10)
    check("'Colour skin' opens a list of skins", root is not None, "; ".join(texts())[:200])
    screenshot("skin-choices")
    if root is not None:
        tap(find(root, None, contains="Ocean"))
        root, _ = wait_for("main menu in the new skin", lambda r: find(r, "hubLive"), 15)
        check("choosing a skin restarts on the main menu", root is not None)
        screenshot("skin-ocean-menu")
        open_section("hubSettings")
        wait_for("settings again", lambda r: find(r, "server"), 15)
        screenshot("skin-ocean-settings")
        tap(reveal("skinButton"))
        root, _ = wait_for("skin choices again", lambda r: find(r, None, contains="Midnight") is not None, 10)
        if root is not None:
            tap(find(root, None, contains="Midnight"))
            wait_for("main menu back in Midnight", lambda r: find(r, "hubLive"), 15)

    # ---------------------------------------------------------------- leaving the app asks first
    def resumed():
        out = shell("dumpsys", "activity", "activities", check=False)
        return " | ".join(l.strip() for l in out.splitlines() if "ResumedActivity" in l)[:200]
    to_hub()
    key(4)
    time.sleep(1.2)
    now_resumed = resumed()
    check("one Back on the main menu does not exit the app", PKG in now_resumed, now_resumed)
    key(4)
    time.sleep(2)
    now_resumed = resumed()
    check("a second Back on the main menu exits", PKG not in now_resumed, now_resumed)
    crashes = [l for l in shell("logcat", "-d", "-b", "crash", check=False).splitlines() if PKG in l]
    check("app did not crash", not crashes, "\n".join(crashes[:5]))
    with open(os.path.join(OUT, "logcat.txt"), "w") as f:
        f.write(shell("logcat", "-d", check=False))


try:
    run()
except Abort as e:
    check("script reached every screen", False, str(e))
    try:
        screenshot("aborted")
        save_dump("aborted")
        print("screen at abort:\n" + describe())
    except Exception:
        pass
except Exception as e:  # keep the artifact useful whatever goes wrong
    check("script ran to the end", False, repr(e))

print("\n%d check(s) failed" % len(failures) if failures else "\nall checks passed")
sys.exit(1 if failures else 0)
