package org.communitycomms.app.geo;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.util.LruCache;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.LinkedBlockingDeque;

/**
 * A small slippy map: draws z/x/y tiles from an offline folder (and, if switched on, from an
 * online URL, cached to disk), with markers on top. Drag to pan, pinch or double-tap to zoom.
 * Missing tiles fall back to a scaled-up parent tile, so zooming past the data still shows
 * something.
 */
public final class TileMapView extends View {
    public static final class Marker {
        public final String label;
        public final double lat, lon;
        public final int colour;
        public final Object tag;
        /** PoiIcons index, or -1 for a plain dot (people's positions). */
        public final int icon;
        /** Small picture drawn instead of the icon (a POI linked to a photo), or null. */
        public Bitmap thumb;
        /** Drawn as this shape instead of the icon, or null. */
        public Poi.Shape shape;
        /** A photo's view cone: {bearing, field of view} in degrees, or null. */
        public float[] aim;
        /** The icon turned this many degrees from north, drawn at this size (percent), with a direction arrow. */
        public int rotation, sizePct = 100;
        public boolean arrow;
        /** Shaded outlines drawn under every marker ({lat, lon, lat, lon, ...} each), or null: alert areas. */
        public List<double[]> area;

        public Marker(String label, double lat, double lon, int colour, Object tag) {
            this(label, lat, lon, colour, tag, -1);
        }

        public Marker(String label, double lat, double lon, int colour, Object tag, int icon) {
            this.label = label;
            this.lat = lat;
            this.lon = lon;
            this.colour = colour;
            this.tag = tag;
            this.icon = icon;
        }
    }

    public interface OnMarkerTap {
        void onMarkerTap(Marker m);
    }

    public interface OnLongPress {
        void onLongPress(double lat, double lon);
    }

    private OnLongPress onLongPress;

    public void setOnLongPress(OnLongPress l) {
        onLongPress = l;
    }

    /** Called (on the UI thread) when most of the view has no tile at all once loading has finished. */
    public interface OnBlankArea {
        void onBlankArea();
    }

    private OnBlankArea onBlankArea;

    public void setOnBlankArea(OnBlankArea l) {
        onBlankArea = l;
    }

    /** Tiles still being fetched (the Browser screen waits a moment for them before drawing an offscreen picture). */
    public boolean loading() {
        synchronized (missing) {
            return !queued.isEmpty();
        }
    }

    public boolean hasOnline() {
        return onlineUrl != null;
    }

    // ---- me: position arrow and compass ----

    private double meLat = Double.NaN, meLon;
    private float meAccuracy;
    private boolean meStale, meFake;
    private float heading = Float.NaN;

    /** My position (null = none yet) and the way the phone faces (degrees true, NaN = no compass). */
    public void setMe(android.location.Location loc, float headingDeg) {
        if (loc != null) {
            noteMove(loc);
            meLat = loc.getLatitude();
            meLon = loc.getLongitude();
            meAccuracy = loc.hasAccuracy() ? loc.getAccuracy() : 0;
            meStale = System.currentTimeMillis() - loc.getTime() > 5 * 60000;
            meFake = FakeGps.isFake(loc);
        }
        heading = headingDeg;
        invalidate();
    }

    private static final long MOVE_WINDOW_MS = 60000;
    private static final double MOVE_MIN_M = 5;
    private final java.util.ArrayDeque<double[]> track = new java.util.ArrayDeque<double[]>();
    private String speedText;
    private boolean trackFake;

    /** Speed for the top right, only after moving more than 5 m in the last minute. */
    private void noteMove(android.location.Location loc) {
        long now = System.currentTimeMillis();
        boolean fake = FakeGps.isFake(loc);
        if (fake != trackFake) { // switching between real and fake GPS is a jump, not a speed
            track.clear();
            trackFake = fake;
        }
        double[] last = track.peekLast();
        if (last == null || last[1] != loc.getLatitude() || last[2] != loc.getLongitude()) {
            track.addLast(new double[]{now, loc.getLatitude(), loc.getLongitude()});
        }
        while (track.size() > 1 && now - track.peekFirst()[0] > MOVE_WINDOW_MS) track.removeFirst();
        double[] a = track.peekFirst(), b = track.peekLast();
        double metres = Geo.distanceM(a[1], a[2], b[1], b[2]), secs = (b[0] - a[0]) / 1000;
        if (metres <= MOVE_MIN_M || now - a[0] > 2 * MOVE_WINDOW_MS || secs < 1) {
            speedText = null;
            return;
        }
        double ms = loc.hasSpeed() && loc.getSpeed() > 0 ? loc.getSpeed() : metres / secs;
        if (ms > 300) { // over 1000 km/h: a position jump (a bad fix, or fake GPS moved), start again
            track.clear();
            track.addLast(new double[]{now, loc.getLatitude(), loc.getLongitude()});
            speedText = null;
            return;
        }
        speedText = Geo.imperial ? Math.round(ms * 2.23694) + " mph" : Math.round(ms * 3.6) + " km/h";
    }

    /**
     * Walkie mode: no compass, centre-on-me button or speed of its own (the screen has its own buttons for them).
     * Off for every other map.
     */
    private boolean bare;

    public void setBare(boolean on) {
        bare = on;
        invalidate();
    }

    /** "42 km/h" while moving (more than 5 m in the last minute), or null. */
    public String speedText() {
        return speedText;
    }

    /** Where my position is, {lat, lon}, or null before the first fix. */
    public double[] me() {
        return Double.isNaN(meLat) ? null : new double[]{meLat, meLon};
    }

    private final Paint mePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.Path arrow = new android.graphics.Path();

    private String meProblem;

    /** Shown in the map corner while there is no "Me" (e.g. waiting for a GPS fix); null hides it. */
    public void setMeProblem(String p) {
        if (p == null ? meProblem == null : p.equals(meProblem)) return;
        meProblem = p;
        invalidate();
    }

    /** The map was dragged by hand, so the + is somewhere the user chose (not just following Me). */
    private boolean movedByHand;

    /** "+ 1.2 km NE 45° from me" in the bottom corner once the + has been moved by hand. */
    private void drawCrossBearing(Canvas c, float d, float y) {
        if (!movedByHand || Double.isNaN(meLat)) return;
        double lat = centerLat(), lon = centerLon();
        double brg = Geo.bearing(meLat, meLon, lat, lon);
        String t = "+ is " + Geo.distance(Geo.distanceM(meLat, meLon, lat, lon)) + " " + Geo.compass(brg) + " "
                + Math.round(brg) + "° from me";
        c.drawText(t, 8 * d, y, haloPaint);
        c.drawText(t, 8 * d, y, textPaint);
    }

    private void drawMe(Canvas c, float d) {
        if (Double.isNaN(meLat)) {
            if (meProblem != null) {
                c.drawText(meProblem, 8 * d, getHeight() - 10 * d - creditH, haloPaint);
                c.drawText(meProblem, 8 * d, getHeight() - 10 * d - creditH, textPaint);
            }
            return;
        }
        drawCrossBearing(c, d, getHeight() - 10 * d - creditH);
        if (speedText != null && !bare) {
            float wt = textPaint.measureText(speedText), tx = getWidth() - 12 * d - wt;
            c.drawText(speedText, tx, 86 * d, haloPaint);
            c.drawText(speedText, tx, 86 * d, textPaint);
        }
        if (meFake && !movedByHand) {
            c.drawText("Me: (Fake) GPS position", 8 * d, getHeight() - 10 * d - creditH, haloPaint);
            c.drawText("Me: (Fake) GPS position", 8 * d, getHeight() - 10 * d - creditH, textPaint);
        }
        float mx = sx(Geo.lonToX(meLon, z)), my = sy(Geo.latToY(meLat, z));
        int blue = meStale ? 0xff90a4ae : 0xff2196f3;
        // Accuracy circle: metres per pixel at this latitude and zoom.
        double mPerPx = 156543.03 * Math.cos(Math.toRadians(meLat)) / (1 << z) * 256 / tilePx;
        float acc = (float) (meAccuracy / mPerPx);
        if (acc > 12 * d) {
            mePaint.setStyle(Paint.Style.FILL);
            mePaint.setColor((blue & 0x00ffffff) | 0x30000000);
            c.drawCircle(mx, my, acc, mePaint);
        }
        float s = 14 * d;
        mePaint.setStyle(Paint.Style.FILL);
        mePaint.setColor(blue);
        if (Float.isNaN(heading)) {
            c.drawCircle(mx, my, s * 0.6f, mePaint);
            c.drawCircle(mx, my, s * 0.6f, ringPaint);
        } else {
            arrow.reset();
            arrow.moveTo(0, -s);
            arrow.lineTo(s * 0.75f, s * 0.8f);
            arrow.lineTo(0, s * 0.35f);
            arrow.lineTo(-s * 0.75f, s * 0.8f);
            arrow.close();
            c.save();
            c.translate(mx, my);
            c.rotate(heading);
            c.drawPath(arrow, mePaint);
            c.drawPath(arrow, ringPaint);
            c.restore();
        }
        String me = meFake ? "Me (Fake)" : "Me";
        c.drawText(me, mx + s * 1.1f, my + s * 0.35f, haloPaint);
        c.drawText(me, mx + s * 1.1f, my + s * 0.35f, textPaint);
    }

    /** Small compass in the top right corner. The map is north up, so N stays at the top and the
     *  blue pointer shows the way I face, matching the Me arrow; the label is my heading. */
    private void drawCompass(Canvas c, float d) {
        if (Float.isNaN(heading)) return;
        float r = 22 * d, cx = getWidth() - r - 8 * d, cy = r + 8 * d;
        mePaint.setStyle(Paint.Style.FILL);
        mePaint.setColor(0xb0000000);
        c.drawCircle(cx, cy, r, mePaint);
        c.drawCircle(cx, cy, r, ringPaint);
        float nw = textPaint.measureText("N");
        mePaint.setColor(0xffff5252);
        mePaint.setTextSize(textPaint.getTextSize() * 0.85f);
        c.drawText("N", cx - nw * 0.42f, cy - r + mePaint.getTextSize() * 0.95f, mePaint);
        c.save();
        c.translate(cx, cy);
        c.rotate(heading);
        arrow.reset();
        arrow.moveTo(0, -r * 0.75f);
        arrow.lineTo(r * 0.3f, r * 0.45f);
        arrow.lineTo(0, r * 0.25f);
        arrow.lineTo(-r * 0.3f, r * 0.45f);
        arrow.close();
        mePaint.setColor(0xff2196f3);
        c.drawPath(arrow, mePaint);
        c.restore();
        String t = Math.round(heading) % 360 + "° " + Geo.compass(heading);
        float tw = textPaint.measureText(t);
        c.drawText(t, cx - tw / 2, cy + r + 16 * d, haloPaint);
        c.drawText(t, cx - tw / 2, cy + r + 16 * d, textPaint);
    }

    private static final int MIN_Z = 2, MAX_Z = 19;
    private final float tilePx;
    private double centerX, centerY; // in tile units at zoom z
    private int z = 12;
    private File offline, onlineCache;
    private String onlineUrl;
    private final List<Marker> markers = new ArrayList<Marker>();
    private OnMarkerTap onMarkerTap;

    private final LruCache<String, Bitmap> cache;
    private final Set<String> missing = new HashSet<String>();
    private final Set<String> queued = new HashSet<String>();
    private final LinkedBlockingDeque<int[]> queue = new LinkedBlockingDeque<int[]>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Paint tilePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint gridPaint = new Paint();
    private final Paint markerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ScaleGestureDetector scaler;
    private final GestureDetector gestures;
    private float pinch = 1f;

    public TileMapView(Context c, AttributeSet a) {
        super(c, a);
        float d = getResources().getDisplayMetrics().density;
        tilePx = 256 * Math.max(1f, d / 1.5f);
        int mem = (int) Math.min(Runtime.getRuntime().maxMemory() / 6, 48L * 1024 * 1024);
        cache = new LruCache<String, Bitmap>(mem) {
            @Override
            protected int sizeOf(String k, Bitmap b) {
                return b.getRowBytes() * b.getHeight();
            }
        };
        gridPaint.setColor(0xff263238);
        markerPaint.setStyle(Paint.Style.FILL);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(2 * d);
        ringPaint.setColor(Color.WHITE);
        textPaint.setColor(Color.WHITE);
        textPaint.setTextSize(14 * d);
        haloPaint.setColor(Color.BLACK);
        haloPaint.setTextSize(14 * d);
        haloPaint.setStyle(Paint.Style.STROKE);
        haloPaint.setStrokeWidth(3 * d);
        scaler = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector det) {
                pinch *= det.getScaleFactor();
                if (pinch > 1.6f) {
                    zoomBy(1, det.getFocusX(), det.getFocusY());
                    pinch = 1f;
                } else if (pinch < 0.62f) {
                    zoomBy(-1, det.getFocusX(), det.getFocusY());
                    pinch = 1f;
                }
                return true;
            }
        });
        gestures = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                centerX += dx / tilePx;
                centerY += dy / tilePx;
                movedByHand = true;
                invalidate();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                zoomBy(1, e.getX(), e.getY());
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                if (onLongPress == null) return;
                double tx = centerX + (e.getX() - getWidth() / 2f) / tilePx;
                double ty = centerY + (e.getY() - getHeight() / 2f) / tilePx;
                onLongPress.onLongPress(Geo.yToLat(ty, z), Geo.xToLon(tx, z));
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (cornerTap(e.getX(), e.getY())) return true;
                if (rulerOn) {
                    double tx = centerX + (e.getX() - getWidth() / 2f) / tilePx;
                    double ty = centerY + (e.getY() - getHeight() / 2f) / tilePx;
                    double[] p = {Geo.yToLat(ty, z), Geo.xToLon(tx, z)};
                    if (rulerA == null || rulerB != null) { // first point, or start again
                        rulerA = p;
                        rulerB = null;
                    } else {
                        rulerB = p;
                    }
                    invalidate();
                    return true;
                }
                Marker m = markerAt(e.getX(), e.getY());
                if (m != null && onMarkerTap != null) onMarkerTap.onMarkerTap(m);
                if (m == null && onDotTap != null) {
                    Dot d = dotAt(e.getX(), e.getY());
                    if (d != null && d.tag != null) {
                        onDotTap.onDotTap(d);
                        return true;
                    }
                }
                return m != null;
            }
        });
        Thread loader = new Thread(new Runnable() {
            @Override
            public void run() {
                loadLoop();
            }
        }, "tiles");
        loader.setDaemon(true);
        loader.start();
    }

    // ---- setup ----

    public void setSources(File offlineFolder, String onlineUrlOrNull, File onlineCacheDir) {
        offline = offlineFolder;
        onlineUrl = onlineUrlOrNull == null || onlineUrlOrNull.length() == 0 ? null : onlineUrlOrNull;
        onlineCache = onlineCacheDir;
        cache.evictAll();
        synchronized (missing) {
            missing.clear();
        }
        invalidate();
    }

    public void setMarkers(List<Marker> m) {
        markers.clear();
        markers.addAll(m);
        invalidate();
    }

    public void setOnMarkerTap(OnMarkerTap l) {
        onMarkerTap = l;
    }

    public void center(double lat, double lon, int zoom) {
        z = Math.max(MIN_Z, Math.min(MAX_Z, zoom));
        centerX = Geo.lonToX(lon, z);
        centerY = Geo.latToY(lat, z);
        movedByHand = false; // centred by a button (Me, Everyone, a contact): no "+ from me" line
        invalidate();
    }

    public double centerLat() {
        return Geo.yToLat(centerY, z);
    }

    public double centerLon() {
        return Geo.xToLon(centerX, z);
    }

    /** What the map shows now: {north, west, south, east}. */
    public double[] screenBox() {
        double hw = getWidth() / 2.0 / tilePx, hh = getHeight() / 2.0 / tilePx;
        return new double[]{Geo.yToLat(centerY - hh, z), Geo.xToLon(centerX - hw, z), Geo.yToLat(centerY + hh, z), Geo.xToLon(centerX + hw, z)};
    }

    public int zoom() {
        return z;
    }

    /** What is on screen: {north, west, south, east} in degrees. */
    public double[] bounds() {
        double hw = getWidth() / 2.0 / tilePx, hh = getHeight() / 2.0 / tilePx;
        return new double[]{Geo.yToLat(centerY - hh, z), Geo.xToLon(centerX - hw, z),
                Geo.yToLat(centerY + hh, z), Geo.xToLon(centerX + hw, z)};
    }

    /** Forget which tiles were missing (after a sync brought new ones) and draw again. */
    public void retryMissing() {
        synchronized (missing) {
            missing.clear();
        }
        invalidate();
    }

    /** Moves the view by screen pixels, like a drag (the map controls' arrows). */
    public void pan(float dxPx, float dyPx) {
        centerX += dxPx / tilePx;
        centerY += dyPx / tilePx;
        movedByHand = true;
        invalidate();
    }

    public void zoomBy(int dz, float fx, float fy) {
        int nz = Math.max(MIN_Z, Math.min(MAX_Z, z + dz));
        if (nz == z) return;
        // Keep the point under the finger still.
        double px = centerX + (fx - getWidth() / 2f) / tilePx;
        double py = centerY + (fy - getHeight() / 2f) / tilePx;
        double f = Math.pow(2, nz - z);
        px *= f;
        py *= f;
        centerX = px - (fx - getWidth() / 2f) / tilePx;
        centerY = py - (fy - getHeight() / 2f) / tilePx;
        z = nz;
        invalidate();
    }

    // ---- drawing ----

    private float sx(double tx) {
        return (float) ((tx - centerX) * tilePx + getWidth() / 2f);
    }

    private float sy(double ty) {
        return (float) ((ty - centerY) * tilePx + getHeight() / 2f);
    }

    private final Rect src = new Rect();
    private final RectF dst = new RectF();

    @Override
    protected void onDraw(Canvas c) {
        c.drawColor(0xff11181c);
        int n = 1 << z;
        int x0 = (int) Math.floor(centerX - getWidth() / 2f / tilePx), x1 = (int) Math.floor(centerX + getWidth() / 2f / tilePx);
        int y0 = (int) Math.floor(centerY - getHeight() / 2f / tilePx), y1 = (int) Math.floor(centerY + getHeight() / 2f / tilePx);
        int tiles = 0, blank = 0;
        for (int ty = Math.max(0, y0); ty <= Math.min(n - 1, y1); ty++) {
            for (int tx = x0; tx <= x1; tx++) {
                int wx = ((tx % n) + n) % n;
                dst.set(sx(tx), sy(ty), sx(tx + 1), sy(ty + 1));
                tiles++;
                if (!drawTile(c, 0, z, wx, ty)) {
                    blank++;
                    c.drawRect(dst.left, dst.top, dst.right, dst.top + 1, gridPaint);
                    c.drawRect(dst.left, dst.top, dst.left + 1, dst.bottom, gridPaint);
                }
                if (ovOn) drawTile(c, 1, z, wx, ty);
            }
        }
        boolean idle;
        synchronized (missing) {
            idle = queued.isEmpty();
        }
        if (onBlankArea != null && idle && tiles > 0 && blank * 2 >= tiles) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (onBlankArea != null) onBlankArea.onBlankArea();
                }
            });
        }
        float r = 8 * getResources().getDisplayMetrics().density;
        // Centre crosshair: "Add POI" drops a point here.
        float cxs = getWidth() / 2f, cys = getHeight() / 2f;
        c.drawLine(cxs - r, cys, cxs + r, cys, ringPaint);
        c.drawLine(cxs, cys - r, cxs, cys + r, ringPaint);
        for (Marker m : markers) {
            if (m.area != null) drawArea(c, m);
        }
        if (railLines != null && !railLines.isEmpty()) drawRail(c);
        if (route != null) drawRoute(c);
        drawTracks(c);
        drawDots(c);
        if (routeBlocked != null || routeVias != null) drawRouteMarks(c, getResources().getDisplayMetrics().density);
        for (Marker m : markers) {
            float mx = sx(Geo.lonToX(m.lon, z)), my = sy(Geo.latToY(m.lat, z));
            if (m.shape != null) {
                drawShape(c, m, mx, my, r);
                continue;
            }
            if (m.aim != null) drawCone(c, m.aim, mx, my);
            if (m.thumb != null) {
                float h = r * 2.4f;
                float w = h * m.thumb.getWidth() / Math.max(1, m.thumb.getHeight());
                dst.set(mx - w, my - h, mx + w, my + h);
                c.drawBitmap(m.thumb, null, dst, tilePaint);
                c.drawRect(dst, ringPaint);
                c.drawText(m.label, mx + w + r * 0.6f, my + r * 0.5f, haloPaint);
                c.drawText(m.label, mx + w + r * 0.6f, my + r * 0.5f, textPaint);
                continue;
            }
            if (m.icon >= 0) {
                float s = m.sizePct / 100f;
                if (m.arrow) drawHeading(c, mx, my, r * 1.8f * s, m.rotation);
                if (m.rotation != 0) {
                    c.save();
                    c.rotate(m.rotation, mx, my);
                }
                PoiIcons.draw(c, m.icon, mx, my, r * 3.6f * s);
                if (m.rotation != 0) c.restore();
                c.drawText(m.label, mx + r * 2f * s, my + r * 0.5f, haloPaint);
                c.drawText(m.label, mx + r * 2f * s, my + r * 0.5f, textPaint);
                continue;
            }
            markerPaint.setColor(m.colour);
            c.drawCircle(mx, my, r, markerPaint);
            c.drawCircle(mx, my, r, ringPaint);
            c.drawText(m.label, mx + r * 1.4f, my + r * 0.5f, haloPaint);
            c.drawText(m.label, mx + r * 1.4f, my + r * 0.5f, textPaint);
        }
        float d = getResources().getDisplayMetrics().density;
        creditH = trexCredit != null && trexOverlaps(bounds()) ? 13 * d : 0;
        drawMe(c, d);
        if (!bare) {
            drawCompass(c, d);
            drawCentreMe(c, d);
        }
        if (scaleY > 0) drawScale(c, d);
        if (rulerOn) drawRuler(c, d);
        drawTrexCredit(c, d);
    }

    // ---- scale bar and ruler (full map) ----

    /** Height of the scale bar from the top in dp (0 = no scale bar). */
    private int scaleY;
    private boolean rulerOn;
    private double[] rulerA, rulerB;
    private final Paint rulerLine = new Paint(Paint.ANTI_ALIAS_FLAG);

    public void setScaleBar(int topDp) {
        scaleY = topDp;
        invalidate();
    }

    /** Ruler mode: tap two points for the distance and bearing; a third tap starts again. */
    public void setRuler(boolean on) {
        rulerOn = on;
        rulerA = rulerB = null;
        invalidate();
    }

    public boolean rulerOn() {
        return rulerOn;
    }

    private void drawScale(Canvas c, float d) {
        double mPerPx = 156543.03 * Math.cos(Math.toRadians(centerLat())) / (1 << z) * 256 / tilePx;
        // The longest round length (1, 2 or 5 times a power of ten) that fits in 100 dp.
        double unit = Geo.imperial ? 0.3048 : 1; // metres in a foot or a metre
        double most = 100 * d * mPerPx / unit;
        double p = Math.pow(10, Math.floor(Math.log10(most)));
        double nice = most >= 5 * p ? 5 * p : most >= 2 * p ? 2 * p : p;
        if (Geo.imperial && nice >= 5280) { // round miles above a mile
            double mi = most / 5280, q = Math.pow(10, Math.floor(Math.log10(mi)));
            nice = (mi >= 5 * q ? 5 * q : mi >= 2 * q ? 2 * q : q) * 5280;
        }
        float w = (float) (nice * unit / mPerPx), x = 12 * d, y = scaleY * d;
        for (int pass = 0; pass < 2; pass++) {
            rulerLine.setStyle(Paint.Style.STROKE);
            rulerLine.setStrokeCap(Paint.Cap.BUTT);
            rulerLine.setStrokeWidth((pass == 0 ? 5 : 2.5f) * d);
            rulerLine.setColor(pass == 0 ? 0xc0000000 : 0xffffffff);
            c.drawLine(x, y, x + w, y, rulerLine);
            c.drawLine(x, y - 5 * d, x, y + 3 * d, rulerLine);
            c.drawLine(x + w, y - 5 * d, x + w, y + 3 * d, rulerLine);
        }
        String label = Geo.distance(nice * unit);
        c.drawText(label, x, y - 8 * d, haloPaint);
        c.drawText(label, x, y - 8 * d, textPaint);
    }

    private void drawRuler(Canvas c, float d) {
        if (rulerA == null) {
            label(c, "Tap the first point", d);
            return;
        }
        float ax = sx(Geo.lonToX(rulerA[1], z)), ay = sy(Geo.latToY(rulerA[0], z));
        rulerLine.setStrokeCap(Paint.Cap.ROUND);
        rulerLine.setStyle(Paint.Style.STROKE);
        if (rulerB != null) {
            float bx = sx(Geo.lonToX(rulerB[1], z)), by = sy(Geo.latToY(rulerB[0], z));
            rulerLine.setStrokeWidth(5 * d);
            rulerLine.setColor(0xc0000000);
            c.drawLine(ax, ay, bx, by, rulerLine);
            rulerLine.setStrokeWidth(2.5f * d);
            rulerLine.setColor(0xffffeb3b);
            c.drawLine(ax, ay, bx, by, rulerLine);
            dot(c, bx, by, d);
            double m = Geo.distanceM(rulerA[0], rulerA[1], rulerB[0], rulerB[1]);
            double brg = Geo.bearing(rulerA[0], rulerA[1], rulerB[0], rulerB[1]);
            double back = Geo.bearing(rulerB[0], rulerB[1], rulerA[0], rulerA[1]);
            label(c, Geo.distance(m) + "  " + Geo.compass(brg) + " " + Math.round(brg) % 360 + "°  (back " + Math.round(back) % 360 + "°)", d);
        } else {
            label(c, "Tap the second point", d);
        }
        dot(c, ax, ay, d);
    }

    private void dot(Canvas c, float x, float y, float d) {
        rulerLine.setStyle(Paint.Style.FILL);
        rulerLine.setColor(0xffffeb3b);
        c.drawCircle(x, y, 6 * d, rulerLine);
        rulerLine.setStyle(Paint.Style.STROKE);
        rulerLine.setStrokeWidth(1.5f * d);
        rulerLine.setColor(0xff000000);
        c.drawCircle(x, y, 6 * d, rulerLine);
    }

    /** The ruler's reading, on a dark band beside the Ruler button (clear of the other map buttons). */
    private void label(Canvas c, String s, float d) {
        float x = 126 * d, y = 186 * d, w = textPaint.measureText(s);
        rulerLine.setStyle(Paint.Style.FILL);
        rulerLine.setColor(0xb0000000);
        c.drawRect(x - 6 * d, y - 16 * d, x + w + 6 * d, y + 6 * d, rulerLine);
        c.drawText(s, x, y, textPaint);
    }

    private final Paint headingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** A direction arrow from the icon's edge, the way the unit faces or moves. */
    private void drawHeading(Canvas c, float x, float y, float half, int deg) {
        float d = getResources().getDisplayMetrics().density;
        double a = Math.toRadians(deg);
        float ux = (float) Math.sin(a), uy = (float) -Math.cos(a);
        float x0 = x + ux * half, y0 = y + uy * half, len = half + 26 * d;
        float x1 = x + ux * len, y1 = y + uy * len;
        for (int pass = 0; pass < 2; pass++) {
            headingPaint.setStyle(Paint.Style.STROKE);
            headingPaint.setStrokeCap(Paint.Cap.ROUND);
            headingPaint.setStrokeWidth((pass == 0 ? 6 : 3) * d);
            headingPaint.setColor(pass == 0 ? 0xc0000000 : 0xffffeb3b);
            c.drawLine(x0, y0, x1, y1, headingPaint);
            float hx = 9 * d;
            c.drawLine(x1, y1, x1 - ux * hx + uy * hx * 0.7f, y1 - uy * hx - ux * hx * 0.7f, headingPaint);
            c.drawLine(x1, y1, x1 - ux * hx - uy * hx * 0.7f, y1 - uy * hx + ux * hx * 0.7f, headingPaint);
        }
    }

    // ---- an offline route (lat, lon pairs), drawn under the markers ----

    private volatile double[] route;
    private final Paint routeLine = new Paint(Paint.ANTI_ALIAS_FLAG), routeHalo = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** Rail lines (lat, lon pairs each), drawn under routes and markers. */
    private volatile List<double[]> railLines;
    private final Paint railPaint = new Paint(Paint.ANTI_ALIAS_FLAG), railCase = new Paint(Paint.ANTI_ALIAS_FLAG);

    public void setRailLines(List<double[]> lines) {
        railLines = lines;
        invalidate();
    }

    private void drawRail(Canvas c) {
        float d = getResources().getDisplayMetrics().density;
        railCase.setStyle(Paint.Style.STROKE);
        railCase.setStrokeWidth(4.5f * d);
        railCase.setColor(0x99000000);
        railPaint.setStyle(Paint.Style.STROKE);
        railPaint.setStrokeWidth(2.5f * d);
        railPaint.setColor(0xffff6d00);
        railPaint.setPathEffect(new android.graphics.DashPathEffect(new float[]{8 * d, 5 * d}, 0));
        android.graphics.Path p = new android.graphics.Path();
        for (double[] r : railLines) {
            for (int i = 0; i + 1 < r.length; i += 2) {
                float x = sx(Geo.lonToX(r[i + 1], z)), y = sy(Geo.latToY(r[i], z));
                if (i == 0) p.moveTo(x, y);
                else p.lineTo(x, y);
            }
        }
        c.drawPath(p, railCase);
        c.drawPath(p, railPaint);
    }

    public void setRoute(double[] latLonPairs) {
        route = latLonPairs;
        invalidate();
    }

    // ---- recorded paths (path tracking): lines with direction arrows when zoomed in ----

    /** One path: its pieces (split at breaks), each {lat, lon, lat, lon, ...}, in its colour; a ring marks the start. */
    public static final class TrackLine {
        public final List<double[]> segments;
        public final int colour;
        public final String label;
        public final boolean startRing;

        public TrackLine(List<double[]> segments, int colour, String label, boolean startRing) {
            this.segments = segments;
            this.colour = colour;
            this.label = label;
            this.startRing = startRing;
        }
    }

    /** Arrows along a path from this zoom in (about street level). */
    public static final int TRACK_ARROW_ZOOM = 16;
    private volatile List<TrackLine> tracks;
    private final Paint trackLine = new Paint(Paint.ANTI_ALIAS_FLAG), trackHalo = new Paint(Paint.ANTI_ALIAS_FLAG),
            trackArrow = new Paint(Paint.ANTI_ALIAS_FLAG);

    public void setTracks(List<TrackLine> t) {
        tracks = t;
        invalidate();
    }

    /** A small coverage dot (mesh testing: Map mesh, Mapping walk). */
    public static final class Dot {
        public static final int FILLED = 0, RING = 1, STATION = 2, SQUARE = 3, FLAG = 4;
        public final double lat, lon;
        public final int colour, style;
        /** What the dot stands for (tapping a dot with a tag calls OnDotTap), or null. */
        public Object tag;
        /** Marked with a small cross (e.g. a fake GPS position, not real coverage). */
        public boolean mark;

        public Dot mark(boolean m) {
            mark = m;
            return this;
        }

        public Dot(double lat, double lon, int colour, int style) {
            this.lat = lat;
            this.lon = lon;
            this.colour = colour;
            this.style = style;
        }

        public Dot tag(Object t) {
            tag = t;
            return this;
        }
    }

    public interface OnDotTap {
        void onDotTap(Dot d);
    }

    private OnDotTap onDotTap;

    public void setOnDotTap(OnDotTap l) {
        onDotTap = l;
    }

    /** The tagged dot nearest a tap (within about 16 dp), newest first when they overlap. */
    private Dot dotAt(float x, float y) {
        List<Dot> all = dots;
        if (all == null) return null;
        float lim = 16 * getResources().getDisplayMetrics().density;
        Dot best = null;
        float bestD = lim * lim;
        for (int i = all.size() - 1; i >= 0; i--) {
            Dot p = all.get(i);
            if (p.tag == null) continue;
            float dx = sx(Geo.lonToX(p.lon, z)) - x, dy = sy(Geo.latToY(p.lat, z)) - y;
            float dd = dx * dx + dy * dy;
            if (dd < bestD) {
                bestD = dd;
                best = p;
            }
        }
        return best;
    }

    private volatile List<Dot> dots;
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG), dotEdge = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** Coverage dots drawn over tracks (null or empty = none). Only those on screen are drawn. */
    public void setDots(List<Dot> d) {
        if (d == dots) return;
        dots = d;
        invalidate();
    }

    private void drawDots(Canvas c) {
        List<Dot> all = dots;
        if (all == null || all.isEmpty()) return;
        float d = getResources().getDisplayMetrics().density;
        float r = (z >= 16 ? 5 : z >= 13 ? 4 : 3) * d;
        int w = getWidth(), h = getHeight();
        dotEdge.setStyle(Paint.Style.STROKE);
        dotEdge.setColor(0xc0000000);
        dotEdge.setStrokeWidth(1.2f * d);
        for (Dot p : all) {
            float x = sx(Geo.lonToX(p.lon, z)), y = sy(Geo.latToY(p.lat, z));
            if (x < -20 || y < -20 || x > w + 20 || y > h + 20) continue;
            dotPaint.setColor(p.colour);
            if (p.style == Dot.RING) {
                dotPaint.setStyle(Paint.Style.STROKE);
                dotPaint.setStrokeWidth(2.2f * d);
                c.drawCircle(x, y, r, dotEdge);
                c.drawCircle(x, y, r, dotPaint);
            } else if (p.style == Dot.STATION) { // the base antenna: a mast on a white disc with two radio waves each side
                dotPaint.setStyle(Paint.Style.FILL);
                dotPaint.setColor(0xffffffff);
                c.drawCircle(x, y, r * 2.6f, dotPaint);
                c.drawCircle(x, y, r * 2.6f, dotEdge);
                dotPaint.setColor(p.colour);
                dotPaint.setStyle(Paint.Style.STROKE);
                dotPaint.setStrokeWidth(1.8f * d);
                c.drawLine(x, y - r * 1.2f, x, y + r * 1.9f, dotPaint); // mast
                c.drawLine(x, y - r * 0.2f, x - r * 0.9f, y + r * 1.9f, dotPaint); // legs
                c.drawLine(x, y - r * 0.2f, x + r * 0.9f, y + r * 1.9f, dotPaint);
                android.graphics.RectF w1 = new android.graphics.RectF(x - r * 1.2f, y - r * 2.4f, x + r * 1.2f, y);
                android.graphics.RectF w2 = new android.graphics.RectF(x - r * 2.0f, y - r * 3.2f, x + r * 2.0f, y + r * 0.8f);
                c.drawArc(w1, 200, 50, false, dotPaint);
                c.drawArc(w1, 290, 50, false, dotPaint);
                c.drawArc(w2, 205, 40, false, dotPaint);
                c.drawArc(w2, 295, 40, false, dotPaint);
                dotPaint.setStyle(Paint.Style.FILL);
                c.drawCircle(x, y - r * 1.2f, r * 0.45f, dotPaint);
            } else if (p.style == Dot.SQUARE) {
                dotPaint.setStyle(Paint.Style.FILL);
                c.drawRect(x - r, y - r, x + r, y + r, dotPaint);
                c.drawRect(x - r, y - r, x + r, y + r, dotEdge);
            } else if (p.style == Dot.FLAG) { // a walk flag: a pole standing on the spot with a pennant
                dotPaint.setStyle(Paint.Style.STROKE);
                dotPaint.setStrokeWidth(2f * d);
                dotPaint.setColor(0xff212121);
                c.drawLine(x, y, x, y - r * 4.2f, dotPaint);
                android.graphics.Path f = new android.graphics.Path();
                f.moveTo(x, y - r * 4.2f);
                f.lineTo(x + r * 2.8f, y - r * 3.4f);
                f.lineTo(x, y - r * 2.6f);
                f.close();
                dotPaint.setStyle(Paint.Style.FILL);
                dotPaint.setColor(p.colour);
                c.drawPath(f, dotPaint);
                c.drawPath(f, dotEdge);
                c.drawCircle(x, y, r * 0.5f, dotEdge);
            } else {
                dotPaint.setStyle(Paint.Style.FILL);
                c.drawCircle(x, y, r, dotPaint);
                c.drawCircle(x, y, r, dotEdge);
            }
            if (p.mark) { // fake GPS: a small black cross through the dot
                c.drawLine(x - r * 1.3f, y - r * 1.3f, x + r * 1.3f, y + r * 1.3f, dotEdge);
                c.drawLine(x - r * 1.3f, y + r * 1.3f, x + r * 1.3f, y - r * 1.3f, dotEdge);
            }
        }
    }

    private void drawTracks(Canvas c) {
        List<TrackLine> all = tracks;
        if (all == null || all.isEmpty()) return;
        float d = getResources().getDisplayMetrics().density;
        for (Paint pt : new Paint[]{trackHalo, trackLine}) {
            pt.setStyle(Paint.Style.STROKE);
            pt.setStrokeJoin(Paint.Join.ROUND);
            pt.setStrokeCap(Paint.Cap.ROUND);
        }
        trackHalo.setStrokeWidth(7 * d);
        trackHalo.setColor(0xb0000000);
        trackLine.setStrokeWidth(4 * d);
        trackArrow.setStyle(Paint.Style.FILL);
        boolean arrows = z >= TRACK_ARROW_ZOOM;
        float gap = 70 * d;
        for (TrackLine t : all) {
            trackLine.setColor(t.colour);
            android.graphics.Path p = new android.graphics.Path();
            float lastX = 0, lastY = 0;
            boolean any = false;
            for (double[] s : t.segments) {
                for (int i = 0; i + 1 < s.length; i += 2) {
                    float x = sx(Geo.lonToX(s[i + 1], z)), y = sy(Geo.latToY(s[i], z));
                    if (i == 0) p.moveTo(x, y);
                    else p.lineTo(x, y);
                    lastX = x;
                    lastY = y;
                    any = true;
                }
                if (s.length == 2) p.lineTo(lastX + 0.1f, lastY); // a single point still shows as a dot
            }
            if (!any) continue;
            c.drawPath(p, trackHalo);
            c.drawPath(p, trackLine);
            if (arrows) {
                // Arrowheads every ~70 dp of screen, pointing the way the path went.
                trackArrow.setColor(0xffffffff);
                for (double[] s : t.segments) {
                    float run = gap / 2;
                    for (int i = 0; i + 3 < s.length; i += 2) {
                        float x1 = sx(Geo.lonToX(s[i + 1], z)), y1 = sy(Geo.latToY(s[i], z));
                        float x2 = sx(Geo.lonToX(s[i + 3], z)), y2 = sy(Geo.latToY(s[i + 2], z));
                        float dx = x2 - x1, dy = y2 - y1, len = (float) Math.sqrt(dx * dx + dy * dy);
                        if (len < 0.5f) continue;
                        float at = gap - run;
                        while (at <= len) {
                            float ax = x1 + dx * at / len, ay = y1 + dy * at / len;
                            if (ax > -20 && ay > -20 && ax < getWidth() + 20 && ay < getHeight() + 20) {
                                drawTrackArrow(c, ax, ay, dx / len, dy / len, d);
                            }
                            at += gap;
                        }
                        run = (run + len) % gap;
                    }
                }
            }
            if (t.startRing && t.segments.size() > 0 && t.segments.get(0).length >= 2) {
                double[] s0 = t.segments.get(0);
                float x = sx(Geo.lonToX(s0[1], z)), y = sy(Geo.latToY(s0[0], z));
                trackArrow.setColor(0xffffffff);
                c.drawCircle(x, y, 7 * d, trackArrow);
                trackArrow.setColor(t.colour);
                c.drawCircle(x, y, 5 * d, trackArrow);
                trackArrow.setColor(0xffffffff);
                c.drawCircle(x, y, 2 * d, trackArrow);
            }
            if (t.label != null && t.label.length() > 0) {
                Paint.Align a = textPaint.getTextAlign(), ha = haloPaint.getTextAlign();
                textPaint.setTextAlign(Paint.Align.LEFT);
                haloPaint.setTextAlign(Paint.Align.LEFT);
                c.drawText(t.label, lastX + 9 * d, lastY - 6 * d, haloPaint);
                c.drawText(t.label, lastX + 9 * d, lastY - 6 * d, textPaint);
                textPaint.setTextAlign(a);
                haloPaint.setTextAlign(ha);
            }
        }
    }

    /** A small white chevron with a dark edge, pointing along (ux, uy). */
    private void drawTrackArrow(Canvas c, float x, float y, float ux, float uy, float d) {
        float L = 6 * d, W = 4.5f * d;
        android.graphics.Path a = new android.graphics.Path();
        a.moveTo(x + ux * L, y + uy * L);
        a.lineTo(x - ux * L * 0.6f - uy * W, y - uy * L * 0.6f + ux * W);
        a.lineTo(x - ux * L * 0.2f, y - uy * L * 0.2f);
        a.lineTo(x - ux * L * 0.6f + uy * W, y - uy * L * 0.6f - ux * W);
        a.close();
        trackHalo.setStrokeWidth(2.5f * d);
        c.drawPath(a, trackHalo);
        trackHalo.setStrokeWidth(7 * d);
        c.drawPath(a, trackArrow);
    }

    /**
     * Route planning marks, lat, lon pairs: closed roads (red, crossed) and the points the route goes through,
     * each drawn by kind (0 via point: a small dot; 1 waypoint: a flag; 2 rest / meeting stop: a cup) with its label.
     */
    private volatile double[] routeBlocked, routeVias;
    private volatile int[] routeKinds;
    private volatile String[] routeLabels;

    public void setRouteMarks(double[] blocked, double[] vias) {
        setRouteMarks(blocked, vias, null, null);
    }

    public void setRouteMarks(double[] blocked, double[] vias, int[] kinds, String[] labels) {
        routeBlocked = blocked;
        routeVias = vias;
        routeKinds = kinds;
        routeLabels = labels;
        invalidate();
    }

    private void drawRouteMarks(Canvas c, float d) {
        double[] b = routeBlocked, v = routeVias;
        int[] kinds = routeKinds;
        String[] labels = routeLabels;
        Paint p = routeHalo;
        p.setStyle(Paint.Style.FILL);
        if (b != null) for (int i = 0; i + 1 < b.length; i += 2) {
            float x = sx(Geo.lonToX(b[i + 1], z)), y = sy(Geo.latToY(b[i], z));
            p.setColor(0xffd32f2f);
            c.drawCircle(x, y, 11 * d, p);
            routeLine.setColor(0xffffffff);
            routeLine.setStrokeWidth(3 * d);
            c.drawLine(x - 6 * d, y - 6 * d, x + 6 * d, y + 6 * d, routeLine);
            c.drawLine(x - 6 * d, y + 6 * d, x + 6 * d, y - 6 * d, routeLine);
        }
        if (v != null) for (int i = 0; i + 1 < v.length; i += 2) {
            float x = sx(Geo.lonToX(v[i + 1], z)), y = sy(Geo.latToY(v[i], z));
            int kind = kinds != null && i / 2 < kinds.length ? kinds[i / 2] : 0;
            if (kind == 1) drawFlag(c, x, y, d, p);
            else if (kind == 2) drawCup(c, x, y, d, p);
            else { // via point: a small dot
                p.setColor(0xffffffff);
                c.drawCircle(x, y, 5.5f * d, p);
                p.setColor(0xff1565c0);
                c.drawCircle(x, y, 4 * d, p);
            }
            String label = labels != null && i / 2 < labels.length ? labels[i / 2] : null;
            if (label != null && label.length() > 0) {
                Paint.Align a = textPaint.getTextAlign(), ha = haloPaint.getTextAlign();
                textPaint.setTextAlign(Paint.Align.LEFT);
                haloPaint.setTextAlign(Paint.Align.LEFT);
                float ly = y + textPaint.getTextSize() / 3 + (kind == 1 ? -14 * d : 0); // a flag's label beside the flag
                c.drawText(label, x + 15 * d, ly, haloPaint);
                c.drawText(label, x + 15 * d, ly, textPaint);
                textPaint.setTextAlign(a);
                haloPaint.setTextAlign(ha);
            }
            p.setStyle(Paint.Style.FILL);
        }
    }

    /** Waypoint: a purple flag on a pole, its foot on the point. */
    private static void drawFlag(Canvas c, float x, float y, float d, Paint p) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xffffffff);
        c.drawCircle(x, y, 4 * d, p);
        p.setColor(0xff6a1b9a);
        c.drawCircle(x, y, 2.5f * d, p);
        p.setColor(0xffffffff);
        c.drawRect(x - 1.8f * d, y - 22 * d, x + 1.8f * d, y, p);
        p.setColor(0xff4a148c);
        c.drawRect(x - 0.9f * d, y - 21 * d, x + 0.9f * d, y, p);
        android.graphics.Path f = new android.graphics.Path();
        f.moveTo(x + 0.9f * d, y - 21 * d);
        f.lineTo(x + 14 * d, y - 16 * d);
        f.lineTo(x + 0.9f * d, y - 11 * d);
        f.close();
        p.setColor(0xffffffff);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2 * d);
        c.drawPath(f, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xffab47bc);
        c.drawPath(f, p);
    }

    /** Rest / meeting stop: an orange disc with a white cup. */
    private static void drawCup(Canvas c, float x, float y, float d, Paint p) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xffffffff);
        c.drawCircle(x, y, 12.5f * d, p);
        p.setColor(0xffef6c00);
        c.drawCircle(x, y, 11 * d, p);
        p.setColor(0xffffffff);
        c.drawRect(x - 6 * d, y - 4 * d, x + 3 * d, y + 5 * d, p); // cup
        c.drawRect(x - 7.5f * d, y + 5.5f * d, x + 4.5f * d, y + 7 * d, p); // saucer
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.8f * d);
        c.drawCircle(x + 4.5f * d, y + 0.5f * d, 2.6f * d, p); // handle
        c.drawLine(x - 3.5f * d, y - 9 * d, x - 3.5f * d, y - 6 * d, p); // steam
        c.drawLine(x + 0.5f * d, y - 9 * d, x + 0.5f * d, y - 6 * d, p);
        p.setStyle(Paint.Style.FILL);
    }
    private void drawRoute(Canvas c) {
        double[] r = route;
        if (r == null || r.length < 4) return;
        float d = getResources().getDisplayMetrics().density;
        android.graphics.Path p = new android.graphics.Path();
        for (int i = 0; i + 1 < r.length; i += 2) {
            float x = sx(Geo.lonToX(r[i + 1], z)), y = sy(Geo.latToY(r[i], z));
            if (i == 0) p.moveTo(x, y);
            else p.lineTo(x, y);
        }
        for (Paint pt : new Paint[]{routeHalo, routeLine}) {
            pt.setStyle(Paint.Style.STROKE);
            pt.setStrokeJoin(Paint.Join.ROUND);
            pt.setStrokeCap(Paint.Cap.ROUND);
        }
        routeHalo.setStrokeWidth(9 * d);
        routeHalo.setColor(0xccffffff);
        routeLine.setStrokeWidth(5 * d);
        routeLine.setColor(0xff1e88e5);
        c.drawPath(p, routeHalo);
        c.drawPath(p, routeLine);
    }

    private final Paint areaFill = new Paint(Paint.ANTI_ALIAS_FLAG), areaLine = new Paint(Paint.ANTI_ALIAS_FLAG);

    private void drawArea(Canvas c, Marker m) {
        float d = getResources().getDisplayMetrics().density;
        areaFill.setStyle(Paint.Style.FILL);
        areaFill.setColor((m.colour & 0x00ffffff) | 0x38000000);
        areaLine.setStyle(Paint.Style.STROKE);
        areaLine.setStrokeWidth(2 * d);
        areaLine.setColor((m.colour & 0x00ffffff) | 0xd0000000);
        for (double[] r : m.area) {
            android.graphics.Path p = new android.graphics.Path();
            for (int i = 0; i + 1 < r.length; i += 2) {
                float x = sx(Geo.lonToX(r[i + 1], z)), y = sy(Geo.latToY(r[i], z));
                if (i == 0) p.moveTo(x, y);
                else p.lineTo(x, y);
            }
            p.close();
            c.drawPath(p, areaFill);
            c.drawPath(p, areaLine);
        }
    }

    // ---- top-right buttons: centre on me (the usual "my location" target) and the compass ----

    private float compassCx() {
        float d = getResources().getDisplayMetrics().density;
        return getWidth() - 22 * d - 8 * d;
    }

    /** Left of the compass (or in its place when there is no compass). */
    private float centreMeCx() {
        float d = getResources().getDisplayMetrics().density;
        return Float.isNaN(heading) ? compassCx() : compassCx() - 22 * d * 2 - 10 * d;
    }

    private void drawCentreMe(Canvas c, float d) {
        float r = 22 * d, cx = centreMeCx(), cy = r + 8 * d;
        mePaint.setStyle(Paint.Style.FILL);
        mePaint.setColor(0xb0000000);
        c.drawCircle(cx, cy, r, mePaint);
        c.drawCircle(cx, cy, r, ringPaint);
        // Target: a ring with four ticks and a dot, blue when there is a fix to go to.
        int col = Double.isNaN(meLat) ? 0xff9e9e9e : 0xff64b5f6;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.5f * d);
        p.setColor(col);
        c.drawCircle(cx, cy, r * 0.42f, p);
        c.drawLine(cx, cy - r * 0.72f, cx, cy - r * 0.42f, p);
        c.drawLine(cx, cy + r * 0.42f, cx, cy + r * 0.72f, p);
        c.drawLine(cx - r * 0.72f, cy, cx - r * 0.42f, cy, p);
        c.drawLine(cx + r * 0.42f, cy, cx + r * 0.72f, cy, p);
        p.setStyle(Paint.Style.FILL);
        c.drawCircle(cx, cy, r * 0.16f, p);
    }

    /** Taps on the two corner buttons; true if one was hit. */
    private boolean cornerTap(float x, float y) {
        if (bare) return false;
        float d = getResources().getDisplayMetrics().density;
        float r = 26 * d, cy = 22 * d + 8 * d;
        if (Math.hypot(x - centreMeCx(), y - cy) <= r) {
            if (Double.isNaN(meLat)) {
                android.widget.Toast.makeText(getContext(), meProblem != null ? meProblem : "No GPS fix yet",
                        android.widget.Toast.LENGTH_SHORT).show();
            } else {
                center(meLat, meLon, Math.max(z, 15));
            }
            return true;
        }
        if (!Float.isNaN(heading) && Math.hypot(x - compassCx(), y - cy) <= r) {
            android.content.Intent i = new android.content.Intent(getContext(), org.communitycomms.app.CompassActivity.class);
            if (movedByHand) { // the + / X was put somewhere: offer the bearing to it
                i.putExtra(org.communitycomms.app.CompassActivity.EXTRA_LAT, centerLat());
                i.putExtra(org.communitycomms.app.CompassActivity.EXTRA_LON, centerLon());
            }
            getContext().startActivity(i);
            return true;
        }
        return false;
    }

    /** Draws the tile, or a zoomed-in piece of an ancestor. Returns false if nothing at all. */
    private boolean drawTile(Canvas c, int layer, int tz, int tx, int ty) {
        for (int up = 0; up <= 5 && tz - up >= 0; up++) {
            int pz = tz - up, px = tx >> up, py = ty >> up;
            Bitmap b = cache.get(key(layer, pz, px, py));
            if (b == null) {
                if (up <= 1) request(layer, pz, px, py);
                continue;
            }
            int part = 1 << up;
            int w = b.getWidth() / part, h = b.getHeight() / part;
            int ox = (tx - (px << up)) * w, oy = (ty - (py << up)) * h;
            src.set(ox, oy, ox + w, oy + h);
            c.drawBitmap(b, src, dst, layer == 0 ? tilePaint : overlayPaint);
            return true;
        }
        return false;
    }

    private static String key(int layer, int z, int x, int y) {
        return (layer == 0 ? "" : "o") + z + "/" + x + "/" + y;
    }

    // ---- overlay layer (e.g. topographic over satellite), drawn see-through on top ----

    private boolean ovOn;
    private File ovOffline, ovCache;
    private String ovUrl;
    private final Paint overlayPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    /** Overlay sources (any may be null; all null = no overlay) and how see-through, 0-100 %. */
    public void setOverlay(File offlineFolder, String onlineUrlOrNull, File onlineCacheDir, int opacityPct) {
        ovOffline = offlineFolder;
        ovUrl = onlineUrlOrNull == null || onlineUrlOrNull.length() == 0 ? null : onlineUrlOrNull;
        ovCache = onlineCacheDir;
        ovOn = ovOffline != null || ovUrl != null || ovCache != null;
        overlayPaint.setAlpha(Math.max(0, Math.min(255, opacityPct * 255 / 100)));
        cache.evictAll();
        synchronized (missing) {
            missing.clear();
        }
        invalidate();
    }

    private void request(int layer, int tz, int tx, int ty) {
        String k = key(layer, tz, tx, ty);
        synchronized (missing) {
            if (missing.contains(k) || queued.contains(k)) return;
            queued.add(k);
        }
        queue.addFirst(new int[]{tz, tx, ty, layer}); // newest first: what is on screen now
    }

    // ---- loading ----

    private void loadLoop() {
        while (true) {
            int[] t;
            try {
                t = queue.takeFirst();
            } catch (InterruptedException e) {
                return;
            }
            String k = key(t[3], t[0], t[1], t[2]);
            Bitmap b = null;
            if (Math.abs(t[0] - z) <= 5) {
                boolean base = t[3] == 0;
                String url = base ? onlineUrl : ovUrl;
                File cacheDir = base ? onlineCache : ovCache;
                if (base && (trex != null || trexRemote != null)) b = fromTrex(t); // T.REX Arms Topo Map first, where it has the area
                if (b == null) b = fromFolder(base ? offline : ovOffline, t);
                if (b == null) b = fromFolder(cacheDir, t);
                // The LAN storage location (shared maps cache) before going online.
                String lu = base ? lanBaseUrl : lanOvUrl;
                String src = lu == null || lu.length() == 0 ? null : LanTiles.sourceId(lu);
                if (b == null && (lan != null || lan2 != null) && src != null) b = fromLan(src, cacheDir, t);
                // Then any named set in the LAN maps cache (e.g. "TAK Home") before going online.
                if (b == null && base && (lan != null || lan2 != null) && LanTiles.isImagery(lu)) {
                    for (String set : namedSets) {
                        b = fromLan(set, cacheDir, t);
                        if (b != null) break;
                    }
                }
                if (b == null && url != null) b = fromNet(url, cacheDir, t);
            }
            boolean idle;
            synchronized (missing) {
                queued.remove(k);
                if (b == null && Math.abs(t[0] - z) <= 5) missing.add(k);
                idle = queued.isEmpty();
            }
            if (b != null) cache.put(k, b);
            if (b != null || idle) { // idle: redraw once so a blank area is noticed
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        invalidate();
                    }
                });
            }
        }
    }

    // ---- T.REX Arms Topo Map (.mbtiles read from SQLite, read-only) ----

    private volatile List<TrexMaps.Entry> trex;
    private volatile String trexCredit;
    private final Paint creditPaint = new Paint(Paint.ANTI_ALIAS_FLAG), creditBg = new Paint();

    /** T.REX files on the cache server that this phone has no copy of: tiles are read from there as it pans. */
    private volatile List<TrexShare.Remote> trexRemote;
    private volatile LanTiles trexLan;
    private volatile File trexCache;
    private volatile String trexState = "";

    /**
     * The T.REX map to draw first: imported files (local), and files on the cache server (remote, read
     * tile by tile through the LAN storage and kept in cacheDir). All null = off.
     */
    public void setTrex(List<TrexMaps.Entry> files, List<TrexShare.Remote> remote, LanTiles lanStore, File cacheDir) {
        List<TrexMaps.Entry> l = files == null || files.isEmpty() ? null : files;
        List<TrexShare.Remote> r = remote == null || remote.isEmpty() || lanStore == null || !lanStore.configured() ? null : remote;
        StringBuilder key = new StringBuilder();
        if (l != null) for (TrexMaps.Entry e : l) key.append(e.file.getName()).append('|');
        key.append('/');
        if (r != null) for (TrexShare.Remote x : r) key.append(x.file).append(x.tilesShared).append('|');
        trex = l;
        trexRemote = r;
        trexLan = r == null ? null : lanStore;
        trexCache = cacheDir;
        List<String> credits = new ArrayList<String>();
        if (l != null) for (TrexMaps.Entry e : l) credits.add(e.attribution);
        if (r != null) for (TrexShare.Remote x : r) credits.add(x.attribution);
        trexCredit = l == null && r == null ? null : TrexMaps.attributionOf(credits);
        if (key.toString().equals(trexState)) return;
        trexState = key.toString();
        cache.evictAll();
        synchronized (missing) {
            missing.clear();
        }
        invalidate();
    }

    private boolean trexOverlaps(double[] box) {
        List<TrexMaps.Entry> l = trex;
        List<TrexShare.Remote> r = trexRemote;
        if (l != null && TrexMaps.overlaps(l, box)) return true;
        if (r != null) for (TrexShare.Remote x : r) if (x.overlaps(box[0], box[1], box[2], box[3])) return true;
        return false;
    }

    private int trexTop() {
        int top = TrexMaps.maxZoom(trex);
        List<TrexShare.Remote> r = trexRemote;
        if (r != null) for (TrexShare.Remote x : r) top = Math.max(top, x.maxZoom);
        return top;
    }

    /** One T.REX tile's bytes: an imported file, else the copy kept from the cache server, else the server. */
    private byte[] trexBytes(int z, int x, int y) {
        byte[] b = TrexMaps.tile(trex, z, x, y);
        if (b != null) return b;
        List<TrexShare.Remote> r = trexRemote;
        LanTiles lan = trexLan;
        if (r == null || lan == null) return null;
        boolean covered = false;
        for (TrexShare.Remote rr : r) if (rr.covers(z, x, y)) covered = true;
        if (!covered) return null;
        File dir = trexCache;
        File kept = dir == null ? null : new File(dir, z + "/" + x + "/" + y + ".jpg");
        if (kept != null && kept.isFile()) {
            try {
                java.io.FileInputStream in = new java.io.FileInputStream(kept);
                byte[] data = new byte[(int) kept.length()];
                int got = 0, k;
                while (got < data.length && (k = in.read(data, got, data.length - got)) > 0) got += k;
                in.close();
                if (got == data.length) return data;
            } catch (java.io.IOException ignored) {
            }
        }
        b = lan.getPath(TrexShare.tilePath(z, x, y));
        if (b != null && kept != null) {
            try {
                kept.getParentFile().mkdirs();
                FileOutputStream os = new FileOutputStream(kept);
                os.write(b);
                os.close();
            } catch (java.io.IOException ignored) {
            }
        }
        return b;
    }

    /** The tile, or past the map's top zoom a scaled-up piece of its deepest tile (up to 6 levels). */
    private Bitmap fromTrex(int[] t) {
        int top = trexTop();
        for (int up = 0; up <= 6 && t[0] - up >= 0; up++) {
            int pz = t[0] - up;
            if (up > 0 && pz > top) continue;
            byte[] data = trexBytes(pz, t[1] >> up, t[2] >> up);
            if (data == null) {
                if (up == 0 && t[0] <= top) return null; // inside its zooms: missing here, use the other sources
                continue;
            }
            Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length);
            if (b == null || up == 0) return b;
            int part = 1 << up, w = Math.max(1, b.getWidth() / part), h = Math.max(1, b.getHeight() / part);
            int ox = (t[1] - ((t[1] >> up) << up)) * w, oy = (t[2] - ((t[2] >> up) << up)) * h;
            Bitmap piece = Bitmap.createBitmap(b, ox, oy, w, h);
            Bitmap out = Bitmap.createScaledBitmap(piece, 256, 256, true);
            if (piece != b && piece != out) piece.recycle();
            if (b != out) b.recycle();
            return out;
        }
        return null;
    }

    /** "© OpenStreetMap contributors · …" along the bottom while the T.REX map is on screen. */
    /** Height of the credit strip along the bottom this frame (0 = none); texts drawn there move up. */
    private float creditH;

    private void drawTrexCredit(Canvas c, float d) {
        String s = trexCredit;
        if (s == null || creditH <= 0) return;
        creditPaint.setColor(0xff202020);
        creditPaint.setTextSize(10 * d);
        float pad = 3 * d, maxW = getWidth() - 2 * pad;
        String line = s;
        while (line.length() > 8 && creditPaint.measureText(line) > maxW - 2 * pad) line = line.substring(0, line.length() - 2);
        if (!line.equals(s)) line = line.substring(0, line.length() - 1) + "…";
        float w = creditPaint.measureText(line), h = 13 * d;
        float x = getWidth() - w - 2 * pad, y = getHeight() - h;
        creditBg.setColor(0xc0ffffff);
        c.drawRect(x - pad, y, getWidth(), getHeight(), creditBg);
        c.drawText(line, x, getHeight() - 3.5f * d, creditPaint);
    }

    private static Bitmap fromFolder(File root, int[] t) {
        if (root == null) return null;
        String base = t[0] + File.separator + t[1] + File.separator + t[2];
        for (String ext : new String[]{".jpg", ".png", ".jpeg", ".webp"}) {
            File f = new File(root, base + ext);
            if (f.isFile()) return BitmapFactory.decodeFile(f.getPath());
        }
        return null;
    }

    private volatile LanTiles lan, lan2;
    /** LAN storage use since the app started: tiles read from it, given to it, and tries that failed (map label). */
    public static final java.util.concurrent.atomic.AtomicInteger lanGot = new java.util.concurrent.atomic.AtomicInteger(),
            lanSent = new java.util.concurrent.atomic.AtomicInteger(), lanFailed = new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.ExecutorService lanUploads = java.util.concurrent.Executors.newSingleThreadExecutor();

    private volatile String lanBaseUrl, lanOvUrl;

    /**
     * The LAN storage location (null = none): read before going online (and while offline), and given
     * every online tile. The URLs name the tile sources even while online tiles are off.
     */
    /** Named tile sets found in the LAN maps cache (looked up when the LAN storage is set). */
    private volatile java.util.List<String> namedSets = new java.util.ArrayList<String>();

    public void setLan(LanTiles l, String baseTileUrl, String overlayTileUrl) {
        lan = l != null && l.configured() ? l : null;
        lan2 = LanTiles.secondary(getContext()); // the secondary map server, for when the primary is off
        final LanTiles found = lan != null ? lan : lan2;
        if (found != null) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    java.util.List<String> sets = found.namedSets();
                    LanTiles two = lan2;
                    if (sets.isEmpty() && two != null && two != found) sets = two.namedSets();
                    android.util.Log.i("TileMapView", "named LAN tile sets: " + sets);
                    namedSets = sets;
                    if (!sets.isEmpty()) {
                        synchronized (missing) {
                            missing.clear(); // they may hold tiles that were missing
                        }
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                invalidate();
                            }
                        });
                    }
                }
            }, "lan-sets").start();
        } else {
            namedSets = new java.util.ArrayList<String>();
        }
        lanBaseUrl = baseTileUrl;
        lanOvUrl = overlayTileUrl;
        synchronized (missing) {
            missing.clear(); // tiles missing before may be on the LAN
        }
        invalidate();
    }

    private Bitmap fromLan(String source, File cacheDir, int[] t) {
        LanTiles a = lan, b2 = lan2;
        byte[] data = a == null ? null : a.get(source, t[0], t[1], t[2]);
        if (data == null && b2 != null) data = b2.get(source, t[0], t[1], t[2]);
        if (data == null) return null;
        lanGot.incrementAndGet();
        Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length);
        if (b != null && cacheDir != null) {
            try {
                File out = new File(cacheDir, t[0] + "/" + t[1] + "/" + t[2] + ".jpg");
                out.getParentFile().mkdirs();
                FileOutputStream os = new FileOutputStream(out);
                os.write(data);
                os.close();
            } catch (java.io.IOException ignored) {
            }
        }
        return b;
    }

    private Bitmap fromNet(String onlineUrl, File onlineCache, int[] t) {
        String u = onlineUrl.replace("{z}", String.valueOf(t[0])).replace("{x}", String.valueOf(t[1]))
                .replace("{y}", String.valueOf(t[2]));
        try {
            HttpURLConnection c = org.communitycomms.app.net.LanNet.open(new java.net.URL(u));
            Tls12SocketFactory.apply(c);
            c.setConnectTimeout(6000);
            c.setReadTimeout(8000);
            // OSM blocks some agent strings (an "offline" one got its "Access blocked" tile), so keep this plain.
            c.setRequestProperty("User-Agent", "YourCommunityCommunications/0.2 (Android; sideloaded field radio app)");
            if (c.getResponseCode() != 200) {
                android.util.Log.w("TileMapView", "tile HTTP " + c.getResponseCode() + " " + u);
                return null;
            }
            InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            byte[] data = bo.toByteArray();
            Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length);
            if (b != null && onlineCache != null) {
                // Saved with .jpg so fromFolder finds it; PNG data in a .jpg name still decodes.
                File out = new File(onlineCache, t[0] + "/" + t[1] + "/" + t[2] + ".jpg");
                out.getParentFile().mkdirs();
                FileOutputStream os = new FileOutputStream(out);
                os.write(data);
                os.close();
            }
            final LanTiles l = lan != null ? lan : lan2, second = lan2;
            if (b != null && l != null && !onlineUrl.startsWith(l.base() + "/")) {
                // Copy it to the LAN storage location too (not when it came from there, e.g. a map
                // set kept on the LAN store and used as a custom URL), so other phones need not fetch it online.
                // Filed under the source it really came from: on Android 4.x that is Google's road
                // map, which must not land in the OpenStreetMap folder the phone reads from.
                final String src = LanTiles.sourceId(onlineUrl);
                final int[] tt = t.clone();
                final byte[] dd = data;
                lanUploads.execute(new Runnable() {
                    @Override
                    public void run() {
                        // The primary, or the secondary map server if the primary is off.
                        if (l.put(src, tt[0], tt[1], tt[2], dd) || (second != null && second != l && second.put(src, tt[0], tt[1], tt[2], dd))) {
                            lanSent.incrementAndGet();
                        } else {
                            lanFailed.incrementAndGet();
                        }
                    }
                });
            }
            return b;
        } catch (Exception e) {
            android.util.Log.w("TileMapView", "tile fetch failed: " + u + ": " + e);
            return null;
        }
    }

    // ---- touch ----

    private final Paint shapeFill = new Paint(Paint.ANTI_ALIAS_FLAG), shapeLine = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Paint coneFill = new Paint(Paint.ANTI_ALIAS_FLAG), coneLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF coneOval = new RectF();

    /** Which way a photo was taken: a see-through wedge as wide as the camera's view. */
    private void drawCone(Canvas c, float[] aim, float mx, float my) {
        float len = 90 * getResources().getDisplayMetrics().density;
        coneFill.setStyle(Paint.Style.FILL);
        coneFill.setColor(0x4400b0ff);
        coneLine.setStyle(Paint.Style.STROKE);
        coneLine.setStrokeWidth(1.5f * getResources().getDisplayMetrics().density);
        coneLine.setColor(0xcc00b0ff);
        coneOval.set(mx - len, my - len, mx + len, my + len);
        // Canvas angles start east and run clockwise; map bearings start north.
        float start = aim[0] - 90 - aim[1] / 2;
        c.drawArc(coneOval, start, aim[1], true, coneFill);
        c.drawArc(coneOval, start, aim[1], true, coneLine);
    }

    /** A map point drawn as a shape: rectangle, circle, oval, line, arrow or text box. */
    private void drawShape(Canvas c, Marker m, float mx, float my, float r) {
        Poi.Shape s = m.shape;
        float d = getResources().getDisplayMetrics().density;
        float x2 = sx(Geo.lonToX(s.lon2, z)), y2 = sy(Geo.latToY(s.lat2, z));
        shapeFill.setStyle(Paint.Style.FILL);
        shapeFill.setColor(s.bg);
        shapeLine.setStyle(Paint.Style.STROKE);
        shapeLine.setStrokeWidth(3 * d);
        shapeLine.setColor(s.fg);
        shapeLine.setStrokeCap(Paint.Cap.ROUND);
        float lx = mx, ly = my;
        switch (s.type) {
            case Poi.RECT:
            case Poi.OVAL: {
                float hw = Math.abs(x2 - mx), hh = Math.abs(y2 - my);
                android.graphics.RectF rf = new android.graphics.RectF(mx - hw, my - hh, mx + hw, my + hh);
                if (s.type == Poi.RECT) {
                    if ((s.bg >>> 24) != 0) c.drawRect(rf, shapeFill);
                    c.drawRect(rf, shapeLine);
                } else {
                    if ((s.bg >>> 24) != 0) c.drawOval(rf, shapeFill);
                    c.drawOval(rf, shapeLine);
                }
                // Label in the middle of the shape, so it cannot drift onto a neighbour.
                lx = mx;
                ly = my + textPaint.getTextSize() / 3;
                break;
            }
            case Poi.CIRCLE: {
                double mPerPx = 156543.03 * Math.cos(Math.toRadians(m.lat)) / (1 << z) * 256 / tilePx;
                float rad = (float) (s.radiusM / mPerPx);
                if ((s.bg >>> 24) != 0) c.drawCircle(mx, my, rad, shapeFill);
                c.drawCircle(mx, my, rad, shapeLine);
                lx = mx;
                ly = my + textPaint.getTextSize() / 3;
                break;
            }
            case Poi.LINE:
            case Poi.ARROW: {
                c.drawLine(mx, my, x2, y2, shapeLine);
                if (s.type == Poi.ARROW) {
                    double a = Math.atan2(y2 - my, x2 - mx);
                    float hl = 14 * d;
                    c.drawLine(x2, y2, x2 - (float) (hl * Math.cos(a - 0.5)), y2 - (float) (hl * Math.sin(a - 0.5)), shapeLine);
                    c.drawLine(x2, y2, x2 - (float) (hl * Math.cos(a + 0.5)), y2 - (float) (hl * Math.sin(a + 0.5)), shapeLine);
                }
                lx = (mx + x2) / 2;
                ly = (my + y2) / 2 - 6 * d;
                break;
            }
            default: { // text box
                textPaint.setColor(s.fg);
                String[] lines = m.label.length() == 0 ? new String[]{"…"} : m.label.split(" / ");
                float w = 0;
                for (String l : lines) w = Math.max(w, textPaint.measureText(l));
                float lh = textPaint.getTextSize() * 1.25f, pad = 6 * d;
                android.graphics.RectF box = new android.graphics.RectF(mx - w / 2 - pad, my - lines.length * lh / 2 - pad,
                        mx + w / 2 + pad, my + lines.length * lh / 2 + pad);
                shapeFill.setColor((s.bg >>> 24) == 0 ? 0xcc101418 : s.bg | 0xc0000000);
                c.drawRoundRect(box, 4 * d, 4 * d, shapeFill);
                shapeLine.setStrokeWidth(1.5f * d);
                c.drawRoundRect(box, 4 * d, 4 * d, shapeLine);
                for (int i = 0; i < lines.length; i++) {
                    c.drawText(lines[i], mx - w / 2, box.top + pad + (i + 0.85f) * lh, textPaint);
                }
                textPaint.setColor(Color.WHITE);
                return;
            }
        }
        if (m.label.length() > 0) {
            // Centred on the point chosen above (middle of the shape, or just above a line's middle).
            Paint.Align ha = haloPaint.getTextAlign(), ta = textPaint.getTextAlign();
            haloPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTextAlign(Paint.Align.CENTER);
            c.drawText(m.label, lx, ly, haloPaint);
            c.drawText(m.label, lx, ly, textPaint);
            haloPaint.setTextAlign(ha);
            textPaint.setTextAlign(ta);
        }
    }

    private Marker markerAt(float x, float y) {
        float best = 40 * getResources().getDisplayMetrics().density;
        Marker hit = null;
        for (Marker m : markers) {
            float dx = sx(Geo.lonToX(m.lon, z)) - x, dy = sy(Geo.latToY(m.lat, z)) - y;
            float d = (float) Math.sqrt(dx * dx + dy * dy);
            if (d < best) {
                best = d;
                hit = m;
            }
        }
        return hit;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        scaler.onTouchEvent(e);
        if (!scaler.isInProgress()) gestures.onTouchEvent(e);
        return true;
    }
}
