package org.communitycomms.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Everything that is set up once rather than used in the field: callsign, channel names,
 * network, PTT behaviour, VOX, alerts, catch-up sync and security. Kept off the main screen.
 */
public final class SettingsActivity extends Activity {
    private Prefs prefs;
    private EditText callsign, channelA, channelB, openManet, port, peers, every, window, publicKey;
    private RadioGroup netMode;
    private CheckBox showNames, latch, vox, announce, catchUp, wipe;
    private TextView keyLabel;
    private boolean learningKey;
    private int taps;
    private long lastTapMs;
    private final Handler handler = new Handler();
    private final Runnable voxTick = new Runnable() {
        @Override
        public void run() {
            renderVox();
            showBtButton(); // live button status and last press, for testing the button
            handler.postDelayed(this, 300);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle(R.string.settings);
        setContentView(R.layout.activity_settings);
        prefs = new Prefs(this);
        showSection(getIntent().getStringExtra(EXTRA_SECTION));

        callsign = (EditText) findViewById(R.id.callsign);
        channelA = (EditText) findViewById(R.id.channel_a);
        channelB = (EditText) findViewById(R.id.channel_b);
        openManet = (EditText) findViewById(R.id.openmanet_group);
        port = (EditText) findViewById(R.id.port);
        peers = (EditText) findViewById(R.id.peers);
        every = (EditText) findViewById(R.id.catch_up_every);
        window = (EditText) findViewById(R.id.catch_up_window);
        netMode = (RadioGroup) findViewById(R.id.net_mode);
        showNames = (CheckBox) findViewById(R.id.show_channel);
        latch = (CheckBox) findViewById(R.id.latch);
        vox = (CheckBox) findViewById(R.id.vox);
        announce = (CheckBox) findViewById(R.id.announce_poi);
        catchUp = (CheckBox) findViewById(R.id.catch_up);
        wipe = (CheckBox) findViewById(R.id.wipe_on_bad_pin);
        keyLabel = (TextView) findViewById(R.id.key_label);

        callsign.setText(prefs.callsign());
        if (prefs.nameLocked()) { // set by a setup QR code: read only here (still triple-tappable)
            callsign.setFocusable(false);
            callsign.setKeyListener(null);
            callsign.setTextColor(0xff9e9e9e);
            ((TextView) findViewById(R.id.callsign_label)).setText(getString(R.string.callsign) + " (locked by a setup QR code)");
        }
        channelA.setText(prefs.channel(Prefs.SLOT_A));
        channelB.setText(prefs.channel(Prefs.SLOT_B));
        openManet.setText(prefs.channel(Prefs.SLOT_OPENMANET));
        setupOpenManetChannel();
        port.setText(String.valueOf(prefs.port()));
        peers.setText(prefs.extraPeers());
        netMode.check(prefs.netMode() == Prefs.NET_MULTICAST ? R.id.net_multicast : R.id.net_broadcast);
        latch.setChecked(prefs.latch());
        setupFloatPtt();
        announce.setChecked(prefs.announcePoi());
        catchUp.setChecked(prefs.catchUp());
        CheckBox tcf = (CheckBox) findViewById(R.id.team_cache_file);
        if (tcf != null) {
            tcf.setChecked(prefs.teamCacheFile());
            tcf.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                    prefs.setTeamCacheFile(on);
                }
            });
        }
        every.setText(String.valueOf(prefs.catchUpEveryMin()));
        window.setText(String.valueOf(prefs.catchUpWindowMin()));
        wipe.setChecked(prefs.wipeOnBadPin() && PinLock.isSet(this));
        // Intercoms are in public places: wrong PINs never wipe them, so the option is hidden.
        if (prefs.appMode() == Prefs.MODE_INTERCOM) wipe.setVisibility(View.GONE);
        publicKey = (EditText) findViewById(R.id.public_key);
        publicKey.setText(prefs.publicKey());
        final CheckBox showPub = (CheckBox) findViewById(R.id.show_public), showOm = (CheckBox) findViewById(R.id.show_openmanet);
        showPub.setChecked(prefs.showPublic());
        showOm.setChecked(prefs.showOpenManet());
        CompoundButton.OnCheckedChangeListener slots = new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                prefs.setShowSlots(showPub.isChecked(), showOm.isChecked());
            }
        };
        showPub.setOnCheckedChangeListener(slots);
        showOm.setOnCheckedChangeListener(slots);
        findViewById(R.id.share_config).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save();
                ConfigShare.offerSend(SettingsActivity.this);
            }
        });
        styleNames(false);
        renderKeyLabel();
        renderIface();

        showNames.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(final CompoundButton bt, boolean show) {
                if (!show) {
                    styleNames(false);
                    return;
                }
                PinLock.require(SettingsActivity.this, "Enter your PIN to show the channel names.", new PinLock.Done() {
                    @Override
                    public void onUnlocked() {
                        styleNames(true);
                    }
                }, new Runnable() {
                    @Override
                    public void run() {
                        bt.setChecked(false);
                    }
                });
            }
        });

        latch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                prefs.setLatch(on);
            }
        });
        if (latch.getParent() instanceof android.view.ViewGroup) { // Conference call, beside the PTT settings (off by default here)
            android.view.ViewGroup lpar = (android.view.ViewGroup) latch.getParent();
            CheckBox conf = new CheckBox(this);
            conf.setText("Conference call: the big PTT gives its lower third to Start conference call (live, everyone can "
                    + "join, not recorded). In a call the PTT mutes and unmutes and that part leaves.");
            conf.setChecked(prefs.conferenceOn());
            conf.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton bt, boolean on) {
                    prefs.setConferenceOn(on);
                    if (!on && Conference.inCall) Conference.leave(SettingsActivity.this);
                }
            });
            lpar.addView(conf, lpar.indexOfChild(latch) + 1);
            android.widget.Button audio = new android.widget.Button(this);
            audio.setText("Audio: ringer, microphone and sound output…");
            audio.setAllCaps(false);
            audio.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    startActivity(new android.content.Intent(SettingsActivity.this, AudioActivity.class));
                }
            });
            lpar.addView(audio, lpar.indexOfChild(conf) + 1);
        }
        announce.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                prefs.setAnnouncePoi(on);
            }
        });
        RadioGroup home = (RadioGroup) findViewById(R.id.home_style);
        int hs = prefs.homeStart();
        home.check(hs == Prefs.HOME_FULL_MAP ? R.id.home_fullmap : hs == Prefs.HOME_TV ? R.id.home_tv : prefs.homeMap() ? R.id.home_map : R.id.home_radio);
        home.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup g, int id) {
                if (id == R.id.home_radio || id == R.id.home_map) prefs.setHomeMap(id == R.id.home_map);
                prefs.setHomeStart(id == R.id.home_fullmap ? Prefs.HOME_FULL_MAP : id == R.id.home_tv ? Prefs.HOME_TV : Prefs.HOME_SCREEN);
            }
        });
        RadioGroup orient = (RadioGroup) findViewById(R.id.orientation);
        int o = prefs.orientation();
        orient.check(o == 1 ? R.id.orient_port : o == 2 ? R.id.orient_land : R.id.orient_auto);
        orient.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup g, int id) {
                prefs.setOrientation(id == R.id.orient_port ? 1 : id == R.id.orient_land ? 2 : 0);
                Orientation.apply(SettingsActivity.this);
            }
        });
        bindCheck(R.id.invert_screen, prefs.invertScreen(), new Toggle() {
            @Override
            public void set(boolean on) {
                prefs.setInvertScreen(on);
                Orientation.apply(SettingsActivity.this);
            }
        });
        final CheckBox dw = (CheckBox) findViewById(R.id.dual_watch), dwPlay = (CheckBox) findViewById(R.id.dual_watch_play),
                dwSave = (CheckBox) findViewById(R.id.dual_watch_save);
        dw.setChecked(prefs.dualWatch());
        dwPlay.setChecked(prefs.dualWatchPlay());
        dwSave.setChecked(prefs.dualWatchSave());
        CompoundButton.OnCheckedChangeListener dwChange = new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                prefs.setDualWatch(dw.isChecked(), dwPlay.isChecked(), dwSave.isChecked());
            }
        };
        dw.setOnCheckedChangeListener(dwChange);
        dwPlay.setOnCheckedChangeListener(dwChange);
        dwSave.setOnCheckedChangeListener(dwChange);
        findViewById(R.id.about).setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                startActivity(new android.content.Intent(SettingsActivity.this, AboutActivity.class));
            }
        });
        findViewById(R.id.permissions).setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                startActivity(new android.content.Intent(SettingsActivity.this, PermissionsActivity.class));
            }
        });
        bindCheck(R.id.rejoin_on_start, prefs.rejoinOnStart(), new Toggle() {
            @Override
            public void set(boolean on) {
                prefs.setRejoinOnStart(on);
            }
        });
        bindCheck(R.id.auto_stealth, prefs.autoStealth(), new Toggle() {
            @Override
            public void set(boolean on) {
                prefs.setAutoStealth(on);
            }
        });
        bindCheck(R.id.stealth_vibrate, prefs.stealthVibrate(), new Toggle() {
            @Override
            public void set(boolean on) {
                prefs.setStealthVibrate(on);
            }
        });
        bindCheck(R.id.call_reminder, prefs.callReminder(), new Toggle() {
            @Override
            public void set(boolean on) {
                prefs.setCallReminder(on);
            }
        });
        addSpecialisedMenus();
        addDataControl();
        bindCheck(R.id.nav_no_reroute, prefs.navNoReroute(), new Toggle() {
            @Override
            public void set(boolean on) {
                prefs.setNavNoReroute(on);
            }
        });
        bindCheck(R.id.off_route_alert, prefs.offRouteAlert(), new Toggle() {
            @Override
            public void set(boolean on) {
                prefs.setOffRouteAlert(on);
            }
        });
        bindCheck(R.id.off_route_channel, prefs.offRouteChannel(), new Toggle() {
            @Override
            public void set(boolean on) {
                prefs.setOffRouteChannel(on);
            }
        });
        bindCheck(R.id.call_wakes_volume, prefs.callWakesVolume(), new Toggle() {
            @Override
            public void set(boolean on) {
                prefs.setCallWakesVolume(on);
            }
        });
        bindCheck(R.id.gunshot_alert, prefs.gunshotAlert(), new Toggle() {
            @Override
            public void set(boolean on) {
                prefs.setGunshotAlert(on);
                RadioService rs = RadioService.instance();
                if (rs != null) rs.applyGunshot();
            }
        });
        findViewById(R.id.quick_profile).setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                MainActivity.chooseProfile(SettingsActivity.this);
            }
        });
        findViewById(R.id.quick_custom).setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                startActivity(new android.content.Intent(SettingsActivity.this, QuickProfileActivity.class));
            }
        });
        // Channel QR codes (moved here from the main menu). Save first so the QR matches what is typed.
        findViewById(R.id.qr_a).setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                save();
                MainActivity.showChannelQr(SettingsActivity.this, Prefs.SLOT_A);
            }
        });
        findViewById(R.id.qr_b).setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                save();
                MainActivity.showChannelQr(SettingsActivity.this, Prefs.SLOT_B);
            }
        });
        findViewById(R.id.qr_scan).setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                save();
                startActivity(new android.content.Intent(SettingsActivity.this, QrScanActivity.class));
            }
        });
        findViewById(R.id.update_from_url).setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                UpdateFromUrl.run(SettingsActivity.this);
            }
        });
        findViewById(R.id.edit_update_url).setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                UpdateFromUrl.edit(SettingsActivity.this, false);
            }
        });
        findViewById(R.id.rerun_wizard).setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                new android.app.AlertDialog.Builder(SettingsActivity.this)
                        .setTitle(R.string.rerun_wizard)
                        .setMessage("Goes through the first-start questions again: quick set from a QR code, callsign, device role, "
                                + "group type and profile, voice, power, location, maps, keys, permissions, black screen and Record all voice. Settings you do not change "
                                + "there stay as they are.")
                        .setPositiveButton("Run it", new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                save();
                                getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("setupDone", false)
                                        .putBoolean("rerunWizard", true).putBoolean("permissionsShown", false)
                                        .putBoolean("blackPromptShown", false).putBoolean("recordPromptShown", false).commit();
                                startActivity(new android.content.Intent(SettingsActivity.this, MainActivity.class)
                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK | android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); // a fresh home screen starts the wizard
                                finish();
                            }
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
            }
        });
        findViewById(R.id.qr_setup).setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                save();
                SetupQr.show(SettingsActivity.this);
            }
        });
        CheckBox callOn = (CheckBox) findViewById(R.id.call_enabled);
        callOn.setChecked(prefs.callEnabled());
        callOn.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                prefs.setCallEnabled(on);
            }
        });
        if (callOn.getParent() instanceof android.view.ViewGroup) { // private calls: what happens to channel voice meanwhile
            android.view.ViewGroup pg = (android.view.ViewGroup) callOn.getParent();
            CheckBox pq = new CheckBox(this);
            pq.setText("During a private call, play channel voice quietly (off: muted and saved to Chat)");
            pq.setChecked(prefs.privateCallQuiet());
            pq.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton bt, boolean on) {
                    prefs.setPrivateCallQuiet(on);
                    RadioEngine.privQuiet = on;
                }
            });
            pg.addView(pq, pg.indexOfChild(callOn) + 1);
        }
        CheckBox silent = (CheckBox) findViewById(R.id.radio_silent_setting);
        silent.setChecked(prefs.radioSilent());
        silent.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                prefs.setRadioSilent(on);
            }
        });
        // Mission and data > Automatically accept location sharing (off by default).
        CheckBox autoLoc = (CheckBox) findViewById(R.id.auto_accept_location);
        autoLoc.setChecked(RadioService.autoAcceptLocation(this));
        autoLoc.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean on) {
                getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("autoAcceptLocation", on).commit();
            }
        });
        // Units: metric (default) or imperial, used for every distance shown or read aloud.
        android.widget.RadioGroup units = (android.widget.RadioGroup) findViewById(R.id.units);
        units.check(org.communitycomms.app.geo.Geo.imperial ? R.id.units_imperial : R.id.units_metric);
        units.setOnCheckedChangeListener(new android.widget.RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.RadioGroup g, int id) {
                org.communitycomms.app.geo.Geo.setImperial(SettingsActivity.this, id == R.id.units_imperial);
                findViewById(R.id.obscure_range).post(new Runnable() {
                    @Override
                    public void run() {
                        SeekBar o = (SeekBar) findViewById(R.id.obscure_range);
                        o.setProgress(o.getProgress() == 0 ? 1 : o.getProgress() - 1); // relabel the slider
                        o.setProgress(org.communitycomms.app.geo.FakeGps.obscureM(SettingsActivity.this) / 100);
                    }
                });
            }
        });
        // Obscure location: 0 to 10 km in 0.1 km steps (slider 0..100).
        final SeekBar obscure = (SeekBar) findViewById(R.id.obscure_range);
        final TextView obscureLabel = (TextView) findViewById(R.id.obscure_label);
        obscure.setProgress(org.communitycomms.app.geo.FakeGps.obscureM(this) / 100);
        final Runnable showObscure = new Runnable() {
            @Override
            public void run() {
                int m = obscure.getProgress() * 100;
                obscureLabel.setText(m == 0 ? "Obscure location: off (exact position)"
                        : "Obscure location: up to " + org.communitycomms.app.geo.Geo.range(m));
            }
        };
        showObscure.run();
        obscure.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                showObscure.run();
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                org.communitycomms.app.geo.FakeGps.setObscureM(SettingsActivity.this, s.getProgress() * 100);
            }
        });
        final CheckBox fake = (CheckBox) findViewById(R.id.fake_gps);
        final EditText fakeAt = (EditText) findViewById(R.id.fake_gps_centre);
        fake.setChecked(org.communitycomms.app.geo.FakeGps.enabled(this));
        fakeAt.setText(org.communitycomms.app.geo.FakeGps.centre(this));
        final Runnable saveFake = new Runnable() {
            @Override
            public void run() {
                if (!org.communitycomms.app.geo.FakeGps.set(SettingsActivity.this, fake.isChecked(), fakeAt.getText().toString())) {
                    fakeAt.setError("Type lat, lon (e.g. -33.85680, 151.21530), or use + Fake being here on the full map");
                    fake.setChecked(false);
                } else {
                    fakeAt.setError(null);
                }
            }
        };
        fake.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                saveFake.run();
                if (!on) {
                    org.communitycomms.app.geo.ObscureAsk.afterFakeOff(SettingsActivity.this, new Runnable() {
                        @Override
                        public void run() {
                            SeekBar o = (SeekBar) findViewById(R.id.obscure_range);
                            o.setProgress(org.communitycomms.app.geo.FakeGps.obscureM(SettingsActivity.this) / 100);
                        }
                    });
                }
            }
        });
        fakeAt.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int c, int x) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int c, int x) {
            }

            @Override
            public void afterTextChanged(android.text.Editable e) {
                saveFake.run();
            }
        });
        CheckBox silentL = (CheckBox) findViewById(R.id.silent_listeners);
        silentL.setChecked(prefs.silentListeners());
        silentL.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                prefs.setSilentListeners(on);
            }
        });
        final Button lanBtn = (Button) findViewById(R.id.lan_storage);
        final Runnable showLan = new Runnable() {
            @Override
            public void run() {
                org.communitycomms.app.geo.LanTiles l = new org.communitycomms.app.geo.LanTiles(SettingsActivity.this);
                lanBtn.setText(l.configured() ? "LAN storage location (maps cache): " + l.base()
                        + (l.shareWithManet() ? " · shared with the MANET" : " · this phone only")
                        : "LAN storage location (maps cache): not set");
            }
        };
        showLan.run();
        lanBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LanStorageDialog.show(SettingsActivity.this, showLan);
            }
        });
        // Mission mode (Advanced): LAN sync archives everything under Missions/(name)/.
        final Button missionBtn = (Button) findViewById(R.id.mission);
        missionBtn.setVisibility(prefs.appMode() == Prefs.MODE_ADVANCED ? View.VISIBLE : View.GONE);
        final Runnable showMission = new Runnable() {
            @Override
            public void run() {
                String m = LanSync.mission(SettingsActivity.this);
                missionBtn.setText(m.length() == 0 ? "Mission: none (tap to choose or start one)" : "Mission: " + m
                        + " (LAN sync files go under it)");
            }
        };
        showMission.run();
        missionBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final java.util.List<String> list = LanSync.missions(SettingsActivity.this);
                final String[] items = new String[list.size() + 2];
                items[0] = "No mission";
                for (int i = 0; i < list.size(); i++) items[i + 1] = list.get(i);
                items[items.length - 1] = "+ New mission…";
                new android.app.AlertDialog.Builder(SettingsActivity.this)
                        .setTitle("Mission")
                        .setItems(items, new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                if (w == 0) {
                                    LanSync.setMission(SettingsActivity.this, "");
                                    showMission.run();
                                } else if (w < items.length - 1) {
                                    LanSync.setMission(SettingsActivity.this, list.get(w - 1));
                                    showMission.run();
                                } else {
                                    final EditText name = new EditText(SettingsActivity.this);
                                    name.setSingleLine(true);
                                    name.setHint("e.g. 2026-11 Bushfire Cardinia");
                                    new android.app.AlertDialog.Builder(SettingsActivity.this)
                                            .setTitle("New mission")
                                            .setView(name)
                                            .setPositiveButton("Start", new android.content.DialogInterface.OnClickListener() {
                                                @Override
                                                public void onClick(android.content.DialogInterface d2, int w2) {
                                                    LanSync.setMission(SettingsActivity.this, name.getText().toString());
                                                    showMission.run();
                                                }
                                            })
                                            .setNegativeButton(android.R.string.cancel, null)
                                            .show();
                                }
                            }
                        })
                        .show();
            }
        });
        final CheckBox atak = (CheckBox) findViewById(R.id.atak_on);
        final android.content.SharedPreferences sset = getSharedPreferences("settings", MODE_PRIVATE);
        final CheckBox pos = (CheckBox) findViewById(R.id.atak_pos);
        pos.setChecked(sset.getBoolean("atakPosition", false));
        pos.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                sset.edit().putBoolean("atakPosition", on).commit();
            }
        });
        final CheckBox nodes = (CheckBox) findViewById(R.id.atak_nodes);
        nodes.setChecked(sset.getBoolean("atakNodes", false));
        nodes.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                sset.edit().putBoolean("atakNodes", on).commit();
                if (on && !sset.getBoolean("atakOn", false)) android.widget.Toast.makeText(SettingsActivity.this,
                        "Also tick Enable TAK compatible: the nodes go out with this phone's TAK position", android.widget.Toast.LENGTH_LONG).show();
                if (on && !MeshControllerActivity.featureOn(SettingsActivity.this)) android.widget.Toast.makeText(SettingsActivity.this,
                        "The node list comes from the Mesh controller: scan there first", android.widget.Toast.LENGTH_LONG).show();
            }
        });
        final CheckBox vx = (CheckBox) findViewById(R.id.vx_data);
        vx.setChecked(sset.getBoolean("vxDataOn", true));
        vx.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                sset.edit().putBoolean("vxDataOn", on).commit();
                RadioService rs = RadioService.instance();
                CompatVoice cv = rs == null ? null : rs.compat();
                if (cv != null) { // on the OpenMANET* channel now: apply straight away
                    if (on) {
                        java.net.NetworkInterface ni = null;
                        try {
                            String n = prefs.netInterface();
                            ni = n.length() == 0 ? null : java.net.NetworkInterface.getByName(n);
                        } catch (Exception ignored) {
                        }
                        final java.net.NetworkInterface fni = ni;
                        final String g = cv.describe();
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                VxData.start(getApplicationContext(), g, fni);
                            }
                        }).start();
                    } else {
                        VxData.stop();
                    }
                }
                if (on) android.widget.Toast.makeText(SettingsActivity.this, "TAK Vx users show by callsign on the OpenMANET* channel; "
                        + "Vx phones see your callsign. Not encrypted.", android.widget.Toast.LENGTH_LONG).show();
            }
        });
        atak.setChecked(sset.getBoolean("atakOn", false));
        atak.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(final CompoundButton bt, boolean on) {
                if (!on) {
                    sset.edit().putBoolean("atakOn", false).commit();
                    return;
                }
                if (sset.getBoolean("atakOn", false)) return;
                new android.app.AlertDialog.Builder(SettingsActivity.this)
                        .setTitle("TAK compatible: not encrypted")
                        .setMessage("This phone will talk the way TAK does on a mesh, in plain text that anyone on the "
                                + "network can read:\n\n"
                                + "- your callsign goes out every 30 seconds (239.2.3.1:6969); your position only if you also "
                                + "tick Share my location with TAK (OpenMANET channel settings, off by default)\n"
                                + "- what you write on the Public channel goes to TAK's All Chat Rooms (224.10.10.1:17012)\n\n"
                                + "TAK users then show on your map and their chat in Chat. Your private channels, voice and "
                                + "DRYAD stay encrypted and never go to TAK.")
                        .setPositiveButton("Turn on", new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                sset.edit().putBoolean("atakOn", true).commit();
                                prefs.burstOffFor("TAK compatibility");
                            }
                        })
                        .setNegativeButton(android.R.string.cancel, new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                bt.setChecked(false);
                            }
                        })
                        .setCancelable(false)
                        .show();
            }
        });
        findViewById(R.id.lan_sync).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LanStorageDialog.showSync(SettingsActivity.this);
            }
        });
        findViewById(R.id.cfg_save).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save(); // what is on screen now goes into the backup too
                new android.app.AlertDialog.Builder(SettingsActivity.this).setTitle("Save my config")
                        .setMessage(ConfigShare.saveMine(SettingsActivity.this)
                                + "\n\nEverything except your PIN. Read my config puts it back.")
                        .setPositiveButton(android.R.string.ok, null).show();
            }
        });
        final Runnable reload = new Runnable() {
            @Override
            public void run() {
                wiped = true; // the screen's old values must not be saved over the loaded ones
                recreate();
            }
        };
        findViewById(R.id.cfg_read).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ConfigShare.readMine(SettingsActivity.this, reload);
            }
        });
        findViewById(R.id.cfg_defaults).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ConfigShare.loadDefaults(SettingsActivity.this, reload);
            }
        });
        findViewById(R.id.tv_mode).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new android.content.Intent(SettingsActivity.this, TvActivity.class));
            }
        });
        findViewById(R.id.dryad_explained).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new android.content.Intent(SettingsActivity.this, DryadExplainedActivity.class));
            }
        });
        RadioGroup dwMode = (RadioGroup) findViewById(R.id.dual_watch_mode);
        dwMode.check(prefs.dualWatchStereo() ? R.id.dual_watch_stereo : R.id.dual_watch_quiet);
        dwMode.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup g, int id) {
                prefs.setDualWatchStereo(id == R.id.dual_watch_stereo);
            }
        });
        CheckBox autoAck = (CheckBox) findViewById(R.id.auto_ack);
        autoAck.setChecked(prefs.autoAck());
        autoAck.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                prefs.setAutoAck(on);
            }
        });
        CheckBox locTx = (CheckBox) findViewById(R.id.loc_on_tx);
        locTx.setChecked(prefs.locationOnTransmit());
        locTx.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                prefs.setLocationOnTransmit(on);
                if (on && android.os.Build.VERSION.SDK_INT >= 23 && checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION,
                            android.Manifest.permission.ACCESS_COARSE_LOCATION}, 40);
                }
            }
        });
        wipe.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(final CompoundButton bt, boolean on) {
                if (!on) {
                    prefs.setWipeOnBadPin(false);
                    return;
                }
                if (!PinLock.isSet(SettingsActivity.this)) {
                    bt.setChecked(false);
                    Toast.makeText(SettingsActivity.this, "Set a PIN first", Toast.LENGTH_LONG).show();
                    return;
                }
                prefs.setWipeOnBadPin(true);
                Toast.makeText(SettingsActivity.this, "On: 2 wrong PIN entries in a row erase all app data",
                        Toast.LENGTH_LONG).show();
            }
        });

        findViewById(R.id.learn_key).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                learningKey = true;
                keyLabel.setText(R.string.press_key);
            }
        });
        CheckBox btHs = (CheckBox) findViewById(R.id.bt_headset);
        btHs.setChecked(prefs.btHeadset());
        btHs.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean on) {
                prefs.setBtHeadset(on);
                if (on) askBtPermission();
                RadioService rs = RadioService.instance();
                if (rs != null) rs.restartBt();
            }
        });
        findViewById(R.id.bt_button).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                chooseBtButton();
            }
        });
        findViewById(R.id.iface_pick).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickInterface();
            }
        });
        { // Bridge my LANs (off by default): under the network choice
            View row = (View) findViewById(R.id.iface_pick).getParent();
            android.view.ViewGroup parent = (android.view.ViewGroup) row.getParent();
            final android.content.SharedPreferences ss = getSharedPreferences("settings", MODE_PRIVATE);
            CheckBox br = new CheckBox(this);
            br.setText("Bridge my LANs: pass the channel between this phone's networks (e.g. USB Ethernet to the mesh and "
                    + "WiFi to another LAN). Off: each network only hears what is sent on it.");
            br.setChecked(ss.getBoolean("bridgeLans", false));
            br.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton b, boolean on) {
                    ss.edit().putBoolean("bridgeLans", on).commit();
                    org.communitycomms.app.net.UdpLink.bridgeLans = on;
                }
            });
            parent.addView(br, parent.indexOfChild(row) + 1);
        }
        findViewById(R.id.pin).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PinLock.manage(SettingsActivity.this);
            }
        });

        final Button myIcon = (Button) findViewById(R.id.my_icon);
        final Runnable showIcon = new Runnable() {
            @Override
            public void run() {
                int ic = prefs.myIcon();
                myIcon.setText("My map icon (how others see me): " + (ic < 0 ? "a dot" : org.communitycomms.app.geo.Poi.ICON_NAMES[ic]));
            }
        };
        showIcon.run();
        myIcon.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                new android.app.AlertDialog.Builder(SettingsActivity.this)
                        .setTitle("My map icon")
                        .setMessage("Others see your position as this icon, e.g. an ambulance or a fire truck.")
                        .setPositiveButton("Choose…", new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface di, int w) {
                                IconPicker.pick(SettingsActivity.this, "My map icon", new IconPicker.Picked() {
                                    @Override
                                    public void onPicked(int icon) {
                                        prefs.setMyIcon(icon);
                                        showIcon.run();
                                    }
                                });
                            }
                        })
                        .setNeutralButton("A plain dot", new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface di, int w) {
                                prefs.setMyIcon(-1);
                                showIcon.run();
                            }
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
            }
        });
        findViewById(R.id.listen_key).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save(); // the Public key as typed
                ListenKeyShare.show(SettingsActivity.this);
            }
        });
        final Button rot = (Button) findViewById(R.id.key_rotation);
        final String[] rotNames = {"Off", "Hourly", "Daily"};
        rot.setText("Automatic key rotation: " + rotNames[prefs.keyRotation()]);
        rot.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                new android.app.AlertDialog.Builder(SettingsActivity.this)
                        .setTitle("Automatic key rotation")
                        .setSingleChoiceItems(new String[]{"Off", "Hourly (key changes on the hour, UTC)",
                                "Daily (key changes at midnight UTC)"}, prefs.keyRotation(), new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface di, int which) {
                                prefs.setKeyRotation(which);
                                rot.setText("Automatic key rotation: " + rotNames[which]);
                                di.dismiss();
                                if (which != 0) {
                                    Toast.makeText(SettingsActivity.this, "Every phone needs the same setting (Share settings passes it on) "
                                            + "and roughly the right time. The Public channel never rotates.", Toast.LENGTH_LONG).show();
                                }
                            }
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
            }
        });
        final Button mode = (Button) findViewById(R.id.app_mode);
        addRoleRows(mode);
        mode.setText("Group type: " + Prefs.MODE_NAMES[prefs.appMode()] + " (tap to change)");
        mode.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                new android.app.AlertDialog.Builder(SettingsActivity.this)
                        .setTitle("How will you use it?")
                        .setSingleChoiceItems(Prefs.modeNamesInOrder(), Prefs.modeRow(prefs.appMode()), new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface di, int row) {
                                final int which = Prefs.MODE_ORDER[row]; // Walkie, the Simple types, Advanced, Intercom
                                MainActivity.applyMode(SettingsActivity.this, which);
                                if (which == Prefs.MODE_INTERCOM) prefs.setRole(Prefs.ROLE_INTERCOM);
                                else if (Prefs.ROLE_INTERCOM.equals(prefs.role())) prefs.setRole(Prefs.ROLE_PHONE);
                                if (roleBtn != null) roleBtn.setText("Device role: " + prefs.roleName() + " (tap to change)");
                                mode.setText("Group type: " + Prefs.MODE_NAMES[which] + " (tap to change)");
                                di.dismiss();
                                if (which == Prefs.MODE_WALKIE) {
                                    di.dismiss();
                                    Toast.makeText(SettingsActivity.this, "Walkie mode: one page, one channel (A). Back to the others from "
                                            + "Walkie's Settings > Advanced modes.", Toast.LENGTH_LONG).show();
                                    startActivity(new android.content.Intent(SettingsActivity.this, MainActivity.class)
                                            .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP));
                                    finish();
                                    return;
                                }
                                Toast.makeText(SettingsActivity.this, which >= Prefs.MODE_SCOUTS
                                        ? "Simple mode: channel A is your private key. DRYAD and Pigpen are hidden."
                                        : which == Prefs.MODE_INTERCOM ? "Intercom: the intercom screen opens from the home screen."
                                        : "Advanced: everything is shown.", Toast.LENGTH_LONG).show();
                            }
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
            }
        });
        CheckBox tone = (CheckBox) findViewById(R.id.start_tone);
        tone.setChecked(prefs.startTone());
        tone.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                prefs.setStartTone(on);
            }
        });
        CheckBox streams = (CheckBox) findViewById(R.id.streams_enabled);
        streams.setChecked(prefs.streamsEnabled());
        streams.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                prefs.setStreamsEnabled(on);
                if (!on) StreamsActivity.stopPlayer();
            }
        });
        // Security page: the same Clear everything as Data and backups (same PIN and confirm).
        findViewById(R.id.clear_all_sec).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                findViewById(R.id.clear_all).performClick();
            }
        });
        findViewById(R.id.clear_all).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PinLock.require(SettingsActivity.this, "Enter your PIN to erase all app data.", new PinLock.Done() {
                    @Override
                    public void onUnlocked() {
                        new android.app.AlertDialog.Builder(SettingsActivity.this)
                                .setTitle("Clear all data and exit?")
                                .setMessage("Everything this app keeps on this phone is erased: channel names and keys, DRYAD "
                                        + "sheets, settings, PIN, chat and reports, map points, recorded paths (tracks), files and offline maps. "
                                        + "The app then closes, and starts the setup wizard next time.\n\nThis cannot be undone.")
                                .setPositiveButton("Erase and exit", new android.content.DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(android.content.DialogInterface di, int w) {
                                        StreamsActivity.stopPlayer();
                                        AppWipe.wipeAndExit(SettingsActivity.this, true); // a stamped APK: also asks to uninstall
                                    }
                                })
                                .setNegativeButton(android.R.string.cancel, null)
                                .show();
                    }
                }, null);
            }
        });
        CheckBox drop = (CheckBox) findViewById(R.id.drop_alert);
        drop.setChecked(prefs.dropAlert());
        drop.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                prefs.setDropAlert(on);
            }
        });
        CheckBox crash = (CheckBox) findViewById(R.id.crash_detect);
        crash.setChecked(prefs.crashDetect());
        crash.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                prefs.setCrashDetect(on);
                RadioService s = RadioService.instance();
                if (s != null) s.applyCrashDetect();
            }
        });

        CheckBox offerMissed = (CheckBox) findViewById(R.id.offer_missed);
        offerMissed.setChecked(prefs.offerMissed());
        offerMissed.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                prefs.setOfferMissed(on);
            }
        });
        CheckBox recAll = (CheckBox) findViewById(R.id.record_all);
        recAll.setChecked(prefs.recordAllVoice());
        recAll.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                prefs.setRecordAllVoice(on);
                RadioService s = RadioService.instance();
                if (s != null) s.applyRecording();
            }
        });
        CheckBox black = (CheckBox) findViewById(R.id.black_screen_button);
        black.setChecked(prefs.blackScreenButton());
        black.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                prefs.setBlackScreenButton(on);
                prefs.setBlackAccepted(); // the note on how to get out of it is right below
            }
        });
        CheckBox blackLegacy = (CheckBox) findViewById(R.id.black_legacy);
        blackLegacy.setChecked(prefs.blackoutLegacy());
        blackLegacy.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                prefs.setBlackoutLegacy(on);
            }
        });
        setUpPower();
        ((EditText) findViewById(R.id.team_name)).setText(prefs.teamName());
        final EditText blackAfter = (EditText) findViewById(R.id.black_after);
        blackAfter.setText(String.valueOf(prefs.blackAfterSec()));
        renderBlackAfter();
        blackAfter.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                int v;
                try {
                    v = Integer.parseInt(s.toString().trim());
                } catch (NumberFormatException e) {
                    v = 0;
                }
                prefs.setBlackAfterSec(v);
                prefs.setBlackAccepted();
                renderBlackAfter();
            }
        });
        findViewById(R.id.clear_mission).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PinLock.require(SettingsActivity.this, "Enter your PIN to clear mission data.", new PinLock.Done() {
                    @Override
                    public void onUnlocked() {
                        clearMission();
                    }
                }, null);
            }
        });
        findViewById(R.id.tunnel_client).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                TunnelSetup.client(SettingsActivity.this, new Runnable() {
                    @Override
                    public void run() {
                        renderTunnel();
                    }
                });
            }
        });
        findViewById(R.id.tunnel_relay).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                TunnelSetup.relay(SettingsActivity.this, new Runnable() {
                    @Override
                    public void run() {
                        renderTunnel();
                    }
                });
            }
        });
        findViewById(R.id.tunnel_vps).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                TunnelSetup.vps(SettingsActivity.this, new Runnable() {
                    @Override
                    public void run() {
                        renderTunnel();
                    }
                });
            }
        });
        findViewById(R.id.tunnel_sites).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                TunnelSetup.sites(SettingsActivity.this);
            }
        });
        renderTunnel();

        // Secret: three quick taps on the callsign erase all app data (same as the lost-device wipe).
        View.OnTouchListener tripleTap = new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (e.getActionMasked() != MotionEvent.ACTION_DOWN) return false;
                long now = e.getEventTime();
                if (now - lastTapMs > 500) taps = 0;
                lastTapMs = now;
                if (++taps >= 3) {
                    taps = 0;
                    secretWipe();
                    return true;
                }
                return false;
            }
        };
        findViewById(R.id.callsign_label).setOnTouchListener(tripleTap);
        callsign.setOnTouchListener(tripleTap);

        final SeekBar voxBar = (SeekBar) findViewById(R.id.vox_threshold);
        vox.setChecked(prefs.vox());
        voxBar.setProgress(prefs.voxThresholdDb() + 90);
        findViewById(R.id.vox_panel).setVisibility(prefs.vox() ? View.VISIBLE : View.GONE);
        vox.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                prefs.setVox(on, voxBar.getProgress() - 90);
                findViewById(R.id.vox_panel).setVisibility(on ? View.VISIBLE : View.GONE);
                RadioEngine e = engine();
                if (e != null) {
                    e.setVoxThresholdDb(prefs.voxThresholdDb());
                    e.setVox(on);
                }
            }
        });
        voxBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                prefs.setVox(vox.isChecked(), p - 90);
                RadioEngine e = engine();
                if (e != null) e.setVoxThresholdDb(p - 90);
                renderVox();
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        PinLock.gateScreen(this, "Enter your PIN to open the settings.");
        wipe.setChecked(prefs.wipeOnBadPin() && PinLock.isSet(this));
        handler.post(voxTick);
        showProfile();
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) showProfile(); // after the profile chooser closes
    }

    private interface Toggle {
        void set(boolean on);
    }

    private void bindCheck(int id, boolean value, final Toggle t) {
        CheckBox c = (CheckBox) findViewById(id);
        c.setChecked(value);
        c.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean on) {
                t.set(on);
            }
        });
    }

    // ---- Bluetooth PTT button ----

    private static final int REQ_BT = 61;

    /** Android 12+: nearby-devices permission; older: location is needed to scan for BLE. */
    private boolean askBtPermission() {
        java.util.List<String> need = new java.util.ArrayList<String>();
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            for (String p : new String[]{android.Manifest.permission.BLUETOOTH_SCAN, android.Manifest.permission.BLUETOOTH_CONNECT}) {
                if (checkSelfPermission(p) != android.content.pm.PackageManager.PERMISSION_GRANTED) need.add(p);
            }
        } else if (android.os.Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            need.add(android.Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (need.isEmpty()) return true;
        requestPermissions(need.toArray(new String[0]), REQ_BT);
        return false;
    }

    private final java.util.List<android.bluetooth.BluetoothDevice> found = new java.util.ArrayList<android.bluetooth.BluetoothDevice>();
    private ArrayAdapter<String> foundNames;

    /** Scans for BLE buttons for 10 s; pick one (the FalconClaw's is called "BLU-PTT"). */
    @SuppressWarnings("deprecation")
    @android.annotation.SuppressLint("MissingPermission")
    private void chooseBtButton() {
        if (android.os.Build.VERSION.SDK_INT < 18) {
            Toast.makeText(this, "Bluetooth buttons need Android 4.3 or newer", Toast.LENGTH_LONG).show();
            return;
        }
        if (!askBtPermission()) return;
        final android.bluetooth.BluetoothAdapter a = android.bluetooth.BluetoothAdapter.getDefaultAdapter();
        if (a == null || !a.isEnabled()) {
            Toast.makeText(this, "Turn Bluetooth on first", Toast.LENGTH_LONG).show();
            return;
        }
        found.clear();
        foundNames = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1);
        final android.bluetooth.BluetoothAdapter.LeScanCallback cb = new android.bluetooth.BluetoothAdapter.LeScanCallback() {
            @Override
            public void onLeScan(final android.bluetooth.BluetoothDevice d, int rssi, byte[] rec) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        for (android.bluetooth.BluetoothDevice f : found) if (f.getAddress().equals(d.getAddress())) return;
                        found.add(d);
                        String n = BtPtt.name(d);
                        // Likely PTT buttons first.
                        boolean ptt = n.toUpperCase(java.util.Locale.US).contains("PTT");
                        foundNames.insert(n + "  (" + d.getAddress() + ")" + (ptt ? "  ← PTT button?" : ""), ptt ? 0 : foundNames.getCount());
                        if (ptt) {
                            found.remove(d);
                            found.add(0, d);
                        }
                    }
                });
            }
        };
        try {
            a.startLeScan(cb);
        } catch (RuntimeException e) {
            Toast.makeText(this, "Could not scan: " + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle("Bluetooth PTT button (scanning…)")
                .setAdapter(foundNames, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface di, int which) {
                        android.bluetooth.BluetoothDevice d = found.get(which);
                        prefs.setBtButton(d.getAddress(), BtPtt.name(d));
                        showBtButton();
                        RadioService rs = RadioService.instance();
                        if (rs != null) rs.restartBt();
                        Toast.makeText(SettingsActivity.this, "PTT button set. It connects whenever you are on air.",
                                Toast.LENGTH_LONG).show();
                    }
                })
                .setNeutralButton("No button", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface di, int w) {
                        prefs.setBtButton("", "");
                        showBtButton();
                        RadioService rs = RadioService.instance();
                        if (rs != null) rs.restartBt();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dlg.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(android.content.DialogInterface di) {
                try {
                    a.stopLeScan(cb);
                } catch (RuntimeException ignored) {
                }
            }
        });
        dlg.show();
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    a.stopLeScan(cb);
                } catch (RuntimeException ignored) {
                }
                if (dlg.isShowing()) dlg.setTitle(found.isEmpty() ? "No Bluetooth buttons found. Is it switched on?"
                        : "Bluetooth PTT button");
            }
        }, 10000);
    }

    private void showBtButton() {
        String n = prefs.btButtonName();
        String state = n.length() == 0 ? "" : "\n" + BtPtt.buttonState
                + (BtPtt.lastEvent.length() == 0 ? "" : "\nlast: " + BtPtt.lastEvent);
        ((TextView) findViewById(R.id.bt_button_label)).setText("Bluetooth PTT button: "
                + (n.length() == 0 ? "none" : n) + state);
    }

    private void showProfile() {
        ((android.widget.Button) findViewById(R.id.quick_profile)).setText("Quick map points: "
                + org.communitycomms.app.geo.QuickProfiles.NAMES[new org.communitycomms.app.geo.QuickProfiles(this).profile()]);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(voxTick);
        if (!wiped) save();
        super.onPause();
    }

    private static RadioEngine engine() {
        RadioService s = RadioService.instance();
        return s == null ? null : s.engine();
    }

    /** Which settings page this is (null = the main page, which links to the others). */
    public static final String EXTRA_SECTION = "section";
    private static final int[] SECTIONS = {R.id.sec_channels, R.id.sec_audio, R.id.sec_home, R.id.sec_power, R.id.sec_network,
            R.id.sec_security, R.id.sec_data, R.id.sec_alerts, R.id.sec_location, R.id.sec_features, R.id.sec_about};
    private static final int[] LINKS = {R.id.link_channels, R.id.link_audio, R.id.link_home, R.id.link_power, R.id.link_network,
            R.id.link_security, R.id.link_data, R.id.link_alerts, R.id.link_location, R.id.link_features, R.id.link_about};
    private static final String[] NAMES = {"channels", "audio", "home", "power", "network", "security", "data", "alerts", "location",
            "features", "about"};
    private static final int[] TITLES = {R.string.page_channels, R.string.page_audio, R.string.page_home, R.string.page_power,
            R.string.page_network, R.string.page_security, R.string.page_data, R.string.page_alerts, R.string.page_location,
            R.string.page_features, R.string.page_about};
    private int section = -1;

    /** One page of the settings: the main page (top and bottom items, links), or one section. */
    private void showSection(String name) {
        for (int i = 0; i < NAMES.length; i++) if (NAMES[i].equals(name)) section = i;
        findViewById(R.id.main_top).setVisibility(section < 0 ? View.VISIBLE : View.GONE);
        findViewById(R.id.main_bottom).setVisibility(section < 0 ? View.VISIBLE : View.GONE);
        for (int i = 0; i < SECTIONS.length; i++) {
            findViewById(SECTIONS[i]).setVisibility(section == i ? View.VISIBLE : View.GONE);
            final String n = NAMES[i];
            findViewById(LINKS[i]).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    save();
                    startActivity(new android.content.Intent(SettingsActivity.this, SettingsActivity.class).putExtra(EXTRA_SECTION, n));
                }
            });
        }
        if (section >= 0) setTitle(getString(TITLES[section]).replaceAll(" \\(.*", "").replace("…", ""));
        View tools = findViewById(R.id.link_tools);
        if (tools != null) tools.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save();
                startActivity(new android.content.Intent(SettingsActivity.this, ToolsActivity.class));
            }
        });
    }

    /** Opens one settings page directly (e.g. Mission and data from the Data screen). */
    public static void open(android.content.Context c, String section) {
        c.startActivity(new android.content.Intent(c, SettingsActivity.class).putExtra(EXTRA_SECTION, section));
    }

    /** True when that field is on this page (so a page never saves stale copies of another page's fields). */
    private static boolean here(View v) {
        for (View p = v; p != null; p = p.getParent() instanceof View ? (View) p.getParent() : null) {
            if (p.getVisibility() != View.VISIBLE) return false;
        }
        return true;
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        // Back from another settings page: show what it changed (this page saved its own fields on leaving).
        recreateFresh = true;
        recreate();
    }

    private boolean recreateFresh;

    @Override
    protected void onSaveInstanceState(Bundle out) {
        // Being rebuilt with fresh values: restoring the old tick boxes would write them back over what the other page saved.
        if (!recreateFresh) super.onSaveInstanceState(out);
    }

    private static final int[] POWER_RADIOS = {R.id.power_normal, R.id.power_saver, R.id.power_ultra, R.id.power_offline};

    /** Settings > Power and batteries (the black screen settings there are set up with the others). */
    private android.widget.Button missionBtn, maxSleepBtn;

    private void setUpPower() {
        RadioGroup modes = (RadioGroup) findViewById(R.id.power_mode);
        if (missionBtn == null && modes.getParent() instanceof android.view.ViewGroup) {
            // Top of Power and sleep: Mission mode (life or death), then the max sleep time.
            android.view.ViewGroup parent = (android.view.ViewGroup) modes.getParent();
            int at = parent.indexOfChild(modes);
            missionBtn = new android.widget.Button(this);
            missionBtn.setAllCaps(false);
            missionBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    missionMenu();
                }
            });
            parent.addView(missionBtn, at);
            TextView note = new TextView(this);
            note.setText("Mission mode runs this phone flat out (live voice, fast check-ins, GPS always on) and keeps "
                    + "every phone on the channel awake until it ends. It turns itself off at the end.");
            note.setTextSize(13);
            parent.addView(note, at + 1);
            maxSleepBtn = new android.widget.Button(this);
            maxSleepBtn.setAllCaps(false);
            maxSleepBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    maxSleepMenu();
                }
            });
            parent.addView(maxSleepBtn, at + 2);
            CheckBox rest = new CheckBox(this);
            rest.setText("Rest GPS when still (GPS off while the phone lies still with the screen off; the last position "
                    + "keeps going out as \"still here\"; moving or the screen brings it back)");
            rest.setChecked(prefs.gpsRest());
            rest.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton bt, boolean on) {
                    prefs.setGpsRest(on);
                }
            });
            parent.addView(rest, at + 3);
            CheckBox deep = new CheckBox(this);
            deep.setText("Deep sleep (experimental): with the screen off and nothing said for 2 minutes, let the phone "
                    + "sleep between packets and check in every minute. Saves the most battery, but some phones miss the "
                    + "start of a call while asleep: test it on yours first.");
            deep.setChecked(prefs.deepSleep());
            deep.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton bt, boolean on) {
                    prefs.setDeepSleep(on);
                }
            });
            parent.addView(deep, at + 4);
            CheckBox anchor = new CheckBox(this);
            anchor.setText("I'm on mains power (anchor): this phone stays fully awake and keeps a copy of what is said, "
                    + "so sleeping phones can catch up from it and sleep longer. Others are told if it is unplugged for "
                    + "10 minutes. Set it by hand (a power bank is not mains).");
            anchor.setChecked(prefs.anchor());
            anchor.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton bt, boolean on) {
                    PowerMode.setAnchor(SettingsActivity.this, on);
                }
            });
            parent.addView(anchor, at + 5);
            CheckBox burstNap = new CheckBox(this);
            burstNap.setText("Burst sleep windows: when everyone heard on the channel is in burst mode and the screen is off, "
                    + "wake together for 5 seconds in every 30 and sleep in between (bursts wait for the next window). "
                    + "Live voice or the screen brings full listening back.");
            burstNap.setChecked(prefs.burstSleep());
            burstNap.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton bt, boolean on) {
                    prefs.setBurstSleep(on);
                }
            });
            parent.addView(burstNap, at + 6);
            silenceBtn = new android.widget.Button(this);
            silenceBtn.setAllCaps(false);
            silenceBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    silenceMenu();
                }
            });
            parent.addView(silenceBtn, at + 7);
        }
        showMission();
        ((RadioGroup) findViewById(R.id.power_mode)).check(POWER_RADIOS[PowerMode.mode()]);
        ((RadioGroup) findViewById(R.id.power_mode)).setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup g, int id) {
                for (int i = 0; i < POWER_RADIOS.length; i++) if (POWER_RADIOS[i] == id) PowerMode.set(SettingsActivity.this, i);
            }
        });
        ((EditText) findViewById(R.id.power_ask_saver)).setText(String.valueOf(prefs.powerAskSaver()));
        ((EditText) findViewById(R.id.power_ask_ultra)).setText(String.valueOf(prefs.powerAskUltra()));
        CheckBox fullGps = (CheckBox) findViewById(R.id.gps_full_charge);
        fullGps.setChecked(prefs.gpsFullOnCharge());
        fullGps.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                PowerMode.setFullOnCharge(SettingsActivity.this, on);
            }
        });
        CheckBox wake = (CheckBox) findViewById(R.id.black_wake);
        wake.setChecked(prefs.blackWake());
        wake.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                prefs.setBlackWake(on);
            }
        });
        CheckBox red = (CheckBox) findViewById(R.id.red_mode);
        red.setChecked(LightDiscipline.redMode(this));
        red.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                LightDiscipline.setRedMode(SettingsActivity.this, on);
            }
        });
        CheckBox auto = (CheckBox) findViewById(R.id.red_auto);
        auto.setChecked(LightDiscipline.redAuto(this));
        auto.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton bt, boolean on) {
                LightDiscipline.setRedSchedule(SettingsActivity.this, on, LightDiscipline.redFrom(SettingsActivity.this), LightDiscipline.redTo(SettingsActivity.this));
                LightDiscipline.checkRedSchedule(SettingsActivity.this);
            }
        });
        redTime(R.id.red_from, "Red light on at ", true);
        redTime(R.id.red_to, "Red light off at ", false);
    }

    private void showMission() {
        if (missionBtn == null) return;
        long mu = PowerMode.missionUntil();
        if (mu > 0) {
            missionBtn.setText("Mission mode ON until " + new java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                    .format(new java.util.Date(mu)) + " (tap to extend or end)");
            missionBtn.getBackground().mutate().setColorFilter(0xffc62828, android.graphics.PorterDuff.Mode.SRC_ATOP);
        } else {
            missionBtn.setText("Mission mode (life or death)…");
            missionBtn.getBackground().mutate().clearColorFilter();
        }
        maxSleepBtn.setText("Max sleep time: " + prefs.maxSleepMin() + " min (longest sleep between check-ins)");
        if (silenceBtn != null) {
            int per = prefs.silencePeriodMin();
            silenceBtn.setText(per == 0 ? "Radio silence check-in windows: off"
                    : "Radio silence: check-in windows about every " + (per >= 60 ? per / 60 + " h" : per + " min") + ", open "
                    + prefs.silenceLenMin() + " min");
        }
    }

    private android.widget.Button silenceBtn;
    private static final int[] SILENCE_PERIODS = {0, 15, 30, 60, 120, 240};
    private static final int[] SILENCE_LENGTHS = {3, 5, 10};

    /** Radio silence windows: every phone on the channel must use the same settings. */
    private void silenceMenu() {
        String[] items = new String[SILENCE_PERIODS.length];
        int cur = 0;
        for (int i = 0; i < SILENCE_PERIODS.length; i++) {
            int p = SILENCE_PERIODS[i];
            items[i] = p == 0 ? "Off" : "About every " + (p >= 60 ? p / 60 + (p == 60 ? " hour" : " hours") : p + " minutes");
            if (p == prefs.silencePeriodMin()) cur = i;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Radio silence check-in windows")
                .setSingleChoiceItems(items, cur, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        d.dismiss();
                        prefs.setSilencePeriodMin(SILENCE_PERIODS[w]);
                        if (SILENCE_PERIODS[w] == 0) {
                            showMission();
                            return;
                        }
                        String[] lens = new String[SILENCE_LENGTHS.length];
                        for (int i = 0; i < lens.length; i++) lens[i] = "Open for " + SILENCE_LENGTHS[i] + " minutes";
                        new android.app.AlertDialog.Builder(SettingsActivity.this)
                                .setTitle("How long each window stays open")
                                .setItems(lens, new android.content.DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(android.content.DialogInterface d2, int w2) {
                                        prefs.setSilenceLenMin(SILENCE_LENGTHS[w2]);
                                        showMission();
                                    }
                                }).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null).show();
        Toast.makeText(this, "Outside the windows nothing is sent at all (texts and recordings wait for the next window). "
                + "The windows come from the channel key and the clock, so every phone on the channel must use the same "
                + "setting. Mission mode breaks the silence.", Toast.LENGTH_LONG).show();
    }

    private static final int[] MISSION_HOURS = {1, 2, 4, 8, 12, 24};

    private void missionMenu() {
        final boolean on = PowerMode.missionUntil() > 0;
        String[] items = new String[MISSION_HOURS.length + (on ? 1 : 0)];
        for (int i = 0; i < MISSION_HOURS.length; i++)
            items[i] = (on ? "Extend: " : "") + MISSION_HOURS[i] + (MISSION_HOURS[i] == 1 ? " hour" : " hours") + (on ? " from now" : "");
        if (on) items[MISSION_HOURS.length] = "End Mission mode now";
        new android.app.AlertDialog.Builder(this)
                .setTitle(on ? "Mission mode" : "Mission mode for how long?")
                .setItems(items, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        if (w >= MISSION_HOURS.length) PowerMode.setMission(SettingsActivity.this, 0);
                        else PowerMode.setMission(SettingsActivity.this, System.currentTimeMillis() + MISSION_HOURS[w] * 3600000L);
                        showMission();
                        Toast.makeText(SettingsActivity.this, PowerMode.missionUntil() > 0
                                ? "Mission mode on: the others on the channel stay awake too" : "Mission mode ended", Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private static final int[] SLEEP_MINUTES = {1, 2, 3, 5, 10, 15, 20, 30, 45, 60};

    private void maxSleepMenu() {
        String[] items = new String[SLEEP_MINUTES.length];
        int cur = 0;
        for (int i = 0; i < SLEEP_MINUTES.length; i++) {
            items[i] = SLEEP_MINUTES[i] + " min";
            if (SLEEP_MINUTES[i] == prefs.maxSleepMin()) cur = i;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Max sleep time")
                .setSingleChoiceItems(items, cur, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        PowerMode.setMaxSleep(SettingsActivity.this, SLEEP_MINUTES[w]);
                        showMission();
                        d.dismiss();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null).show();
        Toast.makeText(this, "The longest Ultra low sleep. Others are told, so they don't count this phone as lost. "
                + "On Android 6 to 11 a still phone may stretch sleeps under 9 minutes.", Toast.LENGTH_LONG).show();
    }

    private void redTime(int id, final String word, final boolean from) {
        final android.widget.Button b = (android.widget.Button) findViewById(id);
        int t = from ? LightDiscipline.redFrom(this) : LightDiscipline.redTo(this);
        b.setText(word + String.format(java.util.Locale.US, "%02d:%02d", t / 60, t % 60));
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int now = from ? LightDiscipline.redFrom(SettingsActivity.this) : LightDiscipline.redTo(SettingsActivity.this);
                new android.app.TimePickerDialog(SettingsActivity.this, new android.app.TimePickerDialog.OnTimeSetListener() {
                    @Override
                    public void onTimeSet(android.widget.TimePicker p, int h, int m) {
                        int at = h * 60 + m;
                        boolean on = LightDiscipline.redAuto(SettingsActivity.this);
                        LightDiscipline.setRedSchedule(SettingsActivity.this, on, from ? at : LightDiscipline.redFrom(SettingsActivity.this),
                                from ? LightDiscipline.redTo(SettingsActivity.this) : at);
                        b.setText(word + String.format(java.util.Locale.US, "%02d:%02d", h, m));
                    }
                }, now / 60, now % 60, true).show();
            }
        });
    }

    private static int percent(EditText e) {
        try {
            return Math.max(0, Math.min(100, Integer.parseInt(e.getText().toString().trim())));
        } catch (NumberFormatException x) {
            return 0;
        }
    }

    private void save() {
        if (recreateFresh) return; // being rebuilt with fresh values: nothing typed here to keep
        EditText team = (EditText) findViewById(R.id.team_name);
        if (here(team)) prefs.setTeamName(team.getText().toString());
        EditText askSaver = (EditText) findViewById(R.id.power_ask_saver), askUltra = (EditText) findViewById(R.id.power_ask_ultra);
        if (here(askSaver)) {
            prefs.setPowerAskSaver(percent(askSaver));
            prefs.setPowerAskUltra(percent(askUltra));
        }        if (here(callsign) && !prefs.nameLocked()) prefs.setCallsign(callsign.getText().toString().trim());
        if (here(channelA)) prefs.setChannel(Prefs.SLOT_A, channelA.getText().toString().trim());
        if (here(channelB)) prefs.setChannel(Prefs.SLOT_B, channelB.getText().toString().trim());
        if (here(openManet)) prefs.setChannel(Prefs.SLOT_OPENMANET, openManet.getText().toString().trim());
        if (here(publicKey)) prefs.setPublicKey(publicKey.getText().toString());
        if (!here(port)) {
            if (here(catchUp)) prefs.setCatchUp(catchUp.isChecked(), number(every, 5), number(window, 30));
            return;
        }
        int p;
        try {
            p = Integer.parseInt(port.getText().toString().trim());
        } catch (NumberFormatException e) {
            p = org.communitycomms.app.net.UdpLink.DEFAULT_PORT;
        }
        prefs.setNetwork(netMode.getCheckedRadioButtonId() == R.id.net_multicast ? Prefs.NET_MULTICAST : Prefs.NET_BROADCAST,
                p, peers.getText().toString().trim());
        if (here(catchUp)) prefs.setCatchUp(catchUp.isChecked(), number(every, 5), number(window, 30));
    }

    private static int number(EditText e, int dflt) {
        try {
            return Integer.parseInt(e.getText().toString().trim());
        } catch (NumberFormatException ex) {
            return dflt;
        }
    }

    private void styleNames(boolean show) {
        int t = InputType.TYPE_CLASS_TEXT | (show ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                : InputType.TYPE_TEXT_VARIATION_PASSWORD);
        channelA.setInputType(t);
        channelB.setInputType(t);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent ev) {
        if (learningKey && ev.getAction() == KeyEvent.ACTION_DOWN && ev.getKeyCode() != KeyEvent.KEYCODE_BACK) {
            learningKey = false;
            prefs.setPttKey(ev.getKeyCode());
            renderKeyLabel();
            return true;
        }
        return super.dispatchKeyEvent(ev);
    }

    /** Warns when the phone's own screen timeout would switch the screen off before the timer. */
    private void renderBlackAfter() {
        TextView t = (TextView) findViewById(R.id.black_after_note);
        int s = prefs.blackAfterSec();
        int phoneMs;
        try {
            phoneMs = android.provider.Settings.System.getInt(getContentResolver(), android.provider.Settings.System.SCREEN_OFF_TIMEOUT);
        } catch (Exception e) {
            phoneMs = -1;
        }
        t.setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                ScreenAwake.choose(SettingsActivity.this, new Runnable() {
                    @Override
                    public void run() {
                        ((TextView) findViewById(R.id.black_after)).setText(String.valueOf(prefs.blackAfterSec()));
                        renderBlackAfter();
                    }
                });
            }
        });
        String awake = "\nScreen: " + ScreenAwake.label(ScreenAwake.mode()) + " (tap here to change: Never sleep)";
        if (ScreenAwake.on()) {
            t.setText((s == 0 ? "Black screen: not by itself." : "After " + s + " s without a touch the home screen goes black (double-tap to wake).") + awake);
            t.setTextColor(0xffcfe3d4);
        } else if (s == 0) {
            t.setText("Off. Double-tap the screen to get out of black screen." + awake);
            t.setTextColor(0xffcfe3d4);
        } else if (phoneMs > 0 && s * 1000L >= phoneMs) {
            t.setText("Warning: the phone switches its screen off after " + phoneMs / 1000 + " s (Android display settings), "
                    + "before this timer. Set a shorter time here, or a longer screen timeout on the phone.");
            t.setTextColor(0xffff8a80);
        } else {
            t.setText("After " + s + " s without a touch the home screen goes black (double-tap to wake)."
                    + (phoneMs > 0 ? " Phone screen timeout: " + phoneMs / 1000 + " s." : ""));
            t.setTextColor(0xffcfe3d4);
        }
    }

    private void renderTunnel() {
        String d = TunnelSetup.describe(this);
        org.communitycomms.app.net.Tunnel.Client vps = org.communitycomms.app.net.Tunnel.vps;
        if (vps == null) d += "\n" + TunnelSetup.describeVps(this);
        else if (vps.everUp() && !vps.linkUp() && !vps.standby) d = RadioService.RELAY_DOWN + " · " + d; // the red badge
        android.text.SpannableString ss = new android.text.SpannableString(d);
        int i = d.indexOf(RadioService.RELAY_DOWN);
        if (i >= 0) ss.setSpan(new android.text.style.ForegroundColorSpan(0xffe53935), i, i + RadioService.RELAY_DOWN.length(), 0);
        ((TextView) findViewById(R.id.tunnel_state)).setText(ss);
    }

    /**
     * With a mission set: offer a final sync to the LAN storage first, then clear and end the mission
     * (its name is removed). Without one: the plain clear below.
     */
    private void clearMission() {
        final String m = LanSync.mission(this);
        if (m.length() == 0 || !new org.communitycomms.app.geo.LanTiles(this).configured()) {
            clearMissionNow(m);
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Mission " + m)
                .setMessage("Do a final sync of this mission to the LAN storage first (logs, files, recordings, photos, "
                        + "videos, DRYAD sheets and settings)? Then the mission data is cleared and the mission ends.")
                .setPositiveButton("Final sync, then clear", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        final android.app.ProgressDialog pd = android.app.ProgressDialog.show(SettingsActivity.this,
                                "Final sync", "Sending mission " + m + " to the LAN storage…", true, false);
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                final String r = LanSync.runNow(SettingsActivity.this, true);
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        pd.dismiss();
                                        new android.app.AlertDialog.Builder(SettingsActivity.this)
                                                .setTitle("Final sync done")
                                                .setMessage(r + "\n\nClear the mission data now?")
                                                .setPositiveButton("Clear", new android.content.DialogInterface.OnClickListener() {
                                                    @Override
                                                    public void onClick(android.content.DialogInterface d2, int w2) {
                                                        clearMissionNow(m);
                                                    }
                                                })
                                                .setNegativeButton("Not yet", null)
                                                .show();
                                    }
                                });
                            }
                        }, "final-sync").start();
                    }
                })
                .setNeutralButton("Clear without syncing", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        clearMissionNow(m);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void deleteChildren(java.io.File dir) {
        java.io.File[] kids = dir == null ? null : dir.listFiles();
        if (kids != null) for (java.io.File k : kids) k.delete();
    }

    /** Leaving every channel is required first, so nothing new arrives while it is cleared. */
    private void clearMissionNow(final String mission) {
        final RadioService s = RadioService.instance();
        final boolean onAir = s != null && (s.engine() != null || s.compat() != null);
        String msg = "Delete chat and report history, pictures and files, voice recordings, map points and "
                + "contacts' last positions?\n\nDRYAD sheets, channel names, settings and offline maps are kept.";
        if (onAir) msg = "You are on a channel. You must leave every channel first.\n\n" + msg;
        new android.app.AlertDialog.Builder(this)
                .setTitle("Clear mission data")
                .setMessage(msg)
                .setPositiveButton(onAir ? "Leave and clear" : "Clear", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        if (onAir) {
                            s.leave();
                            new Prefs(SettingsActivity.this).setWasOnAir(false);
                        }
                        AppWipe.clearMission(SettingsActivity.this);
                        deleteChildren(LanSync.videosDir(SettingsActivity.this));
                        if (mission.length() > 0) LanSync.setMission(SettingsActivity.this, ""); // the mission ends
                        Toast.makeText(SettingsActivity.this, mission.length() > 0 ? "Mission " + mission + " cleared and ended"
                                : "Mission data cleared", Toast.LENGTH_LONG).show();
                        recreate();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void renderKeyLabel() {
        int k = prefs.pttKey();
        if (k == KeyEvent.KEYCODE_UNKNOWN) keyLabel.setText(R.string.no_key);
        else keyLabel.setText("Hardware PTT key: " + KeyEvent.keyCodeToString(k));
    }

    private void renderVox() {
        if (!vox.isChecked()) return;
        RadioEngine e = engine();
        boolean on = e != null && e.voxOn();
        TextView l = (TextView) findViewById(R.id.vox_label);
        ProgressBar meter = (ProgressBar) findViewById(R.id.vox_meter);
        double level = e == null ? -90 : e.levelDb();
        meter.setProgress((int) Math.max(0, Math.min(90, level + 90)));
        meter.setSecondaryProgress(prefs.voxThresholdDb() + 90);
        l.setText("Trigger level " + prefs.voxThresholdDb() + " dB · mic " + Math.round(level) + " dB"
                + (on ? "" : " · join a channel to start VOX")
                + "\nListeners hear you about 3 s late. A headset stops the speaker triggering it.");
    }

    private void renderIface() {
        String n = prefs.netInterface();
        ((TextView) findViewById(R.id.iface_label)).setText(n.length() == 0
                ? "Using: all networks (automatic)" : "Using: " + MainActivity.kindOf(n) + " (" + n + ")");
    }

    private void pickInterface() {
        final java.util.List<String> names = new java.util.ArrayList<String>();
        java.util.List<String> labels = new java.util.ArrayList<String>();
        names.add("");
        labels.add("Automatic: all networks");
        try {
            for (java.net.NetworkInterface ni : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String ip = null;
                for (java.net.InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    if (ia.getAddress() instanceof java.net.Inet4Address) ip = ia.getAddress().getHostAddress();
                }
                if (ip == null) continue;
                names.add(ni.getName());
                labels.add(MainActivity.kindOf(ni.getName()) + "  ·  " + ni.getName() + "  ·  " + ip);
            }
        } catch (java.net.SocketException ignored) {
        }
        String cur = prefs.netInterface();
        if (cur.length() > 0 && !names.contains(cur)) {
            names.add(cur);
            labels.add(MainActivity.kindOf(cur) + "  ·  " + cur + "  ·  not connected");
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Network to use")
                .setSingleChoiceItems(labels.toArray(new String[0]), Math.max(0, names.indexOf(cur)),
                        new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int which) {
                                prefs.setNetInterface(names.get(which));
                                renderIface();
                                d.dismiss();
                            }
                        })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private boolean wiped;

    private void secretWipe() {
        wiped = true;
        boolean stamped = ApkStamp.read(this) != null;
        AppWipe.wipe(this);
        Toast.makeText(this, "All app data erased", Toast.LENGTH_LONG).show();
        if (stamped) { // the setup stamp stays in the installed app: offer to remove it too
            try {
                startActivity(new Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:" + getPackageName())));
                finish();
                return;
            } catch (RuntimeException ignored) {
            }
        }
        startActivity(new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        finish();
    }

    private Button roleBtn;

    /** Settings > Me: the device role (with the list of what it turns on) and "I lead a team", above the group type. */
    private void addRoleRows(final Button mode) {
        if (!(mode.getParent() instanceof android.view.ViewGroup) || roleBtn != null) return;
        android.view.ViewGroup parent = (android.view.ViewGroup) mode.getParent();
        int at = parent.indexOfChild(mode);
        roleBtn = new Button(this);
        roleBtn.setAllCaps(false);
        roleBtn.setText("Device role: " + prefs.roleName() + " (tap to change)");
        roleBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                RoleDefaults.choose(SettingsActivity.this, new Runnable() {
                    @Override
                    public void run() {
                        roleBtn.setText("Device role: " + prefs.roleName() + " (tap to change)");
                        mode.setText("Group type: " + Prefs.MODE_NAMES[prefs.appMode()] + " (tap to change)");
                    }
                });
            }
        });
        parent.addView(roleBtn, at);
        final CheckBox lead = new CheckBox(this);
        lead.setText("I lead a team (turns on Channel array, Report to leaders, Tasks and notes, Calendar and notes)");
        lead.setChecked(prefs.lead());
        lead.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean on) {
                prefs.setLead(on);
                if (on) RoleDefaults.turnOnLeadFeatures(prefs); // never turned off again by unticking
            }
        });
        parent.addView(lead, at + 1);
        if (StampSetup.available(this)) { // a site or personal APK: set up (again) from its server
            org.json.JSONObject st = ApkStamp.read(this);
            Button fromStamp = new Button(this);
            fromStamp.setAllCaps(false);
            fromStamp.setText("Set up from this app's server (" + st.optString("site", "LAN server")
                    + (ApkStamp.personal(st) ? ", as " + st.optString("call") : "") + ")…");
            fromStamp.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    StampSetup.run(SettingsActivity.this, new Runnable() {
                        @Override
                        public void run() {
                            recreate();
                        }
                    }, null);
                }
            });
            parent.addView(fromStamp, at + 2);
        }
    }

    /** Top of Settings > Network: Data control (Always online / User control / Offline), and its individual settings. */
    private void addDataControl() {
        android.widget.LinearLayout sec = (android.widget.LinearLayout) findViewById(R.id.sec_network);
        if (sec == null || sec.findViewWithTag("dataControl") != null) return;
        Button b = new Button(this);
        b.setTag("dataControl");
        b.setAllCaps(false);
        b.setText("Data: " + DataControl.label(this) + "…");
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                DataControl.choose(SettingsActivity.this, new Runnable() {
                    @Override
                    public void run() {
                        recreate();
                    }
                });
            }
        });
        sec.addView(b, Math.min(1, sec.getChildCount())); // under the page heading
        // Browser screen (car): its settings and address, shown while the Advanced and Region feature is ticked.
        Button bs = new Button(this);
        bs.setTag("browserScreen");
        bs.setAllCaps(false);
        bs.setText("Browser screen (car): address, PIN, view…");
        bs.setVisibility(prefs.menuOn(BrowserScreen.FEATURE) ? View.VISIBLE : View.GONE);
        bs.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new android.content.Intent(SettingsActivity.this, BrowserScreenActivity.class));
            }
        });
        sec.addView(bs, Math.min(2, sec.getChildCount()));
    }

    /**
     * Settings > Advanced and Region features (once called Specialised menus): a checklist, all off by default and
     * settable by a setup QR code, in three groups (the obscure ones behind More…), plus the Advanced setup list.
     * Ticking one that needs setting up offers its setup.
     */
    /** Floating PTT button over other apps: Off / When not in YCC / Always; asks for "Display over other apps". */
    private void setupFloatPtt() {
        final android.widget.Button b = (android.widget.Button) findViewById(R.id.float_ptt);
        if (b == null) return;
        final Runnable show = new Runnable() {
            @Override
            public void run() {
                int m = FloatingPtt.mode(SettingsActivity.this);
                b.setText("Floating PTT button over other apps: " + FloatingPtt.MODES[m]
                        + (m != FloatingPtt.OFF && !FloatingPtt.canDraw(SettingsActivity.this) ? " (needs Display over other apps: tap)" : ""));
            }
        };
        show.run();
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                new android.app.AlertDialog.Builder(SettingsActivity.this).setTitle("Floating PTT button")
                        .setSingleChoiceItems(FloatingPtt.MODES, FloatingPtt.mode(SettingsActivity.this), new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int which) {
                                FloatingPtt.setMode(SettingsActivity.this, which);
                                d.dismiss();
                                show.run();
                                if (which != FloatingPtt.OFF && !FloatingPtt.canDraw(SettingsActivity.this)) {
                                    android.widget.Toast.makeText(SettingsActivity.this, "Allow \"Display over other apps\" for YCC, then come back",
                                            android.widget.Toast.LENGTH_LONG).show();
                                    FloatingPtt.askDraw(SettingsActivity.this);
                                }
                            }
                        }).setNegativeButton("Cancel", null).show();
            }
        });
    }

    /** OpenMANET talk group: "Change channel…" picks channel 1-32 (openmanetd's port plan), shown under the box. */
    private void setupOpenManetChannel() {
        final TextView label = (TextView) findViewById(R.id.openmanet_channel_label);
        final Runnable show = new Runnable() {
            @Override
            public void run() {
                String g = openManet.getText().toString().trim();
                if (g.length() == 0) g = Prefs.OPENMANET_DEFAULT_GROUP;
                label.setText("Now: " + CompatVoice.channelLabel(g));
            }
        };
        show.run();
        openManet.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable e) {
                show.run();
            }
        });
        findViewById(R.id.openmanet_channel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String[] items = new String[CompatVoice.CHANNELS + 2];
                items[0] = "TAK Vx default  (" + CompatVoice.ATAK_VX_DEFAULT + ")";
                items[1] = "Custom address:port (type it in the box)";
                for (int n = 1; n <= CompatVoice.CHANNELS; n++) {
                    items[n + 1] = "OpenMANET channel " + n + "  (port " + CompatVoice.portFor(n) + ")"
                            + (n <= 5 ? "  · on OpenMANET nodes" : "");
                }
                new android.app.AlertDialog.Builder(SettingsActivity.this).setTitle("OpenMANET / TAK talk group")
                        .setItems(items, new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int which) {
                                if (which == 0) openManet.setText(CompatVoice.ATAK_VX_DEFAULT);
                                else if (which == 1) {
                                    openManet.requestFocus();
                                    openManet.selectAll();
                                } else openManet.setText(CompatVoice.ADDRESS + ":" + CompatVoice.portFor(which - 1));
                                show.run();
                            }
                        }).setNegativeButton("Cancel", null).show();
            }
        });
    }

    private void addSpecialisedMenus() {
        final android.widget.LinearLayout sec = (android.widget.LinearLayout) findViewById(R.id.sec_features);
        if (sec == null || sec.findViewWithTag("specialised") != null) return;
        TextView head = new TextView(this);
        head.setTag("specialised");
        head.setText("Advanced and Region features");
        head.setTextColor(0xfff0c75e);
        head.setTextSize(18);
        sec.addView(head);
        TextView note = new TextView(this);
        note.setText("All off by default: most people never need these. A setup QR code can turn them on.");
        note.setTextSize(13);
        sec.addView(note);
        Button setup = new Button(this);
        setup.setAllCaps(false);
        setup.setText("Advanced setup (Cloud Server, cloud group, tunnel, LAN server, cameras, batteries, TAK)…");
        setup.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                AdvancedSetup.showList(SettingsActivity.this);
            }
        });
        sec.addView(setup);
        featureGroup(sec, "Advanced features", Prefs.FEATURES_ADVANCED);
        featureGroup(sec, "Region features", Prefs.FEATURES_REGION);
        final android.widget.LinearLayout more = new android.widget.LinearLayout(this);
        more.setOrientation(android.widget.LinearLayout.VERTICAL);
        boolean anyOn = false;
        for (String k : Prefs.FEATURES_MORE) anyOn |= prefs.menuOn(k);
        more.setVisibility(anyOn ? View.VISIBLE : View.GONE);
        final Button moreBtn = new Button(this);
        moreBtn.setAllCaps(false);
        moreBtn.setText(anyOn ? "More… (the more obscure ones) ▲" : "More… (the more obscure ones) ▼");
        moreBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean show = more.getVisibility() != View.VISIBLE;
                more.setVisibility(show ? View.VISIBLE : View.GONE);
                moreBtn.setText(show ? "More… (the more obscure ones) ▲" : "More… (the more obscure ones) ▼");
            }
        });
        sec.addView(moreBtn);
        featureGroup(more, null, Prefs.FEATURES_MORE);
        sec.addView(more);
        featureGroup(sec, "OpenMANET", Prefs.FEATURES_OPENMANET);
        featureGroup(sec, "Mesh testing", Prefs.FEATURES_MESHTEST);
        Button mt = new Button(this);
        mt.setAllCaps(false);
        mt.setText("Mesh testing (test audio, Echo Test, Map mesh, Mapping walk)…");
        mt.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new android.content.Intent(SettingsActivity.this, MeshTestingActivity.class));
            }
        });
        sec.addView(mt);
    }

    private void featureGroup(android.widget.LinearLayout into, String title, String[] keys) {
        if (title != null) {
            TextView h = new TextView(this);
            h.setText("\n" + title);
            h.setTextColor(0xffa5d6a7);
            into.addView(h);
        }
        for (final String k : keys) {
            android.widget.CheckBox cb = new android.widget.CheckBox(this);
            cb.setText(Prefs.menuLabel(k));
            cb.setChecked(prefs.menuOn(k));
            cb.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                    prefs.setMenuOn(k, on);
                    if ("streams".equals(k) && !on) StreamsActivity.stopPlayer();
                    if (BrowserScreen.FEATURE.equals(k)) {
                        if (on) BrowserScreen.warnOnEnable(SettingsActivity.this);
                        else BrowserScreen.sync(SettingsActivity.this);
                        View bs = findViewById(R.id.sec_network).findViewWithTag("browserScreen");
                        if (bs != null) bs.setVisibility(on ? View.VISIBLE : View.GONE);
                    }
                    if (on) AdvancedSetup.offerForFeature(SettingsActivity.this, k);
                }
            });
            into.addView(cb);
        }
    }
}