package org.communitycomms.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.communitycomms.app.crypto.ChannelCrypto;
import org.communitycomms.app.msg.MessageCenter;
import org.communitycomms.app.msg.MessageLog;
import org.communitycomms.app.msg.PrivateKeys;

import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Private call: one person rings another; only those two hear the talk. Push to talk on the channel on air, with a fresh
 * key for each call that only the two phones hold.
 *
 * <pre>
 *  CHAT kind 11 (PCALL): sub(1) callId(4), then by sub:
 *   1 INVITE   toFingerprint(8) sealedLen(2) PrivateKeys.seal(recipient's key, callKey(32))
 *   2 ANSWER, 3 DECLINE, 4 BUSY, 5 END, 6 PING   mac(8) = first 8 bytes of HMAC-SHA256(call macKey, "YCCPC" sub callId)
 *  Each sent 3 times over 1.5 s (INVITE twice, then every 3 s while it rings); repeats (same sender, call id
 *  and sub) are ignored. PING: sent once every 10 s during a call (never treated as a repeat); a PING for a call
 *  that has ended here gets END back, so a lost END cannot leave the other phone in the call.
 *  Call key -> ChannelCrypto("YCCT1-" + 64 hex digits of the key): the voice (Packet.TYPE_PVOICE) and the MACs.
 * </pre>
 *
 * Not answered in 30 s, declined or busy: the caller is offered a private voice message or text instead.
 */
public final class PrivateCall {
    public static final int IDLE = 0, CALLING = 1, RINGING = 2, ACTIVE = 3;
    private static final int S_INVITE = 1, S_ANSWER = 2, S_DECLINE = 3, S_BUSY = 4, S_END = 5, S_PING = 6;
    /** Nothing at all from the other phone (PING, voice or presence) for this long: contact lost, the call ends. */
    private static final long PING_LOST_MS = 35000;
    public static final long RING_MS = 30000;

    /** What the radio engine needs while a call is on. */
    public static final class Link {
        public final int callId;
        public final String peer;
        public final ChannelCrypto crypto;
        private int seq;

        Link(int callId, String peer, ChannelCrypto crypto) {
            this.callId = callId;
            this.peer = peer;
            this.crypto = crypto;
        }

        public synchronized int nextSeq() {
            return seq++;
        }
    }

    public static volatile int state = IDLE;
    /** The other person's callsign (while calling, ringing or in a call). */
    public static volatile String peer;
    /** The last outgoing call that did not connect: who, and why ("did not answer", "declined", "is busy"). */
    public static volatile String unreachedPeer, unreachedWhy;
    /** Screens showing the call refresh through this (called on the main thread). */
    public static volatile Runnable ui;
    public static volatile long startedAt;

    private static int callId;
    private static ChannelCrypto crypto;
    private static int channelTag;
    private static volatile long peerHeardAt;
    /** The other phone sends PINGs (older versions do not: then presence counts as heard). */
    private static volatile boolean peerPings;
    private static int pingTick;
    /** The last call that ended here: a PING for it is answered with END. */
    private static int endedId;
    private static ChannelCrypto endedCrypto;
    private static String endedPeer;
    private static long endedAt;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final SecureRandom random = new SecureRandom();
    private static final Set<String> seen = new LinkedHashSet<String>();

    private PrivateCall() {
    }

    public static boolean busy() {
        return state != IDLE;
    }

    private static RadioEngine engine() {
        RadioService rs = RadioService.instance();
        return rs == null ? null : rs.engine();
    }

    private static Context ctx() {
        return CommsApp.context();
    }

    /** People who can be called privately: their private key is known. */
    public static List<String> callable() {
        RadioService rs = RadioService.instance();
        return rs == null || rs.messages() == null ? new ArrayList<String>() : rs.messages().privateRecipients();
    }

    /** Rings `to` privately. Returns null if ringing, else why not. */
    public static String start(Context c, final String to) {
        RadioService rs = RadioService.instance();
        final RadioEngine e = engine();
        if (rs == null || e == null || rs.messages() == null) return "Join a channel first";
        if (RadioEngine.radioSilent) return "Radio silent: call not made";
        if (e.listenOnly()) return "This channel is receive only";
        if (Conference.inCall) return "Leave the conference call first";
        if (state != IDLE) return "Already in a private call";
        final byte[] der = rs.messages().keyOf(to);
        if (der == null) return to + " has not shared a private key yet (it is sent within a minute of them joining a channel with you)";
        final byte[] key = new byte[32];
        random.nextBytes(key);
        try {
            crypto = cryptoFor(key);
        } catch (Exception ex) {
            return "Could not make the call key";
        }
        callId = random.nextInt();
        channelTag = e.channelTag();
        peer = to;
        unreachedPeer = null;
        state = CALLING;
        final int id = callId;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] sealed = PrivateKeys.seal(der, key);
                    ByteBuffer b = ByteBuffer.allocate(2 + 4 + 8 + 2 + sealed.length);
                    b.put((byte) MessageCenter.KIND_PCALL).put((byte) S_INVITE).putInt(id).putLong(PrivateKeys.fingerprint(der))
                            .putShort((short) sealed.length).put(sealed);
                    android.util.Log.i("PrivateCall", "send invite to " + to + " call " + Integer.toHexString(id));
                    final byte[] body = b.array();
                    e.sendChatBody(body, 2);
                    // Sent again every 3 s while it rings: a burst can be lost together (busy Wi-Fi, a relay
                    // dropping a client for a moment). The other phone takes in only the first copy it gets.
                    main.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (state != CALLING || callId != id) return;
                            RadioEngine now = engine();
                            if (now != null && !RadioEngine.radioSilent) now.sendChatBody(body, 1);
                            main.postDelayed(this, 3000);
                        }
                    }, 3000);
                } catch (Exception ex) {
                    android.util.Log.w("PrivateCall", "invite", ex);
                }
            }
        }, "pcall-invite").start();
        main.removeCallbacks(noAnswer);
        main.postDelayed(noAnswer, RING_MS);
        changed();
        return null;
    }

    private static ChannelCrypto cryptoFor(byte[] key) throws java.security.GeneralSecurityException {
        StringBuilder s = new StringBuilder("YCCT1-");
        for (byte x : key) s.append(String.format(Locale.US, "%02x", x & 0xff));
        return new ChannelCrypto(s.toString());
    }

    private static byte[] mac(ChannelCrypto cc, int sub, int id) {
        try {
            byte[] in = ByteBuffer.allocate(5 + 1 + 4).put("YCCPC".getBytes("UTF-8")).put((byte) sub).putInt(id).array();
            byte[] m = cc.mac(in, 0, in.length);
            return java.util.Arrays.copyOf(m, 8);
        } catch (Exception ex) {
            return new byte[8];
        }
    }

    private static void signal(RadioEngine e, ChannelCrypto cc, int sub, int id) {
        android.util.Log.i("PrivateCall", "send " + sub + " call " + Integer.toHexString(id) + (e == null ? " no radio" : "")
                + (cc == null ? " no key" : "") + (RadioEngine.radioSilent ? " radio silent" : ""));
        if (e == null || cc == null || RadioEngine.radioSilent) return;
        ByteBuffer b = ByteBuffer.allocate(2 + 4 + 8);
        b.put((byte) MessageCenter.KIND_PCALL).put((byte) sub).putInt(id).put(mac(cc, sub, id));
        final byte[] body = b.array();
        final RadioEngine eng = e;
        eng.sendChatBody(body, 1);
        // Spread out rather than in one burst, so one moment of loss does not take all three copies.
        for (long delay : new long[]{400, 1500}) {
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!RadioEngine.radioSilent) eng.sendChatBody(body, 1); // a stopped engine sends nothing
                }
            }, delay);
        }
    }

    private static void sendOnce(RadioEngine e, ChannelCrypto cc, int sub, int id) {
        if (e == null || cc == null || RadioEngine.radioSilent) return;
        ByteBuffer b = ByteBuffer.allocate(2 + 4 + 8);
        b.put((byte) MessageCenter.KIND_PCALL).put((byte) sub).putInt(id).put(mac(cc, sub, id));
        e.sendChatBody(b.array(), 1);
    }

    private static final Runnable noAnswer = new Runnable() {
        @Override
        public void run() {
            if (state != CALLING) return;
            signal(engine(), crypto, S_END, callId); // stop it ringing there
            unreached(peer, "did not answer");
        }
    };

    private static final Runnable ringOut = new Runnable() {
        @Override
        public void run() {
            if (state != RINGING) return;
            String who = peer;
            stopRing();
            clear();
            note(who, "MISSED PRIVATE CALL from " + who);
        }
    };

    /** Ringing: the caller's repeated invites stopped (they gave up, and the END was lost): stop ringing. */
    private static volatile long inviteHeardAt;
    private static final Runnable ringAlive = new Runnable() {
        @Override
        public void run() {
            if (state != RINGING) return;
            if (System.currentTimeMillis() - inviteHeardAt > 10000) {
                ringOut.run();
                return;
            }
            main.postDelayed(this, 2000);
        }
    };

    private static final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (state != ACTIVE) return;
            RadioEngine e = engine();
            if (e == null || e.channelTag() != channelTag) {
                endLocal("Private call with " + peer + " ended: you left the channel");
                return;
            }
            long now = System.currentTimeMillis();
            if (pingTick++ % 2 == 0) sendOnce(e, crypto, S_PING, callId);
            // Contact = anything from the other phone: its PINGs, voice or presence. Silence on the call is fine;
            // only lost contact ends it. (A lost END is caught by the PING reply, not by this.)
            for (RadioEngine.Station s : e.stations()) {
                if (s.name.equalsIgnoreCase(peer) && s.lastSeenMs > peerHeardAt) peerHeardAt = s.lastSeenMs;
            }
            long limit = PING_LOST_MS;
            if (now - peerHeardAt > limit) {
                signal(e, crypto, S_END, callId);
                endLocal("Private call with " + peer + " ended: " + peer + " was not heard for " + limit / 1000 + " s");
                return;
            }
            main.postDelayed(this, 5000);
        }
    };

    /** The other phone's voice arrived (radio thread). */
    static void heard() {
        peerHeardAt = System.currentTimeMillis();
    }

    /** A PCALL chat body (main thread). */
    public static void onSignal(Context c, final String from, ByteBuffer b) {
        final int sub = b.get() & 0xff;
        final int id = b.getInt();
        if (sub == S_PING) {
            onPing(from, id, b);
            return;
        }
        android.util.Log.i("PrivateCall", "signal " + sub + " from " + from + " call " + Integer.toHexString(id) + " state " + state);
        String k = from.toLowerCase(Locale.US) + ":" + id + ":" + sub;
        boolean repeat;
        synchronized (seen) {
            repeat = !seen.add(k);
            while (seen.size() > 200) seen.remove(seen.iterator().next());
        }
        if (repeat) {
            // The caller sends the invite every 3 s while it rings: here it means "still calling".
            if (sub == S_INVITE && state != IDLE && id == callId && peer != null && from.equalsIgnoreCase(peer)) {
                inviteHeardAt = System.currentTimeMillis();
                if (state == ACTIVE) signal(engine(), crypto, S_ANSWER, id); // our answer was lost: again
            }
            return;
        }
        if (sub == S_INVITE) {
            final long fp = b.getLong();
            final byte[] sealed = new byte[b.getShort() & 0xffff];
            b.get(sealed);
            final Context app = c.getApplicationContext();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    if (fp != PrivateKeys.myFingerprint(app)) return; // for someone else
                    java.security.KeyPair kp = PrivateKeys.get(app);
                    if (kp == null) return;
                    final byte[] key = PrivateKeys.open(kp.getPrivate(), sealed);
                    if (key == null || key.length != 32) {
                        android.util.Log.w("PrivateCall", "invite from " + from + ": call key did not open");
                        return;
                    }
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            onInvite(app, from, id, key);
                        }
                    });
                }
            }, "pcall-open").start();
            return;
        }
        byte[] m = new byte[8];
        if (b.remaining() < 8) return;
        b.get(m);
        if (state == IDLE || id != callId || peer == null || !from.equalsIgnoreCase(peer) || crypto == null
                || !java.security.MessageDigest.isEqual(m, mac(crypto, sub, id))) return;
        if (sub == S_ANSWER && state == CALLING) {
            main.removeCallbacks(noAnswer);
            goActive();
        } else if ((sub == S_DECLINE || sub == S_BUSY) && state == CALLING) {
            main.removeCallbacks(noAnswer);
            unreached(peer, sub == S_BUSY ? "is busy" : "declined");
        } else if (sub == S_END) {
            if (state == RINGING) {
                String who = peer;
                stopRing();
                clear();
                note(who, "MISSED PRIVATE CALL from " + who);
            } else if (state == ACTIVE) {
                endLocal("Private call with " + peer + " ended by " + peer);
            } else if (state == CALLING) {
                main.removeCallbacks(noAnswer);
                unreached(peer, "did not answer");
            }
        }
    }

    private static void onPing(String from, int id, ByteBuffer b) {
        if (b.remaining() < 8) return;
        byte[] m = new byte[8];
        b.get(m);
        if (state == ACTIVE && id == callId && peer != null && from.equalsIgnoreCase(peer) && crypto != null) {
            if (java.security.MessageDigest.isEqual(m, mac(crypto, S_PING, id))) {
                peerHeardAt = System.currentTimeMillis();
                peerPings = true;
            }
        } else if (id == endedId && endedCrypto != null && endedPeer != null && from.equalsIgnoreCase(endedPeer)
                && System.currentTimeMillis() - endedAt < 600000
                && java.security.MessageDigest.isEqual(m, mac(endedCrypto, S_PING, id))) {
            android.util.Log.i("PrivateCall", "ping for ended call " + Integer.toHexString(id) + " from " + from + ": END again");
            sendOnce(engine(), endedCrypto, S_END, id); // our END was lost
        }
    }

    private static void onInvite(Context c, String from, int id, byte[] key) {
        ChannelCrypto cc;
        try {
            cc = cryptoFor(key);
        } catch (Exception ex) {
            return;
        }
        RadioEngine e = engine();
        if (e == null) return;
        if (state != IDLE || Conference.inCall) {
            if (state != IDLE && id == callId) return;
            signal(e, cc, S_BUSY, id);
            note(from, "Private call from " + from + " while you were busy");
            return;
        }
        Prefs pr = new Prefs(c);
        if (!pr.callEnabled()) { // calls are turned off: not rung; the caller is offered a message after 30 s
            note(from, "MISSED PRIVATE CALL from " + from + " (calls are off in Settings)");
            return;
        }
        crypto = cc;
        callId = id;
        channelTag = e.channelTag();
        peer = from;
        state = RINGING;
        inviteHeardAt = System.currentTimeMillis();
        main.removeCallbacks(ringOut);
        main.postDelayed(ringOut, RING_MS + 5000);
        main.removeCallbacks(ringAlive);
        main.postDelayed(ringAlive, 2000);
        RadioService rs = RadioService.instance();
        if (rs != null) rs.ringPrivate(from);
        changed();
    }

    /** Answer on the ringing screen. */
    public static void answer() {
        if (state != RINGING) return;
        main.removeCallbacks(ringOut);
        stopRing();
        signal(engine(), crypto, S_ANSWER, callId);
        goActive();
    }

    /** Decline on the ringing screen: the caller is offered a voice message or text. */
    public static void decline() {
        if (state != RINGING) return;
        main.removeCallbacks(ringOut);
        stopRing();
        signal(engine(), crypto, S_DECLINE, callId);
        String who = peer;
        clear();
        note(who, "You declined a private call from " + who);
    }

    /** End (in a call), or cancel (still calling). */
    public static void hangUp() {
        if (state == IDLE) return;
        if (state == RINGING) {
            decline();
            return;
        }
        main.removeCallbacks(noAnswer);
        signal(engine(), crypto, S_END, callId);
        if (state == CALLING) {
            clear();
            return;
        }
        endLocal("Private call with " + peer + " ended (" + duration() + ")");
    }

    /** Going off air: a call ends, and the other phone is told while the radio still works. */
    static void onLeave(RadioEngine e) {
        if (state == IDLE) return;
        if (state != RINGING) signal(e, crypto, S_END, callId);
        main.removeCallbacks(noAnswer);
        main.removeCallbacks(ringOut);
        if (state == ACTIVE) endLocal("Private call with " + peer + " ended: you left the channel");
        else {
            stopRing();
            clear();
        }
    }

    private static void goActive() {
        state = ACTIVE;
        startedAt = System.currentTimeMillis();
        peerHeardAt = startedAt;
        peerPings = false;
        pingTick = 0;
        RadioEngine.privLink = new Link(callId, peer, crypto);
        RadioService rs = RadioService.instance();
        if (rs != null) rs.privateCallChanged(true);
        note(peer, "Private call with " + peer + " started");
        main.removeCallbacks(watchdog);
        main.postDelayed(watchdog, 5000);
        changed();
    }

    private static void endLocal(String why) {
        String who = peer;
        clear();
        note(who, why);
    }

    private static void unreached(String who, String why) {
        clear();
        unreachedPeer = who;
        unreachedWhy = why;
        note(who, "Private call to " + who + ": " + who + " " + why);
        changed();
    }

    private static void clear() {
        boolean wasActive = RadioEngine.privLink != null;
        if (wasActive) {
            // Still talking (held or toggled on) as the call ends: stop now, or the voice would go on to the whole channel.
            RadioEngine e = engine();
            if (e != null && e.isTransmitting() && e.voicemail == null) e.setTransmit(false);
            endedId = callId;
            endedCrypto = crypto;
            endedPeer = peer;
            endedAt = System.currentTimeMillis();
        }
        state = IDLE;
        RadioEngine.privLink = null;
        crypto = null;
        main.removeCallbacks(watchdog);
        main.removeCallbacks(noAnswer);
        main.removeCallbacks(ringOut);
        main.removeCallbacks(ringAlive);
        if (wasActive) {
            RadioService rs = RadioService.instance();
            if (rs != null) rs.privateCallChanged(false);
        }
        changed();
    }

    private static void stopRing() {
        RadioService rs = RadioService.instance();
        if (rs != null) rs.stopPrivateRing();
    }

    public static String duration() {
        long s = Math.max(0, (System.currentTimeMillis() - startedAt) / 1000);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private static void note(String who, String text) {
        RadioService rs = RadioService.instance();
        if (rs != null && who != null) rs.logNote(who, text);
    }

    private static void changed() {
        Runnable r = ui;
        if (r != null) main.post(r);
    }

    // ---- a voice message instead (recorded through the radio's own microphone path, never on air) ----

    /** Starts recording a private voice message (hold the button). Returns null, or why not. */
    public static String startRecording() {
        RadioEngine e = engine();
        if (e == null) return "Join a channel first";
        if (RadioEngine.radioSilent) return "Radio silent: not recording";
        if (state == ACTIVE) return "End the call first";
        if (e.isTransmitting()) return "Release the PTT first";
        e.voicemail = java.util.Collections.synchronizedList(new ArrayList<byte[]>());
        e.setTransmit(true);
        if (!e.isTransmitting()) {
            e.voicemail = null;
            return "The microphone could not start (VOX on, or a test audio playing?)";
        }
        return null;
    }

    public static boolean recording() {
        RadioEngine e = engine();
        return e != null && e.voicemail != null;
    }

    /** Seconds recorded so far. */
    public static int recordedSeconds() {
        RadioEngine e = engine();
        List<byte[]> v = e == null ? null : e.voicemail;
        return v == null ? 0 : v.size() * RadioEngine.FRAME_SAMPLES / RadioEngine.SAMPLE_RATE;
    }

    /** Stops recording; send = true sends it to `to`. Returns null when sent (or dropped), else why not. */
    public static String stopRecording(String to, boolean send) {
        RadioEngine e = engine();
        if (e == null) return "Not on a channel any more";
        List<byte[]> v = e.voicemail;
        if (e.isTransmitting()) e.setTransmit(false);
        e.voicemail = null;
        if (!send || v == null) return null;
        RadioService rs = RadioService.instance();
        if (rs == null || rs.messages() == null) return "Not on a channel any more";
        List<byte[]> copy;
        synchronized (v) {
            copy = new ArrayList<byte[]>(v);
        }
        return rs.messages().sendVoicemail(to, copy);
    }

    /** Recent private items with this person, for the "after the call" screen. */
    public static boolean anyUndelivered(Context c, String who) {
        for (MessageLog.Entry m : MessageLog.get(c).undelivered(System.currentTimeMillis() - MessageCenter.PRIVATE_KEEP_MS)) {
            if (m.privateTo.equalsIgnoreCase(who)) return true;
        }
        return false;
    }
}
