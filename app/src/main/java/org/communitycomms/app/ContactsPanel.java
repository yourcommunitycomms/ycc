package org.communitycomms.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.communitycomms.app.geo.Geo;
import org.communitycomms.app.geo.LanTiles;

import java.util.ArrayList;
import java.util.List;

/**
 * Everyone heard: callsign, status (green available, yellow away, red stealth, grey offline),
 * last seen, battery, distance and direction to their last advertised position (tap: show on the
 * map), and a private note kept on this phone. Notes are hidden while the home screen is locked.
 * Shown on its own page (ContactsActivity) or in the tablet commander view's side panel.
 */
final class ContactsPanel {
    private LinearLayout privateBox;

    /** The bottom section: private contacts, each with Talk and Delete, and the Share button. */
    private void renderPrivate() {
        privateBox.removeAllViews();
        TextView head = new TextView(a);
        head.setTextSize(13);
        head.setText("Private contacts");
        privateBox.addView(head);
        for (final PrivateContacts.Person p : PrivateContacts.load(a)) {
            LinearLayout row = new LinearLayout(a);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            TextView t = new TextView(a);
            t.setText(p.name);
            row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            row.addView(small("Talk", new Runnable() {
                @Override
                public void run() {
                    PrivateContacts.talk(a, p.key, p.remote);
                }
            }));
            row.addView(small("Delete", new Runnable() {
                @Override
                public void run() {
                    PrivateContacts.delete(a, p);
                    renderPrivate();
                }
            }));
            privateBox.addView(row);
        }
        privateBox.addView(small("Share my private comms", new Runnable() {
            @Override
            public void run() {
                PrivateContacts.share(a);
            }
        }));
    }
    private final Activity a;
    private final LinearLayout root;
    private final ListView list;
    private final TextView header;
    private final List<Contacts.Contact> rows = new ArrayList<Contacts.Contact>();
    private Location me;
    private final Handler handler = new Handler();
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            render();
            handler.postDelayed(this, 3000);
        }
    };

    ContactsPanel(Activity a) {
        this.a = a;
        float d = a.getResources().getDisplayMetrics().density;
        root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding((int) (8 * d), (int) (4 * d), (int) (8 * d), 0);
        LinearLayout top = new LinearLayout(a);
        top.setGravity(android.view.Gravity.CENTER_VERTICAL);
        header = new TextView(a);
        header.setTextSize(13);
        header.setPadding(0, 0, 0, (int) (4 * d));
        top.addView(header, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        // Less: one line per person (callsign, status, battery, distance, last seen); More: everything.
        final android.widget.Button detail = new android.widget.Button(a);
        detail.setAllCaps(false);
        detail.setTextSize(13);
        detail.setText(compact() ? "More details" : "Less details");
        detail.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                a.getSharedPreferences("settings", Activity.MODE_PRIVATE).edit().putBoolean("contactsCompact", !compact()).commit();
                detail.setText(compact() ? "More details" : "Less details");
                render();
            }
        });
        top.addView(detail);
        root.addView(top);
        list = new ListView(a);
        root.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        privateBox = new LinearLayout(a);
        privateBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(privateBox);
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                if (pos < items.size() && items.get(pos) instanceof Contacts.Contact) {
                    Contacts.Contact c = (Contacts.Contact) items.get(pos);
                    if (c.teamCache) useCache(c);
                    else details(c);
                }
            }
        });
    }

    View view() {
        return root;
    }

    void start() {
        renderPrivate();
        readMyPosition();
        handler.post(tick);
    }

    void stop() {
        handler.removeCallbacks(tick);
    }

    private boolean locked() {
        return new Prefs(a).locked();
    }

    @android.annotation.SuppressLint("MissingPermission")
    private void readMyPosition() {
        if (Build.VERSION.SDK_INT >= 23 && a.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            return;
        }
        LocationManager lm = (LocationManager) a.getSystemService(Activity.LOCATION_SERVICE);
        Location l = lm == null ? null : org.communitycomms.app.geo.LocationHelper.bestKnown(lm);
        if (l != null && System.currentTimeMillis() - l.getTime() < 30 * 60000L) me = l;
    }

    /** Teams: everyone grouped by the channel they were last heard on, the channel on air first. */
    private final List<Object> items = new ArrayList<Object>();

    private static int slotOf(String letter) {
        for (int s : Prefs.order()) if (Prefs.letter(s).equals(letter)) return s;
        return -1;
    }

    private void group() {
        items.clear();
        Prefs pr = new Prefs(a);
        List<String> teams = new ArrayList<String>();
        teams.add(Prefs.letter(pr.activeSlot()));
        for (int s : Prefs.order()) if (!teams.contains(Prefs.letter(s))) teams.add(Prefs.letter(s));
        for (Contacts.Contact c : rows) if (!teams.contains(c.heardOn)) teams.add(c.heardOn);
        for (String t : teams) {
            boolean header = false;
            for (Contacts.Contact c : rows) {
                if (!t.equals(c.heardOn)) continue;
                if (!header) {
                    items.add(t);
                    header = true;
                }
                items.add(c);
            }
        }
    }

    void render() {
        readMyPosition();
        rows.clear();
        rows.addAll(Contacts.get(a).all());
        bluetti = BatteryMonitor.heardByName(a);
        group();
        long now = System.currentTimeMillis();
        int online = 0;
        for (Contacts.Contact c : rows) if (c.online(now) && !c.teamCache) online++;
        header.setText(online + " online, " + rows.size() + " known"
                + (locked() ? ". Locked: notes are hidden." : ". Tap someone for the map and notes.")
                + (me == null ? "\nNo recent GPS fix of your own, so no distances yet." : ""));
        header.setTextColor(online == 0 ? 0xffff8a80 : 0xffcfe3d4);
        int pos = list.getFirstVisiblePosition();
        adapter.notifyDataSetChanged();
        list.setSelection(pos);
    }

    /** Each phone's latest Bluetti power station message (shared on the channel). */
    private java.util.Map<String, org.communitycomms.app.msg.MessageLog.Entry> bluetti = new java.util.HashMap<String, org.communitycomms.app.msg.MessageLog.Entry>();

    /** A small power station icon and its battery % after the phone's own %, when that phone reports a Bluetti. */
    @SuppressWarnings("deprecation")
    private void bluettiBadge(SpannableStringBuilder sb, Contacts.Contact c) {
        org.communitycomms.app.msg.MessageLog.Entry e = bluetti.get(c.name);
        if (e == null) return;
        int pct = BatteryMonitor.percentIn(e.body);
        android.graphics.drawable.Drawable d = a.getResources().getDrawable(R.drawable.ic_bluetti);
        int px = (int) (16 * a.getResources().getDisplayMetrics().density);
        d.setBounds(0, 0, px, px);
        sb.append("  ");
        int at = sb.length();
        sb.append("P");
        sb.setSpan(new android.text.style.ImageSpan(d, android.text.style.ImageSpan.ALIGN_BASELINE), at, at + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (pct >= 0) {
            int ps = sb.length();
            sb.append(String.valueOf(pct)).append('%');
            sb.setSpan(new ForegroundColorSpan(pct <= 10 ? 0xffff8a80 : 0xfff0c75e), ps, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private boolean compact() {
        return a.getSharedPreferences("settings", Activity.MODE_PRIVATE).getBoolean("contactsCompact", false);
    }

    /** A small grey "B" after the name when that person records voice as bursts (nothing for live). */
    private static void burstBadge(SpannableStringBuilder sb, Contacts.Contact c, int at) {
        if (c.voiceMode != 1) return;
        sb.insert(at, " B");
        sb.setSpan(new ForegroundColorSpan(0xff8a8a8a), at, at + 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new RelativeSizeSpan(0.7f), at, at + 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /** One line: "● NAME  Away · 87% · ↗ 1.2 km NE · 2m ago". */
    private CharSequence describeShort(Contacts.Contact c) {
        if (c.teamCache) return describeCache(c, true);
        long now = System.currentTimeMillis();
        boolean on = c.online(now);
        SpannableStringBuilder sb = new SpannableStringBuilder();
        sb.append("● ").append(c.name);
        String plan = on ? "" : PlannedOffline.describe(a, c.name, c.lastSeenMs);
        String st = on ? c.statusWords(now) : plan.length() > 0 ? plan : "offline";
        if (st.length() > 0) sb.append("  ").append(st);
        sb.setSpan(new ForegroundColorSpan(Contacts.statusColour(c.status, on)), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        burstBadge(sb, c, 2 + c.name.length());
        outsideBadge(sb, c, 2 + c.name.length());
        if (c.battery >= 0) sb.append(" · ").append(String.valueOf(c.battery)).append('%');
        bluettiBadge(sb, c);
        if (c.hasFix() && me != null) {
            double brg = Geo.bearing(me.getLatitude(), me.getLongitude(), c.lat, c.lon);
            sb.append(" · ").append(Geo.arrow(brg)).append(' ')
                    .append(Geo.distance(Geo.distanceM(me.getLatitude(), me.getLongitude(), c.lat, c.lon)))
                    .append(' ').append(Geo.compass(brg));
        }
        if (!on && c.lastSeenMs > 0) sb.append(" · ").append(Geo.age(now - c.lastSeenMs));
        return sb;
    }

    private CharSequence describe(Contacts.Contact c) {
        if (compact()) return describeShort(c);
        if (c.teamCache) return describeCache(c, false);
        long now = System.currentTimeMillis();
        boolean on = c.online(now);
        SpannableStringBuilder sb = new SpannableStringBuilder();
        int start = sb.length();
        sb.append("● ").append(c.name);
        String st = c.statusWords(now);
        if (on && st.length() > 0) sb.append("  ").append(st);
        if (!on) {
            String plan = PlannedOffline.describe(a, c.name, c.lastSeenMs);
            sb.append("  ").append(plan.length() > 0 ? plan : "offline");
        }
        sb.setSpan(new ForegroundColorSpan(Contacts.statusColour(c.status, on)), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new RelativeSizeSpan(1.15f), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        burstBadge(sb, c, start + 2 + c.name.length());
        outsideBadge(sb, c, start + 2 + c.name.length());
        if (VxData.outside(c)) sb.append("\nNot encrypted · half duplex (tap for details)");
        sb.append("\nlast seen ").append(c.lastSeenMs == 0 ? "never" : Geo.age(now - c.lastSeenMs));
        if (c.heardOn.length() > 0) sb.append(" on ").append(c.heardOn);
        if (c.battery >= 0) sb.append(" · battery ").append(String.valueOf(c.battery)).append('%');
        bluettiBadge(sb, c);
        org.communitycomms.app.msg.MessageLog.Entry pe = bluetti.get(c.name);
        if (pe != null) { // details: the whole latest power station message
            String pb = pe.body.startsWith(RadioService.SAY) ? pe.body.substring(RadioService.SAY.length()) : pe.body;
            sb.append("\n").append(pb).append(" (").append(Geo.age(now - pe.time)).append(')');
        }
        if (c.voiceMode == 1) sb.append(" · voice: burst");
        if (c.hasFix()) {
            sb.append('\n');
            if (me != null) {
                double brg = Geo.bearing(me.getLatitude(), me.getLongitude(), c.lat, c.lon);
                sb.append(Geo.arrow(brg)).append(' ').append(Geo.distance(Geo.distanceM(me.getLatitude(), me.getLongitude(), c.lat, c.lon)))
                        .append(' ').append(Geo.compass(brg)).append(' ').append(String.valueOf(Math.round(brg))).append('°');
            } else {
                sb.append(Geo.latLon(c.lat, c.lon));
            }
            sb.append("  (").append(c.fake ? "fake " : "").append("position ").append(Geo.age(now - c.fixTimeMs)).append(')');
        } else {
            // A TAK Vx user's position comes separately, as TAK position reports (shown on the map as "NAME (TAK)").
            AtakBridge.Contact tak = null;
            if (VxData.outside(c))
                for (AtakBridge.Contact t : AtakBridge.contacts())
                    if (t.callsign != null && t.callsign.equalsIgnoreCase(c.name) && !Double.isNaN(t.lat) && (t.lat != 0 || t.lon != 0)) tak = t;
            if (tak != null) {
                sb.append('\n');
                if (me != null) {
                    double brg = Geo.bearing(me.getLatitude(), me.getLongitude(), tak.lat, tak.lon);
                    sb.append(Geo.arrow(brg)).append(' ').append(Geo.distance(Geo.distanceM(me.getLatitude(), me.getLongitude(), tak.lat, tak.lon)))
                            .append(' ').append(Geo.compass(brg)).append(' ').append(String.valueOf(Math.round(brg))).append('°');
                } else {
                    sb.append(Geo.latLon(tak.lat, tak.lon));
                }
                sb.append("  (TAK position ").append(Geo.age(now - tak.heardAt)).append(')');
            } else {
                sb.append("\nno position shared");
            }
        }
        if (!locked()) {
            String note = Contacts.get(a).note(c.name);
            if (note.length() > 0) {
                int ns = sb.length();
                sb.append("\nNote: ").append(note.length() > 120 ? note.substring(0, 120) + "…" : note);
                sb.setSpan(new ForegroundColorSpan(0xffcfe3d4), ns, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return sb;
    }

    private final BaseAdapter adapter = new BaseAdapter() {
        @Override
        public int getCount() {
            return items.isEmpty() ? 1 : items.size();
        }

        @Override
        public Object getItem(int i) {
            return i < items.size() ? items.get(i) : null;
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public View getView(int pos, View convert, ViewGroup parent) {
            int p = (int) (8 * a.getResources().getDisplayMetrics().density);
            if (items.isEmpty()) {
                TextView t = new TextView(a);
                t.setPadding(p, p, p, p);
                t.setText("Nobody heard yet. Join a channel: everyone on it appears here.");
                return t;
            }
            Object o = items.get(pos);
            if (o instanceof String) return teamRow((String) o, p);
            final Contacts.Contact c = (Contacts.Contact) o;
            boolean small = compact();
            TextView t = new TextView(a);
            t.setPadding(p, small ? p / 2 : p, p, small ? p / 2 : p);
            t.setTextSize(14);
            t.setSingleLine(small);
            t.setEllipsize(small ? android.text.TextUtils.TruncateAt.END : null);
            t.setText(describe(c));
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(small ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.addView(t, small ? new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1)
                    : new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            LinearLayout buttons = new LinearLayout(a);
            buttons.setGravity(android.view.Gravity.END);
            if (VxData.outside(c)) { // TAK Vx / OpenMANET: voice on the talk group only, so no message, call or path
                buttons.addView(small("Details", new Runnable() {
                    @Override
                    public void run() {
                        details(c);
                    }
                }));
                if (!small && !locked()) buttons.addView(small("Remove", new Runnable() {
                    @Override
                    public void run() {
                        confirmRemove(c);
                    }
                }), 0);
                row.addView(buttons, new LinearLayout.LayoutParams(small ? LinearLayout.LayoutParams.WRAP_CONTENT
                        : LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                row.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                return row;
            }
            if (c.teamCache) { // a team cache server: no call or path; Message goes to its team (it keeps team messages)
                buttons.addView(small(cacheState(c) == 0 ? "In use ✓" : "Use", new Runnable() {
                    @Override
                    public void run() {
                        useCache(c);
                    }
                }));
                buttons.addView(small(small ? "Msg team" : "Message team", new Runnable() {
                    @Override
                    public void run() {
                        int slot = slotOf(c.heardOn);
                        RadioService rs = RadioService.instance();
                        if (rs == null || slot < 0 || rs.engineFor(slot) == null) {
                            Toast.makeText(a, "Not on team " + c.heardOn + ": talk or listen on it first", Toast.LENGTH_LONG).show();
                            return;
                        }
                        List<Integer> one = new ArrayList<Integer>();
                        one.add(slot);
                        MainActivity.messageTeams(a, one);
                    }
                }));
                if (!small && !locked()) buttons.addView(small("Remove", new Runnable() {
                    @Override
                    public void run() {
                        confirmRemove(c);
                    }
                }), 0);
                row.addView(buttons, new LinearLayout.LayoutParams(small ? LinearLayout.LayoutParams.WRAP_CONTENT
                        : LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                row.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                return row;
            }
            buttons.addView(small(small ? "Msg" : "Message", new Runnable() {
                @Override
                public void run() {
                    messagePerson(c);
                }
            }));
            buttons.addView(small("Call", new Runnable() {
                @Override
                public void run() {
                    callPerson(c);
                }
            }));
            // Path tracking: show this person's path on the map (asks them for it; tap again to hide).
            buttons.addView(small(TrackShare.shown(c.name) ? "Path ✓" : "Path", new Runnable() {
                @Override
                public void run() {
                    TrackUi.toggleRemote(a, c.name);
                    ContactsPanel.this.adapter.notifyDataSetChanged();
                }
            }));
            if (!small && !locked()) {
                // More details: notes and removal right on the row.
                buttons.addView(small(Contacts.get(a).note(c.name).length() > 0 ? "Edit note" : "Add note", new Runnable() {
                    @Override
                    public void run() {
                        editNote(c);
                    }
                }), 0);
                buttons.addView(small("Remove", new Runnable() {
                    @Override
                    public void run() {
                        confirmRemove(c);
                    }
                }), 0);
            }
            row.addView(buttons, new LinearLayout.LayoutParams(small ? LinearLayout.LayoutParams.WRAP_CONTENT
                    : LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            row.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            return row;
        }

        @Override
        public boolean isEnabled(int pos) {
            return pos < items.size() && items.get(pos) instanceof Contacts.Contact;
        }
    };

    /** "Team B · listening · 3 online" with Message team and Call team. */
    private View teamRow(final String letter, int p) {
        final int slot = slotOf(letter);
        RadioService rs = RadioService.instance();
        boolean reach = rs != null && slot >= 0 && rs.engineFor(slot) != null;
        boolean onAir = rs != null && rs.engine() != null && slot == new Prefs(a).activeSlot();
        int online = 0;
        long now = System.currentTimeMillis();
        for (Contacts.Contact c : rows) if (letter.equals(c.heardOn) && c.online(now) && !c.teamCache) online++;
        LinearLayout row = new LinearLayout(a);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(0xff1f3d2b);
        row.setPadding(p, p / 2, p / 2, p / 2);
        TextView t = new TextView(a);
        t.setTextSize(15);
        t.setTextColor(0xfff0c75e);
        t.setText("Team " + (letter.length() == 0 ? "?" : letter) + (onAir ? " · talking" : reach ? " · listening" : "")
                + " · " + online + " online");
        row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        android.widget.Button m = small("Message team", new Runnable() {
            @Override
            public void run() {
                List<Integer> one = new ArrayList<Integer>();
                one.add(slot);
                MainActivity.messageTeams(a, one);
            }
        });
        android.widget.Button c = small("Call team", new Runnable() {
            @Override
            public void run() {
                confirmCall(slot, null, "everyone in team " + letter);
            }
        });
        m.setEnabled(reach);
        c.setEnabled(reach);
        row.addView(m);
        row.addView(c);
        return row;
    }

    // ---- team cache servers (presence flag bit 6) ----

    private static String normUrl(String u) {
        if (u == null) return "";
        u = u.trim().replaceFirst("://[^/@]*@", "://").toLowerCase(java.util.Locale.US);
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    /** 0 = this phone uses this team cache, 1 = it uses none (or no LAN storage), 2 = it uses another server, 3 = no address. */
    private int cacheState(Contacts.Contact c) {
        if (c.cacheUrl.length() == 0) return 3;
        LanTiles lan = new LanTiles(a);
        if (!lan.configured()) return 1;
        if (!normUrl(lan.base()).equals(normUrl(c.cacheUrl))) return 2;
        return new Prefs(a).teamCacheFile() ? 0 : 1;
    }

    /** "[server] CACHE  Team cache · online" and what tapping does. */
    @SuppressWarnings("deprecation")
    private CharSequence describeCache(Contacts.Contact c, boolean oneLine) {
        long now = System.currentTimeMillis();
        boolean on = c.online(now);
        SpannableStringBuilder sb = new SpannableStringBuilder();
        android.graphics.drawable.Drawable d = a.getResources().getDrawable(R.drawable.ic_server);
        int px = (int) (18 * a.getResources().getDisplayMetrics().density);
        d.setBounds(0, 0, px, px);
        sb.append("S ");
        sb.setSpan(new android.text.style.ImageSpan(d, android.text.style.ImageSpan.ALIGN_BASELINE), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int start = sb.length();
        sb.append(c.name).append("  Team cache · ").append(on ? "online" : "offline");
        sb.setSpan(new ForegroundColorSpan(on ? 0xff90caf9 : 0xff9e9e9e), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (!oneLine) sb.setSpan(new RelativeSizeSpan(1.15f), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (!on && c.lastSeenMs > 0) sb.append(oneLine ? " · " : "\nlast heard ").append(Geo.age(now - c.lastSeenMs));
        if (oneLine) return sb;
        if (c.heardOn.length() > 0) sb.append(on ? "\non " : " on ").append(c.heardOn);
        if (c.cacheUrl.length() > 0) sb.append("\nServer: ").append(c.cacheUrl).append(c.cacheLogin ? " (needs the login)" : "");
        int st = cacheState(c), hs = sb.length();
        sb.append(st == 0 ? "\nThis phone uses this team cache" : st == 1 ? "\nTap to use this team cache"
                : st == 2 ? "\nThis phone uses another server: tap to switch to this cache" : "\nIt did not send its address (older server)");
        sb.setSpan(new ForegroundColorSpan(st == 0 ? 0xffa5d6a7 : 0xfff0c75e), hs, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return sb;
    }

    /** Tap on a team cache: start using it (LAN storage address + Team cache on, the login asked for here, never sent). */
    private void useCache(final Contacts.Contact c) {
        final int st = cacheState(c);
        if (st == 3) {
            Toast.makeText(a, c.name + " did not send its server address: set the LAN storage by hand (Settings > Data)", Toast.LENGTH_LONG).show();
            return;
        }
        if (st == 0) {
            new android.app.AlertDialog.Builder(a).setTitle(c.name + " (team cache)")
                    .setMessage("This phone already uses this team cache:\n" + c.cacheUrl)
                    .setPositiveButton("Sync now", new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface di, int w) {
                            org.communitycomms.app.msg.FileCache.syncNow();
                            Toast.makeText(a, "Team cache: syncing now", Toast.LENGTH_SHORT).show();
                        }
                    })
                    .setNeutralButton("Settings", new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface di, int w) {
                            LanStorageDialog.show(a, null);
                        }
                    })
                    .setNegativeButton("Close", null).show();
            return;
        }
        LanTiles lan = new LanTiles(a);
        String msg = (st == 2 ? "This phone uses another server now:\n" + normUrl(lan.base()) + "\n\nSwitch its LAN storage (maps cache) and "
                + "team cache to " + c.name + "?\n" : "Use " + c.name + " as this phone's LAN storage (maps cache) and team cache?\n")
                + c.cacheUrl + (c.cacheLogin ? "\n\nThis server needs the phones' login: ask your team for the user and password." : "");
        new android.app.AlertDialog.Builder(a).setTitle(st == 2 ? "Switch to this cache?" : "Use this team cache?")
                .setMessage(msg)
                .setPositiveButton(st == 2 ? "Switch" : "Use it", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface di, int w) {
                        if (c.cacheLogin) askCacheLogin(c);
                        else applyCache(c, "", "");
                    }
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void askCacheLogin(final Contacts.Contact c) {
        float d = a.getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = (int) (16 * d);
        box.setPadding(p, p / 2, p, 0);
        final EditText user = new EditText(a);
        user.setHint("User");
        user.setSingleLine(true);
        user.setText("ycc");
        final EditText pass = new EditText(a);
        pass.setHint("Password");
        pass.setSingleLine(true);
        pass.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(user);
        box.addView(pass);
        new android.app.AlertDialog.Builder(a).setTitle("Login for " + c.name).setView(box)
                .setPositiveButton("Save", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface di, int w) {
                        applyCache(c, user.getText().toString().trim(), pass.getText().toString());
                    }
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void applyCache(final Contacts.Contact c, String user, String pass) {
        new LanTiles(a).save(c.cacheUrl, user, pass, false); // this phone only: never shared on the channel
        new Prefs(a).setTeamCacheFile(true);
        org.communitycomms.app.msg.FileCache.syncNow();
        Toast.makeText(a, "Using " + c.name + ": LAN storage and team cache set, syncing now", Toast.LENGTH_LONG).show();
        adapter.notifyDataSetChanged();
    }

    private android.widget.Button small(String text, final Runnable r) {
        android.widget.Button b = new android.widget.Button(a);
        b.setText(text);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setMinHeight(0);
        b.setMinWidth(0);
        b.setMinimumHeight(0);
        b.setMinimumWidth(0);
        int p = (int) (10 * a.getResources().getDisplayMetrics().density);
        b.setPadding(p, p / 2, p, p / 2);
        b.setFocusable(false);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                r.run();
            }
        });
        return b;
    }

    /** Private message when they shared a key on the channel on air; otherwise a team message "@NAME …". */
    private void messagePerson(final Contacts.Contact c) {
        final RadioService rs = RadioService.instance();
        final int slot = slotOf(c.heardOn);
        if (rs == null || slot < 0 || rs.engineFor(slot) == null) {
            Toast.makeText(a, "Not on team " + c.heardOn + ": talk or listen on it first", Toast.LENGTH_LONG).show();
            return;
        }
        final boolean pm = rs.engineFor(slot) == rs.engine() && rs.messages().privateRecipients().contains(c.name);
        final EditText e = new EditText(a);
        e.setMinLines(2);
        int p = (int) (16 * a.getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(a);
        box.setPadding(p, p / 2, p, 0);
        box.addView(e, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(a)
                .setTitle(pm ? "Private message to " + c.name : "Message " + c.name + " (team " + c.heardOn + " sees it)")
                .setView(box)
                .setPositiveButton("Send", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        String text = e.getText().toString().trim();
                        if (text.length() == 0) return;
                        String problem = pm ? rs.messages().sendPrivate(c.name, text)
                                : rs.sendTextTo(slot, "@" + c.name + " " + text) ? null : "Not sent (radio silent?)";
                        Toast.makeText(a, problem == null ? "Sent to " + c.name : problem, Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void callPerson(final Contacts.Contact c) {
        final int slot = slotOf(c.heardOn);
        RadioService rs = RadioService.instance();
        // The same two choices every time; when a private call cannot be made yet, the choice says why.
        String why = null;
        if (rs == null || rs.messages() == null || rs.engine() == null) why = "join a channel first";
        else if (slot < 0 || rs.engineFor(slot) == null || rs.engineFor(slot) != rs.engine())
            why = c.name + " is not on the channel you talk on";
        else if (rs.messages().keyOf(c.name) == null)
            why = "waiting for " + c.name + "'s private key (sent within a minute of being on a channel together; both phones need this version)";
        final String privateWhy = why;
        new AlertDialog.Builder(a).setTitle("Call " + c.name)
                .setItems(new String[]{"Radio call\nRings their phone; replies go to the team",
                                "Private call\n" + (why == null ? "Only you two hear it" : "Not yet: " + why)},
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                if (w == 0) confirmCall(slot, c.name, c.name);
                                else if (privateWhy != null) Toast.makeText(a, "Private call not possible yet: " + privateWhy, Toast.LENGTH_LONG).show();
                                else PrivateCallActivity.call(a, c.name);
                            }
                        })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void confirmCall(final int slot, final String name, String who) {
        new AlertDialog.Builder(a)
                .setTitle("Call " + who + "?")
                .setMessage("Rings their phone.")
                .setPositiveButton("Call", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        RadioService rs = RadioService.instance();
                        boolean ok = rs != null && slot >= 0 && !RadioEngine.radioSilent && rs.callOn(slot, name);
                        Toast.makeText(a, ok ? "Calling" : "Not sent: talk or listen on that team first", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** TAK Vx / OpenMANET contacts: an amber "!" after the name (not encrypted, half duplex, voice only). */
    private static void outsideBadge(SpannableStringBuilder sb, Contacts.Contact c, int at) {
        if (!VxData.outside(c) || at > sb.length()) return;
        String b = " !";
        sb.insert(at, b);
        sb.setSpan(new ForegroundColorSpan(0xffffb300), at, at + b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), at, at + b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private void details(final Contacts.Contact c) {
        if (VxData.outside(c)) { // what this TAK / OpenMANET contact shares, before the usual actions
            new android.app.AlertDialog.Builder(a).setTitle("! " + c.name)
                    .setMessage(VxData.details(c))
                    .setPositiveButton("OK", null)
                    .setNeutralButton("Actions…", new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface d, int w) {
                            actions(c);
                        }
                    }).show();
            return;
        }
        actions(c);
    }

    private void actions(final Contacts.Contact c) {
        final boolean locked = locked();
        List<String> actions = new ArrayList<String>();
        final List<Runnable> run = new ArrayList<Runnable>();
        if (c.hasFix()) {
            actions.add("Show on map");
            run.add(new Runnable() {
                @Override
                public void run() {
                    a.startActivity(new Intent(a, MapActivity.class).putExtra(MapActivity.EXTRA_CONTACT, c.name));
                }
            });
        }
        if (!locked) {
            actions.add("Edit note (kept on this phone only)");
            run.add(new Runnable() {
                @Override
                public void run() {
                    editNote(c);
                }
            });
            actions.add("Remove from the list");
            run.add(new Runnable() {
                @Override
                public void run() {
                    Contacts.get(a).remove(c.name);
                    render();
                }
            });
        }
        if (actions.isEmpty()) {
            Toast.makeText(a, "Locked: hold the lock button on the home screen to see notes", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(a)
                .setTitle(c.name)
                .setItems(actions.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        run.get(which).run();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void confirmRemove(final Contacts.Contact c) {
        new AlertDialog.Builder(a)
                .setMessage("Remove " + c.name + " from the list? Their note is deleted too; they come back if heard again.")
                .setPositiveButton("Remove", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        Contacts.get(a).remove(c.name);
                        render();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void editNote(final Contacts.Contact c) {
        final EditText e = new EditText(a);
        e.setText(Contacts.get(a).note(c.name));
        e.setMinLines(3);
        e.setHint("Anything you want to remember about " + c.name);
        int p = (int) (16 * a.getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(a);
        box.setPadding(p, p / 2, p, 0);
        box.addView(e, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(a)
                .setTitle("Note on " + c.name)
                .setMessage("Stays on this phone; never sent. Erased by the app-data wipe.")
                .setView(box)
                .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        Contacts.get(a).setNote(c.name, e.getText().toString().trim());
                        render();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
