package org.communitycomms.app;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import org.communitycomms.app.geo.Geo;
import org.communitycomms.app.geo.TileMapView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Browser screen (Settings > Advanced and Region features, off by default): a tiny plain-HTTP server, view only, for
 * a car's browser (or any browser) on the same network. "/" is a dark full-screen page that reloads a picture every
 * few seconds; "/frame.jpg" is YCC's map or commander screen drawn by the app itself into an offscreen picture (it
 * works with the phone showing something else or a black screen); "/status.json" is basic info. Nothing in the
 * browser can talk, change channels or settings. Optional PIN (a cookie after the PIN form). Plain java.net, so it
 * works on Android 4.1. Runs while the radio service runs and the tick is on; holds no wake lock of its own.
 */
final class BrowserScreen {
    private BrowserScreen() {
    }

    static final String FEATURE = "browser";
    static final int VIEW_MAP = 0, VIEW_COMMANDER = 1, VIEW_FOLLOW = 2;
    static final String[] VIEW_NAMES = {"Map", "Commander screen", "Follow what's on screen"};
    static final String[] VIEW_KEYS = {"map", "commander", "follow"};
    static final int[] REFRESH_SECS = {1, 2, 5};
    static final int DEFAULT_PORT = 8650;
    static final String NOTE = "View only. Anyone on this network who knows the address (and PIN) can see the map and positions.";

    // ---- settings ("settings" preferences) ----

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    static int port(Context c) {
        int p = sp(c).getInt("bsPort", DEFAULT_PORT);
        return p < 1024 || p > 65535 ? DEFAULT_PORT : p;
    }

    static void setPort(Context c, int p) {
        sp(c).edit().putInt("bsPort", p < 1024 || p > 65535 ? DEFAULT_PORT : p).commit();
    }

    static int view(Context c) {
        int v = sp(c).getInt("bsView", VIEW_MAP);
        return v < 0 || v > 2 ? VIEW_MAP : v;
    }

    static void setView(Context c, int v) {
        sp(c).edit().putInt("bsView", v).commit();
    }

    static int refreshSec(Context c) {
        int r = sp(c).getInt("bsRefresh", 2);
        return r == 1 || r == 5 ? r : 2;
    }

    static void setRefreshSec(Context c, int s) {
        sp(c).edit().putInt("bsRefresh", s).commit();
    }

    static String pin(Context c) {
        return sp(c).getString("bsPin", "").trim();
    }

    static void setPin(Context c, String p) {
        String n = p == null ? "" : p.trim();
        if (!n.equals(pin(c))) {
            synchronized (tokens) {
                tokens.clear(); // a new PIN signs every browser out
            }
        }
        sp(c).edit().putString("bsPin", n).commit();
    }

    static boolean showAddress(Context c) {
        return sp(c).getBoolean("bsShowAddr", true);
    }

    static void setShowAddress(Context c, boolean on) {
        sp(c).edit().putBoolean("bsShowAddr", on).commit();
        RadioService rs = RadioService.instance();
        if (rs != null) rs.refreshNotification();
    }

    static boolean enabled(Context c) {
        return new Prefs(c).menuOn(FEATURE);
    }

    // ---- server lifecycle ----

    private static ServerSocket server;
    private static int runningPort;
    private static volatile String error;
    private static Context app;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final java.util.concurrent.Semaphore slots = new java.util.concurrent.Semaphore(6);

    /** Starts or stops the server to match the tick (and the port). Cheap when nothing changes. */
    static synchronized void sync(Context c) {
        app = c.getApplicationContext();
        boolean want = enabled(app) && RadioService.instance() != null;
        int p = port(app);
        if (want && server != null && runningPort == p) return;
        if (!want && server == null) return;
        stopLocked();
        if (want) startLocked(p);
        RadioService rs = RadioService.instance();
        if (rs != null) rs.refreshNotification();
    }

    /** The app exits (the radio service stops). */
    static synchronized void stop() {
        boolean was = server != null;
        stopLocked();
        if (was) main.post(new Runnable() {
            @Override
            public void run() {
                dropRenderer();
            }
        });
    }

    static synchronized boolean running() {
        return server != null;
    }

    /** Why it is not running (port in use…), or null. */
    static String error() {
        return error;
    }

    private static void stopLocked() {
        if (server != null) {
            try {
                server.close();
            } catch (IOException ignored) {
            }
        }
        server = null;
        runningPort = 0;
    }

    private static void startLocked(final int p) {
        error = null;
        final ServerSocket ss;
        try {
            ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(p), 16);
        } catch (IOException e) {
            error = "Port " + p + " is in use or not allowed (" + e.getMessage() + ")";
            return;
        }
        server = ss;
        runningPort = p;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop(ss);
            }
        }, "browser-screen");
        t.setDaemon(true);
        t.start();
    }

    private static void acceptLoop(ServerSocket ss) {
        while (!ss.isClosed()) {
            final Socket s;
            try {
                s = ss.accept();
            } catch (IOException e) {
                break;
            }
            if (!slots.tryAcquire()) { // too many at once: drop it rather than pile up threads
                closeQuietly(s);
                continue;
            }
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        handle(s);
                    } catch (Throwable ignored) {
                    } finally {
                        closeQuietly(s);
                        slots.release();
                    }
                }
            }, "browser-screen-conn");
            t.setDaemon(true);
            t.start();
        }
    }

    private static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }

    // ---- who is watching (for the in-app bar and /status.json) ----

    static final long WATCH_MS = 10000;
    private static final java.util.Map<String, Long> watchers = new java.util.HashMap<String, Long>();
    /** When a browser last fetched a picture (0 = never since YCC started), and which view it asked for. */
    static volatile long lastRequestMs;
    static volatile String lastView = "";

    private static void noteWatcher(String ip, String view) {
        long now = System.currentTimeMillis();
        synchronized (watchers) {
            watchers.put(ip, now);
        }
        lastRequestMs = now;
        lastView = view == null ? "" : view;
    }

    /** Browsers (distinct addresses) that fetched a picture in the last 10 s. */
    static int watching() {
        long now = System.currentTimeMillis();
        synchronized (watchers) {
            java.util.Iterator<Long> it = watchers.values().iterator();
            while (it.hasNext()) if (now - it.next() > WATCH_MS) it.remove();
            return watchers.size();
        }
    }

    /** The phone's name (Android 7.1+ "Device name"), or "". */
    static String deviceName(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= 25) {
                String n = android.provider.Settings.Global.getString(c.getContentResolver(), android.provider.Settings.Global.DEVICE_NAME);
                if (n != null && n.trim().length() > 0) return n.trim();
            }
        } catch (RuntimeException ignored) {
        }
        return Build.MODEL == null ? "" : Build.MODEL;
    }

    // ---- addresses ----

    /** Every local IPv4 address (not loopback), e.g. 10.41.0.12. */
    static List<String> addresses() {
        List<String> out = new ArrayList<String>();
        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            if (en == null) return out;
            for (NetworkInterface ni : Collections.list(en)) {
                try {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                } catch (Exception e) {
                    continue;
                }
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) out.add(a.getHostAddress());
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static List<String> urls(Context c) {
        List<String> out = new ArrayList<String>();
        int p = port(c);
        for (String a : addresses()) out.add("http://" + a + (p == 80 ? "" : ":" + p));
        return out;
    }

    /** A line for YCC's notification while running (Show address ticked), or null. */
    static String notificationLine(Context c) {
        if (!running() || !showAddress(c)) return null;
        List<String> u = urls(c);
        return "Browser screen: " + (u.isEmpty() ? "no network address yet" : u.get(0));
    }

    // ---- HTTP ----

    private static final Set<String> tokens = new HashSet<String>();
    private static final java.security.SecureRandom random = new java.security.SecureRandom();
    private static volatile int wrongPins;
    private static volatile long lockedUntil;

    private static final class Req {
        String method = "", path = "/", query = "", cookie = "", body = "";
    }

    private static void handle(Socket s) throws IOException {
        s.setSoTimeout(15000);
        s.setTcpNoDelay(true);
        Req r = read(s.getInputStream());
        if (r == null) return;
        OutputStream out = s.getOutputStream();
        Context c = app;
        if (c == null) return;
        String pin = pin(c);
        boolean ok = pin.length() == 0 || hasToken(r.cookie);
        if ("/login".equals(r.path) && "POST".equals(r.method)) {
            login(c, out, r, pin);
            return;
        }
        if ("/".equals(r.path) || "/index.html".equals(r.path)) {
            if (!ok) send(out, 200, "text/html; charset=utf-8", loginPage(false).getBytes("UTF-8"), null);
            else send(out, 200, "text/html; charset=utf-8", page(c).getBytes("UTF-8"), null);
            return;
        }
        if ("/frame.jpg".equals(r.path)) {
            if (!ok) {
                send(out, 401, "text/plain", "PIN needed".getBytes("UTF-8"), null);
                return;
            }
            InetAddress from = s.getInetAddress();
            noteWatcher(from == null ? "?" : from.getHostAddress(), param(r.query, "v"));
            byte[] jpg = frame(c, param(r.query, "v"), intParam(r.query, "w", 1280), intParam(r.query, "h", 720));
            if (jpg == null) send(out, 503, "text/plain", "Not ready, try again".getBytes("UTF-8"), null);
            else send(out, 200, "image/jpeg", jpg, null);
            return;
        }
        if ("/status.json".equals(r.path)) {
            if (!ok) {
                send(out, 401, "application/json", "{\"error\":\"PIN needed\"}".getBytes("UTF-8"), null);
                return;
            }
            send(out, 200, "application/json; charset=utf-8", status(c).getBytes("UTF-8"), null);
            return;
        }
        if ("/favicon.ico".equals(r.path)) {
            send(out, 204, "image/x-icon", new byte[0], null);
            return;
        }
        send(out, 404, "text/plain", "Not found".getBytes("UTF-8"), null);
    }

    private static Req read(InputStream in) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int state = 0, b;
        while (state < 4) {
            b = in.read();
            if (b < 0) return null;
            head.write(b);
            if (head.size() > 16384) return null;
            if (b == '\r' && (state == 0 || state == 2)) state++;
            else if (b == '\n' && (state == 1 || state == 3)) state++;
            else state = b == '\r' ? 1 : 0;
        }
        String[] lines = head.toString("ISO-8859-1").split("\r\n");
        String[] first = lines[0].split(" ");
        if (first.length < 2) return null;
        Req r = new Req();
        r.method = first[0].toUpperCase(Locale.US);
        String target = first[1];
        int q = target.indexOf('?');
        r.path = q < 0 ? target : target.substring(0, q);
        r.query = q < 0 ? "" : target.substring(q + 1);
        int length = 0;
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon < 0) continue;
            String name = lines[i].substring(0, colon).trim().toLowerCase(Locale.US), value = lines[i].substring(colon + 1).trim();
            if ("cookie".equals(name)) r.cookie = value;
            else if ("content-length".equals(name)) {
                try {
                    length = Integer.parseInt(value);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (length > 0 && length <= 2048) {
            byte[] body = new byte[length];
            int got = 0;
            while (got < length) {
                int n = in.read(body, got, length - got);
                if (n < 0) break;
                got += n;
            }
            r.body = new String(body, 0, got, "ISO-8859-1");
        }
        return r;
    }

    private static void send(OutputStream out, int code, String type, byte[] body, String extraHeaders) throws IOException {
        String reason = code == 200 ? "OK" : code == 204 ? "No Content" : code == 303 ? "See Other" : code == 401 ? "Unauthorized"
                : code == 404 ? "Not Found" : code == 429 ? "Too Many Requests" : "Service Unavailable";
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
                .append("Content-Type: ").append(type).append("\r\n")
                .append("Content-Length: ").append(body.length).append("\r\n")
                .append("Cache-Control: no-store\r\n")
                .append("X-Content-Type-Options: nosniff\r\n")
                .append("Referrer-Policy: no-referrer\r\n")
                .append("Connection: close\r\n");
        if (extraHeaders != null) h.append(extraHeaders);
        h.append("\r\n");
        out.write(h.toString().getBytes("ISO-8859-1"));
        out.write(body);
        out.flush();
    }

    private static String param(String query, String name) {
        for (String kv : query.split("&")) {
            int e = kv.indexOf('=');
            String k = e < 0 ? kv : kv.substring(0, e);
            if (k.equals(name)) {
                try {
                    return java.net.URLDecoder.decode(e < 0 ? "" : kv.substring(e + 1), "UTF-8");
                } catch (Exception ex) {
                    return "";
                }
            }
        }
        return "";
    }

    private static int intParam(String query, String name, int dflt) {
        try {
            return Integer.parseInt(param(query, name));
        } catch (NumberFormatException e) {
            return dflt;
        }
    }

    private static boolean hasToken(String cookie) {
        for (String part : cookie.split(";")) {
            String p = part.trim();
            if (p.startsWith("ycc_bs=")) {
                synchronized (tokens) {
                    if (tokens.contains(p.substring(7))) return true;
                }
            }
        }
        return false;
    }

    private static void login(Context c, OutputStream out, Req r, String pin) throws IOException {
        if (pin.length() == 0) {
            send(out, 303, "text/plain", new byte[0], "Location: /\r\n");
            return;
        }
        if (System.currentTimeMillis() < lockedUntil) {
            send(out, 429, "text/html; charset=utf-8", loginPage(true).replace("Wrong PIN", "Too many wrong PINs: wait a minute").getBytes("UTF-8"), null);
            return;
        }
        String given = param(r.body, "pin").trim();
        if (java.security.MessageDigest.isEqual(given.getBytes("UTF-8"), pin.getBytes("UTF-8"))) {
            wrongPins = 0;
            byte[] t = new byte[16];
            random.nextBytes(t);
            StringBuilder hex = new StringBuilder();
            for (byte x : t) hex.append(String.format(Locale.US, "%02x", x));
            synchronized (tokens) {
                if (tokens.size() > 50) tokens.clear();
                tokens.add(hex.toString());
            }
            send(out, 303, "text/plain", new byte[0], "Location: /\r\nSet-Cookie: ycc_bs=" + hex
                    + "; Path=/; Max-Age=43200; HttpOnly; SameSite=Strict\r\n");
            return;
        }
        if (++wrongPins >= 10) {
            wrongPins = 0;
            lockedUntil = System.currentTimeMillis() + 60000;
        }
        try {
            Thread.sleep(1000); // slow down guessing
        } catch (InterruptedException ignored) {
        }
        send(out, 401, "text/html; charset=utf-8", loginPage(true).getBytes("UTF-8"), null);
    }

    private static final String STYLE = "html,body{margin:0;height:100%;background:#0f1f16;color:#e8f0ea;"
            + "font-family:-apple-system,Segoe UI,Roboto,Arial,sans-serif}";

    private static String loginPage(boolean wrong) {
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>YCC Browser screen</title><style>" + STYLE
                + "form{position:absolute;top:50%;left:50%;transform:translate(-50%,-50%);text-align:center}"
                + "h1{color:#f0c75e;font-size:28px;font-weight:600}input{font-size:32px;width:220px;padding:10px;border-radius:8px;"
                + "border:1px solid #4a6b55;background:#1f3d2b;color:#fff;text-align:center;letter-spacing:6px}"
                + "button{font-size:26px;margin-top:18px;padding:10px 40px;border-radius:8px;border:0;background:#f0c75e;color:#0f1f16}"
                + "p{font-size:22px}.w{color:#ff8a80}</style></head><body><form method=\"post\" action=\"/login\">"
                + "<h1>YCC Browser screen</h1><p>Enter the PIN set on the phone</p>"
                + (wrong ? "<p class=\"w\">Wrong PIN</p>" : "")
                + "<input name=\"pin\" type=\"password\" inputmode=\"numeric\" autocomplete=\"off\" autofocus><br>"
                + "<button type=\"submit\">Show</button></form></body></html>";
    }

    private static String page(Context c) {
        int refresh = refreshSec(c);
        String view = VIEW_KEYS[view(c)];
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>YCC Browser screen</title><style>" + STYLE
                + "body{display:flex;flex-direction:column;overflow:hidden}"
                + "#bar{display:flex;align-items:center;gap:14px;padding:6px 14px;background:#1f3d2b;font-size:22px;flex:0 0 auto}"
                + "#who{color:#f0c75e;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;flex:1 1 auto}"
                + "#age{color:#cfe3d4;white-space:nowrap}#age.old{color:#ff8a80}"
                + "#bar button{font-size:22px;padding:8px 22px;border-radius:8px;border:1px solid #4a6b55;background:#0f1f16;color:#e8f0ea}"
                + "#bar button.on{background:#f0c75e;color:#0f1f16;border-color:#f0c75e}"
                + "#wrap{flex:1 1 auto;position:relative;background:#000}"
                + "#img{position:absolute;top:0;left:0;width:100%;height:100%;object-fit:contain}"
                + "#msg{position:absolute;top:40%;width:100%;text-align:center;font-size:24px;color:#cfe3d4}"
                + "</style></head><body><div id=\"bar\"><span id=\"who\">YCC</span><span id=\"age\">connecting…</span>"
                + "<button id=\"b_map\">Map</button><button id=\"b_commander\">Commander</button><button id=\"b_follow\">Follow</button>"
                + "</div><div id=\"wrap\"><div id=\"msg\">Loading the picture…</div><img id=\"img\" alt=\"\"></div><script>\n"
                + "var REFRESH=" + refresh + ",q=(location.search.match(/[?&]v=(map|commander|follow)/)||[])[1],"
                + "view=q||localStorage.getItem('yccView')||'" + view + "',last=0,busy=false;\n"
                + "function $(i){return document.getElementById(i)}\n"
                + "function mark(){['map','commander','follow'].forEach(function(k){$('b_'+k).className=k==view?'on':''})}\n"
                + "['map','commander','follow'].forEach(function(k){$('b_'+k).onclick=function(){view=k;localStorage.setItem('yccView',k);mark();busy=false;load()}});\n"
                + "function size(){var w=$('wrap'),r=Math.min(window.devicePixelRatio||1,1.5);"
                + "return 'w='+Math.round(Math.min(1920,w.clientWidth*r))+'&h='+Math.round(Math.min(1080,w.clientHeight*r))}\n"
                + "function load(){if(busy)return;busy=true;var im=new Image();var t=setTimeout(function(){busy=false},15000);"
                + "im.onload=function(){clearTimeout(t);$('img').src=im.src;$('msg').style.display='none';last=Date.now();busy=false;tick()};"
                + "im.onerror=function(){clearTimeout(t);busy=false;check()};"
                + "im.src='/frame.jpg?v='+view+'&'+size()+'&t='+Date.now()}\n"
                + "function check(){var x=new XMLHttpRequest();x.open('GET','/status.json?t='+Date.now());"
                + "x.onload=function(){if(x.status==401){location.reload();return}try{var s=JSON.parse(x.responseText);"
                + "$('who').textContent=(s.callsign||'YCC')+(s.channel?' · Channel '+s.channel:' · not on a channel')+' · '+s.online+' online, '+s.withPosition+' with a position';"
                + "if(s.refreshSec&&s.refreshSec!=REFRESH){REFRESH=s.refreshSec}}catch(e){}};x.send()}\n"
                + "function tick(){if(!last){$('age').textContent='no picture yet';return}var s=Math.round((Date.now()-last)/1000);"
                + "$('age').textContent='updated '+s+'s ago';$('age').className=s>Math.max(10,REFRESH*4)?'old':''}\n"
                + "mark();load();check();setInterval(tick,1000);setInterval(check,10000);\n"
                + "(function loop(){setTimeout(function(){load();loop()},REFRESH*1000)})();\n"
                + "</script></body></html>";
    }

    private static String status(Context c) {
        org.json.JSONObject o = new org.json.JSONObject();
        try {
            Prefs p = new Prefs(c);
            RadioService rs = RadioService.instance();
            RadioEngine e = rs == null ? null : rs.engine();
            List<Contacts.Contact> all = Contacts.get(c).all();
            long now = System.currentTimeMillis(), lastSeen = 0;
            int online = 0, fixes = 0;
            for (Contacts.Contact k : all) {
                if (k.online(now)) online++;
                if (k.hasFix()) fixes++;
                lastSeen = Math.max(lastSeen, k.lastSeenMs);
            }
            o.put("app", "Your Community Communications");
            o.put("version", version(c));
            o.put("callsign", p.callsign());
            // The channel's letter only, never its name (the name is the channel's key).
            o.put("channel", e == null ? "" : rs.compat() != null ? "OM/TAK" : Prefs.letter(p.activeSlot()));
            o.put("contacts", all.size());
            o.put("online", online);
            o.put("withPosition", fixes);
            o.put("lastUpdate", lastSeen);
            o.put("serverTime", now);
            o.put("view", VIEW_KEYS[view(c)]);
            o.put("refreshSec", refreshSec(c));
            o.put("watching", watching());
            o.put("lastRequest", lastRequestMs);
        } catch (Exception ignored) {
        }
        return o.toString();
    }

    private static String version(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    // ---- frames ----

    private static final Object renderLock = new Object();
    private static byte[] lastJpg;
    private static String lastKey;
    private static long lastAt;

    /** A JPEG of the view asked for (map / commander / follow; blank = the phone's setting), drawn on request only. */
    private static byte[] frame(final Context c, String v, int w, int h) {
        int which = view(c);
        for (int i = 0; i < VIEW_KEYS.length; i++) if (VIEW_KEYS[i].equals(v)) which = i;
        w = Math.max(320, Math.min(1920, w));
        h = Math.max(200, Math.min(1080, h));
        String key = which + "/" + w + "x" + h;
        synchronized (renderLock) {
            long now = System.currentTimeMillis();
            if (key.equals(lastKey) && now - lastAt < 700 && lastJpg != null) return lastJpg; // several browsers at once
            Bitmap b = renderWait(which, w, h);
            if (b == null) return null;
            if (tilesLoading()) { // tiles still coming from storage or the network: give them a moment, then draw again
                b.recycle();
                long until = System.currentTimeMillis() + 2500;
                while (tilesLoading() && System.currentTimeMillis() < until) {
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
                b = renderWait(which, w, h);
                if (b == null) return null;
            }
            ByteArrayOutputStream bo = new ByteArrayOutputStream(200000);
            b.compress(Bitmap.CompressFormat.JPEG, 70, bo);
            b.recycle();
            lastJpg = bo.toByteArray();
            lastKey = key;
            lastAt = System.currentTimeMillis();
            return lastJpg;
        }
    }

    private static Bitmap renderWait(final int which, final int w, final int h) {
        final Bitmap[] out = new Bitmap[1];
        final CountDownLatch done = new CountDownLatch(1);
        main.post(new Runnable() {
            @Override
            public void run() {
                try {
                    out[0] = render(which, w, h);
                } catch (Throwable t) {
                    out[0] = null;
                } finally {
                    done.countDown();
                }
            }
        });
        try {
            done.await(6, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        return out[0];
    }

    // ---- rendering (main thread) ----

    private static TileMapView map;
    private static String sourcesSig;
    private static final java.util.Map<String, Bitmap> thumbs = new java.util.HashMap<String, Bitmap>();
    private static WeakReference<Activity> resumed = new WeakReference<Activity>(null);

    private static boolean tilesLoading() {
        TileMapView m = map;
        return m != null && m.loading();
    }

    private static void dropRenderer() {
        map = null;
        sourcesSig = null;
        thumbs.clear();
    }

    private static Bitmap render(int which, int w, int h) {
        Context c = app;
        if (c == null) return null;
        if (which == VIEW_FOLLOW) {
            Bitmap shot = mirror(w, h);
            if (shot != null) return shot;
            which = VIEW_MAP; // nothing of YCC on screen (another app, screen off, black screen): the map
        }
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        cv.drawColor(0xff11181c);
        if (which == VIEW_COMMANDER) {
            int panel = Math.max(280, Math.min(w / 2, (int) (w * 0.32f)));
            drawMap(c, cv, w - panel, h);
            cv.save();
            cv.translate(w - panel, 0);
            cv.clipRect(0, 0, panel, h); // drawColor fills the whole clip
            drawPanel(c, cv, panel, h);
            cv.restore();
        } else {
            drawMap(c, cv, w, h);
        }
        return b;
    }

    /** Follow: YCC's own screen as it is now, if it is showing (not covered by another app, black screen or screen off). */
    private static Bitmap mirror(int w, int h) {
        Activity a = resumed.get();
        if (a == null || a.isFinishing() || LightDiscipline.covered) return null;
        android.os.PowerManager pm = (android.os.PowerManager) a.getSystemService(Context.POWER_SERVICE);
        if (pm != null && !pm.isScreenOn()) return null;
        if (LightDiscipline.blackedOut(a)) return null;
        View root = a.getWindow().getDecorView();
        int rw = root.getWidth(), rh = root.getHeight();
        if (rw <= 0 || rh <= 0) return null;
        float s = Math.min((float) w / rw, (float) h / rh);
        int bw = Math.max(1, Math.round(rw * s)), bh = Math.max(1, Math.round(rh * s));
        Bitmap b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        cv.drawColor(Color.BLACK);
        cv.scale(s, s);
        View bar = root.findViewWithTag(BrowserBar.TAG); // the phone's own status bar stays off the car's picture
        int was = bar == null ? View.GONE : bar.getVisibility();
        if (bar != null) bar.setVisibility(View.INVISIBLE);
        root.draw(cv);
        if (bar != null) bar.setVisibility(was);
        return b;
    }

    private static TileMapView mapView(Context c) {
        if (map == null) {
            Context mc = c;
            if (Build.VERSION.SDK_INT >= 17) {
                // Draw at 1.5x density whatever the phone's screen: labels and icons sized for a 1280x720 picture.
                android.content.res.Configuration cf = new android.content.res.Configuration(c.getResources().getConfiguration());
                cf.densityDpi = 240;
                mc = c.createConfigurationContext(cf);
            }
            map = new TileMapView(mc, null);
            map.setBare(true);
            map.setScaleBar(6);
            sourcesSig = null;
        }
        org.communitycomms.app.geo.MapPrefs mp = new org.communitycomms.app.geo.MapPrefs(c);
        boolean online = mp.onlineActive();
        boolean trex = org.communitycomms.app.geo.TrexMaps.enabled(c);
        String sig = mp.offlineFolder() + "|" + (online ? mp.onlineUrl() : "") + "|" + mp.overlay() + mp.overlayOpacity()
                + "|" + mp.chosenUrl() + "|" + mp.overlayUrl() + "|" + trex;
        if (!sig.equals(sourcesSig)) { // only when the map source changes (each of these clears the tile cache)
            sourcesSig = sig;
            map.setSources(mp.offlineFolder(), online ? mp.onlineUrl() : null, mp.onlineCache());
            mp.applyOverlay(map);
            map.setLan(new org.communitycomms.app.geo.LanTiles(c), mp.chosenUrl(), mp.overlayUrl());
            if (trex) {
                List<org.communitycomms.app.geo.TrexMaps.Entry> local = org.communitycomms.app.geo.TrexMaps.list(c);
                map.setTrex(local, org.communitycomms.app.geo.TrexShare.remoteOnly(c, local), new org.communitycomms.app.geo.LanTiles(c),
                        new java.io.File(org.communitycomms.app.geo.MapPrefs.mapsRoot(c), "_trex-cache"));
            } else {
                map.setTrex(null, null, null, null);
            }
        }
        return map;
    }

    private static android.location.Location me() {
        RadioService rs = RadioService.instance();
        try {
            return rs == null ? null : rs.lastFix();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void drawMap(Context c, Canvas cv, int w, int h) {
        TileMapView m = mapView(c);
        if (m.getWidth() != w || m.getHeight() != h) {
            m.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
            m.layout(0, 0, w, h);
        }
        android.location.Location me = me();
        float heading = me != null && me.hasBearing() && me.hasSpeed() && me.getSpeed() > 1.5f ? me.getBearing() : Float.NaN;
        m.setMe(me, heading);
        List<TileMapView.Marker> marks = MapActivity.markers(c, me, thumbs);
        m.setMarkers(marks);
        m.setTracks(TrackUi.lines());
        // Fit the people (and me), not every map point; nobody yet: where the map was left.
        double minLat = 90, maxLat = -90, minLon = 180, maxLon = -180;
        int n = 0;
        for (TileMapView.Marker k : marks) {
            if (!(k.tag instanceof RadioEngine.Station) && !(k.tag instanceof AtakBridge.Contact)) continue;
            minLat = Math.min(minLat, k.lat);
            maxLat = Math.max(maxLat, k.lat);
            minLon = Math.min(minLon, k.lon);
            maxLon = Math.max(maxLon, k.lon);
            n++;
        }
        if (me != null) {
            minLat = Math.min(minLat, me.getLatitude());
            maxLat = Math.max(maxLat, me.getLatitude());
            minLon = Math.min(minLon, me.getLongitude());
            maxLon = Math.max(maxLon, me.getLongitude());
            n++;
        }
        if (n == 0) {
            org.communitycomms.app.geo.MapPrefs mp = new org.communitycomms.app.geo.MapPrefs(c);
            m.center(mp.centerLat(), mp.centerLon(), mp.zoom());
        } else {
            float tile = 256 * Math.max(1f, m.getResources().getDisplayMetrics().density / 1.5f);
            int zoom = 17;
            while (zoom > 3) {
                double tw = (Geo.lonToX(maxLon, zoom) - Geo.lonToX(minLon, zoom)) * tile;
                double th = (Geo.latToY(minLat, zoom) - Geo.latToY(maxLat, zoom)) * tile;
                if (tw < w * 0.7 && th < h * 0.7) break;
                zoom--;
            }
            if (n == 1) zoom = Math.min(zoom, 15);
            m.center((minLat + maxLat) / 2, (minLon + maxLon) / 2, zoom);
        }
        m.draw(cv);
    }

    /** The commander side panel: everyone heard, online first, with distance and direction from me. */
    private static void drawPanel(Context c, Canvas cv, int w, int h) {
        cv.drawColor(0xff0f1f16);
        float u = Math.max(12f, h / 40f);
        Paint bg = new Paint();
        bg.setColor(0xff1f3d2b);
        Paint title = new Paint(Paint.ANTI_ALIAS_FLAG);
        title.setColor(0xfff0c75e);
        title.setTextSize(u * 1.25f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        Paint name = new Paint(Paint.ANTI_ALIAS_FLAG);
        name.setTextSize(u * 1.1f);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);
        small.setTextSize(u * 0.85f);
        small.setColor(0xffcfe3d4);
        Paint right = new Paint(Paint.ANTI_ALIAS_FLAG);
        right.setTextSize(u * 1.0f);
        right.setColor(Color.WHITE);
        right.setTextAlign(Paint.Align.RIGHT);
        Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint line = new Paint();
        line.setColor(0xff2c4a37);

        List<Contacts.Contact> all = Contacts.get(c).all();
        long now = System.currentTimeMillis();
        int online = 0;
        for (Contacts.Contact k : all) if (k.online(now)) online++;
        float pad = u * 0.7f, y = u * 2.2f;
        cv.drawRect(0, 0, w, y, bg);
        cv.drawText("Contacts · " + online + " online of " + all.size(), pad, y - u * 0.7f, title);
        android.location.Location me = me();
        float row = u * 2.7f;
        if (all.isEmpty()) {
            cv.drawText("Nobody heard yet", pad, y + u * 1.8f, small);
            return;
        }
        int shown = 0;
        for (Contacts.Contact k : all) {
            if (y + row > h - u * 1.6f) break;
            boolean on = k.online(now);
            dot.setColor(Contacts.statusColour(k.status, on));
            float cy = y + row * 0.38f;
            cv.drawCircle(pad + u * 0.45f, cy - u * 0.35f, u * 0.42f, dot);
            float tx = pad + u * 1.3f;
            String where = "";
            if (k.hasFix() && me != null) {
                double d = Geo.distanceM(me.getLatitude(), me.getLongitude(), k.lat, k.lon);
                double brg = Geo.bearing(me.getLatitude(), me.getLongitude(), k.lat, k.lon);
                where = Geo.distance(d) + " " + Geo.compass((brg + 360) % 360);
            } else if (!k.hasFix()) {
                where = "no position";
            }
            float rightW = right.measureText(where);
            name.setColor(on ? Color.WHITE : 0xff9e9e9e);
            cv.drawText(fit(k.name, name, w - tx - rightW - pad * 2), tx, cy, name);
            if (where.length() > 0) cv.drawText(where, w - pad, cy, right);
            StringBuilder sb = new StringBuilder();
            String st = k.statusWords(now);
            sb.append(on ? (st.length() > 0 ? st : "Online") : "Offline");
            if (k.lastSeenMs > 0) sb.append(" · seen ").append(Geo.age(now - k.lastSeenMs));
            if (k.battery >= 0) sb.append(" · bat ").append(k.battery).append('%');
            if (k.heardOn.length() > 0) sb.append(" · ").append(k.heardOn);
            if (k.hasFix() && k.fixTimeMs > 0) sb.append(" · fix ").append(Geo.age(now - k.fixTimeMs));
            cv.drawText(fit(sb.toString(), small, w - tx - pad), tx, cy + u * 1.15f, small);
            y += row;
            cv.drawRect(pad, y - 1, w - pad, y, line);
            shown++;
        }
        if (shown < all.size()) cv.drawText("+ " + (all.size() - shown) + " more", pad, h - u * 0.6f, small);
    }

    private static String fit(String s, Paint p, float width) {
        if (width <= 0) return "";
        if (p.measureText(s) <= width) return s;
        int n = p.breakText(s, true, width - p.measureText("…"), null);
        return s.substring(0, Math.max(0, n)) + "…";
    }

    // ---- which YCC screen is showing (for Follow) ----

    static final class Tracker implements android.app.Application.ActivityLifecycleCallbacks {
        @Override
        public void onActivityResumed(Activity a) {
            resumed = new WeakReference<Activity>(a);
            BrowserBar.attach(a); // the small status bar / icon on the home screens while the tick is on
        }

        @Override
        public void onActivityPaused(Activity a) {
            if (resumed.get() == a) resumed = new WeakReference<Activity>(null);
            BrowserBar.detach(a);
        }

        @Override
        public void onActivityCreated(Activity a, android.os.Bundle b) {
        }

        @Override
        public void onActivityStarted(Activity a) {
        }

        @Override
        public void onActivityStopped(Activity a) {
        }

        @Override
        public void onActivitySaveInstanceState(Activity a, android.os.Bundle b) {
        }

        @Override
        public void onActivityDestroyed(Activity a) {
        }
    }

    // ---- the in-app parts: warning when ticked ----

    /** The tick was just turned on: say who can see what, then offer the settings. */
    static void warnOnEnable(final Activity a) {
        sync(a);
        new android.app.AlertDialog.Builder(a).setTitle("Browser screen")
                .setMessage("Positions become visible to anyone on this network: whoever knows the address can open the map "
                        + "and everyone's positions in a web browser (view only, nothing can be changed from there).\n\n"
                        + "Use a PIN if anyone else shares this network.")
                .setPositiveButton("Settings and address", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        a.startActivity(new android.content.Intent(a, BrowserScreenActivity.class));
                    }
                })
                .setNegativeButton("OK", null).show();
    }
}
