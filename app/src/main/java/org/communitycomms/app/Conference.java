package org.communitycomms.app;

import android.content.Context;
import android.widget.Toast;

/**
 * Conference call: everyone who joins talks and hears live at once (open microphone, with Mute), on the channel on
 * air. Its voice goes as voice-for-one frames addressed to {@link RadioEngine#CONF_TARGET}, so only phones in the
 * call play it (older apps and phones not in the call drop it) and it is never recorded, resent or caught up.
 * Chat only gets three notes, sent as plain messages so older apps read them too: started (by whom), X joined, ended.
 * The call ends for everyone when the person who started it leaves; anyone else just leaves quietly.
 * Not available in Walkie's TAK mode (the TAK talk group is half duplex).
 */
public final class Conference {
    private Conference() {
    }

    static final String TAG_OPEN = "[conf:", STARTED = "Conference call started by ", JOINED = " joined the conference call",
            ENDED = "Conference call ended";

    /** The call in progress on this channel (heard or started here), or null. */
    public static volatile String callId, starter;
    public static volatile long startedAt;
    /** This phone is in the call; muted = in it but not sending. */
    public static volatile boolean inCall, muted;
    /** The join bar was hidden for this call id. */
    public static volatile String hiddenFor;
    private static final java.util.Set<String> ended = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    /** A call is in progress that this phone could join (not ended, not too old). */
    public static boolean active() {
        String id = callId;
        if (id == null || ended.contains(id)) return false;
        if (System.currentTimeMillis() - startedAt > 6 * 3600000L) return false; // the end note never came
        return true;
    }

    /** Conference calls can be used here now (setting on, a YCC channel on air, not TAK mode). */
    public static boolean usable(Context c) {
        Prefs p = new Prefs(c);
        if (!p.conferenceOn()) return false;
        if (p.walkie() && p.walkieTak()) return false;
        RadioService s = RadioService.instance();
        return s == null || s.compat() == null;
    }

    private static String idTag(String id) {
        return " " + TAG_OPEN + id + "]";
    }

    private static String idOf(String body) {
        int i = body.lastIndexOf(TAG_OPEN);
        if (i < 0) return null;
        int j = body.indexOf(']', i);
        return j < 0 ? null : body.substring(i + TAG_OPEN.length(), j);
    }

    private static boolean send(Context c, String text) {
        RadioService s = RadioService.instance();
        if (s == null || s.messages() == null || s.engine() == null) return false;
        return s.messages().sendText(text);
    }

    /** Starts a call and joins it (after the screen's warning prompt). */
    public static boolean start(Context c) {
        RadioService s = RadioService.instance();
        if (s == null || s.engine() == null) {
            Toast.makeText(c, "Join the channel first", Toast.LENGTH_SHORT).show();
            return false;
        }
        String me = new Prefs(c).callsign();
        String id = Long.toHexString(new java.security.SecureRandom().nextLong() & 0xffffffffffffL);
        callId = id;
        starter = me;
        startedAt = System.currentTimeMillis();
        send(c, STARTED + me + idTag(id));
        enter(false);
        return true;
    }

    /** Joins the call in progress (unmuted). */
    public static void join(Context c) {
        String id = callId;
        if (id == null) return;
        send(c, new Prefs(c).callsign() + JOINED + idTag(id));
        enter(false);
    }

    private static void enter(boolean mute) {
        inCall = true;
        muted = mute;
        RadioEngine.confOn = true;
        apply();
        presenceNow();
    }

    /** Others see "in the call" / "muted" straight away (presence flag bits 4 and 5). */
    private static void presenceNow() {
        RadioEngine e = engine();
        if (e != null) e.sendPresenceNow();
    }

    /** Mute / unmute (the top of the split PTT while in a call). */
    public static void toggleMute() {
        if (!inCall) return;
        muted = !muted;
        apply();
        presenceNow();
    }

    /** Leaves; the person who started it ends it for everyone. */
    public static void leave(Context c) {
        if (!inCall) return;
        String id = callId;
        boolean mine = starter != null && starter.equals(new Prefs(c).callsign());
        exit();
        if (mine && id != null) {
            ended.add(id);
            send(c, ENDED + idTag(id));
        }
    }

    private static void exit() {
        inCall = false;
        muted = false;
        RadioEngine e = engine();
        RadioEngine.confOn = false;
        if (e != null && e.isTransmitting()) e.setTransmit(false);
        presenceNow();
    }

    private static RadioEngine engine() {
        RadioService s = RadioService.instance();
        return s == null ? null : s.engine();
    }

    /** Keeps the microphone open (or closed when muted); called every couple of seconds and after changes. */
    public static void apply() {
        RadioEngine e = engine();
        if (!inCall) return;
        if (!active()) { // ended while away, or too old
            exit();
            return;
        }
        RadioEngine.confOn = true;
        if (e == null) return;
        if (!muted && !e.isTransmitting()) e.setTransmit(true);
        else if (muted && e.isTransmitting()) e.setTransmit(false);
    }

    /** Chat note heard on the channel: start, join or end. Old ones (catch-up) do not start a call. */
    static void onMessage(Context c, org.communitycomms.app.msg.MessageLog.Entry m) {
        if (m == null || m.body == null || m.mine) return;
        if (m.body.contains(INVITE)) { // someone in the call asks this phone to join: the bar shows again
            hiddenFor = null;
            return;
        }
        String id = idOf(m.body);
        if (id == null) return;
        if (m.body.startsWith(ENDED)) {
            ended.add(id);
            if (id.equals(callId)) {
                if (inCall) {
                    exit();
                    toast(c, "The conference call has ended");
                }
                callId = null;
            }
            return;
        }
        if (m.body.startsWith(STARTED) && !ended.contains(id)) {
            long age = System.currentTimeMillis() - m.time;
            if (age > 2 * 3600000L) return; // a catch-up copy of an old call
            if (inCall && callId != null && !id.equals(callId)) return; // already in another call
            callId = id;
            starter = m.body.substring(STARTED.length(), m.body.length() - idTag(id).length()).trim();
            startedAt = Math.min(System.currentTimeMillis(), m.time > 0 ? m.time : System.currentTimeMillis());
        }
    }

    private static void toast(final Context c, final String t) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(c, t, Toast.LENGTH_LONG).show();
            }
        });
    }

    /** Hardware / Bluetooth PTT while in a call: a press mutes or unmutes. True when it was used for that. */
    static boolean hardwarePtt(boolean down) {
        if (!inCall) return false;
        if (down) toggleMute();
        return true;
    }

    static final String INVITE = "[conf-invite]";

    /** Who is on the channel, in the call (and muted) or not; a message button asks the others to join. */
    static void showPeople(final android.app.Activity a) {
        RadioService s = RadioService.instance();
        RadioEngine e = s == null ? null : s.engine();
        final float d = a.getResources().getDisplayMetrics().density;
        android.widget.LinearLayout box = new android.widget.LinearLayout(a);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setPadding((int) (18 * d), (int) (6 * d), (int) (18 * d), 0);
        android.widget.TextView me = new android.widget.TextView(a);
        me.setText(new Prefs(a).callsign() + " (you): in the call" + (muted ? ", muted" : ""));
        me.setTextColor(0xffa5d6a7);
        me.setTextSize(16);
        me.setPadding(0, (int) (6 * d), 0, (int) (6 * d));
        box.addView(me);
        long now = System.currentTimeMillis();
        int n = 0;
        if (e != null) {
            java.util.List<RadioEngine.Station> list = new java.util.ArrayList<RadioEngine.Station>(e.stations());
            java.util.Collections.sort(list, new java.util.Comparator<RadioEngine.Station>() {
                @Override
                public int compare(RadioEngine.Station x, RadioEngine.Station y) {
                    if (x.inConf != y.inConf) return x.inConf ? -1 : 1;
                    return x.name.compareToIgnoreCase(y.name);
                }
            });
            for (final RadioEngine.Station st : list) {
                if (now - st.lastSeenMs > 3 * 60000 || st.echo) continue;
                n++;
                android.widget.LinearLayout row = new android.widget.LinearLayout(a);
                row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                android.widget.TextView t = new android.widget.TextView(a);
                t.setTextSize(16);
                t.setText(st.name + ": " + (st.inConf ? (st.confMuted ? "in the call, muted" : "in the call") : "not in the call"));
                t.setTextColor(st.inConf ? 0xffa5d6a7 : 0xffcfd8dc);
                row.addView(t, new android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1));
                if (!st.inConf) {
                    android.widget.Button ask = new android.widget.Button(a);
                    ask.setText("\u2709");
                    ask.setTextSize(18);
                    ask.setContentDescription("Ask " + st.name + " to join");
                    ask.setOnClickListener(new android.view.View.OnClickListener() {
                        @Override
                        public void onClick(android.view.View v) {
                            RadioService rs = RadioService.instance();
                            String problem = rs == null || rs.messages() == null ? "Not on the channel"
                                    : rs.messages().sendPrivate(st.name, "Please join the conference call: tap Join on the bar at the top of the screen. " + INVITE);
                            Toast.makeText(a, problem == null ? "Asked " + st.name + " to join" : problem, Toast.LENGTH_SHORT).show();
                        }
                    });
                    row.addView(ask, new android.widget.LinearLayout.LayoutParams((int) (56 * d), (int) (48 * d)));
                }
                box.addView(row);
            }
        }
        if (n == 0) {
            android.widget.TextView t = new android.widget.TextView(a);
            t.setText("No one else has been heard on the channel in the last 3 minutes.");
            box.addView(t);
        }
        android.widget.TextView note = new android.widget.TextView(a);
        note.setText("Phones with an older app version always show as not in the call.");
        note.setTextSize(12);
        note.setTextColor(0xff99aabb);
        note.setPadding(0, (int) (10 * d), 0, 0);
        box.addView(note);
        android.widget.ScrollView sv = new android.widget.ScrollView(a);
        sv.addView(box);
        new android.app.AlertDialog.Builder(a).setTitle("Conference call: people").setView(sv)
                .setPositiveButton(android.R.string.ok, null).show();
    }

    /** The warning before starting a call. */
    static void askStart(final android.app.Activity a, final Runnable after) {
        new android.app.AlertDialog.Builder(a).setTitle("Start a conference call?")
                .setMessage("Everyone on the channel gets a bar to join. While you are in it your microphone is open: "
                        + "everything you say goes out live (tap the top of the button to mute). It is not recorded; Chat only "
                        + "notes that it started, who joined and when it ended. It ends for everyone when you leave.")
                .setPositiveButton("Start call", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        if (start(a) && after != null) after.run();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    /** Drawn logo for conference call: three linked heads and shoulders (no words on the button). */
    public static void drawLogo(android.graphics.Canvas c, float cx, float cy, float size, int colour) {
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setColor(colour);
        float u = size / 6f;
        float[][] heads = {{-2.1f, 0.3f, 0.8f}, {2.1f, 0.3f, 0.8f}, {0f, -0.4f, 1f}};
        for (float[] h : heads) {
            float hx = cx + h[0] * u, hy = cy + h[1] * u - u * 0.9f, r = h[2] * u;
            c.drawCircle(hx, hy, r, p);
            android.graphics.RectF body = new android.graphics.RectF(hx - r * 1.7f, hy + r * 1.15f, hx + r * 1.7f, hy + r * 4.2f);
            c.drawArc(body, 180, 180, true, p);
        }
        // the link: an arc joining them under the heads
        p.setStyle(android.graphics.Paint.Style.STROKE);
        p.setStrokeWidth(u * 0.35f);
        android.graphics.RectF arc = new android.graphics.RectF(cx - 3 * u, cy + u * 0.6f, cx + 3 * u, cy + u * 2.6f);
        c.drawArc(arc, 20, 140, false, p);
    }
}
