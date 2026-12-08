package org.communitycomms.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The private call screen, over the lock screen too: ringing here (Answer / Decline), calling out (Cancel), in the call
 * (hold to talk, End), and after a call that did not connect (leave a voice message or send a text, both private).
 */
public final class PrivateCallActivity extends Activity {
    /** Opened by this phone's own call (so the "did not answer" choices are shown here afterwards). */
    static final String EXTRA_OUT = "out";

    private TextView title, sub;
    private Button big, toggle, second, third;
    /** Talk turned on with the toggle (stays on until tapped again, the call ends or End is pressed). */
    private boolean latched;
    private boolean out;
    private String lastPeer;
    private final Handler handler = new Handler();
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            render();
            if (PrivateCall.recording() && PrivateCall.recordedSeconds() >= 60) sendRecording(); // 60 s at most
            handler.postDelayed(this, 500);
        }
    };

    /** Rings `to` privately and opens the screen; shows why not instead when it cannot. */
    public static void call(Context c, String to) {
        String why = PrivateCall.start(c, to);
        if (why != null) {
            Toast.makeText(c, why, Toast.LENGTH_LONG).show();
            return;
        }
        c.startActivity(new Intent(c, PrivateCallActivity.class).putExtra(EXTRA_OUT, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);
        setTitle("Private call");
        out = getIntent().getBooleanExtra(EXTRA_OUT, false);
        float d = getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(0xff1a237e);
        int p = (int) (16 * d);
        root.setPadding(p, p, p, (int) (40 * d));
        title = new TextView(this);
        title.setTextSize(30);
        title.setTextColor(0xffffffff);
        title.setGravity(Gravity.CENTER);
        root.addView(title, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        sub = new TextView(this);
        sub.setTextSize(16);
        sub.setTextColor(0xffc5cae9);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, (int) (8 * d), 0, 0);
        root.addView(sub, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        // The big button, and in a call a toggle beside it on the right third (tap: talk stays on; tap again: off).
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        big = new Button(this);
        big.setTextSize(24);
        row.addView(big, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 2));
        toggle = new Button(this);
        toggle.setAllCaps(false);
        toggle.setTextSize(18);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1);
        tl.leftMargin = (int) (8 * d);
        row.addView(toggle, tl);
        root.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (int) (150 * d)));
        toggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                RadioService rs = RadioService.instance();
                RadioEngine e = rs == null ? null : rs.engine();
                if (PrivateCall.state != PrivateCall.ACTIVE || e == null) return;
                if (e.isTransmitting()) { // talking (toggled on, or from elsewhere): this stops it
                    latched = false;
                    e.setTransmit(false);
                } else {
                    e.setTransmit(true);
                    latched = e.isTransmitting(); // false: the microphone could not start
                }
                render();
            }
        });
        second = new Button(this);
        second.setTextSize(20);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (int) (72 * d));
        lp.topMargin = (int) (14 * d);
        root.addView(second, lp);
        third = new Button(this);
        third.setTextSize(18);
        third.setAllCaps(false);
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (int) (60 * d));
        lp3.topMargin = (int) (14 * d);
        root.addView(third, lp3);
        setContentView(root);
        big.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                return onBigTouch(ev);
            }
        });
        big.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (PrivateCall.state == PrivateCall.RINGING) PrivateCall.answer();
                render();
            }
        });
        second.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int s = PrivateCall.state;
                if (s == PrivateCall.RINGING || s == PrivateCall.CALLING || s == PrivateCall.ACTIVE) {
                    PrivateCall.hangUp();
                    if (s == PrivateCall.RINGING || s == PrivateCall.ACTIVE) finish();
                } else if (showChoices()) {
                    askText(PrivateCall.unreachedPeer);
                } else {
                    finish();
                }
                render();
            }
        });
        third.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (PrivateCall.recording()) PrivateCall.stopRecording(null, false);
                PrivateCall.unreachedPeer = null;
                finish();
            }
        });
    }

    /**
     * A flat colour with rounded corners, darker while pressed. (A colour filter over the theme's button looks dull
     * on Android 4.x Holo buttons, so the colour is drawn here, the same on every version.)
     */
    @SuppressWarnings("deprecation")
    private void paint(Button b, int color) {
        Object last = b.getTag();
        if (last instanceof Integer && (Integer) last == color) return; // unchanged: keep the pressed state working
        b.setTag(color);
        float r = 6 * getResources().getDisplayMetrics().density;
        android.graphics.drawable.GradientDrawable up = new android.graphics.drawable.GradientDrawable();
        up.setColor(color);
        up.setCornerRadius(r);
        android.graphics.drawable.GradientDrawable down = new android.graphics.drawable.GradientDrawable();
        down.setColor(((color >>> 1) & 0x7f7f7f) | 0xff000000);
        down.setCornerRadius(r);
        android.graphics.drawable.StateListDrawable s = new android.graphics.drawable.StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, down);
        s.addState(new int[0], up);
        b.setBackgroundDrawable(s);
        b.setTextColor(0xffffffff);
    }

    private boolean showChoices() {
        return PrivateCall.state == PrivateCall.IDLE && out && PrivateCall.unreachedPeer != null;
    }

    /** The big button: Answer (tap), hold to talk in the call, hold to record a voice message. */
    private boolean onBigTouch(MotionEvent ev) {
        int a = ev.getAction();
        if (PrivateCall.state == PrivateCall.ACTIVE) {
            RadioService rs = RadioService.instance();
            RadioEngine e = rs == null ? null : rs.engine();
            if (e == null) return true;
            if (a == MotionEvent.ACTION_DOWN) {
                latched = false; // holding takes over from the toggle; letting go stops
                e.setTransmit(true);
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) e.setTransmit(false);
            render();
            return true;
        }
        if (showChoices()) {
            if (a == MotionEvent.ACTION_DOWN) {
                String why = PrivateCall.startRecording();
                if (why != null) Toast.makeText(this, why, Toast.LENGTH_LONG).show();
            } else if ((a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) && PrivateCall.recording()) {
                sendRecording();
            }
            render();
            return true;
        }
        return false; // Answer: an ordinary tap
    }

    private void sendRecording() {
        String to = PrivateCall.unreachedPeer;
        int secs = PrivateCall.recordedSeconds();
        String why = PrivateCall.stopRecording(to, true);
        Toast.makeText(this, why != null ? why : "Voice message (" + secs + " s) sent privately to " + to
                + ". Chat shows Delivered when it arrives.", Toast.LENGTH_LONG).show();
        if (why == null) {
            PrivateCall.unreachedPeer = null;
            finish();
        }
    }

    private void askText(final String to) {
        if (to == null) return;
        final EditText e = new EditText(this);
        e.setMinLines(2);
        new AlertDialog.Builder(this).setTitle("Private text to " + to).setView(e)
                .setPositiveButton("Send", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int w) {
                        String t = e.getText().toString().trim();
                        if (t.length() == 0) return;
                        RadioService rs = RadioService.instance();
                        String why = rs == null || rs.messages() == null ? "Join a channel first" : rs.messages().sendPrivate(to, t);
                        Toast.makeText(PrivateCallActivity.this, why != null ? why
                                : "Sent privately to " + to + ". Chat shows Delivered when it arrives.", Toast.LENGTH_LONG).show();
                        if (why == null) {
                            PrivateCall.unreachedPeer = null;
                            finish();
                        }
                    }
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void render() {
        int s = PrivateCall.state;
        String who = PrivateCall.peer;
        if (who != null) lastPeer = who;
        big.setVisibility(View.VISIBLE);
        toggle.setVisibility(s == PrivateCall.ACTIVE ? View.VISIBLE : View.GONE);
        if (s != PrivateCall.ACTIVE) latched = false;
        second.setVisibility(View.VISIBLE);
        third.setVisibility(View.GONE);
        if (s == PrivateCall.RINGING) {
            title.setText("PRIVATE CALL\nfrom " + who);
            sub.setText("Only you two will hear this call.");
            big.setText("ANSWER");
            paint(big, 0xff2e7d32);
            second.setText("DECLINE");
        } else if (s == PrivateCall.CALLING) {
            title.setText("Calling " + who + "\n(private)");
            sub.setText("Ringing their phone. If they do not answer in 30 s you can leave a voice message or a text.");
            big.setVisibility(View.GONE);
            second.setText("CANCEL");
        } else if (s == PrivateCall.ACTIVE) {
            RadioService rs = RadioService.instance();
            RadioEngine e = rs == null ? null : rs.engine();
            boolean tx = e != null && e.isTransmitting();
            title.setText("PRIVATE · " + who + "\n" + PrivateCall.duration());
            sub.setText("Only " + who + " hears you. Channel voice is "
                    + (new Prefs(this).privateCallQuiet() ? "played quietly." : "muted and saved to Chat."));
            if (latched && !tx) latched = false; // stopped elsewhere (main screen, hardware PTT)
            big.setText(tx && !latched ? "TALKING to " + who : "HOLD TO TALK");
            big.setTextColor(0xffffffff);
            // The normal PTT green (red while talking), as on the main screen.
            paint(big, tx && !latched ? 0xffc62828 : 0xff2e7d32);
            toggle.setText(tx ? "TALK ON\ntap to stop" : "TALK\ntap: on");
            toggle.setTextColor(0xffffffff);
            paint(toggle, latched ? 0xffc62828 : 0xffef6c00);
            toggle.setEnabled(!(tx && !latched && big.isPressed())); // while holding, the toggle waits
            second.setText("END CALL");
        } else if (showChoices()) {
            String to = PrivateCall.unreachedPeer;
            title.setText(to + " " + PrivateCall.unreachedWhy);
            boolean rec = PrivateCall.recording();
            sub.setText(rec ? "Recording… " + PrivateCall.recordedSeconds() + " s (60 s at most). Let go to send."
                    : "Leave a private voice message or text. Only " + to + " can open it; it is sent again when they are back.");
            big.setText(rec ? "RECORDING… let go to send" : "HOLD TO RECORD\na voice message");
            paint(big, rec ? 0xffc62828 : 0xff6a1b9a);
            second.setText("SEND A TEXT MESSAGE");
            third.setVisibility(View.VISIBLE);
            third.setText("Close");
        } else {
            title.setText(lastPeer == null ? "Private call ended" : "Private call with " + lastPeer + " ended");
            sub.setText("");
            big.setVisibility(View.GONE);
            second.setText("Close");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        PrivateCall.ui = new Runnable() {
            @Override
            public void run() {
                render();
            }
        };
        handler.post(tick);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(tick);
        if (PrivateCall.recording()) PrivateCall.stopRecording(null, false); // left the screen: nothing is sent
        RadioService rs = RadioService.instance();
        RadioEngine e = rs == null ? null : rs.engine();
        if (PrivateCall.state == PrivateCall.ACTIVE && e != null && e.isTransmitting() && big.isPressed()) e.setTransmit(false);
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (PrivateCall.state == PrivateCall.RINGING) PrivateCall.decline();
        super.onBackPressed();
    }
}
