package org.communitycomms.app.msg;

import org.communitycomms.app.Prefs;
import org.communitycomms.app.RadioEngine;
import org.communitycomms.app.RadioService;
import org.communitycomms.app.crypto.ChannelCrypto;
import org.communitycomms.app.geo.LanTiles;
import org.communitycomms.app.geo.Poi;
import org.communitycomms.app.geo.PoiStore;
import org.communitycomms.app.net.Packet;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Team cache: the channel's messages, reports, map points, positions and (if chosen) voice clips kept by the YCC
 * server, so a phone that was away gets what it missed even when nobody who was there is on air now. Built for
 * little traffic: each phone uploads each of its own items once, and on coming back fetches only what it lacks.
 * The server cannot read anything: each item is sealed with the channel keys exactly like a radio packet.
 *
 * <pre>
 * store   POST / GET (storage address)/teamcache/(ChannelCrypto.cacheFileName())    (server/teamcache.py)
 *         upload "YTC1" + records type(1) keyLen(1) key ver(4) time(8) len(4) data, headers X-YCC-Sender, X-YCC-Keep-Days
 *         fetch  ?after=seq | since=ms, exclude=(this phone), types=  ->  "YTC1" lastSeq(8) count(4) more(1) + items
 *         type(1) ver(4) time(8) len(4) data
 * item    data = Packet.seal(type 0x40, random sender, seq 0, payload); payload = rtype(1) time(8, ms) then
 *         1  message   kind(1, 1 text 2 report) id(8) creatorLen(1) creator dataLen(2) data (report: deflated)   key m(id)
 *         3  map point Poi.encode() (op byte, msLeft counted from time)                     key p(id), ver = version
 *         5  voice     id(8) seconds(2) creatorLen(1) creator size(4)                       key v(id)
 *         11 position  nameLen(1) name lat(8) lon(8) accuracy(4) w3wLen(1) w3w icon(1)      key l(hash of name), ver = fix s
 * voice   PUT / GET .../teamcache/(name)/voice/(id, 16 hex): "YCCV1" + Packet.seal(type 0x41, random sender, seq 0,
 *         id(8) + the WAV)
 * </pre>
 * When: it catches up only when needed - joining a channel, coming back to the app after being away, the server
 * becoming reachable again after a failure, and "Sync now" - from the last successful catch-up (at most the cache
 * time back). There is no regular re-sync. This phone's own new items go up a few seconds after they are made
 * (kept and retried every 2 minutes while the server cannot be reached); its own position at most every 10 minutes
 * when it has moved. Cache time and types are chosen on the LAN storage page; private channels on air only; never
 * private messages or files.
 */
public final class FileCache {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final byte[] TMAGIC = "YTC1".getBytes(UTF8), VMAGIC = "YCCV1".getBytes(UTF8);
    private static final int REC = 0x40, VREC = 0x41, R_MSG = 1, R_POI = 3, R_VOICE = 5, R_LOC = 11;
    /** Private items (2026-12-08), sealed for the recipient inside the channel seal; kept 24 h at most:
     *  13 a private message (the PRIVATE chat body), 14 a private voice message's index (the clip as a voice clip),
     *  15 a delivery receipt. */
    private static final int R_PRIV = 13, R_PVOICE = 14, R_RCPT = 15;
    private static final long LOC_KEEP_MS = 24 * 3600000L, RETRY_MS = 2 * 60000L, NO_STORE_RETRY_MS = 30 * 60000L,
            POS_EVERY_MS = 10 * 60000L;
    private static final long VOICE_MAX_BYTES = 1024 * 1024;
    private static final int VOICE_PER_RUN = 6, MAX_UPLOAD_ITEMS = 300, MAX_PAGES = 10;
    private static final SecureRandom random = new SecureRandom();

    private static volatile boolean running, catchUpDue = true;
    private static volatile long uploadAt, failedAt, failWait, lastPosUp;
    private static volatile int lastTag;
    /** Shown on the LAN storage page: what the last run did. */
    public static volatile String lastResult = "";
    /** Whether this phone is uploading its own items to the team cache right now (sent with each message and position,
     *  so team phones upload for it when it is not): the team cache on, a LAN storage login set, the last upload or
     *  catch-up worked, nothing waiting long, and "Ask team phones to upload my messages" off. Updated every 10 s. */
    public static volatile boolean ownUploads;
    private static volatile boolean syncOk;
    private static final long STUCK_MS = 5 * 60000L;
    /** Message id -> what its creator's phone said (uploads its own items or not), from the byte after the text. */
    private static final java.util.Map<Long, Boolean> flags = new java.util.LinkedHashMap<Long, Boolean>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(java.util.Map.Entry<Long, Boolean> e) {
            return size() > 3000;
        }
    };
    /** Positions uploaded for phones that do not upload: name -> lat, lon, fix time (thinned to 50 m / 10 min). */
    private static final java.util.Map<String, double[]> othersPos = new java.util.HashMap<String, double[]>();

    public static void noteFlag(long id, boolean uploads) {
        synchronized (flags) {
            flags.put(id, uploads);
        }
    }

    public static Boolean flagOf(long id) {
        synchronized (flags) {
            return flags.get(id);
        }
    }

    private static boolean othersPositionDue(RadioEngine.Station s, long now) {
        if (s.teamCache != 0 || s.locHops != 0 || Double.isNaN(s.lat) || s.name.endsWith("(TAK)") || now - s.fixTimeMs > LOC_KEEP_MS)
            return false;
        double[] last;
        synchronized (othersPos) {
            last = othersPos.get(s.name.toLowerCase(Locale.US));
        }
        if (last == null) return true;
        float[] d = new float[1];
        android.location.Location.distanceBetween(last[0], last[1], s.lat, s.lon, d);
        return d[0] >= 50 || s.fixTimeMs - (long) last[2] >= POS_EVERY_MS;
    }

    private FileCache() {
    }

    /** This phone made something (a message, a point, a recording): upload it soon. */
    public static void changed() {
        long t = System.currentTimeMillis() + 5000;
        if (uploadAt == 0 || uploadAt > t) uploadAt = t;
    }

    /** A message from someone else was heard on air: upload it after a random 20-60 s (phones without the team
     *  cache; by then a sender that uses the cache has uploaded it itself, and the cache phones do not all go at once). */
    public static void heard() {
        if (uploadAt == 0) uploadAt = System.currentTimeMillis() + 20000 + random.nextInt(40000);
    }

    /** Back to the app after being away: catch up. */
    public static void soon() {
        catchUpDue = true;
    }

    /** The "Sync now" button: catch up and upload now, even right after a failure. */
    public static void syncNow() {
        catchUpDue = true;
        uploadAt = System.currentTimeMillis();
        failedAt = 0;
    }

    /** Called every 10 s by the radio service. */
    public static void tick(final RadioService rs) {
        if (rs == null) return;
        final Prefs prefs = new Prefs(rs);
        long now = System.currentTimeMillis();
        ownUploads = prefs.teamCacheFile() && !prefs.teamCacheAsk() && syncOk && failedAt == 0
                && !(uploadAt != 0 && now - uploadAt > STUCK_MS) && new LanTiles(rs).configured();
        if (running || RadioEngine.radioSilent) return;
        if (!prefs.teamCacheFile()) return;
        final RadioEngine e = rs.engine();
        if (e == null) return;
        final ChannelCrypto crypto = e.cacheCrypto();
        if (crypto == null) return;
        if (prefs.teamCacheType("locs") && prefs.teamCacheType("others") && uploadAt == 0) {
            for (RadioEngine.Station s : e.stations()) {
                if (othersPositionDue(s, now)) {
                    heard();
                    break;
                }
            }
        }
        if (e.channelTag() != lastTag) catchUpDue = true; // joined a channel
        if (failedAt != 0 && now - failedAt < failWait) return;
        boolean posDue = prefs.teamCacheType("locs") && now - lastPosUp > POS_EVERY_MS && ownPositionMoved(rs);
        final boolean down = catchUpDue || failedAt != 0; // the server coming back after a failure: catch up too
        final boolean up = down || (uploadAt != 0 && now >= uploadAt) || posDue;
        if (!up) return;
        final LanTiles lan = new LanTiles(rs);
        if (!lan.configured()) return;
        running = true;
        lastTag = e.channelTag();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    lastResult = sync(rs, e, crypto, lan, prefs, down);
                } catch (Exception ex) {
                    lastResult = "failed: " + ex;
                    fail(RETRY_MS);
                } finally {
                    running = false;
                }
            }
        }, "team-cache").start();
    }

    private static void fail(long wait) {
        failedAt = System.currentTimeMillis();
        failWait = wait;
        syncOk = false;
        ownUploads = false; // at once: the next message asks team phones to upload it
    }

    private static final class Rec {
        int type;
        long time;
        byte[] payload; // the whole record payload (rtype, time, body)
        long id;
        int version;
        String name;
        boolean cot;
        /** R_PRIV: the PRIVATE chat body. */
        byte[] data;
        /** R_PVOICE: the recipient's key fingerprint; R_RCPT: the receipt proof. */
        long fp;
    }

    private static String sync(RadioService rs, RadioEngine e, ChannelCrypto crypto, LanTiles lan, Prefs prefs, boolean down)
            throws Exception {
        String ch = crypto.cacheFileName();
        String rel = "teamcache/" + ch;
        String me = sender(rs, crypto);
        int tag = e.channelTag();
        long now = System.currentTimeMillis();
        final long keepMs = prefs.teamCacheDays() * 24L * 3600000L, locMs = Math.min(LOC_KEEP_MS, keepMs);
        boolean useMsgs = prefs.teamCacheType("msgs"), useLocs = prefs.teamCacheType("locs"),
                useCot = prefs.teamCacheType("cot"), useVoice = prefs.teamCacheType("voice"), usePm = prefs.teamCacheType("pm");
        String key = String.format(Locale.US, "%08x", tag);
        android.content.SharedPreferences sp = rs.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE);
        StringBuilder out = new StringBuilder();
        long bytesIn = 0, bytesOut = 0;
        boolean others = prefs.teamCacheType("others");
        Set<String> sent = loadSent(rs, key);
        // Names of people whose phones upload to the store themselves (learnt from what comes down and from the
        // server's "already had" answers): their messages are never uploaded for them.
        Set<String> users = new java.util.HashSet<String>(sp.getStringSet("tcUsers_" + key, new java.util.HashSet<String>()));
        int usersBefore = users.size();
        // 1. Catch up: only what this phone lacks, from the last good catch-up (at most the cache time back).
        if (down) {
            long after = sp.getLong("tcAfter_" + key, 0), lastOk = sp.getLong("tcSync_" + key, 0);
            StringBuilder types = new StringBuilder();
            if (useMsgs) types.append("1,");
            if (useMsgs || useCot) types.append("3,");
            if (useVoice) types.append("5,");
            if (useLocs || useCot) types.append("11,");
            if (usePm) types.append("13,14,15,");
            int gotMsgs = 0, gotPois = 0, gotLocs = 0, gotVoice = 0, gotPm = 0, pages = 0;
            List<Rec> voices = new ArrayList<Rec>(), pvoices = new ArrayList<Rec>();
            MessageCenter pmc = rs.messages();
            boolean more = true, fresh = after <= 0 || now - lastOk > keepMs;
            if (types.length() > 0) {
                while (more && pages++ < MAX_PAGES) {
                    String q = (fresh ? "since=" + (now - keepMs) : "after=" + after) + "&exclude=" + me + "&types="
                            + types.substring(0, types.length() - 1);
                    LanTiles.Reply r = lan.call("GET", rel, q, null);
                    bytesIn += r.received;
                    if (r.code == -1) {
                        fail(RETRY_MS);
                        return "the server could not be reached; trying again in 2 minutes";
                    }
                    if (r.code != 200 || r.body.length < 17 || !startsWith(r.body, TMAGIC)) {
                        fail(NO_STORE_RETRY_MS);
                        return r.code == 401 ? "the server refused the login (check the user and password)"
                                : "this server has no team cache store (it needs the YCC server from 2026-12-08 or later)";
                    }
                    ByteBuffer b = ByteBuffer.wrap(r.body, 4, r.body.length - 4);
                    long last = b.getLong();
                    int count = b.getInt();
                    more = b.get() != 0;
                    if (!fresh && last < after && count == 0) { // the server's store was emptied: start again
                        fresh = true;
                        more = true;
                        continue;
                    }
                    for (int i = 0; i < count; i++) {
                        b.get(); // type (also inside the sealed record)
                        b.getInt();
                        b.getLong();
                        byte[] data = new byte[b.getInt()];
                        b.get(data);
                        Packet p = Packet.open(crypto, data, data.length);
                        if (p == null || p.type != REC) continue; // not this channel's or broken: skipped
                        Rec x = parse(p.payload);
                        if (x == null) continue;
                        if (x.type == R_LOC ? now - x.time > locMs : now - x.time > keepMs) continue;
                        if (x.type == R_MSG) sent.add("m" + hex16(x.id) + ":0"); // already there: never uploaded again
                        if (x.type == R_LOC && x.name != null && !x.name.endsWith("(TAK)")) users.add(x.name.toLowerCase(Locale.US));
                        if (x.type == R_MSG && useMsgs) gotMsgs += takeMessage(rs, x, tag);
                        else if (x.type == R_POI && (x.cot ? useCot : useMsgs)) gotPois += takePoi(rs, x);
                        else if (x.type == R_LOC && (x.cot ? useCot : useLocs)) gotLocs += takePosition(e, x);
                        else if (x.type == R_VOICE && useVoice) voices.add(x);
                        else if (usePm && pmc != null && now - x.time <= MessageCenter.PRIVATE_KEEP_MS) {
                            if (x.type == R_PRIV && x.data != null) {
                                pmc.acceptPrivateCached(x.data, x.time, tag); // opened only by its recipient
                                gotPm++;
                            } else if (x.type == R_PVOICE && x.fp == PrivateKeys.myFingerprint(rs)) {
                                pvoices.add(x);
                            } else if (x.type == R_RCPT && pmc.markDelivered(x.id, x.fp)) {
                                gotPm++;
                            }
                        }
                    }
                    after = last;
                    fresh = false;
                }
                Collections.sort(voices, NEWEST_FIRST);
                MessageLog log = MessageLog.get(rs);
                for (Rec x : voices) {
                    if (gotVoice >= VOICE_PER_RUN) break;
                    MessageLog.Entry m = log.find(x.id);
                    if (m != null && m.state != MessageLog.STATE_MISSING && m.path.length() > 0 && new java.io.File(m.path).isFile()) continue;
                    LanTiles.Reply r = lan.call("GET", rel + "/voice/" + hex16(x.id), null, null);
                    bytesIn += r.received;
                    if (r.code == 200 && takeVoice(rs, crypto, x, r.body, tag, m)) gotVoice++;
                }
                // Private voice messages for this phone.
                for (Rec x : pvoices) {
                    if (pmc == null || log.find(x.id) != null) continue;
                    LanTiles.Reply r = lan.call("GET", rel + "/voice/" + hex16(x.id), null, null);
                    bytesIn += r.received;
                    if (r.code != 200 || r.body.length < VMAGIC.length + 40 || !startsWith(r.body, VMAGIC)) continue;
                    Packet p = Packet.open(crypto, java.util.Arrays.copyOfRange(r.body, VMAGIC.length, r.body.length), r.body.length - VMAGIC.length);
                    if (p == null || p.type != VREC || p.payload.length < 8 + 40 || ByteBuffer.wrap(p.payload, 0, 8).getLong() != x.id) continue;
                    if (pmc.openVoicemail(java.util.Arrays.copyOfRange(p.payload, 8, p.payload.length), tag, x.time)) gotPm++;
                }
            }
            sp.edit().putLong("tcAfter_" + key, after).putLong("tcSync_" + key, now).commit();
            catchUpDue = false;
            failedAt = 0;
            syncOk = true;
            out.append("caught up: ").append(gotMsgs).append(" message(s), ").append(gotPois).append(" map point(s), ")
                    .append(gotLocs).append(" position(s)").append(useVoice ? ", " + gotVoice + " voice clip(s)" : "")
                    .append(usePm ? ", " + gotPm + " private item(s) looked at" : "");
        }
        // 2. Upload this phone's own items the server does not have yet (each once), and (option) messages heard from
        //    phones that do not use the team cache.
        List<Rec> items = new ArrayList<Rec>();
        List<String> ids = new ArrayList<String>();
        java.util.Map<String, String> creatorOf = new java.util.HashMap<String, String>();
        int forOthers = 0;
        MessageLog log = MessageLog.get(rs);
        String myName = prefs.callsign();
        MessageCenter pmc = rs.messages();
        for (MessageLog.Entry m : log.since(now - Math.max(keepMs, MessageCenter.PRIVATE_KEEP_MS), tag)) {
            if (items.size() >= MAX_UPLOAD_ITEMS) break;
            if (m.privateTo.length() > 0) { // private: locked to the recipient; only with the option on, 24 h at most
                if (!usePm || pmc == null || m.proof == 0 || now - m.time > MessageCenter.PRIVATE_KEEP_MS) continue;
                if (!m.mine) { // a receipt for the sender
                    String k = "r" + hex16(m.id);
                    if (sent.contains(k + ":0")) continue;
                    Rec r = new Rec();
                    r.type = R_RCPT;
                    r.time = now;
                    r.payload = ByteBuffer.allocate(9 + 16).put((byte) R_RCPT).putLong(now).putLong(m.id).putLong(m.proof).array();
                    items.add(r);
                    ids.add(k + ":0");
                    continue;
                }
                if (m.delivered) continue;
                byte[] der = pmc.keyOf(m.privateTo);
                if (der == null) continue;
                if (m.type == MessageLog.TYPE_TEXT) {
                    String k = "q" + hex16(m.id);
                    if (sent.contains(k + ":0")) continue;
                    byte[] body = MessageCenter.privateBody(m, der);
                    if (body == null) continue;
                    Rec r = new Rec();
                    r.type = R_PRIV;
                    r.time = m.time;
                    r.payload = ByteBuffer.allocate(9 + 1 + 2 + body.length).put((byte) R_PRIV).putLong(m.time).put((byte) 1)
                            .putShort((short) body.length).put(body).array();
                    items.add(r);
                    ids.add(k + ":0");
                } else if (m.type == MessageLog.TYPE_FILE) {
                    String k = "w" + hex16(m.id);
                    if (sent.contains(k + ":0")) continue;
                    java.io.File f = MessageCenter.voicemailFile(rs, m.id);
                    if (!f.isFile() || f.length() > VOICE_MAX_BYTES) continue;
                    byte[] sealedVm = new byte[(int) f.length()];
                    java.io.DataInputStream in = new java.io.DataInputStream(new java.io.FileInputStream(f));
                    try {
                        in.readFully(sealedVm);
                    } finally {
                        in.close();
                    }
                    byte[] pl = ByteBuffer.allocate(8 + sealedVm.length).putLong(m.id).put(sealedVm).array();
                    byte[] sealed = Packet.seal(crypto, VREC, random.nextLong(), 0, pl, pl.length);
                    byte[] clip = new byte[VMAGIC.length + sealed.length];
                    System.arraycopy(VMAGIC, 0, clip, 0, VMAGIC.length);
                    System.arraycopy(sealed, 0, clip, VMAGIC.length, sealed.length);
                    LanTiles.Reply up = lan.call("PUT", rel + "/voice/" + hex16(m.id), null, clip, "X-YCC-Sender", me);
                    bytesOut += up.sent;
                    if (up.code < 200 || up.code >= 300) continue;
                    Rec r = new Rec();
                    r.type = R_PVOICE;
                    r.time = m.time;
                    r.payload = ByteBuffer.allocate(9 + 8 + 8 + 4).put((byte) R_PVOICE).putLong(m.time).putLong(m.id)
                            .putLong(PrivateKeys.fingerprint(der)).putInt(clip.length).array();
                    items.add(r);
                    ids.add(k + ":0");
                }
                continue;
            }
            if (now - m.time > keepMs) continue;
            if ((m.type == MessageLog.TYPE_TEXT || m.type == MessageLog.TYPE_REPORT) && useMsgs) {
                if (m.ack || m.local || m.privateTo.length() > 0 || m.state != MessageLog.STATE_DONE) continue;
                if (!m.mine) {
                    if (!others || m.creator.length() == 0 || m.creator.equalsIgnoreCase(myName)) continue;
                    Boolean fl = flagOf(m.id); // what the creator's phone said; null = an older app: a guess
                    if (fl != null ? fl : users.contains(m.creator.toLowerCase(Locale.US))) continue;
                }
                String k = "m" + hex16(m.id);
                if (sent.contains(k + ":0")) continue;
                items.add(message(m));
                ids.add(k + ":0");
                if (!m.mine) {
                    creatorOf.put(k, m.creator.toLowerCase(Locale.US));
                    forOthers++;
                }
            } else if (m.type == MessageLog.TYPE_POI) {
                Poi p = null;
                for (Poi q : PoiStore.get(rs).all()) if (q.id == m.id) p = q;
                if (p != null && Poi.isPersonal(p.note)) continue;
                boolean cot = p != null && p.note.contains("[tak:");
                if (!(cot ? useCot : useMsgs)) continue;
                String who = p == null ? m.creator : p.editor.length() > 0 ? p.editor : p.creator;
                boolean mine = m.mine || myName.equalsIgnoreCase(who);
                if (!mine && !cot) continue; // each phone sends its own points (TAK markers: whoever brought them in)
                int ver = p != null ? p.version : m.version;
                String k = "p" + hex16(m.id);
                if (sent.contains(k + ":" + ver)) continue;
                if (p == null || p.expired(now)) {
                    if (!m.removed) continue;
                    p = new Poi();
                    p.id = m.id;
                    p.version = m.version;
                    p.expiresAt = 1; // deleted: the delete goes up so others delete it too
                }
                byte[] enc = p.encode();
                Rec r = new Rec();
                r.type = R_POI;
                r.time = now;
                r.id = p.id;
                r.version = p.version;
                r.payload = ByteBuffer.allocate(9 + enc.length).put((byte) R_POI).putLong(now).put(enc).array();
                items.add(r);
                ids.add(k + ":" + ver);
            } else if (m.type == MessageLog.TYPE_FILE && useVoice && m.mine && isRecording(m)) {
                String k = "v" + hex16(m.id);
                if (sent.contains(k + ":0")) continue;
                java.io.File f = new java.io.File(m.path);
                if (f.length() > VOICE_MAX_BYTES || f.length() < 1000) continue;
                byte[] clip = sealVoice(crypto, m.id, f);
                LanTiles.Reply r = lan.call("PUT", rel + "/voice/" + hex16(m.id), null, clip, "X-YCC-Sender", me);
                bytesOut += r.sent;
                if (r.code < 200 || r.code >= 300) continue;
                items.add(voiceIndex(m, f));
                ids.add(k + ":0");
            }
        }
        // Positions: this phone's own (when it has moved), and TAK users' it brings into the channel.
        android.location.Location l = rs.lastFix();
        if (useLocs && l != null && now - l.getTime() < locMs && now - lastPosUp > POS_EVERY_MS && ownPositionMoved(rs)) {
            items.add(position(myName, l.getLatitude(), l.getLongitude(), l.getAccuracy(), l.getTime(), "", -1));
            ids.add("l" + nameKey(crypto, myName) + ":" + l.getTime() / 1000);
            lastPosUp = now;
            lastPosLat = l.getLatitude();
            lastPosLon = l.getLongitude();
        }
        // Positions of phones that say they do not upload (thinned to 50 m / 10 min, heard directly, not relayed).
        List<double[]> othersUp = new ArrayList<double[]>();
        List<String> othersNames = new ArrayList<String>();
        if (useLocs && others) {
            for (RadioEngine.Station s : e.stations()) {
                if (!othersPositionDue(s, now) || s.name.equalsIgnoreCase(myName)) continue;
                String id = "l" + nameKey(crypto, s.name) + ":" + s.fixTimeMs / 1000;
                if (sent.contains(id)) continue;
                items.add(position(s.name, s.lat, s.lon, s.accuracy, s.fixTimeMs, s.w3w, s.icon));
                ids.add(id);
                othersUp.add(new double[]{s.lat, s.lon, s.fixTimeMs});
                othersNames.add(s.name.toLowerCase(Locale.US));
                forOthers++;
            }
        }
        if (useCot) {
            for (RadioEngine.Station s : e.stations()) {
                if (Double.isNaN(s.lat) || !s.name.endsWith("(TAK)") || now - s.fixTimeMs > locMs) continue;
                String id = "l" + nameKey(crypto, s.name) + ":" + s.fixTimeMs / 1000;
                if (sent.contains(id)) continue;
                items.add(position(s.name, s.lat, s.lon, s.accuracy, s.fixTimeMs, s.w3w, s.icon));
                ids.add(id);
            }
        }
        uploadAt = 0;
        if (!items.isEmpty()) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            bo.write(TMAGIC, 0, TMAGIC.length);
            for (int i = 0; i < items.size(); i++) {
                Rec r = items.get(i);
                String id = ids.get(i);
                String k = id.substring(0, id.lastIndexOf(':'));
                int ver = (int) Long.parseLong(id.substring(id.lastIndexOf(':') + 1));
                byte[] sealed = Packet.seal(crypto, REC, random.nextLong(), 0, r.payload, r.payload.length);
                byte[] kb = k.getBytes(UTF8);
                bo.write(r.type);
                bo.write(kb.length);
                bo.write(kb, 0, kb.length);
                byte[] meta = ByteBuffer.allocate(16).putInt(ver).putLong(r.time).putInt(sealed.length).array();
                bo.write(meta, 0, meta.length);
                bo.write(sealed, 0, sealed.length);
            }
            LanTiles.Reply r = lan.call("POST", rel, null, bo.toByteArray(), "X-YCC-Sender", me,
                    "X-YCC-Keep-Days", String.valueOf(prefs.teamCacheDays()));
            bytesOut += r.sent;
            bytesIn += r.received;
            if (r.code < 200 || r.code >= 300) {
                fail(r.code == -1 ? RETRY_MS : NO_STORE_RETRY_MS);
                uploadAt = System.currentTimeMillis(); // keep them waiting
                return (out.length() > 0 ? out + "; " : "") + "could not upload " + items.size() + " item(s)"
                        + (r.code == -1 ? " (server not reachable, trying again in 2 minutes)" : " (server answered " + r.code + ")");
            }
            sent.addAll(ids);
            failedAt = 0;
            syncOk = true;
            synchronized (othersPos) {
                for (int i = 0; i < othersNames.size(); i++) othersPos.put(othersNames.get(i), othersUp.get(i));
            }
            if (out.length() > 0) out.append("; ");
            out.append("uploaded ").append(items.size()).append(" item(s)");
            if (forOthers > 0) out.append(" (").append(forOthers).append(" for phones that do not upload their own)");
        } else if (out.length() == 0) {
            out.append("nothing to upload");
        }
        saveSent(rs, key, sent);
        if (users.size() != usersBefore) sp.edit().putStringSet("tcUsers_" + key, users).commit();
        out.append(" (").append(bytesOut).append(" bytes up, ").append(bytesIn).append(" down)");
        android.util.Log.i("TeamCache", out.toString());
        return out.toString();
    }

    private static volatile double lastPosLat = Double.NaN, lastPosLon = Double.NaN;

    private static boolean ownPositionMoved(RadioService rs) {
        android.location.Location l = rs.lastFix();
        if (l == null) return false;
        if (Double.isNaN(lastPosLat)) return true;
        float[] d = new float[1];
        android.location.Location.distanceBetween(lastPosLat, lastPosLon, l.getLatitude(), l.getLongitude(), d);
        return d[0] > 50;
    }

    // ---- taking in ----

    private static int takeMessage(RadioService rs, Rec r, int tag) {
        MessageLog.Entry m = MessageLog.get(rs).find(r.id);
        if (m != null && m.state != MessageLog.STATE_MISSING) return 0;
        ByteBuffer b = ByteBuffer.wrap(r.payload, 9, r.payload.length - 9);
        int kind = b.get() & 0xff;
        b.getLong();
        String creator = str(b, b.get() & 0xff);
        byte[] data = new byte[b.getShort() & 0xffff];
        b.get(data);
        MessageCenter mc = rs.messages();
        if (mc == null) return 0;
        mc.acceptCached(kind, r.id, r.time, creator, data, tag);
        return 1;
    }

    private static int takePoi(RadioService rs, Rec r) {
        MessageLog.Entry m = MessageLog.get(rs).find(r.id);
        if (m != null && m.version >= r.version) return 0;
        for (Poi q : PoiStore.get(rs).all()) if (q.id == r.id && q.version >= r.version) return 0;
        Poi p = Poi.decode(r.payload, 10, r.payload.length - 10);
        if (p == null) return 0;
        // msLeft was counted from the upload: put it back on this phone's clock.
        long left = ByteBuffer.wrap(r.payload, 10 + 8 + 4 + 8 + 8, 8).getLong();
        p.expiresAt = left < 0 ? 0 : Math.max(1, r.time + left);
        rs.onPoiMessage("", p.encode(), 0);
        return 1;
    }

    private static int takePosition(RadioEngine e, Rec r) {
        ByteBuffer b = ByteBuffer.wrap(r.payload, 9, r.payload.length - 9);
        String name = str(b, b.get() & 0xff);
        double lat = b.getDouble(), lon = b.getDouble();
        float acc = b.getFloat();
        String w3w = str(b, b.get() & 0xff);
        int icon = b.hasRemaining() ? b.get() & 0xff : 255;
        return e.putCachedPosition(name, lat, lon, acc, r.time, w3w, icon == 255 ? -1 : icon) ? 1 : 0;
    }

    /** A fetched clip into Received, shown in Chat under the recording's shared id. */
    private static boolean takeVoice(final RadioService rs, ChannelCrypto crypto, Rec r, byte[] f, int tag, MessageLog.Entry old) {
        try {
            ByteBuffer ib = ByteBuffer.wrap(r.payload, 9 + 8, r.payload.length - 17);
            int seconds = ib.getShort() & 0xffff;
            String creator = str(ib, ib.get() & 0xff);
            if (f.length < VMAGIC.length + 30 || f.length > VOICE_MAX_BYTES + 200 || !startsWith(f, VMAGIC)) return false;
            Packet p = Packet.open(crypto, java.util.Arrays.copyOfRange(f, VMAGIC.length, f.length), f.length - VMAGIC.length);
            if (p == null || p.type != VREC || p.payload.length < 8 + 44 || ByteBuffer.wrap(p.payload, 0, 8).getLong() != r.id) return false;
            java.io.File dir = RadioService.receivedDir(rs);
            dir.mkdirs();
            java.io.File out = new java.io.File(dir, MessageCenter.VOICE_FILE_PREFIX + hex16(r.id) + ".wav");
            java.io.FileOutputStream fo = new java.io.FileOutputStream(out);
            try {
                fo.write(p.payload, 8, p.payload.length - 8);
            } finally {
                fo.close();
            }
            final MessageLog.Entry m = new MessageLog.Entry();
            m.id = r.id;
            m.type = MessageLog.TYPE_FILE;
            m.time = old != null ? old.time : r.time;
            m.creator = creator;
            m.channelTag = tag;
            m.body = "Missed voice from " + creator + " (" + Math.max(1, seconds) + " s), from the team cache";
            m.path = out.getPath();
            m.mime = "audio/wav";
            m.local = true; // shareable in a later voice catch-up, never in the normal digest
            new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                @Override
                public void run() {
                    MessageLog.get(rs).put(m);
                }
            });
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    // ---- making items ----

    private static Rec message(MessageLog.Entry m) {
        byte[] c = trunc(m.creator.getBytes(UTF8), 32);
        byte[] data = m.type == MessageLog.TYPE_REPORT ? MessageCenter.deflate(m.body.getBytes(UTF8)) : trunc(m.body.getBytes(UTF8), 1000);
        ByteBuffer b = ByteBuffer.allocate(9 + 1 + 8 + 1 + c.length + 2 + data.length);
        b.put((byte) R_MSG).putLong(m.time).put((byte) (m.type == MessageLog.TYPE_REPORT ? MessageCenter.KIND_REPORT : MessageCenter.KIND_TEXT))
                .putLong(m.id).put((byte) c.length).put(c).putShort((short) data.length).put(data);
        Rec r = new Rec();
        r.type = R_MSG;
        r.time = m.time;
        r.id = m.id;
        r.payload = b.array();
        return r;
    }

    private static Rec position(String name, double lat, double lon, float acc, long fix, String w3w, int icon) {
        byte[] n = trunc(name.getBytes(UTF8), 32), w = trunc((w3w == null ? "" : w3w).getBytes(UTF8), 100);
        ByteBuffer b = ByteBuffer.allocate(9 + 1 + n.length + 8 + 8 + 4 + 1 + w.length + 1);
        b.put((byte) R_LOC).putLong(fix).put((byte) n.length).put(n).putDouble(lat).putDouble(lon).putFloat(acc)
                .put((byte) w.length).put(w).put((byte) (icon < 0 ? 255 : icon));
        Rec r = new Rec();
        r.type = R_LOC;
        r.time = fix;
        r.name = name;
        r.payload = b.array();
        return r;
    }

    private static Rec voiceIndex(MessageLog.Entry m, java.io.File f) {
        int seconds = (int) Math.max(1, (f.length() - 44) / (2L * RadioEngine.SAMPLE_RATE));
        byte[] c = trunc(m.creator.getBytes(UTF8), 32);
        ByteBuffer b = ByteBuffer.allocate(9 + 8 + 2 + 1 + c.length + 4);
        b.put((byte) R_VOICE).putLong(m.time).putLong(m.id).putShort((short) Math.min(32767, seconds)).put((byte) c.length).put(c)
                .putInt((int) f.length());
        Rec r = new Rec();
        r.type = R_VOICE;
        r.time = m.time;
        r.id = m.id;
        r.payload = b.array();
        return r;
    }

    private static byte[] sealVoice(ChannelCrypto crypto, long id, java.io.File f) throws Exception {
        byte[] wav = new byte[(int) f.length()];
        java.io.DataInputStream in = new java.io.DataInputStream(new java.io.FileInputStream(f));
        try {
            in.readFully(wav);
        } finally {
            in.close();
        }
        byte[] pl = ByteBuffer.allocate(8 + wav.length).putLong(id).put(wav).array();
        byte[] sealed = Packet.seal(crypto, VREC, random.nextLong(), 0, pl, pl.length);
        byte[] out = new byte[VMAGIC.length + sealed.length];
        System.arraycopy(VMAGIC, 0, out, 0, VMAGIC.length);
        System.arraycopy(sealed, 0, out, VMAGIC.length, sealed.length);
        return out;
    }

    /** A voice recording this phone made itself (Record all voice), as kept in Chat. */
    private static boolean isRecording(MessageLog.Entry m) {
        if (!m.local || !"audio/wav".equals(m.mime) || m.path.length() == 0) return false;
        java.io.File f = new java.io.File(m.path);
        String n = f.getName();
        return (n.startsWith("rec-") || n.startsWith(MessageCenter.VOICE_FILE_PREFIX)) && f.isFile();
    }

    // ---- this phone's identity and what it already sent ----

    /** This phone on this channel, for the server: a MAC of a random id kept by the phone (channels cannot be linked). */
    private static String sender(RadioService rs, ChannelCrypto crypto) throws java.security.GeneralSecurityException {
        android.content.SharedPreferences sp = rs.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE);
        String id = sp.getString("teamCacheId", "");
        if (id.length() < 16) {
            byte[] b = new byte[16];
            random.nextBytes(b);
            id = hex(b);
            sp.edit().putString("teamCacheId", id).commit();
        }
        byte[] in = ("team-cache-phone|" + id).getBytes(UTF8);
        return hex(crypto.mac(in, 0, in.length));
    }

    private static String nameKey(ChannelCrypto crypto, String name) {
        try {
            byte[] in = ("team-cache-name|" + name.toLowerCase(Locale.US)).getBytes(UTF8);
            return hex(crypto.mac(in, 0, in.length)).substring(0, 16);
        } catch (java.security.GeneralSecurityException ex) {
            return Integer.toHexString(name.toLowerCase(Locale.US).hashCode());
        }
    }

    private static Set<String> loadSent(RadioService rs, String key) {
        Set<String> s = new HashSet<String>();
        java.io.File f = new java.io.File(rs.getFilesDir(), "teamcache-" + key + ".txt");
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream(f), UTF8));
            try {
                String line;
                while ((line = r.readLine()) != null) if (line.length() > 0) s.add(line);
            } finally {
                r.close();
            }
        } catch (java.io.IOException ignored) {
        }
        return s;
    }

    private static void saveSent(RadioService rs, String key, Set<String> s) {
        List<String> all = new ArrayList<String>(s);
        if (all.size() > 5000) all = all.subList(all.size() - 5000, all.size());
        StringBuilder b = new StringBuilder();
        for (String x : all) b.append(x).append('\n');
        try {
            java.io.FileOutputStream o = new java.io.FileOutputStream(new java.io.File(rs.getFilesDir(), "teamcache-" + key + ".txt"));
            o.write(b.toString().getBytes(UTF8));
            o.close();
        } catch (java.io.IOException ignored) {
        }
    }

    // ---- helpers ----

    private static final Comparator<Rec> NEWEST_FIRST = new Comparator<Rec>() {
        @Override
        public int compare(Rec a, Rec b) {
            return a.time < b.time ? 1 : a.time > b.time ? -1 : 0;
        }
    };

    private static Rec parse(byte[] pl) {
        try {
            ByteBuffer b = ByteBuffer.wrap(pl);
            Rec r = new Rec();
            r.type = b.get() & 0xff;
            r.time = b.getLong();
            r.payload = pl;
            if (r.type == R_MSG) {
                b.get();
                r.id = b.getLong();
            } else if (r.type == R_POI) {
                b.get(); // op
                r.id = b.getLong();
                r.version = b.getInt();
                Poi p = Poi.decode(pl, 10, pl.length - 10);
                r.cot = p != null && p.note.contains("[tak:");
            } else if (r.type == R_VOICE) {
                r.id = b.getLong();
            } else if (r.type == R_LOC) {
                r.name = str(b, b.get() & 0xff);
                if (r.name.length() == 0) return null;
                r.cot = r.name.endsWith("(TAK)");
            } else if (r.type == R_PRIV) {
                b.get(); // 1 = a text
                r.data = new byte[b.getShort() & 0xffff];
                b.get(r.data);
                if (r.data.length < 9) return null;
                r.id = ByteBuffer.wrap(r.data, 1, 8).getLong();
            } else if (r.type == R_PVOICE || r.type == R_RCPT) {
                r.id = b.getLong();
                r.fp = b.getLong();
            } else {
                return null;
            }
            return r;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean startsWith(byte[] b, byte[] m) {
        if (b.length < m.length) return false;
        for (int i = 0; i < m.length; i++) if (b[i] != m[i]) return false;
        return true;
    }

    private static String hex16(long v) {
        return String.format(Locale.US, "%016x", v);
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format(Locale.US, "%02x", x & 0xff));
        return s.toString();
    }

    private static String str(ByteBuffer b, int n) {
        byte[] x = new byte[n];
        b.get(x);
        return new String(x, UTF8);
    }

    private static byte[] trunc(byte[] b, int max) {
        if (b.length <= max) return b;
        return java.util.Arrays.copyOf(b, max);
    }
}
