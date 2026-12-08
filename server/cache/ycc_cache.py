#!/usr/bin/env python3
"""YCC team message cache: a store-and-forward member for small teams. Python 3, no add-ons.

It listens on the channels set on the admin page's Team cache tab (each channel can have several codes, e.g.
Primary and Alternative), decrypts with each code and keeps:
- team messages and reports (CHAT TEXT / REPORT / ACK; never private messages, files or voice),
- map points (POIs: highest version wins, expiry and deletes respected),
- positions (the latest per person plus a short history),
- who was heard on each code (now, last 24 h).
It never sends its own position; every 60 s it sends a light presence (no position or battery; flag bit 6 = a team cache, with its LAN storage address and whether phones need the login) so phones list it as a Team cache. It speaks the app's own catch-up sync
(docs/PROTOCOL.md section 6, DIGEST / REQUEST), so every app version benefits without changes:
- a phone's catch-up digest (on join, coming back to the front, every few minutes) is answered with what the
  phone lacks, from as far back as that person has been away (up to the retention);
- when someone is heard again after a gap, the cache sends a digest of what they missed (phones that already
  have it ignore it) and, optionally, the last positions of people who are not on air;
- it asks the team for anything it missed itself (after a restart, for example).
Messages keep their ids and creation times, so phones never show duplicates.
It also joins the phones' Team cache store (<store>/.ycc_teamcache.db, when the YCC server keeps one): what it hears
goes in as a phone's upload would (sealed with the channel code, same item keys, so nothing is kept twice), and what
phones uploaded from elsewhere comes back into this cache every 30 s, so its on-air replays include it.

Settings: <store>/.ycc_cache.json (written by the admin page); state: <store>/.ycc_cache_status.json every 3 s;
commands from the page (send a message, clear the cache): <store>/.ycc_cache_cmd/*.json; data:
<store>/.ycc_cache/cache.db (SQLite). With the YCC bridge running on this computer it joins the network
through the bridge (127.0.0.1:<bridge client port>), so remote people and the cloud relay get its replies
too; otherwise it uses the app port (47474) itself.

Run: python3 ycc_cache.py <store folder, e.g. /opt/project-nomad/storage/ycc-files>
"""
import hashlib
import heapq
import hmac
import json
import os
import random
import select
import signal
import socket
import math
import array
import http.server
import queue
import shutil
import threading
import sqlite3
import struct
import subprocess
import sys
import time
import zlib
from collections import OrderedDict, deque

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "bridge"))
import yccrypto  # noqa: E402

VERSION = "1.3"
STORE = os.path.abspath(sys.argv[1] if len(sys.argv) > 1 else "/opt/project-nomad/storage/ycc-files")
CONFIG = os.path.join(STORE, ".ycc_cache.json")
STATUS = os.path.join(STORE, ".ycc_cache_status.json")
CMD_DIR = os.path.join(STORE, ".ycc_cache_cmd")
DATA_DIR = os.path.join(STORE, ".ycc_cache")
BRIDGE_STATUS = os.path.join(STORE, ".ycc_bridge_status.json")
DEFAULTS = {"retention_days": 7, "app_port": 47474, "broadcast": "auto", "link": "auto",
            "replay_locations": True, "channels": []}

T_VOICE, T_VOICE_END, T_PRESENCE, T_ACK = 1, 2, 3, 4
T_CHAT, T_LOCATION, T_MARK = 10, 11, 12
K_TEXT, K_REPORT, K_DIGEST, K_REQUEST, K_ACKMSG = 1, 2, 3, 4, 5
D_TEXT, D_REPORT, D_POI = 1, 2, 3  # digest entry types (MessageLog.TYPE_*)
MAX_BODY = 1150
ONLINE_MS = 90000          # heard in the last 90 s = on air now (longer for phones with slow check-ins)
RETURN_GAP_MS = 180000     # silent this long, then heard again = "came back": send what they missed
DAY_MS = 86400000
SEND_GAP = 0.02            # at most ~50 packets a second, so a long catch-up does not flood the WiFi
MCAST = "239.47.47.47"


def log(*a):
    print(time.strftime("%H:%M:%S"), *a, flush=True)


def now_ms():
    return int(time.time() * 1000)


# ---- crypto: the app's channel keys (team keys YCCT1-... skip PBKDF2, as in ChannelCrypto.java) ----

class Keys(yccrypto.Keys):
    def __init__(self, name):
        name = name.strip()
        if name.startswith("YCCT1-"):
            okm = hashlib.sha512((name + "|communitycomms/v1").encode("utf-8")).digest()
            self.enc, self.mac_key = okm[:32], okm[32:]
            self.tag = int.from_bytes(hmac.new(self.mac_key, b"channel-tag", hashlib.sha256).digest()[:4], "big")
        else:
            super().__init__(name)


_key_cache = {}


def keys_for(code):
    k = _key_cache.get(code)
    if k is None:
        k = _key_cache[code] = Keys(code)
    return k


def seal(keys, ptype, sender, seq, payload):
    head = b"UB\x01" + bytes([ptype]) + struct.pack(">IQI", keys.tag, sender, seq)
    ct = keys.ctr(head[8:20] + b"\0\0\0\0", payload)
    pkt = head + ct
    return pkt + keys.mac(pkt)


def verify(keys, p):
    return len(p) >= 30 and keys.verify(p[:-10], p[-10:])


def decrypt(keys, p):
    return keys.ctr(p[8:20] + b"\0\0\0\0", p[20:-10])


def name_payload(callsign, body):
    n = callsign.encode("utf-8")[:32]
    return bytes([len(n)]) + n + body


def s8(b, o):
    """(string, next offset) for a length-byte-prefixed UTF-8 string."""
    n = b[o]
    return b[o + 1:o + 1 + n].decode("utf-8", "replace"), o + 1 + n


def report_title(data):
    try:
        lines = zlib.decompress(data).decode("utf-8", "replace").split("\n")
        return lines[2][:40] if len(lines) > 2 and lines[0] == "UBR1" else "report"
    except zlib.error:
        return "report"


def station_id(base, name):
    """Sender id for a position sent on someone's behalf (like RadioEngine.idFor), never the cache's own."""
    h = 0
    for ch in name:  # Java String.hashCode
        h = (31 * h + ord(ch)) & 0xFFFFFFFF
    if h & 0x80000000:
        h -= 1 << 32
    return (base ^ ((h * 0x9E3779B97F4A7C15) & 0xFFFFFFFFFFFFFFFF) ^ 0x5943) & 0xFFFFFFFFFFFFFFFF


def auto_broadcast():
    try:
        dev = subprocess.check_output(["ip", "-4", "route", "show", "default"], text=True).split()
        dev = dev[dev.index("dev") + 1]
        for line in subprocess.check_output(["ip", "-4", "-o", "addr", "show", "dev", dev], text=True).split("\n"):
            parts = line.split()
            if "brd" in parts:
                return parts[parts.index("brd") + 1]
    except (OSError, ValueError, IndexError, subprocess.CalledProcessError):
        pass
    return "255.255.255.255"


def metres(lat1, lon1, lat2, lon2):
    """Distance on the earth in metres (haversine)."""
    p1, p2 = math.radians(lat1), math.radians(lat2)
    a = math.sin((p2 - p1) / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(math.radians(lon2 - lon1) / 2) ** 2
    return 12742000 * math.asin(min(1.0, math.sqrt(a)))


# ---- speaker announcements (optional, off by default on every channel) ----
# Live voice heard on a channel (after each transmission), "[say]" text-as-voice messages and, optionally, new team
# messages read aloud, played on a Google Home / Cast speaker on the LAN (pychromecast, which serves nothing itself:
# the clip comes from a small web server here) or this computer's own audio out (aplay). Text needs espeak-ng (or
# espeak); without it only voice and the test beep play. Nothing plays unless a channel turns it on.

IMA_INDEX = (-1, -1, -1, -1, 2, 4, 6, 8) * 2
IMA_STEP = (7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97,
            107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
            876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428,
            4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350,
            22385, 24623, 27086, 29794, 32767)
T_VOICE_TO = 16


def adpcm_decode(fr):
    """One IMA ADPCM voice frame (ImaAdpcm.java: predictor big-endian, step index, low nibble first) -> PCM 16-bit LE."""
    if len(fr) < 4:
        return b""
    pred, idx = struct.unpack(">h", fr[:2])[0], min(88, fr[2])
    out = array.array("h")
    for b in fr[3:]:
        for nib in (b & 15, b >> 4):
            step = IMA_STEP[idx]
            d = step >> 3
            if nib & 4:
                d += step
            if nib & 2:
                d += step >> 1
            if nib & 1:
                d += step >> 2
            pred = max(-32768, min(32767, pred - d if nib & 8 else pred + d))
            idx = max(0, min(88, idx + IMA_INDEX[nib]))
            out.append(pred)
    if sys.byteorder == "big":
        out.byteswap()
    return out.tobytes()


def wav_bytes(pcm, rate=8000):
    return (b"RIFF" + struct.pack("<I", 36 + len(pcm)) + b"WAVEfmt " + struct.pack("<IHHIIHH", 16, 1, 1, rate, rate * 2, 2, 16)
            + b"data" + struct.pack("<I", len(pcm)) + pcm)


def beep_pcm(rate=8000):
    """The test sound: two short tones, quietish."""
    out = array.array("h")
    for f in (880, 1320):
        for i in range(rate // 4):
            out.append(int(6000 * math.sin(2 * math.pi * f * i / rate)))
        out.extend([0] * (rate // 10))
    if sys.byteorder == "big":
        out.byteswap()
    return out.tobytes()


def in_quiet(spec, now=None):
    """True inside quiet hours "HH:MM-HH:MM" (may cross midnight); "" = never quiet."""
    try:
        a, b = [x.strip() for x in (spec or "").split("-")]
        ah, am = [int(x) for x in a.split(":")]
        bh, bm = [int(x) for x in b.split(":")]
    except (ValueError, AttributeError):
        return False
    t = time.localtime(now)
    m, s, e = t.tm_hour * 60 + t.tm_min, ah * 60 + am, bh * 60 + bm
    return s <= m < e if s <= e else (m >= s or m < e)


def tts_tool():
    return shutil.which("espeak-ng") or shutil.which("espeak")


KOKORO_DIR = os.path.join(HERE, "kokoro")  # optional: the videos' voice (Kokoro, af_heart) in its own venv here


def kokoro_python():
    py = os.path.join(KOKORO_DIR, "venv", "bin", "python")
    ok = all(os.path.isfile(os.path.join(KOKORO_DIR, n)) for n in ("kokoro-v1.0.onnx", "voices-v1.0.bin"))
    return py if ok and os.path.isfile(py) else None


def kokoro_say_main(args):
    """<kokoro venv python> ycc_cache.py --kokoro-say VOICE TEXT OUT.wav (a separate, low-priority process)."""
    import soundfile
    from kokoro_onnx import Kokoro
    k = Kokoro(os.path.join(KOKORO_DIR, "kokoro-v1.0.onnx"), os.path.join(KOKORO_DIR, "voices-v1.0.bin"))
    samples, rate = k.create(args[1], voice=args[0], speed=1.0, lang="en-us")
    soundfile.write(args[2], samples, rate, subtype="PCM_16")
    return 0


def bt_devices():
    """Paired Bluetooth devices [(MAC, name)] from bluetoothctl (nothing is paired or changed here)."""
    if not shutil.which("bluetoothctl"):
        return []
    try:
        out = subprocess.run(["bluetoothctl", "devices", "Paired"], timeout=5, capture_output=True, text=True).stdout
    except (OSError, subprocess.SubprocessError):
        return []
    devs = []
    for line in out.split("\n"):
        parts = line.strip().split(" ", 2)
        if len(parts) >= 2 and parts[0] == "Device":
            devs.append([parts[1], parts[2] if len(parts) > 2 else parts[1]])
    return devs


def pipewire_user():
    """(user, runtime dir) of a logged-in user whose PipeWire is running (Bluetooth audio lives there), or None."""
    try:
        for d in sorted(os.listdir("/run/user")):
            rt = os.path.join("/run/user", d)
            if os.path.exists(os.path.join(rt, "pipewire-0")):
                import pwd
                return pwd.getpwuid(int(d)).pw_name, rt
    except (OSError, ValueError, KeyError, ImportError):
        pass
    return None


def wav_seconds(path):
    import wave
    try:
        w = wave.open(path)
        return w.getnframes() / float(w.getframerate())
    except Exception:
        return 3.0


def cast_lib():
    try:
        import importlib.util
        return importlib.util.find_spec("pychromecast") is not None
    except (ImportError, ValueError):
        return False


def speaker_cast_main(args):
    """python3 ycc_cache.py --speaker-cast NAME URL VOLUME NOINTERRUPT SECONDS (a separate process, so a stuck speaker
    never holds up the cache). Exit 0 played, 3 not found, 4 busy (something playing), 5 failed."""
    import pychromecast
    name, url, vol, noint, secs = args[0], args[1], int(args[2]), args[3] == "1", float(args[4])
    casts, browser = pychromecast.get_listed_chromecasts(friendly_names=[name], timeout=10)
    try:
        if not casts:
            print("speaker %s not found" % name)
            return 3
        cast = casts[0]
        cast.wait(timeout=10)
        if noint and not cast.is_idle:
            print("busy: %s is playing something" % (cast.status.display_name if cast.status else "it"))
            return 4
        old = cast.status.volume_level if cast.status else None
        if vol > 0:
            cast.set_volume(vol / 100.0)
        mc = cast.media_controller
        mc.play_media(url, "audio/mpeg" if url.endswith(".mp3") else "audio/wav", title="YCC")
        mc.block_until_active(timeout=10)
        time.sleep(secs + 2.5)
        if vol > 0 and old is not None:
            cast.set_volume(old)
        try:
            cast.quit_app()
        except Exception:
            pass
        print("played")
        return 0
    except Exception as ex:
        print("failed: %r" % ex)
        return 5
    finally:
        try:
            pychromecast.discovery.stop_discovery(browser)
        except Exception:
            pass


def speaker_list_main():
    import pychromecast
    casts, browser = pychromecast.get_chromecasts(timeout=8)
    print(json.dumps(sorted({c.cast_info.friendly_name if hasattr(c, "cast_info") else c.name for c in casts})))
    try:
        pychromecast.discovery.stop_discovery(browser)
    except Exception:
        pass
    return 0


class Speaker:
    """Plays clips one at a time on a worker thread; serves them to Cast speakers from a small web server."""

    def __init__(self, cache):
        self.cache = cache
        self.dir = os.path.join(DATA_DIR, "clips")
        self.q = queue.Queue(maxsize=10)
        self.http = None
        self.found = []
        self.recent = deque(maxlen=8)
        self.busy = False
        threading.Thread(target=self.worker, daemon=True).start()

    def wants(self, code, kind):
        sp = code.speaker
        return bool(sp.get("on")) and sp.get("kind") in ("cast", "local", "bluetooth") and bool(sp.get(kind, kind != "chat")) \
            and not in_quiet(sp.get("quiet"))

    def add(self, code, label, pcm=None, text=None, test=False):
        if text is not None and not tts_tool() and not (code.speaker.get("tts") == "kokoro" and kokoro_python()):
            if test:
                pcm, text = beep_pcm(), None
            else:
                self.note("%s: not read aloud (needs espeak-ng): %s" % (code.label, label))
                return
        try:
            self.q.put_nowait((dict(code.speaker), code.label, label, pcm, text))
        except queue.Full:
            self.note("%s: speaker busy, skipped %s" % (code.label, label))

    def note(self, text):
        self.recent.append({"time": time.time(), "text": text})
        log("speaker: " + text)

    def worker(self):
        while True:
            sp, where, label, pcm, text = self.q.get()
            self.busy = True
            try:
                self.play(sp, where, label, pcm, text)
            except Exception as ex:  # never stops the worker
                self.note("%s: %s failed: %r" % (where, label, ex))
            self.busy = False

    def make_clip(self, sp, pcm, text):
        os.makedirs(self.dir, exist_ok=True)
        self.tidy()
        base = os.path.join(self.dir, os.urandom(8).hex())
        if text is not None:
            text = text[:400]
            done = False
            if sp.get("tts") == "kokoro" and kokoro_python():
                # Kokoro: the voice of the videos; about 7-10 s and ~550 MB of memory per line on a Pi 5, so low
                # priority, one at a time, and the same line is made only once (kept a week).
                cache = os.path.join(DATA_DIR, "voice-cache")
                os.makedirs(cache, exist_ok=True)
                voice = sp.get("tts_voice") if isinstance(sp.get("tts_voice"), str) and sp.get("tts_voice") else "af_heart"
                kept = os.path.join(cache, hashlib.sha1((voice + "|" + text).encode("utf-8")).hexdigest() + ".wav")
                if not os.path.isfile(kept):
                    pre = (["nice", "-n", "15"] if shutil.which("nice") else []) + (["ionice", "-c3"] if shutil.which("ionice") else [])
                    r = subprocess.run(pre + [kokoro_python(), os.path.abspath(__file__), "--kokoro-say", voice, text, kept + ".part"],
                                       timeout=90, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
                    if r.returncode == 0:
                        os.replace(kept + ".part", kept)
                    else:
                        self.note("Kokoro failed (%s), using espeak-ng" % r.stderr.decode("utf-8", "replace").strip()[-80:])
                if os.path.isfile(kept):
                    shutil.copyfile(kept, base + ".wav")
                    done = True
                for n in os.listdir(cache):
                    if time.time() - os.path.getmtime(os.path.join(cache, n)) > 7 * 86400:
                        os.remove(os.path.join(cache, n))
            if not done:
                subprocess.run([tts_tool(), "-s", "150", "-w", base + ".wav", text], timeout=30,
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
            secs = max(1.0, wav_seconds(base + ".wav"))
        else:
            with open(base + ".wav", "wb") as f:
                f.write(wav_bytes(pcm))
            secs = len(pcm) / 16000.0
        path = base + ".wav"
        if sp.get("kind") == "cast" and shutil.which("ffmpeg"):  # MP3 plays on every Cast speaker
            r = subprocess.run(["ffmpeg", "-nostdin", "-loglevel", "error", "-y", "-i", path, "-ar", "22050", "-ac", "1",
                                "-b:a", "64k", base + ".mp3"], timeout=60, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            if r.returncode == 0:
                os.remove(path)
                path = base + ".mp3"
        return path, secs

    def play(self, sp, where, label, pcm, text):
        target = (sp.get("target") or "").strip()
        if sp.get("kind") == "cast" and not target:
            self.note("%s: no speaker name set" % where)
            return
        if sp.get("kind") == "bluetooth" and (not target or pipewire_user() is None or not shutil.which("pw-play")):
            self.note("%s: Bluetooth needs a paired speaker and a logged-in desktop user running PipeWire" % where)
            return
        path, secs = self.make_clip(sp, pcm, text)
        if sp.get("kind") == "cast":
            url = "http://%s:%d/clips/%s" % (self.cache.host_ip() or "127.0.0.1", self.port(), os.path.basename(path))
            self.serve()
            r = subprocess.run([sys.executable, os.path.abspath(__file__), "--speaker-cast", target, url,
                                str(int(sp.get("volume") or 0)), "1" if sp.get("no_interrupt", True) else "0", "%.1f" % secs],
                               timeout=secs + 60, capture_output=True, text=True)
            self.note("%s: %s on %s: %s" % (where, label, target, (r.stdout.strip().split("\n") or ["?"])[-1] or "exit %d" % r.returncode))
        elif sp.get("kind") == "bluetooth":
            # Untested: connect the paired speaker, then play through that user's PipeWire (where Bluetooth audio is).
            pw = pipewire_user()
            subprocess.run(["bluetoothctl", "connect", target], timeout=20, capture_output=True)
            r = subprocess.run(["runuser", "-u", pw[0], "--", "env", "XDG_RUNTIME_DIR=" + pw[1], "pw-play", path],
                               timeout=secs + 30, capture_output=True, text=True)
            self.note("%s: %s on Bluetooth %s: %s" % (where, label, target, "played" if r.returncode == 0 else r.stderr.strip()[:80]))
        else:
            cmd = ["aplay", "-q"] + (["-D", target] if target else []) + [path]
            r = subprocess.run(cmd, timeout=secs + 30, capture_output=True, text=True)
            self.note("%s: %s on this computer: %s" % (where, label, "played" if r.returncode == 0 else r.stderr.strip()[:80]))

    def tidy(self):
        try:
            for n in os.listdir(self.dir):
                p = os.path.join(self.dir, n)
                if time.time() - os.path.getmtime(p) > 600:
                    os.remove(p)
        except OSError:
            pass

    def port(self):
        try:
            return int(self.cache.cfg.get("speaker_port") or 8650)
        except (TypeError, ValueError):
            return 8650

    def serve(self):
        if self.http is not None:
            return
        folder = self.dir

        class H(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                n = self.path.split("?")[0].rsplit("/", 1)[-1]
                p = os.path.join(folder, n)
                ok = self.path.startswith("/clips/") and len(n) == 20 and n[16:] in (".mp3", ".wav") and all(c in "0123456789abcdef" for c in n[:16])
                if not ok or not os.path.isfile(p):
                    self.send_error(404)
                    return
                with open(p, "rb") as f:
                    data = f.read()
                self.send_response(200)
                self.send_header("Content-Type", "audio/mpeg" if n.endswith(".mp3") else "audio/wav")
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            def log_message(self, *a):
                pass

        self.http = http.server.ThreadingHTTPServer(("0.0.0.0", self.port()), H)
        threading.Thread(target=self.http.serve_forever, daemon=True).start()

    def find(self):
        def go():
            try:
                r = subprocess.run([sys.executable, os.path.abspath(__file__), "--speaker-list"], timeout=40,
                                   capture_output=True, text=True)
                self.found = json.loads(r.stdout.strip().split("\n")[-1])
                self.note("found %d Cast speaker(s)" % len(self.found))
            except Exception as ex:
                self.note("speaker search failed: %r" % ex)
        threading.Thread(target=go, daemon=True).start()

    def bt(self):
        if time.time() - getattr(self, "_bt_at", 0) > 120:
            self._bt_at, self._bt = time.time(), bt_devices()
        return self._bt

    def state(self):
        return {"espeak": bool(tts_tool()), "kokoro": bool(kokoro_python()), "ffmpeg": bool(shutil.which("ffmpeg")),
                "cast": cast_lib(), "bluetooth": self.bt(),
                "aplay": bool(shutil.which("aplay")), "found": self.found, "recent": list(self.recent),
                "queued": self.q.qsize() + (1 if self.busy else 0)}


# ---- storage ----

class Db:
    def __init__(self, path):
        os.makedirs(os.path.dirname(path), exist_ok=True)
        try:
            os.chmod(os.path.dirname(path), 0o700)
        except OSError:
            pass
        self.c = sqlite3.connect(path)
        self.c.executescript("""
            PRAGMA auto_vacuum=INCREMENTAL;
            PRAGMA journal_mode=WAL;
            CREATE TABLE IF NOT EXISTS messages(tag INTEGER, id INTEGER, kind INTEGER, creator TEXT, created_ms INTEGER,
                data BLOB, label TEXT, received_ms INTEGER, mine INTEGER DEFAULT 0, PRIMARY KEY(tag, id));
            CREATE INDEX IF NOT EXISTS messages_time ON messages(tag, created_ms);
            CREATE TABLE IF NOT EXISTS pois(tag INTEGER, id INTEGER, version INTEGER, lat REAL, lon REAL,
                expires_ms INTEGER, icon INTEGER, creator TEXT, editor TEXT, note TEXT, updated_ms INTEGER,
                PRIMARY KEY(tag, id));
            CREATE TABLE IF NOT EXISTS locations(tag INTEGER, callsign TEXT, fix_ms INTEGER, lat REAL, lon REAL,
                acc REAL, w3w TEXT, icon INTEGER, flags INTEGER, heard_ms INTEGER);
            CREATE INDEX IF NOT EXISTS locations_who ON locations(tag, callsign, fix_ms);
            CREATE TABLE IF NOT EXISTS members(tag INTEGER, callsign TEXT, first_ms INTEGER, last_ms INTEGER,
                PRIMARY KEY(tag, callsign));
        """)
        self.c.commit()
        if self.c.execute("PRAGMA auto_vacuum").fetchone()[0] != 2:
            self.c.execute("VACUUM")  # an older cache file: once, so freed space goes back to the disk

    def shrink(self):
        self.c.execute("PRAGMA incremental_vacuum").fetchall()
        self.c.execute("PRAGMA wal_checkpoint(TRUNCATE)").fetchall()

    def q(self, sql, args=()):
        return self.c.execute(sql, args).fetchall()

    def x(self, sql, args=()):
        cur = self.c.execute(sql, args)
        self.c.commit()
        return cur.rowcount


# ---- one code of a monitored channel ----

class Code:
    def __init__(self, ch, index, entry):
        self.channel_id = ch.get("id", "")
        self.channel_name = ch.get("callsign") or "CACHE"
        self.callsign = (ch.get("callsign") or "CACHE").strip()[:32] or "CACHE"
        self.index = index
        self.label = entry.get("label") or ("Code %d" % (index + 1))
        self.keys = keys_for(entry["code"])
        self.tag = self.keys.tag
        self.sender = random.getrandbits(64)
        self.seq = random.getrandbits(32)
        try:
            self.days = max(0, int(ch.get("days") or 0))  # 0 = the cache's own setting
        except (TypeError, ValueError):
            self.days = 0
        self.types = ch.get("types") or {}
        try:  # position history: a new point when someone moved this far or this long passed
            self.pos_m = max(5, min(5000, int(ch.get("pos_m") or 50)))
            self.pos_ms = max(1, min(1440, int(ch.get("pos_min") or 10))) * 60000
        except (TypeError, ValueError):
            self.pos_m, self.pos_ms = 50, 600000
        self.file_base = hmac.new(self.keys.mac_key, b"team-cache-file", hashlib.sha256).hexdigest()[:24]
        self.speaker = ch.get("speaker") or {}  # speaker announcements: off unless "on"
        # This service in the phones' store (<store>/.ycc_teamcache.db), like a phone's sender id (FileCache.sender).
        self.store_sender = self.keys.mac(b"team-cache-phone|ycc-cache-service").hex()
        self.store_seq = 0  # the last store item read for this code

    def name_key(self, name):
        """The store key part for a person (FileCache.nameKey)."""
        return self.keys.mac(("team-cache-name|" + name.lower()).encode("utf-8")).hex()[:16]

    def want(self, kind):
        """What this channel keeps: msgs (messages, reports, map points), locs, cot (TAK markers and positions), voice
        (the phones' voice clips in TeamCache: this service does not record voice itself). All on unless turned off."""
        return bool(self.types.get(kind, True))

    def next_seq(self):
        self.seq = (self.seq + 1) & 0xFFFFFFFF
        return self.seq


class Member:
    __slots__ = ("callsign", "first_ms", "last_ms", "prev_ms", "returned_ms", "checkin_ms", "gone", "battery",
                 "answered_ms", "status", "dirty")

    def __init__(self, callsign, first_ms, last_ms):
        self.callsign, self.first_ms, self.last_ms = callsign, first_ms, last_ms
        self.prev_ms = None      # last heard before the current stretch on air (None = never before)
        self.returned_ms = 0     # when the current stretch began
        self.checkin_ms = 0
        self.gone = False
        self.battery = -1
        self.answered_ms = 0     # last time their own catch-up digest was answered
        self.status = 0
        self.dirty = False


class Cache:
    def __init__(self):
        os.makedirs(CMD_DIR, exist_ok=True)
        self.db = Db(os.path.join(DATA_DIR, "cache.db"))
        self.started = time.time()
        self.cfg = dict(DEFAULTS)
        self.cfg_stamp = None
        self.codes = {}           # tag -> Code
        self.members = {}         # (tag, callsign lower) -> Member
        self.names = {}           # (tag, sender) -> callsign
        self.on_air = {}          # message / POI id -> when it was last put on air by anyone
        self.requested = {}       # id -> when the cache asked for it
        self.seen = OrderedDict()
        self.timers = []
        self.timer_seq = 0
        self.outbox = deque()
        self.next_send = 0.0
        self.sock = None
        self.mode = None          # "bridge" or "direct"
        self.bridge_addr = None
        self.bcast = "255.255.255.255"
        self.problem = ""
        self.counts = {"in": 0, "out": 0, "stored_messages": 0, "stored_pois": 0, "stored_locations": 0,
                       "resent": 0, "digests_answered": 0, "store_out": 0, "store_in": 0}
        self.actions = deque(maxlen=20)
        self.last_status = 0
        self.last_link_check = 0
        self.last_poke = 0
        self.last_flush = time.time()
        self.last_purge = 0
        self.last_store_read = time.time() - 25  # first look a few seconds after start
        self.last_presence = time.time() - 55     # first presence a few seconds after start
        self._ip, self._ip_at = "", 0
        self.voice_rx = {}                         # (tag, sender, txId) -> [name, [frames], last heard]
        self.speaker = Speaker(self)
        self.last_own_digest = {}
        self.load_members()

    # ---- settings ----

    def reload_config(self):
        try:
            m = os.path.getmtime(CONFIG)
        except OSError:
            m = 0
        if m == self.cfg_stamp:
            return
        self.cfg_stamp = m
        cfg = dict(DEFAULTS)
        try:
            with open(CONFIG, encoding="utf-8") as f:
                cfg.update(json.load(f))
        except (OSError, ValueError):
            pass
        self.cfg = cfg
        codes = {}
        for ch in cfg.get("channels", []):
            if not ch.get("enabled", True):
                continue
            for i, entry in enumerate(ch.get("codes", [])):
                if not (entry.get("code") or "").strip():
                    continue
                try:
                    c = Code(ch, i, entry)
                except (ValueError, KeyError):
                    continue
                old = self.codes.get(c.tag)
                if old is not None:  # keep the sender id, sequence and store place across a settings change
                    c.sender, c.seq, c.store_seq = old.sender, old.seq, old.store_seq
                codes.setdefault(c.tag, c)
        added = [c for t, c in codes.items() if t not in self.codes]
        self.codes = codes
        log("settings: %d channel code(s) on" % len(codes))
        for c in added:  # ask the team for anything the cache missed (e.g. while it was off)
            self.later(5 + random.random() * 3, lambda c=c: self.send_own_digest(c, 1440))
        self.check_link(force=True)

    def retention_ms(self, code=None):
        if code is not None and code.days:
            return code.days * DAY_MS
        try:
            return max(1, int(self.cfg.get("retention_days", 7))) * DAY_MS
        except (TypeError, ValueError):
            return 7 * DAY_MS

    # ---- network link: through the bridge if it runs, else the app port ----

    def bridge_port(self):
        if self.cfg.get("link") == "direct":
            return None
        peer = (self.cfg.get("peer") or "").strip()  # optional: a bridge or UdpRelay elsewhere, host:port
        if peer and ":" in peer:
            host, _, port = peer.rpartition(":")
            try:
                return (socket.gethostbyname(host), int(port))
            except (OSError, ValueError):
                self.problem = "bad relay address %s" % peer
                return None
        try:
            with open(BRIDGE_STATUS, encoding="utf-8") as f:
                st = json.load(f)
            if st.get("running") and time.time() - st.get("time", 0) < 15:
                return ("127.0.0.1", int(st.get("client_port") or 47400))
        except (OSError, ValueError, TypeError):
            pass
        return None

    def check_link(self, force=False):
        self.last_link_check = time.time()
        bp = self.bridge_port() if self.codes else None
        want = None if not self.codes else ("bridge" if bp else "direct")
        if self.cfg.get("link") == "bridge" and not bp and self.codes:
            want = None
            self.problem = "set to use the bridge, but the bridge is not running"
        if not force and want == self.mode and (want != "bridge" or self.bridge_addr == bp):
            return
        if self.sock is not None:
            self.sock.close()
            self.sock = None
        self.mode = want
        try:
            if want == "bridge":
                s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
                s.bind(("127.0.0.1" if bp[0] == "127.0.0.1" else "0.0.0.0", 0))
                self.bridge_addr = bp
                s.sendto(b"\0", self.bridge_addr)  # a short poke makes the bridge list us as a linked device
                self.last_poke = time.time()
                self.problem = ""
            elif want == "direct":
                port = int(self.cfg.get("app_port") or 47474)
                s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
                s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
                s.bind(("0.0.0.0", port))
                try:
                    mreq = struct.pack("4s4s", socket.inet_aton(MCAST), socket.inet_aton("0.0.0.0"))
                    s.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, mreq)
                except OSError:
                    pass
                b = self.cfg.get("broadcast") or "auto"
                self.bcast = auto_broadcast() if b == "auto" else b
                self.problem = ""
            else:
                s = None
            if s is not None:
                s.setblocking(False)
            self.sock = s
            if want:
                log("link:", want, self.bridge_addr if want == "bridge" else "%s:%s" % (self.bcast, self.cfg.get("app_port")))
        except OSError as e:
            self.sock, self.mode = None, None
            self.problem = "cannot open the network: %s" % e
            log(self.problem)

    def send_raw(self, pkt):
        self.outbox.append(pkt)

    def pump(self):
        """Sends queued packets, paced."""
        t = time.time()
        while self.outbox and t >= self.next_send:
            pkt = self.outbox.popleft()
            if self.sock is None:
                continue
            try:
                if self.mode == "bridge":
                    self.sock.sendto(pkt, self.bridge_addr)
                else:
                    self.sock.sendto(pkt, (self.bcast, int(self.cfg.get("app_port") or 47474)))
                self.counts["out"] += 1
            except OSError as e:
                self.problem = "send: %s" % e
            self.next_send = t + SEND_GAP

    def send(self, code, ptype, body, copies=1, sender=None):
        payload = name_payload(code.callsign, body)
        for _ in range(copies):
            self.send_raw(seal(code.keys, ptype, sender if sender is not None else code.sender, code.next_seq(), payload))

    def send_chat(self, code, body, copies=1):
        self.send(code, T_CHAT, body, copies)

    # ---- its own light presence: phones list it as "Team cache · online" (no position, no battery) ----

    def lan_url(self):
        """The address phones use for this server's LAN storage / team cache: the setting, else
        http://<this computer's address>:<server port>/YCC. "" when this store has no YCC server."""
        if self.cfg.get("lan_url"):
            return str(self.cfg["lan_url"]).strip()
        if not os.path.isdir(os.path.join(STORE, "YCC")) or not self.host_ip():
            return ""
        try:
            port = int(self.cfg.get("server_port") or 8647)
        except (TypeError, ValueError):
            port = 8647
        return "http://%s:%d/YCC" % (self._ip, port)

    def host_ip(self):
        """This computer's LAN address (the one its default route uses)."""
        t = time.time()
        if t - self._ip_at > 300 or not self._ip:
            self._ip_at = t
            try:
                out = subprocess.check_output(["ip", "-4", "route", "get", "1.1.1.1"], text=True).split()
                self._ip = out[out.index("src") + 1]
            except (OSError, ValueError, IndexError, subprocess.CalledProcessError):
                self._ip = ""
        return self._ip

    def phone_login(self):
        """True when the phones' LAN storage needs the login (the portal's "Ask for the login?" setting)."""
        try:
            with open(os.path.join(STORE, ".ycc_open.json")) as f:
                s = json.load(f)
            until = int(s.get("until") or 0)
            return not (s.get("phones") and (until == 0 or time.time() < until))
        except (OSError, ValueError, TypeError):
            return bool(self.cfg.get("phone_login", True))

    def presence_body(self, gone=False):
        # status (0 available, 3 goodbye), battery 255 (none), check-in 6 (every 60 s), flags bit 6 (a team cache),
        # then urlLen(1) url loginNeeded(1): older phones ignore the extra bytes.
        url = self.lan_url().encode("utf-8")[:200]
        return bytes([3 if gone else 0, 255, 6, 64, len(url)]) + url + bytes([1 if self.phone_login() else 0])

    def send_presence(self):
        body = self.presence_body()
        for code in list(self.codes.values()):
            self.send(code, T_PRESENCE, body)

    def send_goodbye(self):
        """On stop: straight out (twice), so phones drop it at once."""
        if self.sock is None:
            return
        body = self.presence_body(gone=True)
        for code in list(self.codes.values()):
            pkt = seal(code.keys, T_PRESENCE, code.sender, code.next_seq(), name_payload(code.callsign, body))
            for _ in range(2):
                try:
                    if self.mode == "bridge":
                        self.sock.sendto(pkt, self.bridge_addr)
                    else:
                        self.sock.sendto(pkt, (self.bcast, int(self.cfg.get("app_port") or 47474)))
                except OSError:
                    pass

    # ---- timers ----

    def later(self, secs, fn):
        self.timer_seq += 1
        heapq.heappush(self.timers, (time.time() + secs, self.timer_seq, fn))

    def run_timers(self):
        t = time.time()
        while self.timers and self.timers[0][0] <= t:
            _, _, fn = heapq.heappop(self.timers)
            try:
                fn()
            except Exception as e:  # one bad timer must not stop the service
                log("timer failed:", repr(e))

    # ---- receiving ----

    def first_time(self, p):
        k = p[8:20]
        if k in self.seen:
            return False
        self.seen[k] = 1
        while len(self.seen) > 6000:
            self.seen.popitem(last=False)
        return True

    def own(self, code, sender, name):
        return sender == code.sender or sender == station_id(code.sender, name)

    def on_packet(self, p):
        if len(p) < 30 or p[:3] != b"UB\x01":
            return
        tag = struct.unpack(">I", p[4:8])[0]
        code = self.codes.get(tag)
        if code is None or not self.first_time(p) or not verify(code.keys, p):
            return
        ptype = p[3]
        sender = struct.unpack(">Q", p[8:16])[0]
        self.counts["in"] += 1
        if ptype in (T_PRESENCE, T_CHAT, T_LOCATION, T_MARK):
            pl = decrypt(code.keys, p)
            if not pl or 1 + pl[0] > len(pl):
                return
            name, off = s8(pl, 0)
            if self.own(code, sender, name) or name.lower() == code.callsign.lower():
                return
            self.names[(tag, sender)] = name
            body = pl[off:]
            if ptype == T_PRESENCE:
                self.on_presence(code, name, body)
                return
            self.heard(code, name)
            try:
                if ptype == T_CHAT and body:
                    self.on_chat(code, name, body)
                elif ptype == T_LOCATION:
                    self.on_location(code, name, body)
                elif ptype == T_MARK and body:
                    self.on_mark(code, name, body)
            except (IndexError, struct.error, ValueError):
                pass  # malformed
        else:  # voice, acks, files...: only who it is (from an earlier packet); voice decrypted only for a speaker
            name = self.names.get((tag, sender))
            if name and sender != code.sender:
                self.heard(code, name)
            if ptype in (T_VOICE, T_VOICE_END) and self.speaker.wants(code, "voice"):
                self.on_voice(code, ptype, sender, decrypt(code.keys, p))

    def on_voice(self, code, ptype, sender, pl):
        """Collects one transmission's frames; played when it ends (VOICE_END, or 1.5 s without frames)."""
        if not pl or 1 + pl[0] + 4 > len(pl):
            return
        name, off = s8(pl, 0)
        if self.own(code, sender, name):
            return
        key = (code.tag, sender, pl[off:off + 4])
        if ptype == T_VOICE:
            rx = self.voice_rx.get(key)
            if rx is None:
                rx = self.voice_rx[key] = [name, [], 0]
            if len(rx[1]) < 1500:  # 60 s at most
                rx[1].append(pl[off + 4:])
            rx[2] = time.time()
        elif key in self.voice_rx:
            self.voice_done(code, key)

    def voice_done(self, code, key):
        name, frames, _ = self.voice_rx.pop(key)
        if len(frames) >= 10:  # 0.4 s or more
            self.speaker.add(code, "voice from %s (%d s)" % (name, max(1, len(frames) // 25)),
                             pcm=b"".join(adpcm_decode(f) for f in frames))

    def member(self, code, name):
        k = (code.tag, name.lower())
        m = self.members.get(k)
        if m is None:
            m = self.members[k] = Member(name, now_ms(), 0)
        return m

    def heard(self, code, name, gone=False):
        t = now_ms()
        m = self.member(code, name)
        was = m.last_ms
        m.callsign = name
        m.last_ms = t
        m.dirty = True
        if gone:
            m.gone = True
            return m
        back = m.gone or not was or t - was > max(RETURN_GAP_MS, 2 * m.checkin_ms + 30000)
        m.gone = False
        if back:
            m.prev_ms = was or None
            m.returned_ms = t
            log("%s: %s %s" % (code.label, name, "back after %d min" % ((t - was) // 60000) if was else "first heard"))
            self.later(8, lambda: self.on_return(code, m, t))
        return m

    def on_presence(self, code, name, body):
        if body and body[0] == 3:  # goodbye
            self.heard(code, name, gone=True)
            return
        m = self.heard(code, name)
        if len(body) >= 2:
            m.status = body[0]
            m.battery = body[1] if body[1] <= 100 else -1
        if len(body) >= 3:
            v = body[2]
            m.checkin_ms = 0 if v == 0 else (v * 10000 if v <= 180 else (v - 150) * 60000)

    # ---- messages ----

    def on_chat(self, code, name, b):
        kind = b[0]
        if kind in (K_TEXT, K_REPORT, K_ACKMSG):
            mid, age = struct.unpack(">qq", b[1:17])
            creator, o = s8(b, 17)
            n = struct.unpack(">H", b[o:o + 2])[0]
            data = b[o + 2:o + 2 + n]
            t = now_ms()
            self.on_air[mid] = time.time()
            self.requested.pop(mid, None)
            if t - max(0, age) < t - self.retention_ms(code) or not code.want("msgs"):
                return
            label = report_title(data) if kind == K_REPORT else ""
            if self.db.x("INSERT OR IGNORE INTO messages(tag,id,kind,creator,created_ms,data,label,received_ms) "
                         "VALUES(?,?,?,?,?,?,?,?)", (code.tag, mid, kind, creator, t - max(0, age), data, label, t)):
                self.counts["stored_messages"] += 1
                if kind != K_ACKMSG:
                    self.store_message(code, kind, mid, creator, t - max(0, age), data)
                if kind == K_TEXT and age < 120000:  # said live, not a catch-up: maybe read it aloud
                    self.announce(code, creator, data)
        elif kind == K_DIGEST:
            self.on_digest(code, name, b)
        elif kind == K_REQUEST:
            self.on_request(code, b)

    def announce(self, code, creator, data):
        text = bytes(data).decode("utf-8", "replace").strip()
        if text.startswith("[say]"):
            if self.speaker.wants(code, "say"):
                self.speaker.add(code, "read-aloud from %s" % creator, text=text[5:].strip())
        elif self.speaker.wants(code, "chat"):
            self.speaker.add(code, "message from %s" % creator, text="%s says: %s" % (creator, text))

    def message_body(self, row):
        kind, mid, creator, created, data = row
        c = creator.encode("utf-8")[:32]
        return (bytes([kind]) + struct.pack(">qq", mid, max(0, now_ms() - created)) + bytes([len(c)]) + c
                + struct.pack(">H", len(data)) + bytes(data))

    def send_message(self, code, mid):
        row = self.db.q("SELECT kind,id,creator,created_ms,data FROM messages WHERE tag=? AND id=?", (code.tag, mid))
        if not row:
            return False
        self.on_air[mid] = time.time()
        self.send_chat(code, self.message_body(row[0]), copies=2)
        self.counts["resent"] += 1
        return True

    # ---- map points ----

    def on_mark(self, code, name, b, from_store=False):
        op = b[0]
        if op == 2 and not from_store:  # sync request: everyone answers with all their points
            self.later(0.3 + random.random() * 1.5, lambda: self.send_all_pois(code))
            return
        if op != 1:
            return
        pid, ver, lat, lon, left, icon = struct.unpack(">qiddqB", b[1:38])
        creator, o = s8(b, 38)
        editor, o = s8(b, o)
        n = struct.unpack(">H", b[o:o + 2])[0]
        note = b[o + 2:o + 2 + n].decode("utf-8", "replace")
        if not (-90 <= lat <= 90 and -180 <= lon <= 180):
            return
        if not from_store:
            self.on_air[pid] = time.time()
        self.requested.pop(pid, None)
        if not code.want("cot" if "[tak:" in note else "msgs"):
            return
        t = now_ms()
        expires = 0 if left < 0 else t + left
        old = self.db.q("SELECT version FROM pois WHERE tag=? AND id=?", (code.tag, pid))
        if old and old[0][0] >= ver:
            return
        self.db.x("INSERT OR REPLACE INTO pois(tag,id,version,lat,lon,expires_ms,icon,creator,editor,note,updated_ms) "
                  "VALUES(?,?,?,?,?,?,?,?,?,?,?)", (code.tag, pid, ver, lat, lon, expires, icon, creator, editor, note, t))
        self.counts["stored_pois"] += 1
        if not from_store and "[personal]" not in note:
            row = (pid, ver, lat, lon, expires, icon, creator, editor, note)
            self.store_put(code, [(3, "p%016x" % (pid & 0xFFFFFFFFFFFFFFFF), ver, t,
                                   b"\x03" + struct.pack(">q", t) + self.poi_body(row))])

    def poi_body(self, r):
        pid, ver, lat, lon, expires, icon, creator, editor, note = r
        left = -1 if expires == 0 else max(0, expires - now_ms())
        c, e, n = creator.encode()[:32], editor.encode()[:32], note.encode()[:600]
        return (b"\x01" + struct.pack(">qiddqB", pid, ver, lat, lon, left, icon) + bytes([len(c)]) + c
                + bytes([len(e)]) + e + struct.pack(">H", len(n)) + n)

    POI_COLS = "id,version,lat,lon,expires_ms,icon,creator,editor,note"

    def send_poi(self, code, pid):
        r = self.db.q("SELECT %s FROM pois WHERE tag=? AND id=?" % self.POI_COLS, (code.tag, pid))
        if not r or "[personal]" in r[0][8]:
            return False
        self.on_air[pid] = time.time()
        self.send(code, T_MARK, self.poi_body(r[0]))
        self.counts["resent"] += 1
        return True

    def send_all_pois(self, code):
        t = now_ms()
        for r in self.db.q("SELECT %s FROM pois WHERE tag=? AND (expires_ms=0 OR expires_ms>?)" % self.POI_COLS, (code.tag, t)):
            if "[personal]" not in r[8]:
                self.send(code, T_MARK, self.poi_body(r))

    # ---- positions ----

    def on_location(self, code, name, b):
        if len(b) < 29:
            return
        lat, lon, acc, age = struct.unpack(">ddfq", b[:28])
        wl = min(b[28], len(b) - 29)
        w3w = b[29:29 + wl].decode("utf-8", "replace")
        io = 29 + wl
        icon = b[io] if len(b) > io else 255
        flags = b[io + 1] if len(b) > io + 1 else 0
        if not (-90 <= lat <= 90 and -180 <= lon <= 180):
            return
        self.put_location(code, name, now_ms() - max(0, age), lat, lon, acc, w3w, icon, flags)

    def put_location(self, code, name, fix, lat, lon, acc, w3w, icon, flags, from_store=False):
        if not code.want("cot" if name.endswith("(TAK)") else "locs"):
            return
        t = now_ms()
        last = self.db.q("SELECT fix_ms,lat,lon,rowid FROM locations WHERE tag=? AND callsign=? ORDER BY fix_ms DESC LIMIT 2",
                         (code.tag, name))
        if last and abs(last[0][0] - fix) < 3000 and abs(last[0][1] - lat) < 1e-7 and abs(last[0][2] - lon) < 1e-7:
            return  # the second copy
        if last and fix < last[0][0] - 3000:
            if from_store and t - fix < self.retention_ms(code) and not self.db.q(
                    "SELECT 1 FROM locations WHERE tag=? AND callsign=? AND fix_ms BETWEEN ? AND ?",
                    (code.tag, name, fix - 60000, fix + 60000)):  # an older point from elsewhere: into the history
                self.db.x("INSERT INTO locations(tag,callsign,fix_ms,lat,lon,acc,w3w,icon,flags,heard_ms) "
                          "VALUES(?,?,?,?,?,?,?,?,?,?)", (code.tag, name, fix, lat, lon, acc, w3w, icon, flags, t))
            return  # older than what we have
        # Thinned history: the newest row follows the person until they are pos_m metres or pos_ms from the point
        # before it; then it stays and the next fix starts a new row. So the history has a point every 50 m / 10 min
        # (the channel's setting) and the newest position is always current.
        if len(last) == 2:
            tail, prev = last
            if metres(prev[1], prev[2], tail[1], tail[2]) < code.pos_m and tail[0] - prev[0] < code.pos_ms:
                self.db.x("UPDATE locations SET fix_ms=?,lat=?,lon=?,acc=?,w3w=?,icon=?,flags=?,heard_ms=? WHERE rowid=?",
                          (fix, lat, lon, acc, w3w, icon, flags, t, tail[3]))
                return
        self.db.x("INSERT INTO locations(tag,callsign,fix_ms,lat,lon,acc,w3w,icon,flags,heard_ms) VALUES(?,?,?,?,?,?,?,?,?,?)",
                  (code.tag, name, fix, lat, lon, acc, w3w, icon, flags, t))
        self.counts["stored_locations"] += 1
        if not from_store and not flags & 2:  # a new history point heard first hand (not a relayed one): into the store
            n, w = name.encode("utf-8")[:32], (w3w or "").encode("utf-8")[:100]
            payload = (b"\x0b" + struct.pack(">q", fix) + bytes([len(n)]) + n + struct.pack(">ddf", lat, lon, acc or 0.0)
                       + bytes([len(w)]) + w + bytes([icon if icon is not None and 0 <= icon < 256 else 255]))
            self.store_put(code, [(11, "l" + code.name_key(name), fix // 1000, fix, payload)])

    def send_positions(self, code, skip):
        """Last positions (24 h) of people not on air now, as positions relayed by a YCC station."""
        t = now_ms()
        rows = self.db.q("SELECT callsign,MAX(fix_ms) FROM locations WHERE tag=? AND fix_ms>? GROUP BY callsign",
                         (code.tag, t - min(DAY_MS, self.retention_ms(code))))
        n = 0
        for who, fix in rows:
            if not code.want("cot" if who.endswith("(TAK)") else "locs"):
                continue
            m = self.members.get((code.tag, who.lower()))
            if who.lower() == skip.lower() or (m and self.online(m, t)):
                continue
            r = self.db.q("SELECT lat,lon,acc,w3w,icon,flags FROM locations WHERE tag=? AND callsign=? AND fix_ms=?",
                          (code.tag, who, fix))[0]
            w = (r[3] or "").encode()[:100]
            nb = who.encode("utf-8")[:32]
            body = (struct.pack(">ddfq", r[0], r[1], r[2] or 0.0, max(0, t - fix)) + bytes([len(w)]) + w
                    + bytes([r[4] if r[4] is not None else 255, ((r[5] or 0) & 1) | 2, 2]))
            pkt_payload = bytes([len(nb)]) + nb + body
            sid = station_id(code.sender, who)
            for _ in range(2):
                self.send_raw(seal(code.keys, T_LOCATION, sid, code.next_seq(), pkt_payload))
            n += 1
        return n

    # ---- catch-up sync (the app's DIGEST / REQUEST) ----

    def items_since(self, code, since):
        """[(type, id, version, time ms, creator, label, live)] the cache holds from `since`."""
        out = []
        since = max(since, now_ms() - self.retention_ms(code))
        for kind, mid, creator, created, label in self.db.q(
                "SELECT kind,id,creator,created_ms,label FROM messages WHERE tag=? AND created_ms>=? ORDER BY created_ms",
                (code.tag, since)):
            if not code.want("msgs"):
                break
            out.append((D_REPORT if kind == K_REPORT else D_TEXT, mid, 0, created, creator, label or "", True))
        t = now_ms()
        for pid, ver, expires, creator, note, updated in self.db.q(
                "SELECT id,version,expires_ms,creator,note,updated_ms FROM pois WHERE tag=? AND updated_ms>=?", (code.tag, since)):
            if "[personal]" in note or not code.want("cot" if "[tak:" in note else "msgs"):
                continue
            first = note.split("\n")[0].strip()
            out.append((D_POI, pid, ver, updated, creator, first[:40], expires == 0 or expires > t))
        return out

    def send_digest(self, code, items, ask=False, window_min=30):
        t = now_ms()
        flags = (1 | (min(127, (window_min + 11) // 12) << 1)) if ask else 0
        i = 0
        while True:
            entries, count = b"", 0
            while i < len(items) and count < 255:
                typ, mid, ver, tm, creator, label = items[i][:6]
                c, lb = creator.encode("utf-8")[:32], label.encode("utf-8")[:40]
                one = (bytes([typ]) + struct.pack(">qiI", mid, ver, max(0, (t - tm) // 1000) & 0xFFFFFFFF)
                       + bytes([len(c)]) + c + bytes([len(lb)]) + lb)
                if len(entries) + len(one) > MAX_BODY - 3:
                    break
                entries += one
                count += 1
                i += 1
            self.send_chat(code, bytes([K_DIGEST, flags, count]) + entries)
            if i >= len(items):
                break

    def send_own_digest(self, code, window_min):
        """Asks the team for what the cache lacks: lists what it holds; phones answer with the rest."""
        if self.codes.get(code.tag) is not code:
            return
        self.last_own_digest[code.tag] = time.time()
        items = [x for x in self.items_since(code, now_ms() - window_min * 60000) if x[6]]
        self.send_digest(code, items, ask=True, window_min=window_min)

    def lacks(self, code, typ, mid, ver):
        if typ == D_POI:
            r = self.db.q("SELECT version FROM pois WHERE tag=? AND id=?", (code.tag, mid))
            return not r or r[0][0] < ver
        if typ in (D_TEXT, D_REPORT):
            if not code.want("msgs"):
                return False
            return not self.db.q("SELECT 1 FROM messages WHERE tag=? AND id=?", (code.tag, mid))
        return False  # files are never resent by the app's catch-up

    def on_digest(self, code, name, b):
        flags, count = b[1], b[2]
        o, t = 3, now_ms()
        theirs, want = {}, []
        for _ in range(count):
            typ = b[o]
            mid, ver, age = struct.unpack(">qiI", b[o + 1:o + 17])
            o += 17
            _, o = s8(b, o)  # creator
            _, o = s8(b, o)  # label
            theirs[mid] = ver
            if t - age * 1000 < t - self.retention_ms(code):
                continue
            if self.lacks(code, typ, mid, ver):
                at = self.requested.get(mid)
                if at is None or time.time() - at > 30:
                    self.requested[mid] = time.time()
                    want.append((typ, mid))
        if want:
            self.later(0.2 + random.random() * 1.5, lambda: self.send_request(code, want))
        if flags & 1:
            m = self.member(code, name)
            window = ((flags >> 1) * 12 or 30) * 60000
            if m.returned_ms and t - m.returned_ms < 600000:  # back from a gap: everything since they left
                window = max(window, (t - m.prev_ms + 60000) if m.prev_ms else DAY_MS)
            window = min(window, self.retention_ms(code))
            missing = []
            for it in self.items_since(code, t - window):
                typ, mid, ver, live = it[0], it[1], it[2], it[6]
                if mid not in theirs:
                    if live:  # a deleted point they do not have needs no tombstone
                        missing.append(it)
                elif typ == D_POI and theirs[mid] < ver:
                    missing.append(it)
            m.answered_ms = time.time()
            if missing:
                self.counts["digests_answered"] += 1
                self.later(0.3 + random.random() * 0.9, lambda: self.send_digest(code, missing))

    def send_request(self, code, want):
        for s in range(0, len(want), 100):
            part = want[s:s + 100]
            self.send_chat(code, bytes([K_REQUEST, len(part)]) + b"".join(bytes([t]) + struct.pack(">q", i) for t, i in part))

    def on_request(self, code, b):
        n, asked = b[1], time.time()
        for k in range(n):
            typ = b[2 + k * 9]
            mid = struct.unpack(">q", b[3 + k * 9:11 + k * 9])[0]

            def go(typ=typ, mid=mid):
                last = self.on_air.get(mid)
                if last is not None and last >= asked:
                    return  # someone else sent it meanwhile
                if typ == D_POI:
                    self.send_poi(code, mid)
                else:
                    self.send_message(code, mid)
            self.later(0.05 + random.random() * 0.25, go)

    def on_return(self, code, m, back_ms):
        """Someone came back (or is new): if their phone did not ask, tell them what they missed."""
        if self.codes.get(code.tag) is not code or m.returned_ms != back_ms:
            return
        t = now_ms()
        if m.answered_ms * 1000 < back_ms:
            since = (m.prev_ms - 60000) if m.prev_ms else t - DAY_MS
            since = max(since, t - self.retention_ms(code))
            items = [x for x in self.items_since(code, since) if x[6]]
            if items:
                self.send_digest(code, items)
                self.act_log("%s: %s back, offered %d item(s)" % (code.label, m.callsign, len(items)))
        if self.cfg.get("replay_locations", True) and (code.want("locs") or code.want("cot")):
            self.later(2, lambda: self.send_positions(code, m.callsign))

    # ---- people ----

    def online(self, m, t):
        return not m.gone and t - m.last_ms < max(ONLINE_MS, 2 * m.checkin_ms + 30000)

    def load_members(self):
        for tag, callsign, first, last in self.db.q("SELECT tag,callsign,first_ms,last_ms FROM members"):
            self.members[(tag, callsign.lower())] = Member(callsign, first, last)

    def flush_members(self):
        rows = [(tag, m.callsign, m.first_ms, m.last_ms) for (tag, _), m in self.members.items() if m.dirty]
        for (tag, _), m in self.members.items():
            m.dirty = False
        if rows:
            self.db.c.executemany("INSERT OR REPLACE INTO members(tag,callsign,first_ms,last_ms) VALUES(?,?,?,?)", rows)
            self.db.c.commit()

    def purge(self):
        t_ms = now_ms()
        longest = self.retention_ms()
        for tag, code in self.codes.items():  # each channel's own cache time
            c = t_ms - self.retention_ms(code)
            longest = max(longest, self.retention_ms(code))
            self.db.x("DELETE FROM messages WHERE tag=? AND created_ms<?", (tag, c))
            self.db.x("DELETE FROM pois WHERE tag=? AND updated_ms<? AND expires_ms<>0 AND expires_ms<?", (tag, c, t_ms))
            self.db.x("DELETE FROM locations WHERE tag=? AND fix_ms<?", (tag, c))
        cut = t_ms - self.retention_ms()
        live = list(self.codes)
        others = " AND tag NOT IN (%s)" % ",".join("?" * len(live)) if live else ""
        self.db.x("DELETE FROM messages WHERE created_ms<?" + others, [cut] + live)
        self.db.x("DELETE FROM pois WHERE updated_ms<? AND expires_ms<>0 AND expires_ms<?" + others, [cut, t_ms] + live)
        self.db.x("DELETE FROM locations WHERE fix_ms<?" + others, [cut] + live)
        cut = t_ms - longest
        self.db.x("DELETE FROM members WHERE last_ms<?", (cut,))
        self.tidy_voice()
        for k in [k for k, m in self.members.items() if m.last_ms < cut]:
            del self.members[k]
        t = time.time()
        for d in (self.on_air, self.requested):
            for k in [k for k, v in d.items() if t - v > 600]:
                del d[k]
        # A safety net on the (already thinned) history: at most 5000 positions per person.
        for tag, who, n in self.db.q("SELECT tag,callsign,COUNT(*) FROM locations GROUP BY tag,callsign HAVING COUNT(*)>5000"):
            self.db.x("DELETE FROM locations WHERE rowid IN (SELECT rowid FROM locations WHERE tag=? AND callsign=? "
                      "ORDER BY fix_ms LIMIT ?)", (tag, who, n - 5000))
        # Channels taken off the Team cache tab: forgotten after 30 days (their messages are past any cache time).
        idle = t_ms - 30 * DAY_MS
        for tbl, col in (("messages", "received_ms"), ("pois", "updated_ms"), ("locations", "heard_ms")):
            self.db.x("DELETE FROM %s WHERE %s<?%s" % (tbl, col, others), [idle] + live)
        self.db.shrink()

    # ---- the phones' store (<store>/.ycc_teamcache.db, kept by the YCC server for phones with Team cache on) ----
    # What this service hears goes in as the phones' own items would (sealed with the channel code, same keys, so a
    # phone or this service seeing it twice keeps one); what phones uploaded from elsewhere comes back into this cache,
    # so its on-air replays include it. Never creates the store: only when the YCC server made one.

    def store_db(self):
        p = os.path.join(STORE, ".ycc_teamcache.db")
        if not os.path.isfile(p):
            return None
        try:
            return sqlite3.connect(p, timeout=5)
        except sqlite3.Error:
            return None

    def store_put(self, code, recs):
        """recs: [(type, key, version, time ms, payload)]. Skips keys the store already has at that version or higher."""
        c = self.store_db()
        if c is None:
            return 0
        n, t = 0, now_ms()
        try:
            try:
                for typ, key, ver, tm, payload in recs:
                    old = c.execute("SELECT ver FROM items WHERE ch=? AND k=?", (code.file_base, key)).fetchone()
                    if old is not None and old[0] >= ver:
                        continue
                    data = seal(code.keys, 0x40, random.getrandbits(64), 0, payload)
                    c.execute("INSERT OR REPLACE INTO items(ch,k,ver,type,time_ms,sender,size,received_ms,data) "
                              "VALUES(?,?,?,?,?,?,?,?,?)", (code.file_base, key, ver, typ, tm, code.store_sender, len(data), t, data))
                    n += 1
                if n:
                    keep = max(1, min(30, self.retention_ms(code) // DAY_MS))
                    c.execute("INSERT INTO channels(ch, keep_days, last_ms) VALUES(?,?,?) ON CONFLICT(ch) DO UPDATE SET "
                              "keep_days=MIN(MAX(keep_days, excluded.keep_days), 30), last_ms=excluded.last_ms",
                              (code.file_base, keep, t))
                c.commit()
            finally:
                c.close()
        except sqlite3.Error as ex:
            log("store write: %s" % ex)
            return 0
        self.counts["store_out"] = self.counts.get("store_out", 0) + n
        return n

    def store_message(self, code, kind, mid, creator, created, data):
        if kind not in (K_TEXT, K_REPORT):
            return
        cb = creator.encode("utf-8")[:32]
        payload = (b"\x01" + struct.pack(">qBq", created, kind, mid) + bytes([len(cb)]) + cb
                   + struct.pack(">H", len(data)) + bytes(data))
        self.store_put(code, [(1, "m%016x" % (mid & 0xFFFFFFFFFFFFFFFF), 0, created, payload)])

    def read_store(self):
        """Items phones put in the store (not this service's own) since the last look, into this cache."""
        if not self.codes:
            return
        c = self.store_db()
        if c is None:
            return
        got = 0
        try:
            try:
                top = c.execute("SELECT MAX(seq) FROM items").fetchone()[0] or 0
                for code in list(self.codes.values()):
                    if code.store_seq > top:  # the store was emptied: start again
                        code.store_seq = 0
                    since = now_ms() - self.retention_ms(code)
                    for _ in range(10):
                        rows = c.execute("SELECT seq,type,time_ms,data FROM items WHERE ch=? AND seq>? AND sender<>? "
                                         "AND type IN (1,3,11) ORDER BY seq LIMIT 500",
                                         (code.file_base, code.store_seq, code.store_sender)).fetchall()
                        for seq, typ, tm, data in rows:
                            code.store_seq = seq
                            if tm >= since or typ == 3:
                                got += self.take_store_item(code, bytes(data))
                        if len(rows) < 500:
                            break
            finally:
                c.close()
        except sqlite3.Error as ex:
            log("store read: %s" % ex)
        if got:
            self.counts["store_in"] = self.counts.get("store_in", 0) + got

    def take_store_item(self, code, p):
        if len(p) < 31 or p[3] != 0x40 or struct.unpack(">I", p[4:8])[0] != code.tag or not verify(code.keys, p):
            return 0
        b = decrypt(code.keys, p)
        try:
            typ, tm = b[0], struct.unpack(">q", b[1:9])[0]
            if typ == 1:  # message
                if not code.want("msgs"):
                    return 0
                kind, mid = struct.unpack(">Bq", b[9:18])
                creator, o = s8(b, 18)
                n = struct.unpack(">H", b[o:o + 2])[0]
                data = b[o + 2:o + 2 + n]
                if kind not in (K_TEXT, K_REPORT):
                    return 0
                label = report_title(data) if kind == K_REPORT else ""
                if self.db.x("INSERT OR IGNORE INTO messages(tag,id,kind,creator,created_ms,data,label,received_ms) "
                             "VALUES(?,?,?,?,?,?,?,?)", (code.tag, mid, kind, creator, tm, data, label, now_ms())):
                    self.counts["stored_messages"] += 1
                    return 1
                return 0
            if typ == 3:  # map point; its time left was counted from the upload
                body = bytearray(b[9:])
                left = struct.unpack(">q", bytes(body[29:37]))[0]
                if left >= 0:
                    body[29:37] = struct.pack(">q", max(0, left - max(0, now_ms() - tm)))
                before = self.counts["stored_pois"]
                self.on_mark(code, "", bytes(body), from_store=True)
                return self.counts["stored_pois"] - before
            if typ == 11:  # position
                name, o = s8(b, 9)
                lat, lon, acc = struct.unpack(">ddf", b[o:o + 20])
                w3w, o = s8(b, o + 20)
                icon = b[o] if len(b) > o else 255
                if not name or not (-90 <= lat <= 90 and -180 <= lon <= 180):
                    return 0
                before = self.db.c.total_changes
                self.put_location(code, name, tm, lat, lon, acc, w3w, icon, 2, from_store=True)
                return 1 if self.db.c.total_changes != before else 0
        except (struct.error, IndexError):
            return 0
        return 0

    def tidy_voice(self):
        """The phones' voice clips for the channels here, in the server's team cache store (<store>/.ycc_teamcache.db):
        older than the channel's cache time, or all of them when the channel does not keep voice, are removed."""
        p = os.path.join(STORE, ".ycc_teamcache.db")
        if not os.path.isfile(p) or not self.codes:
            return
        try:
            c = sqlite3.connect(p, timeout=10)
            try:
                for code in self.codes.values():
                    if code.want("voice"):
                        n = c.execute("DELETE FROM voice WHERE ch=? AND time_ms<?",
                                      (code.file_base, now_ms() - self.retention_ms(code))).rowcount
                    else:
                        n = c.execute("DELETE FROM voice WHERE ch=?", (code.file_base,)).rowcount
                    if n > 0:
                        self.act_log("%s: removed %d voice clip(s) from the store" % (code.label, n))
                c.commit()
            finally:
                c.close()
        except sqlite3.Error as ex:
            log("voice tidy: %s" % ex)
    # ---- commands from the admin page ----

    def act_log(self, text):
        self.actions.append({"time": time.time(), "text": text})
        log(text)

    def commands(self):
        if not os.path.isfile(os.path.join(DATA_DIR, "cache.db")):  # the store was erased: start a fresh database
            self.db.c.close()
            self.db = Db(os.path.join(DATA_DIR, "cache.db"))
            self.members.clear()
        try:
            os.makedirs(CMD_DIR, exist_ok=True)
            names = sorted(n for n in os.listdir(CMD_DIR) if n.endswith(".json"))
        except OSError:
            return
        for n in names:
            p = os.path.join(CMD_DIR, n)
            try:
                with open(p, encoding="utf-8") as f:
                    c = json.load(f)
            except (OSError, ValueError):
                c = None
            try:
                os.remove(p)
            except OSError:
                pass
            if isinstance(c, dict):
                try:
                    self.command(c)
                except Exception as e:
                    self.act_log("command failed: %r" % e)

    def code_of(self, channel_id, index):
        for c in self.codes.values():
            if c.channel_id == channel_id and c.index == index:
                return c
        return None

    def command(self, c):
        what = c.get("cmd")
        if what == "send":
            text = (c.get("text") or "").strip()
            targets = [x for x in self.codes.values() if x.channel_id == c.get("channel")
                       and (c.get("code") in (None, "all") or x.index == int(c.get("code")))]
            if not text or not targets:
                self.act_log("message not sent: %s" % ("empty" if not text else "that channel code is off or unknown"))
                return
            if c.get("say"):
                text = "[say] " + text
            data = text.encode("utf-8")[:1000]
            for code in targets:
                mid = struct.unpack(">q", os.urandom(8))[0]
                t = now_ms()
                self.db.x("INSERT INTO messages(tag,id,kind,creator,created_ms,data,label,received_ms,mine) "
                          "VALUES(?,?,?,?,?,?,?,?,1)", (code.tag, mid, K_TEXT, code.callsign, t, data, "", t))
                self.send_message(code, mid)
                if code.want("msgs"):
                    self.store_message(code, K_TEXT, mid, code.callsign, t, data)
                self.act_log("sent as %s on %s: %s" % (code.callsign, code.label, text[:60]))
        elif what == "clear":
            ch = c.get("channel")
            tags = [x.tag for x in self.codes.values() if ch in (None, "*", x.channel_id)]
            if ch in (None, "*"):
                for t in ("messages", "pois", "locations", "members"):
                    self.db.x("DELETE FROM %s" % t)
                self.members.clear()
            else:
                for tag in tags:
                    for t in ("messages", "pois", "locations", "members"):
                        self.db.x("DELETE FROM %s WHERE tag=?" % t, (tag,))
                    for k in [k for k in self.members if k[0] == tag]:
                        del self.members[k]
            self.act_log("cache cleared (%s)" % ("everything" if ch in (None, "*") else "one channel"))
        elif what == "speaker_test":
            targets = [x for x in self.codes.values() if x.channel_id == c.get("channel")]
            if not targets or targets[0].speaker.get("kind") not in ("cast", "local", "bluetooth"):
                self.act_log("speaker test: that channel is off or has no speaker set")
                return
            code = targets[0]
            self.speaker.add(code, "test", text="This is the %s team cache speaker test." % code.callsign, test=True)
            self.act_log("speaker test queued for %s" % code.label)
        elif what == "speaker_find":
            self.speaker.find()
        elif what == "sync":
            for code in self.codes.values():
                self.send_own_digest(code, 1440)
            self.act_log("asked the team for anything missed (last 24 h)")

    # ---- state for the admin page ----

    def status(self):
        t = now_ms()
        chans = {}
        for ch in self.cfg.get("channels", []):
            cid = ch.get("id", "")
            out = {"id": cid, "codes": []}
            for i, entry in enumerate(ch.get("codes", [])):
                if not (entry.get("code") or "").strip():
                    continue
                k = keys_for(entry["code"])
                tag = k.tag
                live = ch.get("enabled", True) and tag in self.codes and self.codes[tag].channel_id == cid
                ms = [m for (tg, _), m in self.members.items() if tg == tag]
                ms.sort(key=lambda m: -m.last_ms)
                msgs = self.db.q("SELECT COUNT(*) FROM messages WHERE tag=? AND kind<>?", (tag, K_ACKMSG))[0][0]
                pois = self.db.q("SELECT COUNT(*) FROM pois WHERE tag=? AND (expires_ms=0 OR expires_ms>?)", (tag, t))[0][0]
                locs = self.db.q("SELECT COUNT(DISTINCT callsign) FROM locations WHERE tag=?", (tag,))[0][0]
                last_msg = self.db.q("SELECT MAX(created_ms) FROM messages WHERE tag=?", (tag,))[0][0]
                people = []
                for m in ms[:40]:
                    fix = self.db.q("SELECT fix_ms,lat,lon FROM locations WHERE tag=? AND callsign=? ORDER BY fix_ms DESC LIMIT 1",
                                    (tag, m.callsign))
                    people.append({"callsign": m.callsign, "ago": (t - m.last_ms) // 1000, "online": self.online(m, t),
                                   "battery": m.battery, "fix_ago": (t - fix[0][0]) // 1000 if fix else None,
                                   "lat": fix[0][1] if fix else None, "lon": fix[0][2] if fix else None})
                out["codes"].append({"index": i, "label": entry.get("label") or "Code %d" % (i + 1), "tag": "%08x" % tag,
                                     "listening": bool(live), "now": sum(1 for m in ms if self.online(m, t)),
                                     "day": sum(1 for m in ms if t - m.last_ms < DAY_MS), "messages": msgs, "pois": pois,
                                     "locations": locs, "last_message_ago": (t - last_msg) // 1000 if last_msg else None,
                                     "people": people})
            chans[cid] = out
        return {"time": time.time(), "running": True, "version": VERSION, "started": self.started, "pid": os.getpid(),
                "mode": self.mode or "idle", "bridge": "%s:%d" % self.bridge_addr if self.mode == "bridge" else "",
                "broadcast": self.bcast if self.mode == "direct" else "", "problem": self.problem, "counts": self.counts,
                "channels": chans, "actions": list(self.actions), "listening": len(self.codes), "speaker": self.speaker.state(),
                "db_bytes": os.path.getsize(os.path.join(DATA_DIR, "cache.db")) if os.path.isfile(os.path.join(DATA_DIR, "cache.db")) else 0}

    # ---- main loop ----

    def step(self):
        t = time.time()
        self.reload_config()
        if t - self.last_link_check > 5:
            self.check_link()
        if self.mode == "bridge" and t - self.last_poke > 20 and self.sock is not None:
            try:
                self.sock.sendto(b"\0", self.bridge_addr)
            except OSError:
                pass
            self.last_poke = t
        wait = 0.5
        if self.timers:
            wait = min(wait, max(0.0, self.timers[0][0] - t))
        if self.outbox:
            wait = min(wait, max(0.0, self.next_send - t))
        if self.sock is not None:
            r, _, _ = select.select([self.sock], [], [], wait)
            if r:
                for _ in range(200):  # the socket is non-blocking: read what is waiting
                    try:
                        p, _src = self.sock.recvfrom(4096)
                    except OSError:
                        break
                    self.on_packet(p)
        else:
            time.sleep(wait)
        self.run_timers()
        self.pump()
        if t - self.last_status >= 3:
            self.last_status = t
            self.commands()
            write_status(self.status())
        if t - self.last_flush > 30:
            self.last_flush = t
            self.flush_members()
        for key in [k for k, rx in self.voice_rx.items() if t - rx[2] > 1.5]:
            code = self.codes.get(key[0])
            if code is None:
                self.voice_rx.pop(key, None)
            else:
                self.voice_done(code, key)
        if t - self.last_presence >= 60:
            self.last_presence = t
            self.send_presence()
        if t - self.last_store_read > 30:
            self.last_store_read = t
            self.read_store()
        if t - self.last_purge > 3600:
            self.last_purge = t
            self.purge()
        for code in list(self.codes.values()):  # every 10 minutes: anything new the cache missed?
            if t - self.last_own_digest.get(code.tag, t) > 600:
                self.send_own_digest(code, 60)


def write_status(st):
    tmp = STATUS + ".part"
    try:
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(st, f)
        os.chmod(tmp, 0o644)
        os.replace(tmp, STATUS)
    except OSError:
        pass


def main():
    if len(sys.argv) > 1 and sys.argv[1] == "--speaker-cast":
        sys.exit(speaker_cast_main(sys.argv[2:]))
    if len(sys.argv) > 1 and sys.argv[1] == "--kokoro-say":
        sys.exit(kokoro_say_main(sys.argv[2:]))
    if len(sys.argv) > 1 and sys.argv[1] == "--speaker-list":
        sys.exit(speaker_list_main())
    if "--self-test" in sys.argv:
        print("crypto self test:", yccrypto.self_test())
        return
    log("YCC team cache %s, settings in %s" % (VERSION, CONFIG))
    cache = Cache()

    def stop(*_):
        try:
            cache.send_goodbye()
            cache.flush_members()
        except Exception:
            pass
        write_status({"time": time.time(), "running": False, "version": VERSION, "stopped": time.time(),
                      "problem": "stopped"})
        log("stopped")
        sys.exit(0)

    signal.signal(signal.SIGTERM, stop)
    signal.signal(signal.SIGINT, stop)
    while True:
        cache.step()


if __name__ == "__main__":
    main()
