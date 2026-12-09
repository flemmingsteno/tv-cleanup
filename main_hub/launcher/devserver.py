#!/usr/bin/env python3
"""Local dev server for the launcher mockup.

Serves index.html and a small wallpaper API (like Projectivy's wallpaper source):
  GET /api/wallpapers?source=bing                 -> Bing photo of the day archive (no key needed)
  GET /api/wallpapers?source=reddit&subs=A,B&sort=top-week
                                                  -> Reddit via the official OAuth API (needs a client id)
  GET /api/wallpapers?source=wikimedia             -> Wikimedia picture of the day (30 days) + ~900 featured nature photos
  GET /api/wallpapers?source=mix                   -> Bing + Wikimedia (default)
  GET /api/wallpapers?source=both&subs=...         -> Bing + Reddit

Reddit setup (one time): create an "installed app" at https://www.reddit.com/prefs/apps
and save its client id in ~/.config/tv-launcher/reddit.json as {"client_id": "..."}.
An existing "script" or "web app" also works: add its secret as "client_secret".

Run:  python3 devserver.py   then open http://localhost:8765/
"""
import json
import os
import re
import random
import time
import urllib.parse
import urllib.request
import uuid
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
PORT = 8765
UA = "linux:parents-tv-launcher-mockup:0.1"
CONF = os.path.expanduser("~/.config/tv-launcher/reddit.json")
CACHE_SECONDS = 3600
_cache = {}


def http_json(url, headers=None, data=None):
    if "wikimedia.org" in url:
        time.sleep(0.5)  # be polite: Wikimedia rate-limits bursts (HTTP 429)
    req = urllib.request.Request(url, data=data, headers={"User-Agent": UA, **(headers or {})})
    with urllib.request.urlopen(req, timeout=15) as r:
        return json.load(r)


def cached(key, fn, ttl=CACHE_SECONDS):
    hit = _cache.get(key)
    if hit and time.time() - hit[0] < ttl:
        return hit[1]
    val = fn()
    _cache[key] = (time.time(), val)
    return val


# ---------- Bing ----------
def bing():
    out = []
    for idx in (0, 8):  # the archive gives 8 per call; two calls = last ~16 days
        d = http_json(f"https://www.bing.com/HPImageArchive.aspx?format=js&idx={idx}&n=8&mkt=da-DK")
        for i in d.get("images", []):
            title, _, credit = i.get("copyright", "").partition(" (©")
            out.append({
                "url": "https://www.bing.com" + i["urlbase"] + "_UHD.jpg",
                "title": title.strip(),
                "credit": ("© " + credit.rstrip(")").strip()) if credit else "",
                "source": "Bing",
            })
    return out


# ---------- Google's live background collections (the ones Chrome's new-tab page "Refresh daily" uses) ----------
# Same request format as Chromium (ntp_background_service): POST a small protobuf, get a protobuf back.
# Google adds/replaces photos over time. Known ids: landscape, underwater (Seascapes), city, art, abstract.
GOOGLE_COLLECTIONS = ["landscape", "underwater"]


def _pb_varint(b, i):
    r = s = 0
    while True:
        c = b[i]; i += 1; r |= (c & 0x7F) << s; s += 7
        if c < 0x80:
            return r, i


def _pb_parse(b):
    i, out = 0, []
    while i < len(b):
        k, i = _pb_varint(b, i)
        f, t = k >> 3, k & 7
        if t == 0:
            v, i = _pb_varint(b, i)
        elif t == 2:
            n, i = _pb_varint(b, i); v = b[i:i + n]; i += n
        elif t == 1:
            v = b[i:i + 8]; i += 8
        elif t == 5:
            v = b[i:i + 4]; i += 4
        else:
            raise ValueError("bad wire type")
        out.append((f, v))
    return out


def _pb_str(field, text):
    b = text.encode()
    return bytes([(field << 3) | 2, len(b)]) + b


def google_collection(cid):
    body = _pb_str(1, cid) + _pb_str(2, "da-DK") + _pb_str(3, "chrome_desktop_ntp")
    req = urllib.request.Request("https://clients3.google.com/cast/chromecast/home/wallpaper/collection-images?rt=b",
                                 data=body, headers={"Content-Type": "application/x-protobuf", "User-Agent": UA})
    with urllib.request.urlopen(req, timeout=15) as r:
        data = r.read()
    out = []
    for f, v in _pb_parse(data):
        if f != 1 or not isinstance(v, bytes):
            continue
        url, texts = None, []
        for _, vv in _pb_parse(v):
            if not isinstance(vv, bytes):
                continue
            if vv.startswith(b"https://lh"):
                url = vv.decode()
                continue
            try:  # attribution lines are small nested messages
                texts += [x.decode() for _, x in _pb_parse(vv) if isinstance(x, bytes) and not x.startswith(b"http")]
            except Exception:
                pass
        if url:
            out.append({"url": url + "=w3840-h2160-p-k-no-nd-mv", "title": texts[0] if texts else "",
                        "credit": " ".join(texts[1:])[:140], "source": "Google"})
    return out


def google_live():
    images = []
    for cid in GOOGLE_COLLECTIONS:
        images += google_collection(cid)
    return images


# ---------- Google's Chromecast / Google TV backdrop photos (community-kept list, ~700, ~60% still online) ----------
def google_backdrops():
    d = http_json("https://raw.githubusercontent.com/dconnolly/chromecast-backgrounds/master/backgrounds.json")
    out = []
    for x in d:
        # ask Google's image server for a 4K-wide version instead of the 1920x1080 crop in the list
        url = re.sub(r"/s1920-w1920-h1080-c/", "/w3840-h2160-c/", x["url"])
        out.append({"url": url, "fallback": x["url"], "title": "", "credit": ("© " + x["author"]) if x.get("author") else "",
                    "source": "Google"})
    return out


# ---------- Wikimedia Commons (no key) ----------
import datetime
import html
import re

WM_CATEGORIES = ["Featured_pictures_of_landscapes", "Featured_pictures_of_mountains", "Featured_pictures_of_lakes",
                 "Featured_pictures_of_forests", "Featured_pictures_of_coasts", "Featured_pictures_of_Denmark"]


def wm_file_url(name, width=3840):
    # Commons scales the original down on request (originals can be 50+ MB)
    return "https://commons.wikimedia.org/w/index.php?title=Special:FilePath/" + urllib.parse.quote(name) + f"&width={width}"


def wm_clean(text):
    return html.unescape(re.sub(r"<[^>]+>", "", text or "")).strip()


def wm_info(titles):
    """imageinfo (size + author + description) for up to 50 'File:...' titles per call."""
    out = []
    for i in range(0, len(titles), 50):
        q = urllib.parse.urlencode({"action": "query", "format": "json", "prop": "imageinfo",
                                    "iiprop": "size|extmetadata", "titles": "|".join(titles[i:i + 50])})
        d = http_json("https://commons.wikimedia.org/w/api.php?" + q)
        for p in d.get("query", {}).get("pages", {}).values():
            ii = (p.get("imageinfo") or [{}])[0]
            w, h = ii.get("width", 0), ii.get("height", 1)
            if w < 2560 or w / h < 1.3:  # big and landscape only
                continue
            meta = ii.get("extmetadata", {})
            title = wm_clean(meta.get("ObjectName", {}).get("value")) or p["title"][5:].rsplit(".", 1)[0]
            artist = wm_clean(meta.get("Artist", {}).get("value"))
            out.append({"url": wm_file_url(p["title"][5:]), "title": title[:120],
                        "credit": ("© " + artist if artist else "") + " · Wikimedia Commons", "source": "Wikimedia"})
    return out


def wikimedia_featured():
    titles = []
    for cat in WM_CATEGORIES:
        q = urllib.parse.urlencode({"action": "query", "format": "json", "list": "categorymembers",
                                    "cmtitle": "Category:" + cat, "cmtype": "file", "cmlimit": 500})
        titles += [m["title"] for m in http_json("https://commons.wikimedia.org/w/api.php?" + q)["query"]["categorymembers"]]
    return wm_info(sorted(set(titles)))


def wikimedia_potd(days=30):
    # One request: the Template:Potd/YYYY-MM-DD pages each contain that day's file name
    today = datetime.date.today()
    pages = ["Template:Potd/" + (today - datetime.timedelta(days=n)).isoformat() for n in range(days)]
    q = urllib.parse.urlencode({"action": "query", "format": "json", "prop": "revisions", "rvprop": "content",
                                "rvslots": "main", "titles": "|".join(pages)})
    d = http_json("https://commons.wikimedia.org/w/api.php?" + q)
    titles = []
    for p in d.get("query", {}).get("pages", {}).values():
        rev = (p.get("revisions") or [{}])[0]
        name = rev.get("slots", {}).get("main", {}).get("*", "").strip()
        if name and "{" not in name:
            titles.append("File:" + name)
    return wm_info(titles)


# ---------- Reddit (official API, app-only "installed client" grant) ----------
_token = {"value": None, "expires": 0}


def reddit_conf():
    try:
        with open(CONF) as f:
            c = json.load(f)
    except FileNotFoundError:
        return None
    if "device_id" not in c:  # Reddit wants a stable random id per device
        c["device_id"] = uuid.uuid4().hex[:30]
        with open(CONF, "w") as f:
            json.dump(c, f, indent=2)
    return c


def reddit_token(conf):
    if _token["value"] and time.time() < _token["expires"] - 60:
        return _token["value"]
    import base64
    # "installed app": client id only. "script"/"web app": client id + secret (client_credentials grant)
    secret = conf.get("client_secret", "")
    auth = base64.b64encode((conf["client_id"] + ":" + secret).encode()).decode()
    body = urllib.parse.urlencode({"grant_type": "client_credentials"} if secret else {
        "grant_type": "https://oauth.reddit.com/grants/installed_client",
        "device_id": conf["device_id"],
    }).encode()
    d = http_json("https://www.reddit.com/api/v1/access_token", {"Authorization": "Basic " + auth}, body)
    _token.update(value=d["access_token"], expires=time.time() + d.get("expires_in", 3600))
    return _token["value"]


def reddit(subs, sort):
    conf = reddit_conf()
    if not conf or not conf.get("client_id"):
        raise RuntimeError("Reddit not set up: no client_id in " + CONF)
    token = reddit_token(conf)
    kind, _, t = sort.partition("-")
    out = []
    for sub in subs:
        q = {"limit": 50, "raw_json": 1}
        if t:
            q["t"] = t
        d = http_json(f"https://oauth.reddit.com/r/{urllib.parse.quote(sub)}/{kind}?" + urllib.parse.urlencode(q),
                      {"Authorization": "Bearer " + token})
        for c in d["data"]["children"]:
            p = c["data"]
            if p.get("over_18") or p.get("is_video") or not p.get("preview"):
                continue
            src = p["preview"]["images"][0]["source"]
            if src["width"] < 1600 or src["width"] / src["height"] < 1.3:  # big and landscape only
                continue
            url = p["url"] if p["url"].lower().endswith((".jpg", ".jpeg", ".png")) else src["url"]
            out.append({"url": url, "title": p["title"], "credit": "u/" + p["author"] + " · r/" + p["subreddit"],
                        "source": "Reddit"})
    return out


class Handler(SimpleHTTPRequestHandler):
    def __init__(self, *a, **kw):
        super().__init__(*a, directory=HERE, **kw)

    def do_GET(self):
        u = urllib.parse.urlparse(self.path)
        if u.path != "/api/wallpapers":
            return super().do_GET()
        q = urllib.parse.parse_qs(u.query)
        source = q.get("source", ["google"])[0]
        subs = [s.strip().removeprefix("r/") for s in q.get("subs", ["EarthPorn"])[0].split(",") if s.strip()]
        sort = q.get("sort", ["top-week"])[0]
        images, errors = [], []
        if source in ("google", "google+bing"):
            try:
                images += cached("google-live", google_live, 24 * 3600)  # re-read daily: Google renews the collections
            except Exception as e:
                errors.append("Google: " + str(e))
        if source == "google-old":
            try:
                images += cached("google", google_backdrops, 7 * 86400)
            except Exception as e:
                errors.append("Google: " + str(e))
        if source in ("bing", "both", "mix", "google+bing"):
            try:
                images += cached("bing", bing)
            except Exception as e:
                errors.append("Bing: " + str(e))
        if source in ("wikimedia", "mix"):
            for name in ("wm-potd", "wm-featured"):
                if name in _cache:
                    images += _cache[name][1]
                else:
                    errors.append(name + ": still loading")
            if any(time.time() - _cache.get(n, (0,))[0] > ttl for n, ttl in (("wm-potd", 6 * 3600), ("wm-featured", 7 * 86400))):
                warm()  # refresh in the background when stale
        if source in ("reddit", "both"):
            try:
                images += cached(f"reddit:{','.join(subs)}:{sort}", lambda: reddit(subs, sort))
            except Exception as e:
                errors.append("Reddit: " + str(e))
        random.shuffle(images)
        body = json.dumps({"images": images, "errors": errors}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, fmt, *args):
        pass  # keep the terminal quiet


_warm = {"running": False, "next_try": 0}


def warm():
    # Fill the Wikimedia caches in the background so page loads stay fast.
    # One run at a time, and after a failure wait 30 min before trying again (Wikimedia rate-limits).
    import threading
    if _warm["running"] or time.time() < _warm["next_try"]:
        return
    _warm["running"] = True
    def run():
        for name, fn, ttl in (("wm-potd", wikimedia_potd, 6 * 3600), ("wm-featured", wikimedia_featured, 7 * 86400)):
            try:
                cached(name, fn, ttl)
                print(name, "ready:", len(_cache[name][1]), "images", flush=True)
            except Exception as e:
                print(name, "failed:", e, flush=True)
                _warm["next_try"] = time.time() + 1800
        _warm["running"] = False
    threading.Thread(target=run, daemon=True).start()


if __name__ == "__main__":
    print(f"Launcher mockup: http://localhost:{PORT}/", flush=True)
    # Wikimedia is only fetched when asked for (source=wikimedia/mix); it rate-limits clients without contact info
    ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
