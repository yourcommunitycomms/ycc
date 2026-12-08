package org.communitycomms.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.KeyEvent;

/** Saved settings. */
public final class Prefs {
    public static final int NET_BROADCAST = 0;
    public static final int NET_MULTICAST = 1;

    private final SharedPreferences sp;
    private final Context ctx;

    public Prefs(Context c) {
        sp = c.getSharedPreferences("settings", Context.MODE_PRIVATE);
        ctx = c.getApplicationContext() != null ? c.getApplicationContext() : c;
    }

    // ---- device role (what this device is for), "I lead a team", a callsign locked by a setup QR ----

    public static final String ROLE_PHONE = "phone", ROLE_COMMANDER = "commander", ROLE_INTERCOM = "intercom",
            ROLE_TV = "tv", ROLE_CAMERA = "camera", ROLE_GATEWAY = "gateway";
    public static final String[] ROLE_KEYS = {ROLE_PHONE, ROLE_COMMANDER, ROLE_INTERCOM, ROLE_TV, ROLE_CAMERA, ROLE_GATEWAY};
    public static final String[] ROLE_NAMES = {"Phone radio", "Commander (base station)", "Public intercom", "TV / display",
            "Camera and security monitor", "Network gateway"};
    public static final String[] ROLE_NOTES = {
            "One person's radio and field tool (simple or advanced). Tick \"I lead a team\" for the team tools.",
            "A base station that sees everyone: map with the Contacts and Channels panel, records all voice.",
            "Wall-mounted: anyone can press a room to call. Settings behind a PIN.",
            "A big screen showing the map, chat and cameras. It can still talk (PTT on).",
            "Watches cameras (Reolink) and tells the channel about motion or a camera going offline.",
            "Links this MANET to the internet or other sites (Cloud Server, tunnel, OpenMANET gateway)."};

    /** The device role. Phones set up before roles existed get one worked out once (and kept). */
    public String role() {
        String r = sp.getString("role", "");
        if (java.util.Arrays.asList(ROLE_KEYS).contains(r)) return r;
        r = derivedRole();
        sp.edit().putString("role", r).commit();
        return r;
    }

    private String derivedRole() {
        if (appMode() == MODE_INTERCOM) return ROLE_INTERCOM;
        if (homeStart() == HOME_TV) return ROLE_TV;
        if (TvActivity.isTv(ctx)) return ROLE_PHONE; // a TV starts like a phone: TV / display is only a choice
        android.content.res.Configuration c = ctx.getResources().getConfiguration();
        if (android.os.Build.VERSION.SDK_INT >= 13 && c.smallestScreenWidthDp >= 600) return ROLE_COMMANDER;
        return ROLE_PHONE;
    }

    public int roleIndex() {
        return Math.max(0, java.util.Arrays.asList(ROLE_KEYS).indexOf(role()));
    }

    /** Sets the role; the intercom role is also the intercom mode (and leaving it goes back to Advanced). */
    public void setRole(String r) {
        if (!java.util.Arrays.asList(ROLE_KEYS).contains(r)) return;
        // A new role starts on its own home view (Commander: the commander view on a wide screen such as a TV).
        sp.edit().putString("role", r).remove("homeCommander").commit();
        if (ROLE_INTERCOM.equals(r)) {
            if (appMode() != MODE_INTERCOM) setAppMode(MODE_INTERCOM);
        } else if (appMode() == MODE_INTERCOM) {
            setAppMode(MODE_ADVANCED);
        }
    }

    public String roleName() {
        return ROLE_NAMES[roleIndex()];
    }

    /** Phone radio: "I lead a team" (team tools pre-ticked). */
    public boolean lead() {
        return sp.getBoolean("lead", false);
    }

    public void setLead(boolean on) {
        sp.edit().putBoolean("lead", on).commit();
    }

    /** The callsign was set by a setup QR and may not be edited here (a new setup QR or Clear everything changes it). */
    public boolean nameLocked() {
        return sp.getBoolean("nameLock", false);
    }

    public void setNameLock(boolean on) {
        sp.edit().putBoolean("nameLock", on).commit();
    }

    /** Group types as words (setup QR field "group"), by app mode. */
    public static final String[] GROUP_KEYS = {"advanced", "intercom", "scouts", "staff", "4wd", "convoy", "camping", "general", "walkie"};

    public String groupKey() {
        int m = appMode();
        return m >= 0 && m < GROUP_KEYS.length ? GROUP_KEYS[m] : "advanced";
    }

    /** The simple group type last used (for the Channels page Simple / Advanced switch). */
    public int lastSimpleMode() {
        int m = sp.getInt("lastSimpleMode", MODE_GENERAL);
        return m >= MODE_SCOUTS && m <= MODE_GENERAL ? m : MODE_GENERAL;
    }

    /**
     * Once, on the first start of a version with the new layout: phones already set up keep what they had
     * (the radio buttons home if that is what they used, the Cloud group if they had one), and get their
     * role worked out. New installs get the new defaults (map home).
     */
    public static void migrateUiReorg(Context c) {
        SharedPreferences s = c.getSharedPreferences("settings", Context.MODE_PRIVATE);
        if (!s.getBoolean("blackBtnDefaultOn", false)) { // the home Black screen button became on by default
            SharedPreferences.Editor b = s.edit().putBoolean("blackBtnDefaultOn", true);
            boolean old = s.getBoolean("setupDone", false) || s.getString("channelA", s.getString("channel", "")).length() > 0;
            if (old && !s.contains("blackScreenButton")) b.putBoolean("blackScreenButton", false); // phones set up before keep it off
            b.commit();
        }
        int done = s.getInt("uiReorg", 0);
        if (done >= 2) return;
        Prefs p = new Prefs(c);
        boolean existing = s.getBoolean("setupDone", false) || s.getString("channelA", s.getString("channel", "")).length() > 0;
        SharedPreferences qp = c.getSharedPreferences("quickProfiles", Context.MODE_PRIVATE);
        if (existing && !qp.contains("profile")) { // General became the default: keep the quick buttons they had
            qp.edit().putInt("profile", org.communitycomms.app.geo.QuickProfiles.SECURITY).commit();
        }
        if (done >= 1) {
            s.edit().putInt("uiReorg", 2).commit();
            return;
        }
        SharedPreferences.Editor e = s.edit();
        if (existing) {
            if (!s.contains("homeMap")) {
                e.putBoolean("homeMap", false); // keep the radio buttons home they had...
                e.putBoolean("mapHomeOffer", true); // ...and offer the map home once
            }
            if (p.cloudSet()) e.putBoolean("menu_cloud", true);
            e.putString("role", p.derivedRole());
        }
        e.putInt("uiReorg", 2).commit();
    }

    public String callsign() {
        String c = sp.getString("callsign", "");
        if (c.length() == 0) {
            c = randomCallsign(); // never blank: a new phone gets e.g. TANGO38 until renamed
            sp.edit().putString("callsign", c).commit();
        }
        return c;
    }

    public static final int SLOT_A = 0, SLOT_B = 1, SLOT_PUBLIC = 2;
    /** OpenMANET / TAK Vx talk group (unencrypted, half duplex). */
    public static final int SLOT_OPENMANET = 3;

    /** The OM/TAK channel's chat (TAK All Chat Rooms and talk group voice) in Chat: its own tag, not encrypted. */
    public static final int OMTAK_TAG = 0x4F4D5441; // "OMTA"

    /** openmanetd's default talk group: channel 1 (internal/config/multicast.go). */
    public static final String OPENMANET_DEFAULT_GROUP = "239.192.41.1:38801";

    /** Channel link (Advanced, off by default): the YCC channel linked to the OpenMANET talk group, or -1. */
    public int linkSlot() {
        return sp.getInt("linkSlot", -1);
    }

    /** RadioService.LINK_TO_YCC (default), LINK_TO_OM or LINK_BOTH. */
    public int linkDir() {
        return sp.getInt("linkDir", 0);
    }

    public void setLink(int slot, int dir) {
        sp.edit().putInt("linkSlot", slot).putInt("linkDir", dir).commit();
    }

    /** Broadcast my callsign on the OpenMANET channel (TAK Vx beacon + talk group report). On by default. */
    public boolean omCallsign() {
        return sp.getBoolean("vxDataOn", true);
    }

    /** Share my position with TAK (with TAK compatible on). Off by default: callsign only. */
    public boolean atakPosition() {
        return sp.getBoolean("atakPosition", false);
    }

    /** The talk group "address:port"; openmanetd's channel 1 when never set. */
    public String openManetGroup() {
        String g = sp.getString("openmanetGroup", "");
        return g.trim().length() == 0 ? OPENMANET_DEFAULT_GROUP : g;
    }

    public void setOpenManetGroup(String g) {
        sp.edit().putString("openmanetGroup", g).commit();
    }
    /**
     * Default, published key for the public channel: anyone running the app can hear it. It still
     * keeps out casual listeners with generic tools, but it is not private. Editable in Settings so
     * a group can run its own "public" channel.
     */
    public static final String PUBLIC_CHANNEL = "publicchannelkey";

    public String publicKey() {
        String k = sp.getString("publicKey", PUBLIC_CHANNEL).trim();
        return k.length() == 0 ? PUBLIC_CHANNEL : k;
    }

    public void setPublicKey(String k) {
        sp.edit().putString("publicKey", k.trim()).commit();
    }

    /** Show the Public / OpenMANET* channel choices on the home screen (both on by default). */
    public boolean showPublic() {
        return sp.getBoolean("showPublic", true);
    }

    public boolean showOpenManet() {
        return sp.getBoolean("showOpenManet", false); // OpenMANET support is opt-in (Settings)
    }

    public void setShowSlots(boolean pub, boolean openManet) {
        sp.edit().putBoolean("showPublic", pub).putBoolean("showOpenManet", openManet).commit();
        if (openManet) burstOffFor("OpenMANET");
    }

    /** First-start wizard done (name, public key, first DRYAD). */
    public boolean setupDone() {
        return sp.getBoolean("setupDone", false);
    }

    public void setSetupDone() {
        sp.edit().putBoolean("setupDone", true).commit();
    }

    private static final String[] WORDS = {"ALPHA", "BRAVO", "CHARLIE", "DELTA", "ECHO", "FOXTROT", "GOLF",
            "HOTEL", "INDIA", "JULIET", "KILO", "LIMA", "MIKE", "NOVEMBER", "OSCAR", "PAPA", "QUEBEC", "ROMEO",
            "SIERRA", "TANGO", "UNIFORM", "VICTOR", "WHISKEY", "XRAY", "YANKEE", "ZULU"};

    /** A starting callsign such as TANGO38, so no two new phones look alike. */
    public static String randomCallsign() {
        java.util.Random r = new java.security.SecureRandom();
        return WORDS[r.nextInt(WORDS.length)] + (10 + r.nextInt(90));
    }

    /** Name used for a slot (A, B and C–H are user/DRYAD set, Public is the public key). */
    public String channel(int slot) {
        if (slot == SLOT_PUBLIC) return publicKey();
        if (slot == SLOT_OPENMANET) return openManetGroup();
        if (slot == SLOT_CLOUD) return cloudKey();
        // "channel" was the single channel before A/B existed; it becomes A.
        if (slot == SLOT_A) return sp.getString("channelA", sp.getString("channel", ""));
        return sp.getString("channel" + letter(slot), "");
    }

    public void setChannel(int slot, String name) {
        if (slot == SLOT_PUBLIC || slot == SLOT_CLOUD) return; // Cloud: set with its group settings
        if (slot == SLOT_OPENMANET) {
            setOpenManetGroup(name);
            return;
        }
        sp.edit().putString("channel" + letter(slot), name).commit();
    }

    // ---- extra channels C–H, home-screen eyes, listening, channel notes ----

    /** Extra encrypted channels C–H, mostly for listening (commander use). */
    public static final int SLOT_C = 4, SLOT_H = 9;
    /** Cloud group: a public-like channel with its own relay (CloudGroupActivity). */
    public static final int SLOT_CLOUD = 10, SLOT_COUNT = 11;

    /** One of the extra encrypted channels C-H. */
    public static boolean isExtra(int slot) {
        return slot >= SLOT_C && slot <= SLOT_H;
    }

    // ---- cloud group: name, key (passcode), its own relay address and relay key ----

    public String cloudName() {
        return sp.getString("cloudName", "");
    }

    public String cloudKey() {
        return sp.getString("cloudKey", "");
    }

    public String cloudRelay() {
        return sp.getString("cloudRelay", "");
    }

    public String cloudRelayKey() {
        return sp.getString("cloudRelayKey", "");
    }

    /** A cloud group is set (it has a key). */
    public boolean cloudSet() {
        return cloudKey().trim().length() > 0;
    }

    /** Its own relay is set (address and key). */
    public boolean cloudRelaySet() {
        return cloudRelay().trim().length() > 0 && cloudRelayKey().trim().length() > 0;
    }

    public void setCloud(String name, String key, String relay, String relayKey) {
        sp.edit().putString("cloudName", name == null ? "" : name.trim()).putString("cloudKey", key == null ? "" : key.trim())
                .putString("cloudRelay", relay == null ? "" : relay.trim()).putString("cloudRelayKey", relayKey == null ? "" : relayKey.trim())
                .commit();
    }

    /** A channel treated as public for privacy: Public, or the cloud group (by channel name). */
    public boolean isPublicLike(String channelName) {
        String n = channelName == null ? "" : channelName.trim();
        if (n.length() == 0) return false;
        return n.equals(publicKey().trim()) || (cloudSet() && n.equals(cloudKey().trim()));
    }

    /**
     * "Share my location with public and cloud groups": off by default. While off, no position
     * (manual, timer, distance, check-ins or map points) goes to Public or a cloud group.
     */
    public boolean shareLocationPublic() {
        return sp.getBoolean("shareLocPublic", false);
    }

    public void setShareLocationPublic(boolean on) {
        sp.edit().putBoolean("shareLocPublic", on).commit();
        RadioEngine.shareLocationPublic = on;
    }
    /** Home screen room: at most this many channel buttons. */
    public static final int HOME_MAX = 4;

    /** "A", "B", "Public", "OpenMANET", "C" … "H". */
    public static String letter(int slot) {
        if (slot == SLOT_PUBLIC) return "Public";
        if (slot == SLOT_OPENMANET) return "OM/TAK";
        if (slot == SLOT_CLOUD) return "Cloud";
        return slot <= SLOT_B ? (slot == SLOT_A ? "A" : "B") : String.valueOf((char) ('C' + slot - SLOT_C));
    }

    /** Order on the Channels page and the home screen: A, B, C … H, Public, OpenMANET*. */
    public static int[] order() {
        return new int[]{SLOT_A, SLOT_B, 4, 5, 6, 7, 8, 9, SLOT_PUBLIC, SLOT_CLOUD, SLOT_OPENMANET};
    }

    public static boolean isEncrypted(int slot) {
        return slot != SLOT_PUBLIC && slot != SLOT_OPENMANET && slot != SLOT_CLOUD;
    }

    /** Channels page shows C–H (off by default). */
    public boolean extrasOn() {
        return sp.getBoolean("extrasOn", false);
    }

    public void setExtrasOn(boolean on) {
        sp.edit().putBoolean("extrasOn", on).commit();
    }

    /** The eye: channel button on the home screen. A, B, Public, OpenMANET* on by default; C–H off. */
    public boolean shown(int slot) {
        if (slot == SLOT_PUBLIC) return showPublic();
        if (slot == SLOT_OPENMANET) return showOpenManet();
        if (slot == SLOT_CLOUD) return cloudSet() && sp.getBoolean("shownCloud", true);
        if (isExtra(slot) && !extrasOn()) return false;
        return sp.getBoolean("shown" + letter(slot), slot <= SLOT_B);
    }

    public void setShown(int slot, boolean on) {
        if (slot == SLOT_PUBLIC) sp.edit().putBoolean("showPublic", on).commit();
        else if (slot == SLOT_OPENMANET) sp.edit().putBoolean("showOpenManet", on).commit();
        else sp.edit().putBoolean("shown" + letter(slot), on).commit();
    }

    /** Channels on the home screen, in order, at most HOME_MAX. */
    public int[] homeSlots() {
        int[] out = new int[HOME_MAX];
        int n = 0;
        for (int s : order()) if (n < HOME_MAX && shown(s)) out[n++] = s;
        // OpenMANET* is its own channel: once it is on (and ticked to show), its button always makes the home
        // screen. With all buttons taken it replaces the least needed one that is not on air: the cloud group,
        // then an extra channel, then B (they stay on the Channels page).
        if (shown(SLOT_OPENMANET) && n == HOME_MAX) {
            boolean has = false;
            for (int i = 0; i < n; i++) has |= out[i] == SLOT_OPENMANET;
            if (!has) {
                int[] give = {SLOT_CLOUD, 9, 8, 7, 6, 5, 4, SLOT_B};
                outer:
                for (int g : give) {
                    for (int i = 0; i < n; i++) {
                        if (out[i] == g && g != activeSlot()) {
                            System.arraycopy(out, i + 1, out, i, n - i - 1);
                            out[n - 1] = SLOT_OPENMANET;
                            break outer;
                        }
                    }
                }
            }
        }
        return java.util.Arrays.copyOf(out, n);
    }

    /** A private note on a channel (kept on this phone; moves with the channel on a swap). */
    public String channelNote(int slot) {
        return sp.getString("note" + letter(slot), "");
    }

    public void setChannelNote(int slot, String note) {
        sp.edit().putString("note" + letter(slot), note).commit();
    }

    /** Listened to as well as the one on air, while dual watch (multi-channel listening) is on. */
    public boolean listening(int slot) {
        return sp.getBoolean("listen" + letter(slot), false);
    }

    public void setListening(int slot, boolean on) {
        sp.edit().putBoolean("listen" + letter(slot), on).commit();
    }

    /** Channels page pin: listened channels with their own one-touch PTT on the radio screen. */
    public java.util.List<Integer> pttPins() {
        java.util.List<Integer> out = new java.util.ArrayList<Integer>();
        for (String s : sp.getString("pttPins", "").split(",")) {
            try {
                if (s.length() > 0) out.add(Integer.parseInt(s));
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    public boolean pttPinned(int slot) {
        return pttPins().contains(slot);
    }

    public void setPttPinned(int slot, boolean on) {
        java.util.List<Integer> l = pttPins();
        l.remove(Integer.valueOf(slot));
        if (on) l.add(slot);
        StringBuilder sb = new StringBuilder();
        for (int s : l) sb.append(sb.length() == 0 ? "" : ",").append(s);
        sp.edit().putString("pttPins", sb.toString()).commit();
    }

    /** Broadcast: comma-separated slots that also get what is said on the channel on air ("" = off). */
    public String broadcast() {
        return sp.getString("broadcast", "");
    }

    public void setBroadcast(String slots) {
        sp.edit().putString("broadcast", slots).commit();
    }

    /** Listened to but not played out loud (still saved to Chat when saving is on). */
    public boolean channelMuted(int slot) {
        return sp.getBoolean("mute" + letter(slot), false);
    }

    public void setChannelMuted(int slot, boolean on) {
        sp.edit().putBoolean("mute" + letter(slot), on).commit();
    }

    /**
     * Channels page "Request catch-ups": this channel asks the others for what it missed (every few
     * minutes on air, and on coming back to the app), listen-only ones too. On by default, Public off.
     */
    public boolean channelCatchUp(int slot) {
        return sp.getBoolean("catchUp" + letter(slot), slot != SLOT_PUBLIC && slot != SLOT_OPENMANET && slot != SLOT_CLOUD);
    }

    public void setChannelCatchUp(int slot, boolean on) {
        sp.edit().putBoolean("catchUp" + letter(slot), on).commit();
    }

    /** Swaps two channels' names, notes and listening (the home-screen eyes stay where they are). */
    public void swap(int a, int b) {
        String na = channel(a), nb = channel(b), ta = channelNote(a), tb = channelNote(b);
        boolean la = listening(a), lb = listening(b);
        setChannel(a, nb);
        setChannel(b, na);
        setChannelNote(a, tb);
        setChannelNote(b, ta);
        setListening(a, lb);
        setListening(b, la);
        boolean ma = channelMuted(a), mb = channelMuted(b);
        setChannelMuted(a, mb);
        setChannelMuted(b, ma);
    }

    public int activeSlot() {
        return sp.getInt("activeSlot", SLOT_A);
    }

    public void setActiveSlot(int slot) {
        sp.edit().putInt("activeSlot", slot).commit();
    }

    public int netMode() {
        return sp.getInt("netMode", NET_BROADCAST);
    }

    public int port() {
        return sp.getInt("port", org.communitycomms.app.net.UdpLink.DEFAULT_PORT);
    }

    /** Comma separated host:port list sent to in addition to broadcast/multicast. */
    public String extraPeers() {
        return sp.getString("extraPeers", "");
    }

    /** Hardware key that acts as PTT (USB PTT, headset button, keyboard key). */
    public int pttKey() {
        return sp.getInt("pttKey", KeyEvent.KEYCODE_UNKNOWN);
    }

    /** Network interface to use (e.g. wlan0, tun0, eth0, rndis0); "" = automatic (all). */
    public String netInterface() {
        return sp.getString("netInterface", "");
    }

    public void setNetInterface(String name) {
        sp.edit().putString("netInterface", name).commit();
    }

    public boolean vox() {
        return sp.getBoolean("vox", false);
    }

    /** VOX trigger level in dBFS (-90 … 0). */
    public int voxThresholdDb() {
        return sp.getInt("voxDb", -35);
    }

    public void setVox(boolean on, int db) {
        sp.edit().putBoolean("vox", on).putInt("voxDb", db).commit();
    }

    public boolean latch() {
        return sp.getBoolean("latch", false);
    }

    public void save(String callsign, int netMode, int port, String extraPeers) {
        sp.edit().putString("callsign", callsign).putInt("netMode", netMode)
                .putInt("port", port).putString("extraPeers", extraPeers).commit();
    }

    public void setPttKey(int key) {
        sp.edit().putInt("pttKey", key).commit();
    }

    public void setLatch(boolean on) {
        sp.edit().putBoolean("latch", on).commit();
    }

    public void setCallsign(String c) {
        sp.edit().putString("callsign", c).commit();
    }

    public void setNetwork(int netMode, int port, String extraPeers) {
        sp.edit().putInt("netMode", netMode).putInt("port", port).putString("extraPeers", extraPeers).commit();
    }

    /** Send my position when I start transmitting, and every 30 s while I keep talking (on by default). */
    public boolean locationOnTransmit() {
        return sp.getBoolean("locOnTx", true);
    }

    public void setLocationOnTransmit(boolean on) {
        sp.edit().putBoolean("locOnTx", on).commit();
    }

    /** Acknowledgement mode: reply "ACK ..." to every received message (range testing / debug). Off by default. */
    public boolean autoAck() {
        return sp.getBoolean("autoAck", false);
    }

    public void setAutoAck(boolean on) {
        sp.edit().putBoolean("autoAck", on).commit();
    }

    /** Dual watch: while on A also listen to B (and the other way round). Listen only, never transmits. */
    public boolean dualWatch() {
        return sp.getBoolean("dualWatch", false);
    }

    public boolean dualWatchPlay() {
        return sp.getBoolean("dualWatchPlay", true);
    }

    public boolean dualWatchSave() {
        return sp.getBoolean("dualWatchSave", true);
    }

    /** Stereo dual watch: A in the left ear, B in the right (needs headphones); off = quieter mode. */
    public boolean dualWatchStereo() {
        return sp.getBoolean("dualWatchStereo", false);
    }

    public void setDualWatch(boolean on, boolean play, boolean save) {
        sp.edit().putBoolean("dualWatch", on).putBoolean("dualWatchPlay", play).putBoolean("dualWatchSave", save).commit();
    }

    /**
     * Channels listened to alongside the one on air (dual watch on): every channel ticked Listen
     * (A–H, Public), never the one on air or one without a name. None ticked: the other of A/B, as
     * dual watch always did. Empty when dual watch is off or the channel on air is OpenMANET*.
     */
    public java.util.List<Integer> watchSlots(int main) {
        java.util.List<Integer> out = new java.util.ArrayList<Integer>();
        if (!dualWatch() || main == SLOT_OPENMANET || walkie()) return out; // Walkie: one channel, no Public or Cloud
        boolean any = false;
        for (int s : order()) {
            if (s == SLOT_OPENMANET || !listening(s) || (isExtra(s) && !extrasOn()) || (s == SLOT_CLOUD && !cloudSet())) continue;
            any = true;
            if (s != main && channel(s).length() > 0 && !channel(s).equals(channel(main))) out.add(s);
        }
        if (!any) {
            int d = main == SLOT_A ? SLOT_B : SLOT_A;
            if (d != main && channel(d).length() > 0 && !channel(d).equals(channel(main))) out.add(d);
        }
        return out;
    }

    /** Dual watch while talking on OM/TAK: the YCC channels ticked Listen (or the A/B default). */
    public java.util.List<Integer> watchSlotsBesideOmTak() {
        java.util.List<Integer> out = new java.util.ArrayList<Integer>();
        if (walkie()) { // Walkie in TAK mode: the group's channel A as well (positions and chat), when it has one
            if (channel(SLOT_A).length() > 0) out.add(SLOT_A);
            return out;
        }
        if (!dualWatch()) return out;
        for (int s : order()) {
            if (s == SLOT_OPENMANET || !listening(s) || (isExtra(s) && !extrasOn()) || (s == SLOT_CLOUD && !cloudSet())) continue;
            if (channel(s).length() > 0) out.add(s);
        }
        return out;
    }

    /** Dual watch while on a YCC channel: also listen to the OM/TAK talk group (ticked Listen on its row). */
    public boolean listenOmTak() {
        return dualWatch() && showOpenManet() && listening(SLOT_OPENMANET) && !walkie();
    }

    public void setDualWatchStereo(boolean on) {
        sp.edit().putBoolean("dualWatchStereo", on).commit();
    }

    /** Radio audio and mic through a connected Bluetooth headset (SCO), on by default. */
    public boolean btHeadset() {
        return sp.getBoolean("btHeadset", true);
    }

    public void setBtHeadset(boolean on) {
        sp.edit().putBoolean("btHeadset", on).commit();
    }

    /** Address of the Bluetooth (BLE) PTT button, or "". */
    public String btButton() {
        return sp.getString("btButton", "");
    }

    public String btButtonName() {
        return sp.getString("btButtonName", "");
    }

    public void setBtButton(String address, String name) {
        sp.edit().putString("btButton", address).putString("btButtonName", name).commit();
    }

    /** Audio screen: boost on what is heard and mic level, in percent (100 = unchanged). */
    public int rxGainPct() {
        return sp.getInt("rxGainPct", 100);
    }

    public int micGainPct() {
        return sp.getInt("micGainPct", 100);
    }

    public void setGains(int rxPct, int micPct) {
        sp.edit().putInt("rxGainPct", rxPct).putInt("micGainPct", micPct).commit();
        org.communitycomms.app.audio.AudioLevels.rxGain = rxPct / 100f;
        org.communitycomms.app.audio.AudioLevels.micGain = micPct / 100f;
    }

    /** Call button on the home screen, and ringing when someone calls. On by default. */
    /** A call not acknowledged: remind every 5 minutes. On by default. */
    public boolean callReminder() {
        return sp.getBoolean("callReminder", true);
    }

    public void setCallReminder(boolean on) {
        sp.edit().putBoolean("callReminder", on).commit();
    }

    /**
     * Specialised menus (Settings > Advanced and Region features), all off by default and settable by a setup QR
     * code ("menus": the keys to turn on). Most people never need these.
     */
    public static final String[] MENU_KEYS = {"array", "report", "tasks", "nomad", "vicemergency", "trains", "stopnames", "artc", "atak", "cast", "calendar", "relayadmin", "bluetti", "trex",
            "cloud", "openmanet", "streams", "meshctl", "testaudio", "echotest", "meshmap", "browser"};
    public static final String[] MENU_LABELS = {"Channel array", "Report to leaders", "Tasks and notes", "Project NOMAD",
            "VicEmergency alerts on the map", "Melbourne trains preset (in Trains on the map)", "Load station names button (live trains)", "ARTC rail network on the map", "TAK items in the map menu (map files, export, map source)", "Cast screen to TV (Google TV, Chromecast)", "Calendar and notes (mine, team, both; notes with pictures)",
            "Relay admin (add and remove the Cloud Server's sites, remotes and cloud groups; needs its admin key)",
            "Battery power (read-only: Bluetti, Tesla Powerwall 2, Anker SOLIX*, EcoFlow*; battery and power shared on the channel; * untested)",
            "T.REX Arms Topo Map (offline topo map: Layer choice, Data import and layers, sharing through the cache server)",
            "Cloud group (a community channel like Public with its own Cloud Server)",
            "OpenMANET / TAK Vx talk group and OpenMANET node menus (not encrypted)",
            "Internet audio (radio streams in the menu)",
            "Mesh controller (change every OpenMANET node's HaLow channel, mesh name and password; needs the nodes' login)",
            "Play audio to channel (a radio stream or audio files sent as live voice, for testing the mesh)",
            "Echo Test (this phone answers test calls with a link report and plays them back)",
            "Map mesh and Mapping walk (coverage map from a fixed station; live link status while walking)",
            "Browser screen (view-only web page of the map or commander screen for a car's browser on this network)"};
    /** Mesh testing tools (Settings > Advanced and Region features > Mesh testing). */
    public static final String[] FEATURES_MESHTEST = {"testaudio", "echotest", "meshmap"};

    /** Advanced and Region features, grouped (all keys are in MENU_KEYS; all off by default). */
    public static final String[] FEATURES_ADVANCED = {"array", "report", "tasks", "calendar", "bluetti", "cast", "browser", "relayadmin", "cloud", "trex"};
    public static final String[] FEATURES_REGION = {"vicemergency", "trains", "stopnames", "artc"};
    public static final String[] FEATURES_MORE = {"nomad", "atak", "streams"};
    /** Shown in their own group (were under More…, where the Mesh controller was easy to lose). */
    public static final String[] FEATURES_OPENMANET = {"openmanet", "meshctl"};

    public static String menuLabel(String key) {
        int i = java.util.Arrays.asList(MENU_KEYS).indexOf(key);
        return i < 0 ? key : MENU_LABELS[i];
    }

    /** Is this Advanced or Region feature on? ("openmanet" and "streams" are the older settings of the same name.) */
    public boolean menuOn(String key) {
        if ("openmanet".equals(key)) return showOpenManet();
        if ("streams".equals(key)) return streamsEnabled();
        return sp.getBoolean("menu_" + key, false);
    }

    public void setMenuOn(String key, boolean on) {
        if ("openmanet".equals(key)) {
            sp.edit().putBoolean("showOpenManet", on).commit();
            if (on) burstOffFor("OpenMANET");
        }
        else if ("streams".equals(key)) setStreamsEnabled(on);
        else sp.edit().putBoolean("menu_" + key, on).commit();
    }

    /** The Cloud group shows on the Channels and Keys pages: the feature is on, or a group is already set. */
    public boolean cloudFeature() {
        return menuOn("cloud") || cloudSet();
    }

    /** The menus turned on, comma separated (for a setup QR code). */
    public String menusOn() {
        StringBuilder b = new StringBuilder();
        for (String k : MENU_KEYS) if (menuOn(k)) b.append(b.length() > 0 ? "," : "").append(k);
        return b.toString();
    }

    /** Turns on the menus listed (comma separated); unknown keys are ignored. */
    public void turnOnMenus(String list) {
        for (String k : list.split(",")) {
            k = k.trim();
            if (java.util.Arrays.asList(MENU_KEYS).contains(k)) setMenuOn(k, true);
        }
    }

    /** Offline directions: no automatic new route when off it (Route… > work out a new route). On by default. */
    public boolean navNoReroute() {
        return sp.getBoolean("navNoReroute", true);
    }

    public void setNavNoReroute(boolean on) {
        sp.edit().putBoolean("navNoReroute", on).commit();
    }

    /** Offline directions: a warning sound (and spoken words) more than 500 m off the route. On by default. */
    public boolean offRouteAlert() {
        return sp.getBoolean("offRouteAlert", true);
    }

    public void setOffRouteAlert(boolean on) {
        sp.edit().putBoolean("offRouteAlert", on).commit();
    }

    /** ...and a chat message to the channel too. Off by default (private). */
    public boolean offRouteChannel() {
        return sp.getBoolean("offRouteChannel", false);
    }

    public void setOffRouteChannel(boolean on) {
        sp.edit().putBoolean("offRouteChannel", on).commit();
    }

    public boolean callEnabled() {
        return sp.getBoolean("callEnabled", true);
    }

    public void setCallEnabled(boolean on) {
        sp.edit().putBoolean("callEnabled", on).commit();
    }

    /** During a private call, channel voice plays quietly (true) instead of being muted and saved to Chat (default). */
    public boolean privateCallQuiet() {
        return sp.getBoolean("privateCallQuiet", false);
    }

    public void setPrivateCallQuiet(boolean on) {
        sp.edit().putBoolean("privateCallQuiet", on).commit();
    }

    /** Radio silent: receive only, nothing is sent. Survives restarts so a silent phone stays silent. */
    public boolean radioSilent() {
        return sp.getBoolean("radioSilent", false);
    }

    public void setRadioSilent(boolean on) {
        sp.edit().putBoolean("radioSilent", on).commit();
        RadioEngine.radioSilent = on;
    }

    /** Ring (loudly) when someone presses Call on the channel. On by default. */
    public boolean ringOnCall() {
        return sp.getBoolean("ringOnCall", true);
    }

    public void setRingOnCall(boolean on) {
        sp.edit().putBoolean("ringOnCall", on).commit();
    }

    /** Home screen style: false = radio (big PTT), true = map with a smaller PTT. */
    public boolean homeMap() {
        return sp.getBoolean("homeMap", true); // map home by default (phones set up before keep theirs: migrateUiReorg)
    }

    public void setHomeMap(boolean on) {
        sp.edit().putBoolean("homeMap", on).commit();
    }

    /** What the app opens into: HOME_SCREEN (the radio or map home), the full map, or TV mode. */
    public static final int HOME_SCREEN = 0, HOME_FULL_MAP = 2, HOME_TV = 3;

    public int homeStart() {
        return sp.getInt("homeStart", HOME_SCREEN);
    }

    public void setHomeStart(int v) {
        sp.edit().putInt("homeStart", v).commit();
    }

    /** Screen orientation for every screen: 0 auto, 1 portrait, 2 landscape. */
    public int orientation() {
        return sp.getInt("orientation", 0);
    }

    public void setOrientation(int v) {
        sp.edit().putInt("orientation", v).commit();
    }

    /** Invert screen: upside down (the reverse of portrait or landscape), whatever the orientation choice. */
    public boolean invertScreen() {
        return sp.getBoolean("invertScreen", false);
    }

    public void setInvertScreen(boolean on) {
        sp.edit().putBoolean("invertScreen", on).commit();
    }

    /** Speak a short announcement when someone else's POI arrives (on by default). */
    public boolean announcePoi() {
        return sp.getBoolean("announcePoi", true);
    }

    public void setAnnouncePoi(boolean on) {
        sp.edit().putBoolean("announcePoi", on).commit();
    }

    /** Main-screen lock: channel select, join/leave and settings are blocked until a long press. */
    public boolean locked() {
        return sp.getBoolean("uiLocked", false);
    }

    public void setLocked(boolean on) {
        sp.edit().putBoolean("uiLocked", on).commit();
    }

    /** Catch-up sync: exchange "who sent what, when" every Z minutes, covering the last Y minutes. */
    /** Team cache file on the LAN storage (msg/FileCache), on by default. */
    public boolean teamCacheFile() {
        return sp.getBoolean("teamCacheFile", true);
    }

    /** Team cache: "Ask team phones to upload my messages" (this phone says it does not upload its own). */
    public boolean teamCacheAsk() {
        return sp.getBoolean("teamCacheAsk", false);
    }

    public void setTeamCacheAsk(boolean on) {
        sp.edit().putBoolean("teamCacheAsk", on).commit();
    }

    public void setTeamCacheFile(boolean on) {
        sp.edit().putBoolean("teamCacheFile", on).commit();
    }

    /** Team cache: days kept in the file (positions at most 24 h). */
    public static final int[] TEAM_CACHE_DAYS = {1, 2, 3, 7, 14, 30};

    public int teamCacheDays() {
        int d = sp.getInt("teamCacheDays", 7);
        return d < 1 ? 1 : Math.min(30, d);
    }

    public void setTeamCacheDays(int d) {
        sp.edit().putInt("teamCacheDays", d).commit();
    }

    /** What goes in the team cache: "msgs" (messages, reports, map points), "locs", "cot" (TAK markers and positions), "voice". */
    public boolean teamCacheType(String t) {
        return sp.getBoolean("teamCache_" + t, !"voice".equals(t));
    }

    public void setTeamCacheType(String t, boolean on) {
        sp.edit().putBoolean("teamCache_" + t, on).commit();
    }

    public boolean catchUp() {
        return sp.getBoolean("catchUp", true);
    }

    public int catchUpEveryMin() {
        return sp.getInt("catchUpEvery", 5);
    }

    public int catchUpWindowMin() {
        return sp.getInt("catchUpWindow", 30);
    }

    public void setCatchUp(boolean on, int everyMin, int windowMin) {
        sp.edit().putBoolean("catchUp", on).putInt("catchUpEvery", Math.max(1, everyMin))
                .putInt("catchUpWindow", Math.max(1, windowMin)).commit();
    }

    /** Lost-device protection: two wrong PIN entries erase all of this app's data. Off by default. */
    // ---- start-up rejoin, status (away / stealth), gunshot alert*, permissions ----

    /** On app start, go back on the channel the phone was on (A/B stays main with dual watch). On by default. */
    public boolean rejoinOnStart() {
        return sp.getBoolean("rejoinOnStart", true);
    }

    public void setRejoinOnStart(boolean on) {
        sp.edit().putBoolean("rejoinOnStart", on).commit();
    }

    /** Save every transmission heard and sent to Chat as audio, even when Available. Off by default. */
    /** Coming back to the app after being away asks the others at once for what was missed (on by default). */
    public boolean requestMissedWhenAway() {
        return sp.getBoolean("requestMissed", true);
    }

    /** Commander view: offer to resend to someone back after being offline (10 s pop-up; on by default). */
    public boolean offerMissed() {
        return sp.getBoolean("offerMissed", true);
    }

    public void setOfferMissed(boolean on) {
        sp.edit().putBoolean("offerMissed", on).commit();
    }

    public void setRequestMissedWhenAway(boolean on) {
        sp.edit().putBoolean("requestMissed", on).commit();
    }

    /** Received bursts wait this long (s) for a clear channel; 0 = play at once. */
    public int burstWaitSec() {
        return sp.getInt("burstWait", 60);
    }

    public void setBurstWaitSec(int s) {
        sp.edit().putInt("burstWait", Math.max(0, s)).commit();
    }

    /** Audio page: clean up received bursts (less background noise, quiet ones turned up). Off by default. */
    public boolean burstCleanup() {
        return sp.getBoolean("burstCleanup", false);
    }

    public void setBurstCleanup(boolean on) {
        sp.edit().putBoolean("burstCleanup", on).commit();
    }

    public boolean burstWaitTone() {
        return sp.getBoolean("burstWaitTone", true);
    }

    public void setBurstWaitTone(boolean on) {
        sp.edit().putBoolean("burstWaitTone", on).commit();
    }

    /** A "Radio silent" tick for any screen (Channels page, Data / files): the same switch as Settings. */
    public static android.widget.CheckBox radioSilentBox(final android.content.Context c) {
        final Prefs p = new Prefs(c);
        final android.widget.CheckBox b = new android.widget.CheckBox(c);
        b.setText("Radio silent (receive only): nothing is sent, not voice, messages, positions or acks");
        b.setChecked(p.radioSilent());
        b.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton bt, boolean on) {
                p.setRadioSilent(on);
                RadioEngine.radioSilent = on;
                android.widget.Toast.makeText(c, on ? "Radio silent: receive only" : "Radio silent off: transmitting again",
                        android.widget.Toast.LENGTH_SHORT).show();
            }
        });
        return b;
    }

    public boolean swapLeftRight() {
        return sp.getBoolean("swapLR", false);
    }

    public void setSwapLeftRight(boolean on) {
        sp.edit().putBoolean("swapLR", on).commit();
    }

    public boolean recordAllVoice() {
        // Walkie mode keeps every call, so phones that missed it (spotty link, relay) can catch up on the recording.
        return walkie() || sp.getBoolean("recordAllVoice", false);
    }

    public void setRecordAllVoice(boolean on) {
        sp.edit().putBoolean("recordAllVoice", on).commit();
    }

    /**
     * Black screen button on the home screen. On by default for new installs (phones set up before keep theirs:
     * migrateUiReorg); a red dot shows on it until the black screen warning or settings have been seen once.
     */
    public boolean blackScreenButton() {
        return sp.getBoolean("blackScreenButton", true);
    }

    public void setBlackScreenButton(boolean on) {
        sp.edit().putBoolean("blackScreenButton", on).commit();
    }

    /**
     * The person has gone through the black screen settings or its warning once (the setup question, Shortcuts >
     * Black screen, or the Settings rows). Until then a red dot shows on the black screen button, the Shortcuts icon
     * and the Black screen row. A setup QR code or a ready-made APK setting the values does not count.
     * Phones from before this setting count as accepted if they answered the setup question with a black screen.
     */
    public boolean blackAccepted() {
        if (!sp.contains("blackAccepted")) {
            boolean old = sp.getBoolean("blackPromptShown", false) && (blackScreenButton() || blackAfterSec() > 0);
            sp.edit().putBoolean("blackAccepted", old).commit();
            return old;
        }
        return sp.getBoolean("blackAccepted", false);
    }

    public void setBlackAccepted() {
        sp.edit().putBoolean("blackAccepted", true).commit();
    }

    /** Team or group name, shown before the callsign on air: channel, group, individual. */
    public String teamName() {
        return sp.getString("teamName", "").trim();
    }

    public void setTeamName(String s) {
        sp.edit().putString("teamName", s == null ? "" : s.trim()).commit();
    }

    /** The name heard on air. */
    public String airName() {
        return teamName().length() > 0 ? teamName() + " " + callsign() : callsign();
    }

    /** The approved code from leaders, for Report to leaders. */
    public String reportCode() {
        return sp.getString("reportCode", "");
    }

    public void setReportCode(String s) {
        sp.edit().putString("reportCode", s == null ? "" : s.trim()).commit();
    }

    // ---- Settings > Power and batteries ----

    public int powerMode() {
        return sp.getInt("powerMode", PowerMode.NORMAL);
    }

    public void setPowerMode(int m) {
        sp.edit().putInt("powerMode", m).commit();
    }

    public boolean gpsFullOnCharge() {
        return sp.getBoolean("gpsFullOnCharge", false);
    }

    public void setGpsFullOnCharge(boolean on) {
        sp.edit().putBoolean("gpsFullOnCharge", on).commit();
    }

    /** Battery percent at which to ask about Power saver; 0 = never. */
    public int powerAskSaver() {
        return sp.getInt("powerAskSaver", 20);
    }

    public void setPowerAskSaver(int pct) {
        sp.edit().putInt("powerAskSaver", pct).commit();
    }

    /** Longest sleep between check-ins (Ultra low and later Away / burst windows), 1 to 60 minutes. */
    public int maxSleepMin() {
        return Math.max(1, Math.min(60, sp.getInt("maxSleepMin", 5)));
    }

    public void setMaxSleepMin(int min) {
        sp.edit().putInt("maxSleepMin", Math.max(1, Math.min(60, min))).commit();
    }

    /** Power and sleep: GPS rests while the phone lies still with the screen off (on by default). */
    public boolean gpsRest() {
        return sp.getBoolean("gpsRest", true);
    }

    public void setGpsRest(boolean on) {
        sp.edit().putBoolean("gpsRest", on).commit();
    }

    /** Power and sleep > Deep sleep (experimental, off by default): CPU sleeps between packets when quiet. */
    public boolean deepSleep() {
        return sp.getBoolean("deepSleep", false);
    }

    public void setDeepSleep(boolean on) {
        sp.edit().putBoolean("deepSleep", on).commit();
    }

    /** Power and sleep > I'm on mains power (anchor): stays awake and holds what sleepers miss. */
    public boolean anchor() {
        return sp.getBoolean("anchor", false);
    }

    public void setAnchor(boolean on) {
        sp.edit().putBoolean("anchor", on).commit();
    }

    /** Radio silence check-in windows: about every N minutes (0 = off). */
    public int silencePeriodMin() {
        return sp.getInt("silencePeriodMin", 0);
    }

    public void setSilencePeriodMin(int m) {
        sp.edit().putInt("silencePeriodMin", m).commit();
    }

    /** How long each check-in window stays open, minutes. */
    public int silenceLenMin() {
        return Math.max(2, Math.min(30, sp.getInt("silenceLenMin", 5)));
    }

    public void setSilenceLenMin(int m) {
        sp.edit().putInt("silenceLenMin", m).commit();
    }

    /** Burst sleep windows when everyone on the channel is in burst mode (on by default). */
    public boolean burstSleep() {
        return sp.getBoolean("burstSleep", true);
    }

    public void setBurstSleep(boolean on) {
        sp.edit().putBoolean("burstSleep", on).commit();
    }

    /** Mission mode: on until this time (ms), 0 = off. */
    public long missionUntil() {
        return sp.getLong("missionUntil", 0);
    }

    public void setMissionUntil(long ms) {
        sp.edit().putLong("missionUntil", ms).commit();
    }

    /** Battery percent at which to ask about Ultra low; 0 = never. */
    public int powerAskUltra() {
        return sp.getInt("powerAskUltra", 10);
    }

    public void setPowerAskUltra(int pct) {
        sp.edit().putInt("powerAskUltra", pct).commit();
    }

    /** The lowest level asked about since the battery was last above it, so each is asked once. */
    public int powerAsked() {
        return sp.getInt("powerAsked", 0);
    }

    public void setPowerAsked(int level) {
        sp.edit().putInt("powerAsked", level).commit();
    }

    /** Black screen: comes back on for an incoming call or voice, then goes black again. On by default, never in stealth. */
    public boolean blackWake() {
        return sp.getBoolean("blackWake", true);
    }

    public void setBlackWake(boolean on) {
        sp.edit().putBoolean("blackWake", on).commit();
    }

    /** Set by Exit while on air: the slots then, main first, so the next start can ask before reconnecting. */
    public String exitSlots() {
        return sp.getString("exitSlots", "");
    }

    public void setExitSlots(String s) {
        sp.edit().putString("exitSlots", s).commit();
    }

    /** The network last asked about for remote: "home", or a WiFi name. Asked once for each change. */
    public String remoteNetSeen() {
        return sp.getString("remoteNetSeen", "");
    }

    public void setRemoteNetSeen(String s) {
        sp.edit().putString("remoteNetSeen", s).commit();
    }

    public boolean blackoutLegacy() {
        return sp.getBoolean("blackoutLegacy", android.os.Build.VERSION.SDK_INT < 26); // see LightDiscipline.legacyBlackout
    }

    public void setBlackoutLegacy(boolean on) {
        sp.edit().putBoolean("blackoutLegacy", on).commit();
    }

    // ---- automatic key rotation: the channel key changes every hour or day by itself ----

    public static final int ROTATE_OFF = 0, ROTATE_HOURLY = 1, ROTATE_DAILY = 2;

    public int keyRotation() {
        return sp.getInt("keyRotation", ROTATE_OFF);
    }

    public void setKeyRotation(int r) {
        sp.edit().putInt("keyRotation", r).commit();
    }

    /** The current period number (UTC hours or days since 1970), or -1 when rotation is off. */
    public static long rotationPeriod(int mode, long now) {
        if (mode == ROTATE_HOURLY) return now / 3600000L;
        if (mode == ROTATE_DAILY) return now / 86400000L;
        return -1;
    }

    /** Milliseconds until the key next changes (or -1). */
    public static long msToNextRotation(int mode, long now) {
        long len = mode == ROTATE_HOURLY ? 3600000L : mode == ROTATE_DAILY ? 86400000L : 0;
        return len == 0 ? -1 : len - now % len;
    }

    /**
     * The channel name actually used: with rotation on, the name plus the period, so the key changes
     * every hour / day (UTC) for everyone with the same setting. The Public key never rotates.
     */
    public String effectiveChannel(String name) {
        if (name.startsWith(ChannelArray.TEAM_PREFIX)) return name; // team keys never rotate
        int m = keyRotation();
        if (m == ROTATE_OFF || name.length() == 0 || name.trim().equals(publicKey().trim())) return name;
        if (cloudSet() && name.trim().equals(cloudKey().trim())) return name; // the cloud group key never rotates
        return name + "|" + (m == ROTATE_HOURLY ? "h" : "d") + rotationPeriod(m, System.currentTimeMillis());
    }

    /** The map icon others see this phone as (e.g. an ambulance), -1 = a plain dot. */
    public int myIcon() {
        return sp.getInt("myIcon", -1);
    }

    public void setMyIcon(int icon) {
        sp.edit().putInt("myIcon", icon).commit();
        RadioEngine.myIcon = icon;
    }

    /** A short beep at the start of each PTT transmission, so listeners know a call is coming. Off by default. */
    public boolean startTone() {
        return sp.getBoolean("startTone", false);
    }

    public void setStartTone(boolean on) {
        sp.edit().putBoolean("startTone", on).commit();
        RadioEngine.startTone = on;
    }

    /** Home screen goes to black screen after this many seconds without a touch; 0 = never. */
    public int blackAfterSec() {
        return sp.getInt("blackAfterSec", 0);
    }

    public void setBlackAfterSec(int s) {
        sp.edit().putInt("blackAfterSec", Math.max(0, s)).commit();
    }

    /** OM/TAK settings: markers shared in TAK become YCC map points (on by default). */
    public boolean takMarkers() {
        return sp.getBoolean("takMarkers", true);
    }

    /** OM/TAK settings: YCC's map points go to TAK as markers (off by default: not encrypted). */
    public boolean yccPoisToTak() {
        return sp.getBoolean("yccPoisToTak", false);
    }

    /** Keep the screen awake: ScreenAwake.OFF (default), BLACK or LIT. */
    public int screenAwake() {
        return sp.getInt("screenAwake", 0);
    }

    public void setScreenAwake(int m) {
        sp.edit().putInt("screenAwake", m).commit();
    }

    // ---- app mode: the full radio, a simple activity mode, or the wall intercom ----

    public static final int MODE_ADVANCED = 0, MODE_INTERCOM = 1, MODE_SCOUTS = 2, MODE_STAFF = 3, MODE_4WD = 4,
            MODE_CONVOY = 5, MODE_CAMPING = 6, MODE_GENERAL = 7;
    /** Walkie mode: the simplest, one page (map, a big round PTT and four tiles), one channel. */
    public static final int MODE_WALKIE = 8;
    public static final String[] MODE_NAMES = {"Advanced (full radio, DRYAD, maps)", "Intercom (wall-mounted, rooms)",
            "Scouts", "Staff", "4WDing", "Friends convoy", "Caravan / camping", "General (simple)",
            "Walkie (simplest: one page, one channel)"};
    /** The order the modes are offered in, simplest first: Walkie, the Simple group types, Advanced, then Intercom. */
    public static final int[] MODE_ORDER = {MODE_WALKIE, MODE_GENERAL, MODE_SCOUTS, MODE_STAFF, MODE_4WD, MODE_CONVOY,
            MODE_CAMPING, MODE_ADVANCED, MODE_INTERCOM};

    /** MODE_NAMES in MODE_ORDER (for a list of choices); the chosen row's mode is MODE_ORDER[row]. */
    public static String[] modeNamesInOrder() {
        String[] out = new String[MODE_ORDER.length];
        for (int i = 0; i < out.length; i++) out[i] = MODE_NAMES[MODE_ORDER[i]];
        return out;
    }

    /** The row of a mode in MODE_ORDER. */
    public static int modeRow(int mode) {
        for (int i = 0; i < MODE_ORDER.length; i++) if (MODE_ORDER[i] == mode) return i;
        return 0;
    }
    /** The quick button profile each simple group type starts with. */
    public static int profileForMode(int m) {
        switch (m) {
            case MODE_SCOUTS: return org.communitycomms.app.geo.QuickProfiles.SCOUTS;
            case MODE_STAFF: return org.communitycomms.app.geo.QuickProfiles.STAFF;
            case MODE_4WD: return org.communitycomms.app.geo.QuickProfiles.FOURWD;
            case MODE_CONVOY: return org.communitycomms.app.geo.QuickProfiles.CONVOY;
            case MODE_CAMPING: return org.communitycomms.app.geo.QuickProfiles.CAMPING;
            case MODE_INTERCOM: return org.communitycomms.app.geo.QuickProfiles.FRIENDS;
            default: return org.communitycomms.app.geo.QuickProfiles.GENERAL;
        }
    }

    public int appMode() {
        int m = sp.getInt("appMode", MODE_ADVANCED);
        return m >= 0 && m < MODE_NAMES.length ? m : MODE_ADVANCED;
    }

    public void setAppMode(int m) {
        SharedPreferences.Editor e = sp.edit().putInt("appMode", m);
        if (m >= MODE_SCOUTS && m <= MODE_GENERAL) e.putInt("lastSimpleMode", m);
        e.commit();
    }

    /** Simple modes: no DRYAD, Pigpen or OpenMANET; a private key (channel A) and the public key. Not Walkie. */
    public boolean simple() {
        int m = appMode();
        return m >= MODE_SCOUTS && m <= MODE_GENERAL;
    }

    // ---- Walkie mode ----

    /** Walkie mode: the one-page home (WalkieActivity) on one channel. */
    public boolean walkie() {
        return appMode() == MODE_WALKIE;
    }

    /** Walkie mode in TAK mode: talks on the OpenMANET / TAK Vx talk group instead of channel A. */
    public boolean walkieTak() {
        return sp.getBoolean("walkieTak", false);
    }

    public void setWalkieTak(boolean on) {
        sp.edit().putBoolean("walkieTak", on).commit();
    }

    /** The channel Walkie mode talks on: channel A, or the OM/TAK talk group in TAK mode. */
    public int walkieSlot() {
        return walkieTak() ? SLOT_OPENMANET : SLOT_A;
    }

    /** Optional PIN for Walkie mode's "Advanced modes…" link (set by a setup QR code or Walkie settings), "" = none. */
    public String walkiePin() {
        return sp.getString("walkiePin", "");
    }

    public void setWalkiePin(String pin) {
        sp.edit().putString("walkiePin", pin == null ? "" : pin.trim()).commit();
    }

    /** Walkie mode's map turns with the phone (Compass up) instead of North up. */
    public boolean walkieCompassUp() {
        return sp.getBoolean("walkieCompassUp", false);
    }

    public void setWalkieCompassUp(boolean on) {
        sp.edit().putBoolean("walkieCompassUp", on).commit();
    }

    /** Walkie mode's big round on-screen PTT (on by default; off leaves hardware, Bluetooth and floating PTT). */
    public boolean walkieOnScreenPtt() {
        return sp.getBoolean("walkiePtt", true);
    }

    public void setWalkieOnScreenPtt(boolean on) {
        sp.edit().putBoolean("walkiePtt", on).commit();
    }

    /** Conference call (splits the big PTT): on by default in Walkie, off by default in Simple and Advanced. */
    public boolean conferenceOn() {
        return walkie() ? sp.getBoolean("confWalkie", true) : sp.getBoolean("confOther", false);
    }

    public void setConferenceOn(boolean on) {
        sp.edit().putBoolean(walkie() ? "confWalkie" : "confOther", on).commit();
    }

    /** Walkie's PTT panel shrunk to a small PTT and status box (the arrow), kept across restarts. */
    public boolean walkieCollapsed() {
        return sp.getBoolean("walkieCollapsed", false);
    }

    public void setWalkieCollapsed(boolean on) {
        sp.edit().putBoolean("walkieCollapsed", on).commit();
    }

    /** Walkie, tap to start / tap to end: talking stops by itself after this many seconds (safety). */
    public int walkieTxLimitSec() {
        return sp.getInt("walkieTxLimit", 60);
    }

    public void setWalkieTxLimitSec(int s) {
        sp.edit().putInt("walkieTxLimit", s).commit();
    }

    /** Walkie mode's destination {lat, lon}, or null when none is set. */
    public double[] destination() {
        String s = sp.getString("walkieDest", "");
        String[] f = s.split(",");
        if (f.length != 2) return null;
        try {
            return new double[]{Double.parseDouble(f[0]), Double.parseDouble(f[1])};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public String destName() {
        String n = sp.getString("walkieDestName", "");
        return n.length() > 0 ? n : "Destination";
    }

    /** null clears it. */
    public void setDestination(double[] latLon, String name) {
        sp.edit().putString("walkieDest", latLon == null ? "" : latLon[0] + "," + latLon[1])
                .putString("walkieDestName", name == null ? "" : name).commit();
    }

    /** Add POI picker: favourite icons (long-press) and the most recently used, as comma separated icon numbers. */
    public java.util.List<Integer> poiIcons(String key) {
        java.util.List<Integer> out = new java.util.ArrayList<Integer>();
        for (String s : sp.getString(key, "").split(",")) {
            try {
                if (s.length() > 0 && !out.contains(Integer.parseInt(s))) out.add(Integer.parseInt(s));
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    public void setPoiIcons(String key, java.util.List<Integer> icons) {
        StringBuilder b = new StringBuilder();
        for (int i : icons) b.append(b.length() > 0 ? "," : "").append(i);
        sp.edit().putString(key, b.toString()).commit();
    }

    // ---- intercom ----

    /** Rooms (callsigns) on the intercom screen, one per line. */
    public String intercomRooms() {
        return sp.getString("intercomRooms", "");
    }

    public void setIntercomRooms(String s) {
        sp.edit().putString("intercomRooms", s == null ? "" : s).commit();
    }

    /** Intercom screen goes black after 60 s without a touch (on by default; long-press Blackout to switch). */
    public boolean intercomAutoBlack() {
        return sp.getBoolean("intercomAutoBlack", true);
    }

    public void setIntercomAutoBlack(boolean on) {
        sp.edit().putBoolean("intercomAutoBlack", on).commit();
    }

    /** Gate / door camera for the intercom: an MJPEG or snapshot URL, "" = none. */
    public String intercomCamera() {
        return sp.getString("intercomCamera", "");
    }

    public void setIntercomCamera(String s) {
        sp.edit().putString("intercomCamera", s == null ? "" : s.trim()).commit();
    }

    // ---- 4WD ----

    public boolean crashDetect() {
        return sp.getBoolean("crashDetect", appMode() == MODE_4WD);
    }

    public void setCrashDetect(boolean on) {
        sp.edit().putBoolean("crashDetect", on).commit();
    }

    /** Alert when someone on the channel drops off (not heard for 2 minutes). */
    public boolean dropAlert() {
        return sp.getBoolean("dropAlert", appMode() == MODE_4WD || appMode() == MODE_CONVOY);
    }

    public void setDropAlert(boolean on) {
        sp.edit().putBoolean("dropAlert", on).commit();
    }

    // ---- internet audio streams ----

    /** Radio streams over the internet in the menu. Off by default: the app is offline unless asked. */
    public boolean streamsEnabled() {
        return sp.getBoolean("streamsEnabled", false);
    }

    public void setStreamsEnabled(boolean on) {
        sp.edit().putBoolean("streamsEnabled", on).commit();
    }

    /** One per line: "name|url". */
    public String streams() {
        return sp.getString("streams", "");
    }

    public void setStreams(String s) {
        sp.edit().putString("streams", s == null ? "" : s).commit();
    }

    /**
     * Radio silent support: others on the channel may be radio silent (they never acknowledge or
     * show up as online), so no "transmission failed" warnings and no red 0-contacts button.
     */
    public boolean silentListeners() {
        return sp.getBoolean("silentListeners", false);
    }

    public void setSilentListeners(boolean on) {
        sp.edit().putBoolean("silentListeners", on).commit();
    }

    // ---- burst voice (record, then send as a file) ----

    /** The Settings tick (new installs start with it on: the setup wizard writes it). */
    public boolean burstVoice() {
        return sp.getBoolean("burstVoice", false);
    }

    /** Whether PTT records bursts now: the tick, except while this phone is in Mission mode (live voice). */
    public boolean burstNow() {
        return burstVoice() && !PowerMode.missionMine();
    }

    public boolean hasBurstChoice() {
        return sp.contains("burstVoice");
    }

    /** Burst mode can't be on with TAK compatibility or OpenMANET (they need live voice). */
    public boolean burstBlocked() {
        return sp.getBoolean("atakOn", false) || showOpenManet();
    }

    /** Burst voice on or off; on is refused (stays off) while TAK or OpenMANET is on. */
    public void setBurstVoice(boolean on) {
        sp.edit().putBoolean("burstVoice", on && !burstBlocked()).commit();
    }

    /** TAK compatibility or OpenMANET was just turned on: burst mode goes off, with a short note. */
    public void burstOffFor(String what) {
        if (!burstVoice()) return;
        sp.edit().putBoolean("burstVoice", false).commit();
        try {
            android.widget.Toast.makeText(ctx, "Burst mode turned off for " + what + " (it needs live voice)", android.widget.Toast.LENGTH_LONG).show();
        } catch (RuntimeException ignored) { // not on the main thread
        }
    }

    /** 0 smallest … 3 clearest (BurstVoice.QUALITY_NAMES). */
    public int burstQuality() {
        return sp.getInt("burstQuality", 1);
    }

    public void setBurstQuality(int q) {
        sp.edit().putInt("burstQuality", q).commit();
    }

    // ---- tunnel comms (internet link to a relay phone or tablet) ----

    /** Remote side: "host:port" of the relay to send everything through, "" = off. */
    public String tunnelServer() {
        return sp.getString("tunnelServer", "");
    }

    /** Remote side: the DRYAD row text that keys the tunnel. */
    public String tunnelKey() {
        return sp.getString("tunnelKey", "");
    }

    public void setTunnel(String server, String key) {
        sp.edit().putString("tunnelServer", server == null ? "" : server.trim())
                .putString("tunnelKey", key == null ? "" : key).commit();
    }

    /** Relay side: one line per remote, "port|label|DRYAD row". Empty = not a relay. */
    public String tunnelRemotes() {
        return sp.getString("tunnelRemotes", "");
    }

    public void setTunnelRemotes(String s) {
        sp.edit().putString("tunnelRemotes", s == null ? "" : s).commit();
    }

    /**
     * Remote side: actually use the relay set in tunnelServer. Off by default, so a relay can be set
     * up (or arrive in a config) without this phone switching to it.
     */
    public boolean tunnelClientOn() {
        return sp.getBoolean("tunnelClientOn", false);
    }

    /** Tunnel for this one channel only (used when the tunnel is not on for every channel). */
    public boolean tunnelSlot(int slot) {
        return sp.getBoolean("tunnelSlot" + slot, false);
    }

    public void setTunnelSlot(int slot, boolean on) {
        sp.edit().putBoolean("tunnelSlot" + slot, on).commit();
    }

    /** A relay server and key are set up (Settings > Tunnel comms). */
    public boolean tunnelSetUp() {
        return tunnelServer().length() > 0 && tunnelKey().length() > 0;
    }

    public void setTunnelClientOn(boolean on) {
        sp.edit().putBoolean("tunnelClientOn", on).commit();
    }

    public boolean tunnelRelayOn() {
        return sp.getBoolean("tunnelRelayOn", false);
    }

    public void setTunnelRelayOn(boolean on) {
        sp.edit().putBoolean("tunnelRelayOn", on).commit();
    }

    // ---- internet relay (VPS): Settings > Internet relay ----

    /** "direct" (the tunnel above only), "vps" (internet relay only) or "both" (send both ways, repeats dropped). */
    public String relayMode() {
        return sp.getString("relayMode", "direct");
    }

    /** "host:port" of the internet relay given to this phone or site. */
    public String vpsServer() {
        return sp.getString("vpsServer", "");
    }

    /** The DRYAD row text that keys this phone's (or this site's) port on the internet relay. */
    public String vpsKey() {
        return sp.getString("vpsKey", "");
    }

    public void setVps(String mode, String server, String key) {
        sp.edit().putString("relayMode", mode).putString("vpsServer", server == null ? "" : server.trim())
                .putString("vpsKey", key == null ? "" : key).commit();
    }

    /** Internet relay address and key set, and the relay mode uses it. */
    public boolean vpsSetUp() {
        // Walkie mode always uses a relay that is set (everything is sent both ways: the network here and the relay).
        return (walkie() || !"direct".equals(relayMode())) && vpsServer().length() > 0 && vpsKey().length() > 0;
    }

    /** "auto" (by the WiFi address and manetRange), "on" (gateway) or "off" (remote). */
    public String manetRole() {
        return sp.getString("manetRole", "auto");
    }

    /** The MANET's address range for auto-detect; OpenMANET nodes use 10.41.x.x. */
    public String manetRange() {
        return sp.getString("manetRange", DEFAULT_MANET_RANGE);
    }

    public static final String DEFAULT_MANET_RANGE = "10.41.0.0/16";

    public void setManet(String role, String range) {
        sp.edit().putString("manetRole", role).putString("manetRange", range == null || range.trim().length() == 0
                ? DEFAULT_MANET_RANGE : range.trim()).commit();
    }

    /** Gateway: this channel is shared to the internet relay (off unless chosen). */
    public boolean shareSlot(int slot) {
        return sp.getBoolean("shareSlot" + slot, false);
    }

    public void setShareSlot(int slot, boolean on) {
        sp.edit().putBoolean("shareSlot" + slot, on).commit();
    }

    /** Gateway: a tone with the "link down" notification (silent by default). */
    public boolean linkTone() {
        return sp.getBoolean("linkTone", false);
    }

    /** Gateway: say "Link down" / "Link restored" with text as voice. */
    public boolean linkSpeak() {
        return sp.getBoolean("linkSpeak", false);
    }

    public void setLinkAlerts(boolean tone, boolean speak) {
        sp.edit().putBoolean("linkTone", tone).putBoolean("linkSpeak", speak).commit();
    }

    /** Was on air when the app last stopped (false after tapping Leave). */
    public boolean wasOnAir() {
        return sp.getBoolean("wasOnAir", false);
    }

    public void setWasOnAir(boolean on) {
        sp.edit().putBoolean("wasOnAir", on).commit();
    }

    /** Status chosen on the home screen: RadioEngine.STATUS_AVAILABLE, _AWAY or _STEALTH. */
    public int status() {
        return sp.getInt("status", RadioEngine.STATUS_AVAILABLE);
    }

    public void setStatus(int s) {
        sp.edit().putInt("status", s).commit();
    }

    /** Volume turned all the way down = stealth (on by default). */
    public boolean autoStealth() {
        return sp.getBoolean("autoStealth", true);
    }

    public void setAutoStealth(boolean on) {
        sp.edit().putBoolean("autoStealth", on).commit();
    }

    /** In stealth or with the volume at zero, vibrate for what arrives (on by default). */
    public boolean stealthVibrate() {
        return sp.getBoolean("stealthVibrate", true);
    }

    public void setStealthVibrate(boolean on) {
        sp.edit().putBoolean("stealthVibrate", on).commit();
    }

    /** Volume turned all the way down: a received Call turns the speaker and ringer back up (on by default). */
    public boolean callWakesVolume() {
        return sp.getBoolean("callWakesVolume", true);
    }

    public void setCallWakesVolume(boolean on) {
        sp.edit().putBoolean("callWakesVolume", on).commit();
    }

    /** Possible-gunshot alert* (untested). Off by default. */
    public boolean gunshotAlert() {
        return sp.getBoolean("gunshotAlert", false);
    }

    public void setGunshotAlert(boolean on) {
        sp.edit().putBoolean("gunshotAlert", on).commit();
    }

    /** The permissions screen has been shown once (first start). */
    public boolean permissionsShown() {
        return sp.getBoolean("permissionsShown", false);
    }

    public void setPermissionsShown() {
        sp.edit().putBoolean("permissionsShown", true).commit();
    }

    public boolean wipeOnBadPin() {
        return sp.getBoolean("wipeOnBadPin", false);
    }

    public void setWipeOnBadPin(boolean on) {
        sp.edit().putBoolean("wipeOnBadPin", on).commit();
    }
}
