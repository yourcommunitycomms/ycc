package org.communitycomms.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.communitycomms.app.geo.Geo;
import org.communitycomms.app.geo.TileMapView;

import java.util.ArrayList;
import java.util.List;

/**
 * Walkie mode: the whole app on one page. A live map on top (portrait) or on the left (landscape) with a few
 * small round buttons, and a big round PTT with four tiles hugging it: Status, Share location, Add POI and
 * Chat. The title bar has the channel name, how many are here, Black screen and Settings. One channel only
 * (channel A, or the OM/TAK talk group in TAK mode); the home screen underneath (MainActivity) still owns the
 * setup wizard, and this screen keeps the radio on air by itself.
 */
public final class WalkieActivity extends Activity {
    private static final int BG = 0xff171b21, BAR = 0xff20252c, TILE = 0xff2a3039, TILE_EDGE = 0xff3a424d,
            GOLD = 0xfff0c75e, GREEN = 0xff66d17a, GREY_TEXT = 0xffaab4bf;

    /** Set by Walkie settings when the channel, callsign or YCC / TAK changed: join again on the next tick. */
    static volatile boolean rejoin;

    private Prefs prefs;
    private float d;
    private boolean land;
    private final Handler handler = new Handler();

    private TextView title, here, speed, statusLine, destPill;
    private FrameLayout mapHolder;
    private TileMapView map;
    private RoundButton compass;
    private Tile statusTile, shareTile, poiTile, chatTile;
    private Ptt ptt;
    private org.communitycomms.app.geo.OnlineTilePrompt tilePrompt;
    private org.communitycomms.app.geo.MyPosition myPos;
    private boolean centredOnMe;
    private float heading = Float.NaN, shownRotation;
    private final java.util.Map<String, android.graphics.Bitmap> thumbs = new java.util.HashMap<String, android.graphics.Bitmap>();

    // ---- entering Walkie mode (from the wizard, Settings > Me, the Channels page or a setup QR code) ----

    /**
     * What Walkie mode always is: no Fake GPS, Data control Always online (maps just update), the one channel on
     * air. Simple and Advanced settings are left as they are, so switching back finds them unchanged.
     */
    static void enter(Context c) {
        Prefs p = new Prefs(c);
        if (org.communitycomms.app.geo.FakeGps.enabled(c)) {
            org.communitycomms.app.geo.FakeGps.set(c, false, org.communitycomms.app.geo.FakeGps.centre(c));
        }
        if (!DataControl.locked(c) && DataControl.mode(c) != DataControl.ONLINE) DataControl.set(c, DataControl.ONLINE, null);
        if (p.walkieTak()) applyKind(c, true, null);
        p.setActiveSlot(p.walkieSlot());
    }

    /**
     * YCC or TAK. TAK: the OM/TAK talk group with TAK compatible on (contacts, GeoChat, TAK map points), always live
     * voice. YCC: channel A, with burst or live voice (burst null keeps the current choice).
     */
    static void applyKind(Context c, boolean tak, Boolean burst) {
        Prefs p = new Prefs(c);
        boolean wasTak = p.walkieTak();
        p.setWalkieTak(tak);
        android.content.SharedPreferences sp = c.getSharedPreferences("settings", Context.MODE_PRIVATE);
        if (tak) {
            p.setShowSlots(p.showPublic(), true); // also turns burst off (the talk group is live voice)
            sp.edit().putBoolean("atakOn", true).commit();
            p.burstOffFor("TAK compatibility");
        } else {
            // Leaving TAK mode undoes what it turned on, and burst voice needs TAK compatible and OpenMANET off.
            // Otherwise the Advanced OM/TAK settings are left as they are.
            if (wasTak || Boolean.TRUE.equals(burst)) {
                sp.edit().putBoolean("atakOn", false).commit();
                if (p.showOpenManet()) p.setShowSlots(p.showPublic(), false);
            }
            if (burst != null) p.setBurstVoice(burst);
        }
        p.setActiveSlot(p.walkieSlot());
        rejoin = true;
    }

    /** The name at the top: the channel's own note, the team name, or "Channel A" (never the key itself). */
    static String channelTitle(Prefs p) {
        if (p.walkieTak()) return "TAK " + CompatVoice.channelLabel(p.openManetGroup()).replaceAll(" \\(.*", ""); // e.g. TAK channel 1
        String n = p.channelNote(Prefs.SLOT_A).trim();
        if (n.length() == 0) n = p.teamName();
        return n.length() > 0 ? n : "Channel A";
    }

    // ---- screen ----

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        prefs = new Prefs(this);
        d = getResources().getDisplayMetrics().density;
        land = getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.addView(titleBar(), new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(64)));
        View line = new View(this);
        line.setBackgroundColor(0xff0b0d10);
        root.addView(line, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(2)));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        root.addView(body, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        View mapArea = mapArea();
        controlsBox = controls();
        compactBox = compact();
        if (land) {
            body.addView(mapArea, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.5f));
            body.addView(controlsBox, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1));
            body.addView(compactBox, new LinearLayout.LayoutParams(dp(110), LinearLayout.LayoutParams.MATCH_PARENT));
        } else {
            body.addView(mapArea, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.1f));
            body.addView(controlsBox, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
            body.addView(compactBox, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(92)));
        }
        // The arrow on the panel's edge: shrink it to a small PTT and status box (the map gets nearly all the screen), or back.
        collapse = new TextView(this);
        collapse.setTextColor(Color.WHITE);
        collapse.setTextSize(16);
        collapse.setGravity(Gravity.CENTER);
        collapse.setBackgroundDrawable(round(0xe0171b21, dp(12), 0xff5a6470));
        collapse.setContentDescription("Shrink or grow the PTT panel");
        collapse.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.setWalkieCollapsed(!prefs.walkieCollapsed());
                applyCollapsed();
            }
        });
        FrameLayout.LayoutParams cp = land
                ? new FrameLayout.LayoutParams(dp(30), dp(64), Gravity.RIGHT | Gravity.TOP)
                : new FrameLayout.LayoutParams(dp(64), dp(30), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        if (land) cp.topMargin = dp(122); // under the zoom buttons
        mapHolder.addView(collapse, cp);
        applyCollapsed();
        setContentView(root);
        confBar = ConferenceBar.attach(this, 70); // under the title bar
        privBar = PrivateCallBar.attach(this, 70);
    }

    private ConferenceBar confBar;
    private PrivateCallBar privBar;

    private View controlsBox, compactBox;
    private TextView collapse, miniStatus, miniChat;
    private Ptt miniPtt;

    private void applyCollapsed() {
        boolean c = prefs.walkieCollapsed();
        controlsBox.setVisibility(c ? View.GONE : View.VISIBLE);
        compactBox.setVisibility(c ? View.VISIBLE : View.GONE);
        collapse.setText(land ? (c ? "◀" : "▶") : (c ? "▲" : "▼"));
        if (mapHolder != null) mapHolder.post(new Runnable() {
            @Override
            public void run() {
                sizeMap();
            }
        });
    }

    /** The shrunk panel: a small PTT, my status in a coloured box (tap to change) and Chat with its unread count. */
    private View compact() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(land ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(10), dp(8), dp(10), dp(8));
        miniPtt = new Ptt(this);
        miniPtt.mini = true;
        miniStatus = new TextView(this);
        miniChat = new TextView(this);
        for (TextView t : new TextView[]{miniStatus, miniChat}) {
            t.setTextSize(16);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(!land);
            t.setPadding(dp(8), dp(4), dp(8), dp(4));
        }
        miniStatus.setSingleLine(false); // "Stealth" over "Volume 0" when the volume is down
        miniStatus.setMaxLines(2);
        miniStatus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                chooseStatus();
            }
        });
        miniChat.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(WalkieActivity.this, ChatActivity.class));
            }
        });
        if (land) {
            box.addView(miniPtt, new LinearLayout.LayoutParams(dp(88), dp(88)));
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(64));
            sp.topMargin = dp(12);
            box.addView(miniStatus, sp);
            LinearLayout.LayoutParams chp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(64));
            chp.topMargin = dp(10);
            box.addView(miniChat, chp);
        } else {
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, dp(64), 1);
            sp.rightMargin = dp(10);
            box.addView(miniStatus, sp);
            box.addView(miniPtt, new LinearLayout.LayoutParams(dp(78), dp(78)));
            LinearLayout.LayoutParams chp = new LinearLayout.LayoutParams(0, dp(64), 1);
            chp.leftMargin = dp(10);
            box.addView(miniChat, chp);
        }
        return box;
    }

    private int dp(float v) {
        return (int) (v * d + 0.5f);
    }

    private View titleBar() {
        LinearLayout bar = new LinearLayout(this);
        titleBar = bar;
        bar.setBackgroundColor(BAR);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(14), 0, dp(8), 0);
        title = new TextView(this);
        title.setTextColor(GOLD);
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setMaxWidth((int) (getResources().getDisplayMetrics().widthPixels * 0.52f)); // room for "N here" and the buttons
        bar.addView(title, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0));
        here = new TextView(this);
        here.setTextColor(GREEN);
        here.setTextSize(17);
        here.setSingleLine(true);
        here.setFocusable(false);
        here.setPadding(dp(12), 0, dp(6), 0);
        bar.addView(here, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        RoundButton black = new RoundButton(this, RoundButton.BLACK, false);
        black.setContentDescription("Black screen");
        black.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (LightDiscipline.legacyBlackout(WalkieActivity.this)) Toast.makeText(WalkieActivity.this, "Double-tap to wake", Toast.LENGTH_SHORT).show();
                LightDiscipline.blackout(WalkieActivity.this);
            }
        });
        bar.addView(black, new LinearLayout.LayoutParams(dp(50), dp(50)));
        this.blackBtn = black;
        RoundButton gear = new RoundButton(this, RoundButton.GEAR, false);
        gear.setContentDescription("Settings");
        gear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(WalkieActivity.this, WalkieSettingsActivity.class));
            }
        });
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(dp(50), dp(50));
        gp.leftMargin = dp(8);
        bar.addView(gear, gp);
        here.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                whoIsHere();
            }
        });
        return bar;
    }

    private RoundButton blackBtn;
    private View titleBar;
    private boolean barRed;
    private long txSince;

    // ---- map ----

    private View mapArea() {
        mapHolder = new FrameLayout(this) {
            @Override
            protected void onSizeChanged(int w, int h, int ow, int oh) {
                super.onSizeChanged(w, h, ow, oh);
                post(new Runnable() {
                    @Override
                    public void run() {
                        sizeMap();
                    }
                });
            }
        };
        mapHolder.setClipChildren(true);
        mapHolder.setBackgroundColor(0xff11181c);
        map = new TileMapView(this, null);
        map.setBare(true);
        mapHolder.addView(map, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        org.communitycomms.app.geo.MapPrefs mp = new org.communitycomms.app.geo.MapPrefs(this);
        map.center(mp.centerLat(), mp.centerLon(), mp.zoom());
        tilePrompt = new org.communitycomms.app.geo.OnlineTilePrompt(this, map, null);
        myPos = new org.communitycomms.app.geo.MyPosition(this, new org.communitycomms.app.geo.MyPosition.Listener() {
            @Override
            public void onMyPosition(Location loc, float h) {
                map.setMe(loc, h);
                heading = h;
                if (loc != null && !centredOnMe) {
                    centredOnMe = true;
                    map.center(loc.getLatitude(), loc.getLongitude(), Math.max(map.zoom(), 15));
                }
                applyRotation();
            }
        });
        map.setOnMarkerTap(new TileMapView.OnMarkerTap() {
            @Override
            public void onMarkerTap(TileMapView.Marker m) {
                markerInfo(m);
            }
        });
        map.setOnLongPress(new TileMapView.OnLongPress() {
            @Override
            public void onLongPress(double lat, double lon) {
                WalkiePoi.pick(WalkieActivity.this, lat, lon, refreshMap);
            }
        });

        // Top left: the compass (North up / Compass up), my speed beside it, the map controls under it.
        compass = new RoundButton(this, RoundButton.COMPASS, true);
        compass.setContentDescription("North up or compass up");
        compass.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setCompassUp(!prefs.walkieCompassUp());
            }
        });
        mapHolder.addView(compass, at(dp(54), Gravity.TOP | Gravity.LEFT, dp(10), dp(10), 0, 0));
        speed = new TextView(this);
        speed.setTextColor(0xff111111);
        speed.setTextSize(18);
        speed.setGravity(Gravity.CENTER);
        speed.setPadding(dp(14), 0, dp(14), 0);
        speed.setBackgroundDrawable(round(0xf2ffffff, dp(22), 0));
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, dp(44), Gravity.TOP | Gravity.LEFT);
        sp.setMargins(dp(72), dp(15), 0, 0);
        mapHolder.addView(speed, sp);
        speed.setVisibility(View.GONE);
        RoundButton layers = new RoundButton(this, RoundButton.LAYERS, true);
        layers.setContentDescription("Map controls");
        layers.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mapControls();
            }
        });
        mapHolder.addView(layers, at(dp(54), Gravity.TOP | Gravity.LEFT, dp(10), dp(74), 0, 0));

        // Top right: zoom.
        LinearLayout zoom = new LinearLayout(this);
        zoom.setOrientation(LinearLayout.VERTICAL);
        zoom.setBackgroundDrawable(round(0xf2ffffff, dp(10), 0));
        zoom.addView(zoomKey("+", 1), new LinearLayout.LayoutParams(dp(50), dp(50)));
        View sep = new View(this);
        sep.setBackgroundColor(0xffdddddd);
        zoom.addView(sep, new LinearLayout.LayoutParams(dp(50), 1));
        zoom.addView(zoomKey("−", -1), new LinearLayout.LayoutParams(dp(50), dp(50)));
        FrameLayout.LayoutParams zp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.RIGHT);
        zp.setMargins(0, dp(10), dp(10), 0);
        mapHolder.addView(zoom, zp);

        // Bottom right: show everyone, centre on me.
        RoundButton all = new RoundButton(this, RoundButton.EVERYONE, true);
        all.setContentDescription("Show everyone");
        all.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showEveryone();
            }
        });
        mapHolder.addView(all, at(dp(54), Gravity.BOTTOM | Gravity.RIGHT, 0, 0, dp(10), dp(74)));
        RoundButton me = new RoundButton(this, RoundButton.ME, true);
        me.setContentDescription("Centre on me");
        me.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Location l = myPos.location();
                if (l == null) {
                    String why = myPos.problem();
                    Toast.makeText(WalkieActivity.this, why != null ? why : "No GPS fix yet", Toast.LENGTH_SHORT).show();
                    return;
                }
                map.center(l.getLatitude(), l.getLongitude(), Math.max(map.zoom(), 15));
            }
        });
        mapHolder.addView(me, at(dp(54), Gravity.BOTTOM | Gravity.RIGHT, 0, 0, dp(10), dp(12)));

        // Bottom left: the destination, when one is set.
        destPill = new TextView(this);
        destPill.setTextColor(Color.WHITE);
        destPill.setTextSize(15);
        destPill.setPadding(dp(12), dp(6), dp(12), dp(6));
        destPill.setBackgroundDrawable(round(0xd0101418, dp(16), 0));
        destPill.setVisibility(View.GONE);
        destPill.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                double[] dst = destination();
                if (dst != null) map.center(dst[0], dst[1], Math.max(map.zoom(), 14));
            }
        });
        FrameLayout.LayoutParams dpp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.LEFT);
        dpp.setMargins(dp(10), 0, dp(80), dp(34)); // above the map's own "+ is … from me" line
        mapHolder.addView(destPill, dpp);
        return mapHolder;
    }

    private static FrameLayout.LayoutParams at(int size, int gravity, int l, int t, int r, int b) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(size, size, gravity);
        p.setMargins(l, t, r, b);
        return p;
    }

    private static GradientDrawable round(int colour, float radius, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(colour);
        g.setCornerRadius(radius);
        if (stroke != 0) g.setStroke(1, stroke);
        return g;
    }

    private View zoomKey(final String text, final int dz) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(28);
        t.setTextColor(0xff222222);
        t.setGravity(Gravity.CENTER);
        t.setContentDescription(dz > 0 ? "Zoom in" : "Zoom out");
        t.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                map.zoomBy(dz, map.getWidth() / 2f, map.getHeight() / 2f);
            }
        });
        return t;
    }

    /** Compass up: the map turns so the way I face is up. It is drawn bigger than its box so no corner shows. */
    private void sizeMap() {
        int w = mapHolder.getWidth(), h = mapHolder.getHeight();
        if (w == 0 || h == 0) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) map.getLayoutParams();
        int want = prefs.walkieCompassUp() ? (int) Math.ceil(Math.hypot(w, h)) : -1;
        int ww = want > 0 ? want : FrameLayout.LayoutParams.MATCH_PARENT;
        if (lp.width != ww || lp.height != ww) {
            lp.width = ww;
            lp.height = ww;
            lp.gravity = Gravity.CENTER;
            map.setLayoutParams(lp);
        }
        applyRotation();
    }

    private void setCompassUp(boolean on) {
        prefs.setWalkieCompassUp(on);
        if (on && Float.isNaN(heading)) Toast.makeText(this, "Compass up: this phone has no compass reading yet", Toast.LENGTH_SHORT).show();
        else Toast.makeText(this, on ? "Compass up: the map turns with you" : "North up", Toast.LENGTH_SHORT).show();
        sizeMap();
    }

    private void applyRotation() {
        float want = prefs.walkieCompassUp() && !Float.isNaN(heading) ? -heading : 0;
        float diff = Math.abs(((want - shownRotation) % 360 + 540) % 360 - 180);
        if (diff >= 2 || (want == 0 && shownRotation != 0)) {
            shownRotation = want;
            map.setRotation(want);
        }
        // The compass needle shows where north is on screen.
        compass.angle = prefs.walkieCompassUp() ? shownRotation : 0;
        compass.lit = prefs.walkieCompassUp();
        compass.invalidate();
    }

    private final Runnable refreshMap = new Runnable() {
        @Override
        public void run() {
            renderMap();
        }
    };

    private void renderMap() {
        Location me = myPos == null ? null : myPos.location();
        List<TileMapView.Marker> marks = MapActivity.markers(this, me, thumbs);
        double[] dst = destination();
        if (dst != null) {
            marks.add(new TileMapView.Marker("Destination", dst[0], dst[1], 0xffe040fb, "dest", 28));
        }
        map.setMarkers(marks);
        map.setTracks(TrackUi.lines());
        map.setMeProblem(myPos == null ? null : myPos.problem());
        String s = map.speedText();
        if (s == null) {
            speed.setVisibility(View.GONE);
        } else {
            int sp = s.indexOf(' ');
            android.text.SpannableString t = new android.text.SpannableString(s);
            if (sp > 0) {
                t.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), 0, sp, 0);
                t.setSpan(new android.text.style.RelativeSizeSpan(1.35f), 0, sp, 0);
            }
            speed.setText(t);
            speed.setVisibility(View.VISIBLE);
        }
        if (dst == null) {
            destPill.setVisibility(View.GONE);
        } else {
            String where = prefs.destName();
            if (me != null) {
                double brg = Geo.bearing(me.getLatitude(), me.getLongitude(), dst[0], dst[1]);
                where += "  " + Geo.distance(Geo.distanceM(me.getLatitude(), me.getLongitude(), dst[0], dst[1])) + " " + Geo.compass(brg);
            }
            destPill.setText("⚑ " + where);
            destPill.setVisibility(View.VISIBLE);
        }
    }

    double[] destination() {
        return prefs.destination();
    }

    private void showEveryone() {
        double minLat = 90, maxLat = -90, minLon = 180, maxLon = -180;
        int n = 0;
        RadioService rs = RadioService.instance();
        RadioEngine e = rs == null ? null : rs.engine();
        List<double[]> pts = new ArrayList<double[]>();
        if (e != null) for (RadioEngine.Station st : e.stations()) if (!Double.isNaN(st.lat)) pts.add(new double[]{st.lat, st.lon});
        for (AtakBridge.Contact c : AtakBridge.contacts()) if (c.type != null && c.type.startsWith("a-f-G")) pts.add(new double[]{c.lat, c.lon});
        Location me = myPos.location();
        if (me != null) pts.add(new double[]{me.getLatitude(), me.getLongitude()});
        for (double[] p : pts) {
            minLat = Math.min(minLat, p[0]);
            maxLat = Math.max(maxLat, p[0]);
            minLon = Math.min(minLon, p[1]);
            maxLon = Math.max(maxLon, p[1]);
            n++;
        }
        if (n == 0) {
            Toast.makeText(this, "No one has shared a position yet", Toast.LENGTH_SHORT).show();
            return;
        }
        int w = mapHolder.getWidth(), h = mapHolder.getHeight();
        float tile = 256 * Math.max(1f, d / 1.5f);
        int zoom = 17;
        while (zoom > 3) {
            double pw = (Geo.lonToX(maxLon, zoom) - Geo.lonToX(minLon, zoom)) * tile;
            double ph = (Geo.latToY(minLat, zoom) - Geo.latToY(maxLat, zoom)) * tile;
            if (pw < w * 0.7 && ph < h * 0.7) break;
            zoom--;
        }
        map.center((minLat + maxLat) / 2, (minLon + maxLon) / 2, zoom);
    }

    /** A tapped person or map point: who or what, how far and which way, and when it was last heard. */
    private void markerInfo(TileMapView.Marker m) {
        Location me = myPos.location();
        StringBuilder s = new StringBuilder();
        String head = m.label;
        long now = System.currentTimeMillis();
        if (m.tag instanceof RadioEngine.Station) {
            RadioEngine.Station st = (RadioEngine.Station) m.tag;
            head = st.name;
            String stn = Contacts.statusName(st.status);
            if (stn.length() > 0) s.append(stn.equals("Stealth") ? "Busy" : stn).append('\n');
            s.append("Position sent ").append(ago(now - st.fixTimeMs)).append('\n');
            s.append("Last heard ").append(ago(now - st.lastSeenMs)).append('\n');
        } else if (m.tag instanceof AtakBridge.Contact) {
            s.append("TAK user, heard ").append(ago(now - ((AtakBridge.Contact) m.tag).heardAt)).append('\n');
        } else if (m.tag instanceof org.communitycomms.app.geo.Poi) {
            org.communitycomms.app.geo.Poi p = (org.communitycomms.app.geo.Poi) m.tag;
            head = org.communitycomms.app.geo.Poi.ICON_NAMES[Math.max(0, Math.min(org.communitycomms.app.geo.Poi.ICON_NAMES.length - 1, p.icon))];
            String note = org.communitycomms.app.geo.Poi.readable(p.note).trim();
            if (note.length() > 0) s.append(note).append('\n');
            if (p.creator != null && p.creator.length() > 0) s.append("From ").append(p.creator).append('\n');
            if (p.expiresAt == 0) s.append("Stays until removed\n");
            else s.append("Goes in ").append(left(p.expiresAt - now)).append('\n');
        }
        if (me != null) {
            double brg = Geo.bearing(me.getLatitude(), me.getLongitude(), m.lat, m.lon);
            s.append(Geo.distance(Geo.distanceM(me.getLatitude(), me.getLongitude(), m.lat, m.lon))).append(' ')
                    .append(Geo.compass(brg)).append(" (").append(Math.round(brg)).append("°) from me");
        }
        AlertDialog.Builder bld = new AlertDialog.Builder(this).setTitle(head).setMessage(s.toString().trim())
                .setPositiveButton(android.R.string.ok, null);
        if ("dest".equals(m.tag)) {
            bld.setNeutralButton("Clear destination", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface di, int w) {
                    prefs.setDestination(null, "");
                    renderMap();
                }
            });
        }
        if (m.tag instanceof org.communitycomms.app.geo.Poi) {
            final org.communitycomms.app.geo.Poi p = (org.communitycomms.app.geo.Poi) m.tag;
            bld.setNeutralButton("Delete", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface di, int w) {
                    confirmDelete(p);
                }
            });
        }
        bld.show();
    }

    private static String left(long ms) {
        if (ms <= 0) return "a moment";
        long min = (ms + 59999) / 60000;
        if (min < 60) return min + " min";
        long h = (min + 30) / 60;
        return h < 48 ? h + " h" : h / 24 + " days";
    }

    /** Deletes a map point for everyone (a newer copy that has already expired, as the full map does). */
    private void confirmDelete(final org.communitycomms.app.geo.Poi p) {
        new AlertDialog.Builder(this).setTitle("Delete this map point?")
                .setMessage("It goes from everyone's map.")
                .setPositiveButton("Delete", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int w) {
                        org.communitycomms.app.geo.Poi gone = org.communitycomms.app.geo.Poi.fromLine(p.toLine());
                        if (gone != null) {
                            gone.version++;
                            gone.expiresAt = System.currentTimeMillis() - 1;
                            gone.editor = prefs.callsign().length() == 0 ? "?" : prefs.callsign();
                            gone.note = org.communitycomms.app.geo.Poi.withQuiet(gone.note, true); // no spoken announcement
                            RadioService rs = RadioService.instance();
                            if (rs != null) rs.sendPoi(gone);
                        }
                        org.communitycomms.app.geo.PoiStore.get(WalkieActivity.this).remove(p.id);
                        renderMap();
                        Toast.makeText(WalkieActivity.this, "Map point deleted", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    static String ago(long ms) {
        if (ms < 0 || ms > 400L * 24 * 3600000) return "a while ago";
        long min = ms / 60000;
        if (min < 1) return "just now";
        if (min < 60) return min + " min ago";
        long h = min / 60;
        return h < 48 ? h + " h ago" : h / 24 + " days ago";
    }

    // ---- map controls (the layers button) ----

    private static final String[] VIEW_NAMES = {"Street", "Satellite", "Topo"};
    private static final int[] VIEW_PRESETS = {0, 1, 3};

    private void mapControls() {
        final org.communitycomms.app.geo.MapPrefs mp = new org.communitycomms.app.geo.MapPrefs(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(8), dp(18), dp(8));
        final AlertDialog[] dlg = new AlertDialog[1];
        box.addView(heading("MAP VIEW"));
        int cur = 0;
        for (int i = 0; i < VIEW_PRESETS.length; i++) if (VIEW_PRESETS[i] == mp.onlinePreset()) cur = i;
        if (org.communitycomms.app.geo.TrexMaps.enabled(this)) cur = -1;
        box.addView(segments(VIEW_NAMES, cur, new Picked() {
            @Override
            public void picked(int i) {
                org.communitycomms.app.geo.TrexMaps.setEnabled(WalkieActivity.this, false);
                mp.setOnline(VIEW_PRESETS[i], mp.customUrl());
                tilePrompt.apply();
            }
        }));
        box.addView(heading("MAP TURNS"));
        box.addView(segments(new String[]{"North up", "Compass up"}, prefs.walkieCompassUp() ? 1 : 0, new Picked() {
            @Override
            public void picked(int i) {
                setCompassUp(i == 1);
            }
        }));
        box.addView(heading("DESTINATION"));
        box.addView(menuRow("⚑  Set destination…", new Runnable() {
            @Override
            public void run() {
                dlg[0].dismiss();
                setDestination();
            }
        }));
        if (destination() != null) {
            box.addView(menuRow("✕  Clear destination", new Runnable() {
                @Override
                public void run() {
                    dlg[0].dismiss();
                    prefs.setDestination(null, "");
                    renderMap();
                }
            }));
        }
        box.addView(heading("MAPS FOR LATER"));
        box.addView(menuRow("↓  Download maps (zoom levels, range)…", new Runnable() {
            @Override
            public void run() {
                dlg[0].dismiss();
                org.communitycomms.app.geo.TilePrefetch.show(WalkieActivity.this, map.centerLat(), map.centerLon(), map.screenBox(), map.zoom(),
                        new Runnable() {
                            @Override
                            public void run() {
                                map.retryMissing();
                            }
                        });
            }
        }));
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(box);
        dlg[0] = new AlertDialog.Builder(this).setView(sv).create();
        dlg[0].show();
    }

    private interface Picked {
        void picked(int i);
    }

    private TextView heading(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(GOLD);
        t.setTextSize(14);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(12), 0, dp(6));
        return t;
    }

    private View menuRow(String s, final Runnable r) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(Color.WHITE);
        t.setTextSize(17);
        t.setPadding(0, dp(10), 0, dp(10));
        t.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                r.run();
            }
        });
        return t;
    }

    /** A row of choices like a segmented button: the chosen one gold. */
    private View segments(final String[] names, int chosen, final Picked p) {
        final LinearLayout row = new LinearLayout(this);
        row.setBackgroundDrawable(round(0x00000000, dp(10), 0xff8a96a3));
        final int[] sel = {chosen};
        final List<TextView> cells = new ArrayList<TextView>();
        final Runnable paint = new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < cells.size(); i++) {
                    TextView c = cells.get(i);
                    boolean on = i == sel[0];
                    c.setTextColor(on ? 0xff1a1a1a : Color.WHITE);
                    c.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                    c.setBackgroundDrawable(on ? round(GOLD, dp(9), 0) : null);
                }
            }
        };
        for (int i = 0; i < names.length; i++) {
            final int k = i;
            TextView c = new TextView(this);
            c.setText(names[i]);
            c.setTextSize(16);
            c.setGravity(Gravity.CENTER);
            c.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    sel[0] = k;
                    paint.run();
                    p.picked(k);
                }
            });
            cells.add(c);
            row.addView(c, new LinearLayout.LayoutParams(0, dp(46), 1));
        }
        paint.run();
        return row;
    }

    private void setDestination() {
        new AlertDialog.Builder(this).setTitle("Set destination")
                .setItems(new String[]{"At the + in the middle of the map", "Search for a place or street…"}, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int w) {
                        if (w == 0) {
                            prefs.setDestination(new double[]{map.centerLat(), map.centerLon()}, "Destination");
                            renderMap();
                            return;
                        }
                        MapSearch.show(WalkieActivity.this, map.centerLat(), map.centerLon(), new MapSearch.Go() {
                            @Override
                            public void to(double lat, double lon, int zoom, String label) {
                                prefs.setDestination(new double[]{lat, lon}, label == null || label.length() == 0 ? "Destination" : label);
                                map.center(lat, lon, Math.max(zoom, 13));
                                renderMap();
                            }
                        });
                    }
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    // ---- the round PTT and its four tiles ----

    private View controls() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(land ? 10 : 14), dp(12), dp(6));
        Cluster cl = new Cluster(this);
        statusTile = new Tile(this, 0, Tile.DOT);
        shareTile = new Tile(this, 1, Tile.PIN);
        poiTile = new Tile(this, 2, Tile.ADD_PIN);
        chatTile = new Tile(this, 3, Tile.CHAT);
        poiTile.title = "Add POI";
        poiTile.sub = "mark a place";
        chatTile.title = "Chat";
        statusTile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                chooseStatus();
            }
        });
        shareTile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleShare();
            }
        });
        poiTile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // At my position, or at the + if the map was moved by hand.
                Location me = myPos.location();
                double[] here = me != null ? new double[]{me.getLatitude(), me.getLongitude()} : null;
                double[] cross = {map.centerLat(), map.centerLon()};
                double[] at = here == null || (Geo.distanceM(here[0], here[1], cross[0], cross[1]) > metresPerPx() * 40) ? cross : here;
                WalkiePoi.pick(WalkieActivity.this, at[0], at[1], refreshMap);
            }
        });
        chatTile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(WalkieActivity.this, ChatActivity.class));
            }
        });
        ptt = new Ptt(this);
        cl.addView(statusTile);
        cl.addView(shareTile);
        cl.addView(poiTile);
        cl.addView(chatTile);
        cl.addView(ptt);
        box.addView(cl, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        statusLine = new TextView(this);
        statusLine.setTextSize(18);
        statusLine.setGravity(Gravity.CENTER);
        statusLine.setSingleLine(true);
        statusLine.setEllipsize(android.text.TextUtils.TruncateAt.END);
        statusLine.setPadding(0, dp(6), 0, dp(4));
        statusLine.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (needsMic()) startActivity(new Intent(WalkieActivity.this, PermissionsActivity.class));
                else if (quietFromVolume()) {
                    MainActivity.turnVolumeUp(WalkieActivity.this);
                    renderTiles();
                }
            }
        });
        box.addView(statusLine, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return box;
    }

    private double metresPerPx() {
        double lat = map.centerLat();
        return 156543.03 * Math.cos(Math.toRadians(lat)) / (1 << map.zoom()) / Math.max(1f, d / 1.5f);
    }

    private void chooseStatus() {
        final int[] codes = {RadioEngine.STATUS_AVAILABLE, RadioEngine.STATUS_STEALTH, RadioEngine.STATUS_AWAY};
        String[] names = {"Available", "Busy: no sound or ringing, voice saved in Chat",
                "Away: with the screen off the phone sleeps and checks in by itself"};
        int cur = 0;
        for (int i = 0; i < codes.length; i++) if (codes[i] == prefs.status()) cur = i;
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        if (quietFromVolume()) {
            // (a message would hide the list, so the title says it)
            b.setPositiveButton("Turn the volume up", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface di, int w) {
                    MainActivity.turnVolumeUp(WalkieActivity.this);
                    renderTiles();
                }
            });
        }
        b.setTitle(quietFromVolume() ? "Stealth while " + MainActivity.quietWord(this).toLowerCase(java.util.Locale.US)
                + ": voice to Chat" : "My status")
                .setSingleChoiceItems(names, cur, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int which) {
                        di.dismiss();
                        RadioService s = RadioService.instance();
                        if (s != null) s.chooseStatus(codes[which]);
                        else prefs.setStatus(codes[which]);
                        renderTiles();
                    }
                })
                .setNeutralButton("Exit app…", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int w) {
                        MainActivity.confirmExit(WalkieActivity.this);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void toggleShare() {
        RadioService s = RadioService.instance();
        if (prefs.walkieTak()) { // TAK mode: TAK's own position sharing (CoT, every 30 s, not encrypted)
            if (prefs.atakPosition()) {
                getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("atakPosition", false).commit();
                Toast.makeText(this, "Stopped sharing your location with TAK (TAK lists you by callsign only)", Toast.LENGTH_SHORT).show();
                renderTiles();
                return;
            }
            new AlertDialog.Builder(this).setTitle("Share your location with TAK?")
                    .setMessage("Your position goes to TAK and OpenMANET users on the mesh every 30 s, NOT encrypted: anyone on "
                            + "the network can see it. Tap Location again to stop.")
                    .setPositiveButton("Share with TAK", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface di, int w) {
                            getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("atakPosition", true).commit();
                            Location l = myPos.location();
                            boolean now = l != null && AtakBridge.sendPositionOnce(l); // the first one straight away
                            Toast.makeText(WalkieActivity.this, now ? "Sharing your location with TAK (sent now, then every 30 s)"
                                    : "Sharing your location with TAK every 30 s", Toast.LENGTH_SHORT).show();
                            renderTiles();
                        }
                    })
                    .setNegativeButton(android.R.string.cancel, null).show();
            return;
        }
        if (s == null || s.engine() == null) {
            Toast.makeText(this, "Not on the channel yet", Toast.LENGTH_SHORT).show();
            return;
        }
        if (s.rapidShareLeftMs() > 0) {
            s.setRapidShare(false);
            Toast.makeText(this, "Stopped sharing your location", Toast.LENGTH_SHORT).show();
        } else if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION,
                    android.Manifest.permission.ACCESS_COARSE_LOCATION}, 61);
            Toast.makeText(this, "Allow location, then tap Share location again", Toast.LENGTH_LONG).show();
            return;
        } else {
            s.setRapidShareUntilStopped();
            Toast.makeText(this, "Sharing your location every 30 s until you tap it again", Toast.LENGTH_SHORT).show();
        }
        renderTiles();
    }

    /** Stealth only because the volume (or silent / vibrate) is all the way down, not a status picked. */
    private boolean quietFromVolume() {
        RadioService s = RadioService.instance();
        return s != null && s.stealthFromVolume();
    }

    private boolean sharing() {
        if (prefs.walkieTak()) return prefs.atakPosition();
        RadioService s = RadioService.instance();
        return s != null && s.rapidShareLeftMs() > 0;
    }

    private void renderTiles() {
        int st = prefs.status();
        boolean quiet = quietFromVolume();
        statusTile.title = st == RadioEngine.STATUS_AWAY ? "Away" : st == RadioEngine.STATUS_STEALTH ? "Busy" : "Available";
        // Volume all the way down: the phone is really in stealth (voice goes to Chat), so say so beside Available.
        statusTile.sub = quiet ? "Stealth: " + MainActivity.quietWord(this) : "Status";
        statusTile.subColour = quiet ? 0xffffb74d : GREY_TEXT;
        statusTile.dot = quiet ? 0xffffb74d : st == RadioEngine.STATUS_AWAY ? 0xffffd54f : st == RadioEngine.STATUS_STEALTH ? 0xffff7043 : GREEN;
        boolean sh = sharing();
        shareTile.title = "Location";
        boolean takMode = prefs.walkieTak();
        shareTile.sub = takMode ? (sh ? "Sharing with TAK" : "TAK sharing off") : sh ? "Sharing" : "sharing off";
        shareTile.subColour = sh ? GREEN : GREY_TEXT;
        int n = org.communitycomms.app.msg.MessageLog.unread;
        chatTile.badge = n;
        chatTile.sub = n == 1 ? "message" : "messages";
        statusTile.invalidate();
        shareTile.invalidate();
        poiTile.invalidate();
        chatTile.invalidate();
        if (miniStatus != null) { // the shrunk panel: status colour box, Chat with its count
            miniStatus.setText(quiet ? "Stealth\n" + MainActivity.quietWord(this) : statusTile.title);
            miniStatus.setTextSize(quiet ? 14 : 16);
            miniStatus.setTextColor(st == RadioEngine.STATUS_AVAILABLE ? 0xff0f1f16 : Color.WHITE);
            miniStatus.setBackgroundDrawable(round(quiet ? 0xffffb74d : st == RadioEngine.STATUS_AWAY ? 0xff6b7480 : st == RadioEngine.STATUS_STEALTH ? 0xffe0902a : 0xff4caf50, dp(12), 0));
            miniChat.setText(n > 0 ? "Chat " + (n > 99 ? "99+" : String.valueOf(n)) : "Chat");
            miniChat.setTextColor(Color.WHITE);
            miniChat.setBackgroundDrawable(round(n > 0 ? 0xffc62828 : TILE, dp(12), TILE_EDGE));
        }
    }

    // ---- on air ----

    private boolean needsMic() {
        return Build.VERSION.SDK_INT >= 23 && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private long offAirSince;

    /** Keeps the one channel on air: joins when off air for a few seconds, or when settings changed it. */
    private void keepOnAir() {
        int slot = prefs.walkieSlot();
        String key = prefs.channel(slot);
        if (key.length() == 0 || needsMic()) return;
        RadioService s = RadioService.instance();
        if (s == null) {
            Intent i = new Intent(this, RadioService.class);
            try {
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
                else startService(i);
            } catch (RuntimeException ignored) { // not allowed from the background: tried again next tick
            }
            return;
        }
        boolean onAir = s.engine() != null || s.compat() != null;
        boolean wrongKind = (slot == Prefs.SLOT_OPENMANET) != (s.compat() != null) && onAir;
        long now = System.currentTimeMillis();
        if (onAir && !wrongKind && !rejoin) {
            offAirSince = 0;
            return;
        }
        if (!onAir && !rejoin) {
            if (offAirSince == 0) offAirSince = now;
            if (now - offAirSince < 4000) return; // the home screen may be joining already
        }
        rejoin = false;
        offAirSince = now;
        prefs.setActiveSlot(slot);
        PinLock.rememberChannel(this, key);
        if (slot == Prefs.SLOT_OPENMANET) s.joinCompat(key);
        else s.join(key, prefs.airName(), prefs.netMode(), prefs.port(), prefs.extraPeers());
    }

    private boolean transmitting() {
        if (org.communitycomms.app.audio.BurstVoice.recording()) return true;
        RadioService s = RadioService.instance();
        if (s == null) return false;
        CompatVoice c = s.compat();
        if (c != null) return c.isTransmitting();
        RadioEngine e = s.engine();
        return e != null && e.isTransmitting();
    }

    void pttDown(boolean down) {
        RadioService s = RadioService.instance();
        if (down && prefs.radioSilent()) {
            Toast.makeText(this, "Radio silent: not transmitting", Toast.LENGTH_SHORT).show();
            return;
        }
        if (s == null || (s.engine() == null && s.compat() == null)) {
            if (down) Toast.makeText(this, statusText(), Toast.LENGTH_SHORT).show();
            return;
        }
        RadioEngine e = s.engine();
        if (down && e != null && e.listenOnly()) {
            Toast.makeText(this, "Listen-only key: you can hear this channel, but not talk on it", Toast.LENGTH_LONG).show();
            return;
        }
        s.hardwarePtt(down);
        renderStatus();
    }

    private String statusText() {
        int slot = prefs.walkieSlot();
        if (prefs.channel(slot).length() == 0) return "No channel key yet: tap ⚙ Settings";
        if (needsMic()) return "Allow the microphone (tap here)";
        RadioService s = RadioService.instance();
        if (Conference.inCall) return Conference.muted ? "Conference call: muted (tap the top of the button to talk)"
                : "Conference call: live, your microphone is open";
        if (s == null || (s.engine() == null && s.compat() == null)) return "Joining the channel…";
        if (PrivateCall.state == PrivateCall.ACTIVE) return transmitting() ? "Talking privately to " + PrivateCall.peer
                : "Private call with " + PrivateCall.peer + ": only you two hear it";
        if (transmitting()) return org.communitycomms.app.audio.BurstVoice.recording() ? "Recording… let go to send" : "Talking…";
        long now = System.currentTimeMillis();
        List<String> talking = new ArrayList<String>();
        CompatVoice c = s.compat();
        if (c != null) {
            for (CompatVoice.Talker t : c.talkers()) if (t.talking(now)) talking.add(t.label());
        }
        RadioEngine e = s.engine();
        if (e != null) for (RadioEngine.Station st : e.stations()) if (st.isTalking(now)) talking.add(st.name);
        if (!talking.isEmpty()) return android.text.TextUtils.join(", ", talking) + " is talking…";
        if (quietFromVolume()) return MainActivity.quietWord(this) + ": voice goes to Chat (tap to turn up)";
        if (prefs.status() == RadioEngine.STATUS_STEALTH) return "Busy: quiet, voice is saved in Chat";
        if (prefs.status() == RadioEngine.STATUS_AWAY) return "Away";
        if (hereCount() == 0) return "No one here yet";
        return prefs.walkieOnScreenPtt() ? "Hold the button to talk" : "Use your PTT button to talk";
    }

    private int hereCount() {
        int n = Contacts.get(this).onlineCount();
        if (prefs.walkieTak()) {
            long now = System.currentTimeMillis();
            for (AtakBridge.Contact c : AtakBridge.contacts()) if (now - c.heardAt < 5 * 60000) n++;
        }
        return n;
    }

    private void renderStatus() {
        String t = statusText();
        statusLine.setText(t);
        boolean tx = transmitting();
        long now = System.currentTimeMillis();
        if (!tx) txSince = 0;
        else if (txSince == 0) txSince = now;
        if (tx && prefs.latch()) { // tap to start / tap to end: say so, with the time left before the safety stop
            long left = Math.max(0, prefs.walkieTxLimitSec() - (now - txSince) / 1000);
            t = "ON AIR: tap the button to end (stops by itself in " + left + " s)";
            statusLine.setText(t);
        }
        if (tx != barRed) { // the title bar turns red while this phone is on air
            barRed = tx;
            titleBar.setBackgroundColor(tx ? 0xffc62828 : BAR);
        }
        statusLine.setTextColor(tx ? 0xffff8a80 : t.endsWith("is talking…") ? 0xffa5d6a7 : t.endsWith("(tap to turn up)") ? 0xffffb74d : GREY_TEXT);
        for (Ptt p : new Ptt[]{ptt, miniPtt}) {
            if (p.tx != tx) {
                p.tx = tx;
                p.invalidate();
            }
        }
    }

    /** " · relay" while the relay server is connected, " · relay off" while one is set but out of reach. */
    private String relayWord() {
        if (!prefs.vpsSetUp()) return "";
        org.communitycomms.app.net.Tunnel.Client v = org.communitycomms.app.net.Tunnel.vps;
        return v != null && v.connected() ? " · relay" : " · relay off";
    }

    private void whoIsHere() {
        long now = System.currentTimeMillis();
        List<String> names = new ArrayList<String>();
        for (Contacts.Contact c : Contacts.get(this).all()) {
            if (!c.online(now)) continue;
            String st = Contacts.statusName(c.status);
            names.add(c.name + (st.length() > 0 && !st.equals("Available") ? " · " + (st.equals("Stealth") ? "Busy" : st) : ""));
        }
        if (prefs.walkieTak()) for (AtakBridge.Contact c : AtakBridge.contacts()) if (now - c.heardAt < 5 * 60000) names.add(c.callsign + " (TAK)");
        new AlertDialog.Builder(this).setTitle(names.size() + " here")
                .setMessage(names.isEmpty() ? "No one has been heard on the channel yet." : android.text.TextUtils.join("\n", names))
                .setPositiveButton(android.R.string.ok, null).show();
    }

    private int ticks;
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            renderStatus();
            if (ticks % 3 == 0) {
                keepOnAir();
                renderTiles();
                int n = hereCount();
                here.setText("● " + n + " here" + relayWord());
                title.setText(channelTitle(prefs));
            }
            if (ticks % 7 == 0) renderMap();
            if (ticks % 3 == 1) {
                confBar.refresh();
                privBar.refresh();
                ptt.invalidate(); // split / Mute / Leave follow the call
                miniPtt.invalidate();
            }
            ticks++;
            handler.postDelayed(this, 330);
        }
    };

    // ---- black screen by itself after a while without a touch ----

    private final Runnable goBlack = new Runnable() {
        @Override
        public void run() {
            if (hasWindowFocus()) LightDiscipline.blackout(WalkieActivity.this);
            else restartBlackTimer();
        }
    };

    private void restartBlackTimer() {
        handler.removeCallbacks(goBlack);
        int s = prefs.blackAfterSec();
        if (s > 0) handler.postDelayed(goBlack, s * 1000L);
    }

    @Override
    public void onUserInteraction() {
        super.onUserInteraction();
        restartBlackTimer();
    }

    @Override
    protected void onResume() {
        super.onResume();
        RadioService.appSeen(this);
        if (!prefs.walkie()) { // switched to Simple or Advanced
            finish();
            return;
        }
        enter(this);
        if (PowerMode.letScreenSleep() && !ScreenAwake.on()) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        blackBtn.setVisibility(prefs.blackScreenButton() ? View.VISIBLE : View.GONE);
        ptt.enabled = prefs.walkieOnScreenPtt();
        ptt.invalidate();
        miniPtt.enabled = ptt.enabled;
        miniPtt.invalidate();
        tilePrompt.resume();
        myPos.start();
        sizeMap();
        renderMap();
        renderTiles();
        title.setText(channelTitle(prefs));
        here.setText("● " + hereCount() + " here" + relayWord());
        handler.removeCallbacks(tick);
        handler.post(tick);
        restartBlackTimer();
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(tick);
        handler.removeCallbacks(goBlack);
        if ((ptt != null && ptt.held) || (miniPtt != null && miniPtt.held)) {
            ptt.held = false;
            miniPtt.held = false;
            pttDown(false);
        }
        if (tilePrompt != null) tilePrompt.pause();
        if (myPos != null) myPos.stop();
        if (map != null) new org.communitycomms.app.geo.MapPrefs(this).saveView(map.centerLat(), map.centerLon(), map.zoom());
        super.onPause();
    }

    /** Back leaves the app running (on air) and shows the phone's home screen. */
    @Override
    public void onBackPressed() {
        moveTaskToBack(true);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent ev) {
        int code = ev.getKeyCode();
        if (code != KeyEvent.KEYCODE_UNKNOWN && code == prefs.pttKey()) {
            if (ev.getAction() == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) pttDown(true);
            else if (ev.getAction() == KeyEvent.ACTION_UP) pttDown(false);
            return true;
        }
        return super.dispatchKeyEvent(ev);
    }

    // ---- drawn views ----

    /** A small round button: on the map (white) or in the title bar (dark). */
    static final class RoundButton extends View {
        static final int COMPASS = 0, LAYERS = 1, EVERYONE = 2, ME = 3, BLACK = 4, GEAR = 5;
        final int kind;
        final boolean light;
        float angle;
        boolean lit;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        RoundButton(Context c, int kind, boolean light) {
            super(c);
            this.kind = kind;
            this.light = light;
            setClickable(true);
            setFocusable(true);
        }

        @Override
        protected void drawableStateChanged() {
            super.drawableStateChanged();
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), cx = w / 2, cy = h / 2, r = Math.min(w, h) / 2 - 2;
            float dd = getResources().getDisplayMetrics().density;
            p.setStyle(Paint.Style.FILL);
            p.setShader(null);
            if (light) {
                p.setColor(0x40000000);
                c.drawCircle(cx, cy + dd, r, p);
                p.setColor(isPressed() ? 0xffdde3ea : lit ? 0xfffff3cf : 0xfff8f8f8);
            } else {
                p.setColor(isPressed() ? 0xff3f4752 : 0xff2d333b);
            }
            c.drawCircle(cx, cy, r, p);
            switch (kind) {
                case COMPASS:
                    c.save();
                    c.rotate(angle, cx, cy);
                    path.reset();
                    path.moveTo(cx, cy - r * 0.78f);
                    path.lineTo(cx + r * 0.28f, cy);
                    path.lineTo(cx - r * 0.28f, cy);
                    path.close();
                    p.setColor(0xffe53935);
                    c.drawPath(path, p);
                    path.reset();
                    path.moveTo(cx, cy + r * 0.78f);
                    path.lineTo(cx + r * 0.28f, cy);
                    path.lineTo(cx - r * 0.28f, cy);
                    path.close();
                    p.setColor(0xff9e9e9e);
                    c.drawPath(path, p);
                    p.setColor(Color.WHITE);
                    p.setTextSize(r * 0.42f);
                    p.setTypeface(Typeface.DEFAULT_BOLD);
                    p.setTextAlign(Paint.Align.CENTER);
                    c.drawText("N", cx, cy - r * 0.22f, p);
                    c.restore();
                    break;
                case LAYERS:
                    int[] cols = {0xff3a3f45, 0xff3a3f45, 0xff2f7de1};
                    for (int i = 2; i >= 0; i--) {
                        float oy = cy + (i - 1) * r * 0.26f * -1 + r * 0.05f;
                        if (i == 2) oy = cy - r * 0.2f;
                        else if (i == 1) oy = cy + r * 0.05f;
                        else oy = cy + r * 0.3f;
                        path.reset();
                        path.moveTo(cx, oy - r * 0.3f);
                        path.lineTo(cx + r * 0.62f, oy);
                        path.lineTo(cx, oy + r * 0.3f);
                        path.lineTo(cx - r * 0.62f, oy);
                        path.close();
                        p.setStyle(i == 2 ? Paint.Style.FILL : Paint.Style.STROKE);
                        p.setStrokeWidth(r * 0.09f);
                        p.setColor(cols[i]);
                        c.drawPath(path, p);
                    }
                    p.setStyle(Paint.Style.FILL);
                    break;
                case EVERYONE:
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(r * 0.1f);
                    p.setColor(0xff333333);
                    float a = r * 0.6f, l = r * 0.25f;
                    for (int sx = -1; sx <= 1; sx += 2) {
                        for (int sy = -1; sy <= 1; sy += 2) {
                            c.drawLine(cx + sx * a, cy + sy * a, cx + sx * (a - l), cy + sy * a, p);
                            c.drawLine(cx + sx * a, cy + sy * a, cx + sx * a, cy + sy * (a - l), p);
                        }
                    }
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(0xff43c35a);
                    c.drawCircle(cx - r * 0.2f, cy - r * 0.12f, r * 0.12f, p);
                    c.drawCircle(cx + r * 0.2f, cy - r * 0.18f, r * 0.12f, p);
                    p.setColor(0xff2979ff);
                    c.drawCircle(cx, cy + r * 0.16f, r * 0.12f, p);
                    break;
                case ME:
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(r * 0.1f);
                    p.setColor(0xff333333);
                    c.drawCircle(cx, cy, r * 0.48f, p);
                    c.drawLine(cx, cy - r * 0.78f, cx, cy - r * 0.48f, p);
                    c.drawLine(cx, cy + r * 0.48f, cx, cy + r * 0.78f, p);
                    c.drawLine(cx - r * 0.78f, cy, cx - r * 0.48f, cy, p);
                    c.drawLine(cx + r * 0.48f, cy, cx + r * 0.78f, cy, p);
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(0xff2979ff);
                    c.drawCircle(cx, cy, r * 0.28f, p);
                    break;
                case BLACK:
                    RectF ph = new RectF(cx - r * 0.3f, cy - r * 0.5f, cx + r * 0.3f, cy + r * 0.5f);
                    p.setColor(0xfff0c75e);
                    c.drawRoundRect(ph, r * 0.1f, r * 0.1f, p);
                    p.setColor(0xff111111);
                    ph.inset(r * 0.07f, r * 0.1f);
                    c.drawRect(ph, p);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(r * 0.07f);
                    p.setColor(0xfff0c75e);
                    RectF arc = new RectF(cx - r * 0.17f, cy - r * 0.15f, cx + r * 0.17f, cy + r * 0.19f);
                    c.drawArc(arc, -60, 300, false, p);
                    c.drawLine(cx, cy - r * 0.22f, cx, cy, p);
                    p.setStyle(Paint.Style.FILL);
                    break;
                case GEAR:
                    p.setColor(0xffe6e9ed);
                    for (int i = 0; i < 8; i++) {
                        c.save();
                        c.rotate(i * 45, cx, cy);
                        c.drawRect(cx - r * 0.11f, cy - r * 0.6f, cx + r * 0.11f, cy - r * 0.3f, p);
                        c.restore();
                    }
                    c.drawCircle(cx, cy, r * 0.42f, p);
                    p.setColor(0xff2d333b);
                    c.drawCircle(cx, cy, r * 0.17f, p);
                    break;
                default:
                    break;
            }
        }
    }

    /** One of the four tiles around the PTT. corner: 0 top left, 1 top right, 2 bottom left, 3 bottom right. */
    static final class Tile extends View {
        static final int DOT = 0, PIN = 1, ADD_PIN = 2, CHAT = 3;
        final int corner, icon;
        String title = "", sub = "";
        int dot = 0xff66d17a, subColour = GREY_TEXT, badge;
        /** The PTT circle in this tile's own coordinates (set by the cluster), so the words keep clear of it. */
        float ccx, ccy, cr;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF r = new RectF();

        Tile(Context c, int corner, int icon) {
            super(c);
            this.corner = corner;
            this.icon = icon;
            setClickable(true);
            setFocusable(true);
        }

        @Override
        protected void drawableStateChanged() {
            super.drawableStateChanged();
            invalidate();
        }

        /** Room for a line at height y (its top and bottom) between the tile's edge and the circle. */
        private float room(float top, float bottom, float pad, boolean left) {
            float w = getWidth();
            float edge = left ? pad : w - pad;
            float near = left ? w : 0;
            for (float y : new float[]{top, bottom, (top + bottom) / 2}) {
                float dy = Math.abs(y - ccy);
                if (dy < cr) {
                    float dx = (float) Math.sqrt(cr * cr - dy * dy);
                    float x = left ? ccx - dx - pad * 0.4f : ccx + dx + pad * 0.4f;
                    near = left ? Math.min(near, x) : Math.max(near, x);
                }
            }
            return Math.max(0, left ? near - edge : edge - near);
        }

        private float fit(String s, float size, float max) {
            p.setTextSize(size);
            while (size > 9 && p.measureText(s) > max) {
                size -= 1;
                p.setTextSize(size);
            }
            return size;
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float dd = getResources().getDisplayMetrics().density;
            r.set(1, 1, w - 1, h - 1);
            p.setStyle(Paint.Style.FILL);
            p.setColor(isPressed() ? 0xff38404b : TILE);
            c.drawRoundRect(r, 20 * dd, 20 * dd, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dd);
            p.setColor(TILE_EDGE);
            c.drawRoundRect(r, 20 * dd, 20 * dd, p);
            p.setStyle(Paint.Style.FILL);
            boolean left = corner == 0 || corner == 2, top = corner < 2;
            float pad = Math.min(w, h) * 0.12f;
            float titleSize = Math.min(24 * dd, h * 0.15f), subSize = titleSize * 0.7f, iconR = titleSize * 0.5f;
            float lineGap = titleSize * 0.35f;
            float blockH = iconR * 2 + lineGap + titleSize + lineGap * 0.6f + subSize;
            float y0 = top ? pad : h - pad - blockH;
            // icon
            float iy = y0 + iconR, ix = left ? pad + iconR : w - pad - iconR;
            drawIcon(c, ix, iy, iconR);
            // title (and the chat badge)
            float ty = y0 + iconR * 2 + lineGap;
            String badgeText = badge > 0 ? (badge > 99 ? "99+" : String.valueOf(badge)) : null;
            p.setTypeface(Typeface.DEFAULT_BOLD);
            float badgeW = 0;
            if (badgeText != null) {
                p.setTextSize(titleSize * 0.62f);
                badgeW = Math.max(titleSize * 0.95f, p.measureText(badgeText) + titleSize * 0.5f) + titleSize * 0.2f;
            }
            float max = room(ty, ty + titleSize, pad, left) - badgeW;
            float ts = fit(title, titleSize, max);
            p.setColor(Color.WHITE);
            float tw = p.measureText(title);
            float tx = left ? pad : w - pad - tw - badgeW;
            c.drawText(title, tx, ty + titleSize * 0.85f, p);
            if (badgeText != null) {
                float bx = tx + tw + titleSize * 0.2f, bh = titleSize * 0.9f, bw = badgeW - titleSize * 0.2f;
                RectF br = new RectF(bx, ty + titleSize * 0.05f, bx + bw, ty + titleSize * 0.05f + bh);
                p.setColor(0xffe53935);
                c.drawRoundRect(br, bh / 2, bh / 2, p);
                p.setColor(Color.WHITE);
                p.setTextSize(titleSize * 0.62f);
                float bt = p.measureText(badgeText);
                c.drawText(badgeText, br.centerX() - bt / 2, br.centerY() + titleSize * 0.22f, p);
            }
            // subtitle
            p.setTypeface(Typeface.DEFAULT);
            float sy = ty + titleSize + lineGap * 0.6f;
            float ss = fit(sub, subSize, room(sy, sy + subSize, pad, left));
            p.setColor(subColour);
            float sw = p.measureText(sub);
            c.drawText(sub, left ? pad : w - pad - sw, sy + ss * 0.85f, p);
        }

        private void drawIcon(Canvas c, float x, float y, float s) {
            p.setStyle(Paint.Style.FILL);
            switch (icon) {
                case DOT:
                    p.setColor(dot);
                    c.drawCircle(x, y, s * 0.8f, p);
                    break;
                case PIN:
                case ADD_PIN:
                    p.setColor(icon == PIN ? 0xff42a5f5 : 0xfff0c75e);
                    path.reset();
                    path.addCircle(x, y - s * 0.25f, s * 0.6f, Path.Direction.CW);
                    c.drawPath(path, p);
                    path.reset();
                    path.moveTo(x - s * 0.52f, y);
                    path.lineTo(x + s * 0.52f, y);
                    path.lineTo(x, y + s * 0.95f);
                    path.close();
                    c.drawPath(path, p);
                    p.setColor(icon == PIN ? 0xff1e2329 : 0xff1e2329);
                    if (icon == PIN) {
                        c.drawCircle(x, y - s * 0.25f, s * 0.22f, p);
                    } else {
                        p.setStrokeWidth(s * 0.16f);
                        c.drawLine(x - s * 0.28f, y - s * 0.25f, x + s * 0.28f, y - s * 0.25f, p);
                        c.drawLine(x, y - s * 0.53f, x, y + s * 0.03f, p);
                    }
                    break;
                case CHAT:
                    p.setColor(0xffdfe3e8);
                    RectF b = new RectF(x - s * 0.9f, y - s * 0.65f, x + s * 0.9f, y + s * 0.45f);
                    c.drawRect(b, p);
                    path.reset();
                    path.moveTo(x - s * 0.6f, y + s * 0.4f);
                    path.lineTo(x - s * 0.6f, y + s * 0.85f);
                    path.lineTo(x - s * 0.15f, y + s * 0.4f);
                    path.close();
                    c.drawPath(path, p);
                    break;
                default:
                    break;
            }
        }
    }

    /** The big round PTT with a dark ring that cuts into the tiles. Only touches inside the circle count. */
    final class Ptt extends View {
        boolean tx, held, enabled = true, mini;
        float cr;

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            if (mini) cr = Math.min(w, h) / 2f; // the shrunk panel's small PTT fills its own box
        }
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Ptt(Context c) {
            super(c);
            setContentDescription("Push to talk");
        }

        private boolean confZone;

        /** The lower third starts / leaves a conference call when conference calls are on. */
        private boolean split() {
            return !mini && Conference.usable(getContext()); // the small PTT (shrunk panel) is never split
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, inner = cr * 0.86f;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (Math.hypot(e.getX() - cx, e.getY() - cy) > cr * 0.9f) return false; // a tile's corner
                    confZone = split() && e.getY() > cy + inner / 3f;
                    if (confZone) return true; // acted on when let go
                    if (Conference.inCall) { // in a call the top is Mute / Unmute
                        Conference.toggleMute();
                        invalidate();
                        return true;
                    }
                    if (!enabled) {
                        Toast.makeText(getContext(), "The on-screen PTT is off: use your PTT button (Settings)", Toast.LENGTH_SHORT).show();
                        return true;
                    }
                    held = true;
                    pttDown(true);
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (confZone) {
                        confZone = false;
                        if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                            if (Conference.inCall) Conference.leave(getContext());
                            else Conference.askStart(WalkieActivity.this, null);
                            invalidate();
                        }
                        return true;
                    }
                    if (held) {
                        held = false;
                        pttDown(false);
                        invalidate();
                    }
                    return true;
                default:
                    return true;
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, r = cr;
            float dd = getResources().getDisplayMetrics().density;
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor(BG);
            c.drawCircle(cx, cy, r, p);
            float inner = r * 0.86f;
            boolean split = split(), call = Conference.inCall;
            if (!enabled && !call && !split) {
                p.setColor(0xff262c34);
                c.drawCircle(cx, cy, inner * 0.8f, p);
                p.setColor(GREY_TEXT);
                p.setTypeface(Typeface.DEFAULT_BOLD);
                p.setTextAlign(Paint.Align.CENTER);
                p.setTextSize(inner * 0.16f);
                c.drawText("PTT button", cx, cy - inner * 0.02f, p);
                p.setTypeface(Typeface.DEFAULT);
                p.setTextSize(inner * 0.13f);
                c.drawText("(on-screen off)", cx, cy + inner * 0.2f, p);
                p.setTextAlign(Paint.Align.LEFT);
                return;
            }
            boolean on = tx || held;
            float line = split ? cy + inner / 3f : cy + inner + 1;
            // the PTT (or, in a call, Mute / Unmute): the whole circle, or its top two thirds
            c.save();
            c.clipRect(cx - inner - 2, cy - inner - 2, cx + inner + 2, line);
            int c1, c2;
            if (call) {
                c1 = Conference.muted ? 0xff8a929c : 0xff66bb6a;
                c2 = Conference.muted ? 0xff4a525c : 0xff2e7d32;
            } else if (!enabled) {
                c1 = 0xff3a424d;
                c2 = 0xff262c34;
            } else {
                c1 = on ? 0xffff6e40 : 0xffd83a30;
                c2 = on ? 0xffc62828 : 0xff9c1a15;
            }
            p.setShader(new RadialGradient(cx - inner * 0.3f, cy - inner * 0.35f, inner * 1.4f, c1, c2, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, inner, p);
            p.setShader(null);
            c.restore();
            if (split) { // the lower third: conference call logo (start), or Leave in a call
                c.save();
                c.clipRect(cx - inner - 2, line, cx + inner + 2, cy + inner + 2);
                p.setColor(call ? 0xffb71c1c : 0xff1e5631);
                c.drawCircle(cx, cy, inner, p);
                c.restore();
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2 * dd, inner * 0.025f));
                p.setColor(GOLD);
                float half = (float) Math.sqrt(Math.max(0, inner * inner - (line - cy) * (line - cy)));
                c.drawLine(cx - half, line, cx + half, line, p);
                p.setStyle(Paint.Style.FILL);
                float lc = (line + cy + inner) / 2f, ls = (cy + inner - line) * 0.62f;
                if (call) {
                    p.setColor(Color.WHITE);
                    p.setTypeface(Typeface.DEFAULT_BOLD);
                    p.setTextAlign(Paint.Align.CENTER);
                    p.setTextSize(ls * 0.42f);
                    c.drawText("LEAVE", cx, lc + ls * 0.15f, p);
                    p.setTextAlign(Paint.Align.LEFT);
                } else {
                    Conference.drawLogo(c, cx, lc + ls * 0.05f, ls, Color.WHITE);
                }
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(3 * dd, inner * 0.035f));
            p.setColor(on || call ? 0xffffffff : GOLD);
            c.drawCircle(cx, cy, inner, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(enabled || call ? Color.WHITE : GREY_TEXT);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextAlign(Paint.Align.CENTER);
            boolean tap = prefs.latch();
            String[] words;
            if (call) {
                words = Conference.muted ? new String[]{"MUTED", "TAP TO", "TALK"} : new String[]{"LIVE", "TAP TO", "MUTE"};
                if (mini) words = new String[]{Conference.muted ? "MUTED" : "LIVE"};
            } else if (!enabled) {
                words = new String[]{"PTT", "BUTTON"};
                if (mini) words = new String[]{"PTT"};
            } else {
                words = on ? (tap ? new String[]{"ON AIR", "TAP TO", "END"}
                        : org.communitycomms.app.audio.BurstVoice.recording() ? new String[]{"RECORD", "ING"} : new String[]{"ON", "AIR"})
                        : tap ? new String[]{"TAP", "TO", "TALK"} : new String[]{"PUSH", "TO", "TALK"};
                if (mini) words = on ? new String[]{tap ? "END" : "AIR"} : new String[]{"PTT"};
            }
            float area = split ? inner * 4f / 3f : inner * 2f; // height of the part the words go in
            float mid = split ? cy - inner / 3f : cy;
            float ts = Math.min(inner * (words.length == 3 ? 0.27f : 0.3f), area / (words.length * 1.3f));
            if (mini && words[0].length() > 3) ts *= 0.75f;
            p.setTextSize(ts);
            float total = ts * 1.05f * words.length;
            float y = mid - total / 2 + ts * 0.85f;
            for (String wd : words) {
                c.drawText(wd, cx, y, p);
                y += ts * 1.05f;
            }
            p.setTextAlign(Paint.Align.LEFT);
        }
    }
    /** Lays out the four tiles in a 2 x 2 grid and the round PTT over their meeting corners. */
    final class Cluster extends ViewGroup {
        Cluster(Context c) {
            super(c);
        }

        @Override
        protected void onMeasure(int ws, int hs) {
            setMeasuredDimension(MeasureSpec.getSize(ws), MeasureSpec.getSize(hs));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int w = r - l, h = b - t, gap = dp(10);
            int tw = (w - gap) / 2, th = (h - gap) / 2;
            float cr = Math.min(w, h) * (land ? 0.32f : 0.33f);
            Tile[] tiles = {statusTile, shareTile, poiTile, chatTile};
            for (int i = 0; i < 4; i++) {
                int x = i % 2 == 0 ? 0 : tw + gap, y = i < 2 ? 0 : th + gap;
                tiles[i].layout(x, y, x + tw, y + th);
                tiles[i].ccx = w / 2f - x;
                tiles[i].ccy = h / 2f - y;
                tiles[i].cr = cr;
                tiles[i].invalidate();
            }
            ptt.cr = cr;
            int s = (int) Math.ceil(cr * 2);
            int px = (w - s) / 2, py = (h - s) / 2;
            ptt.layout(px, py, px + s, py + s);
        }
    }
}
