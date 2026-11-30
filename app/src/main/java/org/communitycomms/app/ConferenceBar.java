package org.communitycomms.app;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The bar over a home screen while a conference call is in progress: "Conference call (started by X)" with Join and
 * Hide; once in the call, Mute / Unmute and Leave. Refresh it from the screen's own tick.
 */
final class ConferenceBar {
    private final Activity a;
    private final LinearLayout bar;
    private final TextView text;
    private final Button act, other, people;

    private ConferenceBar(Activity a, int topDp) {
        this.a = a;
        float d = a.getResources().getDisplayMetrics().density;
        bar = new LinearLayout(a);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding((int) (8 * d), (int) (4 * d), (int) (6 * d), (int) (4 * d));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xf01b5e20);
        bg.setCornerRadius(12 * d);
        bg.setStroke((int) Math.max(1, d), 0xffa5d6a7);
        bar.setBackgroundDrawable(bg);
        View logo = new View(a) {
            @Override
            protected void onDraw(Canvas c) {
                Conference.drawLogo(c, getWidth() / 2f, getHeight() / 2f, Math.min(getWidth(), getHeight()), 0xffffffff);
            }
        };
        bar.addView(logo, new LinearLayout.LayoutParams((int) (34 * d), (int) (34 * d)));
        text = new TextView(a);
        text.setTextColor(0xffffffff);
        text.setTextSize(15);
        text.setPadding((int) (8 * d), 0, (int) (4 * d), 0);
        bar.addView(text, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        act = button(a, "Join");
        people = button(a, "People");
        other = button(a, "Hide");
        bar.addView(act);
        bar.addView(people);
        bar.addView(other);
        people.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Conference.showPeople(ConferenceBar.this.a);
            }
        });
        act.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Conference.inCall) Conference.toggleMute();
                else Conference.join(ConferenceBar.this.a);
                refresh();
            }
        });
        other.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Conference.inCall) Conference.leave(ConferenceBar.this.a);
                else Conference.hiddenFor = Conference.callId;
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

    private static Button button(Context c, String t) {
        Button b = new Button(c);
        b.setText(t);
        b.setAllCaps(false);
        b.setTextSize(14);
        return b;
    }

    /** Adds the bar over the screen's content, topDp from its top (below the screen's own title bar). */
    static ConferenceBar attach(Activity a, int topDp) {
        return new ConferenceBar(a, topDp);
    }

    void refresh() {
        boolean show = Conference.usable(a) && Conference.active()
                && (Conference.inCall || Conference.callId == null || !Conference.callId.equals(Conference.hiddenFor));
        if (!show) {
            if (bar.getVisibility() != View.GONE) bar.setVisibility(View.GONE);
            return;
        }
        String by = Conference.starter == null ? "" : " (started by " + Conference.starter + ")";
        if (Conference.inCall) {
            text.setText(Conference.muted ? "In the conference call: muted" : "In the conference call: live");
            act.setText(Conference.muted ? "Unmute" : "Mute");
            other.setText("Leave");
            people.setVisibility(View.VISIBLE);
        } else {
            text.setText("Conference call" + by);
            act.setText("Join");
            other.setText("Hide");
            people.setVisibility(View.GONE);
        }
        if (bar.getVisibility() != View.VISIBLE) bar.setVisibility(View.VISIBLE);
    }
}
