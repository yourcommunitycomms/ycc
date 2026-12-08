package org.communitycomms.app;

import android.app.Activity;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The bar over a home screen while a private call is calling, ringing or on: "PRIVATE · NAME 1:23" with Open (the call
 * screen) and End. Refresh it from the screen's own tick.
 */
final class PrivateCallBar {
    private final Activity a;
    private final LinearLayout bar;
    private final TextView text;

    private PrivateCallBar(Activity act, int topDp) {
        a = act;
        float d = a.getResources().getDisplayMetrics().density;
        bar = new LinearLayout(a);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding((int) (10 * d), (int) (4 * d), (int) (6 * d), (int) (4 * d));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xf01a237e);
        bg.setCornerRadius(12 * d);
        bg.setStroke((int) Math.max(1, d), 0xff9fa8da);
        bar.setBackgroundDrawable(bg);
        text = new TextView(a);
        text.setTextColor(0xffffffff);
        text.setTextSize(15);
        bar.addView(text, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Button open = button("Open"), end = button("End");
        bar.addView(open);
        bar.addView(end);
        open.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                a.startActivity(new Intent(a, PrivateCallActivity.class).putExtra(PrivateCallActivity.EXTRA_OUT, true));
            }
        });
        end.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PrivateCall.hangUp();
                refresh();
            }
        });
        FrameLayout content = (FrameLayout) a.findViewById(android.R.id.content);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        lp.setMargins((int) (8 * d), (int) (topDp * d), (int) (8 * d), 0);
        content.addView(bar, lp);
        bar.setVisibility(View.GONE);
    }

    private Button button(String t) {
        Button b = new Button(a);
        b.setText(t);
        b.setAllCaps(false);
        b.setTextSize(14);
        return b;
    }

    static PrivateCallBar attach(Activity a, int topDp) {
        return new PrivateCallBar(a, topDp);
    }

    void refresh() {
        int s = PrivateCall.state;
        if (s == PrivateCall.IDLE) {
            if (bar.getVisibility() != View.GONE) bar.setVisibility(View.GONE);
            return;
        }
        String who = PrivateCall.peer;
        text.setText(s == PrivateCall.ACTIVE ? "PRIVATE · " + who + "  " + PrivateCall.duration()
                : s == PrivateCall.CALLING ? "Calling " + who + " (private)…" : "Private call from " + who);
        if (bar.getVisibility() != View.VISIBLE) bar.setVisibility(View.VISIBLE);
    }

    /** The PTT's words while in a private call, or null when not in one. */
    static String pttWords(boolean talking) {
        if (PrivateCall.state != PrivateCall.ACTIVE) return null;
        // Two short lines: the PTT on a small phone holds no more (the bar above says the rest).
        return talking ? "TALKING\nto " + PrivateCall.peer : "PRIVATE\n" + PrivateCall.peer;
    }
}
