#!/usr/bin/env python3
"""Fake Xtream Codes provider for testing XtrmePlayer without a real account.

Data and behaviour are adapted from the Kodi add-on's tests/fake_server_adult.py
(chisht/plugin.video.xtreamcodes) so both projects are tested against the same cases:
adult groups ("FOR ADULTS 18+"), look-alikes that must NOT be hidden ("Adult Swim",
"Sexy Beast"), the provider's is_adult flag, multi-category channels, gzip bodies.

Run on a PC on the same network, then in the app use  http://<pc-ip>:8080 , any
username, password "p@ss":

    python3 tools/fake_provider.py                 # normal provider
    python3 tools/fake_provider.py --no-gzip       # plain bodies
    python3 tools/fake_provider.py --gzip-header   # honest Content-Encoding: gzip
    python3 tools/fake_provider.py --no-epg        # xmltv.php returns 404
    python3 tools/fake_provider.py --empty-epg     # xmltv.php returns an empty guide
    python3 tools/fake_provider.py --html          # API answers with an HTML page
    python3 tools/fake_provider.py --export DIR    # write JSON fixtures for the unit tests

Live streams (/live/<user>/<pass>/<id>.ts) are a generated test card with a clock and
the channel id, produced with ffmpeg if it is installed (otherwise they 404).
"""
import argparse, base64, gzip, json, os, shutil, subprocess, sys, threading, time, urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PASSWORD = "p@ss"
NOW = int(time.time()) // 3600 * 3600


def b64(s):
    return base64.b64encode(s.encode()).decode()


LIVE_CATEGORIES = [
    {"category_id": "1", "category_name": "News"},
    {"category_id": "2", "category_name": "Sports"},
    {"category_id": "3", "category_name": "FOR ADULTS 18+"},
    {"category_id": "4", "category_name": "Adult Swim"},  # cartoons: must stay visible
]
LIVE = [
    {"num": 1, "name": "News One", "stream_id": 101, "stream_icon": "", "epg_channel_id": "News1.uk", "category_id": "1", "tv_archive": 1, "tv_archive_duration": "3"},
    {"num": 2, "name": "Sport \"Max\"", "stream_id": 102, "stream_icon": "", "epg_channel_id": "sport.max", "category_ids": [1, 2], "category_id": "1"},
    {"num": 3, "name": "Hot XXX", "stream_id": 103, "stream_icon": "", "epg_channel_id": "", "category_id": "3"},
    {"num": 4, "name": "Cartoons", "stream_id": 104, "stream_icon": "", "epg_channel_id": "", "category_id": "4"},
    {"num": 5, "name": "Flagged", "stream_id": 105, "stream_icon": "", "epg_channel_id": "", "category_id": "1", "is_adult": "1"},
    {"num": 6, "name": "UK | News Two HD", "stream_id": 106, "stream_icon": "", "epg_channel_id": "", "category_id": "1"},
    {"num": 7, "name": "Sport Two", "stream_id": 107, "stream_icon": "", "epg_channel_id": "sport.two", "category_id": "2"},
]
# A long run of channels in their own group, so the key-stress test has a list that really scrolls.
LIVE += [{"num": 100 + i, "name": "Bulk %02d" % i, "stream_id": 1000 + i, "stream_icon": "", "epg_channel_id": "", "category_id": "9"} for i in range(1, 61)]
LIVE_CATEGORIES.append({"category_id": "9", "category_name": "Bulk"})
VOD_CATEGORIES = [{"category_id": "10", "category_name": "Action"}, {"category_id": "11", "category_name": "XXX Movies"}]
VOD = [
    {"name": "Beach Movie (2021)", "stream_id": 555, "stream_icon": "", "rating": "7.1", "container_extension": "mkv", "category_id": "10"},
    {"name": "Sexy Beast (2000)", "stream_id": 556, "container_extension": "mp4", "category_id": "10"},
    {"name": "Blue film", "stream_id": 557, "container_extension": "mp4", "category_id": "11"},
]
SERIES_CATEGORIES = [{"category_id": "20", "category_name": "Drama"}]
SERIES = [{"name": "Beach Show", "series_id": 77, "cover": "", "plot": "p", "rating": "8", "category_id": "20"}]
SERIES_INFO = {"info": {"name": "Beach Show", "plot": "A show about a beach", "genre": "Drama", "cast": "Cy Cast"}, "episodes": {"1": [
    {"id": "9001", "episode_num": 2, "title": "E2", "container_extension": "mp4", "season": 1, "info": {}},
    {"id": "9000", "episode_num": 1, "title": "E1", "container_extension": "mp4", "season": 1, "info": {}}]}}
ACCOUNT = {"user_info": {"username": "u", "auth": 1, "status": "Active", "exp_date": "1900000000",
                         "active_cons": "0", "max_connections": "2", "allowed_output_formats": ["ts", "m3u8"]},
           "server_info": {"timezone": "Europe/London"}}
# News Two has no epg_channel_id, so it can only be matched by display name; Sport Two has no
# guide data at all, so the app has to fall back to get_short_epg for it.
XMLTV_CHANNELS = ("News1.uk", "sport.max", "news2.uk")
XMLTV_NAMES = {"news2.uk": "News Two"}  # matched to "UK | News Two HD" by name only


def xmltv(base=None):
    base = base or NOW
    out = ['<?xml version="1.0" encoding="UTF-8"?><tv>']
    for ch in XMLTV_CHANNELS:
        out.append('<channel id="%s"><display-name>%s</display-name></channel>' % (ch, XMLTV_NAMES.get(ch, ch)))
        for h in range(-3, 24):
            s, e = base + h * 3600, base + h * 3600 + 3600
            out.append('<programme start="%s +0000" stop="%s +0000" channel="%s"><title>%s show %d</title><desc>Desc &amp; more</desc></programme>'
                       % (time.strftime('%Y%m%d%H%M%S', time.gmtime(s)), time.strftime('%Y%m%d%H%M%S', time.gmtime(e)), ch, ch, h))
    out.append('</tv>')
    return '\n'.join(out).encode()


def short_epg(stream_id):
    return {"epg_listings": [
        {"title": b64("Live now on %s" % stream_id), "description": b64("d"),
         "start_timestamp": str(NOW + h * 3600), "stop_timestamp": str(NOW + h * 3600 + 3600)} for h in range(0, 4)]}


# Live streams open right now. The account reports it as active_cons (like a real provider), and /_open returns it
# so a test can check the app never holds more streams than it should.
OPEN = 0
OPEN_LOCK = threading.Lock()


def account():
    out = json.loads(json.dumps(ACCOUNT))
    out["user_info"]["active_cons"] = str(OPEN)
    return out


def api(action, q):
    if not action:
        return account()
    table = {"get_live_categories": LIVE_CATEGORIES, "get_live_streams": LIVE, "get_vod_categories": VOD_CATEGORIES,
             "get_vod_streams": VOD, "get_series_categories": SERIES_CATEGORIES, "get_series": SERIES}
    if action in table:
        return table[action]
    if action == "get_series_info":
        return SERIES_INFO
    if action == "get_vod_info":
        return {"info": {"plot": "A quiet film about a beach", "cast": "Ann Actor, Bob Player", "director": "Dee Rector", "genre": "Drama",
                         "releasedate": "2021-06-01", "rating": "7.1", "duration": "01:40:00", "youtube_trailer": "abc123"},
                "movie_data": {"stream_id": 555}}
    if action == "get_short_epg":
        return short_epg(q.get("stream_id", ""))
    return []


OPTS = argparse.Namespace(no_gzip=False, gzip_header=False, no_epg=False, empty_epg=False, html=False)


class Handler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *a):
        sys.stderr.write("%s  UA=%r\n" % (fmt % a, self.headers.get('User-Agent')))

    def send(self, body, ctype='application/json', gz=False, code=200):
        if gz:
            body = gzip.compress(body)
        self.send_response(code)
        self.send_header('Content-Type', ctype)
        if gz and OPTS.gzip_header:
            self.send_header('Content-Encoding', 'gzip')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        u = urllib.parse.urlsplit(self.path)
        q = dict(urllib.parse.parse_qsl(u.query))
        if u.path.startswith('/live/'):
            return self.stream(u.path)
        if u.path == '/_open':
            return self.send(str(OPEN).encode(), 'text/plain')
        if u.path == '/xmltv.php':
            if OPTS.no_epg:
                return self.send(b'not found', 'text/plain', code=404)
            body = b'<?xml version="1.0"?><tv></tv>' if OPTS.empty_epg else xmltv()
            return self.send(body, 'application/xml', gz=not OPTS.no_gzip)
        if u.path != '/player_api.php':
            return self.send(b'not found', 'text/plain', code=404)
        if OPTS.html:
            return self.send(b'<html><body>Welcome to nginx!</body></html>', 'text/html')
        if q.get('password') != PASSWORD:
            return self.send(json.dumps({"user_info": {"auth": 0}}).encode())
        # gzip without a Content-Encoding header is how some panels really behave
        self.send(json.dumps(api(q.get('action'), q)).encode(), gz=not OPTS.no_gzip)

    def stream(self, path):
        ffmpeg = shutil.which('ffmpeg')
        if not ffmpeg:
            return self.send(b'ffmpeg not installed', 'text/plain', code=404)
        sid = os.path.splitext(path.rsplit('/', 1)[-1])[0]
        font = next((f for f in ("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
                                 "/usr/share/fonts/dejavu/DejaVuSans.ttf",
                                 "/usr/share/fonts/TTF/DejaVuSans.ttf") if os.path.exists(f)), None)
        vf = ("drawtext=fontfile=%s:text='Channel %s  %%{localtime}':x=20:y=20:fontsize=28:fontcolor=white:box=1:boxcolor=black@0.6"
              % (font, sid)) if font else "null"  # no font installed: plain test card
        cmd = [ffmpeg, '-loglevel', 'error', '-re', '-f', 'lavfi', '-i', 'testsrc2=size=640x360:rate=25',
               '-f', 'lavfi', '-i', 'sine=frequency=%d' % (300 + 40 * (int(sid) % 10) if sid.isdigit() else 440),
               '-vf', vf,
               '-c:v', 'libx264', '-preset', 'ultrafast', '-tune', 'zerolatency', '-c:a', 'aac', '-f', 'mpegts', '-']
        proc = subprocess.Popen(cmd, stdout=subprocess.PIPE)
        global OPEN
        with OPEN_LOCK:
            OPEN += 1
        try:
            self.send_response(200)
            self.send_header('Content-Type', 'video/mp2t')
            self.end_headers()
            while True:
                chunk = proc.stdout.read(8192)
                if not chunk:
                    break
                self.wfile.write(chunk)
        except (BrokenPipeError, ConnectionResetError):
            pass
        finally:
            proc.kill()
            with OPEN_LOCK:
                OPEN -= 1


def export(directory):
    os.makedirs(directory, exist_ok=True)
    files = {"account": ACCOUNT}
    for action in ("get_live_categories", "get_live_streams", "get_vod_categories", "get_vod_streams",
                   "get_series_categories", "get_series", "get_series_info"):
        files[action] = api(action, {})
    for name, data in files.items():
        with open(os.path.join(directory, name + '.json'), 'w') as f:
            json.dump(data, f, indent=1, sort_keys=True)
    # Fixed dates so the checked-in file does not change on every export; programmes run
    # for a day from this base and the importer keeps anything not older than 24h before "now".
    with open(os.path.join(directory, 'xmltv.xml'), 'wb') as f:
        f.write(xmltv(base=4102444800))  # 2100-01-01
    print("wrote", len(files) + 1, "files to", directory)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--host', default='0.0.0.0')
    ap.add_argument('--port', type=int, default=8080)
    for flag in ('no-gzip', 'gzip-header', 'no-epg', 'empty-epg', 'html'):
        ap.add_argument('--' + flag, action='store_true')
    ap.add_argument('--export', metavar='DIR')
    args = ap.parse_args()
    if args.export:
        return export(args.export)
    OPTS.__dict__.update({k: getattr(args, k) for k in vars(OPTS)})
    server = ThreadingHTTPServer((args.host, args.port), Handler)
    print("Fake provider on http://%s:%d  (password %r, ffmpeg %s)" % (
        args.host, args.port, PASSWORD, "found" if shutil.which('ffmpeg') else "missing - no live video"))
    server.serve_forever()


if __name__ == '__main__':
    main()
