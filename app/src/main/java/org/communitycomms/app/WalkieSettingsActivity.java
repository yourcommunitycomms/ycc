package org.communitycomms.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Walkie mode's settings, all on one page: callsign, the one channel, YCC or TAK, the cache / update server, PTT
 * buttons, units, screen orientation, black screen, and at the very bottom the way into the Advanced modes
 * (behind a PIN when a setup QR code set one).
 */
public final class WalkieSettingsActivity extends Activity {
    private static final int REQ_SCAN = 41;
    private Prefs prefs;
    private LinearLayout box;
    private float d;
    private EditText callsign;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle("Walkie settings");
        prefs = new Prefs(this);
        d = getResources().getDisplayMetrics().density;
        ScrollView sv = new ScrollView(this);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = (int) (16 * d);
        box.setPadding(p, (int) (6 * d), p, p * 2);
        sv.addView(box);
        setContentView(sv);
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!prefs.walkie()) finish();
    }

    @Override
    protected void onPause() {
        saveCallsign();
        super.onPause();
    }

    private void saveCallsign() {
        if (callsign == null || prefs.nameLocked()) return;
        String n = callsign.getText().toString().trim().toUpperCase(java.util.Locale.US);
        if (n.length() == 0 || n.equals(prefs.callsign())) return;
        prefs.setCallsign(n);
        WalkieActivity.rejoin = true; // heard by the new name straight away
    }

    private void render() {
        box.removeAllViews();

        // 0. Exit: off air and close (telling the channel first when others are on it)
        Button exit = button("Exit app (go off air and close)…", new Runnable() {
            @Override
            public void run() {
                MainActivity.confirmExit(WalkieSettingsActivity.this);
            }
        });
        exit.setTextColor(0xffff8a80);
        box.addView(exit);

        // 1. Callsign
        heading("Callsign");
        callsign = new EditText(this);
        callsign.setSingleLine(true);
        callsign.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        callsign.setText(prefs.callsign());
        if (prefs.nameLocked()) {
            callsign.setEnabled(false);
            note("Set by your group's setup QR code (locked).");
        }
        box.addView(callsign);

        // 2. Channel
        heading("Channel");
        final boolean hasKey = prefs.channel(Prefs.SLOT_A).length() > 0;
        text(hasKey ? "Channel key: set (hidden). Everyone with the same key hears each other, encrypted."
                : "No channel key yet. Type the one your group uses, or scan its QR code.");
        row(button(hasKey ? "Change key…" : "Type key…", new Runnable() {
            @Override
            public void run() {
                typeKey();
            }
        }), button("Scan QR", new Runnable() {
            @Override
            public void run() {
                startActivityForResult(new Intent(WalkieSettingsActivity.this, QrScanActivity.class)
                        .putExtra(QrScanActivity.EXTRA_ANY_TEXT, true), REQ_SCAN);
            }
        }), button("Show my QR", new Runnable() {
            @Override
            public void run() {
                MainActivity.showChannelQr(WalkieSettingsActivity.this, Prefs.SLOT_A);
            }
        }));
        final EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint("Name shown at the top, e.g. Convoy");
        name.setText(prefs.channelNote(Prefs.SLOT_A));
        name.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean has) {
                if (!has) prefs.setChannelNote(Prefs.SLOT_A, name.getText().toString().trim());
            }
        });
        name.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int c, int e) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int c, int e) {
            }

            @Override
            public void afterTextChanged(android.text.Editable e) {
                prefs.setChannelNote(Prefs.SLOT_A, e.toString().trim());
            }
        });
        box.addView(name);

        // 3. YCC or TAK
        heading("Mode");
        RadioGroup kind = new RadioGroup(this);
        final RadioButton ycc = radio(kind, 1, "YCC: encrypted, with the YCC app");
        final RadioButton tak = radio(kind, 2, "TAK: the OpenMANET / TAK Vx talk group (NOT encrypted), TAK contacts and chat");
        kind.check(prefs.walkieTak() ? 2 : 1);
        box.addView(kind);
        if (!prefs.walkieTak()) {
            RadioGroup voice = new RadioGroup(this);
            voice.setOrientation(LinearLayout.HORIZONTAL);
            voice.setPadding((int) (28 * d), 0, 0, 0);
            radio(voice, 11, "Burst voice");
            radio(voice, 12, "Live voice");
            voice.check(prefs.burstVoice() ? 11 : 12);
            voice.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(RadioGroup g, int id) {
                    prefs.setBurstVoice(id == 11);
                }
            });
            box.addView(voice);
            note("Burst: each press is recorded and sent as one clip when you let go (more reliable, saves battery). "
                    + "Live: heard as you speak.");
        } else {
            text("Talk group: " + CompatVoice.channelLabel(prefs.openManetGroup()));
            row(button("Change talk group…", new Runnable() {
                @Override
                public void run() {
                    pickTalkGroup();
                }
            }), button("More TAK settings…", new Runnable() {
                @Override
                public void run() {
                    startActivity(new Intent(WalkieSettingsActivity.this, OpenManetSettingsActivity.class));
                }
            }));
            note("TAK mode: live voice with OpenMANET Comms and TAK Vx, your callsign in TAK's contacts, TAK chat in Chat "
                    + "and TAK map points on the map. Your channel key above is still used for YCC phones' positions.");
        }
        kind.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup g, int id) {
                if (id == 2 && !prefs.walkieTak()) {
                    new AlertDialog.Builder(WalkieSettingsActivity.this).setTitle("TAK mode: not encrypted")
                            .setMessage("Voice, your callsign and chat go out in plain form on the mesh, the way TAK and OpenMANET "
                                    + "do: anyone on the network can hear and read them.")
                            .setPositiveButton("Use TAK mode", new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface di, int w) {
                                    WalkieActivity.applyKind(WalkieSettingsActivity.this, true, null);
                                    render();
                                }
                            })
                            .setNegativeButton(android.R.string.cancel, new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface di, int w) {
                                    render();
                                }
                            }).setCancelable(false).show();
                } else if (id == 1 && prefs.walkieTak()) {
                    WalkieActivity.applyKind(WalkieSettingsActivity.this, false, null);
                    render();
                }
            }
        });

        // 3b. Relay server: everything is also sent through it (and heard from it), for spotty or separate networks
        heading("Relay server");
        org.communitycomms.app.net.Tunnel.Client vps = org.communitycomms.app.net.Tunnel.vps;
        boolean relaySet = prefs.vpsServer().length() > 0 && prefs.vpsKey().length() > 0;
        text(!relaySet ? "None. With a relay server (an internet relay / Cloud Server) everything you send also goes through it, "
                + "so people on another network or a patchy link still get your voice, messages and map points."
                : "Relay: " + prefs.vpsServer() + " (key set, hidden)\n" + (vps == null ? "Not connected yet (connects while on the channel)"
                : vps.connected() ? "Connected: everything is sent here and through the relay" : "Not reachable now: the network here still works"));
        row(button(relaySet ? "Change relay…" : "Set relay…", new Runnable() {
            @Override
            public void run() {
                editRelay();
            }
        }), relaySet ? button("Remove relay", new Runnable() {
            @Override
            public void run() {
                prefs.setVps(prefs.relayMode(), "", "");
                relayChanged();
            }
        }) : null);
        note("A setup QR code from the Relay admin screen or your group's server sets it too (Scan QR above). Messages and "
                + "recordings missed while out of reach are fetched when you are back (catch-up); every call is kept as a recording.");

        // 4. Cache / update server
        heading("Cache and update server");
        org.communitycomms.app.geo.LanTiles lan = new org.communitycomms.app.geo.LanTiles(this);
        text("Updates from: " + UpdateFromUrl.url(this) + "\nMaps cache: " + (lan.configured() ? lan.base() : "none (map tiles come from the internet)"));
        row(button("Server address…", new Runnable() {
            @Override
            public void run() {
                UpdateFromUrl.edit(WalkieSettingsActivity.this, false);
            }
        }), button("Maps cache…", new Runnable() {
            @Override
            public void run() {
                LanStorageDialog.show(WalkieSettingsActivity.this, new Runnable() {
                    @Override
                    public void run() {
                        render();
                    }
                });
            }
        }));
        final int avail = UpdateCheck.available(this);
        row(button("Check for updates", new Runnable() {
            @Override
            public void run() {
                UpdateCheck.checkNow(WalkieSettingsActivity.this, new Runnable() {
                    @Override
                    public void run() {
                        render();
                    }
                }, true);
            }
        }), avail > 0 ? button("Install 0.1." + avail, new Runnable() {
            @Override
            public void run() {
                UpdateFromUrl.downloadFrom(WalkieSettingsActivity.this, UpdateCheck.source(WalkieSettingsActivity.this));
            }
        }) : null);

        // 5. PTT button
        heading("PTT button");
        RadioGroup pttMode = new RadioGroup(this);
        pttMode.setOrientation(LinearLayout.HORIZONTAL);
        radio(pttMode, 41, "Hold to talk");
        radio(pttMode, 42, "Tap to start / tap to end");
        pttMode.check(prefs.latch() ? 42 : 41);
        pttMode.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup g, int id) {
                prefs.setLatch(id == 42);
                render();
            }
        });
        box.addView(pttMode);
        if (prefs.latch()) {
            final int[] secs = {30, 60, 120, 300};
            String[] names = {"30 s", "1 min", "2 min", "5 min"};
            int cur = 1;
            for (int i = 0; i < secs.length; i++) if (secs[i] == prefs.walkieTxLimitSec()) cur = i;
            RadioGroup lim = new RadioGroup(this);
            lim.setOrientation(LinearLayout.HORIZONTAL);
            lim.setPadding((int) (28 * d), 0, 0, 0);
            for (int i = 0; i < secs.length; i++) radio(lim, 50 + i, names[i]);
            lim.check(50 + cur);
            lim.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(RadioGroup g, int id) {
                    prefs.setWalkieTxLimitSec(secs[id - 50]);
                }
            });
            box.addView(lim);
            note("Tap once to talk, tap again to stop (the on-screen, hardware, Bluetooth and floating PTT). The button shows "
                    + "ON AIR and the title bar turns red while you talk; it stops by itself after the time above.");
        }
        check("Big round PTT on the screen", prefs.walkieOnScreenPtt(), new Toggle() {
            @Override
            public void set(boolean on) {
                prefs.setWalkieOnScreenPtt(on);
            }
        });
        check("Conference call (the lower third of the big button starts a live call everyone can join)", prefs.conferenceOn(),
                new Toggle() {
                    @Override
                    public void set(boolean on) {
                        prefs.setConferenceOn(on);
                        if (!on && Conference.inCall) Conference.leave(WalkieSettingsActivity.this);
                    }
                });
        note(prefs.walkieTak() ? "Conference calls are not available in TAK mode (the TAK talk group is one talker at a time)."
                : "Live and not recorded; Chat only notes when a call starts, who joins and when it ends. In a call the top of "
                + "the button mutes and unmutes and the lower third leaves.");
        int key = prefs.pttKey();
        row(button("Hardware button: " + (key == android.view.KeyEvent.KEYCODE_UNKNOWN ? "none" : android.view.KeyEvent.keyCodeToString(key)
                .replace("KEYCODE_", "")) + "…", new Runnable() {
            @Override
            public void run() {
                learnKey();
            }
        }), button("Bluetooth / USB PTT…", new Runnable() {
            @Override
            public void run() {
                SettingsActivity.open(WalkieSettingsActivity.this, "audio");
            }
        }));
        note("Hardware button: press it to set it (a volume key, headset or keyboard-type USB / Bluetooth button). "
                + "Bluetooth Low Energy buttons are paired on the Bluetooth / USB page.");

        // 5b. Audio: ringer, microphone and sound output, overriding the phone's own choice
        heading("Audio");
        android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        if (am != null) {
            text("Sound: " + org.communitycomms.app.audio.AudioRoute.describeOut(this, am) + "\nMicrophone: "
                    + org.communitycomms.app.audio.AudioRoute.describeMic(this, am) + "\nRinger: "
                    + org.communitycomms.app.audio.AudioRoute.describeRing(am));
        }
        row(button("Audio settings (ringer, microphone, sound)…", new Runnable() {
            @Override
            public void run() {
                startActivity(new Intent(WalkieSettingsActivity.this, AudioActivity.class));
            }
        }));

        // 6. Floating PTT
        heading("Floating PTT");
        check("Floating PTT button over other apps", FloatingPtt.mode(this) != FloatingPtt.OFF, new Toggle() {
            @Override
            public void set(boolean on) {
                FloatingPtt.setMode(WalkieSettingsActivity.this, on ? FloatingPtt.OUTSIDE : FloatingPtt.OFF);
                if (on && !FloatingPtt.canDraw(WalkieSettingsActivity.this)) {
                    Toast.makeText(WalkieSettingsActivity.this, "Allow \"Display over other apps\" for YCC, then come back", Toast.LENGTH_LONG).show();
                    FloatingPtt.askDraw(WalkieSettingsActivity.this);
                }
            }
        });

        // 7. Units
        heading("Units");
        RadioGroup units = new RadioGroup(this);
        units.setOrientation(LinearLayout.HORIZONTAL);
        radio(units, 21, "Metric (km/h, m, km)");
        radio(units, 22, "Imperial (mph, ft, mi)");
        units.check(org.communitycomms.app.geo.Geo.imperial ? 22 : 21);
        units.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup g, int id) {
                org.communitycomms.app.geo.Geo.setImperial(WalkieSettingsActivity.this, id == 22);
            }
        });
        box.addView(units);

        // 8. Screen orientation
        heading("Screen orientation");
        RadioGroup orient = new RadioGroup(this);
        orient.setOrientation(LinearLayout.HORIZONTAL);
        radio(orient, 31, "Portrait");
        radio(orient, 32, "Landscape");
        radio(orient, 30, "Auto");
        int o = prefs.orientation();
        orient.check(o == 1 ? 31 : o == 2 ? 32 : 30);
        orient.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup g, int id) {
                prefs.setOrientation(id == 31 ? 1 : id == 32 ? 2 : 0);
                Orientation.apply(WalkieSettingsActivity.this);
            }
        });
        box.addView(orient);

        // 9. Black screen
        heading("Black screen");
        int bs = prefs.blackAfterSec();
        text("Goes black " + (bs <= 0 ? "only with the button" : "after " + (bs < 60 ? bs + " s" : bs / 60 + " min") + " without a touch")
                + "; double-tap to wake." + (prefs.blackScreenButton() ? " Button in the title bar." : ""));
        row(button("Black screen settings…", new Runnable() {
            @Override
            public void run() {
                MainActivity.blackScreenDialog(WalkieSettingsActivity.this);
            }
        }));
        check("Wake the screen for incoming voice", prefs.blackWake(), new Toggle() {
            @Override
            public void set(boolean on) {
                prefs.setBlackWake(on);
            }
        });

        // 10. Advanced modes
        heading("More");
        Button adv = button("Advanced modes…", new Runnable() {
            @Override
            public void run() {
                advancedModes();
            }
        });
        box.addView(adv);
        note(prefs.walkiePin().length() > 0 ? "Behind a PIN set by your group."
                : "Simple and Advanced: more channels, every setting and tool. Come back to Walkie from Settings > Me.");
    }

    @Override
    public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        render(); // back from a dialog's page (Bluetooth, TAK settings): show what changed
    }

    // ---- actions ----

    private void typeKey() {
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setHint("e.g. three or four random words");
        final AlertDialog dlg = new AlertDialog.Builder(this).setTitle("Channel key")
                .setMessage("Everyone in your group uses the same key: it is the password for your channel. Long and hard to guess is best.")
                .setView(pad(e))
                .setPositiveButton("Save", null)
                .setNegativeButton(android.R.string.cancel, null).create();
        dlg.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface di) {
                dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String k = e.getText().toString().trim();
                        if (k.length() < 8) {
                            Toast.makeText(WalkieSettingsActivity.this, "At least 8 characters (longer is safer)", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        setKey(k);
                        dlg.dismiss();
                    }
                });
            }
        });
        dlg.show();
    }

    private void setKey(String k) {
        prefs.setChannel(Prefs.SLOT_A, k);
        WalkieActivity.rejoin = true;
        Toast.makeText(this, "Channel key saved", Toast.LENGTH_SHORT).show();
        render();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_SCAN || res != RESULT_OK || data == null) return;
        String t = data.getStringExtra(QrScanActivity.EXTRA_RESULT);
        if (t == null) return;
        if (t.startsWith(MainActivity.CHANNEL_QR_PREFIX)) {
            String[] f = t.substring(MainActivity.CHANNEL_QR_PREFIX.length()).split("\\|", 2);
            if (f.length == 2 && f[1].length() > 0) {
                setKey(f[1]);
                return;
            }
        }
        if (SetupQr.is(t)) {
            SetupQr.offer(this, t, null, new Runnable() {
                @Override
                public void run() {
                    WalkieActivity.rejoin = true;
                    if (!prefs.walkie()) {
                        startActivity(new Intent(WalkieSettingsActivity.this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
                        finish();
                    } else {
                        render();
                    }
                }
            });
            return;
        }
        Toast.makeText(this, "That is not a channel or setup QR code from this app", Toast.LENGTH_LONG).show();
    }

    /** Relay server address (host:port) and its key, the same settings as Settings > Internet relay. */
    private void editRelay() {
        final EditText addr = new EditText(this), key = new EditText(this);
        addr.setSingleLine(true);
        addr.setHint("relay.example.org:47100");
        addr.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        addr.setText(prefs.vpsServer());
        key.setSingleLine(true);
        key.setHint(prefs.vpsKey().length() > 0 ? "Key (leave empty to keep the one set)" : "Key (the DRYAD row text it gave you)");
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.addView(addr);
        b.addView(key);
        final AlertDialog dlg = new AlertDialog.Builder(this).setTitle("Relay server")
                .setMessage("Its address and port, and the key for this phone or group (from the Relay admin screen).")
                .setView(pad(b))
                .setPositiveButton("Save", null)
                .setNegativeButton(android.R.string.cancel, null).create();
        dlg.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface di) {
                dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String a = addr.getText().toString().trim(), k = key.getText().toString().trim();
                        if (k.length() == 0) k = prefs.vpsKey();
                        if (!a.matches("[^\\s:]+:\\d{1,5}") || k.length() == 0) {
                            Toast.makeText(WalkieSettingsActivity.this, "Give the address as host:port, and the key", Toast.LENGTH_LONG).show();
                            return;
                        }
                        // "both": the direct tunnel too, if one is set; Walkie always sends through the relay as well.
                        prefs.setVps("both", a, k);
                        dlg.dismiss();
                        relayChanged();
                    }
                });
            }
        });
        dlg.show();
    }

    private void relayChanged() {
        RadioService rs = RadioService.instance();
        if (rs != null) rs.applyVpsNow();
        Toast.makeText(this, prefs.vpsSetUp() ? "Relay saved: connecting" : "Relay removed", Toast.LENGTH_SHORT).show();
        render();
    }

    private void pickTalkGroup() {
        final String[] items = new String[CompatVoice.CHANNELS + 1];
        items[0] = "TAK Vx default  (" + CompatVoice.ATAK_VX_DEFAULT + ")";
        for (int n = 1; n <= CompatVoice.CHANNELS; n++) {
            items[n] = "OpenMANET channel " + n + (n <= 5 ? "  · on OpenMANET nodes" : "");
        }
        new AlertDialog.Builder(this).setTitle("Talk group").setItems(items, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dlg, int which) {
                String g = which == 0 ? CompatVoice.ATAK_VX_DEFAULT : CompatVoice.ADDRESS + ":" + CompatVoice.portFor(which);
                prefs.setChannel(Prefs.SLOT_OPENMANET, g);
                WalkieActivity.rejoin = true;
                render();
            }
        }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void learnKey() {
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Hardware PTT button")
                .setMessage("Press the button you want to talk with now.")
                .setNeutralButton("None", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int w) {
                        prefs.setPttKey(android.view.KeyEvent.KEYCODE_UNKNOWN);
                        if (RadioService.instance() != null) RadioService.instance().restartBt();
                        render();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dlg.setOnKeyListener(new DialogInterface.OnKeyListener() {
            @Override
            public boolean onKey(DialogInterface di, int code, android.view.KeyEvent ev) {
                if (code == android.view.KeyEvent.KEYCODE_BACK || ev.getAction() != android.view.KeyEvent.ACTION_DOWN) return false;
                prefs.setPttKey(code);
                if (RadioService.instance() != null) RadioService.instance().restartBt();
                Toast.makeText(WalkieSettingsActivity.this, "PTT button set: " + android.view.KeyEvent.keyCodeToString(code), Toast.LENGTH_SHORT).show();
                di.dismiss();
                render();
                return true;
            }
        });
        dlg.show();
    }

    /** The way out of Walkie mode: asks for the PIN first when one is set. */
    private void advancedModes() {
        final String pin = prefs.walkiePin();
        if (pin.length() == 0) {
            chooseMode();
            return;
        }
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        e.setHint("PIN");
        new AlertDialog.Builder(this).setTitle("PIN for the Advanced modes")
                .setView(pad(e))
                .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int w) {
                        if (e.getText().toString().trim().equals(pin)) chooseMode();
                        else Toast.makeText(WalkieSettingsActivity.this, "Wrong PIN", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void chooseMode() {
        String[] names = {"Simple: one private key, Public, quick buttons, the full map",
                "Advanced: channels A to H, DRYAD sheets, every tool and setting"};
        new AlertDialog.Builder(this).setTitle("Switch to")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int w) {
                        int mode = w == 0 ? prefs.lastSimpleMode() : Prefs.MODE_ADVANCED;
                        MainActivity.applyMode(WalkieSettingsActivity.this, mode);
                        Toast.makeText(WalkieSettingsActivity.this, (w == 0 ? "Simple" : "Advanced")
                                + ". Back to Walkie: Settings > Me > Group type.", Toast.LENGTH_LONG).show();
                        startActivity(new Intent(WalkieSettingsActivity.this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
                        finish();
                    }
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    // ---- small helpers ----

    private interface Toggle {
        void set(boolean on);
    }

    private View pad(View v) {
        int p = (int) (20 * d);
        LinearLayout b = new LinearLayout(this);
        b.setPadding(p, p / 2, p, 0);
        b.addView(v, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return b;
    }

    private void heading(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(0xfff0c75e);
        t.setTextSize(16);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, (int) (18 * d), 0, (int) (4 * d));
        box.addView(t);
    }

    private TextView text(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(14);
        t.setPadding(0, (int) (2 * d), 0, (int) (4 * d));
        box.addView(t);
        return t;
    }

    private void note(String s) {
        TextView t = text(s);
        t.setTextSize(12);
        t.setTextColor(0xff99aabb);
    }

    private Button button(String s, final Runnable r) {
        Button bt = new Button(this);
        bt.setText(s);
        bt.setAllCaps(false);
        bt.setTextSize(14);
        bt.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                r.run();
            }
        });
        return bt;
    }

    private void row(Button... bs) {
        LinearLayout r = new LinearLayout(this);
        for (Button b : bs) {
            if (b == null) continue;
            r.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(r);
    }

    private RadioButton radio(RadioGroup g, int id, String text) {
        RadioButton r = new RadioButton(this);
        r.setId(id);
        r.setText(text);
        g.addView(r);
        return r;
    }

    private void check(String label, boolean on, final Toggle t) {
        CheckBox c = new CheckBox(this);
        c.setText(label);
        c.setChecked(on);
        c.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean v) {
                t.set(v);
            }
        });
        box.addView(c);
    }
}
