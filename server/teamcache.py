"""Team cache store: phones upload each encrypted item once and fetch only what they lack (docs/TEAM-CACHE.md).

The server never reads the items: each one is sealed with the channel keys on the phone. What it sees per item is
the channel's cache name (a hash of the channel keys), the phone's sender hash, the item key (an opaque string the
phone makes, e.g. "m" + message id), a version, a time, the type and the size. SQLite in <store>/.ycc_teamcache.db.

  POST  <base>/teamcache/<ch>                  upload: "YTC1" + records type(1) keyLen(1) key ver(4) time(8) len(4) data
        headers X-YCC-Sender (the phone's hash), X-YCC-Keep-Days (the phone's cache time)
  GET   <base>/teamcache/<ch>?after=<seq>&since=<ms>&exclude=<sender>&types=1,3,5,11&limit=<n>
        -> "YTC1" + last seq(8) + count(4) + more(1) + items type(1) ver(4) time(8) len(4) data   (gzip if asked)
  PUT / GET / HEAD  <base>/teamcache/<ch>/voice/<16 hex>   a voice clip (at most 1.1 MB)

<base> is the phones' LAN storage address (/YCC) or the server root. Same login as the file store.
"""
import gzip
import os
import re
import sqlite3
import struct
import threading
import time

MAGIC = b"YTC1"
CH_RE = re.compile(r"^[0-9a-f]{24}$")
SENDER_RE = re.compile(r"^[0-9a-f]{8,40}$")
VOICE_RE = re.compile(r"^[0-9a-f]{16}$")
MAX_POST = 4 * 1024 * 1024
MAX_ITEM = 64 * 1024
MAX_VOICE = 1100 * 1024
DAY_MS = 86400000
TYPES = (1, 3, 5, 11, 13, 14, 15)
# Private items (app 2026-12-08): 13 a private message, 14 a private voice message's index (its clip is the voice clip
# with the id after the item key's "w"), 15 a delivery receipt. Sealed for the recipient inside the channel seal, so the
# server cannot tell who they are for; kept 24 h at most whatever the channel's cache time.
PRIVATE_TYPES = (13, 14, 15)

_lock = threading.Lock()
_db = None
_root = None
_last_prune = 0


DEFAULT_MAX_MB = 200
IDLE_DAYS = 30  # a channel nobody has uploaded to for this long is forgotten (its items are gone by then anyway)


def init(root):
    global _root
    _root = root
    threading.Thread(target=_tidy_loop, name="teamcache-tidy", daemon=True).start()


def _tidy_loop():
    """Prunes on a timer as well (a minute after start, then hourly), not only when phones upload."""
    time.sleep(60)
    while True:
        try:
            if os.path.isfile(path()):
                with _lock:
                    _prune(force=True)
        except Exception as e:  # never stops the server
            print("team cache tidy failed: %r" % e, flush=True)
        time.sleep(3600)


def path():
    return os.path.join(_root or "/data", ".ycc_teamcache.db")


def db():
    global _db
    if _db is None or not os.path.isfile(path()):
        if _db is not None:
            try:
                _db.close()
            except sqlite3.Error:
                pass
        _db = sqlite3.connect(path(), check_same_thread=False)
        _db.executescript("""
            PRAGMA auto_vacuum=INCREMENTAL;
            PRAGMA journal_mode=WAL;
            CREATE TABLE IF NOT EXISTS settings(k TEXT PRIMARY KEY, v TEXT);
            CREATE TABLE IF NOT EXISTS items(seq INTEGER PRIMARY KEY AUTOINCREMENT, ch TEXT, k TEXT, ver INTEGER,
                type INTEGER, time_ms INTEGER, sender TEXT, size INTEGER, received_ms INTEGER, data BLOB, UNIQUE(ch, k));
            CREATE INDEX IF NOT EXISTS items_ch ON items(ch, seq);
            CREATE TABLE IF NOT EXISTS voice(ch TEXT, id TEXT, time_ms INTEGER, sender TEXT, data BLOB, PRIMARY KEY(ch, id));
            CREATE TABLE IF NOT EXISTS channels(ch TEXT PRIMARY KEY, keep_days INTEGER, last_ms INTEGER);
        """)
        if _db.execute("PRAGMA auto_vacuum").fetchone()[0] != 2:
            _db.execute("VACUUM")  # a store made before auto vacuum: once, so freed space goes back to the disk
    return _db


def max_mb():
    if not os.path.isfile(path()):
        return DEFAULT_MAX_MB
    with _lock:
        r = db().execute("SELECT v FROM settings WHERE k='max_mb'").fetchone()
    try:
        return max(10, int(r[0])) if r else DEFAULT_MAX_MB
    except ValueError:
        return DEFAULT_MAX_MB


def set_max_mb(n):
    with _lock:
        c = db()
        c.execute("INSERT OR REPLACE INTO settings(k, v) VALUES('max_mb', ?)", (str(max(10, min(100000, int(n)))),))
        c.commit()
        return _prune(force=True)


def route(path_):
    """(channel, voice id or None) for a team cache address, or None if it is not one."""
    parts = [p for p in path_.split("?")[0].split("/") if p]
    if parts and parts[0] == "YCC":
        parts = parts[1:]
    if len(parts) == 2 and parts[0] == "teamcache" and CH_RE.match(parts[1]):
        return parts[1], None
    if len(parts) == 4 and parts[0] == "teamcache" and CH_RE.match(parts[1]) and parts[2] == "voice" and VOICE_RE.match(parts[3]):
        return parts[1], parts[3]
    return None


def _prune(force=False):
    """Call with _lock held. Removes what is past each channel's cache time, anything older than 30 days, channels idle
    for 30 days, then the oldest items and clips while the store is over its size limit; gives freed space back to the
    disk. Returns the number of items and clips removed."""
    global _last_prune
    now = int(time.time() * 1000)
    if not force and now - _last_prune < 3600000:
        return 0
    _last_prune = now
    c = db()
    n = 0
    for ch, keep in c.execute("SELECT ch, keep_days FROM channels").fetchall():
        cut = now - max(1, min(30, keep or 7)) * DAY_MS
        n += c.execute("DELETE FROM items WHERE ch=? AND time_ms<?", (ch, cut)).rowcount
        n += c.execute("DELETE FROM voice WHERE ch=? AND time_ms<?", (ch, cut)).rowcount
    # Private items and their voice clips: 24 h at most.
    n += c.execute("DELETE FROM voice WHERE EXISTS (SELECT 1 FROM items WHERE items.ch=voice.ch AND items.type=14 AND "
                   "items.k='w'||voice.id AND items.time_ms<?)", (now - DAY_MS,)).rowcount
    n += c.execute("DELETE FROM items WHERE type IN (13,14,15) AND time_ms<?", (now - DAY_MS,)).rowcount
    n += c.execute("DELETE FROM items WHERE time_ms<?", (now - 30 * DAY_MS,)).rowcount
    n += c.execute("DELETE FROM voice WHERE time_ms<?", (now - 30 * DAY_MS,)).rowcount
    idle = [r[0] for r in c.execute("SELECT ch FROM channels WHERE last_ms<?", (now - IDLE_DAYS * DAY_MS,)).fetchall()]
    for ch in idle:
        n += c.execute("DELETE FROM items WHERE ch=?", (ch,)).rowcount
        n += c.execute("DELETE FROM voice WHERE ch=?", (ch,)).rowcount
        c.execute("DELETE FROM channels WHERE ch=?", (ch,))
    # Size limit (a safety net): the oldest items and clips go first, down to 90% of the limit.
    r = c.execute("SELECT v FROM settings WHERE k='max_mb'").fetchone()
    try:
        cap = max(10, int(r[0])) * 1024 * 1024 if r else DEFAULT_MAX_MB * 1024 * 1024
    except ValueError:
        cap = DEFAULT_MAX_MB * 1024 * 1024
    total = c.execute("SELECT COALESCE(SUM(LENGTH(data)),0) FROM items").fetchone()[0] + \
        c.execute("SELECT COALESCE(SUM(LENGTH(data)),0) FROM voice").fetchone()[0]
    if total > cap:
        over = total - int(cap * 0.9)
        old = c.execute("SELECT 'i', seq, received_ms, LENGTH(data) FROM items UNION ALL "
                        "SELECT 'v', rowid, time_ms, LENGTH(data) FROM voice ORDER BY 3").fetchall()
        for kind, rid, _, size in old:
            if over <= 0:
                break
            c.execute("DELETE FROM items WHERE seq=?" if kind == "i" else "DELETE FROM voice WHERE rowid=?", (rid,))
            over -= size
            n += 1
    c.commit()
    c.execute("PRAGMA incremental_vacuum").fetchall()
    c.execute("PRAGMA wal_checkpoint(TRUNCATE)").fetchall()
    return n


def post(ch, body, sender, keep_days):
    """Stores the uploaded items: new keys, or a higher version of a key. Returns (stored, skipped)."""
    if not body.startswith(MAGIC) or not SENDER_RE.match(sender or ""):
        raise ValueError("bad upload")
    try:
        keep = max(1, min(30, int(keep_days or 7)))
    except ValueError:
        keep = 7
    now = int(time.time() * 1000)
    o, rows = len(MAGIC), []
    while o < len(body):
        typ, kl = body[o], body[o + 1]
        key = body[o + 2:o + 2 + kl].decode("ascii")
        o += 2 + kl
        ver, tm, n = struct.unpack(">iqI", body[o:o + 16])
        o += 16
        data = body[o:o + n]
        o += n
        if len(data) != n or n > MAX_ITEM or typ not in TYPES or not key:
            raise ValueError("bad record")
        rows.append((typ, key, ver, tm, data))
    stored = 0
    with _lock:
        c = db()
        for typ, key, ver, tm, data in rows:
            old = c.execute("SELECT ver FROM items WHERE ch=? AND k=?", (ch, key)).fetchone()
            if old is not None and old[0] >= ver:
                continue  # already here (dedupe by item key)
            c.execute("INSERT OR REPLACE INTO items(ch,k,ver,type,time_ms,sender,size,received_ms,data) VALUES(?,?,?,?,?,?,?,?,?)",
                      (ch, key, ver, typ, tm, sender, len(data), now, data))
            stored += 1
        c.execute("INSERT INTO channels(ch, keep_days, last_ms) VALUES(?,?,?) ON CONFLICT(ch) DO UPDATE SET "
                  "keep_days=MIN(MAX(keep_days, excluded.keep_days), 30), last_ms=excluded.last_ms", (ch, keep, now))
        c.commit()
        _prune()
    return stored, len(rows) - stored


def get(ch, query, gzip_ok):
    """The items after a seq (or since a time), not by `exclude`, of the asked types. (body, content encoding)."""
    q = {}
    for part in query.split("&"):
        k, _, v = part.partition("=")
        q[k] = v
    after = int(q.get("after") or 0)
    since = int(q.get("since") or 0)
    limit = max(1, min(2000, int(q.get("limit") or 1000)))
    exclude = q.get("exclude", "")
    types = [int(t) for t in q.get("types", "").split(",") if t.isdigit()] or list(TYPES)
    sql = "SELECT seq,type,ver,time_ms,data FROM items WHERE ch=? AND seq>? AND time_ms>=? AND sender<>? AND type IN (%s) " \
          "ORDER BY seq LIMIT ?" % ",".join("?" * len(types))
    with _lock:
        c = db()
        rows = c.execute(sql, [ch, after, since, exclude] + types + [limit + 1]).fetchall()
        top = c.execute("SELECT MAX(seq) FROM items").fetchone()[0] or 0
    more = len(rows) > limit
    rows = rows[:limit]
    last = rows[-1][0] if rows else top  # below `after` when the store was emptied: the phone starts again
    out = [MAGIC, struct.pack(">qIB", last, len(rows), 1 if more else 0)]
    for seq, typ, ver, tm, data in rows:
        out.append(struct.pack(">BiqI", typ, ver, tm, len(data)))
        out.append(bytes(data))
    body = b"".join(out)
    if gzip_ok and len(body) > 200:
        return gzip.compress(body, 6), "gzip"
    return body, None


def put_voice(ch, vid, data, sender):
    if len(data) > MAX_VOICE:
        raise ValueError("too big")
    with _lock:
        c = db()
        c.execute("INSERT OR IGNORE INTO voice(ch,id,time_ms,sender,data) VALUES(?,?,?,?,?)",
                  (ch, vid, int(time.time() * 1000), sender or "", data))
        c.commit()


def get_voice(ch, vid):
    with _lock:
        r = db().execute("SELECT data FROM voice WHERE ch=? AND id=?", (ch, vid)).fetchone()
    return None if r is None else bytes(r[0])


def stats(ch):
    """For the admin page: counts for one channel's cache name."""
    if not os.path.isfile(path()):
        return None
    with _lock:
        c = db()
        by = dict(c.execute("SELECT type, COUNT(*) FROM items WHERE ch=? GROUP BY type", (ch,)).fetchall())
        phones, size, last = c.execute("SELECT COUNT(DISTINCT sender), COALESCE(SUM(size),0), MAX(received_ms) FROM items "
                                       "WHERE ch=?", (ch,)).fetchone()
        vn, vb = c.execute("SELECT COUNT(*), COALESCE(SUM(LENGTH(data)),0) FROM voice WHERE ch=?", (ch,)).fetchone()
    if not by and not vn:
        return None
    return {"messages": by.get(1, 0), "pois": by.get(3, 0), "positions": by.get(11, 0), "voice": vn, "phones": phones,
            "private": by.get(13, 0) + by.get(14, 0), "receipts": by.get(15, 0), "bytes": size + vb, "last_ms": last or 0}


def totals():
    if not os.path.isfile(path()):
        return None
    with _lock:
        c = db()
        chans, items, size = c.execute("SELECT COUNT(DISTINCT ch), COUNT(*), COALESCE(SUM(size),0) FROM items").fetchone()
        vn, vb = c.execute("SELECT COUNT(*), COALESCE(SUM(LENGTH(data)),0) FROM voice").fetchone()
    return {"channels": chans, "items": items, "voice": vn, "bytes": size + vb + os.path.getsize(path())}


def erase():
    global _db
    with _lock:
        if _db is not None:
            _db.close()
            _db = None
        for suffix in ("", "-wal", "-shm"):
            try:
                os.remove(path() + suffix)
            except OSError:
                pass
