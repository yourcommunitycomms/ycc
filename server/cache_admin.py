"""The admin page's Team cache tab and the service bar at the top of every page.

The team cache (cache/ycc_cache.py) runs on the host computer (it must hear the WiFi), not in this container.
They talk through the store folder:
- this page writes <store>/.ycc_cache.json (settings, channel codes) and drops commands (send a message, clear,
  ask the team) into <store>/.ycc_cache_cmd/;
- the cache writes <store>/.ycc_cache_status.json every 3 s (counts, who was heard, last actions);
- Start / Stop / Restart write one word into <store>/.ycc_cache_ctl, which a systemd path unit set up by the
  installer turns into systemctl (no sudo rights needed by this page);
- the installer writes <store>/.ycc_cache_installed.json.
"""
import base64
import hashlib
import hmac
import json
import os
import time

import teamcache

_root = None
_app = None
DEFAULTS = {"retention_days": 7, "app_port": 47474, "broadcast": "auto", "link": "auto",
            "replay_locations": True, "channels": []}
LINKS = (("auto", "Through the bridge when it runs on this computer, otherwise the app port itself"),
         ("bridge", "Only through the bridge (remote people and the cloud relay get its replies too)"),
         ("direct", "Only the app port itself (no bridge)"))
NEW_LABELS = ("Primary", "Alternative", "Channel A", "", "", "")
CODE_ROWS = 6


def init(root, app_dir):
    global _root, _app
    _root, _app = root, app_dir


def _p(name):
    return os.path.join(_root, name)


def load():
    cfg = dict(DEFAULTS)
    try:
        with open(_p(".ycc_cache.json"), encoding="utf-8") as f:
            cfg.update(json.load(f))
    except (OSError, ValueError):
        pass
    return cfg


def save(cfg):
    tmp = _p(".ycc_cache.json.part")
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(cfg, f, indent=2)
    os.chmod(tmp, 0o600)
    os.replace(tmp, _p(".ycc_cache.json"))


def status():
    try:
        with open(_p(".ycc_cache_status.json"), encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return None


def installed():
    try:
        with open(_p(".ycc_cache_installed.json"), encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return {} if status() is not None else None


def alive(st):
    return st is not None and st.get("running") and time.time() - st.get("time", 0) < 15


def erase():
    teamcache.erase()
    for n in (".ycc_cache.json", ".ycc_cache_status.json", ".ycc_cache_ctl"):
        if os.path.isfile(_p(n)):
            os.remove(_p(n))


def _okm(code):
    code = code.strip()
    if code.startswith("YCCT1-"):
        return hashlib.sha512((code + "|communitycomms/v1").encode("utf-8")).digest()
    return hashlib.pbkdf2_hmac("sha256", code.encode("utf-8"), b"communitycomms/v1", 20000, 64)


def channel_tag(code):
    """The channel tag phones show for a channel name (docs/PROTOCOL.md section 1), as 8 hex digits."""
    return hmac.new(_okm(code)[32:], b"channel-tag", hashlib.sha256).hexdigest()[:8]


def cache_file(code):
    """The name of the channel's team cache file the phones keep in TeamCache/ (ChannelCrypto.cacheFileName)."""
    return hmac.new(_okm(code)[32:], b"team-cache-file", hashlib.sha256).hexdigest()[:24] + ".yccc"


def _file_info(name):
    p = os.path.join(_root, "YCC", "TeamCache", name or "-")
    try:
        st = os.stat(p)
        return st.st_size, st.st_mtime
    except OSError:
        return None


def _ago(s):
    if s is None:
        return "-"
    s = int(s)
    if s < 90:
        return "%d s ago" % s
    if s < 5400:
        return "%d min ago" % (s // 60)
    if s < 172800:
        return "%d h ago" % (s // 3600)
    return "%d days ago" % (s // 86400)


def _span(s):
    s = int(s)
    d, h, m = s // 86400, s % 86400 // 3600, s % 3600 // 60
    return ("%dd %dh" % (d, h)) if d else ("%dh %dm" % (h, m)) if h else "%dm" % m


def _command(c):
    d = _p(".ycc_cache_cmd")
    os.makedirs(d, exist_ok=True)
    name = "%d-%s.json" % (int(time.time() * 1000), os.urandom(3).hex())
    tmp = os.path.join(d, name + ".part")
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(c, f)
    os.replace(tmp, os.path.join(d, name))


# ---- the bar at the top of every page ----

def status_bar(out, e, hidden, confirm, extra=""):
    st, ins = status(), installed()
    run = alive(st)
    parts = ["<b>Team cache</b>"]
    if ins is None:
        parts.append("<span class=warn style='border:0;padding:0'>not installed</span> "
                     "<a href='/webadmin?tab=cache#install'><button type=button>Install</button></a>")
    else:
        if run:
            parts.append("<span style='color:var(--accent)'>&#9679; running</span> version %s, up %s, %s"
                         % (e(st.get("version")), _span(time.time() - st.get("started", time.time())),
                            e({"bridge": "through the bridge", "direct": "on the app port", "idle": "no channel on"}
                              .get(st.get("mode"), st.get("mode")))))
            if st.get("problem"):
                parts.append("<span class=warn style='border:0;padding:0'>%s</span>" % e(st["problem"]))
        else:
            why = ""
            if st and st.get("stopped"):
                why = " since %s" % time.strftime("%Y-%m-%d %H:%M", time.localtime(st["stopped"]))
            parts.append("<span class=warn style='border:0;padding:0'>&#9679; stopped%s</span>" % e(why))
        pend = os.path.isfile(_p(".ycc_cache_ctl"))
        if pend:
            parts.append("<span class=muted>(a start/stop request is waiting for the host)</span>")
        for word, label, cls in (("start", "Start", ""), ("restart", "Restart", ""), ("stop", "Stop", " class=d")):
            if (word == "start") == run:
                continue
            parts.append("<form method=post%s>%s<button%s>%s</button></form>"
                         % (confirm("%s the team cache service?" % label) if word == "stop" else "",
                            hidden(a="cache_ctl", tab="cache", do=word), cls, label))
        if ins:
            parts.append("<span class=muted>installed %s</span>" % e(ins.get("arch", "")))
    out.append("<div class=card style='padding:8px 14px;display:flex;flex-wrap:wrap;gap:6px 10px;align-items:center'>%s%s</div>"
               % (" &nbsp; ".join(parts), extra))


# ---- the tab ----

def tab(out, q, e, hidden, confirm, host, user):
    if q.get("pos"):
        return positions_page(out, q, e)
    cfg, st = load(), status()
    run = alive(st)
    live = (st or {}).get("channels", {}) if run else {}
    out.append("<div class=card><h2>Team cache</h2><p>This server keeps a team's <b>messages, reports, map points and "
               "positions</b> while their phones are off or out of range, so nobody needs an Android phone running all "
               "the time. When a phone comes back it gets what it missed (no duplicates: messages keep their ids), and "
               "a message left here reaches each phone when it next joins. The cache decrypts only the channels you add "
               "below, never sends a position of its own, and never keeps private messages, files or voice.</p>"
               "<p class=muted>Works with every app version (it uses the app's catch-up sync; a channel's "
               "<i>Request catch-ups</i> must be on, which is the default for private channels). Public and cloud "
               "groups with a listen key are signed: the cache cannot send on them.</p></div>")
    if installed() is None:
        _install_card(out, e, host, user)
    if q.get("ch") or q.get("add"):
        _edit_card(out, e, hidden, confirm, cfg, q.get("ch"))
    chans = cfg.get("channels", [])
    if not chans:
        out.append("<div class=card><p class=muted>No channels yet.</p><p><a href='/webadmin?tab=cache&add=1#edit'>"
                   "<button type=button>Add a channel</button></a></p></div>")
    for ch in chans:
        _channel_card(out, e, hidden, confirm, ch, live.get(ch.get("id"), {}), run)
    if chans:
        out.append("<p><a href='/webadmin?tab=cache&add=1#edit'><button type=button>Add a channel</button></a></p>")
    _files_card(out, e, hidden, confirm)
    _settings_card(out, e, hidden, confirm, cfg, st, run)
    if installed() is not None:
        _install_card(out, e, host, user, update=True)


def _channel_card(out, e, hidden, confirm, ch, lv, run):
    cid = ch.get("id", "")
    on = ch.get("enabled", True)
    out.append("<div class=card><h2>%s %s</h2>" % (e(ch.get("callsign") or "CACHE"),
                                                  "" if on else "<span class=muted>(off)</span>"))
    if ch.get("note"):
        out.append("<p>%s</p>" % e(ch["note"]))
    out.append("<p class=muted>Keeps %s for %s.</p>" % (e(_keeps_text(ch)), e(_days_text(ch))))
    codes = ch.get("codes", [])
    lc = {c.get("index"): c for c in lv.get("codes", [])}
    out.append("<table><tr><th>Code</th><th>Tag</th><th>On air now</th><th>Last 24 h</th><th>Messages</th>"
               "<th>Map points</th><th>Positions</th><th>Last message</th><th>Phones' store</th></tr>")
    for i, c in enumerate(codes):
        x = lc.get(i, {})
        listen = "" if (x.get("listening") or not run) else " <span class=muted>(not listening)</span>"
        out.append("<tr><td>%s%s</td><td><code>%s</code></td><td class=n>%s</td><td class=n>%s</td><td class=n>%s</td>"
                   "<td class=n>%s</td><td class=n>%s</td><td>%s</td><td>%s</td></tr>"
                   % (e(c.get("label") or "Code %d" % (i + 1)), listen, e(c.get("tag", "")), x.get("now", "-"),
                      x.get("day", "-"), x.get("messages", "-"), x.get("pois", "-"), x.get("locations", "-"),
                      _ago(x.get("last_message_ago")) if x else "-", _store_cell(c)))
    out.append("</table>")
    if codes:
        btns = "".join("<button name=code value=%d>Message %s</button>" % (i, e(c.get("label") or "Code %d" % (i + 1)))
                       for i, c in enumerate(codes))
        if len(codes) > 1:
            btns += "<button name=code value=all>All codes</button>"
        out.append("<form method=post class=b%s>%s<p><input name=text size=48 maxlength=900 required "
                   "placeholder='Message for the team, sent as %s'> <label><input type=checkbox name=say> read aloud"
                   "</label></p><p>%s</p></form>"
                   % ("" if run and on else confirm("The cache is not running or this channel is off: the message is "
                                                    "sent when it is. Queue it?"),
                      hidden(a="cache_send", tab="cache", ch=cid), e(ch.get("callsign") or "CACHE"), btns))
    people = {}
    for x in lv.get("codes", []):
        for p in x.get("people", []):
            k = p["callsign"].lower()
            if k not in people or p["ago"] < people[k][0]["ago"]:
                people[k] = (p, [])
            people[k][1].append(x.get("label"))
    if people:
        rows = sorted(people.values(), key=lambda v: v[0]["ago"])[:30]
        out.append("<h3>Last heard</h3><table><tr><th>Who</th><th>Heard</th><th>On</th><th>Battery</th><th>Last position</th></tr>")
        for p, labels in rows:
            pos = "-"
            if p.get("lat") is not None:
                pos = ("<a href='https://www.openstreetmap.org/?mlat=%.6f&mlon=%.6f#map=16/%.6f/%.6f' target=_blank "
                       "rel=noopener>%.5f, %.5f</a> %s" % (p["lat"], p["lon"], p["lat"], p["lon"], p["lat"], p["lon"],
                                                         _ago(p.get("fix_ago"))))
            out.append("<tr><td>%s%s</td><td>%s</td><td>%s</td><td class=n>%s</td><td>%s</td></tr>"
                       % ("<span style='color:var(--accent)'>&#9679;</span> " if p.get("online") else "", e(p["callsign"]),
                          _ago(p["ago"]), e(", ".join(sorted(set(labels)))),
                          "%d %%" % p["battery"] if p.get("battery", -1) >= 0 else "-", pos))
        out.append("</table>")
    if ch.get("show_pos"):
        out.append("<p><a href='/webadmin?tab=cache&pos=%s'><button type=button>Positions and map</button></a></p>" % e(cid))
    sp = ch.get("speaker") or {}
    if sp.get("on"):
        out.append("<p>Speaker: %s%s%s. <form method=post%s>%s<button>Test speaker</button></form></p>"
                   % (e(dict(SPEAKER_KINDS).get(sp.get("kind"), "")), (" &ldquo;%s&rdquo;" % e(sp["target"])) if sp.get("target") else "",
                      " (quiet hours %s)" % e(sp["quiet"]) if sp.get("quiet") else "",
                      confirm("Play the test sound on the speaker now?"), hidden(a="cache_speaker_test", tab="cache", ch=cid)))
    out.append("<p><form method=post>%s<button>Find Cast speakers</button></form> <span class=muted>(lists Google Home / Cast "
               "speakers on the network for the speaker setting; plays nothing)</span></p>" % hidden(a="cache_speaker_find", tab="cache", ch=cid))
    out.append("<p><a href='/webadmin?tab=cache&ch=%s#edit'><button type=button>Edit</button></a> "
               "<form method=post>%s<button>%s</button></form> "
               "<form method=post%s>%s<button class=d>Clear its cache</button></form> "
               "<form method=post%s>%s<button class=d>Delete</button></form></p></div>"
               % (e(cid), hidden(a="cache_toggle", tab="cache", ch=cid), "Turn off" if on else "Turn on",
                  confirm("Delete the cached messages, map points and positions of this channel?"),
                  hidden(a="cache_clear", tab="cache", ch=cid),
                  confirm("Stop watching this channel and remove it from the list? (Its cached data stays until "
                          "cleared or older than the retention.)"), hidden(a="cache_delete", tab="cache", ch=cid)))


TYPES = (("msgs", "Messages", "messages, reports and map points"), ("locs", "Locations", "positions and their history"),
         ("cot", "CoT", "TAK markers and TAK users' positions"),
         ("voice", "Voice recordings", "the phones' voice clips in this server's store: untick to remove them (this service does not record voice)"))
DAY_CHOICES = (1, 2, 3, 7, 14, 30)


def _keeps_text(ch):
    t = ch.get("types") or {}
    on = [label.lower() if k != "cot" else label for k, label, _ in TYPES if t.get(k, True)]
    return ", ".join(on) if on else "nothing"


def _days_text(ch):
    d = int(ch.get("days") or 0)
    return "%d day%s" % (d, "" if d == 1 else "s") if d else "the cache setting (%d days)" % int(load().get("retention_days", 7))


def _store_cell(c):
    st = teamcache.stats((c.get("file") or cache_file(c.get("code", "")))[:-len(".yccc")])
    if not st:
        return "nothing yet"
    parts = ["%d phone%s" % (st["phones"], "" if st["phones"] == 1 else "s"), "%d msg" % st["messages"],
             "%d pts" % st["pois"], "%d pos" % st["positions"]]
    if st["voice"]:
        parts.append("%d voice" % st["voice"])
    return "%s, %.1f KB, last upload %s" % (", ".join(parts), st["bytes"] / 1024.0,
                                           _ago(time.time() - st["last_ms"] / 1000.0) if st["last_ms"] else "-")


def _old_files():
    """What the first team cache version left in TeamCache/ (files the phones no longer use)."""
    d = os.path.join(_root, "YCC", "TeamCache")
    out = []
    for dirpath, _, names in os.walk(d) if os.path.isdir(d) else []:
        out += [os.path.join(dirpath, n) for n in names]
    return d, out


def _files_card(out, e, hidden, confirm):
    t = teamcache.totals()
    out.append("<div class=card><h2>Phones' team cache store</h2><p>Phones with this server as their LAN storage keep "
               "each private channel's messages, reports, map points, positions and (if they choose) voice clips here, "
               "sealed with the channel code: this server stores them and cannot read them. Each phone uploads its own items "
               "once and, when it comes back, fetches only what it lacks (no regular re-sync). Each phone sets the cache "
               "time (default 7 days) and what goes in on its LAN storage page; the store keeps each channel for the longest "
               "time its phones ask for, 30 days at most. It tidies itself every hour: items past their cache time, "
               "channels nobody has used for 30 days, and, if it grows past the size limit, the oldest items and clips "
               "first; freed space goes back to the disk.</p>")
    if t:
        out.append("<p>%d channel(s), %d item(s), %d voice clip(s), %.1f MB in all.</p>"
                   % (t["channels"], t["items"], t["voice"], t["bytes"] / 1048576.0))
    else:
        out.append("<p class=muted>Nothing stored yet.</p>")
    out.append("<form method=post%s>%sSize limit <input type=number name=max_mb min=10 max=100000 value=%d style='width:7em'> MB "
               "<button>Save</button></form>"
               % (confirm("Save the size limit? If the store is bigger, the oldest items and clips are removed now."),
                  hidden(a="cache_store_limit", tab="cache"), teamcache.max_mb()))
    d, old = _old_files()
    if old:
        out.append("<p>The first version of the team cache left %d file(s) in the <code>TeamCache</code> folder; phones "
                   "no longer use them. <form method=post%s>%s<button class=d>Remove them</button></form></p>"
                   % (len(old), confirm("Remove the old TeamCache folder and its %d file(s)?" % len(old)),
                      hidden(a="cache_tidy", tab="cache")))
    out.append("<p><form method=post%s>%s<button class=d>Empty the store</button></form></p>"
               % (confirm("Delete everything the phones stored here (all channels)? Phones that were away will not get "
                          "what they missed."), hidden(a="cache_store_clear", tab="cache")))
    out.append("</div>")


def _edit_card(out, e, hidden, confirm, cfg, cid):
    ch = next((c for c in cfg.get("channels", []) if c.get("id") == cid), None) if cid else None
    new = ch is None
    ch = ch or {"enabled": True, "callsign": "CACHE", "note": "", "codes": []}
    out.append("<div class=card id=edit><h2>%s</h2><form method=post class=b>%s"
               "<p><label><input type=checkbox name=enabled%s> On (watch these codes)</label></p><table>"
               "<tr><td>Cache call sign</td><td><input name=callsign value='%s' size=20 maxlength=32 required> "
               "<span class=muted>the name its messages show (e.g. BASE, HOMECACHE)</span></td></tr>"
               "<tr><td>Note</td><td><input name=note value='%s' size=50 maxlength=200 placeholder='e.g. Blue team, weekend hike'>"
               "</td></tr>%s</table><h3>Channel codes</h3><p class=muted>The channel names exactly as typed in the phones "
               "(or a DRYAD row). Each gets a label, e.g. Primary and Alternative. %s</p><table>"
               "<tr><th>Label</th><th>Channel code</th><th>Tag</th>%s</tr>"
               % ("Add a channel" if new else "Edit " + e(ch.get("callsign")),
                  hidden(a="cache_ch_save", tab="cache", ch=cid or ""), " checked" if ch.get("enabled", True) else "",
                  e(ch.get("callsign", "")), e(ch.get("note", "")), _types_rows(ch) + _speaker_rows(ch, e),
                  "" if new else "Leave a code empty to keep it.", "" if new else "<th>Remove</th>"))
    codes = ch.get("codes", [])
    for i in range(max(CODE_ROWS, len(codes) + 2)):
        c = codes[i] if i < len(codes) else {}
        label = c.get("label", NEW_LABELS[i] if new and i < len(NEW_LABELS) else "")
        out.append("<tr><td><input name=label%d value='%s' size=14 maxlength=30></td><td><input type=password "
                   "name=code%d size=34 autocomplete=off placeholder='%s'></td><td><code>%s</code></td>%s</tr>"
                   % (i, e(label), i, "(unchanged)" if c else "", e(c.get("tag", "")),
                      ("<td><input type=checkbox name=del%d></td>" % i if c else "<td></td>") if not new else ""))
    out.append("</table><p><button>Save</button> <a href='/webadmin?tab=cache'>Cancel</a></p></form></div>")


def _types_rows(ch):
    d = int(ch.get("days") or 0)
    opts = "<option value=0%s>Cache setting (%d days)</option>" % ("" if d else " selected", int(load().get("retention_days", 7)))
    opts += "".join("<option value=%d%s>%d day%s</option>" % (n, " selected" if n == d else "", n, "" if n == 1 else "s")
                    for n in DAY_CHOICES)
    t = ch.get("types") or {}
    boxes = "<br>".join("<label><input type=checkbox name=type_%s%s> %s</label> <span class=muted>%s</span>"
                        % (k, " checked" if t.get(k, True) else "", label, why) for k, label, why in TYPES)
    return ("<tr><td>Cache time</td><td><select name=days>%s</select></td></tr><tr><td>Keep</td><td>%s</td></tr>"
            "<tr><td>Position history</td><td>a new point every <input type=number name=pos_m min=5 max=5000 value=%d "
            "style='width:5em'> m moved or <input type=number name=pos_min min=1 max=1440 value=%d style='width:4em'> min"
            " <span class=muted>(kept for the cache time)</span></td></tr>"
            "<tr><td>Positions page</td><td><label><input type=checkbox name=show_pos%s> Show positions on the portal</label> "
            "<span class=muted>a list and a map with each person's track and GPX/CSV export. While the portal login is "
            "off, anyone who can open this page sees them.</span></td></tr>"
            % (opts, boxes, int(ch.get("pos_m") or 50), int(ch.get("pos_min") or 10), " checked" if ch.get("show_pos") else ""))


SPEAKER_KINDS = (("off", "Off"), ("cast", "Google Home / Cast speaker on the network"),
                 ("bluetooth", "Bluetooth speaker paired to this computer (untested)"),
                 ("local", "This computer's own audio out (HDMI or USB)"))


def _speaker_rows(ch, e):
    sp = ch.get("speaker") or {}
    tools = ((status() or {}).get("speaker") or {})
    kind = sp.get("kind", "off") if sp.get("on") else "off"
    names = [(n, n) for n in tools.get("found", [])] + [(m, "%s (Bluetooth)" % n) for m, n in tools.get("bluetooth", [])]
    dl = "".join("<option value='%s'>%s</option>" % (e(v), e(t)) for v, t in names)
    box = lambda k, d: " checked" if sp.get(k, d) else ""
    tts = sp.get("tts", "espeak")
    need = []
    if not tools.get("espeak"):
        need.append("reading text aloud needs espeak-ng (<code>sudo apt install espeak-ng</code>)")
    if not tools.get("cast"):
        need.append("Cast speakers need pychromecast (<code>sudo apt install python3-pychromecast</code>)")
    summ = "Off" if kind == "off" else "%s%s: %s" % (dict(SPEAKER_KINDS)[kind].split(" (")[0], (" \"%s\"" % sp.get("target")) if sp.get("target") else "",
                                                    ", ".join(n for k, n in (("voice", "live voice"), ("say", "read-aloud"), ("chat", "every message"))
                                                              if sp.get(k, k != "chat")) or "nothing chosen")
    return ("<tr><td>Play on a speaker</td><td><details><summary>%s <span class=muted>(off by default; open to change)</span></summary>"
            "<select name=sp_kind>%s</select><br>"
            "<input name=sp_target value='%s' size=30 list=spk placeholder='speaker name, or Bluetooth address'>"
            "<datalist id=spk>%s</datalist> <span class=muted>Cast: the speaker's name as in Google Home (Find Cast speakers "
            "on the channel card lists them). Bluetooth: pair it once on this computer (<code>bluetoothctl</code>: "
            "<code>scan on</code>, <code>pair</code>, <code>trust</code>, <code>connect</code>), then pick it here. Own audio "
            "out: an ALSA device such as <code>hdmi:0</code>, or empty for the default.</span><br>"
            "<label><input type=checkbox name=sp_voice%s> Live voice (played when each transmission ends)</label><br>"
            "<label><input type=checkbox name=sp_say%s> Read-aloud messages (text as voice, [say])</label><br>"
            "<label><input type=checkbox name=sp_chat%s> Every new team message read aloud (\"ALPHA83 says ...\")</label><br>"
            "Voice for text <select name=sp_tts><option value=espeak%s>espeak-ng (quick, robotic)</option>"
            "<option value=kokoro%s>Kokoro af_heart, the videos' voice (%s)</option></select><br>"
            "Volume <input type=number name=sp_volume min=0 max=100 value=%d style='width:4.5em'> %% "
            "<span class=muted>(0 = leave the speaker's volume as it is; otherwise set for the clip, then put back)</span><br>"
            "Quiet hours <input name=sp_quiet value='%s' size=12 placeholder='22:00-07:00'> <span class=muted>(nothing plays)</span><br>"
            "<label><input type=checkbox name=sp_noint%s> Don't interrupt if something is already playing</label> "
            "<span class=muted>(a Cast speaker playing music stops it for the clip and does not resume it)</span>%s</details></td></tr>"
            % (e(summ), "".join("<option value=%s%s>%s</option>" % (v, " selected" if v == kind else "", e(l)) for v, l in SPEAKER_KINDS),
               e(sp.get("target", "")), dl, box("voice", True), box("say", True), box("chat", False),
               "" if tts != "kokoro" else "", " selected" if tts == "kokoro" else "",
               "slower: about 7-10 s per line and ~550 MB of memory while speaking" if tools.get("kokoro") else "not installed",
               int(sp.get("volume") or 0), e(sp.get("quiet", "")), box("no_interrupt", True),
               ("<br><span class=warn style='border:0;padding:0'>%s</span>" % "; ".join(need)) if need else ""))


def _settings_card(out, e, hidden, confirm, cfg, st, run):
    out.append("<div class=card><h2>Cache settings</h2><form method=post class=b%s>%s<table>"
               "<tr><td>Keep for</td><td><input type=number name=retention_days value=%d min=1 max=365> days</td></tr>"
               "<tr><td>Positions</td><td><label><input type=checkbox name=replay_locations%s> When someone comes back, "
               "send them the last positions of people who are not on air</label> <span class=muted>(they appear "
               "briefly as heard)</span></td></tr>"
               "<tr><td>Network</td><td><select name=link>%s</select></td></tr>"
               "<tr><td>Broadcast address</td><td><input name=broadcast value='%s' size=18> <span class=muted>without the "
               "bridge only: auto, or e.g. 192.168.1.255</span></td></tr>"
               "<tr><td>App port</td><td><input type=number name=app_port value=%d style='width:90px'></td></tr>"
               "</table><p><button>Save</button></p></form>"
               % (confirm("Save the cache settings?"), hidden(a="cache_settings", tab="cache"),
                  int(cfg.get("retention_days", 7)), " checked" if cfg.get("replay_locations", True) else "",
                  "".join("<option value=%s%s>%s</option>" % (v, " selected" if v == cfg.get("link", "auto") else "", e(t))
                          for v, t in LINKS), e(cfg.get("broadcast", "auto")), int(cfg.get("app_port", 47474))))
    if run:
        c = st.get("counts", {})
        out.append("<p class=muted>Since it started: %d packets heard, %d sent, %d items resent, %d catch-ups answered; "
                   "%d items put in the phones' store, %d taken from it. Database %.1f MB.</p>"
                   % (c.get("in", 0), c.get("out", 0), c.get("resent", 0), c.get("digests_answered", 0),
                      c.get("store_out", 0), c.get("store_in", 0), st.get("db_bytes", 0) / 1048576.0))
        sp = st.get("speaker") or {}
        if sp:
            out.append("<p class=muted>Speaker tools here: espeak-ng %s, Kokoro %s, Cast %s, Bluetooth paired %d, own audio out %s; "
                       "Cast speakers found %d.</p>" % tuple(["yes" if sp.get(k) else "no" for k in ("espeak", "kokoro", "cast")]
                                                          + [len(sp.get("bluetooth") or []), "yes" if sp.get("aplay") else "no",
                                                             len(sp.get("found") or [])]))
            if sp.get("recent"):
                out.append("<p class=muted>Speaker, recent:<br>%s</p>" % "<br>".join(
                    "%s &nbsp;%s" % (time.strftime("%H:%M:%S", time.localtime(r.get("time", 0))), e(r.get("text", "")))
                    for r in reversed(sp["recent"])))
    out.append("<p><form method=post>%s<button>Ask the team for anything missed</button></form> "
               "<form method=post%s>%s<button class=d>Clear cache</button></form></p>"
               % (hidden(a="cache_sync", tab="cache"),
                  confirm("Delete every cached message, map point and position (all channels)?"),
                  hidden(a="cache_clear", tab="cache", ch="*")))
    acts = (st or {}).get("actions") or []
    if acts:
        out.append("<h3>Recent</h3><table>%s</table>" % "".join(
            "<tr><td>%s</td><td class=w>%s</td></tr>" % (time.strftime("%m-%d %H:%M", time.localtime(a["time"])), e(a["text"]))
            for a in reversed(acts[-10:])))
    out.append("</div>")


def _install_card(out, e, host, user, update=False):
    url = "http://%s/webadmin/cache-installer.sh" % host
    out.append("<div class=card id=install><h2>%s</h2>" % ("Update or remove the service" if update else "Install the team cache"))
    if not update:
        out.append("<p>The cache runs on the <b>host computer</b> (the Raspberry Pi or PC this server runs on, not inside "
                   "Docker) so it can hear the phones' WiFi. Install it once over SSH; it starts straight away and at "
                   "every boot. Raspberry Pi OS (arm) and x86 Debian / Ubuntu, Python 3 only.</p>")
    out.append("<p>On the host:</p><pre><code>curl -fsSL -u %s %s -o ycc-cache-install.sh\nsudo sh ycc-cache-install.sh"
               "</code></pre><p class=muted>(curl asks for this page's password.) Or <a href='/webadmin/cache-installer.sh' "
               "download=ycc-cache-install.sh>download the installer</a> and copy it over, or run "
               "<code>sudo sh cache/install-ycc-cache.sh</code> from the server folder. It finds the store folder by itself "
               "(Docker or plain); give it as an argument if not. Remove: <code>sudo sh ycc-cache-install.sh --uninstall</code>"
               "</p></div>" % (e(user), e(url)))


def installer_script():
    """The installer with the program files inside it (served at /webadmin/cache-installer.sh)."""
    with open(os.path.join(_app, "cache", "install-ycc-cache.sh"), encoding="utf-8") as f:
        script = f.read()
    parts = ["EMBEDDED=1"]
    for name, rel in (("ycc_cache.py", os.path.join("cache", "ycc_cache.py")), ("yccrypto.py", os.path.join("bridge", "yccrypto.py"))):
        with open(os.path.join(_app, rel), "rb") as f:
            b64 = base64.encodebytes(f.read()).decode("ascii")
        parts.append("base64 -d > \"$DIR/%s\" <<'YCCEOF'\n%sYCCEOF" % (name, b64))
    return script.replace("# @@PAYLOAD@@", "\n".join(parts)).replace("\r\n", "\n").encode("utf-8")


# ---- actions ----

def act(form):
    cfg = load()
    a = form.get("a")
    chans = cfg.setdefault("channels", [])
    ch = next((c for c in chans if c.get("id") == form.get("ch")), None)
    running = alive(status())
    later = "" if running else " The cache is not running: it happens when it starts."
    if a == "cache_ctl":
        word = form.get("do")
        if word not in ("start", "stop", "restart"):
            return "Unknown request."
        if installed() is None:
            return "The team cache is not installed on this computer yet (see Install the team cache)."
        with open(_p(".ycc_cache_ctl"), "w") as f:
            f.write(word)
        return "%s requested; the host carries it out within a second or two (refresh to see)." % word.capitalize()
    if a == "cache_settings":
        try:
            days = max(1, min(365, int(form.get("retention_days") or 7)))
            port = int(form.get("app_port") or 47474)
        except ValueError:
            return "Not saved: numbers only."
        link = form.get("link", "auto")
        cfg.update(retention_days=days, app_port=port, link=link if link in dict(LINKS) else "auto",
                   broadcast=form.get("broadcast", "auto").strip() or "auto", replay_locations="replay_locations" in form)
        save(cfg)
        return "Cache settings saved."
    if a == "cache_ch_save":
        callsign = form.get("callsign", "").strip()[:32]
        if not callsign:
            return "Not saved: the cache needs a call sign."
        old = (ch or {}).get("codes", [])
        codes, short = [], []
        for i in range(max(CODE_ROWS, len(old) + 2)):
            label, code = form.get("label%d" % i, "").strip()[:30], form.get("code%d" % i, "").strip()
            if ch is not None and i < len(old):
                if "del%d" % i in form:
                    continue
                if not code:
                    code = old[i]["code"]
            if not code:
                continue
            if len(code) < 8:
                short.append(label or code)
            codes.append({"label": label or "Code %d" % (len(codes) + 1), "code": code, "tag": channel_tag(code),
                          "file": cache_file(code)})
        if not codes:
            return "Not saved: add at least one channel code."
        tags = [c["tag"] for c in codes]
        if len(set(tags)) != len(tags):
            return "Not saved: the same code is in the list twice."
        for other in chans:
            if other is not ch and set(tags) & {c.get("tag") for c in other.get("codes", [])}:
                return "Not saved: one of these codes is already watched under %s." % other.get("callsign")
        if ch is None:
            ch = {"id": os.urandom(4).hex()}
            chans.append(ch)
        try:
            days = int(form.get("days") or 0)
        except ValueError:
            days = 0
        try:
            pos_m = max(5, min(5000, int(form.get("pos_m") or 50)))
            pos_min = max(1, min(1440, int(form.get("pos_min") or 10)))
        except ValueError:
            pos_m, pos_min = 50, 10
        ch.update(enabled="enabled" in form, callsign=callsign, note=form.get("note", "").strip()[:200], codes=codes,
                  days=days if days in DAY_CHOICES else 0, types={k: ("type_" + k) in form for k, _, _ in TYPES},
                  pos_m=pos_m, pos_min=pos_min, show_pos="show_pos" in form)
        kind = form.get("sp_kind", "off")
        try:
            vol = max(0, min(100, int(form.get("sp_volume") or 0)))
        except ValueError:
            vol = 0
        ch["speaker"] = {"on": kind in ("cast", "bluetooth", "local"), "kind": kind if kind in dict(SPEAKER_KINDS) else "off",
                         "target": form.get("sp_target", "").strip()[:80], "voice": "sp_voice" in form, "say": "sp_say" in form,
                         "chat": "sp_chat" in form, "tts": "kokoro" if form.get("sp_tts") == "kokoro" else "espeak",
                         "volume": vol, "quiet": form.get("sp_quiet", "").strip()[:20], "no_interrupt": "sp_noint" in form}
        save(cfg)
        return ("Saved %s (%d code%s)." % (callsign, len(codes), "" if len(codes) == 1 else "s")
                + (" Warning: short codes are easy to guess: %s." % ", ".join(short) if short else "") + later)
    if a == "cache_speaker_find":
        _command({"cmd": "speaker_find"})
        return "Looking for Cast speakers (about 10 s): open Edit on a channel to pick one from the list." + later
    if a == "cache_speaker_test":
        if ch is None:
            return "Unknown channel."
        _command({"cmd": "speaker_test", "channel": ch.get("id")})
        return "Test sent to the speaker (see Recent below for the result)." + later
    if ch is None and a in ("cache_toggle", "cache_delete", "cache_send"):
        return "Unknown channel."
    if a == "cache_toggle":
        ch["enabled"] = not ch.get("enabled", True)
        save(cfg)
        return "%s turned %s." % (ch.get("callsign"), "on" if ch["enabled"] else "off")
    if a == "cache_delete":
        chans.remove(ch)
        save(cfg)
        return "Removed %s from the list." % ch.get("callsign")
    if a == "cache_send":
        text = form.get("text", "").strip()
        if not text:
            return "Type a message first."
        code = form.get("code", "0")
        _command({"cmd": "send", "channel": ch["id"], "code": "all" if code == "all" else int(code), "text": text[:900],
                  "say": "say" in form})
        which = "all codes" if code == "all" else next((c.get("label") for i, c in enumerate(ch.get("codes", []))
                                                         if str(i) == code), "?")
        return "Message for %s queued; sent as %s within a few seconds.%s" % (which, ch.get("callsign"), later)
    if a == "cache_clear":
        _command({"cmd": "clear", "channel": form.get("ch") or "*"})
        return "Clear requested." + later
    if a == "cache_tidy":
        d, old = _old_files()
        import shutil
        shutil.rmtree(d, ignore_errors=True)
        return "Removed the old TeamCache folder (%d file(s))." % len(old)
    if a == "cache_store_clear":
        teamcache.erase()
        return "The phones' team cache store is empty."
    if a == "cache_store_limit":
        try:
            mb = int(form.get("max_mb", ""))
        except ValueError:
            return "Size limit not changed: enter a number of MB."
        n = teamcache.set_max_mb(mb)
        return "Size limit saved: %d MB%s." % (max(10, mb), " (removed %d old item(s) to fit)" % n if n else "")
    if a == "cache_sync":
        _command({"cmd": "sync"})
        return "Asked the team for anything the cache missed." + later
    return "Unknown action."


# ---- positions page (the live service's thinned history; only for channels with "Show positions on the portal") ----

RANGES = (("1", "Last hour"), ("24", "Last 24 hours"), ("0", "All kept"))


def _pos_channel(cid):
    ch = next((c for c in load().get("channels", []) if c.get("id") == cid), None)
    return ch if ch and ch.get("show_pos") else None


def positions_data(ch, hours=0):
    """{callsign: [[fix_ms, lat, lon], ...]} from the live service's cache, oldest first."""
    import sqlite3
    p = _p(os.path.join(".ycc_cache", "cache.db"))
    tags = [int(c["tag"], 16) for c in ch.get("codes", []) if c.get("tag")]
    if not os.path.isfile(p) or not tags:
        return {}
    since = int(time.time() * 1000) - int(hours) * 3600000 if hours else 0
    c = sqlite3.connect("file:%s?mode=ro" % p, uri=True, timeout=5)
    try:
        rows = c.execute("SELECT callsign, fix_ms, lat, lon FROM locations WHERE tag IN (%s) AND fix_ms>=? ORDER BY fix_ms"
                         % ",".join("?" * len(tags)), tags + [since]).fetchall()
    finally:
        c.close()
    out = {}
    for who, t, lat, lon in rows:
        out.setdefault(who, []).append([t, round(lat, 6), round(lon, 6)])
    return out


def _tile_sources():
    d = os.path.join(_root, "YCC", "Maps cache")
    out = []
    try:
        for n in sorted(os.listdir(d)):
            full = os.path.join(d, n)
            if n.startswith((".", "_")) or not os.path.isdir(full):
                continue
            if any(s.isdigit() for s in os.listdir(full)):
                out.append(n)
    except OSError:
        pass
    out.sort(key=lambda n: (0 if "openstreetmap" in n else 1 if "topo" in n else 2, n))
    return out


def positions_export(cid, fmt, hours):
    """(body, content type, file name) or None."""
    ch = _pos_channel(cid)
    if ch is None:
        return None
    try:
        hours = int(hours or 0)
    except ValueError:
        hours = 0
    data = positions_data(ch, hours)
    name = "".join(x if x.isalnum() else "-" for x in (ch.get("callsign") or "cache")) + time.strftime("-positions-%Y%m%d-%H%M")
    iso = lambda t: time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(t / 1000.0))
    if fmt == "csv":
        lines = ["callsign,time_utc,lat,lon"]
        for who, pts in sorted(data.items()):
            lines += ['"%s",%s,%.6f,%.6f' % (who.replace('"', "'"), iso(t), la, lo) for t, la, lo in pts]
        return ("\n".join(lines) + "\n").encode("utf-8"), "text/csv; charset=utf-8", name + ".csv"
    from xml.sax.saxutils import escape
    g = ['<?xml version="1.0" encoding="UTF-8"?>',
         '<gpx version="1.1" creator="YCC team cache" xmlns="http://www.topografix.com/GPX/1/1">']
    for who, pts in sorted(data.items()):
        g.append("<trk><name>%s</name><trkseg>" % escape(who))
        g += ['<trkpt lat="%.6f" lon="%.6f"><time>%s</time></trkpt>' % (la, lo, iso(t)) for t, la, lo in pts]
        g.append("</trkseg></trk>")
    g.append("</gpx>")
    return "\n".join(g).encode("utf-8"), "application/gpx+xml", name + ".gpx"


def positions_page(out, q, e):
    ch = _pos_channel(q.get("pos"))
    if ch is None:
        out.append("<div class=card><p>Positions are not shown for this channel. Turn on <i>Show positions on the "
                   "portal</i> in its Edit page.</p><p><a href='/webadmin?tab=cache'>Back</a></p></div>")
        return
    cid = ch["id"]
    data = positions_data(ch, 0)
    now = int(time.time() * 1000)
    out.append("<div class=card><h2>Positions: %s</h2><p class=muted>From the team cache's history: a point every %d m or "
               "%d min (set in Edit), kept for the cache time. Map tiles come from this server's map tile store (what the "
               "phones have downloaded); where it has none you see a grid.</p>"
               % (e(ch.get("callsign") or "CACHE"), int(ch.get("pos_m") or 50), int(ch.get("pos_min") or 10)))
    if not data:
        out.append("<p>No positions yet.</p><p><a href='/webadmin?tab=cache'>Back</a></p></div>")
        return
    out.append("<div class=posbar><label>Show <select id=prange>%s</select></label> "
               "<label>up to <input type=range id=pslider min=0 max=1000 value=1000> <span id=ptime></span></label> "
               "<label>Map <select id=psrc>%s<option value=''>Grid only</option></select></label> "
               "<span>Export: <a id=pgpx href='#'>GPX</a> <a id=pcsv href='#'>CSV</a></span> "
               "<a href='/webadmin?tab=cache'>Back</a></div>"
               % ("".join("<option value=%s%s>%s</option>" % (v, " selected" if v == "24" else "", t) for v, t in RANGES),
                  "".join("<option>%s</option>" % e(s) for s in _tile_sources())))
    out.append("<div id=pmap><div id=ptiles></div><svg id=psvg></svg><div id=pzoom><button type=button id=pzin>+</button>"
               "<button type=button id=pzout>&minus;</button><button type=button id=pfit title='Fit everyone'>&#9635;</button>"
               "</div></div>")
    out.append("<table id=plist><tr><th></th><th>Who</th><th>Last position</th><th>Seen</th><th>Points</th></tr></table></div>")
    out.append("<style>%s</style><script>var PDATA=%s,PNOW=%d,PCH=%s;%s</script>"
               % (_POS_CSS, json.dumps(data, separators=(",", ":")).replace("</", "<\\/"), now, json.dumps(cid), _POS_JS))


_POS_CSS = """
.posbar{display:flex;flex-wrap:wrap;gap:12px;align-items:center;margin:8px 0}
#pmap{position:relative;height:60vh;min-height:320px;overflow:hidden;border:1px solid var(--line);border-radius:8px;
 background-color:#dfe7e1;background-image:linear-gradient(#c5d0c8 1px,transparent 1px),linear-gradient(90deg,#c5d0c8 1px,transparent 1px);
 background-size:64px 64px;touch-action:none;cursor:grab}
#ptiles,#psvg{position:absolute;left:0;top:0;width:100%;height:100%}
#ptiles img{position:absolute;width:256px;height:256px;user-select:none;-webkit-user-drag:none}
#psvg{pointer-events:none}
#pzoom{position:absolute;right:8px;top:8px;display:flex;flex-direction:column;gap:4px}
#pzoom button{width:36px;height:36px;font-size:20px;padding:0}
#plist td:first-child{width:24px}
.pdot{display:inline-block;width:12px;height:12px;border-radius:50%}
"""

_POS_JS = r"""
(function(){
var COLORS=['#e6194b','#3cb44b','#4363d8','#f58231','#911eb4','#42a5c5','#f032e6','#808000','#9a6324','#000075'];
var names=Object.keys(PDATA).sort(),hidden={},col={};
names.forEach(function(n,i){col[n]=COLORS[i%COLORS.length];});
var map=document.getElementById('pmap'),tiles=document.getElementById('ptiles'),svg=document.getElementById('psvg');
var range=document.getElementById('prange'),slider=document.getElementById('pslider'),src=document.getElementById('psrc');
var z=14,cx=0,cy=0,minT=PNOW,maxT=0;
names.forEach(function(n){PDATA[n].forEach(function(p){if(p[0]<minT)minT=p[0];if(p[0]>maxT)maxT=p[0];});});
function wx(lon,z){return (lon+180)/360*256*Math.pow(2,z);}
function wy(lat,z){var s=Math.sin(lat*Math.PI/180);s=Math.max(-0.9999,Math.min(0.9999,s));
 return (0.5-Math.log((1+s)/(1-s))/(4*Math.PI))*256*Math.pow(2,z);}
function from(){var h=+range.value;return h?Math.max(minT,PNOW-h*3600000):minT;}
function upTo(){var a=from(),b=Math.max(maxT,a);return a+(b-a)*slider.value/1000;}
function visible(n){var a=from(),b=upTo();return PDATA[n].filter(function(p){return p[0]>=a&&p[0]<=b;});}
function ago(t){var s=Math.round((PNOW-t)/1000);if(s<90)return s+' s ago';if(s<5400)return Math.round(s/60)+' min ago';
 if(s<172800)return Math.round(s/3600)+' h ago';return Math.round(s/86400)+' days ago';}
function fmt(t){var d=new Date(t);return d.toLocaleString([], {month:'short',day:'numeric',hour:'2-digit',minute:'2-digit'});}
function fit(){var x0=1e18,x1=-1e18,y0=1e18,y1=-1e18,any=false;
 names.forEach(function(n){if(hidden[n])return;visible(n).forEach(function(p){any=true;var x=wx(p[2],0),y=wy(p[1],0);
  x0=Math.min(x0,x);x1=Math.max(x1,x);y0=Math.min(y0,y);y1=Math.max(y1,y);});});
 if(!any){names.forEach(function(n){var p=PDATA[n][PDATA[n].length-1];var x=wx(p[2],0),y=wy(p[1],0);
  x0=Math.min(x0,x);x1=Math.max(x1,x);y0=Math.min(y0,y);y1=Math.max(y1,y);});}
 var w=map.clientWidth-60,h=map.clientHeight-60;z=18;
 while(z>2&&((x1-x0)*Math.pow(2,z)>w||(y1-y0)*Math.pow(2,z)>h))z--;
 cx=(x0+x1)/2*Math.pow(2,z);cy=(y0+y1)/2*Math.pow(2,z);draw();}
function tileUrl(s,zz,x,y,ext){return '/YCC/Maps%20cache/'+encodeURIComponent(s)+'/'+zz+'/'+x+'/'+y+'.'+ext;}
function draw(){var w=map.clientWidth,h=map.clientHeight,n=Math.pow(2,z);tiles.innerHTML='';
 var s=src.value;
 if(s){var tx0=Math.floor((cx-w/2)/256),tx1=Math.floor((cx+w/2)/256),ty0=Math.floor((cy-h/2)/256),ty1=Math.floor((cy+h/2)/256);
  for(var tx=tx0;tx<=tx1;tx++)for(var ty=ty0;ty<=ty1;ty++){if(ty<0||ty>=n)continue;var x=((tx%n)+n)%n;
   var img=document.createElement('img');img.alt='';img.style.left=Math.round(tx*256-cx+w/2)+'px';img.style.top=Math.round(ty*256-cy+h/2)+'px';
   img.dataset.ext='png';img.onerror=function(){if(this.dataset.ext=='png'){this.dataset.ext='jpg';this.src=this.src.replace(/\.png$/,'.jpg');}
    else this.style.visibility='hidden';};img.src=tileUrl(s,z,x,ty,'png');tiles.appendChild(img);}}
 var out='';names.forEach(function(nm){if(hidden[nm])return;var pts=visible(nm);if(!pts.length)return;
  var d=pts.map(function(p){return (wx(p[2],z)-cx+w/2).toFixed(1)+','+(wy(p[1],z)-cy+h/2).toFixed(1);}).join(' ');
  out+='<polyline points="'+d+'" fill="none" stroke="'+col[nm]+'" stroke-width="3" stroke-opacity="0.8"/>';
  var p=pts[pts.length-1],x=wx(p[2],z)-cx+w/2,y=wy(p[1],z)-cy+h/2;
  out+='<circle cx="'+x.toFixed(1)+'" cy="'+y.toFixed(1)+'" r="7" fill="'+col[nm]+'" stroke="#fff" stroke-width="2"/>';
  out+='<text x="'+(x+10).toFixed(1)+'" y="'+(y+4).toFixed(1)+'" font-size="13" font-weight="bold" fill="#111" stroke="#fff" stroke-width="3" paint-order="stroke">'
   +nm.replace(/&/g,'&amp;').replace(/</g,'&lt;')+'</text>';});
 svg.innerHTML=out;document.getElementById('ptime').textContent=fmt(upTo());}
function list(){var t=document.getElementById('plist');while(t.rows.length>1)t.deleteRow(1);
 names.slice().sort(function(a,b){return PDATA[b][PDATA[b].length-1][0]-PDATA[a][PDATA[a].length-1][0];}).forEach(function(nm){
  var pts=PDATA[nm],p=pts[pts.length-1],r=t.insertRow(-1);
  r.innerHTML='<td><input type=checkbox '+(hidden[nm]?'':'checked')+'></td><td><span class=pdot style="background:'+col[nm]+'"></span> '
   +nm.replace(/&/g,'&amp;').replace(/</g,'&lt;')+'</td><td><a href="#">'+p[1].toFixed(5)+', '+p[2].toFixed(5)+'</a></td><td>'+ago(p[0])
   +'</td><td class=n>'+visible(nm).length+' shown, '+pts.length+' kept</td>';
  r.cells[0].firstChild.onchange=function(){hidden[nm]=!this.checked;draw();};
  r.cells[2].firstChild.onclick=function(ev){ev.preventDefault();z=Math.max(z,16);cx=wx(p[2],z);cy=wy(p[1],z);draw();};});}
function links(){var h=range.value;document.getElementById('pgpx').href='/webadmin/positions.gpx?ch='+PCH+'&h='+h;
 document.getElementById('pcsv').href='/webadmin/positions.csv?ch='+PCH+'&h='+h;}
function zoomAt(dz,px,py){var nz=Math.max(2,Math.min(19,z+dz));if(nz==z)return;var w=map.clientWidth,h=map.clientHeight;
 var mx=cx+(px-w/2),my=cy+(py-h/2),f=Math.pow(2,nz-z);cx=mx*f-(px-w/2);cy=my*f-(py-h/2);z=nz;draw();}
var drag=null;
map.addEventListener('pointerdown',function(ev){if(ev.target.tagName=='BUTTON')return;drag=[ev.clientX,ev.clientY];map.setPointerCapture(ev.pointerId);});
map.addEventListener('pointermove',function(ev){if(!drag)return;cx-=ev.clientX-drag[0];cy-=ev.clientY-drag[1];drag=[ev.clientX,ev.clientY];draw();});
map.addEventListener('pointerup',function(){drag=null;});
map.addEventListener('wheel',function(ev){ev.preventDefault();var r=map.getBoundingClientRect();zoomAt(ev.deltaY<0?1:-1,ev.clientX-r.left,ev.clientY-r.top);},{passive:false});
map.addEventListener('dblclick',function(ev){var r=map.getBoundingClientRect();zoomAt(1,ev.clientX-r.left,ev.clientY-r.top);});
document.getElementById('pzin').onclick=function(){zoomAt(1,map.clientWidth/2,map.clientHeight/2);};
document.getElementById('pzout').onclick=function(){zoomAt(-1,map.clientWidth/2,map.clientHeight/2);};
document.getElementById('pfit').onclick=fit;
range.onchange=function(){slider.value=1000;links();list();fit();};
slider.oninput=function(){list();draw();};
src.onchange=draw;window.addEventListener('resize',draw);
links();list();fit();
})();
"""
