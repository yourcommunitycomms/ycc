package org.communitycomms.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * Browser screen status on the home screens (radio home, map home, commander view, Walkie, TV mode) while the
 * Browser screen tick is on: a small bar with the server state, the address to type, the view, PIN on / off and
 * who is watching; collapsible to a button-sized screen icon, green with a count when a browser is watching and
 * grey when nobody is (remembered). Long-press or the gear opens the Browser screen settings. Sits at the left
 * edge, half way down, clear of the PTT and the map's corner buttons; under the black screen cover.
 */
final class BrowserBar {
    private BrowserBar() {
    }

    static final String TAG = "browserBar";
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Holder current;

    private static boolean homeScreen(Activity a) {
        return a instanceof MainActivity || a instanceof WalkieActivity || a instanceof TvActivity;
    }

    static boolean collapsed(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("bsBarCollapsed", false);
    }

    private static void setCollapsed(Context c, boolean on) {
        c.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean("bsBarCollapsed", on).commit();
    }

    static void attach(Activity a) {
        detach(a);
        if (!homeScreen(a)) return;
        ViewGroup content = (ViewGroup) a.findViewById(android.R.id.content);
        if (content == null) return;
        View old = content.findViewWithTag(TAG);
        if (old != null) content.removeView(old);
        Holder h = new Holder(a);
        content.addView(h.root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.LEFT | Gravity.CENTER_VERTICAL));
        current = h;
        main.post(h.tick);
    }

    static void detach(Activity a) {
        if (current != null && current.activity == a) {
            main.removeCallbacks(current.tick);
            current = null;
        }
    }

    /** Draws a screen with cast waves; green with a count badge when watched, grey when not. */
    static final class Icon extends View {
        int count;
        boolean running;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        Icon(Context c) {
            super(c);
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight(), d = getResources().getDisplayMetrics().density;
            int colour = !running ? 0xff8d6e63 : count > 0 ? 0xff43a047 : 0xff616161;
            p.setStyle(Paint.Style.FILL);
            p.setColor(colour);
            r.set(0, 0, w, h);
            cv.drawRoundRect(r, 8 * d, 8 * d, p);
            // the screen
            p.setColor(0xffffffff);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2.2f * d);
            r.set(w * 0.2f, h * 0.24f, w * 0.8f, h * 0.66f);
            cv.drawRoundRect(r, 2 * d, 2 * d, p);
            cv.drawLine(w * 0.38f, h * 0.78f, w * 0.62f, h * 0.78f, p);
            cv.drawLine(w * 0.5f, h * 0.66f, w * 0.5f, h * 0.78f, p);
            // cast waves from the screen's lower left corner
            for (int i = 1; i <= 2; i++) {
                float rad = w * 0.09f * i;
                r.set(w * 0.2f - rad, h * 0.66f - rad, w * 0.2f + rad, h * 0.66f + rad);
                cv.drawArc(r, 270, 90, false, p);
            }
            if (count > 0) {
                float br = 8 * d, bx = w - br * 0.9f, by = br * 0.9f;
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xfff0c75e);
                cv.drawCircle(bx, by, br, p);
                p.setColor(0xff0f1f16);
                p.setTextSize(11 * d);
                p.setTypeface(Typeface.DEFAULT_BOLD);
                p.setTextAlign(Paint.Align.CENTER);
                cv.drawText(count > 9 ? "9+" : String.valueOf(count), bx, by + 4 * d, p);
            }
        }
    }

    private static final class Holder {
        final Activity activity;
        final LinearLayout root;
        final Icon icon;
        final TextView text, arrow, gear;
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (current != Holder.this) return;
                ViewGroup content = (ViewGroup) activity.findViewById(android.R.id.content);
                if (content != null && root.getParent() != content) { // the screen rebuilt its layout: put the bar back
                    if (root.getParent() instanceof ViewGroup) ((ViewGroup) root.getParent()).removeView(root);
                    content.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.LEFT | Gravity.CENTER_VERTICAL));
                }
                update();
                main.postDelayed(this, 2000);
            }
        };

        Holder(final Activity a) {
            activity = a;
            float d = a.getResources().getDisplayMetrics().density;
            root = new LinearLayout(a);
            root.setTag(TAG);
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setGravity(Gravity.CENTER_VERTICAL);
            root.setPadding((int) (4 * d), (int) (4 * d), (int) (4 * d), (int) (4 * d));
            icon = new Icon(a);
            int s = (int) (44 * d);
            root.addView(icon, new LinearLayout.LayoutParams(s, s));
            text = new TextView(a);
            text.setTextColor(0xffe8f0ea);
            text.setTextSize(12);
            text.setPadding((int) (8 * d), 0, (int) (4 * d), 0);
            text.setMaxWidth((int) (a.getResources().getDisplayMetrics().widthPixels * 0.62f));
            root.addView(text);
            gear = button(a, "⚙", d);
            root.addView(gear);
            arrow = button(a, "◀", d);
            root.addView(arrow);
            View.OnClickListener toggle = new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    setCollapsed(a, !collapsed(a));
                    update();
                }
            };
            icon.setOnClickListener(toggle);
            arrow.setOnClickListener(toggle);
            text.setOnClickListener(toggle);
            View.OnClickListener settings = new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    a.startActivity(new Intent(a, BrowserScreenActivity.class));
                }
            };
            gear.setOnClickListener(settings);
            View.OnLongClickListener longSettings = new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    a.startActivity(new Intent(a, BrowserScreenActivity.class));
                    return true;
                }
            };
            icon.setOnLongClickListener(longSettings);
            text.setOnLongClickListener(longSettings);
            root.setOnLongClickListener(longSettings);
            icon.setContentDescription("Browser screen status");
            update();
        }

        private static TextView button(Context c, String s, float d) {
            TextView t = new TextView(c);
            t.setText(s);
            t.setTextSize(20);
            t.setTextColor(0xfff0c75e);
            t.setGravity(Gravity.CENTER);
            t.setMinWidth((int) (40 * d));
            t.setMinHeight((int) (44 * d));
            return t;
        }

        void update() {
            boolean on = BrowserScreen.enabled(activity);
            if (!on || LightDiscipline.blackedOut(activity)) {
                root.setVisibility(View.GONE);
                return;
            }
            root.setVisibility(View.VISIBLE);
            boolean running = BrowserScreen.running();
            int watching = BrowserScreen.watching();
            icon.running = running;
            icon.count = running ? watching : 0;
            icon.invalidate();
            boolean small = collapsed(activity);
            text.setVisibility(small ? View.GONE : View.VISIBLE);
            gear.setVisibility(small ? View.GONE : View.VISIBLE);
            arrow.setVisibility(small ? View.GONE : View.VISIBLE);
            root.setBackgroundColor(small ? 0x00000000 : 0xe60f1f16);
            if (small) return;
            StringBuilder sb = new StringBuilder();
            String err = BrowserScreen.error();
            sb.append("Browser screen: ").append(running ? "running" : err != null ? "not running" : "starting…");
            if (!running && err != null) sb.append("\n").append(err);
            List<String> urls = BrowserScreen.urls(activity);
            String dev = BrowserScreen.deviceName(activity);
            if (running) {
                if (urls.isEmpty()) sb.append("\nNo network address yet");
                for (int i = 0; i < urls.size() && i < 2; i++) sb.append("\n").append(urls.get(i));
                if (dev.length() > 0) sb.append("\nDevice: ").append(dev);
            }
            int v = BrowserScreen.view(activity);
            String last = BrowserScreen.lastView;
            String showing = BrowserScreen.VIEW_NAMES[v];
            for (int i = 0; i < BrowserScreen.VIEW_KEYS.length; i++) if (BrowserScreen.VIEW_KEYS[i].equals(last)) showing = BrowserScreen.VIEW_NAMES[i];
            sb.append("\nView: ").append(showing).append(" · PIN ").append(BrowserScreen.pin(activity).length() > 0 ? "on" : "off");
            long lr = BrowserScreen.lastRequestMs;
            String ago = lr == 0 ? "no requests yet" : "last " + org.communitycomms.app.geo.Geo.age(System.currentTimeMillis() - lr);
            sb.append("\n").append(watching > 0 ? "Watching: " + watching + " (" + ago + ")" : "Nobody watching (" + ago + ")");
            text.setText(sb.toString());
        }
    }
}
