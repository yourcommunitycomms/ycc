# Your Community Communications: copy-paste prompt to recreate it (compatible)

Paste everything below the line into an AI coding tool (it was built with Claude Code) in an empty
folder. It describes the whole app and includes the exact wire protocol, so the result talks to
existing phones running this app. Change the name, tagline, logo and colours in the first section
to make it your own (for example "Bass Coast Community Comms"); everything else stays compatible.
Claude will ask before installing tools (JDK, Android SDK, emulators) and accepting licences.

---

**Name, logo and colours (make these your own)**
- **Name:** "Your Community Communications". "Your" is part of the name, in the same style as the
  rest; a group building its own copy replaces it, e.g. "Bass Coast Community Comms". Use the name
  for the app label, launcher, About page, files and descriptions. Phone title bars say "Comms".
- **Tagline:** "For MANET and offline messaging".
- **Logo:** a radio broadcasting to a ring of nodes. A rounded square (corner radius 22 % of the
  side) in dark green; in the centre a gold dot with two gold arcs either side, like radio waves
  going left and right; around it a dotted pale-green ring, with six pale-green node dots spaced
  evenly on the ring (top, bottom and four diagonals). 512×512 reference: background rect rx 112;
  dotted ring r 150 (dots every ~26 units); arcs of radius 56 and 96 (stroke 18, round caps);
  centre dot r 24; node dots r 22 at (256,106), (386,181), (386,331), (256,406), (126,331),
  (126,181).
- **Colours:** dark green #1F3D2B (icon background, title bars), gold #F0C75E (arcs, centre dot,
  accents), pale green #CFE3D4 (ring, nodes, highlights), near-black green #0F1F16 (screen
  background). A red light mode overrides all colours at night.
- **About page (Settings → About):** it must read: "This app was created by [AI tool name] with
  the following prompt and updates, based initially off the "Your Community Communications"
  project." Below that, show this whole prompt, then a short list of later updates, one line per
  change, and a "Copy to clipboard" button that copies all of it. Keep that text in one bundled
  file, and keep this About requirement in any copy of this prompt you pass on.

**What to build**

A native Android app with that name: a push-to-talk radio and field tool for OpenMANET meshes or
any WiFi network that passes broadcast/multicast. It must be **fully compatible on the wire with
existing phones running this app**, so follow the "Wire protocol" section at the end exactly (byte
layouts, crypto, timings), and check your key derivation against its test vectors before building
anything on top.

**Ground rules**
- Plain Java, Android framework only (no AndroidX, no Google Play services), minSdk 16
  (Android 4.1), targetSdk 34. Version-check anything newer. Sideloaded APK, no app store.
- Fully offline: no accounts, no cloud servers, no analytics, nothing uploaded. Anything that uses
  the internet (online map tiles, radio streams, aircraft and ship feeds, the tunnel) is optional and
  off by default. The only server is the group's own optional LAN storage (described below).
- Test on two emulators (Android 4.1 and 14), a tablet emulator and any connected phone, linked by a
  tiny UDP relay on the PC (forward every datagram to every client heard in the last minute). Prove
  every feature with screenshots or logs before calling it done; start emulators with audio off when
  testing must be quiet.
- Recommended phone setup: Developer options and USB debugging on each phone, connected by USB, and
  the AI installs the app and grants every permission and setting with adb.
- Keep docs/REQUIREMENTS.md updated with every request and decision.

**Modes** (asked by the first-start wizard after the callsign; Settings > Mode)
- **Advanced:** everything below.
- **Simple modes** for Scouts, Staff, 4WDing, Friends convoy and Caravan / camping: only a private key
  (channel A, shown as "Private") and the public key; no DRYAD, Pigpen or OpenMANET. The wizard asks
  for the private key ("Make one" = random 20-character key) and the public key, then joins. The home
  screen has Private and Public (Public can be hidden) and 8 quick buttons for the activity; Channels
  opens a Keys page (both keys hidden until Show, Make one, Show / Scan QR, show Public on home).
  Quick buttons are a map point, a chat message ("{me} is going on a short break", "Meal ready in 15
  minutes, at {in15}") or "share location until stop":
  - Scouts: meeting point, evacuation point, first aid station, trail start / end, help needed,
    water, toilets, group here, all good.
  - Staff: help, medical, security (points), long break, short break, back on duty, on my way,
    cleanup needed (messages).
  - 4WDing: flat tyre, rescue needed, share until stop, bogged, hazard / washout, track closed, camp
    here, regroup point (at the map +), stopping, all clear.
  - Convoy: issue, need fuel, next toilet, share until stop, food stop, slow down, meet here, parked.
  - Camping: meal ready now, meal in 15 min, BBQ, our camp site, cabin, car parked, playground,
    toilets / showers, camp kitchen, friends' site, pool, kids come back.
  4WD and convoy alert when someone on the channel has not been heard for 2 minutes. 4WD has crash
  detection* (a ~4 g jolt opens a 30 s "Are you OK?" with I'm OK; no answer sends a rescue point,
  a message, a Call to everyone and shares location until stopped). Both switch in Settings.
- **Intercom** (a phone or tablet fixed to a wall): no title bar, only three menu dots (Settings,
  Audio, Contacts, Radio streams, Set intercom key). Big room buttons (saved callsigns, "(not
  heard)" when off air, refreshed every few seconds) plus Everyone; hold to talk or Hands-free
  toggle; talking to one room uses VOICE_TO so only that intercom plays it. History / messages
  (records all voice by default), long-press a room to message or Call it, Camera (a gate camera's
  snapshot URL refreshed every second), Blackout (auto after 60 s without a touch, on by default;
  long-press to switch auto off). Always joins its private channel (whatever Rejoin on start says),
  rejoins after 10 s off air, has no Exit, and comes back to the front a minute after being left
  (SYSTEM_ALERT_WINDOW; Android 10+ asks once for "Display over other apps"). Sideways: rooms left,
  every button in one column on the right.

**Radio**
- Full duplex, many to many: everyone hears everyone, overlapping talkers are mixed, you keep
  hearing while you talk. Echo cancelling and the call audio mode so duplex works on a speaker.
- PTT: hold the big on-screen button; toggle mode; a learned hardware key (USB PTT, headset button);
  a Bluetooth LE PTT button chosen in Settings (works with the screen off, e.g. the FalconClaw's
  "BLU-PTT"); VOX with level slider, live meter, 3 s pre-roll and 5 s hang. Optional start tone (a
  0.16 s rising beep at the start of each PTT transmission, off by default).
- Channel name = passcode (see protocol). Slots A, B, extra channels C–H (off by default), Public
  (published, editable key) and an experimental OpenMANET talk-group mode (unencrypted Opus in RTP,
  half duplex). Re-joining keeps the old channel on air until the new key is derived, then swaps.
  Rejoin on start (on by default); Leave turns it off.
- Acknowledgements: "Heard by …"; if nobody acknowledges within 5 s play a tone and say
  "Transmission failed", with Resend now and Retry in 5 min / 15 min / 1 h / at a time, 1–99 tries.
  A tap too short to send audio is never "failed".
- Dual watch: talk on one channel and also listen to every channel ticked Listen (A–H, Public).
  Pin icon on a listening channel (Prefs pttPins): the radio screen's big PTT (buttons home only) is
  split with a PTT per pinned listened channel (max 3); the main engine's mic goes only to that
  listen-only engine (RadioEngine.setTransmitOn), no resend/history. Colours: green on air, grey
  listened, blue = channel with the newest received voice, red talking. Text as voice row splits the
  same way (sendTextTo(slot, "[say] "+text) for a pin).
  Listen-only channels only ever send acks (plus what the user sends there on purpose). Quiet (both
  ears, 70 %) or Stereo (one listened channel: the earlier one left ear); per-channel mute;
  optionally save their voice as WAV recordings in Chat.
- Call asks Everyone / one person / Cancel. Ringing: ~6 s of ringtone plus a loud two-tone trill and
  vibration, a full-screen red alert (over the lock screen) with ACKNOWLEDGE (sends "X heard the call
  from Y") and Stop ringing only.
- Status: Available / Away (voice heard also saved to Chat with a notification) / Stealth (nothing
  plays, rings or speaks; saved; buzzes). Volume all the way down or silent / vibrate = stealth
  (option). A Call to a turned-down phone turns it up for the ring and then restores it. Status and
  battery go out with presence; changes show as Chat lines. Record all voice (option): every
  transmission heard or sent saved to Chat.
- Possible gunshots alert* (untested, off): 3 sudden mic-clipping bangs in 10 s send an alert with
  position.
- Radio silent: receive only; nothing at all is sent. Ending it asks for confirmation.
- Network: broadcast or multicast, a network picker (WiFi, VPN, USB tethering / Ethernet), extra
  unicast peers (host:port).
- **Tunnel comms** (Settings, advanced): a relay phone (best the commander tablet) with one forwarded
  port per remote person, each keyed by its own DRYAD row; remote phones send and receive everything
  through it over the internet, UDP with TCP fallback (see protocol section 11).

**Audio**
- Audio screen: devices in use, each with a cog: sound (Automatic = loudspeaker unless a headset is
  in / Loudspeaker always / Earpiece or headset), microphone (Automatic or a chosen input, Android
  6+), ringer for Call alerts (follows media, or loudspeaker always, Android 6+) and the PTT button
  (learn / clear). Call and media volumes, hearing boost and mic level (50–400 %), meter, echo test.
- Bluetooth headset: while on air, radio audio and mic over SCO. A wired headset plugged in or pulled
  out while on air moves the audio with it.

**Home screen** (setup lives in Settings): up to 4 channel buttons (chosen with eyes on the Channels
page; the one on air yellow, listen-only ones a white-centred circle); a Channels button (no
Join / Leave on the home screen: the Channels page lists every channel with Talk here / Leave
(confirmed), Listen, eye, key = DRYAD, note, and a menu with name, swap with A/B, mute); Contacts
(n online, red at 0); status button; camera shortcut; quick map point buttons; share location 30 min;
Call; Silent; Chat (amber with an unread count); Reports; Map; Lock (blocks setup until a long
press); optional Black screen button; big PTT; a blank strip at the bottom so the phone's own buttons
do not hit PTT. ▲ hides the title bar, a small ▼ brings it back. Two styles: Radio (big PTT) or Map
(mostly map, small PTT, "Mark…" asking at the X or at me). Landscape layouts for both. Black screen
after N seconds without a touch (Settings; warn if the phone's own timeout is shorter). Every other
screen has a house button back home. The **map home is the default** (phones set up before keep
theirs, offered the map home once). A **Shortcuts** page (radio home button, dots icon in the title bar):
the current power mode, Mission mode, Anchored and battery, status, location sharing, radio silent and
Fake GPS at the top (tap to change), then every shortcut whatever the mode; the radio home keeps four
quick buttons picked there. Menu: Chat, **More…** (the rest grouped by job: Talk and chat, Map and
location, Team, Cameras and power, Codes, Network, Tools, Screen; only what is switched on), Settings,
Exit (off air and close). **Device roles** (Phone radio + "I lead a team", Commander, Public intercom,
TV / display, Camera monitor, Network gateway) only turn things on, never Anchored; the wizard is role
first; the Channels page has Simple | Advanced at the top (= the group type) and a shown / hidden eye on
every channel (hidden: no home button, no pinned PTT). Settings pages: Me, Channels and listening, Voice
and PTT, Alerts, Screen, Power and batteries, Location and privacy, Network, Security, Data and backups,
Advanced and Region features (checklist, all off, More… for the obscure ones, an Advanced setup list),
About and updates. The phone setup QR also carries role, group, lead, call + nameLock, anchored and
features, and is applied without asking. **Walkie mode** (group "walkie", offered first: Walkie / Simple /
Advanced) is the whole app on one page: map (compass North up / Compass up with speed, map controls for
Street / Satellite / Topo, destination and tile download, zoom, show everyone, centre on me) and a big round
PTT with Status, Share location, Add POI (9 favourite / recent icons + search) and Chat tiles; one channel,
YCC (burst / live) or TAK (setup field "wtak"), no Fake GPS, data Always online, a one-page settings screen
with "Advanced modes…" at the bottom behind an optional PIN (setup field "walkiePin"). A Permissions screen (Settings, and once at first start) checks and asks for
everything with phone-maker power-saving instructions.

**Contacts:** everyone heard with status colour, last seen, battery, distance and bearing, show on
map, private note (hidden while locked); grouped into teams (team = channel) with Message / Call per
person and Message team / Call team. "Less details" = one line each.

**Tablet commander view** (tablet in landscape): side panel (Contacts / Channels, hideable) next to
the map, columns about 30 / 40 / 30 % so 7-inch tablets fit; Broadcast talks and messages to several
listened channels at once; smaller PTT; every map-point button of the profile.

**Quick map point profiles:** Friends, Security, Firefighting, Military, Custom (edit button text,
announcement with {me} {in10} {in15} {in30}, icon, duration, my position or map centre) and the
simple-mode sets above. Icon pickers list the profile's icons first.

**Map and compass:** offline z/x/y tile folders (e.g. ATAK imagery), optional online tiles
(OpenStreetMap, Google satellite, OpenTopoMap, Google terrain, Esri topo, custom URL) with a
see-through layer on top; offline with no tiles asks for 10 s "online for 5 min?". Live "Me" arrow
(GPS course on phones without a compass), accuracy circle, reason shown when there is no fix.
Everyone's last position with a compass list. Map points with icon, note, expiry; edit, Move… (drag
under the +, Save here), remove, asking "announce the change?"; Navigate (online: Google Maps or any other app; offline: own A* router over OpenStreetMap roads from Overpass, stored as gzip cells of 0.25 degrees in maps/_routing and "Maps cache/_routing" on the LAN storage, junction-only graph, driving / walking, turn prompts, reroute when off the route; a POI note tag [personal] keeps a point on the phone only, never sent; [fence:me] / [fence:channel] on a rectangle, circle or oval makes it a geofence that its creator's phone checks every 15 s against contacts' last positions, alerting (tone, speech, notification, optional chat to the channel) when one goes from inside to outside; offline routes warn once beyond 500 m off (Settings: alert on, tell the channel off) and stop auto-rerouting beyond 500 m; routes are planned first (Start / Route… / Stop): closed roads (edges within 25 m of a marked point avoided), via points (legs joined), share as chat text "Route to … (summary)\n[route] m=0|1;n=name;p=lat,lon|…(start, vias, dest);x=lat,lon|…" which a tap in Chat opens as the same plan (x entries may carry a third field: when closed, ms); Specialised menus (prefs menu_array/report/tasks/nomad/vicemergency/trains/stopnames/artc/atak/cast/calendar/relayadmin/bluetti/trex, all off by default; trex = T.REX Arms Topo Map: with it off no Layer choice, no Data import and layers entry, no cache-server upload or tile streaming, files kept; Cloud group = an extra public-like channel slot "Cloud" (prefs cloudName/cloudKey/cloudRelay/cloudRelayKey, CloudGroupActivity) with its own internet relay client (Tunnel.cloud, HELLO lists only its tag; the relay's "community" user kind lets many phones share one key, one child session each), share link ycc://cloud/base64url(JSON) and QR YCCCLOUD1|JSON (see PROTOCOL 11.1.1), the cloud channel always signed like a changed Public key, with a receive-only variant ("ro":1, listen key as "k", CloudGroupActivity Show receive-only code; join dialog says RECEIVE ONLY; ChatActivity refuses to send when the engine is listenOnly); "Share my location with public and cloud groups" (pref shareLocPublic, off) gates TYPE_LOCATION and TYPE_MARK in RadioEngine.send for Public and Cloud engines (publicLike), with a warning dialog to turn it on; calendar = Calendar and notes: personal entries in files/cal-mine.json, team entries as "[cal] " chat JSON, reminders by AlarmManager (setAndAllowWhileIdle) to a receiver that notifies and optionally vibrates, rescheduled at app start; notes in files/notes.json with pictures in files/note-images and "[img:name]" markers shown as ImageSpans; cast = a menu item opening android.settings.CAST_SETTINGS (then WIFI_DISPLAY_SETTINGS) after a warning that casting streams video continuously; with castAutoOff (default off) the service checks each minute for a presentation display and, after 1 hour without a touch in the app, selects the phone's own MediaRouter route for live video (or notifies if still casting), Settings > Home screen and menus; the phone setup QR carries "menus": comma-separated keys to turn on; a team setup code turns on tasks, and report when it has a code); ARTC overlay: ArcGIS query of https://services7.arcgis.com/VhGABKWvW4uih8Rb/arcgis/rest/services/ARTC_Rail_Centreline_Ln_view/FeatureServer/8 per zoom-9 tile (envelope, outSR 4326, maxAllowableOffset 0.0002, paged by 1000), cached as JSON in maps/_artc, drawn from zoom 6; Trains (live) feed: GTFS Realtime protobuf decoded by hand (FeedMessage.entity.vehicle position / trip / vehicle label; trip_update stop_time_update), Melbourne preset https://api.opendata.transport.vic.gov.au/opendata/public-transport/gtfs/realtime/v1/{metro|vline}/{vehicle-positions|trip-updates} with the key in KeyID and Ocp-Apim-Subscription-Key headers, plus one custom feed (URL, trip-updates URL, header, key), every 30 s or 2 min, trains within 80 km, tap = next stops (names from an imported stops.txt); map menu Routes… lists saved (kept) and the last 10 planned routes; closed-road markers are remembered with their time and a later plan going within 25 m of one asks Avoid / Ignore / Forget; automatic reroute is off by default (Settings); Send map tiles packs several sources (more/set/NAME/, more/cache/ID/) and routing/ cells) or any
map app; icon buttons (Me, All, POI, Sync with Resync, Points filter, Pad, Fake, Tiles; landscape: a column on the right); long-press to drop; camera photos drop a photo point. Dragging shows the +'s
distance and bearing. A centre-on-me target button next to the corner compass; tapping the compass
opens a full-screen Silva-style baseplate compass: travel arrow, red/white needle, a bezel dragged to
set a bearing with an orienting arrow, "turn left/right N°", the declination line at the top (GeomagneticField at the radio's last fix or last known position) and a declination offset arrow tick (amber MN/TN arrow on the bezel, prefs map compassOffsetArrow), Set to my heading, Bearing to X, true /
magnetic with declination, and map points around the edge or as a list (tap one for a red arrow).

**Chat and reports:** text, reports, map points, files and pictures for the channels on air; private
messages (per-phone RSA keys); acknowledgement mode for range tests. Reports: SALUTE, SPOTREP,
SITREP, LACE, ACE, 9-line MEDEVAC, CASEVAC, MIST, POSREP, LOCSTAT, AAR and custom, one field per page
with quick picks, location and DTG; send now, at a time, or as a map point; Cancel. Catch-up sync
every 5 min covering 30 min. To / Message / Send in one even row.

**Data:** location, files, camera photos (shrunk to 1600 px; phone camera app, choose an app, USB
camera* or network camera* snapshot URL), screenshots and map tile packs; resilient on lossy WiFi
(NACK repair, SHA-256 check).

**Codes:** Modern DRYAD sheets (26 rows A–Z, each a random permutation of A–Z plus two chosen
symbols for space and new line), batches with validity windows, names, colours, age rules,
emergency rebuild from a phrase; share as text, QR or over the air (warn on Public); a row can
become channel A, B, any of A–H or the Public key (→ X). Keyed pigpen: write from a DRYAD row and
decode on a tap pad.

**Internet audio** (Settings, off by default): Radio streams in the menu plays public scanner feeds
(a stream URL or a Broadcastify feed number, e.g. CFA district dispatch), one at a time until Stop.

**First start and shared setup:** random callsign like TANGO38; wizard: callsign, "Quick set from a
QR code" (Scan QR code / Skip quick set; a phone setup QR code, see below), units (metric default / imperial, on the callsign step), "Advanced or simple" (a note: Advanced modes revolve around DRYAD sheets for encryption, messages and channel names, shared between trusted devices; Simple modes have fixed keys set next), mode, then for
Advanced the public key (default `publicchannelkey`), what the group is for (sets the map-point
buttons) and whether to create one never-expiring DRYAD sheet (row A → A, row B → B; "no" joins
Public to wait for settings). Settings > "Share these settings and DRYAD sheets" sends everything
except the callsign and phone-specific settings (audio devices, tunnel, PTT key…); receivers are asked
"Clear all settings and accept the new ones?".

**Protection and housekeeping:** PIN for DRYAD, pigpen, channel names / QR and Settings; lost-device
option (2 wrong PINs erase all of the app's own data, sending nothing); secret triple-tap wipe on
the callsign; red light mode; blackout (double-tap to wake; backlight exactly 0 and no hint text, with a Settings option for 0.01 on old devices where 0 stops touch; power button or pausing ends it). Clear mission data (chat, reports,
files, recordings, map points, contacts' positions; keeps sheets, channels, settings, maps; must
leave every channel first). Clear all data and exit (next start runs the wizard).

**More map, comms and code features**
- Maps: "Online map tiles…" for 5 min / 1 hour / 1 day / always / offline now; Android 4.x swaps
  OSM/Topo/Esri for Google road tiles (old TLS). The + as lat/lon and MGRS; ▼/▲ folds the map's
  buttons away; "+ POI" at the +; home map centres on me when opened. POI shapes (rectangle, circle,
  oval, line, arrow, text box) with colours and "Also share on Public"; photo points keep direction
  and field of view (a cone); icon picker by category with a filter (military unit and decision
  icons); Emergency services profile; Settings > My map icon. Maps redraw only for heading changes
  of 2° or more.
- Fake GPS (Settings): a random fixed spot within 2 km of a centre, used for everything; the LOCATION
  flags byte marks it, others show "NAME (Fake)"; "+ Fake being here" on the full map.
- Aircraft (ADS-B, off by default): a MANET receiver's aircraft.json, or adsb.lol / airplanes.live
  around the map centre; slow mode (5 min online, 30 s local) by default; "Share ADS-B data" sends
  them to the channel (TYPE_ADSB). Ships (AIS, off by default) from Open Waters
  (`https://ais.openwaters.io/v1/vessels?bbox=…&max_age=30m`, optional key) shared as TYPE_AIS;
  turns itself off inland.
- ATAK: import MBTiles / osmdroid SQLite as offline map sets, export the view for ATAK, an ATAK map
  source XML for the LAN tiles; "Enable ATAK compatible" (off, warned): CoT position every 30 s on
  239.2.3.1:6969, ATAK positions and GeoChat All Chat Rooms (224.10.10.1:17012) shown, Public messages
  sent to it; never private channels, voice or DRYAD.
- Commander view: ▶ slides the side buttons away leaving a small PTT and + POI on the map.
- Burst voice (Audio page): record while PTT held, send as one file on release, auto-play
  (AMR 4.75k to AAC 48k). Text as voice: button beside PTT sends chat text "[say] " + text; receivers speak "X says: text" with the POI TTS (not stealth, only if under 2 minutes old). Unacknowledged Call: after 30 s a local unread "Missed call from X" (Chat category Voice), then every 5 min up to 12 times beep, buzz, notification and call screen (Stealth: buzz and notification only); tick on by default. Channel array (ChannelArrayActivity, rows with code, name, keys, remote, cache, profile, area, approved code; YCCT1- team keys skip PBKDF2; monitors for each row, sound off, recording on; print via WebView; setup QR with "team" and per-set ticks). ReportUp: TYPE_UP packets sealed by ECDH to Q in the listen key with an approved code (HMAC from the full key), acked by "[up-ack:id]" on Public, SOS repeats. Tasks ("[task] " + JSON messages, newest rev wins, first author owns). PrivateContacts (YCCPRIV1| QR, watched as monitors, Talk on slot H). PowerMode (Settings > Power and sleep): Normal, Saver (presence and GPS 30 s), Ultra (screen off: locks released, Mixer paused, alarm every max sleep time (prefs maxSleepMin 1-60, default 5) to send presence and catch up, tone if unread grew), Offline (status says Offline; PTT records to files/offline-voice, sent as bursts once someone is heard; no prompts, sync or tunnel; idle when alone and screen off); 3 min normal after PTT; battery levels ask once; presence third byte = check-in (1-180 tens of seconds, 181-210 = 31-60 min) so others do not count it as lost; fourth byte flags (bit0 burst, bit1 mission) + 2 bytes mission minutes left. Mission mode (prefs missionUntil, 1-24 h): own phone NORMAL, live voice, full GPS; others who heard a mission phone in the last 10 min cap Ultra at Saver and show "Mission mode on by X until HH:MM" (tap the channel line to acknowledge and hide it until a new or extended mission). Burst voice default on for new installs (wizard page after the callsign; setup QR "burst"); never for the OpenMANET compat group; contacts show a grey small "B". MotionWatch (significant motion trigger 18+, 2 s accelerometer sample a minute, wake-up proximity 21+): GPS rests after 3 min still with the screen off (prefs gpsRest), sendFix then sends the last fix with time now; motion, power plug and proximity make a sleeping phone check in (max once a minute). Network provider stops at a GPS fix <= 30 m. Adaptive presence in Normal (5 s if voice in last 2 min / screen on / mission, else 30 s, 60 s after 10 min quiet; PowerMode.lastVoiceMs); Wi-Fi lock low-latency only while busy else WIFI_MODE_FULL (swapped in place); prefs deepSleep (opt-in): screen off and quiet -> CPU wake lock released, 60 s alarm check-ins. Away status (RadioEngine.myStatus AWAY, not Offline) = Ultra sleep; contacts word it "Away, auto check-in in about N min" from lastSeen + checkInMs (Contacts.checkInMs now merged from presence). Anchor (prefs anchor, presence flag bit2): always NORMAL, never deep sleep; sleepers cap sleeps at 10 min unless an anchor was heard in the last 10 min; unplugged 10 min -> chat "Anchor X lost mains power" + owner notification, plugged back -> "back on mains power". CheckInWindows: silence window k starts at k*period +/- period/6 (SHA-256 of channel|win|period|k), open len minutes (prefs silencePeriodMin 0/15/30/60/120/240, silenceLenMin 3/5/10); outside: RadioEngine.radioSilent forced, PowerMode.outsideWindow sleeps until the next window, PTT records and keeps, presence check-in = period+len, drop alerts off; overdue mark min(4 min, 0.8 len): random 2-20 s wait then chat "X is overdue for the check-in window." + hidden "\n[overdue:X]", hearers extend 5 min, two misses notify with last position. Burst sleep (prefs burstSleep, default on): all recently heard stations voiceMode 1, me burst, screen off, quiet -> awake while now mod 30000 < 5000, alarm to the next 30 s mark, kept bursts sent at the window. MediaButtons: media session (21+) or registerMediaButtonEventReceiver when the learned PTT key is a media key. Exit with others online: "Going offline as planned" / back in 1-24 h sends chat "NAME is offline as planned, back about HH:MM" + hidden line "\n[offline:BACK_MS]" (PlannedOffline: no drop warning, overdue after back + 15 min). Black wake option; red light schedule. After Exit while on air the next start asks to reconnect (slots and remote state). With a tunnel and home SSID set, one prompt per network change: disable remote at home if on for all, enable away if off. Map Layer dialog: map type plus ticks for ships, aircraft, alerts (setOn keeps the last source). Data Tile Management (geo/TilePrefetch: ticked zoom levels (12-17, z8-11 always, 16-17 refused above 20 km) for the current screen box, or in a circle of 1-200 km round the +, or World = every tile of z8-9, forced super slow, optional super slow mode: 1 internet tile per 2 s, 30 s rest after a failure, for each ticked map type, local then LAN source and named sets then net at 200 ms gaps, uploads what the LAN lacks; TilePrefetchService foreground service type dataSync with wake and WiFi locks, pause and resume, saved job in prefs prefetch). Secondary map server (prefs lan2Url/User/Pass, never shared; read after the primary, upload fallback; TilePrefetch.beginSync walks folder listings of Maps cache and copies missing tiles, never deletes). Named LAN tile sets (LanTiles.namedSets from the Maps cache folder listing, skipping name-hash source folders and _ folders; read after the source folder, before online, only when the source is imagery so maps never mix). Full map scale bar and two-point ruler (distance, bearing, back bearing). Map Layer button (street, satellite, topographic presets). Map search (MapSearch: GeoNames AU.zip / cities500.zip filtered by country, class P; Overpass csv of named highways around the centre, one per name per ~1 km; files/search/*.tsv name,kind,lat,lon,area; LAN Search/places-CC.tsv; Nominatim online with countrycodes and viewbox). Tunnel per channel (prefs tunnelSlotN; Tunnel.tags = only those channels and Tunnel.onlyTags filters what is sent when the all-channels switch is off). Bulk POIs (BulkPois: CSV Name,Icon,Lat,Lon,Notes[,Layer]; icon 47 grey dot for unknown; [layer:X] note tag and a layer filter; QR parts 'YCCPOI1 i/n'; quiet sends). Enigma CW (audio/Morse: 8 kHz tone WAVs with 5 ms ramps, PARIS timing 1200/wpm ms, optional VOX lead-in tone at 1900 Hz, outside the decoder's 300-1500 Hz Goertzel tone search and k-means dot/dash decode; Cw.java format with %R% %SheetID% %StartRow% %CipherText% %Call% and <prosigns>, parsed back by regex; CW mode = RadioEngine.cwMode: stealth, PTT/VOX/bursts off; CwReceiver records from first tone to the clear-air gap; optional CW Decoded / CW received lines to Chat; optional relay of private texts out by CW via CwPlayer, waiting while CW is heard; cw prefs keep the mode across crashes). Burst cleanup (audio/BurstCleanup, off by default): MediaExtractor/MediaCodec decode, 120 Hz high-pass, downward expander under the noise floor, speech level to about -18 dBFS (max +20 dB, hiss capped at half), soft limiter, played from a temporary WAV. Location requests: chat text 'LOCATION REQUEST: ' on private channels, answered by a prompt or automatically (Mission and data tick, off). Chat filter by category (prefs chatHidden bitmask). POI pose tag [pose:rot;size%;arrow] in the note (rotation, 50-1000% size, heading arrow; pose-only edits go [quiet]). Map menu Emergency alerts (CAP, geo/CapFeed: VicEmergency osom-geojson, NOAA api.weather.gov alerts at the map centre with zone outlines, or custom CAP XML / GeoJSON; shaded areas). Share my camera (CameraShareService: foreground service type camera/microphone/dataSync, camera on an off-screen SurfaceTexture so it runs after Home or Blackout, red-dot notification with Stop, torch via FLASH_MODE_TORCH, the screen shows the last sent picture; Blackout in Video feed and Share my camera top rows; VideoTelemetry overlay on by default: rotation vector or accel+magnet remapped AXIS_X/AXIS_Z for camera heading, tilt, roll; own 1 s GPS; 3-line band + north arrow drawn on the frame before JPEG) (phone or network camera, 160–320 px, 1–5 fps, 10–15 fps for 160 px; optional audio as packet 17 with chunk count 0, IMA ADPCM, played only while Video feed is open)
  and a Video feed grid. TV mode (map, chat cards, cameras; Android TV opens it by itself).
- Pinned announcements in Chat (resent to newcomers); automatic key rotation hourly / daily (not
  Public); read-only Public listen key (YCCL1-…, P-256 signed key changes).
- PTT reads "network not connected" with no WiFi/Ethernet, tunnel or extra peers. Tunnel: "Use the
  relay now" switch, and an offer to test the relay after a minute with nobody heard.
- OpenMANET (off by default, menus hidden until on): talk groups, node web page, and an internet
  gateway switch* via the node's ubus API (toggles DHCP option 3 with a note and a backup; password
  never saved). Project NOMAD screen: ask its Ollama AI (port 11434) and open its Command Center.
- DRYAD: 5-letter sheet IDs, optional random row order, AA–ZZ sheets (676 rows, not QR), Enigma
  (plain/cipher boxes, Paste/Copy, digits as words, QR YCCE1|id|row|cipher), Challenge and response,
  a "How modern DRYAD works" page; Pigpen opens from the DRYAD screen.
- Contacts > More details: Remove and Add/Edit note on each row.

**LAN storage (on the phone)**
- Settings > LAN storage location: WebDAV/HTTP base URL (e.g. `http://server:8647/YCC`), user,
  password (never shown again), Test. Maps read `Maps cache/<host-hash>/z/x/y.jpg` from it before
  going online and copy every online tile to it; "Sync tiles (LAN storage)" syncs the view both ways.
- LAN sync and updates (per phone, never shared, all off): auto update from `Updates/version.txt`
  ("<versionCode>\nYCC.apk") and the APK (installed via a notification; versionCode = minutes since
  2026-01-01); logs to `Logs/<callsign>/<yyyy-MM-dd>/`, data files to `Data/<callsign>/<yyyy-MM-dd>/`
  (yyyyMMddHHmmss_ stamps), DRYAD sheets merged both ways (`DRYAD/sheets.txt`), config backup
  `Configs/<callsign>.ucconfig`; on demand / weekly / daily / every minute; Sync now. Home network:
  on that SSID everything but logs syncs at least hourly.
- Config backups: Load defaults (the app's own, or the server's network defaults
  `Configs/_defaults.ucconfig`), Save my config / Read my config. Mission mode: files under
  `Missions/<name>/`, Clear mission data offers a final sync first; Video report records into
  Mission videos (uploaded later, never radioed).

**Phone setup QR code**
- Text `YCCSETUP1|` + compact JSON: name, url, user, pass, tunnel, tkey, pub, chA, omg (OpenMANET
  group: turns OpenMANET on), omh (OpenMANET node), home (home WiFi SSID: turns home sync on),
  defaults (1 = load network defaults). Empty fields left out.
- Scanning (wizard, or Settings > Scan QR) shows what it sets, tests the LAN login (offer "Set up
  anyway" on failure), saves the LAN storage, applies the network defaults and DRYAD sheets, then the
  tunnel server/key (left switched off), Public key, channel A, OpenMANET and home WiFi.
- Settings > "Phone setup QR code (for new phones)" makes the same code from this phone (asks
  whether to include channel A) and warns that it holds the LAN password.

**The LAN storage server** (a `server` folder beside the app)
- One Python 3 file server, no add-ons, in Docker (`python:3.12-alpine`, port 47490, `/data`
  volume, `YCC_USER` / `YCC_PASSWORD`; Project NOMAD custom app on host port 8647). GET, HEAD, PUT
  (streamed, `.part` then rename), MKCOL, OPTIONS under `/YCC`; Basic auth; `Maps cache/` and
  `Updates/YCC.apk` readable without a login; hidden files never served.
- `/webadmin` (same login; `/` and `/admin` redirect): Manage, Files, Defaults (edit the UCCONFIG1
  network defaults, dropping per-phone keys), Phone setup (the QR code, drawn by a built-in QR maker,
  saved in a hidden file), Sync (one-way copy of new/changed files to other stores: folders, every N
  minutes between hours, KB/s limit, remembers what each has, never deletes there), Updates (publish
  an APK, version code read from its binary manifest), Login, Docs (Apache-2.0 and this prompt) and
  Erase (type ERASE). Plain HTML forms, confirm() on destructive buttons, posts must carry the page's
  own Origin.
- **Bridge** (`server/bridge/`, Python, no add-ons, a startup service on the host, not in Docker): hears
  the phones' broadcasts on UDP 47474 and passes them to devices whose Extra peers point at it on UDP
  47400 (a Waydroid or emulator commander tablet on the same computer), broadcasts what they send, and
  is the tunnel relay (protocol section 11) for remote people, each on their own port with a DRYAD-row
  key; the channel crypto (PBKDF2, AES-256-CTR, HMAC) in plain Python, checked against the test vector;
  dedupe by (senderId, seq). Settings and status pass through hidden files in the data folder, shown on
  the admin page's **Bridge** tab (on/off, broadcast address, internet address, people, a tunnel-only
  setup QR code each). Setup codes without a url keep the phone's LAN login.
- The commander tablet view can run on a desktop in the Android emulator or in Waydroid (Ubuntu,
  software graphics), linked by the bridge (Waydroid: Extra peers 192.168.240.1:47400; emulator:
  10.0.2.2:47400).

**Later additions (keep them)**
- Catch-up per channel (Channels page "Request catch-ups", default on except Public; listen-only
  channels ask and take answers, never answer). Coming back to the front after 30 s asks at once, back
  to the newest message received (30 min to a day; DIGEST flags bits 1-7 say how far).
- Voice catch-up (chat kind 8, protocol section 6): shared recording ids, announce first, then send
  VOICEREC-<id>.wav files; announced clips show as "fetching…" and fill in unread; one re-ask for gaps.
- Commander pop-up for 10 s when someone back after 2 min offline missed messages, with Send.
- Setup: Quick set QR, then (after Permissions) black screen and Record all voice (with Request
  catch-ups); Settings > Run the setup wizard again.
- Settings pages: main (callsign, Update from URL / Edit update URL, wizard, permissions, mode, links),
  Channel, Audio PTT and alerts, Home screen, Network and sync, Security, Mission and data. Update from
  URL keeps a tested "updateUrl" (shared setting); a newer APK from outside the LAN is uploaded to the
  LAN storage's Updates so everyone gets it.
- Audio: Test left/right tones, Swap left and right; received bursts wait for a clear channel (0 s to
  5 min, default 1 min) with an optional call-waiting beep.
- Maps: optional arrow/zoom/centre pad (off by default, toggled on the full map), Resync POIs, a
  per-channel map point filter, Fake GPS on/off. Radio silent tick on the Channels and Data screens.
  TV: Menu and TV mode buttons in the title bar; remote arrows pan in TV mode.
- Obscure location 0–10 km (default 2 km): a fixed random offset on every real position sent (LOCATION
  and ATAK), accuracy widened to the range; also the fake GPS radius. Share location with Fake GPS on asks
  keep fake / share real (obscured or exact).

**Release 2 additions (build these too)**
- **Internet relay** (`relay/server`, `ycc-relay.jar`, plain Java, built from the app's own tunnel code, run as a
  systemd service on a small cloud server; `install-relay.sh`, `ycc-relay.service`, `relay.conf.example`): forwards
  sealed frames between sites (MANET gateways) and remote phones by channel tag, never holding channel keys. Many
  users on one UDP port, each with its own key found by a key ID in each frame and its own replay window. User kinds:
  site, remote and *cloud group* (a "community" key that many phones share, one child session per phone, no site
  list sent to them). One gateway per MANET is elected (others stand by), links are declared down after 30 s
  (silent notification, red RELAY LINK DOWN on the channel line, chat line, optional speech) and site offline /
  back online is reported. Phone side: Settings > Tunnel comms > Internet relay (Direct / Internet relay / Both,
  repeats dropped by sender and sequence; on the MANET / off it / auto by WiFi address range), a globe icon per
  channel to share it, a sites status list; settings travel in the setup QR. **Relay admin** (a specialised
  menu): scan the relay's admin QR, list / add / rename / remove sites, remotes and cloud groups (the relay makes
  each key; the phone shows a one-scan setup QR), change the admin key; admin commands encrypted and signed with
  the admin key, never replayable, logged without keys. The LAN storage server's bridge can be the site gateway
  (Bridge tab relay mode Direct / Via cloud relay / Both).
- **Cloud group screen:** sections Group (name, key) and **Cloud Server** (relay address host:port, relay key),
  Save, Talk on it, Share link, Show QR code, Show receive-only code, **Scan QR** (opens the app's own scanner in
  "any text" mode and offers a scanned `YCCCLOUD1|` or `ycc://cloud/` code to join in one step; anything else says
  it is not a cloud group code), Paste a link, Remove group. On the map home channel row the short label for
  Cloud is a small cloud drawn on a canvas (no emoji), with the content description "Cloud group".
- **Chat source and filter:** Filter > Channel lists the channel on air (and those listened to), All channels, A,
  B, Public and Cloud group. Each message's top line ends with its source: " · A", " · B", " · PUBLIC" or
  " · CLOUD" followed by the drawn cloud as an inline ImageSpan. Channel tags for the filter and the sources are
  worked out in the background and cached; signed channels (the cloud group, and Public when its key is changed)
  take their tag from ChannelCrypto("L:" + base32(listen secret)), not from the key itself.
- **Status line:** "also listening to …" names Channel array teams (only while the Channel array menu is on, rows
  with Listen ticked and a key) and private contacts separately ("and 3 teams", "and 2 private contacts"), and
  leaves the clause out when there are none.
- **Protected notes and calendar entries** (Calendar and notes): a padlock drawn on a canvas on the screen. First
  tap: create a password (twice, at least 4 characters) with the warning "There is no password recovery. If you
  forget this password, your protected notes and calendar entries are lost forever." and that 3 wrong passwords in
  a row erase them. Crypto, all available on Android 4.1: PBKDF2-HMAC-SHA1 written by hand over the password's
  UTF-8 bytes (Android before 4.4 feeds only the low 8 bits of each char to its own PBKDF2WithHmacSHA1), random
  16-byte salt, 10000 iterations, 20-byte master; encKey = HMAC-SHA256(master, "YCCP1 enc"), macKey =
  HMAC-SHA256(master, "YCCP1 mac"); each entry = random 16-byte IV | AES-256-CBC/PKCS5 ciphertext | HMAC-SHA256(macKey,
  "YCCP1" | IV | ct) (encrypt-then-MAC, checked before decrypting); verifier = HMAC-SHA256(macKey, "YCCP1 verify").
  Store in its own file files/protected.dat as JSON {v, salt, iter, chk, fails, items {id: hex}}; never in
  SharedPreferences, setup QR, Save my config, LAN / NOMAD sync, backups (allowBackup false) or any send path; the
  lost-phone wipe deletes it. The key lives only in memory while unlocked and is wiped on lock. Every time the
  screen is opened, or left (Home, screen off, another app), it locks: protected entries are hidden and the
  "Protected (this device only)" tick is gone (normal entries can still be added); opening one of my notes from
  the screen keeps it unlocked, and a protected note left with Home is saved, then locked. While unlocked they show
  mixed in with a small padlock, and new notes / entries get the tick (protected notes hold no pictures; a
  protected entry is never a team entry). Wrong passwords are counted in the file ("fails"), so leaving or
  restarting does not reset them; the right password resets them; the third wrong one erases the file and says so.
  The unlock box shows "2 attempts left" / "Last attempt: a wrong password erases all protected entries". Menu:
  Change protected password (needs the current one, re-encrypts with a new salt; a wrong one counts) and Erase all
  protected entries (no password, with a confirm; also "Forgot it…" in the unlock box). On a new entry, ticking
  Protected unticks the reminder and relabels it "Add a Protected Meeting reminder"; its notification shows only
  "Protected Meeting reminder" and the time. Protected reminders are scheduled again when unlocked.
- **Route stops and editor:** the route's points between start and destination are kinds: via point (just shapes
  the route; a small blue dot with a white ring), waypoint (a purple flag with its name) and rest / meeting stop
  (an orange disc with a white cup; name, planned time, length in minutes), each with an optional note; all drawn
  on a canvas with outlined labels. Route… offers "+ Go via here (a small dot)" (no questions), "+ Planned rest /
  meeting stop here…", "+ Add a waypoint here…", "Edit this route (stops, notes, start, undo changes)…" (in place
  of Undo), Clear all changes, Share, Save, tiles along the route, Work out a new route, automatic reroute on / off.
  A new point is inserted where it adds the least straight-line distance. The editor (a dialog) has route notes,
  the start (set to the map's + or my position, show), each point in order (move up / down, change name, note or
  kind, move to the map's +, show on the map, delete), the destination (rename, move to the +, show) and closed
  roads (show, open again); Add at the + adds any kind; Done works the route out again offline, Cancel puts
  everything back, Show on the map closes it and centres there. Routes > a route also offers Edit. While following,
  waypoints and stops are announced about 500 m ahead (100 m walking) and on arrival with their note, and the bar
  shows the next one. Saved routes keep notes and a stops array {k kind, n name, o note, w time, m minutes}; shared
  routes add the optional keys t, k, wn, wo, wt, wm to the [route] line (PROTOCOL), list the notes and named stops
  in the readable lines above it, and older versions still read the plain route (stops become via points).
- **Typed map point position:** in Send a POI / Edit & resend the position line reads "at lat, lon" with the grid
  reference (MGRS) under it and "(tap to type a position)". The prompt accepts GPS latitude / longitude (decimal,
  comma or space between; degrees minutes, or degrees minutes seconds, with N S E W before or after) or a grid
  reference: full ("55H CU 12345 67890", spaces optional), square and figures ("CU 123 678") or just 6, 8 or 10
  figures, which take the zone and 100 km square of the map's +. 6 / 8 / 10 figures = 100 m / 10 m / 1 m, placed in
  the middle of that square; the 2000 km northing cycle is chosen from the band (or the +). Errors say what is
  wrong (minutes 0 to 59, latitude -90 to 90, same number of easting and northing figures, square not in the
  zone…). Afterwards the line reads "GPS: lat, lon" or "mil: 55H CU 123 678"; Use the + goes back. Write the
  inverse UTM in plain Java and test it: every Mgrs.of(lat, lon) must parse back to the same reference.
- **Map + line:** "+ lat, lon" on the first line and the whole grid reference on the second, its spaces made
  non-breaking so it never splits; Copy copies "lat, lon".
- **Blackout and rotation:** while the black cover is up the screen keeps its orientation
  (SCREEN_ORIENTATION_LOCKED on Android 4.3+, else the current fixed portrait / landscape / reverse worked out from
  the display rotation), restored at the double tap; if a screen is rebuilt for a configuration change while black,
  it goes black again when it comes back. One shared helper serves every screen with Black screen.
- **Reolink cameras** (Video feed menu, and the Intercom's Camera button behind the PIN; one shared list):
  offline wizard (ONVIF discovery plus a sweep for ports 9000 / 554 / 80 with a 900 ms timeout), sign-in kept only
  on this phone (never in setup QR, shared settings or logs), test picture, lens choice for dual-lens cameras,
  stream choice. Tiles are small snapshots every 1-2 s (ask for width and height, decode down, RGB_565, keep within
  what the screen can draw); full screen with Live video over RTSP (falls back to pictures), Listen (starts muted)
  and Light. Motion / person / vehicle / animal triggers bring cameras to the front (several share the screen,
  each held 60 s after its own movement), linked floodlights (on together, off a set time after the last trigger,
  lights left on by a crash turned off next start, the alarm from a light changing ignored), optional channel
  alerts (Motion: NAME (person), Camera offline / back online after 2 min, read aloud, one small picture; one per
  camera per hold time; never live video over the radio). Port-9000-only cameras use the camera's own LAN protocol
  (see known issues), pictures and triggers only. Video feed auto blackout (60 s, a timer icon toggles it).
- **Battery power** (a specialised menu, read-only): several batteries, each with its own reader: Bluetti over
  Bluetooth LE (newer units' encrypted link implemented by the app, credited in NOTICE), Tesla Powerwall 2 local
  gateway status pages (no sign-in), Anker SOLIX and EcoFlow (needs the user's EcoFlow user ID) over Bluetooth.
  Battery %, power in and out, time to full or empty; a background watch shares the status and sends alerts
  (low, critical, charging, mains lost, overload, out of contact) to the channel from a set level (10 % default);
  the commander view and Contacts show a small power-station icon with its %. Bluetooth classes are created only
  after a version check.
- **Tools page** (Settings > Tools): Create QR from text (full screen, save to Pictures/YCC or share), Scan QR code
  (any QR, shown as text with Copy and Open in browser for web addresses), Open in browser (http and https open
  at once, anything else after a warning).
- **Live layers:** aircraft (ADS-B: adsb.lol by default, airplanes.live refuses unapproved apps) and ships (AIS)
  set-ups start switched on and have a Test button (one fetch round the map centre: source, address, OK or the
  error, count, nearest); the feeds restart after a power mode change and run whenever the screen is on in every
  mode (the map says when the power mode pauses them). Android 4.1-4.4 cannot reach those feeds (newer ciphers
  only); say so and suggest Share from a newer phone.

**Wire protocol (must match exactly)**

Everything another app (a Windows client, or a rebuild from scratch) needs to talk to Your Community Communications
phones. The Android source is the reference: `net/Packet.java`, `crypto/ChannelCrypto.java`,
`RadioEngine.java`, `msg/MessageCenter.java`, `msg/PrivateKeys.java`, `net/FileTransfer.java`,
`geo/Poi.java`, `dryad/DryadSheet.java`.

All multi-byte numbers are **big-endian**. Doubles and floats are IEEE 754 (Java `ByteBuffer`
order). Text is UTF-8. "len(1) text" means one length byte followed by that many bytes.

---

### 1. How a channel name becomes the encryption keys (plain language)

There are no accounts and no key exchange. **The channel name is the password.** Every phone
that types the same channel name works out the same secret keys on its own, so they can all read
each other, and a phone with a different name (or none) sees only noise.

1. **Stretch the name into key material.** The name (spaces at the ends removed, as UTF-8 bytes)
   goes through PBKDF2 with HMAC-SHA256, the fixed salt `communitycomms/v1` and 20,000 rounds. The
   20,000 rounds make each guess slow, so someone trying to guess a channel name by brute force
   pays 20,000 hash operations per guess. Out come 64 bytes.
2. **Split it into two keys.** The first 32 bytes are the **encryption key** (AES-256). The last 32
   bytes are the **authentication key** (HMAC-SHA256).
3. **Make a public channel tag.** HMAC-SHA256(authentication key, the text `channel-tag`); the first
   4 bytes are the tag. It goes in the clear on every packet so a phone can instantly drop packets
   from other channels without trying to decrypt them. It does not reveal the name or the keys.
4. **Every packet:** the payload (callsign, voice, message…) is encrypted with AES-256 in counter
   mode, using a starting counter built from the sender's random id and the packet's sequence
   number, so no two packets ever reuse a counter. Then a 10-byte authentication code (truncated
   HMAC-SHA256 over the header and the encrypted payload) is added. A receiver recomputes it and
   silently drops anything that does not match, so packets cannot be forged or altered without the
   name.

What this means in practice:
- **The name is the whole secret.** A short or guessable name (a word, "teamA") can be brute
  forced offline from a captured packet. Use long random names: a DRYAD row (28 random symbols,
  about 98 bits) is excellent, and that is what "Row → A/B" does.
- **Public** uses a published name, by default `publicchannelkey` (editable in Settings and in the
  first-start wizard, so a group can run its own), so anyone with the app can read it.
- **Private messages** add a second layer for one person (section 6): each phone has its own
  RSA-2048 key pair, and the message is locked with the recipient's public key on top of the
  channel encryption.
- **Emergency DRYAD from a phrase** uses the same stretching (salt `communitycomms/dryad/v1`) to turn
  a phrase into a deterministic sheet, so everyone who types the phrase gets the same sheet.
- Not provided: forward secrecy (anyone who later learns the name can decrypt recordings of old
  traffic), hiding who is talking to whom (sender ids, timing and sizes are visible), replay
  protection beyond de-duplication. The design has not been independently reviewed.

### Exact derivation

```
okm        = PBKDF2-HMAC-SHA256(password = UTF8(trim(name)), salt = "communitycomms/v1",
                                iterations = 20000, length = 64)
encKey     = okm[0..32)        (AES-256)
macKey     = okm[32..64)       (HMAC-SHA256)
channelTag = first 4 bytes of HMAC-SHA256(macKey, "channel-tag")   as a big-endian int
```
(An empty name would use a single 0x00 byte as the HMAC key; the app never allows empty names.)
The Android code does PBKDF2 by hand because old Android's built-in PBKDF2 mangled non-ASCII names;
any standard PBKDF2-HMAC-SHA256 gives the same result.

### Test vectors

```
name "publicchannelkey" (the default Public channel)
  encKey     59c8612e1eb6c613ee8113af0d18f81803e8189f3f9804cbc33ca9eace12c962
  macKey     68122fc3607f09414b456a9e29fd645ed458408ec827c7712094aef4da783680
  channelTag f9929a84
  PRESENCE packet, sender id 0102030405060708, seq 1, callsign "ALPHA":
  55420103f9929a840102030405060708000000012d3d7d76c1577acddbfc72bd822f291f
```

---

### 2. Transport

- **UDP port 47474** (configurable; every phone on a channel must use the same port).
- **Broadcast mode (default):** send to the subnet broadcast address of the chosen network
  interface(s) (or 255.255.255.255). **Multicast mode:** send to **239.47.47.47:47474**, TTL 8.
  Receivers bind 0.0.0.0:47474 with SO_REUSEADDR/broadcast on, and join 239.47.47.47.
- **Extra peers:** optional unicast `host:port` destinations (e.g. a relay across subnets). The
  relay (`relay/UdpRelay.java`) forwards every datagram to every other client heard in the last
  minute; it never decrypts.
- One packet per UDP datagram; payloads are kept at or under ~1200 bytes so datagrams stay under
  a typical 1500-byte MTU.
- Own packets are recognised by the sender id and ignored.

### 3. Packet format

```
 offset size
  0      2   'U' 'B'                      magic
  2      1   version = 1
  3      1   type                         see table
  4      4   channelTag                   cleartext
  8      8   senderId                     random per app run (new each time the app starts a channel)
 16      4   seq                          per sender, +1 every packet (starts random)
 20      n   ciphertext                   AES-256-CTR(encKey, IV, payload)
 20+n   10   mac                          first 10 bytes of HMAC-SHA256(macKey, bytes 0 .. 20+n)
 IV (16 bytes) = senderId(8) || seq(4) || 00 00 00 00     (standard CTR: the 128-bit block counter
                                                           increments big-endian from this value)
```
Receivers drop: wrong magic/version, wrong channelTag, bad mac, own senderId.

**Every payload starts with the callsign:** `nameLen(1) name(UTF-8, at most 32 bytes)`. The bodies
below are what follows it.

| type | name | body after the callsign |
|---|---|---|
| 1 | VOICE | txId(4) + one IMA-ADPCM frame (section 4) |
| 2 | VOICE_END | txId(4). Sent 3 times when the talker releases PTT |
| 3 | PRESENCE | status(1: 0 available, 1 away, 2 stealth, 3 gone: a goodbye, sent twice when the phone exits or leaves the channel, so receivers drop the person at once; older phones ignore it and time them out) battery(1: 0-100 %, 255 unknown) checkin(1: time between presences when slower than normal: 0 = normal, 1-180 = tens of seconds, 181-210 = 31-60 minutes; older phones send none) flags(1, optional: bit0 burst voice, bit1 Mission mode, bit2 mains power anchor, bit3 an Echo Test station: never echo it, never answer it; bit4 in the conference call, bit5 muted there; bit6 a team cache server (the YCC server's cache service): not a person, listed apart, sends no position or battery) missionLeft(2, only with bit1: whole minutes the Mission mode has left; receivers stay out of deep sleep while a mission phone heard in the last 10 minutes has time left); then, only with bit6: urlLen(1) url (the server's LAN storage address, e.g. http://mypi.local:8647/YCC, "" when unknown) loginNeeded(1: bit0 = the phones' LAN storage needs the login; the login itself is never sent); every 5 s while on a channel and at once when the status changes. Old phones sent nothing here: treat a missing status as unknown |
| 4 | ACK | txId(4) targetSenderId(8) framesHeard(2) |
| 20 | UP | report for leaders on a signed Public channel, not signed: R(33, compressed P-256) iv(16) AES-256-CTR(JSON) HMAC-SHA256[16]. Secret = x of k·Q; enc key SHA-256("enc"||secret), mac key SHA-256("mac"||secret). JSON k kind, id, c code, n name, t text, at, b, la, lo. Code = ID "-" base32(SHA-256("member|ID|"||d)[5]). Team keys starting YCCT1- use SHA-512(name||"|communitycomms/v1") instead of PBKDF2. |
| 10 | CHAT | (text starting "[say] " is read aloud by receivers; "[task] " is a task; "[cal] " + JSON {id, t title, s start ms, d minutes, ad all day, n note, r remind, rm minutes before, v buzz, rev, del} is a team calendar entry (newest rev of an id from its first author wins; not shown in chat); "[up-ack:" confirms a report; a last line starting "[route] " is a shared route: ";"-separated m mode (0 car, 1 foot), n name, p start|points|destination as lat,lon, x closed roads lat,lon[,ms], and optional t route notes, k kind per point (0 via, 1 waypoint, 2 rest stop), wn / wo / wt / wm name, note, time, minutes per point ("|"-separated; text URL-encoded); unknown keys are ignored) | messages, reports, catch-up sync, private messages (section 6) |
| 11 | LOCATION | lat(8 double) lon(8 double) accuracyM(4 float) fixAgeMs(8) labelLen(1) label. Sent twice |
| 12 | MARK | map point (POI) body (section 7). Sent twice |
| 13 | DRYAD | transferId(4) chunkIndex(2) chunkCount(2) up to 1000 bytes of sheet text (section 8) |
| 14 | FILE | file transfer message (section 9) |
| 15 | CALL | callId(4), then optionally targetLen(1) + target callsign (UTF-8, at most 32 bytes): only that callsign rings (case-insensitive). Without a target, everyone rings. Sent 3 times 250 ms apart; receivers ring once per (sender, callId) |
| 16 | VOICE_TO | voice for one callsign only (intercom: talk to one room): txId(4) targetLen(1) target callsign (UTF-8, at most 32 bytes) then the ADPCM frame. Only the phone with that callsign (case-insensitive) plays it; it treats it exactly like VOICE. The transmission ends with a normal VOICE_END, so only the target acks. Phones without type 16 ignore it |
| 17 | VIDEO | live camera picture (small JPEG, 1–5 a second): streamId(4) frameNo(4) chunkIndex(1) chunkCount(1) then up to 1100 bytes of the JPEG. Shown only when every chunk of a frame arrived; no repair |
| 18 | ADSB | shared aircraft: count(1), then per aircraft 25 bytes: ICAO hex(3) lat(4, 1e-5 deg) lon(4) altitude(2, ft/25; -32768 on the ground, 32767 unknown) track(2, deg or -1) speed(2, kt or -1) flight(8, ASCII, space padded). At most 40 per packet. Shown for 10 min |
| 19 | AIS | shared ships: count(1), then per ship 29 bytes: MMSI(4) lat(4, 1e-5 deg) lon(4) speed(2, 0.1 kt or -1) course(2, 0.1 deg or -1) ITU ship type(1) name(12, ASCII, space padded). At most 35 per packet. Shown for 15 min |
| 21 | PVOICE | private call voice (2026-12-08): callId(4) then a whole inner packet made with Packet.seal under the call key (ChannelCrypto of "YCCT1-" + 64 hex digits of the 32-byte key from the INVITE, chat kind 11), inner type VOICE, body txId(4) + ADPCM frame. Only the two phones in that call can open it; the inner packet's sender is the talker. No VOICE_END and no ACK: the call screens show the talk. Phones without type 21 ignore it |

**LOCATION extensions:** after the label, newer phones append an **icon** byte (the map icon index
others see them as, 255 = a plain dot) and a **flags** byte (bit 0 = a fake GPS position: show
"NAME (Fake)"; bit 1 = relayed by a YCC phone, e.g. a TAK position sent on by a channel link). With
bit 1 set a **hops** byte follows (2 = the sender, the relaying phone, then this network). Bit 2 (2026-12-08)
says bit 3 is meaningful: bit 3 = the sender's phone uploads its own items to the team cache store; bit 2 set
with bit 3 clear = it does not, so team phones upload its position (thinned to 50 m / 10 min). Older phones
stop reading after the label, so all of these are optional.

**Stations run under another name** (Echo Test, channel link relays) use their own sender id,
`phoneSenderId XOR (nameHash * 0x9E3779B97F4A7C15) XOR 0x5943` (Java `String.hashCode` of the name).
A phone drops any packet whose sender id is that value for the packet's own name: its own stations
coming back to it. An Echo Test station sends PRESENCE (flag bit 3) every 10 s and a goodbye when it
stops; its chat posts carry the station's name as the creator.

Unknown types must be ignored (newer phones may add types).

**Stations:** a phone lists everyone it has heard (any packet) by senderId with their callsign.
Drop a station after 60 s of silence unless it has sent a position (keep those 24 h for the map).
A station whose app restarts gets a new senderId; replace the old entry with the same callsign.

### 4. Voice

- 8000 Hz, mono, 16-bit. **One VOICE packet per 40 ms frame (320 samples).** Full duplex: keep
  playing others while transmitting; mix all talkers (one jitter buffer per sender, start a talker
  after 3 frames, cap at 12, drop out-of-order/duplicate seq).
- `txId` is random per transmission (per PTT press).
- **IMA ADPCM frame** (163 bytes for 320 samples): predictor(2, signed) stepIndex(1) then 160 bytes,
  two samples per byte, **first sample in the low nibble**. Standard IMA step and index tables
  (89 steps, 7 … 32767; index deltas -1,-1,-1,-1,2,4,6,8). Each frame carries its own state, so a
  lost packet never corrupts the next.
- **Acknowledgements:** a receiver sends one ACK per (sender, txId) when VOICE_END arrives, or if
  that sender's voice stops for 1 s without an END. framesHeard = VOICE frames received. The
  talker waits 5 s after its END; if no ACK names it, it reports "transmission failed".
- VOX: same packets; the app keeps a 3 s pre-roll and 5 s hang.
- A PTT press too short to send any frame sends VOICE_END but expects no ACK (no "failed" report).
- Optional start tone (sender only, nothing on the wire changes): the first 4 frames of a PTT
  transmission are a beep (2 frames 880 Hz, 2 frames 1320 Hz) instead of the microphone.
- Recorders must drop duplicate (sender, seq) frames: the same packet can arrive by broadcast and
  through a relay or extra peer.

### 5. Channels in the app

- Slots **A** and **B**: user names (often a DRYAD row). **Public**: the public key, default
  `publicchannelkey`.
- Extra slots **C**–**H**: more user-named channels, mainly for listening.
- **Dual watch** listens to every channel ticked Listen (A–H, Public; none ticked = the other of
  A/B) with one receive-only decoder each, fed by the main socket (packets are routed by channel tag).
  It sends ACKs for voice it heard (sealed with that channel's keys, through the main socket), so
  their talkers see "Heard by", and otherwise only what the user sends there on purpose: a team
  message (CHAT text), a call (CALL) or a **broadcast** (the same VOICE frames and VOICE_END as the
  channel on air, under that channel's keys, own sender id and sequence). Never presence or sync.
- **Channel QR:** `UBC1|<A|B|P>|<channel name>`.
- **Phone setup QR:** `YCCSETUP1|` + compact JSON with any of `name`, `url` (LAN storage base, e.g.
  `http://server:8647/YCC`), `user`, `pass`, `tunnel` (host:port), `tkey`, `pub` (Public key),
  `chA` (channel A name), `omg` (OpenMANET group; turns OpenMANET on), `omh` (OpenMANET node),
  `home` (home WiFi SSID; turns home sync on) and `defaults` (1 = load the LAN storage's network
  defaults `Configs/_defaults.ucconfig` first). Empty fields are left out. Made by the server's admin
  page or by a phone; never sent over the radio.
- **LAN storage layout** (HTTP/WebDAV under the base URL): `Maps cache/<source>/z/x/y.jpg` (no login),
  `Updates/YCC.apk` (no login) and `Updates/version.txt` ("versionCode" line, then the APK name),
  `Logs/`, `Data/` and `Missions/<name>/`, `DRYAD/sheets.txt`, `Configs/<callsign>.ucconfig` and
  `Configs/_defaults.ucconfig` (settings bundle format, section 9).
- **OpenMANET\* (experimental, separate):** unencrypted Opus 48 kHz mono, 20 ms, 32 kbit/s in RTP
  (payload type 111) on a talk group's multicast address:port; half duplex. Not part of this protocol.

### 6. CHAT bodies (type 10)

`kind(1)` then:

```
 1 TEXT     id(8) ageMs(8) creatorLen(1) creator textLen(2) text(UTF-8, at most 1000 bytes)
 2 REPORT   id(8) ageMs(8) creatorLen(1) creator dataLen(2) zlib-deflate(report text)
            TEXT, REPORT and ACK may end with one more byte (2026-12-08): bit 0 = the creator's phone uploads
            its own items to the team cache store (0 = team phones upload it for it). Left out when unknown.
 3 DIGEST   flags(1, bit0 = "answer with what I lack"; bits 1-7 = answer from this far back in
            12-minute steps, 0 = your own window) count(1), then per entry:
            type(1) id(8) version(4) ageSec(4) creatorLen(1) creator labelLen(1) label(<=40 bytes)
 4 REQUEST  count(1), then per entry: type(1) id(8)
 5 ACK      same layout as TEXT: an automatic "message received" reply; never itself acknowledged
 6 PRIVATE  id(8) ageMs(8) creatorLen(1) creator toFingerprint(8) sealedLen(2) sealed
 7 KEY      pubLen(2) RSA public key (X.509 / SubjectPublicKeyInfo DER)
 8 VOICE    flags(1, bit0 ask, bits 1-7 window in 12-minute steps) count(1), then per recording:
            id(8) ageSec(4) seconds(2) creatorLen(1) creator   (voice catch-up, see below)
 9 TRACK    sub(1) toLen(1) to(UTF-8 callsigns joined by ',', <=200 bytes), then by sub:
            1 POINTS  trackId(8, track start ms) flags(1, bit0 paused, bit1 stopped) mode(1, 0 low 1 walk
                      2 run 3 ride 4 drive) laps(2) movingSec(4) distanceM(4) steps(4, -1 none) count(2),
                      then count x { lat(4, deg x 1e6) lon(4) ageSec(4) newSegment(1) }  (<=60 per body)
            2 REQUEST "show me your path" (the receiver is asked before anything is sent)
            3 REPLY   code(1): 1 declined, 2 not tracking and did not start
10 RECEIPT  count(1), then per item: id(8) proof(8)   (a private text or voice message arrived; 2026-12-08)
11 PCALL    sub(1) callId(4), then by sub:   (private call; 2026-12-08)
            1 INVITE   toFingerprint(8) sealedLen(2) sealed(call key, 32 bytes; as PRIVATE)
            2 ANSWER, 3 DECLINE, 4 BUSY, 5 END, 6 PING   mac(8) = first 8 bytes of HMAC(call key, "YCCPC" sub callId)
30 PROBE    ver(1)=1 probeSeq(4) sentAt(8, walker's clock ms) lat(8, double, NaN = no fix) lon(8)
            accuracy(4, float) interval(1, s) flags(1, bit0 = send me the node list, bit1 = fake GPS position)
            targetLen(1) target callsign  nodeLen(1) walker's mesh node name   (Mapping walk, sent once)
31 PROBEACK ver(1)=1 probeSeq(4) sentAt(8, copied back) walkerLen(1) walker callsign
            hops(1, signed: 1 direct, 2, 3.., -1 unknown, -2 through a relay / the internet)
            lossPermille(2, 0xffff unknown) jitterMs(2, 0xffff unknown) window(1, probes measured)
            signalDbm(1, signed, 127 unknown) throughputKbps(4, -1 unknown) fixedLat(8) fixedLon(8)
            fixedNodeLen(1) fixed node name  listLen(2) node names joined by ',' (<=300 bytes)
32 NODEOFFER  ver(1)=1 offerId(4) targetLen(1) target callsign ("" = everyone)   (node login share)
33 NODEACCEPT ver(1)=1 offerId(4) adminLen(1) admin callsign keyLen(2) receiver P-256 public key (X.509)
34 NODELOGIN  ver(1)=1 offerId(4) targetLen(1) target callsign keyLen(2) admin's fresh P-256 public key
              sealedLen(2) sealed { "u": user, "p": password, "n": [{name, ip}] }
35 NODEFORGET ver(1)=1 randomId(4) 0(1)   (forget a login this sender shared)
```
- **Mapping walk (kinds 30, 31):** private channels unless the user allows public ones. Only the phone
  named as target (its callsign, or its Echo Test name) answers, at most about once a second per
  walker; loss is over the walker's last 20 probe numbers, jitter is RFC 3550 style against the
  walker's send times. Hops come from the fixed station's own OpenMANET node (openmanetd
  MeshTopologyService/GetMeshTopology `hopsFromSelf` and MeshNeighborService/ListMeshNeighbors, read
  only): the walker's node is the fixed node or a direct neighbour = 1, otherwise its hop count. Phones
  without these kinds ignore them. Receivers never pass kinds 30 and 31 to the chat.
- **Node login share (kinds 32-35):** Mesh controller > More, private channels only, each body sent 3 times
  (deduplicated by kind, sender and id). Never sealed with the channel key: the receiver makes a fresh P-256
  key pair when it accepts; secret = ECDH(admin fresh key, receiver key); master = HMAC-SHA256("YCCN1 " + offerId,
  secret); encKey / macKey = HMAC-SHA256(master, "YCCN1 enc" / "YCCN1 mac"); sealed = IV(16) | AES-256-CBC |
  HMAC-SHA256(macKey, "YCCP1" | IV | ct) (the protected-notes format). Key check number = first 4 bytes of
  SHA-256(receiver key) mod 1,000,000. FORGET is acted on only by phones holding a login from that sender.
  QR form: "YCCNODE1:" + base64url( fromLen(1) from salt(16) sealed ), keys from PBKDF2-HMAC-SHA1(PIN of 6+
  characters, salt, 20,000) as for protected notes. Receivers never pass kinds 32-35 to the chat.
- **Delivery receipts (kind 10):** proof = first 8 bytes of SHA-256("YCCR1" || id(8) || secret); secret = the
  text's UTF-8 bytes (at most 700) for a private text, or the random 16-byte token inside a sealed voice message.
  Only the recipient can work it out, so a receipt cannot be faked by others on the channel. Sent twice, at
  most once per 20 s per item; the sender marks the item Delivered. Until then a private item is sent again
  (texts every 60 s, voice messages every 5 min) while the recipient is heard, for up to 24 h.
- **Private voice messages:** a FILE (section 9) named `PVM-<id 16 hex>-<recipient fingerprint 16 hex>.ycp`,
  mime application/x-ycc-private; only the phone with that fingerprint fetches it. Content = PrivateKeys seal
  of: "YPV1" id(8) token(16) creatorLen(1) creator count(2), then count x { len(2) ADPCM frame }.
- **Private call (kind 11):** INVITE is sent twice, then every 3 s while it rings (the receiver rings for the
  first copy and treats later copies as "still calling": no copy for 10 s stops the ring); the others are
  sent 3 times over 1.5 s. An ANSWER that was lost is sent again when an INVITE copy arrives during the call.
  Not answered in 30 s: the caller sends END. During the call each side sends one PING every 10 s (never treated as a repeat); a side ends after 35 s of lost contact: nothing at all from the other (no PING, voice or presence). Silence on the call does not end it. A PING for a call that has already ended there is answered with END, so a lost END cannot leave the other phone in the call.
  Repeats (same sender, call id and sub) are ignored.
- **Path tracking (kind 9):** sent only on a private channel (never Public). A phone that is not named in
  `to` (its callsign or "team callsign") drops the body. POINTS go when sharing starts (everything recorded,
  at most the last 2000 points), then live every 15 s at most (one point of overlap so the line joins), and
  at once on pause and stop; small live bodies are sent twice. REQUEST and REPLY are sent twice and
  repeats from the same sender within 20 s are ignored. Receivers keep paths in memory only, sorted by
  time (ages, as below), skip points already held, and start afresh when `trackId` changes. Phones
  without kind 9 ignore it.
- **Voice catch-up (kind 8):** every recording of one transmission has the same id on every phone:
  `id = talkerSenderId * 0x9E3779B97F4A7C15 + txId` (64-bit, wrapping). A phone coming back to the front
  sends VOICE with ask set, listing the recordings it holds from the window. A phone with Record all
  voice that holds others waits a random 0.3-2.8 s, leaves out any another phone announced in the last
  60 s, announces its own (VOICE without ask), then sends each as a FILE named
  `VOICEREC-<id as 16 hex digits>.wav` (one at a time). Receivers show announced recordings as
  "fetching" and fill them in under the same id when the file arrives (unread); still missing after
  30 s + 4 s per recording, they ask once more. At most 40 recordings or 10 MB per answer. Phones
  without kind 8 ignore it.
- **Ages, not clock times:** ageMs = now − creation time on the sender. Receivers set
  time = their now − age, so wrong phone clocks still agree.
- TEXT and REPORT are sent **twice**; receivers de-duplicate by id. Messages are at most
  1150 bytes of body.
- **Report text** (`UBR1`): lines `UBR1`, code, title, then one `label<TAB>value` per field;
  backslash, tab and newline escaped as `\\`, `\t`, `\n`. Labels travel with the report, so any
  template (including custom ones) displays without the receiver knowing it.
- **Catch-up sync:** every 5 min, on join, and when the app comes back to the front after more than 30 s
  away (back to the newest message it has from anyone, up to a day; bits 1-7 say how far), a phone sends a
  DIGEST (with bit0 set) of what it
  holds from the last 30 min: types 1 text, 2 report, 3 POI, 4 file. Anyone holding something the
  digest lacks answers with its own digest (no bit0) after a random 0.3–2.8 s; a phone that lacks
  a text/report/POI sends a REQUEST after a random 0.2–1.7 s and any holder resends it (suppress if
  someone else already resent it). Files are never resent this way; a missed file is shown as
  "missed". A POI with a higher version replaces an older one. File digest id =
  `senderId * 1000003 + transferId` (64-bit wrap-around).
- **Private messages:** each phone announces KEY on join and every 60 s. Fingerprint = first 8 bytes
  of SHA-256(public key DER), as a big-endian long. `sealed` =
  ```
  rsaLen(2) RSA-2048-OAEP(SHA-1, MGF1-SHA-1)(secret 32 bytes) iv(16)
            AES-256-CTR(SHA-256("enc"||secret), iv, text)  HMAC-SHA256(SHA-256("mac"||secret), iv||ciphertext)[first 16]
  ```
  Only the phone whose fingerprint matches opens it. Never in digests, never resent, never acked.

### 7. Map points (type 12)

```
 op(1)  1 = upsert, 2 = sync request (no further fields: everyone replies with all their points)
 upsert: id(8) version(4) lat(8 double) lon(8 double) msLeft(8, -1 = never expires) icon(1)
         creatorLen(1) creator  editorLen(1) editor  noteLen(2) note(UTF-8, <=600 bytes)
```
- Highest version wins. **Remove** = send a higher version that has already expired (msLeft 0).
- Note tags (hidden from people): `[photo:<hex file key>]` links a picture sent on the channel;
  `[quiet]` = update maps without speaking an announcement.
- Icons: 0 person blue, 1 person red, 2 person yellow, 3 car, 4 truck, 5 bus, 6 ambulance,
  7 helicopter, 8 plane, 9 drone, 10 red square, 11 blue square, 12 photo, 13 toilets,
  14 meeting point (flag), 15 parked car (P), 16 fire front, 17 spot fire, 18 fire truck,
  19 tanker truck, 20 water point, 21 hostile (red diamond), 22 friendly (blue rectangle),
  23 unknown, 24 observation post, 25 danger/hazard, 26 first aid/casualty, 27 landing zone,
  28 checkpoint, 29 food/camp, 30 road closed. Treat unknown numbers as 0.

### 8. DRYAD sheets (type 13)

The sheet text is split into chunks of up to 1000 bytes; every chunk is sent, then the whole set
twice more (3 rounds, 15 ms apart). Receivers reassemble by (senderId, transferId) and offer to
import. The joined text is one or more sheets in this form:

```
COMMUNITY-COMMS-DRYAD v1
NAME: Team DRYAD #1
VALID-FROM: 2026-10-21 00:00Z          (optional, UTC)
VALID-TO: 2026-10-22 00:00Z            (optional, UTC)
COLOUR: Orange                         (optional)
USED: yes                              (optional)
SPECIAL: .@  = SPACE NEWLINE           (Modern DRYAD: the sheet's space and end-of-line symbols)
   0    1   2   3   4  5   6  7   8   9
A: VZ.Q TEG DFW XLK UN CBJ YP @HM OSR IA
... rows B to Z ...
```
Each row is a random permutation of 28 symbols (A–Z plus the two specials) in columns of
4,3,3,3,2,3,2,3,3,2 (classic 26-letter sheets: 4,3,3,2,2,3,2,3,2,2). Generation: Fisher–Yates
with a secure random source. Emergency "from a phrase": PBKDF2-HMAC-SHA256(phrase,
"communitycomms/dryad/v1", 20000, 32) as key; random bytes = SHA-256(key || counter(8, big-endian))
blocks; below(n) uses rejection sampling (take a byte b, accept if b < 256 − 256 mod n, return b mod n);
alphabet order "ABCDEFGHIJKLMNOPQRSTUVWXYZ" + space + eol; rows A to Z in order from one shared
random stream, each a Fisher–Yates shuffle from the last position down (j = below(i + 1)).
**QR form:** `UBD1|name|fromMin36|toMin36|colour|used(0/1)|<26×28 symbols row by row>|<space><eol>`
(times = minutes since 1970 in base 36, empty = open-ended).
**Row as a channel name:** the row's 28 symbols as a string.
**Pigpen keyed by a row:** slot i of the 28 pigpen figures holds the row's i-th symbol (sheet
specials mapped to '.' space and '@' new line). Slots: 0–8 grid no dot, 9–17 grid with dot,
18–21 X arms no dot (top, right, bottom, left), 22–25 X arms with dot, 26 plain X, 27 X with four dots.

### 9. Files (type 14)

```
 OFFER  1 id(4) size(8) chunkSize(2) count(4) sha256(32) mimeLen(1) mime nameLen(1) name
 CHUNK  2 id(4) index(4) data (chunkSize = 1150 bytes, last one shorter)
 NACK   3 id(4) rangeCount(1) { start(4) length(2) } …     (at most 100 ranges)
 DONE   4 id(4)
```
Sender: OFFER, then every chunk once at about 140 chunks/s, then DONE (OFFER repeated with DONE
for late joiners). Receivers write chunks to disk; after 1.2 s of quiet they NACK the missing
ranges and the sender re-sends exactly those (one re-send serves every receiver). Give up after
120 s without progress. The finished file must match the SHA-256. Max 50 MB.
**Map tile packs** are ordinary files named `SET.uctiles.zip`: entries `z/x/y.jpg|png` plus
`uctiles.txt` (`set=`, `lat=`, `lon=`, `radiusKm=`, `zMin=`, `zMax=`); receivers unpack into their
offline tile folder for that set.

### Settings bundle (shared setup)

A phone can hand its whole setup to the channel as an ordinary file named `settings.ucconfig`
(mime `application/x-ucconfig`), UTF-8 JSON:
```
{"format":"UCCONFIG1", "from":"<callsign>",
 "prefs":{"settings":{key:{"t":"s|i|l|b|f","v":value}}, "map":{…}, "quickProfiles":{…}, "dryad":{…}},
 "sheets":"<every DRYAD sheet in the text form of section 8, one after another>"}
```
Never included (and never overwritten on the receiver): callsign, PIN hash/salt/fail count,
lost-device wipe, private-message keys, PTT key, Bluetooth button, network interface, radio
silent, audio levels, online-tile window, setup-done flag, lock state. The receiver is asked
"Clear all settings and accept the new ones?"; accepting clears its shared settings, applies the
bundle and replaces all its DRYAD sheets. Sending it on Public gives the channel names to everyone
on Public (the sender is warned). A new phone's first-start wizard can join Public and wait for one.

### 10. Compatibility rules

- Keep the version byte at 1 and these layouts as they are; add new things as **new packet types or
  new CHAT kinds**, and ignore anything unknown.
- Truncate callsigns to 32 bytes, creators to 32, labels to 40, notes to 600, texts to 1000.
- Use ages, not absolute times, on the wire.
- On a channel you only watch (dual watch) send nothing but voice ACKs and what the user sends there on
  purpose (team message, call, broadcast), and send nothing at all in
  radio-silent mode.
- Extra bytes may be appended to an existing layout (PRESENCE, CALL) when old phones simply ignore
  them; anything else needs a new type or CHAT kind.

### 11. Tunnel comms (a phone reaching the group over the internet)

Optional. A **relay** (the LAN storage server's bridge, or a phone, best the commander tablet) stays on the group's network; the router
forwards one port per remote person (9991, 9992, …, UDP and TCP) to it. Each **remote** phone has
the relay's internet address, its port and a key made from one DRYAD row. The remote sends every
radio packet it would broadcast to the relay instead, and the relay sends back whatever is heard
locally on the remote's channels. Radio packets are carried unchanged, so they stay end-to-end
encrypted with the channel keys; the relay never needs channel names.

- **Key:** `ChannelCrypto("tunnel:" + DRYAD row)` (the same PBKDF2 derivation as a channel name).
- **Frame:** `'U' 'T'` type(1) flags(1) session(8) seq(4) [key ID(4)] | AES-256-CTR body (IV =
  session(8) seq(4) `'T'` 0 0 0) | HMAC-SHA256 over everything before it, truncated to 10 bytes.
  flags 0 = no key ID (the direct tunnel). flags 1 = a 4-byte key ID follows the header, in the
  clear but covered by the HMAC: the key's tag (`ChannelCrypto("tunnel:" + key).channelTag`, as a
  channel tag). Internet relay clients send it so the relay finds the user's key at once.
  - type 1 **DATA**: body = one radio packet exactly as sent on the network.
  - type 2 **HELLO** (remote to relay, every 5 s): time ms(8) nonce(8) count(1) then count channel
    tags (4 each): every channel the remote talks or listens on.
  - type 3 **HELLO_ACK** (relay to remote): the nonce(8) from the HELLO.
- **Replay protection:** each end has a random session id per start and counts seq up from 0; the
  receiver accepts each seq of the current session once (64-frame window). The relay accepts a new
  remote session only from a HELLO whose time is later than any HELLO before; the remote accepts a
  new relay session only in a HELLO_ACK that echoes its own nonce.
- **Transport:** UDP first. If the remote hears nothing for 12 s it connects TCP to the same port
  and sends the same frames, each after a 2-byte big-endian length; while on TCP it still tries a
  UDP HELLO every 30 s and goes back to UDP as soon as a HELLO_ACK arrives over UDP. Replies go
  back the way the last valid frame came (the remote's NAT address may change). On TCP the sender
  keeps at most about 80 frames queued (1.5 s of voice), dropping the oldest, so voice cannot lag
  further and further behind.
- **Relay forwarding:** a DATA frame from a remote is broadcast on the local network (and handed to
  the relay phone itself) and sent to every other remote listening to its channel tag. Packets heard
  locally, and the relay phone's own, go to every remote whose last HELLO listed their channel tag
  (and that was heard in the last 30 s). The relay remembers (senderId, seq) of what it forwarded so
  a packet that comes back (broadcast loop-back, UDP and TCP copies) is not forwarded or played twice.
### 11.1 Internet relay (VPS) and MANET gateways

An optional always-on **internet relay** (`ycc-relay.jar`, built from the app's own Tunnel.java by
relay/server/build-relay.ps1) is a relay with no local network: one key per **site** (a MANET,
reached through its gateway phone) or per single **remote** phone, all on one port (UDP and TCP),
forwarding by channel tag between everyone connected. Frames and rules are the ones above, plus:

- **Many users on one port:** each frame's key ID picks the user (frames without one, from older
  phones, are tried against each user's key). Each user has its own session and replay window.
  Frames whose key ID is unknown, or that fail the HMAC, are dropped silently. Keys the relay makes
  are 28 random letters A-Z; older DRYAD-row keys still work.

- type 4 **SITES** (internet relay to every phone heard in the last 30 s, every 10 s and on any
  change): count(1), then per entry kind(1: 1 site, 2 remote) state(1: 0 never seen, 1 up, 2 down)
  seconds since last heard(4) nameLen(1) name (UTF-8).
- type 5 **BEACON** (gateway to its own mesh, as a local broadcast on the radio port, every 5 s):
  time ms(8) candidate-since ms(8) nonce(8) linkUp(1) nameLen(1) callsign. Sealed with the site's
  tunnel key, so only phones holding the same row read it. A gateway that hears a beacon from an
  earlier candidate (ties: lower nonce) stands by and sends nothing to the relay; it takes over after
  20 s without beacons. A new gateway listens 7 s before connecting. Beacons more than 15 minutes
  from the receiver's clock, or repeated within a session, are ignored.
- **Heartbeat:** the existing HELLO / HELLO_ACK (every 5 s). 30 s with nothing heard = link down;
  the first frame back = up again, with the outage length. Shorter gaps are logged by the relay only.
- **Gateway bridging:** packets heard on the mesh on a channel marked "share to internet" (and the
  gateway's own) go up as DATA; DATA from the relay goes onto the mesh and to the gateway itself.
  (senderId, seq) is remembered both ways so nothing loops or is put on the mesh twice.
- **Relay mode Both:** a remote phone runs the direct tunnel and the internet relay client at once;
  a packet handed to the phone by one tunnel is dropped if the other already delivered it
  (senderId, seq).
- type 6 **BYE** (internet relay to a user its admin just removed): body = reason (UTF-8). The phone
  stops sending, shows that it was removed, and needs a new setup code; the relay then drops the
  user's session and TCP link.
- Unknown frame types are ignored by older ends, so the direct relay and the LAN bridge are
  unaffected.
- **Cloud group users** (kind `community`): one relay key that many phones share. Frames carry the key
  ID as usual; once a frame passes that key's HMAC, the relay gives each tunnel session (header bytes
  4-11) its own replay window and channel list (up to 500 phones; a session not heard for 2 minutes is
  dropped), so phones never fight over one session. SITES is not sent to them, and they are left out
  of the site list. A phone connects to its cloud group's relay as an ordinary internet relay client
  whose HELLO lists only the cloud channel's tag, alongside (not instead of) its own tunnel and relay.

### 11.1.1 Cloud group link and QR code

QR text `YCCCLOUD1|` + JSON; link `ycc://cloud/` + base64url (no padding) of the same JSON:
`{"v":1,"n":group name,"k":group key (the channel name),"r":"host:port","rk":relay key}` ("r" and "rk"
may be absent: then the group works only on the local network). The cloud channel is keyed from "k"
exactly like any channel (section 1), never rotated, and treated as public: no TYPE_LOCATION (11) or
TYPE_MARK (12) is sent on it, or on Public, unless "Share my location with public and cloud groups" is on.
 cloud channel is a signed channel exactly like a changed Public key (section on Public listen keys): the full group key signs every packet, and a **receive-only** link or QR code has "ro":1 and a listen key (YCCL1-...) as "k" instead of the group key. A phone holding the listen key derives the same channel and checks signatures but cannot sign, so it sends nothing on that channel. Links without "ro" work as before. Cloud groups from 0.1.458089 were unsigned, so phones on that version cannot talk with newer ones on the same group.

### 11.2 Internet relay admin

The relay's users are managed from the admin's phone with the relay's **admin key** (40 random
letters A-Z, made by the relay on first start and kept in a file only the relay's user can read).
Admin QR code text: `YCCADMIN1|host:port|KEY`. Admin packets use the relay's own port, UDP first
(the same packet up to 3 times, 2 s apart), then one try over TCP (2-byte length before each).

- **Packet:** `'U' 'A'` 1 dir(1: 0 request, 1 answer) time ms(8) nonce(16) | AES-256-CTR body
  (IV = the nonce) | HMAC-SHA256 over everything before it, truncated to 16 bytes.
  Keys: SHA-512(`"ycc-admin/v1|"` + admin key) → AES key (bytes 0-31) and HMAC key (32-63).
- **Request body:** UTF-8 lines, the command then its arguments. **Answer body:** the request's
  nonce(16), then UTF-8 lines: `ok` or `err` (with a reason) or `clock` (with the relay's time),
  then the result.
- **Commands:** `ping`; `list` (one line per user: key ID in hex, kind, name, online 0/1, seconds
  since last seen or -1, old port); `add` kind name (kind `site`, `remote` or `community`; answer: key ID, the new key); `key` keyID
  (answer: that user's key, for its setup code); `remove` keyID (cut off at once with a BYE);
  `rename` keyID name; `rotate` (answer: a new admin key; the old one keeps working until the new
  one is first used, which then replaces it).
- **Replay protection:** a request is run only if its time is within 5 minutes of the relay's clock
  and not before the relay started (otherwise the answer is `clock`, and the phone retries once with
  the relay's time), and each nonce only once: a repeat gets the first answer again and is not run
  again. An answer counts only if it carries the request's nonce and passes the HMAC.
- Packets that fail the HMAC get no answer, so a wrong admin key looks like no relay at all.
- **Setup code for a user** (a phone setup QR code, `YCCSETUP1|` JSON): `"vps"` relay address,
  `"vkey"` the user's key, `"rmode":"vps"`, `"mrole"` `on` (a site's gateway, on the MANET) or `off`
  (a remote).


### Conference call (2026-11-30)

Conference voice is ordinary VOICE_TO with the target callsign `#CONF` (no callsign can be it, so older apps drop it). Phones in the call play it and never record, resend or catch it up. The call is announced with plain chat text: `Conference call started by NAME [conf:ID]`, `NAME joined the conference call [conf:ID]` and `Conference call ended [conf:ID]` (ID = 12 hex digits); the starter's end note ends it for everyone.
Presence flags byte: bit 4 = in a conference call, bit 5 = muted in it. A join request is a private chat message containing `[conf-invite]`.

### Team cache store and the team cache station (2026-12-08)

**Team cache store** (built into the YCC server, server/teamcache.py; same login as the file store). Under the
phones' storage address (`/YCC`) or the server root, where ch = the first 12 bytes of HMAC-SHA256(macKey,
"team-cache-file") as 24 hex digits:
- `POST teamcache/<ch>`, headers `X-YCC-Sender` (the phone: hex of the channel MAC of "team-cache-phone|" + a random
  id the phone keeps) and `X-YCC-Keep-Days`. Body `YTC1` then records type(1) keyLen(1) key ver(4) time(8) len(4) data.
  The server keeps one item per key, replaced only by a higher ver.
- `GET teamcache/<ch>?after=<seq>` (or `since=<ms>` the first time) `&exclude=<sender>&types=1,3,5,11[&limit=]` ->
  `YTC1` lastSeq(8) count(4) more(1) then items type(1) ver(4) time(8) len(4) data; gzip when asked. lastSeq below
  `after` means the store was emptied (start again with since).
- `PUT / GET / HEAD teamcache/<ch>/voice/<id as 16 hex>`: a clip, `YCCV1` + a packet sealed as in section 3 with type
  0x41, a random sender id and seq 0, payload id(8) + the WAV (8 kHz 16-bit mono, at most 1 MB).
Item data = a packet sealed as in section 3 with type 0x40, a random sender id and seq 0. Payload: rtype(1) time(8, ms)
then `1` message: kind(1, 1 text 2 report) id(8) creatorLen(1) creator dataLen(2) data (report deflated), key `m`+id;
`3` map point: the MARK upsert body of section 7 (msLeft counted from time; a deleted point = msLeft 0), key `p`+id,
ver = point version; `5` voice clip: id(8) seconds(2) creatorLen(1) creator size(4), key `v`+id; `11` position:
nameLen(1) name lat(8) lon(8) accuracy(4) w3wLen(1) w3w icon(1) (time = fix time), key `l` + the first 8 bytes of
the channel MAC of "team-cache-name|" + the lower-case name, ver = fix time in seconds.
Phones upload only their own items, each once (kept and retried while the server is unreachable); they catch up
only on joining a channel, coming back to the app, the server coming back after a failure, or Sync now. Each phone
chooses the types it uploads and takes in: messages (with reports and map points), locations, CoT (points whose note
has a `[tak:` tag, positions whose name ends "(TAK)") and voice (off by default). The server prunes each channel by
the longest cache time its phones send (1-30 days). The team cache station keeps per-channel cache time and types
(msgs, locs, cot, voice; voice = keep or remove the phones' clips for that channel in the store).
(The first versions, 0.1.490862 / 490883, kept a shared file `TeamCache/<ch>.yccc` instead; no longer used.)
**Team cache station** (optional server service, server/cache/ycc_cache.py): a member that sends nothing but
catch-up traffic and the admin's messages. It answers DIGEST asks with what the asker lacks (window = at least
back to when that callsign was last heard before its return), sends a DIGEST without ask when a callsign is heard
after 3+ minutes of silence, resends on REQUEST (TEXT/REPORT twice, original id and age), answers POI sync
requests, and sends its own DIGEST ask on start and every 10 minutes. Positions of people not on air may be
resent as relayed LOCATION packets (flags bit 1, hops 2) under a per-name sender id.

### Bugs found while building this, and what to watch out for

Each of these happened in the original build. Check for them in yours.

**Radio and networking**
- **Two radios at once.** Key derivation takes seconds on old phones. If Join is tapped again (or Leave)
  during that time, the first join must cancel itself; otherwise a hidden second radio stays on air,
  the phone hears its own sends as someone else's (e.g. "X sent 7 DRYAD sheets" on the sender) and lists
  itself as a station. Fix: a join generation counter; a join that is no longer current stops itself.
- **A restarted app looks like a new person.** Sender ids are random per run, so a restart left the old
  entry listed too ("two of TANGO"). Replace an entry with the same callsign when a new id appears.
- **Emulators cannot see each other's broadcasts** (the Android 14 emulator sits behind its own router).
  Link test devices with a small UDP relay on the PC and "extra peers"; real phones on one WiFi do not
  need it. The emulator's fake microphone also runs faster than real time, so its recordings come out
  too long; real phones are fine.
  How the original was linked: on the PC run
  `java relay/UdpRelay.java 47400 0.0.0.0 0 <phone IP>:47474,<phone IP>:47474` (listen port, bind
  address, % of packets to drop for testing bad links, then fixed peers that always get a copy, here the real phones on the WiFi). In each
  emulator set Extra peers to `10.0.2.2:47400` (10.0.2.2 is the PC as seen from an emulator). On a
  real phone, Extra peers = the PC's WiFi IP and port 47400. The relay only forwards the encrypted
  datagrams, so it never needs the channel name.
- **Radio silent must block everything**, including acks, presence, catch-up sync, file repairs, calls,
  VOX and online map tiles, not just the PTT button.

**Files and storage**
- **Received files silently lost on real phones.** The finished file was moved from app storage to
  shared storage with rename(), which fails across file systems (most real phones, Android 11+). Copy
  when rename fails. Symptom: a photo reached one phone but not another.
- **"name (2).zip"** style duplicate names break checks on the file extension; match on the name part.

**Old Android (4.1 to 6)**
- **Classes that do not exist on old Android crash the app** if they are created in a field initializer
  (e.g. Bluetooth LE GATT callbacks on 4.1). Create them only after a version check.
- **Android 4.x only offers TLS 1.0** by default; enable TLS 1.2 for online map tiles. OpenStreetMap,
  OpenTopoMap and Esri still refuse 4.x; Google tiles work. Say so on the map screen.
- **Old built-in PBKDF2 mangles non-ASCII channel names** (Android before 4.4); implement PBKDF2 yourself.
  AES-GCM needs API 19, so use AES-CTR + HMAC instead.
- **Vector icons** need PNGs generated for old Android, and dashed strokes are not supported (draw dots).

**Maps and location**
- **OpenStreetMap blocks some user agents** (one containing "offline" got an "Access blocked" tile that
  was then cached). Use a plain user agent and a separate tile cache per tile source.
- **No position shown:** Location switched off in the phone's settings, no GPS fix indoors, and no
  network location without internet are all common. Show the reason on the map instead of nothing.
- **Phones without a compass** (e.g. ZTE Blade A462) cannot show which way they face; point the arrow
  along the GPS course while moving.
- A corner compass whose needle points north can look like it disagrees with the "me" arrow; on a
  north-up map show a pointer for the way you face instead.

**Audio and alerts**
- **Bluetooth headsets need SCO started**, or radio audio stays on the phone speaker.
- **A phone on vibrate mutes the ringer stream**, so the Call ring also plays a loud tone on the media
  stream (speaker / Bluetooth / headphones).
- Stereo dual watch must use the media stream; the call stream is mono on most phones.

**Screens**
- **Small screens (480x854):** button labels broke mid-word ("HOSTIL E"), report quick-pick codes hid
  behind the keyboard, drop-downs truncated to "…", landscape rows overflowed. Use mixed-case labels,
  tight padding and narrow fixed-width buttons; test at that size.
- Changing one button's background colour changed every button (shared drawable); call mutate() first.

**Security and sharing**
- **Sending settings or DRYAD sheets on Public gives your channel names to everyone on Public.** Warn
  before sending.
- The channel name is the whole secret; short names can be guessed offline from recorded traffic.

**Found on real phones (2026-10-23)**
- **Camera crash on Android 6+.** An app that lists the CAMERA permission but has not been granted it
  cannot even start the phone's camera app (SecurityException). Ask for CAMERA before taking a photo.
- **Listen-only channels must still acknowledge.** A dual-watch decoder that never sends made talkers on
  that channel see "transmission failed" although they were heard. Let it send ACKs (only ACKs) through
  the main socket, sealed with that channel's keys.
- **Buttons in a row jump up and down** when one label wraps: LinearLayout aligns baselines by default.
  Turn baselineAligned off and give the buttons match_parent height.
- **android:padding beats android:paddingBottom**; set the four sides separately when one must differ.
- **"All the way down" differs by phone:** the call stream's lowest step is 1 on some phones and 0 on
  others, and Android before 9 cannot say which. Silent/vibrate ringer modes count too.
- **A woken ringer must be put back.** Turning the volume up for a Call left phones loud and out of
  stealth; save the ringer mode and volumes and restore them after the ring.
- **Android 10+ blocks activities started from the background:** a full-screen alert needs a
  high-importance notification channel with a full-screen intent (and USE_FULL_SCREEN_INTENT).
- **Re-joining went quiet for seconds** while the new key was derived; derive first, then swap radios.

**Found later (2026-10-24)**
- **Speaker / headset chosen only at join:** a wired headset plugged in after joining left the audio on
  the loudspeaker. Listen for ACTION_HEADSET_PLUG while on air and switch then. Some PTT headsets read
  as plain headphones (no mic line), so their button never reaches the app.
- **A tap too short for one voice frame was reported as "transmission failed":** nothing was sent, so
  nobody could ack. Only expect acks when at least one frame went out.
- **Recordings 3x too long:** the same packet arrived by broadcast and through the relay / extra peers,
  and the recorder wrote every copy. Drop repeated (sender, seq) frames when recording.
- **Coming back to the front from the background** (intercom) is blocked on Android 10+ unless the app
  declares SYSTEM_ALERT_WINDOW and the user allows "Display over other apps".
- **Android 11+ hides other apps** from resolveActivity: declare a <queries> entry for geo: links and
  Google Maps. **Android 9+ blocks plain http** (streams, IP cameras) unless cleartext traffic is
  allowed.
- **Font glyphs:** ⚙, ➤ and ▶ are missing on Android 4.x; draw icons or use the system drawables.
- **Dialogs and buttons:** AlertDialog has only three buttons; put extra actions in its view.

**LAN storage, server and setup QR**
- **A shared button style with layout_weight 1 and width 0** made a lone full-width button in a
  vertical layout swallow the rest of the Settings page (everything below it blank). Give such a
  button its own width and weight 0.
- **The admin page's folder sizes** take tens of seconds on gigabytes of map tiles: count in one pass
  and cache the result for a few minutes.
- **The Docker container's clock is UTC** unless TZ is set, so schedules by hour follow UTC.
- **Network defaults must not overwrite the channel or Public key set by a setup QR code:** apply the
  defaults first, then the QR code's own fields.
- **Old Android TLS:** Android 4.x cannot reach OSM, OpenTopoMap or Esri tile servers; fall back to
  Google road tiles there.

**Reolink cameras (2026-11-10)**
- **Do not force "Connection: close" on camera requests.** With it, about one snapshot in three came back cut
  short ("unexpected end of stream") on the Android 14 emulator; Android's own connection handling is fine.
- **A light changing sets off motion.** A floodlight switching off looks like motion and would turn the
  linked lights straight back on, forever. Real cameras hold that alarm for a while, so 10 s was not enough
  (lights came back every minute or so): ignore linked cameras for 30 s after the lights go off, and then until
  their alarm has dropped once.
- **Lights left on.** If the app is killed while it has floodlights on, nothing turns them off. Remember on
  disk which lights the app switched on, and turn those off the next time it starts watching. Only switch on
  lights that were off, and leave lights that were already on as they were.
- **Camera pictures are 4 to 8 megapixels.** Decode snapshots at a reduced size (inSampleSize, RGB_565) or old
  phones run out of memory.
- **Lens numbers differ:** the HTTP API counts lenses from 0 (channel=0,1), RTSP from 1 with two digits
  (h264Preview_01_sub; newer firmware also /Preview_01_sub). Newer firmware may turn HTTP off and keep only
  HTTPS with its own certificate.
- **Real cameras differ from the documentation** (found on real RLC-510A/810A and Duo models):
  older firmware reports AI as flat "people_state" / "vehicle_state", not "people":{"alarm_state"};
  GetWhiteLed answers even on cameras with no light (use GetAbility abilityChn[ch] supportFLswitch);
  Snap needs both width and height to shrink the picture (a Duo Floodlight picks its own size: 640x360 gives 1536x576,
  but 1280x720 gives its full 4608x1728, 5 MB; Android 4.1 cannot draw a bitmap over 2048 px wide and shows
  nothing, and an OutOfMemoryError must not end the picture thread);
  a wrong password gives -7 "login failed" on Login and -27 "invalid user" with user/password on the request.
  New cameras can come with HTTP/HTTPS/RTSP off (only port 9000 answers): tell the user how to turn them on.
  A 350 ms connect timeout in the LAN sweep missed Wi-Fi cameras; 900 ms finds them.
- **Old Android (4.x) and kept-alive sockets:** a camera closes idle connections and the next request fails at
  once, which pushed cameras onto HTTPS. Use a fresh connection there (Connection: close below Android 4.4) and
  retry once. Sign out (Logout) after one-off checks: cameras allow only a few sessions.
- **VideoView error retry:** calling setVideoURI from inside onError after "media server died" throws
  IllegalStateException and closes the app. Never retry after error 100; post any retry.
- **Android 4.1 RTSP and Reolink:** the built-in player gets 401 even with the right sign-in (ffprobe on a PC
  plays the same address). Android 14 signs in, then its media service crashes on the stream. Fall back to
  pictures.
- **Port 9000 only cameras (E1):** no HTTP, RTSP or ONVIF at all. The camera's own LAN protocol: little-endian
  header, login nonce over a 20-byte legacy header, XOR-scrambled login with MD5 hashes cut to 31 upper-case
  hex characters, then AES-128-CFB (key = first 16 of MD5(nonce-password), IV "0123456789abcdef", a fresh
  stream for each part), Snap = cmd 109 (the picture follows in more messages with the same number, ending
  with an empty one), events = cmd 31 subscribe then cmd 33 pushes, keepalive cmd 93, answer heartbeat cmd 234.
  Never copy AGPL code for this; keep the MIT notice of the description used (NOTICE).
**Found in Release 2 (2026-11-15)**
- **Turning the phone lifts the black screen.** A rotation rebuilds the activity and the cover is gone. Lock the
  orientation while black (SCREEN_ORIENTATION_LOCKED on 4.3+, the current fixed orientation on 4.1/4.2) and
  restore it at the double tap; if a configuration change rebuilds it anyway, black it out again on resume.
- **Signed channels have a different tag.** A changed Public key or a cloud group takes its tag from the listen
  secret (ChannelCrypto("L:" + base32(S))), so filters that worked the tag out from the key itself found nothing.
- **Do not count hidden lists.** The status line counted Channel array rows (listened to by default) even with the
  Channel array menu off, so a phone said "and 25 teams" with nothing to see. Only listen to what the user can see.
- **PowerShell alias trap when scripting tests:** `R` is Invoke-History, and `-eq` is case-insensitive.
- **Testing on the Android 4.1 emulator:** with the backlight at exactly 0 (Blackout) adb shell calls hang until the
  emulator is restarted; test blackout there with the legacy (lowest backlight) setting. `adb install -r` while the
  app is open can log "Unable to instantiate application" once as Android restarts it mid-install; it is harmless.
- **Typed grid references:** pick the 2000 km northing cycle from the band (or the map's +), place a short
  reference in the middle of its square, and test that every reference the map shows parses back to itself.
**openmanetd stale lock:** openmanetd 1.4.0 leaves /etc/openmanetd/openmanetd.db.lock behind when it is killed mid-write (restart, power cut) and then refuses to start ("database is locked"). Found on HT02 2026-11-27; YCC adds a start-up step that clears it (HT-HD01 v2 mods / Mesh troubleshooting).
**HT-HD01 web API limits:** the HD01 firmware lets the web login make only LuCI's own calls, so the read-only login for team phones cannot be installed on HD01 nodes from the app (it needs to write an rpcd permission file); it works on the Pi. HaLow on / off and Customize OpenMANET were reworked to fit (2026-11-26).
**Not yet tested on real equipment:** Customize OpenMANET pushed from the app to real nodes (the WiFi-off service itself was tested by hand on HT02, the DHCP move by hand on HT02; HaLow-off and non-Heltec boards untested; the HaLow on / off toggle untested on a real node; the walk's own 1 s GPS and graph tested on emulators only), scanning a phone setup QR code with a real camera, Bluetooth PTT buttons (e.g. FalconClaw "BLU-PTT"; the signal it
sends is unknown, so the app shows the last raw value in Settings), OpenMANET / ATAK Vx voice, USB,
network and intercom cameras, the possible-gunshots alert, crash detection, tunnel comms over a real
router and the internet, internet radio streams, Reolink live video, sound and multi-camera alerts (tested against tools/fake-reolink only); cloud groups and the internet relay on a real server; Tesla Powerwall 2, Anker SOLIX and EcoFlow readers on real units; a real baked T.REX Arms map file; scanning QR codes with a real phone camera (Tools, cloud group Scan QR); spoken route stop announcements and protected meeting reminders going off on a real phone. Mesh testing (2026-11-24): Play audio, Echo Test, Map mesh and Mapping walk on real phones and a real mesh, real radio stream audio quality, and ListMeshNeighbors on a real node (field names read from the openmanetd 1.4.0 binary, emulators tested against a stand-in node). OpenMANET Mesh and the walker reading its own node (2026-11-25): finding "My mesh node" from the WiFi name assumes the node's access point is named after it (e.g. localnetHT01); tested only with a stand-in SSID and two stand-in nodes, so a real Heltec and a real phone's WiFi name (which needs location permission on Android 8.1+) are untested; nextHopMac in the mesh layout is a guess at the field name. Node login sharing (2026-11-25): offer / accept / sealed login / revoke tested between two API 34 emulators; the PIN-sealed QR scan and Android 4.x P-256 key making are untested; the shared password is kept in YCC's private app storage (not encrypted at rest with the Android Keystore yet). Read-only login (2026-11-25): installing it (rpcd login, ACL file, script, rpcd reload over /ubus) and reading with it are tested only against a stand-in /ubus on emulators, NOT on the real Pi or Heltec (no node writes until the owner says go); the rpcd ACL format and the ycc-ro-radio script are untested on real OpenWrt; the server Phone setup fields are in server/provision.py but not deployed. Finding my node by gateway is confirmed on the real mesh (S5 on the Pi 4, Nexus 7 on HT01, named from each node's web page title without a login); the real openmanetd ListMeshNeighbors answer has now been seen and is read (S5 with the admin login). Fixed 2026-11-25: on Android 5.1+ with mobile data on, a WiFi without internet was not used for the channel broadcasts (one-way: heard everyone, nobody heard it); multicast-only mode (netMode multicast) still sends on the default network. 2026-11-25: re-join on a WiFi address change is tested only as far as the WiFi-off/on case on emulators (same address, no re-join); a real change of network is untested until the next field test. USB Ethernet / two LANs (2026-11-26): only emulators (WiFi + their cellular eth0) tested; a real USB Ethernet adapter, Ethernet gateway detection and "Bridge my LANs" between two real LANs are untested.
**Walkie mode (2026-11-30):** built and tested on emulators only (API 34 phone portrait and landscape, Android 4.1 portrait and landscape; wizard, setup code with a PIN, map controls, destination, Add POI, share, status, TAK switch). Not tried: pressing its PTT (quiet testing, no audio), TAK mode with real OpenMANET / TAK users, hardware and Bluetooth PTT from its page, floating PTT, the server Phone setup page's Walkie fields on a real phone, real phones. With Compass up the map's labels turn with the map.

**Walkie relay, PTT mode, shrink arrow (2026-11-30):** tested on the emulator: settings, the 'relay off' state with an unreachable relay, the shrunk panel in portrait and landscape. Not tried: a real relay server carrying Walkie traffic, catch-up through it, pressing PTT in tap mode and the safety stop (quiet testing).
**Conference call (2026-11-30):** UI tested on the emulator only (split button in Walkie and Advanced, the warning prompt, settings). Not tried: a real call between phones (quiet testing), echo with an open microphone on the loudspeaker (use a headset if it howls), the join bar and Mute / Leave states with a live call, through the relay.
