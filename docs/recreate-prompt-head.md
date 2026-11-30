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

