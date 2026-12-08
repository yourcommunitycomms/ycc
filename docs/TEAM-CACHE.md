# Team message cache (YCC server)

Lets the YCC server hold a small team's **messages, reports, map points and last positions** while their phones
are off or out of range, so nobody needs an Android phone running all the time. A phone that comes back gets
what it missed, with the original times and no duplicates (every item keeps its id). The server never sees a
channel name in the clear and cannot read what the phones store.

There are two parts. The first is built into the YCC server; the second is optional.

## 1. Phones' team cache store (built into the YCC server)

Every phone with this YCC server as its **LAN storage location** keeps each private channel's messages, reports,
map points, positions and (if chosen) voice clips in a small database inside the server (`<store>/.ycc_teamcache.db`,
never served as a file). It is built for little traffic:

- **Upload once:** each phone uploads only its own items, each once, a few seconds after it sends them. If the
  server cannot be reached they wait, and go up when it can (tried every 2 minutes). Its own position goes up at
  most every 10 minutes, and only after it has moved 50 m.
- **Fetch only what is missing:** a phone catches up only when it needs to: joining a channel, coming back to the
  app after being away, the server becoming reachable again after a failure, or **Sync now**. It asks for what was
  stored since its last catch-up (or the cache time back, the first time), leaving out its own. There is no regular
  re-sync. Measured on emulators: a catch-up with nothing new is 17 bytes; one message and one position is about 230
  bytes; a 3-second voice clip is about 62 KB.
- Everything is sealed with the channel keys on the phone; the server sees only a hash of the channel, a hash of
  each phone, the item type, time, version and size. Items are stored by their id, so two phones uploading at once
  lose nothing and nothing is duplicated (tested with 2 x 200 items at the same moment).
- Setting: Settings > Channels and listening > **Get missed messages from team cache** (on by default).
- Options, on the same page as the server login (Settings > Data and backups > **LAN storage location** >
  Team cache), saved as soon as they are changed:
  - **Cache time**: 1, 2, 3, 7 (default), 14 or 30 days. Positions are kept 24 h at most (less if the cache time is
    shorter). The server keeps each channel for the longest time its phones ask for (30 days at most).
  - **Messages** (with reports and map points), **Locations**, **CoT** (TAK markers, and the positions of TAK
    users relayed into the channel, "NAME (TAK)"): on by default.
  - **Voice recordings**: off by default (size). When on, this phone's own transmissions (with *Record all voice*
    on) up to 1 MB (about a minute) go up as separate clips; a phone that comes back fetches up to 6 missed clips
    and shows them in Chat as "Missed voice from ..., from the team cache".
  - **Private messages and voice messages** (on by default): a private text or voice message not yet delivered
    goes up still sealed for the recipient (record types 13 and 14; a voice message as a clip), so the recipient's
    phone can fetch it when it catches up even if the sender has gone. Only the recipient can open it; others
    fetch the small text item but cannot read it, and skip voice messages not meant for them. The recipient's phone
    uploads a receipt (type 15), which marks the item Delivered on the sender's phone. All three are kept 24 h at most.
  - **Sync now** catches up and uploads straight away; the last result (with bytes sent and received) is shown.
- Private channels on air only (A-H). Never Public or cloud groups, or files.
- Needs the YCC server from 2026-12-08 or later; a plain WebDAV / NAS store is not used for this.
- The first versions (0.1.490862 / 490883) used files in a `TeamCache` folder instead. Phones no longer use them;
  the admin page offers to remove them.
- The admin page (**Team cache** tab > Phones' team cache store) shows what is stored; channels added there show
  their own counts (phones, messages, points, positions, voice). **Empty the store** clears it.
- Format: docs/PROTOCOL.md, "Team cache store".
## 2. Live listener service (optional)

A small Python service on the server's **host** (not inside Docker: it must hear the phones' WiFi broadcasts)
that joins the channels you add on the admin page and acts as a quiet member:

- It keeps messages, reports, map points and positions it hears, and counts who is on each code **now** and in the
  **last 24 h**.
- It answers the app's own catch-up requests (sent when a phone joins or comes back to the front) with what that
  phone lacks, from as far back as that person has been away (up to the retention), and when someone is heard
  again after a gap it offers them what they missed. Works with every app version.
- **Message primary / Message alternative** buttons on the admin page send a chat message as the cache's call sign;
  phones that are away get it when they come back.
- It never sends a position of its own and sends no presence.
- With the YCC bridge running on the same computer it talks through the bridge, so remote people and the cloud
  relay get its replies too.

### Install

On the host, over SSH (Raspberry Pi OS on arm, or x86 Debian / Ubuntu; Python 3 only):

```
curl -fsSL -u ycc http://mypi.local:8647/webadmin/cache-installer.sh -o ycc-cache-install.sh
sudo sh ycc-cache-install.sh
```

(curl asks for the admin page password.) Or, from a copy of the server folder: `sudo sh cache/install-ycc-cache.sh`.
The installer finds the store folder by itself (the Docker container's `/data` mount, `/etc/ycc-files.env`, or the
usual places); give it as an argument if not, e.g. `sudo sh ycc-cache-install.sh /srv/ycc-files`.

It installs to `/opt/ycc-cache`, creates `ycc-cache.service` (enabled and started, also at every boot) and
`ycc-cache-control.path`, which lets the admin page's **Start / Stop / Restart** buttons work without giving the web
server any sudo rights (the page writes one word into `<store>/.ycc_cache_ctl`). With `ufw` on:
`sudo ufw allow 47474/udp`.

Remove: `sudo sh ycc-cache-install.sh --uninstall` (the cached data in `<store>/.ycc_cache` is kept).

### Use

Admin page (`http://mypi.local:8647/webadmin`): the bar at the top of every tab shows the service (installed or
not, running or stopped, version, uptime) with Start / Stop / Restart. On the **Team cache** tab:

1. **Add a channel**: on/off, the cache's call sign (e.g. BASE), a note, and the channel codes exactly as typed in
   the phones, each with a label (Primary, Alternative, Channel A...). The tag shown matches the tag on the phones'
   channel line.
2. Each channel shows, per code: people on air now, last 24 h, cached messages, map points, positions, the last
   message, and the phones' cache file; then who was heard last with their last position.
3. Type a message and press **Message Primary** (or another code, or All codes). Tick *read aloud* to have phones
   speak it.
4. Per channel (Edit): **Cache time** (the cache setting, or 1 to 30 days) and what it keeps: **Messages** (with
   reports and map points), **Locations**, **CoT** (TAK markers and TAK users' positions) and **Voice recordings**.
   The service does not record voice itself: Voice means the phones' voice clips for that channel in the server's
   store are kept for the cache time; untick it and the service removes them (hourly). All four are on unless turned off.
5. **Cache settings**: keep for (days, default 7, for channels left on "Cache setting"), positions replay on/off, network (through the bridge / app port),
   **Ask the team for anything missed**, **Clear cache**.

Files: settings `<store>/.ycc_cache.json` (holds the codes, readable only by the web server's user), state
`<store>/.ycc_cache_status.json`, data `<store>/.ycc_cache/cache.db`. Logs: `journalctl -u ycc-cache -f`.

### Notes

- Phones that receive replayed positions list those people as last heard at the time of the fix. With the live
  service, a replayed position is sent as a relayed position, so the person shows briefly as heard (the setting
  can be turned off).
- Signed channels (a changed Public key, cloud groups) cannot be served by the live service: it cannot sign.
- Docker setups: the service runs on the host next to the container; the container only shows the page.
