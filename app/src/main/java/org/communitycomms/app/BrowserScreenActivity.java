package org.communitycomms.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * Settings > Network > Browser screen: the addresses to type in the car (with QR codes), the view-only note, and
 * the settings (port, view, refresh, PIN, show address). Reached when the Advanced and Region feature is ticked.
 */
public final class BrowserScreenActivity extends Activity {
    private LinearLayout addrBox;
    private TextView state;
    private EditText port, pin;
    private CheckBox on;
    private final android.os.Handler h = new android.os.Handler();
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            showState();
            h.postDelayed(this, 5000); // addresses change when the WiFi does
        }
    };
    private String shownUrls = "";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle("Browser screen (car)");
        float d = getResources().getDisplayMetrics().density;
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = (int) (14 * d);
        root.setPadding(p, p, p, p);
        sv.addView(root);
        setContentView(sv);

        text(root, "A view-only web page of YCC's map or commander screen, for a car's browser (or any browser) "
                + "on the same network. Nothing can be said, sent or changed from the browser.", 14, 0xffcfe3d4);

        on = new CheckBox(this);
        on.setText("Browser screen on");
        on.setChecked(BrowserScreen.enabled(this));
        on.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean checked) {
                save();
                new Prefs(BrowserScreenActivity.this).setMenuOn(BrowserScreen.FEATURE, checked);
                if (checked) BrowserScreen.warnOnEnable(BrowserScreenActivity.this);
                else BrowserScreen.sync(BrowserScreenActivity.this);
                showState();
            }
        });
        root.addView(on);

        state = text(root, "", 14, 0xfff0c75e);
        addrBox = new LinearLayout(this);
        addrBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(addrBox);
        text(root, BrowserScreen.NOTE, 13, 0xffffcc80);

        head(root, "Port");
        port = new EditText(this);
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        port.setSingleLine(true);
        port.setText(String.valueOf(BrowserScreen.port(this)));
        root.addView(port, new LinearLayout.LayoutParams((int) (140 * d), LinearLayout.LayoutParams.WRAP_CONTENT));
        Button apply = new Button(this);
        apply.setAllCaps(false);
        apply.setText("Use this port");
        apply.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save();
                showState();
            }
        });
        root.addView(apply);

        head(root, "View in the browser (its buttons can switch)");
        final RadioGroup views = new RadioGroup(this);
        for (int i = 0; i < BrowserScreen.VIEW_NAMES.length; i++) {
            RadioButton r = new RadioButton(this);
            r.setId(100 + i);
            r.setText(BrowserScreen.VIEW_NAMES[i] + (i == BrowserScreen.VIEW_FOLLOW
                    ? " (YCC's own screen, whatever it shows; the map when YCC is not showing)" : ""));
            views.addView(r);
        }
        views.check(100 + BrowserScreen.view(this));
        views.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup g, int id) {
                BrowserScreen.setView(BrowserScreenActivity.this, id - 100);
            }
        });
        root.addView(views);

        head(root, "Refresh");
        RadioGroup refresh = new RadioGroup(this);
        refresh.setOrientation(RadioGroup.HORIZONTAL);
        for (int s : BrowserScreen.REFRESH_SECS) {
            RadioButton r = new RadioButton(this);
            r.setId(200 + s);
            r.setText(s + " s" + (s == 2 ? " (default)" : ""));
            refresh.addView(r);
        }
        refresh.check(200 + BrowserScreen.refreshSec(this));
        refresh.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup g, int id) {
                BrowserScreen.setRefreshSec(BrowserScreenActivity.this, id - 200);
            }
        });
        root.addView(refresh);

        head(root, "PIN (blank = none)");
        pin = new EditText(this);
        pin.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        pin.setSingleLine(true);
        pin.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance()); // setSingleLine drops it
        pin.setHint("none");
        pin.setText(BrowserScreen.pin(this));
        root.addView(pin, new LinearLayout.LayoutParams((int) (180 * d), LinearLayout.LayoutParams.WRAP_CONTENT));
        Button setPin = new Button(this);
        setPin.setAllCaps(false);
        setPin.setText("Save PIN (signs browsers out)");
        setPin.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save();
                android.widget.Toast.makeText(BrowserScreenActivity.this, BrowserScreen.pin(BrowserScreenActivity.this).length() == 0
                        ? "No PIN: anyone with the address can see it" : "PIN saved", android.widget.Toast.LENGTH_SHORT).show();
            }
        });
        root.addView(setPin);

        CheckBox show = new CheckBox(this);
        show.setText("Show address (in YCC's notification while it is on)");
        show.setChecked(BrowserScreen.showAddress(this));
        show.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean checked) {
                BrowserScreen.setShowAddress(BrowserScreenActivity.this, checked);
            }
        });
        root.addView(show);

        Button open = new Button(this);
        open.setAllCaps(false);
        open.setText("Try it in this phone's browser");
        open.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse("http://127.0.0.1:" + BrowserScreen.port(BrowserScreenActivity.this) + "/")));
                } catch (RuntimeException e) {
                    android.widget.Toast.makeText(BrowserScreenActivity.this, "No browser on this phone", android.widget.Toast.LENGTH_SHORT).show();
                }
            }
        });
        root.addView(open);
    }

    @Override
    protected void onResume() {
        super.onResume();
        on.setChecked(BrowserScreen.enabled(this));
        shownUrls = "";
        h.post(tick);
    }

    @Override
    protected void onPause() {
        h.removeCallbacks(tick);
        save();
        super.onPause();
    }

    private void save() {
        int p;
        try {
            p = Integer.parseInt(port.getText().toString().trim());
        } catch (NumberFormatException e) {
            p = BrowserScreen.DEFAULT_PORT;
        }
        if (p < 1024 || p > 65535) {
            p = BrowserScreen.DEFAULT_PORT;
            port.setText(String.valueOf(p));
        }
        BrowserScreen.setPort(this, p);
        BrowserScreen.setPin(this, pin.getText().toString());
        BrowserScreen.sync(this);
    }

    private void showState() {
        boolean enabled = BrowserScreen.enabled(this);
        String err = BrowserScreen.error();
        List<String> urls = BrowserScreen.urls(this);
        if (!enabled) state.setText("Off");
        else if (BrowserScreen.running()) state.setText("On: type one of these in the car's browser"
                + (BrowserScreen.pin(this).length() > 0 ? " (PIN set)" : " (no PIN)"));
        else if (err != null) state.setText("Not running: " + err);
        else state.setText("Starting… (needs YCC's radio service running)");
        String key = enabled + "|" + urls;
        if (key.equals(shownUrls)) return;
        shownUrls = key;
        addrBox.removeAllViews();
        if (!enabled) return;
        if (urls.isEmpty()) {
            text(addrBox, "No network address yet: join the WiFi (or MANET) the car is on.", 15, 0xffffffff);
            return;
        }
        float d = getResources().getDisplayMetrics().density;
        for (int i = 0; i < urls.size() && i < 3; i++) {
            TextView t = text(addrBox, urls.get(i), 24, 0xffffffff);
            t.setTextIsSelectable(true);
            try {
                Bitmap qr = QrShowActivity.render(urls.get(i));
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(qr);
                iv.setBackgroundColor(0xffffffff);
                int s = (int) (180 * d);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(s, s);
                lp.gravity = Gravity.LEFT;
                lp.bottomMargin = (int) (10 * d);
                addrBox.addView(iv, lp);
            } catch (Exception ignored) {
            }
        }
    }

    private TextView text(LinearLayout into, String s, int sp, int colour) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(colour);
        t.setPadding(0, (int) (4 * getResources().getDisplayMetrics().density), 0, 0);
        into.addView(t);
        return t;
    }

    private void head(LinearLayout into, String s) {
        TextView t = text(into, "\n" + s, 15, 0xffa5d6a7);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    }
}
