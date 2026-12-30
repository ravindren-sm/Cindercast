#!/usr/bin/env python3
"""
cindercast_catalog.py: pull Stalker catalog & TV guide snapshots on your computer, inspect them,
and push/export them directly to a Fire TV running Cindercast v0.3.8+ over local Wi-Fi.

Standard library only (Python 3). Never prints portal URLs, MAC addresses, device IPs, tokens, or stream URLs.

Secrets are read from $FIRETV_IPTV_SECRETS (default ~/.config/firetv-iptv/secrets.env), which must
have mode 600 or 400. Default snapshot directory: ~/.config/firetv-iptv/catalogs/ (outside the repo).

Examples:
  python3 scripts/cindercast_catalog.py pull
  python3 scripts/cindercast_catalog.py pull --xmltv ~/.config/firetv-iptv/catalogs/guide.xml.gz
  python3 scripts/cindercast_catalog.py inspect ~/.config/firetv-iptv/catalogs/latest.cindercast-catalog.gz
  python3 scripts/cindercast_catalog.py push ~/.config/firetv-iptv/catalogs/latest.cindercast-catalog.gz --code 123456
  python3 scripts/cindercast_catalog.py export --code 123456 --format xmltv
"""
import argparse
import gzip
import hashlib
import html
import http.client
import io
import json
import os
import re
import shlex
import stat
import sys
import time
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from datetime import datetime, timezone
from pathlib import Path

FORMAT_VERSION = 1
FILE_EXTENSION = ".cindercast-catalog.gz"
MAX_EPG_PER_CHANNEL = 120
DEFAULT_SECRETS = Path.home() / ".config" / "firetv-iptv" / "secrets.env"
DEFAULT_OUT_DIR = Path.home() / ".config" / "firetv-iptv" / "catalogs"
ADULT_RE = re.compile(r"\b(adults?|xxx|18\+|porn|erotic|nsfw)\b", re.I)
PRIORITY_CHANNEL_RE = re.compile(
    r"\b(espn|fox|cbs|nbc|abc|nfl|nba|mlb|nhl|sports?|cnn|bbc|msnbc|sky|tsn|english|us|usa|uk|hbo|showtime)\b",
    re.I,
)
HONEST_UA = "CindercastCatalogCLI/1.0"
MAG_UA = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3"
MAG_XUA = "Model: MAG250; Link: WiFi"


def load_secrets(path: Path = None) -> dict:
    p = path or Path(os.environ.get("FIRETV_IPTV_SECRETS") or DEFAULT_SECRETS)
    if not p.is_file():
        raise SystemExit("Error: secrets file not found. Create it with scripts/save_secret.sh.")
    mode_bits = stat.S_IMODE(p.stat().st_mode)
    if (mode_bits & 0o077) != 0:
        raise SystemExit(f"Error: secrets file permissions are too open ({oct(mode_bits)}). Run chmod 600.")
    out = {}
    for raw in p.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        if line.startswith("export "):
            line = line[len("export "):].strip()
        k, v = line.split("=", 1)
        k = k.strip()
        if not re.match(r"^[A-Za-z_][A-Za-z0-9_]*$", k):
            continue
        try:
            parts = shlex.split(v)
            val = parts[0] if parts else ""
        except ValueError:
            val = v.strip().strip("'\"")
        out[k] = val
    return out


def portal_fingerprint(portal_url: str) -> str:
    try:
        u = urllib.parse.urlsplit(portal_url.strip())
        if not u.scheme or not u.netloc:
            return ""
        origin = f"{u.scheme.lower()}://{u.netloc.lower()}"
        return hashlib.sha256(origin.encode("utf-8")).hexdigest()
    except Exception:
        return ""


def api_url(portal_url: str) -> str:
    u = urllib.parse.urlsplit(portal_url.strip())
    if not u.scheme or not u.netloc:
        raise SystemExit("Error: PORTAL_URL is missing a scheme or host.")
    base = f"{u.scheme}://{u.netloc}"
    if "/stalker_portal" in (u.path or ""):
        return f"{base}/stalker_portal/server/load.php"
    return f"{base}/portal.php"


def decode_text(val) -> str:
    if val is None:
        return ""
    return html.unescape(str(val)).strip()


def clean_opt(val):
    if val is None:
        return None
    s = str(val).strip()
    if not s or s == "0":
        return None
    return s


def parse_rating(val):
    s = clean_opt(val)
    if not s:
        return None
    try:
        n = float(s)
        return n if 0.0 < n <= 10.0 else None
    except ValueError:
        return None


def parse_bool(val) -> bool:
    if isinstance(val, bool):
        return val
    return str(val or "").strip().lower() in ("1", "true")


def parse_int(val, default=0) -> int:
    try:
        return int(float(str(val).strip()))
    except (TypeError, ValueError):
        return default


def parse_sec(*values):
    for v in values:
        s = clean_opt(v)
        if not s:
            continue
        try:
            n = int(float(s))
            if n > 1_000_000_000:
                return n
        except ValueError:
            continue
    return None


def escape_xml(text: str) -> str:
    out = []
    for ch in text:
        code = ord(ch)
        if ch == "&":
            out.append("&amp;")
        elif ch == "<":
            out.append("&lt;")
        elif ch == ">":
            out.append("&gt;")
        elif ch == '"':
            out.append("&quot;")
        elif ch == "'":
            out.append("&apos;")
        elif ch in ("\t", "\n", "\r") or (code >= 0x20 and code not in (0xFFFE, 0xFFFF)):
            out.append(ch)
    return "".join(out)


def fmt_xmltv_time(epoch_sec: int) -> str:
    return datetime.fromtimestamp(int(epoch_sec), tz=timezone.utc).strftime("%Y%m%d%H%M%S +0000")


def write_xmltv(path: Path, channels_by_id: dict, epg_by_ch: dict, gzip_out: bool = True) -> int:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + ".tmp")
    count = 0
    opener = gzip.open if gzip_out else open
    try:
        with opener(tmp, "wt", encoding="utf-8") as fh:
            fh.write('<?xml version="1.0" encoding="UTF-8"?>\n')
            fh.write('<tv generator-info-name="Cindercast">\n')
            for ch_id in epg_by_ch:
                ch = channels_by_id.get(ch_id)
                if not ch:
                    continue
                esc_id = escape_xml(ch_id)
                fh.write(f'  <channel id="{esc_id}">\n')
                fh.write(f'    <display-name>{escape_xml(ch["n"])}</display-name>\n')
                if ch.get("num"):
                    fh.write(f'    <display-name>{escape_xml(ch["num"])}</display-name>\n')
                fh.write("  </channel>\n")
            for ch_id, progs in epg_by_ch.items():
                if ch_id not in channels_by_id:
                    continue
                esc_id = escape_xml(ch_id)
                for p in sorted(progs, key=lambda x: x["s"])[:MAX_EPG_PER_CHANNEL]:
                    if p["e"] <= p["s"]:
                        continue
                    fh.write(
                        f'  <programme start="{fmt_xmltv_time(p["s"])}" stop="{fmt_xmltv_time(p["e"])}" channel="{esc_id}">\n'
                    )
                    fh.write(f'    <title>{escape_xml(p["n"])}</title>\n')
                    if p.get("d"):
                        fh.write(f'    <desc>{escape_xml(p["d"])}</desc>\n')
                    if p.get("cat"):
                        fh.write(f'    <category>{escape_xml(p["cat"])}</category>\n')
                    fh.write("  </programme>\n")
                    count += 1
            fh.write("</tv>\n")
        tmp.replace(path)
    except Exception:
        tmp.unlink(missing_ok=True)
        raise
    return count


class StalkerSession:
    def __init__(self, secrets: dict, identity: str = "honest", timeout: float = 20.0):
        self.portal_url = secrets.get("PORTAL_URL", "").strip()
        self.mac = secrets.get("EMU_MAC", "").strip()
        if not self.portal_url or not self.mac:
            raise SystemExit("Error: PORTAL_URL and EMU_MAC are required in secrets.env.")
        self.endpoint = api_url(self.portal_url)
        self.identity = identity
        self.timeout = timeout
        self.serial = secrets.get("SERIAL", "").strip()
        self.device_id = secrets.get("DEVICE_ID", "").strip()
        self.device_id2 = secrets.get("DEVICE_ID2", "").strip() or self.device_id
        self.stb_type = secrets.get("STB_TYPE", "").strip() or "MAG250"
        self.signature = secrets.get("SIGNATURE", "").strip()
        self.token = None
        self.last_reauth = 0.0
        self.last_watchdog = time.monotonic()
        self._conn = None
        self._conn_origin = None

    def close(self):
        if self._conn is not None:
            try:
                self._conn.close()
            except Exception:
                pass
            self._conn = None
            self._conn_origin = None

    def _ensure_conn(self, scheme: str, netloc: str):
        origin = (scheme.lower(), netloc.lower())
        if self._conn is not None and self._conn_origin == origin:
            return self._conn
        self.close()
        if origin[0] == "https":
            conn = http.client.HTTPSConnection(netloc, timeout=self.timeout)
        else:
            conn = http.client.HTTPConnection(netloc, timeout=self.timeout)
        self._conn = conn
        self._conn_origin = origin
        return conn

    def _device_params(self) -> dict:
        p = {}
        if self.serial:
            p["sn"] = self.serial
        if self.device_id:
            p["device_id"] = self.device_id
        if self.device_id2:
            p["device_id2"] = self.device_id2
        if self.signature:
            p["signature"] = self.signature
        return p

    def _headers(self) -> dict:
        h = {
            "User-Agent": MAG_UA if self.identity == "mag" else HONEST_UA,
            "Referer": self.portal_url,
            "Cookie": f"mac={urllib.parse.quote(self.mac, safe='')}; stb_lang=en; timezone=UTC",
            "Accept": "*/*",
            "Connection": "keep-alive",
        }
        if self.identity == "mag":
            h["X-User-Agent"] = MAG_XUA
        if self.token:
            h["Authorization"] = f"Bearer {self.token}"
        return h

    def _raw_call(self, params: dict, max_bytes: int = 16 * 1024 * 1024):
        q = dict(params)
        q["JsHttpRequest"] = "1-xml"
        target_url = f"{self.endpoint}?{urllib.parse.urlencode(q)}"
        backoffs = (2.0, 5.0)
        redirects = 0
        attempt = 0

        while True:
            u = urllib.parse.urlsplit(target_url)
            path = u.path or "/"
            if u.query:
                path = f"{path}?{u.query}"
            try:
                conn = self._ensure_conn(u.scheme, u.netloc)
                conn.request("GET", path, headers=self._headers())
                resp = conn.getresponse()
                status = resp.status
                if status in (301, 302, 307, 308):
                    loc = resp.getheader("Location")
                    resp.read(64 * 1024)
                    if not loc or redirects >= 3:
                        raise RuntimeError(f"Portal redirect failed (HTTP {status}).")
                    redirects += 1
                    target_url = urllib.parse.urljoin(target_url, loc)
                    nu = urllib.parse.urlsplit(target_url)
                    if nu.path:
                        self.endpoint = f"{nu.scheme}://{nu.netloc}{nu.path}"
                    continue

                if status == 429 or status >= 500:
                    resp.read(64 * 1024)
                    if attempt < len(backoffs):
                        delay = backoffs[attempt]
                        attempt += 1
                        self.close()
                        time.sleep(delay)
                        continue
                    raise RuntimeError(f"Portal returned HTTP {status}.")

                chunks = []
                total = 0
                while True:
                    chunk = resp.read(65536)
                    if not chunk:
                        break
                    total += len(chunk)
                    if total > max_bytes:
                        self.close()
                        raise RuntimeError("Portal response exceeded byte cap.")
                    chunks.append(chunk)
                raw = b"".join(chunks)
                text = raw.decode("utf-8", errors="replace")
                if "Authorization failed" in text and not text.lstrip().startswith("{"):
                    return None, True
                payload = json.loads(text)
                if isinstance(payload, dict) and "js" in payload:
                    return payload["js"], False
                return None, False
            except (http.client.HTTPException, OSError, TimeoutError) as exc:
                self.close()
                if attempt < len(backoffs):
                    delay = backoffs[attempt]
                    attempt += 1
                    time.sleep(delay)
                    continue
                raise RuntimeError(f"Portal connection error ({type(exc).__name__}).")

    def authenticate(self):
        self.close()
        hs_params = {"type": "stb", "action": "handshake", "token": ""}
        hs_params.update(self._device_params())
        js, _ = self._raw_call(hs_params, max_bytes=256 * 1024)
        token = (js or {}).get("token") if isinstance(js, dict) else None
        if not token or not isinstance(token, str):
            raise RuntimeError("Portal handshake did not return a session token.")
        self.token = token.strip()
        prof_params = {
            "type": "stb",
            "action": "get_profile",
            "hd": "1",
            "stb_type": self.stb_type,
            "auth_second_step": "1",
            "not_valid_token": "0",
        }
        prof_params.update(self._device_params())
        prof, _ = self._raw_call(prof_params, max_bytes=512 * 1024)
        if not isinstance(prof, dict):
            raise RuntimeError("Portal get_profile failed.")
        status = str(prof.get("status", ""))
        if status != "0":
            raise RuntimeError(f"Portal rejected profile (status {status or '?'}).")
        self.last_watchdog = time.monotonic()

    def _maybe_watchdog(self):
        if not self.token:
            return
        if time.monotonic() - self.last_watchdog >= 90.0:
            self.last_watchdog = time.monotonic()
            try:
                _, auth_failed = self._raw_call(
                    {"type": "watchdog", "action": "get_events", "init": "0", "cur_play_type": "1", "event_active_id": "0"},
                    max_bytes=128 * 1024,
                )
                if auth_failed:
                    self.authenticate()
            except Exception:
                pass

    def call(self, params: dict, max_bytes: int = 16 * 1024 * 1024):
        self._maybe_watchdog()
        js, auth_failed = self._raw_call(params, max_bytes=max_bytes)
        if auth_failed:
            now = time.monotonic()
            if now - self.last_reauth < 10.0:
                raise RuntimeError("Session expired and re-authentication was throttled.")
            self.last_reauth = now
            self.authenticate()
            js, auth_failed = self._raw_call(params, max_bytes=max_bytes)
            if auth_failed:
                raise RuntimeError("Portal rejected re-authenticated session.")
        return js


def parse_epg_items(js, cutoff_sec: int) -> list:
    arr = js if isinstance(js, list) else (js.get("data") if isinstance(js, dict) else None)
    if not isinstance(arr, list):
        return []
    out = []
    for o in arr:
        if not isinstance(o, dict):
            continue
        name = decode_text(o.get("name"))
        if not name:
            continue
        start = parse_sec(o.get("start_timestamp"), o.get("time"))
        if start is None:
            continue
        stop = parse_sec(o.get("stop_timestamp"), o.get("time_to"))
        if stop is None:
            dur = parse_int(o.get("duration"), 0)
            if dur > 0:
                stop = start + dur
        if stop is None or stop <= start or stop <= cutoff_sec:
            continue
        item = {"n": name, "s": start, "e": stop}
        pid = clean_opt(o.get("id")) or clean_opt(o.get("real_id"))
        if pid:
            item["id"] = pid
        desc = decode_text(o.get("descr"))
        if desc:
            item["d"] = desc
        cat = decode_text(o.get("category"))
        if cat:
            item["cat"] = cat
        if parse_bool(o.get("mark_archive")):
            item["arc"] = True
        out.append(item)
    out.sort(key=lambda x: x["s"])
    return out[:MAX_EPG_PER_CHANNEL]


def cmd_pull(args):
    secrets = load_secrets()
    fp = portal_fingerprint(secrets.get("PORTAL_URL", ""))
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    out_path = Path(args.out).expanduser() if args.out else (DEFAULT_OUT_DIR / f"cindercast-catalog-{stamp}{FILE_EXTENSION}")
    out_path.parent.mkdir(parents=True, exist_ok=True)
    tmp_path = out_path.with_suffix(out_path.suffix + ".tmp")

    session = StalkerSession(secrets, identity=args.identity, timeout=args.timeout)
    print(f"Connecting to portal (identity={args.identity})…", flush=True)
    session.authenticate()
    print("Authenticated.", flush=True)

    vod_cats = []
    if not args.skip_vod:
        js = session.call({"type": "vod", "action": "get_categories"}, max_bytes=4 * 1024 * 1024)
        if isinstance(js, list):
            for o in js:
                if not isinstance(o, dict):
                    continue
                cid = clean_opt(o.get("id"))
                if not cid or cid == "*":
                    continue
                title = decode_text(o.get("title")) or "?"
                if not args.include_adult and ADULT_RE.search(title):
                    continue
                if args.category_match and not re.search(args.category_match, title, re.I):
                    continue
                vod_cats.append({"id": cid, "title": title})
        print(f"VOD categories selected: {len(vod_cats)}", flush=True)

    live_genres = []
    channels = []
    channels_by_id = {}
    if not args.skip_live:
        js = session.call({"type": "itv", "action": "get_genres"}, max_bytes=2 * 1024 * 1024)
        if isinstance(js, list):
            for o in js:
                if not isinstance(o, dict):
                    continue
                gid = str(o.get("id") or "").strip()
                if not gid:
                    continue
                live_genres.append({"id": gid, "title": decode_text(o.get("title")) or "?"})
        if not any(g["id"] == "*" for g in live_genres):
            live_genres.insert(0, {"id": "*", "title": "All channels"})
        print(f"Live genres: {len(live_genres)}", flush=True)

        js = session.call({"type": "itv", "action": "get_all_channels"}, max_bytes=32 * 1024 * 1024)
        arr = js if isinstance(js, list) else (js.get("data") if isinstance(js, dict) else None)
        if isinstance(arr, list):
            for o in arr:
                if not isinstance(o, dict):
                    continue
                cid = str(o.get("id") or "").strip()
                if not cid:
                    continue
                ch = {
                    "id": cid,
                    "num": str(o.get("number") or "").strip(),
                    "n": decode_text(o.get("name")) or "?",
                }
                cmd_val = clean_opt(o.get("cmd"))
                if cmd_val:
                    ch["c"] = cmd_val
                logo = clean_opt(o.get("logo"))
                if logo:
                    ch["logo"] = logo
                if parse_bool(o.get("tv_archive")):
                    ch["arc"] = True
                ah = max(0, parse_int(o.get("tv_archive_duration"), 0))
                if ah > 0:
                    ch["arch"] = ah
                channels.append(ch)
                channels_by_id[cid] = ch
        print(f"Live channels: {len(channels)}", flush=True)

    now_sec = int(time.time())
    cutoff_sec = now_sec - 6 * 3600
    epg_by_ch = {}
    if not args.skip_epg and not args.skip_live and channels:
        print(f"Trying bulk EPG (period={args.epg_hours}h)…", flush=True)
        try:
            js = session.call(
                {"type": "itv", "action": "get_epg_info", "period": str(args.epg_hours)},
                max_bytes=32 * 1024 * 1024,
            )
            data = js.get("data") if isinstance(js, dict) else None
            if isinstance(data, dict):
                for ch_id, raw_list in data.items():
                    if str(ch_id) in channels_by_id:
                        parsed = parse_epg_items(raw_list, cutoff_sec)
                        if parsed:
                            epg_by_ch[str(ch_id)] = parsed
        except Exception:
            print("Bulk EPG unavailable; falling back to per-channel short EPG.", flush=True)

        if not epg_by_ch and args.epg_channels > 0:
            ranked = sorted(
                channels,
                key=lambda c: (0 if PRIORITY_CHANNEL_RE.search(c["n"]) else 1, parse_int(c.get("num"), 999999)),
            )[: args.epg_channels]
            print(f"Fetching short EPG for {len(ranked)} channels…", flush=True)
            for idx, ch in enumerate(ranked, 1):
                try:
                    js = session.call(
                        {"type": "itv", "action": "get_short_epg", "ch_id": ch["id"], "size": "10"},
                        max_bytes=1 * 1024 * 1024,
                    )
                    parsed = parse_epg_items(js, cutoff_sec)
                    if parsed:
                        epg_by_ch[ch["id"]] = parsed
                except Exception:
                    pass
                if args.delay > 0:
                    time.sleep(args.delay)
                if idx % 50 == 0 or idx == len(ranked):
                    print(f"  EPG {idx}/{len(ranked)} ({len(epg_by_ch)} with guide data)", flush=True)
        else:
            print(f"Bulk EPG collected for {len(epg_by_ch)} channels.", flush=True)

    titles_written = 0
    epg_written = 0
    complete = (args.max_pages is None) and (not args.category_match) and (not args.skip_vod)

    try:
        with gzip.open(tmp_path, "wt", encoding="utf-8") as gz:
            def emit(obj: dict):
                gz.write(json.dumps(obj, ensure_ascii=False, separators=(",", ":")))
                gz.write("\n")

            emit({
                "t": "meta",
                "v": FORMAT_VERSION,
                "exportedAtMs": int(time.time() * 1000),
                "portalFp": fp,
                "generator": "cindercast_catalog.py",
                "complete": complete,
                "vodCategories": len(vod_cats),
                "liveGenres": len(live_genres),
                "channels": len(channels),
            })

            for vc in vod_cats:
                emit({"t": "vcat", "id": vc["id"], "title": vc["title"]})

            for lg in live_genres:
                emit({"t": "lgen", "id": lg["id"], "title": lg["title"]})

            for ch in channels:
                rec = {"t": "chan"}
                rec.update(ch)
                emit(rec)

            for c_idx, vc in enumerate(vod_cats, 1):
                cat_id = vc["id"]
                page = 1
                total_items = 0
                cat_done = False
                cat_titles = 0
                while True:
                    if args.max_pages is not None and page > args.max_pages:
                        break
                    try:
                        js = session.call({
                            "type": "vod",
                            "action": "get_ordered_list",
                            "movie_id": "0",
                            "season_id": "0",
                            "episode_id": "0",
                            "category": cat_id,
                            "fav": "0",
                            "sortby": "added",
                            "hd": "0",
                            "not_ended": "0",
                            "p": str(page),
                        }, max_bytes=4 * 1024 * 1024)
                    except Exception as exc:
                        print(f"  [{c_idx}/{len(vod_cats)}] {vc['title']}: stopped at page {page} ({exc})", flush=True)
                        complete = False
                        break
                    if not isinstance(js, dict):
                        cat_done = True
                        break
                    data = js.get("data")
                    if not isinstance(data, list) or not data:
                        cat_done = True
                        break
                    total_items = parse_int(js.get("total_items"), cat_titles + len(data))
                    page_size = max(1, parse_int(js.get("max_page_items"), len(data)))
                    base_ord = (page - 1) * page_size
                    for i, o in enumerate(data):
                        if not isinstance(o, dict):
                            continue
                        tid = clean_opt(o.get("id"))
                        name = decode_text(o.get("name"))
                        if not tid or not name:
                            continue
                        is_series = parse_bool(o.get("is_series"))
                        rec = {
                            "t": "title",
                            "k": "SHOW" if is_series else "MOVIE",
                            "id": tid,
                            "n": name,
                            "cat": cat_id,
                        }
                        year = clean_opt(o.get("year"))
                        if year:
                            rec["y"] = year
                        poster = clean_opt(o.get("screenshot_uri")) or clean_opt(o.get("poster"))
                        if poster:
                            rec["p"] = poster
                        cmd_val = clean_opt(o.get("cmd"))
                        if cmd_val:
                            rec["c"] = cmd_val
                        age = clean_opt(o.get("age")) or clean_opt(o.get("rating_mpaa"))
                        if age:
                            rec["a"] = age
                        imdb = parse_rating(o.get("rating_imdb"))
                        if imdb is not None:
                            rec["imdb"] = imdb
                        kp = parse_rating(o.get("rating_kinopoisk"))
                        if kp is not None:
                            rec["kp"] = kp
                        genres = clean_opt(o.get("genres_str"))
                        if genres:
                            rec["g"] = decode_text(genres)
                        ord_val = base_ord + i
                        if ord_val != 0:
                            rec["ord"] = ord_val
                        emit(rec)
                        cat_titles += 1
                        titles_written += 1

                    total_pages = (total_items + page_size - 1) // page_size if total_items > 0 else page
                    if page >= total_pages:
                        cat_done = True
                        break
                    page += 1
                    if args.delay > 0:
                        time.sleep(args.delay)

                emit({
                    "t": "prog",
                    "cat": cat_id,
                    "next": page + 1,
                    "total": total_items,
                    "done": cat_done,
                })
                if not cat_done:
                    complete = False
                print(
                    f"  [{c_idx}/{len(vod_cats)}] {vc['title']}: {cat_titles} titles"
                    + (" (done)" if cat_done else " (partial)"),
                    flush=True,
                )

            for ch_id, progs in epg_by_ch.items():
                for p in progs:
                    rec = {"t": "epg", "ch": ch_id, "n": p["n"], "s": p["s"], "e": p["e"]}
                    if p.get("id"):
                        rec["id"] = p["id"]
                    if p.get("d"):
                        rec["d"] = p["d"]
                    if p.get("cat"):
                        rec["cat"] = p["cat"]
                    if p.get("arc"):
                        rec["arc"] = True
                    emit(rec)
                    epg_written += 1

        tmp_path.replace(out_path)
    except Exception:
        tmp_path.unlink(missing_ok=True)
        raise

    size_mb = out_path.stat().st_size / (1024 * 1024)
    print(
        f"Saved {out_path} ({size_mb:.2f} MB) — {titles_written} titles, {len(channels)} channels, "
        f"{epg_written} guide items ({len(epg_by_ch)} ch).",
        flush=True,
    )

    if args.xmltv:
        xml_path = Path(args.xmltv).expanduser()
        gz_out = xml_path.name.lower().endswith(".gz")
        n = write_xmltv(xml_path, channels_by_id, epg_by_ch, gzip_out=gz_out)
        print(f"Saved XMLTV {xml_path} ({n} programmes).", flush=True)


def _resolve_tv_host(explicit_host: str = None) -> str:
    if explicit_host:
        return explicit_host.strip()
    secrets = load_secrets()
    host = secrets.get("FIRETV_IP", "").strip()
    if not host:
        raise SystemExit("Error: pass --host or set FIRETV_IP in secrets.env.")
    return host


def cmd_push(args):
    file_path = Path(args.file).expanduser()
    if not file_path.is_file():
        raise SystemExit(f"Error: file not found: {file_path}")
    code = args.code.strip()
    if not re.match(r"^\d{6}$", code):
        raise SystemExit("Error: --code must be a 6-digit pairing code.")
    host = _resolve_tv_host(args.host)
    size = file_path.stat().st_size

    conn = http.client.HTTPConnection(host, args.port, timeout=180)
    try:
        conn.putrequest("POST", "/submit")
        conn.putheader("Host", f"{host}:{args.port}")
        conn.putheader("Content-Type", "application/octet-stream")
        conn.putheader("Content-Length", str(size))
        conn.putheader("X-Pairing-Code", code)
        conn.putheader("X-Catalog-Name", urllib.parse.quote(file_path.name, safe=""))
        conn.putheader("X-Import-Mode", args.mode)
        conn.endheaders()
        with file_path.open("rb") as fh:
            while True:
                chunk = fh.read(65536)
                if not chunk:
                    break
                conn.send(chunk)
        resp = conn.getresponse()
        body = resp.read().decode("utf-8", errors="replace").strip()
        print(f"HTTP {resp.status} {resp.reason}: {body}")
        if resp.status >= 400:
            raise SystemExit(1)
    finally:
        conn.close()


def cmd_export(args):
    code = args.code.strip()
    if not re.match(r"^\d{6}$", code):
        raise SystemExit("Error: --code must be a 6-digit pairing code.")
    host = _resolve_tv_host(args.host)
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    ext = ".xml.gz" if args.format == "xmltv" else FILE_EXTENSION
    out_path = Path(args.out).expanduser() if args.out else (DEFAULT_OUT_DIR / f"cindercast-{args.format}-{stamp}{ext}")
    out_path.parent.mkdir(parents=True, exist_ok=True)
    tmp_path = out_path.with_suffix(out_path.suffix + ".tmp")

    payload = urllib.parse.urlencode({"pairingCode": code, "format": args.format}).encode("utf-8")
    conn = http.client.HTTPConnection(host, args.port, timeout=180)
    try:
        conn.request(
            "POST",
            "/submit",
            body=payload,
            headers={
                "Host": f"{host}:{args.port}",
                "Content-Type": "application/x-www-form-urlencoded",
                "Content-Length": str(len(payload)),
            },
        )
        resp = conn.getresponse()
        if resp.status != 200:
            msg = resp.read().decode("utf-8", errors="replace").strip()
            print(f"HTTP {resp.status} {resp.reason}: {msg}")
            raise SystemExit(1)
        total = 0
        with tmp_path.open("wb") as out:
            while True:
                chunk = resp.read(65536)
                if not chunk:
                    break
                out.write(chunk)
                total += len(chunk)
        tmp_path.replace(out_path)
        print(f"Saved {out_path} ({total / (1024 * 1024):.2f} MB).")
    except Exception:
        tmp_path.unlink(missing_ok=True)
        raise
    finally:
        conn.close()


def _open_maybe_gzip(path: Path):
    raw = path.open("rb")
    magic = raw.read(2)
    raw.seek(0)
    if magic == b"\x1f\x8b":
        return gzip.GzipFile(fileobj=raw, mode="rb")
    return raw


def cmd_inspect(args):
    file_path = Path(args.file).expanduser()
    if not file_path.is_file():
        raise SystemExit(f"Error: file not found: {file_path}")
    size_mb = file_path.stat().st_size / (1024 * 1024)
    with _open_maybe_gzip(file_path) as stream:
        head = stream.read(512)
        stripped = head.lstrip(b"\xef\xbb\xbf \t\r\n")
        if stripped.startswith(b"<"):
            full = head + stream.read()
            root = ET.fromstring(full)
            ch_count = sum(1 for _ in root.findall(".//channel"))
            prog_count = sum(1 for _ in root.findall(".//programme"))
            print(f"Format: XMLTV ({file_path.name}, {size_mb:.2f} MB)")
            print(f"  Channels:   {ch_count}")
            print(f"  Programmes: {prog_count}")
            return

    counts = {}
    meta = {}
    with _open_maybe_gzip(file_path) as stream:
        reader = io.TextIOWrapper(stream, encoding="utf-8", errors="replace")
        for line in reader:
            s = line.strip()
            if not s:
                continue
            obj = json.loads(s)
            t = obj.get("t", "?")
            counts[t] = counts.get(t, 0) + 1
            if t == "meta":
                meta = obj
    print(f"Format: Cindercast catalog snapshot v{meta.get('v', '?')} ({file_path.name}, {size_mb:.2f} MB)")
    print(f"  Complete:       {meta.get('complete')}")
    print(f"  VOD categories: {counts.get('vcat', 0)}")
    print(f"  Live genres:    {counts.get('lgen', 0)}")
    print(f"  Channels:       {counts.get('chan', 0)}")
    print(f"  Titles:         {counts.get('title', 0)}")
    print(f"  Progress rows:  {counts.get('prog', 0)}")
    print(f"  Tags:           {counts.get('tag', 0)}")
    print(f"  EPG programmes: {counts.get('epg', 0)}")


def build_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(description="Pull, inspect, push, and export Cindercast catalog and XMLTV guide snapshots.")
    sub = p.add_subparsers(dest="command", required=True)

    pull = sub.add_parser("pull", help="Pull catalog & guide from the portal into a .cindercast-catalog.gz snapshot.")
    pull.add_argument("--out", help="Output .cindercast-catalog.gz path (default: ~/.config/firetv-iptv/catalogs/...).")
    pull.add_argument("--xmltv", help="Also write a standalone XMLTV file (.xml or .xml.gz).")
    pull.add_argument("--identity", choices=["honest", "mag"], default="honest", help="Portal HTTP identity.")
    pull.add_argument("--delay", type=float, default=0.08, help="Seconds to pause between paged requests.")
    pull.add_argument("--timeout", type=float, default=20.0, help="HTTP timeout per request in seconds.")
    pull.add_argument("--max-pages", type=int, default=None, help="Optional max pages per VOD category (testing).")
    pull.add_argument("--category-match", default=None, help="Optional regex filter on VOD category titles.")
    pull.add_argument("--include-adult", action="store_true", help="Include adult-labelled VOD categories.")
    pull.add_argument("--skip-vod", action="store_true", help="Skip VOD categories and titles.")
    pull.add_argument("--skip-live", action="store_true", help="Skip live genres and channels.")
    pull.add_argument("--skip-epg", action="store_true", help="Skip TV guide (EPG) fetch.")
    pull.add_argument("--epg-hours", type=int, default=24, help="Hours to ask from bulk get_epg_info.")
    pull.add_argument("--epg-channels", type=int, default=250, help="Max channels for short-EPG fallback.")
    pull.set_defaults(func=cmd_pull)

    push = sub.add_parser("push", help="Push a .cindercast-catalog.gz or XMLTV file to Cindercast over Wi-Fi.")
    push.add_argument("file", help="Path to snapshot or XMLTV file.")
    push.add_argument("--code", required=True, help="6-digit pairing code shown on TV.")
    push.add_argument("--host", default=None, help="TV address (defaults to FIRETV_IP in secrets.env).")
    push.add_argument("--port", type=int, default=8080, help="Companion server port (default 8080).")
    push.add_argument("--mode", choices=["replace", "merge"], default="replace", help="Import mode (default replace).")
    push.set_defaults(func=cmd_push)

    exp = sub.add_parser("export", help="Download a catalog snapshot or XMLTV guide from Cindercast over Wi-Fi.")
    exp.add_argument("--code", required=True, help="6-digit pairing code shown on TV.")
    exp.add_argument("--format", choices=["catalog", "xmltv"], default="catalog", help="Export format.")
    exp.add_argument("--out", default=None, help="Output file path (default: ~/.config/firetv-iptv/catalogs/...).")
    exp.add_argument("--host", default=None, help="TV address (defaults to FIRETV_IP in secrets.env).")
    exp.add_argument("--port", type=int, default=8080, help="Companion server port (default 8080).")
    exp.set_defaults(func=cmd_export)

    ins = sub.add_parser("inspect", help="Inspect a .cindercast-catalog.gz or XMLTV file locally.")
    ins.add_argument("file", help="Path to snapshot or XMLTV file.")
    ins.set_defaults(func=cmd_inspect)

    return p


def main():
    args = build_parser().parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
