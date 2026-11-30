package org.communitycomms.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.communitycomms.app.geo.Poi;
import org.communitycomms.app.geo.PoiIcons;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Walkie mode's Add POI: a 3 x 3 grid of icons with their names (favourites first, then the most recently used),
 * a search box for every other icon, long-press to favourite or unfavourite. A tap asks for an optional one-line
 * note, then sends the same map point message as Advanced (so every phone sees it).
 */
final class WalkiePoi {
    private WalkiePoi() {
    }

    static final String FAV = "walkiePoiFav", RECENT = "walkiePoiRecent";
    /** Until favourites and recent ones fill the grid: everyday places. */
    private static final int[] STARTERS = {14, 15, 13, 20, 26, 25, 29, 30, 45};

    /** The nine shown: favourites, then recently used, then the starters. */
    static List<Integer> nine(Prefs p) {
        List<Integer> out = new ArrayList<Integer>();
        for (int i : p.poiIcons(FAV)) if (out.size() < 9 && ok(i) && !out.contains(i)) out.add(i);
        for (int i : p.poiIcons(RECENT)) if (out.size() < 9 && ok(i) && !out.contains(i)) out.add(i);
        for (int i : STARTERS) if (out.size() < 9 && !out.contains(i)) out.add(i);
        return out;
    }

    private static boolean ok(int i) {
        return i >= 0 && i < Poi.ICON_NAMES.length && i != Poi.ICON_PHOTO && i != Poi.ICON_DOT;
    }

    static void pick(final Activity a, final double lat, final double lon, final Runnable changed) {
        final Prefs p = new Prefs(a);
        final float d = a.getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) (12 * d), (int) (6 * d), (int) (12 * d), 0);
        final EditText search = new EditText(a);
        search.setHint("Search all icons, e.g. car, water, fire");
        search.setSingleLine(true);
        box.addView(search);
        final TextView hint = new TextView(a);
        hint.setTextSize(12);
        hint.setTextColor(0xff99aabb);
        hint.setPadding(0, (int) (2 * d), 0, (int) (6 * d));
        box.addView(hint);
        final LinearLayout grid = new LinearLayout(a);
        grid.setOrientation(LinearLayout.VERTICAL);
        ScrollView sv = new ScrollView(a);
        sv.addView(grid);
        box.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        final AlertDialog dlg = new AlertDialog.Builder(a)
                .setTitle("Add a map point")
                .setView(box)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        final Runnable[] fill = new Runnable[1];
        fill[0] = new Runnable() {
            @Override
            public void run() {
                grid.removeAllViews();
                String q = search.getText().toString().trim().toLowerCase(Locale.US);
                List<Integer> icons = new ArrayList<Integer>();
                if (q.length() == 0) {
                    icons = nine(p);
                    hint.setText("Favourites first, then recently used. Long-press to favourite.");
                } else {
                    for (int i = 0; i < Poi.ICON_NAMES.length; i++) {
                        if (!ok(i)) continue;
                        boolean hit = Poi.ICON_NAMES[i].toLowerCase(Locale.US).contains(q);
                        for (int c = 0; c < PoiIcons.CATEGORIES.length && !hit; c++) {
                            if (PoiIcons.CATEGORY_NAMES[c].toLowerCase(Locale.US).contains(q)) {
                                for (int ic : PoiIcons.CATEGORIES[c]) if (ic == i) hit = true;
                            }
                        }
                        if (hit) icons.add(i);
                    }
                    hint.setText(icons.isEmpty() ? "Nothing matches \"" + q + "\"" : icons.size() + " found. Long-press to favourite.");
                }
                final List<Integer> favs = p.poiIcons(FAV);
                LinearLayout row = null;
                for (int k = 0; k < icons.size(); k++) {
                    if (k % 3 == 0) {
                        row = new LinearLayout(a);
                        grid.addView(row);
                    }
                    final int icon = icons.get(k);
                    View cell = cell(a, icon, favs.contains(icon), d);
                    cell.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            dlg.dismiss();
                            note(a, lat, lon, icon, changed);
                        }
                    });
                    cell.setOnLongClickListener(new View.OnLongClickListener() {
                        @Override
                        public boolean onLongClick(View v) {
                            List<Integer> f = p.poiIcons(FAV);
                            boolean was = f.contains(icon);
                            if (was) f.remove(Integer.valueOf(icon));
                            else f.add(0, icon);
                            p.setPoiIcons(FAV, f);
                            Toast.makeText(a, Poi.ICON_NAMES[icon] + (was ? ": not a favourite" : ": favourite"), Toast.LENGTH_SHORT).show();
                            fill[0].run();
                            return true;
                        }
                    });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, (int) (96 * d), 1);
                    lp.setMargins((int) (3 * d), (int) (3 * d), (int) (3 * d), (int) (3 * d));
                    row.addView(cell, lp);
                }
                if (row != null) {
                    for (int k = icons.size() % 3; k != 0 && k < 3; k++) row.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1));
                }
            }
        };
        fill[0].run();
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int st, int c, int af) {
            }

            @Override
            public void onTextChanged(CharSequence s, int st, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable e) {
                fill[0].run();
            }
        });
        dlg.show();
    }

    private static View cell(Activity a, final int icon, final boolean fav, float d) {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER);
        c.setPadding((int) (2 * d), (int) (4 * d), (int) (2 * d), (int) (2 * d));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xff2a3039);
        bg.setCornerRadius(12 * d);
        bg.setStroke((int) Math.max(1, d), fav ? 0xfff0c75e : 0xff3a424d);
        c.setBackgroundDrawable(bg);
        c.setClickable(true);
        View pic = new View(a) {
            private final Paint star = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            protected void onDraw(Canvas cv) {
                PoiIcons.draw(cv, icon, getWidth() / 2f, getHeight() / 2f, Math.min(getWidth(), getHeight()) * 0.9f);
                if (fav) {
                    star.setColor(0xfff0c75e);
                    star.setTextSize(getHeight() * 0.4f);
                    cv.drawText("★", getWidth() - getHeight() * 0.42f, getHeight() * 0.38f, star);
                }
            }
        };
        c.addView(pic, new LinearLayout.LayoutParams((int) (64 * d), (int) (44 * d)));
        TextView t = new TextView(a);
        t.setText(Poi.ICON_NAMES[icon]);
        t.setTextSize(12);
        t.setTextColor(0xffffffff);
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(2);
        c.addView(t);
        c.setContentDescription(Poi.ICON_NAMES[icon]);
        return c;
    }

    static final String[] LIFE_NAMES = {"15 min", "1 hour", "4 hours", "12 hours", "24 hours", "Until removed"};
    static final long[] LIFE = {15 * 60000L, 3600000L, 4 * 3600000L, 12 * 3600000L, 24 * 3600000L, 0};

    /** The optional one-line note and how long it stays on the map (the last choice, 24 hours at first), then Send. */
    private static void note(final Activity a, final double lat, final double lon, final int icon, final Runnable changed) {
        final android.content.SharedPreferences sp = a.getSharedPreferences("settings", Activity.MODE_PRIVATE);
        final EditText e = new EditText(a);
        e.setSingleLine(true);
        e.setHint("Note (optional)");
        int pad = (int) (20 * a.getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(e, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView how = new TextView(a);
        how.setText("Keep it on the map for");
        how.setTextColor(0xfff0c75e);
        how.setPadding(0, pad / 2, 0, 0);
        box.addView(how);
        final android.widget.Spinner life = new android.widget.Spinner(a);
        android.widget.ArrayAdapter<String> ad = new android.widget.ArrayAdapter<String>(a, android.R.layout.simple_spinner_item, LIFE_NAMES);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        life.setAdapter(ad);
        life.setSelection(Math.max(0, Math.min(LIFE.length - 1, sp.getInt("walkiePoiLife", 4))));
        box.addView(life);
        new AlertDialog.Builder(a)
                .setTitle(Poi.ICON_NAMES[icon])
                .setView(box)
                .setPositiveButton("Send", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int w) {
                        int li = life.getSelectedItemPosition();
                        sp.edit().putInt("walkiePoiLife", li).commit();
                        send(a, lat, lon, icon, e.getText().toString().trim().replace('\n', ' '), LIFE[Math.max(0, li)]);
                        if (changed != null) changed.run();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    static void send(Activity a, double lat, double lon, int icon, String note, long lifeMs) {
        Prefs p = new Prefs(a);
        List<Integer> recent = p.poiIcons(RECENT);
        recent.remove(Integer.valueOf(icon));
        recent.add(0, icon);
        while (recent.size() > 12) recent.remove(recent.size() - 1);
        p.setPoiIcons(RECENT, recent);
        String name = Poi.ICON_NAMES[icon].replace("(", "").replace(")", "");
        String me = p.callsign().length() == 0 ? "?" : p.callsign();
        Poi poi = Poi.create(lat, lon, icon, note.length() > 0 ? name + ": " + note : name, lifeMs, me);
        RadioService s = RadioService.instance();
        boolean sent = s != null && s.sendPoi(poi);
        if (s == null) org.communitycomms.app.geo.PoiStore.get(a).apply(poi); // sendPoi keeps it on this phone itself
        Toast.makeText(a, sent ? "Sent: " + Poi.ICON_NAMES[icon] : "Saved on this phone. It goes out once you are on the channel.",
                Toast.LENGTH_SHORT).show();
    }
}
