package org.communitycomms.app;

import android.Manifest;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.DialogInterface;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * The field screen: channel select, push to talk, quick map points, chat / reports / map, and a
 * lock that stops accidental changes. Setup (callsign, channel names, network...) is in Settings.
 */
public final class MainActivity extends Activity implements RadioService.Ui {
    private static final int REQ_PERMS = 1, REQ_LOCATION = 2, REQ_SETUP_QR = 3;

    private Prefs prefs;
    private Button join, ptt, lock;
    private TextView status;
    private Button contactsButton, statusButton;
    /** Rejoin-on-start is tried once per app run, not every time this screen comes back. */
    private static boolean startupRejoinDone;
    private RadioService service;
    private boolean joined;
    private boolean joinAfterPermission;
    /** Settings the radio joined with; if they change in Settings, the radio re-joins. */
    private String joinedWith;
    private final Handler handler = new Handler();

    private final Runnable rosterTick = new Runnable() {
        @Override
        public void run() {
            renderRoster();
            renderShare();
            renderSilent();
            renderChat();
            renderPins();
            checkPendingConfig();
            if (mapHome && ++mapTicks % 7 == 0) refreshHomeMap();
            if (prefs.vox()) renderVox();
            if (++relayTicks % 10 == 0) {
                checkMobileRelay();
                checkRelayPrompt();
                checkRemoteNetwork();
                checkBatteryAsk();
                checkBlackWake();
                LightDiscipline.checkRedSchedule(MainActivity.this);
            }
            handler.postDelayed(this, 300);
        }
    };

    private int relayTicks;
    private long nobodySince;
    private android.app.AlertDialog relayDialog;

    /**
     * Remote (relay server) set up, no WiFi or Ethernet, but mobile data is up: offer to talk through
     * the relay over mobile data (asked at most every 15 minutes). When WiFi comes back after that,
     * offer to stop using mobile data.
     */
    private void checkMobileRelay() {
        if (PowerMode.offline() || !joined || relayDialog != null || prefs.tunnelServer().length() == 0 || prefs.tunnelKey().length() == 0) return;
        final android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
        long now = System.currentTimeMillis();
        boolean wifi = NetCheck.hasLocalNetwork(this);
        if (wifi && prefs.tunnelClientOn() && sp.getBoolean("relayViaMobile", false)) {
            sp.edit().putBoolean("relayViaMobile", false).commit();
            if (DataControl.mobileRelay(this) == 1) { // switched automatically: switch back the same way
                prefs.setTunnelClientOn(false);
                rejoinIfSettingsChanged();
                Toast.makeText(this, "WiFi is back: talking on this WiFi again", Toast.LENGTH_LONG).show();
                return;
            }
            relayDialog = new android.app.AlertDialog.Builder(this)
                    .setTitle("WiFi is back")
                    .setMessage("You switched to the relay over mobile data. Stop using the relay and talk on this WiFi again?")
                    .setPositiveButton("Use WiFi", new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface d, int w) {
                            prefs.setTunnelClientOn(false);
                            rejoinIfSettingsChanged();
                        }
                    })
                    .setNegativeButton("Keep the relay", null)
                    .create();
        } else if (!wifi && !prefs.tunnelClientOn() && NetCheck.mobileData(this) && DataControl.mobileRelay(this) == 1) {
            // Data control: use the relay over mobile data without asking (Always online)
            sp.edit().putBoolean("relayViaMobile", true).commit();
            prefs.setTunnelClientOn(true);
            rejoinIfSettingsChanged();
            Toast.makeText(this, "No WiFi: talking through the relay over mobile data", Toast.LENGTH_LONG).show();
            return;
        } else if (!wifi && !prefs.tunnelClientOn() && NetCheck.mobileData(this) && DataControl.mobileRelay(this) == 0
                && now - sp.getLong("mobileRelayPromptAt", 0) >= 15 * 60000L) {
            sp.edit().putLong("mobileRelayPromptAt", now).commit();
            relayDialog = new android.app.AlertDialog.Builder(this)
                    .setTitle("No WiFi: use mobile data?")
                    .setMessage("This phone is not on WiFi, so nobody nearby can hear it directly. Talk through the relay server ("
                            + prefs.tunnelServer() + ") over mobile data instead? PTT, chat and positions then go over the "
                            + "internet, encrypted as usual (voice uses roughly 1 MB for every 10 minutes of talking).")
                    .setPositiveButton("Use mobile data", new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface d, int w) {
                            sp.edit().putBoolean("relayViaMobile", true).commit();
                            prefs.setTunnelClientOn(true);
                            rejoinIfSettingsChanged();
                            Toast.makeText(MainActivity.this, "Connecting to the relay over mobile data…", Toast.LENGTH_LONG).show();
                        }
                    })
                    .setNegativeButton("Not now", null)
                    .create();
        } else {
            return;
        }
        relayDialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(android.content.DialogInterface d) {
                relayDialog = null;
            }
        });
        relayDialog.show();
    }

    /**
     * Nobody heard for a minute while a relay server is set up but not in use: offer to test it and
     * switch to it. Asked at most every 15 minutes.
     */
    private void checkRelayPrompt() {
        long now = System.currentTimeMillis();
        if (PowerMode.offline() || !joined || shownOnline != 0) {
            nobodySince = 0;
            return;
        }
        if (nobodySince == 0) nobodySince = now;
        if (now - nobodySince < PowerMode.quietMs() || relayDialog != null) return;
        if (prefs.tunnelServer().length() == 0 || prefs.tunnelKey().length() == 0 || prefs.tunnelClientOn()) return;
        android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
        if (now - sp.getLong("relayPromptAt", 0) < 15 * 60000L) return;
        sp.edit().putLong("relayPromptAt", now).commit();
        relayDialog = new android.app.AlertDialog.Builder(this)
                .setTitle("Nobody heard")
                .setMessage("No one has been heard for " + (PowerMode.quietMs() <= 60000 ? "a minute" : PowerMode.quietMs() / 60000 + " minutes") + ". A relay server is set up (" + prefs.tunnelServer()
                        + ") but not in use.\n\nTest and enter relay server mode?")
                .setPositiveButton("Test and use it", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        prefs.setTunnelClientOn(true);
                        rejoinIfSettingsChanged();
                        Toast.makeText(MainActivity.this, "Connecting through the relay…", Toast.LENGTH_LONG).show();
                        handler.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                org.communitycomms.app.net.Tunnel.Client t = org.communitycomms.app.net.Tunnel.client;
                                if (t != null && t.connected()) {
                                    Toast.makeText(MainActivity.this, "Relay connected: " + TunnelSetup.describe(MainActivity.this),
                                            Toast.LENGTH_LONG).show();
                                    return;
                                }
                                new android.app.AlertDialog.Builder(MainActivity.this)
                                        .setTitle("Relay not answering")
                                        .setMessage("The relay at " + prefs.tunnelServer() + " has not answered. Keep trying, or turn relay mode off?")
                                        .setPositiveButton("Keep trying", null)
                                        .setNegativeButton("Turn it off", new android.content.DialogInterface.OnClickListener() {
                                            @Override
                                            public void onClick(android.content.DialogInterface d2, int w2) {
                                                prefs.setTunnelClientOn(false);
                                                rejoinIfSettingsChanged();
                                            }
                                        }).show();
                            }
                        }, 25000);
                    }
                })
                .setNegativeButton("Not now", null)
                .create();
        relayDialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(android.content.DialogInterface d) {
                relayDialog = null;
            }
        });
        relayDialog.show();
    }

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder b) {
            service = ((RadioService.LocalBinder) b).service();
            service.setUi(MainActivity.this);
            if (pendingAction != null) {
                String a = pendingAction;
                pendingAction = null;
                startupRejoinDone = true;
                handleChannelAction(a, pendingSlot);
                return;
            }
            if (joinAfterPermission) {
                joinAfterPermission = false;
                doJoin();
            } else if (!startupRejoinDone) {
                startupRejoinDone = true;
                // TV mode is never switched on by the device type: only the TV / display role (wizard or setup QR)
                // or Settings > Screen opens it. Nothing joins (or asks for permissions) before the wizard is done.
                if (!prefs.setupDone()) return;
                if (prefs.walkie()) { // Walkie: its page joins its one channel by itself when opened again
                    prefs.setExitSlots("");
                    return;
                }
                // Left with Exit while on air: ask first.
                if (service.engine() == null && service.compat() == null && prefs.exitSlots().length() > 0) {
                    askReconnect();
                    return;
                }
                // App start: back on the channel it was on (the same one stays main with dual watch).
                if (service.engine() == null && service.compat() == null && prefs.rejoinOnStart() && prefs.wasOnAir()
                        && prefs.channel(slot).length() > 0) {
                    Toast.makeText(MainActivity.this, "Rejoining " + label(slot) + " (turn this off in Settings)",
                            Toast.LENGTH_SHORT).show();
                    requestJoin();
                }
            } else {
                rejoinIfSettingsChanged();
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            service = null;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        mapHome = wantMapHome();
        builtCommander = mapHome && commander();
        setContentView(builtCommander ? R.layout.activity_main_commander : mapHome ? R.layout.activity_main_map : R.layout.activity_main);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // Phones and portrait: the short name fits; the tablet commander view keeps the full one.
        setTitle(commander() ? getString(R.string.app_name) : "Comms");
        setUpTitleToggle();
        if (mapHome) setUpHomeMap();
        if (findViewById(R.id.side_holder) != null) setUpCommander();
        // Settings > Screen: open straight into the full map or TV mode (only when the app starts).
        if (savedInstanceState == null && !startRouted && Intent.ACTION_MAIN.equals(getIntent().getAction())) {
            startRouted = true;
            final int hs = prefs.homeStart();
            if (hs == Prefs.HOME_FULL_MAP || hs == Prefs.HOME_TV) {
                new android.os.Handler().postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || !prefs.setupDone()) return;
                        startActivity(new Intent(MainActivity.this, hs == Prefs.HOME_TV ? TvActivity.class : MapActivity.class));
                    }
                }, 600);
            }
        }
        if (savedInstanceState != null) joinedWith = savedInstanceState.getString("joinedWith");

        join = (Button) findViewById(R.id.join);
        ptt = (Button) findViewById(R.id.ptt);
        addSayButton();        if (!mapHome && getResources().getConfiguration().orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
            // Buttons home (portrait): PTT about a quarter of the screen, not all the spare space.
            int quarter = getResources().getDisplayMetrics().heightPixels / 4;
            ptt.getLayoutParams().height = Math.max((int) (120 * getResources().getDisplayMetrics().density), quarter);
        }
        if (!mapHome) wrapPtt();
        lock = (Button) findViewById(R.id.lock);
        View black = findViewById(R.id.black_screen);
        if (black != null) black.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (LightDiscipline.legacyBlackout(MainActivity.this)) Toast.makeText(MainActivity.this, "Double-tap to wake", Toast.LENGTH_SHORT).show();
                LightDiscipline.blackout(MainActivity.this);
            }
        });
        status = (TextView) findViewById(R.id.status);
        contactsButton = (Button) findViewById(R.id.contacts);
        statusButton = (Button) findViewById(R.id.my_status);
        contactsButton.setOnClickListener(open(ContactsActivity.class));
        statusButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                chooseStatus();
            }
        });
        findViewById(R.id.camera).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, FilesActivity.class).putExtra(FilesActivity.EXTRA_PHOTO, true));
            }
        });
        android.widget.ImageButton chal = (android.widget.ImageButton) findViewById(R.id.challenge_btn);
        if (chal != null) {
            chal.setImageBitmap(ChallengeActivity.icon(getResources().getDisplayMetrics().density));
            chal.setOnClickListener(open(ChallengeActivity.class));
        }

        slotGroup = (RadioGroup) findViewById(R.id.slot);
        slot = prefs.activeSlot();
        slotGroup.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup g, int id) {
                if (quietCheck) return;
                for (int i = 0; i < homeSlots.length; i++) if (SLOT_IDS[i] == id) switchSlot(homeSlots[i]);
            }
        });

        // Join / leave live on the Channels page, so a stray tap here cannot drop you off air.
        join.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (talkHere()) {
                    requestJoin();
                    return;
                }
                // Simple modes: just the private and public keys, not the full channels page.
                startActivity(new Intent(MainActivity.this, prefs.simple() ? KeysActivity.class : ChannelsActivity.class));
            }
        });

        findViewById(R.id.chat).setOnClickListener(open(ChatActivity.class));
        findViewById(R.id.reports).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, prefs.reportCode().length() > 0 && prefs.menuOn("report") ? ReportUpActivity.class : ReportsActivity.class));
            }
        });
        findViewById(R.id.map).setOnClickListener(open(MapActivity.class));
        lock.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (prefs.locked()) {
                    Toast.makeText(MainActivity.this, "Hold the lock button to unlock", Toast.LENGTH_SHORT).show();
                } else {
                    prefs.setLocked(true);
                    renderLock();
                }
            }
        });
        lock.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                if (prefs.locked()) {
                    prefs.setLocked(false);
                    renderLock();
                    Toast.makeText(MainActivity.this, "Unlocked", Toast.LENGTH_SHORT).show();
                }
                return true;
            }
        });
        renderQuick();

        findViewById(R.id.share_loc).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleRapidShare();
            }
        });
        View shortcutsBtn = findViewById(R.id.shortcuts);
        if (shortcutsBtn != null) shortcutsBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showShortcuts();
            }
        });

        findViewById(R.id.call).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                callEveryone();
            }
        });
        findViewById(R.id.radio_silent).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleRadioSilent();
            }
        });

        findViewById(R.id.resend).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (service != null && service.resendLast()) {
                    ((TextView) findViewById(R.id.ack_status)).setText("Resending…");
                    findViewById(R.id.resend).setVisibility(View.GONE);
                    findViewById(R.id.retry_later).setVisibility(View.GONE);
                    findViewById(R.id.dismiss).setVisibility(View.GONE);
                }
            }
        });
        findViewById(R.id.retry_later).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                askRetryLater();
            }
        });
        findViewById(R.id.dismiss).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (service != null) service.dismissResend();
                hideAckBar();
            }
        });

        ptt.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        pttPressed();
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        pttReleased();
                        return true;
                }
                return false;
            }
        });

        addConferencePart();
        confBar = ConferenceBar.attach(this, 4);
        privBar = PrivateCallBar.attach(this, 4);
        onJoinState("Not on a channel", false);
        renderSlots();
        firstStartWizard();
        if (prefs.setupDone()) showPermissionsOnce(); // phones set up before the permissions screen existed
    }

    /** Join or leave asked for on the Channels page (done here: permissions, PIN, re-join logic). */
    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (i.getBooleanExtra(EXTRA_SHOW_MENU, false)) { // Menu key in TV mode
            showMenuList();
            return;
        }
        if (i.getBooleanExtra(EXTRA_SHOW_SHORTCUTS, false)) { // the full map's Shortcuts icon
            i.removeExtra(EXTRA_SHOW_SHORTCUTS);
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    showShortcuts();
                }
            }, 300);
            return;
        }
        String action = i.getStringExtra(ChannelsActivity.EXTRA_ACTION);
        if (action != null) handleChannelAction(action, i.getIntExtra(ChannelsActivity.EXTRA_SLOT, slot));
    }

    /** Simple modes have no Channels page, so when off a channel this button gets back on it. */
    private boolean talkHere() {
        return prefs.simple() && !joined && prefs.channel(slot).length() > 0;
    }

    private void renderJoinButton() {
        if (talkHere()) join.setText("Talk here");
        else join.setText(R.string.channels_button);
    }

    /** Join (switch to) or leave a channel, asked for on the Channels page or the commander panel. */
    private String pendingAction;
    private int pendingSlot;

    private void handleChannelAction(String action, int s) {
        if (service == null) {
            // Brought back from another screen or app: the radio service is still being bound,
            // so do it once it is (otherwise only the label changed and Leave did nothing).
            pendingAction = action;
            pendingSlot = s;
            return;
        }
        if (ChannelsActivity.LEAVE.equals(action)) {
            leaveChannel();
        } else if (ChannelsActivity.JOIN.equals(action)) {
            if (s != slot) {
                // Switching while on air re-joins on the new channel (the old one is left, or watched).
                boolean was = joined;
                selectSlot(s);
                if (!was) requestJoin();
            } else if (!joined) {
                requestJoin();
            }
        }
    }

    private void leaveChannel() {
        joinedWith = null;
        prefs.setWasOnAir(false); // left on purpose: do not rejoin at the next start
        if (service != null) {
            service.setRapidShare(false);
            service.leave();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("joinedWith", joinedWith);
    }

    private View.OnClickListener open(final Class<?> screen) {
        return new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, screen));
            }
        };
    }

    @Override
    protected void onStart() {
        super.onStart();
        // Back after more than a minute away (re-opened, not just back from another screen): centre on me again.
        if (stoppedAt > 0 && System.currentTimeMillis() - stoppedAt > 60000) centredOnMe = false;
        bindService(new Intent(this, RadioService.class), conn, Context.BIND_AUTO_CREATE);
        handler.post(rosterTick);
    }

    @Override
    protected void onResume() {
        super.onResume();
        BrowserScreen.sync(this); // a setup QR code may have ticked the Browser screen
        RadioService.appSeen(this);
        meshBannerUi.removeCallbacks(meshBannerTick);
        meshBannerUi.post(meshBannerTick);
        handler.removeCallbacks(confTick);
        handler.post(confTick);
        if (MeshRadio.iconOn()) MeshRadio.ensure(this); // a remembered node login: the title bar signal icon
        anchorWatch = AnchorButton.watch(this);
        screenTimeoutHint();
        if (wantMapHome() != mapHome || (wantMapHome() && commander()) != builtCommander
                || (prefs.conferenceOn() && !prefs.walkie()) != builtConference) {
            recreate(); // the role or home screen changed in Settings: the new layout at once, no restart
            return;
        }
        invalidateOptionsMenu();
        refreshTvBar();
        RadioService.locationAsk = homeLocationAsk;
        TrackShare.asker = trackAsker;
        TrackShare.changed = trackRefresh;
        if (homePad != null) homePad.setVisibility(org.communitycomms.app.geo.MapPad.shown(this) ? View.VISIBLE : View.GONE);
        askBlackScreenOnce();
        RadioService.missedListener = commander() ? missedOffer : null;
        if (wantMapHome() != mapHome) {
            recreate(); // home screen style changed in Settings
            return;
        }
        if (PowerMode.letScreenSleep() && !ScreenAwake.on()) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        View black = findViewById(R.id.black_screen);
        if (black != null) black.setVisibility(prefs.blackScreenButton() ? View.VISIBLE : View.GONE);
        showBlackDot();
        View reports = findViewById(R.id.reports);
        boolean canReport = prefs.reportCode().length() > 0 && prefs.menuOn("report");
        if (reports != null) reports.setVisibility(prefs.simple() && !canReport ? View.GONE : View.VISIBLE); // simple modes: no reports
        if (reports instanceof Button && canReport) ((Button) reports).setText("Report to leaders");
        View chal = findViewById(R.id.challenge_btn);
        if (chal != null) chal.setVisibility(prefs.appMode() == Prefs.MODE_ADVANCED ? View.VISIBLE : View.GONE);
        restartBlackTimer();
        offerOpenManet();
        // Intercom mode: the intercom screen sits on top; this screen keeps running the radio.
        if (prefs.appMode() == Prefs.MODE_INTERCOM && !IntercomActivity.showFullRadio && prefs.setupDone()) {
            // Always on the private (intercom) channel, joined whatever "rejoin on start" says.
            if (slot != Prefs.SLOT_A) selectSlot(Prefs.SLOT_A);
            if ((service == null || (service.engine() == null && service.compat() == null))
                    && prefs.channel(Prefs.SLOT_A).length() > 0) requestJoin();
            startActivity(new Intent(this, IntercomActivity.class));
        }
        // Walkie mode: its one page sits on top and keeps its one channel on air; this screen stays underneath.
        if (prefs.walkie() && prefs.setupDone() && !walkieHeld()) {
            int ws = prefs.walkieSlot();
            if (slot != ws) selectSlot(ws);
            startActivity(new Intent(this, WalkieActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
        }
        if (contactsPanel != null) {
            contactsPanel.start();
            channelsPanel.start();
        }
        if (homeMap != null) {
            tilePrompt.resume();
            myPos.start();
            refreshHomeMap();
        }
        renderLock();
        renderQuick(); // the profile may have changed in Settings
        renderCommanderPoints();
        renderSlots();
        rejoinIfSettingsChanged();
        renderJoinButton();
        offerMapHomeOnce();
        UpdateCheck.checkIfDue(this, new Runnable() { // at most every 6 hours: a dot on Shortcuts when an update is out
            @Override
            public void run() {
                invalidateOptionsMenu();
                renderShare();
            }
        });
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing()) offerRoleSetupOnce();
            }
        }, 1500);
        if (joinWhenBack) {
            joinWhenBack = false; // first start chose Public: join once the permissions screen is done
            requestJoin();
        }
    }

    // ---- commander: every map point of the profile, and broadcast to several teams ----

    /** Two per row: the profile's map points plus extra ones of the same kind (QuickProfiles.commanderItems). */
    private void renderCommanderPoints() {
        LinearLayout box = (LinearLayout) findViewById(R.id.commander_points);
        if (box == null) return;
        box.removeAllViews();
        final List<org.communitycomms.app.geo.QuickProfiles.Item> items =
                new org.communitycomms.app.geo.QuickProfiles(this).commanderItems();
        for (int i = 0; i < items.size(); i += 2) {
            List<Button> row = new ArrayList<Button>();
            for (int j = i; j < Math.min(i + 2, items.size()); j++) {
                final org.communitycomms.app.geo.QuickProfiles.Item it = items.get(j);
                Button b = new Button(this);
                b.setText(it.label + (it.atMapCentre ? " (at +)" : ""));
                b.setTextSize(13);
                b.setAllCaps(false);
                b.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        markWith(it);
                    }
                });
                row.add(b);
            }
            box.addView(FilesActivity.row(row.toArray(new Button[0])));
        }
    }

    /** Same as a quick map point button, for any item (at my position, or the map's +). */
    private void markWith(org.communitycomms.app.geo.QuickProfiles.Item it) {
        if (it.atMapCentre && homeMap != null) {
            sendQuick(it, homeMap.centerLat(), homeMap.centerLon());
            return;
        }
        for (int i = 0; i < quickItems.size(); i++) {
            if (quickItems.get(i).label.equals(it.label)) {
                quickPoi(i);
                return;
            }
        }
        quickItems.add(it); // an extra commander item: reuse the same GPS path
        quickPoi(quickItems.size() - 1);
    }

    /** Broadcast: talking (and a message) also goes to the ticked listened channels (teams). */
    private void chooseBroadcast() {
        if (service == null || service.engine() == null) {
            Toast.makeText(this, "Join a channel first", Toast.LENGTH_SHORT).show();
            return;
        }
        final List<Integer> slots = service.watchingSlots();
        if (slots.isEmpty()) {
            Toast.makeText(this, "Listen to other channels first (Channels > Dual watch > Listen)", Toast.LENGTH_LONG).show();
            return;
        }
        java.util.Set<Integer> on = service.broadcastSlots();
        final String[] names = new String[slots.size()];
        final boolean[] ticked = new boolean[slots.size()];
        for (int i = 0; i < names.length; i++) {
            names[i] = "Team " + Prefs.letter(slots.get(i));
            ticked[i] = on.contains(slots.get(i));
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Broadcast: also send to (plus " + label(slot) + ")")
                .setMultiChoiceItems(names, ticked, new android.content.DialogInterface.OnMultiChoiceClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which, boolean isChecked) {
                        ticked[which] = isChecked;
                    }
                })
                .setPositiveButton("Talk to these", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        java.util.Set<Integer> chosen = new java.util.TreeSet<Integer>();
                        for (int i = 0; i < ticked.length; i++) if (ticked[i]) chosen.add(slots.get(i));
                        service.setBroadcast(chosen);
                        renderBroadcast();
                    }
                })
                .setNeutralButton("Message these…", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        List<Integer> to = new ArrayList<Integer>();
                        to.add(slot);
                        for (int i = 0; i < ticked.length; i++) if (ticked[i]) to.add(slots.get(i));
                        messageTeams(MainActivity.this, to);
                    }
                })
                .setNegativeButton("Stop broadcast", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        service.setBroadcast(new java.util.TreeSet<Integer>());
                        renderBroadcast();
                    }
                })
                .show();
    }

    private void renderBroadcast() {
        Button b = (Button) findViewById(R.id.broadcast);
        if (b == null) return;
        java.util.Set<Integer> on = service == null ? new java.util.TreeSet<Integer>() : service.broadcastSlots();
        if (on.isEmpty()) {
            b.setText(R.string.broadcast_button);
            b.getBackground().mutate().clearColorFilter();
        } else {
            StringBuilder sb = new StringBuilder("To ").append(Prefs.letter(slot));
            for (int s : on) sb.append('+').append(Prefs.letter(s));
            b.setText(sb);
            b.getBackground().mutate().setColorFilter(0xffc62828, android.graphics.PorterDuff.Mode.SRC_ATOP);
        }
    }

    /** One text to everyone on each of these channels (teams). Also used from Contacts. */
    static void messageTeams(final Activity a, final List<Integer> slots) {
        final EditText e = new EditText(a);
        e.setMinLines(2);
        StringBuilder to = new StringBuilder();
        for (int s : slots) to.append(to.length() == 0 ? "" : ", ").append(Prefs.letter(s));
        int p = (int) (16 * a.getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(a);
        box.setPadding(p, p / 2, p, 0);
        box.addView(e, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        new android.app.AlertDialog.Builder(a)
                .setTitle("Message team " + to)
                .setView(box)
                .setPositiveButton("Send", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        String text = e.getText().toString().trim();
                        RadioService rs = RadioService.instance();
                        if (text.length() == 0 || rs == null) return;
                        int sent = 0;
                        for (int s : slots) if (rs.sendTextTo(s, text)) sent++;
                        Toast.makeText(a, sent == slots.size() ? "Sent" : "Sent to " + sent + " of " + slots.size()
                                + " (only channels you talk or listen on)", Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    // ---- cast the screen to a TV (Android's own screen casting: no extra library, nothing in the background) ----

    /** Opens the phone's Cast screen list (Google TV, Chromecast, smart TVs); this app's screen then shows on the TV. */
    static void castScreen(final android.app.Activity a) {
        final android.content.SharedPreferences sp = a.getSharedPreferences("settings", MODE_PRIVATE);
        final android.widget.CheckBox auto = new android.widget.CheckBox(a);
        auto.setText("Stop casting after 1 hour without using the app");
        auto.setChecked(sp.getBoolean("castAutoOff", false)); // off by default: nothing is sent unless actually casting
        int pad = (int) (16 * a.getResources().getDisplayMetrics().density);
        auto.setPadding(auto.getPaddingLeft(), pad / 2, pad, 0);
        android.widget.LinearLayout box = new android.widget.LinearLayout(a);
        box.setPadding(pad, 0, pad, 0);
        box.addView(auto);
        new android.app.AlertDialog.Builder(a).setTitle("Cast screen to TV").setView(box)
                .setMessage("Shows this phone's screen on a Google TV, Chromecast or smart TV on the same WiFi, using the phone's own "
                        + "Cast screen (some phones call it Smart View or Screen mirroring).\n\nWhile casting, the phone sends a "
                        + "continuous video stream over the WiFi, which uses the network and battery and can slow the radio on a busy "
                        + "network: stop casting when done (Cast screen > Disconnect). Nothing is sent while not casting.\n\n"
                        + "A Google TV can also run this app itself in TV mode (map and chat on the big screen).")
                .setPositiveButton("Choose a TV", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        sp.edit().putBoolean("castAutoOff", auto.isChecked()).commit();
                        CastWatch.touched();
                        String[] actions = {"android.settings.CAST_SETTINGS", "android.settings.WIFI_DISPLAY_SETTINGS"};
                        for (String act : actions) {
                            try {
                                a.startActivity(new android.content.Intent(act));
                                return;
                            } catch (android.content.ActivityNotFoundException ignored) {
                            }
                        }
                        Toast.makeText(a, "This phone has no Cast screen setting: try the Cast, Smart View or Screen mirroring tile in the "
                                + "quick settings (swipe down from the top)", Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    /** Opened into the full map or TV mode once this time the app started. */
    private static boolean startRouted;

    // ---- hide / show the title bar (more room for the map and buttons) ----

    /** ▲ in the title bar hides it; a small ▼ in the top corner brings it back (and the menu with it). */
    private android.widget.ImageButton tvShortcuts, tvBlack;

    /** The TV title bar buttons (see setUpTitleToggle). */
    private View tvBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        tvShortcuts = tvButton(bar, "Shortcuts", new Runnable() {
            @Override
            public void run() {
                showShortcuts();
            }
        });
        tvBlack = tvButton(bar, "Black screen", new Runnable() {
            @Override
            public void run() {
                if (LightDiscipline.legacyBlackout(MainActivity.this))
                    Toast.makeText(MainActivity.this, "Double-tap to wake", Toast.LENGTH_SHORT).show();
                LightDiscipline.blackout(MainActivity.this);
            }
        });
        android.widget.ImageButton menu = tvButton(bar, "Menu", new Runnable() {
            @Override
            public void run() {
                showMenuList();
            }
        });
        // ⋮ (three dots), drawn so it looks the same on every TV
        float d = getResources().getDisplayMetrics().density;
        int s = (int) (32 * d);
        android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(s, s, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(bm);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xffffffff);
        for (int i = 0; i < 3; i++) c.drawCircle(s / 2f, s * (0.2f + 0.3f * i), s * 0.09f, p);
        menu.setImageDrawable(new android.graphics.drawable.BitmapDrawable(getResources(), bm));
        refreshTvBar();
        // Android fences the title bar off from the arrow keys on devices that report a touchscreen (many TVs and
        // TV boxes do): open the fence so Up from the screen reaches these buttons and Down comes back.
        openFocusFence(bar);
        return bar;
    }

    /** Lets the D-pad reach a title bar custom view on devices that report a touchscreen (many TVs). */
    static void openFocusFence(View bar) {
        bar.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                if (Build.VERSION.SDK_INT < 21) return;
                for (android.view.ViewParent p = v.getParent(); p instanceof android.view.ViewGroup; p = p.getParent()) {
                    android.view.ViewGroup g = (android.view.ViewGroup) p;
                    g.setTouchscreenBlocksFocus(false);
                    if (Build.VERSION.SDK_INT >= 26) g.setKeyboardNavigationCluster(false);
                }
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
            }
        });
    }

    private android.widget.ImageButton tvButton(LinearLayout bar, String name, final Runnable tap) {
        float d = getResources().getDisplayMetrics().density;
        android.widget.ImageButton b = new android.widget.ImageButton(this);
        b.setContentDescription(name);
        b.setFocusable(true);
        b.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
        b.setBackgroundDrawable(RoleDefaults.focusRow(this, 0));
        int p = (int) (8 * d);
        b.setPadding(p, p, p, p);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tap.run();
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams((int) (56 * d), (int) (48 * d));
        lp.setMargins((int) (4 * d), 0, (int) (4 * d), 0);
        bar.addView(b, lp);
        return b;
    }

    /** The red dots on the TV title bar icons (update available, black screen not set up). */
    private void refreshTvBar() {
        if (tvShortcuts == null) return;
        tvShortcuts.setImageDrawable(shortcutsIcon(shortcutsDot()));
        tvBlack.setImageDrawable(blackIcon(blackDot()));
        boolean home = prefs.appMode() != Prefs.MODE_INTERCOM;
        tvShortcuts.setVisibility(home ? View.VISIBLE : View.GONE);
        tvBlack.setVisibility(home && prefs.blackScreenButton() ? View.VISIBLE : View.GONE);
    }

    private void setUpTitleToggle() {
        final android.app.ActionBar ab = getActionBar();
        if (ab == null) return;
        float d = getResources().getDisplayMetrics().density;
        Button up = new Button(this);
        up.setText("▲");
        up.setTextSize(20);
        up.setBackgroundColor(0);
        up.setTextColor(0xfff0c75e);
        up.setContentDescription("Hide the title bar");
        if (needMenuButton()) {
            // Android TV does not build the title bar menu (no icons, no ⋮), so on a TV the title bar gets its own
            // buttons: Shortcuts, Black screen and ⋮ Menu (the whole list: Settings, Exit…), all reachable with the
            // remote's arrows. The bar always shows there, so ▲ (hide it) is left out.
            ab.setCustomView(tvBar(), new android.app.ActionBar.LayoutParams(android.app.ActionBar.LayoutParams.WRAP_CONTENT,
                    android.app.ActionBar.LayoutParams.MATCH_PARENT, android.view.Gravity.END | android.view.Gravity.CENTER_VERTICAL));
        } else
        ab.setCustomView(up, new android.app.ActionBar.LayoutParams((int) (48 * d),
                android.app.ActionBar.LayoutParams.MATCH_PARENT, android.view.Gravity.END | android.view.Gravity.CENTER_VERTICAL));
        ab.setDisplayShowCustomEnabled(true);
        final Button down = new Button(this);
        down.setText("▼");
        down.setTextColor(0xfff0c75e);
        down.setContentDescription("Show the title bar");
        down.setMinHeight(0);
        down.setMinWidth(0);
        down.setPadding(0, 0, 0, 0);
        down.setTextSize(16);
        down.setBackgroundColor(0xff1f3d2b);
        // A thin strip above the screen's own content, so it covers no button.
        final int strip = (int) (22 * d);
        android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams((int) (96 * d), strip,
                android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL);
        final android.widget.FrameLayout content = (android.widget.FrameLayout) findViewById(android.R.id.content);
        final int origTop = content.getChildAt(0).getPaddingTop();
        content.addView(down, lp);
        final android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
        final Runnable apply = new Runnable() {
            @Override
            public void run() {
                // On a TV the title bar (with its menu and TV mode) always shows: a remote cannot reach ▼.
                boolean hidden = sp.getBoolean("titleHidden", false) && !TvActivity.isTv(MainActivity.this);
                if (hidden) ab.hide();
                else ab.show();
                down.setVisibility(hidden ? View.VISIBLE : View.GONE);
                View screen = content.getChildAt(0); // the layout set by setContentView
                if (screen != down) screen.setPadding(screen.getPaddingLeft(), hidden ? strip : origTop,
                        screen.getPaddingRight(), screen.getPaddingBottom());
            }
        };
        up.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sp.edit().putBoolean("titleHidden", true).commit();
                apply.run();
            }
        });
        down.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sp.edit().putBoolean("titleHidden", false).commit();
                apply.run();
            }
        });
        apply.run();
    }

    // ---- tablet commander view: map plus a Contacts / Channels side panel ----

    private ContactsPanel contactsPanel;
    private ChannelsPanel channelsPanel;

    /** A tablet in landscape is always the commander view (map home with the side panel). */
    private boolean builtCommander;

    private boolean commander() {
        android.content.res.Configuration c = getResources().getConfiguration();
        if (Build.VERSION.SDK_INT < 13 || c.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE) return false;
        // Tablets in landscape; also a wide landscape screen (a TV) set to the commander view: on by default for the
        // Commander role, and one step of the home view switch (map, buttons, commander).
        return c.smallestScreenWidthDp >= 600 || (wideLandscape() && getSharedPreferences("settings", MODE_PRIVATE)
                .getBoolean("homeCommander", Prefs.ROLE_COMMANDER.equals(prefs.role())));
    }

    /** Landscape, 960 dp wide or more, but not a tablet (tablets in landscape are always the commander view). */
    private boolean wideLandscape() {
        android.content.res.Configuration c = getResources().getConfiguration();
        return Build.VERSION.SDK_INT >= 13 && c.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                && c.screenWidthDp >= 960 && c.smallestScreenWidthDp < 600;
    }

    private boolean wantMapHome() {
        return prefs.homeMap() || commander();
    }

    private void setUpCommander() {
        final android.widget.FrameLayout holder = (android.widget.FrameLayout) findViewById(R.id.side_holder);
        contactsPanel = new ContactsPanel(this);
        channelsPanel = new ChannelsPanel(this, new ChannelsPanel.Host() {
            @Override
            public void channelAction(String action, int s) {
                handleChannelAction(action, s);
            }

            @Override
            public void channelsChanged() {
                renderSlots(); // eyes, names
                rejoinIfSettingsChanged(); // listening, swaps: applied straight away
            }
        });
        final android.widget.ScrollView channelsScroll = new android.widget.ScrollView(this);
        channelsScroll.addView(channelsPanel.view());
        final Button tabContacts = (Button) findViewById(R.id.tab_contacts), tabChannels = (Button) findViewById(R.id.tab_channels);
        View.OnClickListener tabs = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean channels = v == tabChannels;
                holder.removeAllViews();
                holder.addView(channels ? channelsScroll : contactsPanel.view());
                tabChannels.setTextColor(channels ? 0xfff0c75e : 0xffffffff);
                tabContacts.setTextColor(channels ? 0xffffffff : 0xfff0c75e);
                getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("commanderChannels", channels).commit();
            }
        };
        tabContacts.setOnClickListener(tabs);
        tabChannels.setOnClickListener(tabs);
        findViewById(R.id.broadcast).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                chooseBroadcast();
            }
        });
        renderCommanderPoints();
        final View side = findViewById(R.id.side_panel);
        final Button toggle = (Button) findViewById(R.id.side_toggle);
        final android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
        final Runnable showSide = new Runnable() {
            @Override
            public void run() {
                boolean hidden = sp.getBoolean("commanderSideHidden", false);
                side.setVisibility(hidden ? View.GONE : View.VISIBLE);
                toggle.setText(hidden ? "▶" : "◀");
            }
        };
        toggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sp.edit().putBoolean("commanderSideHidden", !sp.getBoolean("commanderSideHidden", false)).commit();
                showSide.run();
            }
        });
        showSide.run();
        setUpRightFold(sp);
        tabs.onClick(getSharedPreferences("settings", MODE_PRIVATE).getBoolean("commanderChannels", false) ? tabChannels : tabContacts);
    }

    private Button miniPtt;

    /**
     * Commander view: ▶ slides the right-hand buttons away for the biggest map; a small PTT and a
     * "+ POI" (at the map's +) then float on the map. ◀ brings the buttons back.
     */
    private void setUpRightFold(final android.content.SharedPreferences sp) {
        final View right = findViewById(R.id.right_panel);
        final Button toggle = (Button) findViewById(R.id.right_toggle);
        android.widget.FrameLayout holder = (android.widget.FrameLayout) findViewById(R.id.map_holder);
        if (right == null || toggle == null || holder == null) return;
        float d = getResources().getDisplayMetrics().density;
        final LinearLayout mini = new LinearLayout(this);
        mini.setOrientation(LinearLayout.VERTICAL);
        miniPtt = new Button(this);
        miniPtt.setText("PTT");
        miniPtt.setTextColor(0xffffffff);
        miniPtt.setTextSize(18);
        miniPtt.setTypeface(null, android.graphics.Typeface.BOLD);
        miniPtt.setBackgroundResource(R.drawable.ptt_background);
        miniPtt.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        pttPressed();
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        pttReleased();
                        return true;
                }
                return false;
            }
        });
        Button addPoi = new Button(this);
        addPoi.setText("+ POI");
        addPoi.setAllCaps(false);
        addPoi.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (homeMap != null) poiHere(homeMap.centerLat(), homeMap.centerLon());
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams((int) (96 * d), (int) (72 * d));
        mini.addView(addPoi, new LinearLayout.LayoutParams((int) (96 * d), (int) (48 * d)));
        lp.topMargin = (int) (6 * d);
        mini.addView(miniPtt, lp);
        android.widget.FrameLayout.LayoutParams fl = new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.BOTTOM | android.view.Gravity.RIGHT);
        fl.setMargins(0, 0, (int) (8 * d), (int) (8 * d));
        holder.addView(mini, fl);
        final Runnable apply = new Runnable() {
            @Override
            public void run() {
                boolean hidden = sp.getBoolean("commanderRightHidden", false);
                right.setVisibility(hidden ? View.GONE : View.VISIBLE);
                mini.setVisibility(hidden ? View.VISIBLE : View.GONE);
                toggle.setText(hidden ? "◀" : "▶");
            }
        };
        toggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sp.edit().putBoolean("commanderRightHidden", !sp.getBoolean("commanderRightHidden", false)).commit();
                apply.run();
            }
        });
        apply.run();
    }

    private android.content.BroadcastReceiver anchorWatch;

    @Override
    protected void onPause() {
        meshBannerUi.removeCallbacks(meshBannerTick);
        handler.removeCallbacks(confTick);
        AnchorButton.unwatch(this, anchorWatch);
        anchorWatch = null;
        if (RadioService.locationAsk == homeLocationAsk) RadioService.locationAsk = null;
        if (TrackShare.asker == trackAsker) TrackShare.asker = null;
        if (TrackShare.changed == trackRefresh) TrackShare.changed = null;
        if (RadioService.missedListener == missedOffer) RadioService.missedListener = null;
        blackTimer.removeCallbacks(goBlack);
        if (contactsPanel != null) {
            contactsPanel.stop();
            channelsPanel.stop();
        }
        if (homeMap != null) {
            tilePrompt.pause();
            myPos.stop();
            new org.communitycomms.app.geo.MapPrefs(this).saveView(homeMap.centerLat(), homeMap.centerLon(), homeMap.zoom());
        }
        super.onPause();
    }

    // ---- map home screen ----

    private boolean mapHome;
    /** Centred on my position since the app was opened (reset after a long time in the background). */
    private boolean centredOnMe;
    private long stoppedAt;
    private org.communitycomms.app.geo.TileMapView homeMap;
    /** Map controls over the home map (shown when switched on in the full map). */
    private View homePad;
    private org.communitycomms.app.geo.OnlineTilePrompt tilePrompt;
    private org.communitycomms.app.geo.MyPosition myPos;
    private int mapTicks;
    private final java.util.Map<String, android.graphics.Bitmap> thumbs = new java.util.HashMap<String, android.graphics.Bitmap>();

    private void setUpHomeMap() {
        homeMap = new org.communitycomms.app.geo.TileMapView(this, null);
        android.widget.FrameLayout mapHolder = (android.widget.FrameLayout) findViewById(R.id.map_holder);
        mapHolder.addView(homeMap, 0); // under the buttons already over the map
        // Map controls (arrows, zoom, centre on me) for a TV remote, a mouse or gloves.
        homePad = org.communitycomms.app.geo.MapPad.attach(mapHolder, homeMap, new Runnable() {
            @Override
            public void run() {
                android.location.Location me = myPos == null ? null : myPos.location();
                if (me != null) homeMap.center(me.getLatitude(), me.getLongitude(), Math.max(homeMap.zoom(), 14));
                else Toast.makeText(MainActivity.this, "No position yet", Toast.LENGTH_SHORT).show();
            }
        }, android.view.Gravity.BOTTOM | android.view.Gravity.LEFT);
        org.communitycomms.app.geo.MapPrefs mp = new org.communitycomms.app.geo.MapPrefs(this);
        homeMap.center(mp.centerLat(), mp.centerLon(), mp.zoom());
        tilePrompt = new org.communitycomms.app.geo.OnlineTilePrompt(this, homeMap, null);
        myPos = new org.communitycomms.app.geo.MyPosition(this, new org.communitycomms.app.geo.MyPosition.Listener() {
            @Override
            public void onMyPosition(android.location.Location loc, float heading) {
                homeMap.setMe(loc, heading);
                if (loc != null && !centredOnMe) {
                    // App (re)opened: start on where I am, not where the map was left.
                    centredOnMe = true;
                    homeMap.center(loc.getLatitude(), loc.getLongitude(), Math.max(homeMap.zoom(), 14));
                }
            }
        });
        homeMap.setOnMarkerTap(new org.communitycomms.app.geo.TileMapView.OnMarkerTap() {
            @Override
            public void onMarkerTap(org.communitycomms.app.geo.TileMapView.Marker m) {
                Intent i = new Intent(MainActivity.this, MapActivity.class); // details, edit, remove
                if (m.tag instanceof org.communitycomms.app.geo.Poi) {
                    i.putExtra(MapActivity.EXTRA_POI, ((org.communitycomms.app.geo.Poi) m.tag).id);
                }
                startActivity(i);
            }
        });
        homeMap.setOnLongPress(new org.communitycomms.app.geo.TileMapView.OnLongPress() {
            @Override
            public void onLongPress(final double lat, final double lon) {
                poiHere(lat, lon);
            }
        });
    }

    /** Long-press on the home map: pick what it is, and it goes out at that spot for an hour. */
    private void poiHere(final double lat, final double lon) {
        final String[] names = org.communitycomms.app.geo.Poi.ICON_NAMES;
        IconPicker.pick(this, "Map point at " + org.communitycomms.app.geo.Geo.latLon(lat, lon), new IconPicker.Picked() {
                    @Override
                    public void onPicked(int which) {
                        String me = prefs.callsign().length() == 0 ? "?" : prefs.callsign();
                        org.communitycomms.app.geo.Poi p = org.communitycomms.app.geo.Poi.create(lat, lon, which,
                                names[which].replace("(", "").replace(")", ""), 3600000L, me);
                        boolean sent = service != null && service.sendPoi(p);
                        Toast.makeText(MainActivity.this, sent ? "Sent map point: " + names[which]
                                : "Saved on this phone. Join a channel to share it.", Toast.LENGTH_SHORT).show();
                        refreshHomeMap();
                    }
                });
    }

    private void refreshHomeMap() {
        if (homeMap == null) return;
        homeMap.setMarkers(MapActivity.markers(this, myPos == null ? null : myPos.location(), thumbs));
        homeMap.setTracks(TrackUi.lines()); // my path, and the paths shown with Contacts' Track buttons
        if (myPos != null) homeMap.setMeProblem(myPos.problem());
    }

    private final TrackShare.Asker trackAsker = new TrackShare.Asker() {
        @Override
        public void askForTrack(String from) {
            TrackUi.answerRequest(MainActivity.this, from);
        }
    };
    private final Runnable trackRefresh = new Runnable() {
        @Override
        public void run() {
            if (homeMap != null) homeMap.setTracks(TrackUi.lines());
        }
    };

    @Override
    protected void onStop() {
        stoppedAt = System.currentTimeMillis();
        handler.removeCallbacks(rosterTick);
        if (service != null) service.clearUi(this); // a new copy of this screen may already be showing
        unbindService(conn);
        service = null;
        super.onStop();
    }

    // ---- lock ----

    private void renderLock() {
        boolean l = prefs.locked();
        lock.setText(l ? (mapHome ? R.string.locked_short : R.string.locked) : R.string.lock);
        lock.setTextColor(l ? 0xffffb74d : 0xffffffff);
        for (int id : SLOT_IDS) findViewById(id).setEnabled(!l);
        join.setEnabled(!l);
        invalidateOptionsMenu();
    }

    private boolean blockedByLock() {
        if (!prefs.locked()) return false;
        Toast.makeText(this, "Locked: hold the lock button to unlock", Toast.LENGTH_SHORT).show();
        return true;
    }

    // ---- quick map points ----

    private static final int[] QUICK_IDS = {R.id.quick_1, R.id.quick_2, R.id.quick_3, R.id.quick_4};
    private static final int[] QUICK_IDS_8 = {R.id.quick_1, R.id.quick_2, R.id.quick_3, R.id.quick_4,
            R.id.quick_5, R.id.quick_6, R.id.quick_7, R.id.quick_8};
    private static final int QUICK_MORE = -2;
    private int pendingQuick = -1;
    /** Items of the quick map point profile in use (Settings > Quick map points). */
    private List<org.communitycomms.app.geo.QuickProfiles.Item> quickItems = new ArrayList<org.communitycomms.app.geo.QuickProfiles.Item>();

    /**
     * Radio home: up to 4 buttons (3 + "More…" when the profile has more). Map home has room for
     * one: "Mark…", which lists the whole profile.
     */
    private void renderQuick() {
        quickItems = new org.communitycomms.app.geo.QuickProfiles(this).items();
        // Simple modes get a second row: up to 8 buttons on the radio home.
        // The rest of the shortcuts are on the Shortcuts page now, so one row of four (picked there).
        View row2 = findViewById(R.id.quick_row2);
        boolean two = false;
        if (row2 != null) row2.setVisibility(View.GONE);
        TextView ql = (TextView) findViewById(R.id.quick_label);
        if (ql != null) ql.setText(prefs.simple() ? "Quick buttons" : builtCommander
                ? "Quick map point at the X (at me when the map is centred on me)" : getString(R.string.quick_poi));
        if (!mapHome) {
            List<Integer> pick = homeQuick();
            for (int i = 0; i < QUICK_IDS.length; i++) {
                Button b = (Button) findViewById(QUICK_IDS[i]);
                final int q = i < pick.size() ? pick.get(i) : -1;
                b.setVisibility(q < 0 ? View.INVISIBLE : View.VISIBLE);
                boolean sharing = q >= 0 && quickItems.get(q).kind == org.communitycomms.app.geo.QuickProfiles.KIND_SHARE
                        && service != null && (service.rapidShareLeftMs() > 0 || service.takSharing());
                b.setText(sharing ? "Stop sharing" : q >= 0 ? quickItems.get(q).label : "");
                b.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (q >= 0) quickPoi(q);
                    }
                });
            }
            return;
        }
        int[] ids = two ? QUICK_IDS_8 : QUICK_IDS;
        boolean more = mapHome || quickItems.size() > ids.length;
        int direct = mapHome ? 0 : (more ? ids.length - 1 : quickItems.size());
        for (int i = 0; i < ids.length; i++) {
            Button b = (Button) findViewById(ids[i]);
            final int q = i < direct ? i : (i == direct && more ? QUICK_MORE : -1);
            b.setVisibility(q == -1 ? (mapHome ? View.GONE : View.INVISIBLE) : View.VISIBLE);
            boolean sharing = q >= 0 && quickItems.get(q).kind == org.communitycomms.app.geo.QuickProfiles.KIND_SHARE
                    && service != null && (service.rapidShareLeftMs() > 0 || service.takSharing());
            b.setText(q == QUICK_MORE ? (mapHome ? "Mark…" : "More…") : sharing ? "Stop sharing" : q >= 0 ? quickItems.get(q).label : "");
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (q == QUICK_MORE) pickQuick();
                    else if (q >= 0) quickPoi(q);
                }
            });
        }
    }

    /** The whole profile as a list with icons; the button underneath switches profile. */
    private void pickQuick() {
        final org.communitycomms.app.geo.QuickProfiles qp = new org.communitycomms.app.geo.QuickProfiles(this);
        final float d = getResources().getDisplayMetrics().density;
        android.widget.BaseAdapter a = new android.widget.BaseAdapter() {
            @Override
            public int getCount() {
                return quickItems.size();
            }

            @Override
            public Object getItem(int i) {
                return quickItems.get(i);
            }

            @Override
            public long getItemId(int i) {
                return i;
            }

            @Override
            public View getView(int pos, View convert, android.view.ViewGroup parent) {
                final org.communitycomms.app.geo.QuickProfiles.Item it = quickItems.get(pos);
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                row.setPadding((int) (12 * d), (int) (6 * d), (int) (8 * d), (int) (6 * d));
                View pic = new View(MainActivity.this) {
                    @Override
                    protected void onDraw(android.graphics.Canvas c) {
                        if (it.kind != org.communitycomms.app.geo.QuickProfiles.KIND_POINT) return; // not a map point
                        org.communitycomms.app.geo.PoiIcons.draw(c, it.icon, getWidth() / 2f, getHeight() / 2f, getWidth() * 0.9f);
                    }
                };
                row.addView(pic, new LinearLayout.LayoutParams((int) (36 * d), (int) (36 * d)));
                TextView t = new TextView(MainActivity.this);
                t.setText("  " + it.label + (it.atMapCentre ? "  (at map +)" : "")
                        + (it.kind == org.communitycomms.app.geo.QuickProfiles.KIND_MESSAGE ? "  (message)" : ""));
                t.setTextSize(17);
                row.addView(t);
                return row;
            }
        };
        new android.app.AlertDialog.Builder(this)
                .setTitle("Map point: " + org.communitycomms.app.geo.QuickProfiles.NAMES[qp.profile()])
                .setAdapter(a, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface di, int which) {
                        if (homeMap != null && !quickItems.get(which).atMapCentre
                                && quickItems.get(which).kind == org.communitycomms.app.geo.QuickProfiles.KIND_POINT) askWhere(which);
                        else quickPoi(which);
                    }
                })
                .setNeutralButton("Change profile", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface di, int w) {
                        chooseProfile(MainActivity.this);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** Map home: a mark mostly goes on the map's X, so ask X (the default) or my own position. */
    private void askWhere(final int q) {
        final org.communitycomms.app.geo.QuickProfiles.Item it = quickItems.get(q);
        final String[] where = {"At the X (map centre)", "At me (my GPS position)"};
        final int[] pick = {0};
        new android.app.AlertDialog.Builder(this)
                .setTitle(it.label + ": where?")
                .setSingleChoiceItems(where, 0, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface di, int w) {
                        pick[0] = w;
                    }
                })
                .setPositiveButton("Mark", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface di, int w) {
                        if (pick[0] == 1 || homeMap == null) quickPoi(q);
                        else sendQuick(it, homeMap.centerLat(), homeMap.centerLon());
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** Profile chooser; Custom opens its editor. Also used from Settings. */
    static void chooseProfile(final Activity a) {
        final org.communitycomms.app.geo.QuickProfiles qp = new org.communitycomms.app.geo.QuickProfiles(a);
        new android.app.AlertDialog.Builder(a)
                .setTitle("Quick map point profile")
                .setSingleChoiceItems(org.communitycomms.app.geo.QuickProfiles.listNames(),
                        org.communitycomms.app.geo.QuickProfiles.listIndex(qp.profile()),
                        new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface di, int pos) {
                                int which = org.communitycomms.app.geo.QuickProfiles.LIST_ORDER[pos];
                                qp.setProfile(which);
                                di.dismiss();
                                if (which == org.communitycomms.app.geo.QuickProfiles.CUSTOM) {
                                    a.startActivity(new Intent(a, QuickProfileActivity.class));
                                } else if (a instanceof MainActivity) {
                                    ((MainActivity) a).renderQuick();
                                }
                            }
                        })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** Commander view: the map's X has been moved away from me (more than 30 m), or there is no position of mine. */
    private boolean xPlaced() {
        if (homeMap == null || !builtCommander) return false; // the commander view (phones keep marking at me)
        android.location.Location me = myPos == null ? null : myPos.location();
        if (me == null) return true;
        return org.communitycomms.app.geo.Geo.distanceM(me.getLatitude(), me.getLongitude(),
                homeMap.centerLat(), homeMap.centerLon()) > 30;
    }

    /** One tap: a map point at my GPS position (or the map's centre for "meet me there"). */
    private void quickPoi(final int q) {
        if (q < 0 || q >= quickItems.size()) return;
        final org.communitycomms.app.geo.QuickProfiles.Item it = quickItems.get(q);
        if (it.kind == org.communitycomms.app.geo.QuickProfiles.KIND_MESSAGE) {
            String text = it.noteFor(prefs.callsign().length() == 0 ? "?" : prefs.callsign());
            boolean sent = service != null && service.messages() != null && service.engine() != null
                    && service.messages().sendText(text);
            Toast.makeText(this, sent ? "Sent: " + text : "Join a channel first", Toast.LENGTH_SHORT).show();
            return;
        }
        if (it.kind == org.communitycomms.app.geo.QuickProfiles.KIND_SHARE) {
            toggleShareUntilStopped();
            return;
        }
        if (it.kind == org.communitycomms.app.geo.QuickProfiles.KIND_POINT && !it.atMapCentre && xPlaced()) {
            // Map home / commander view with the X moved off me (or no GPS, like a TV): the point goes on the X.
            sendQuick(it, homeMap.centerLat(), homeMap.centerLon());
            Toast.makeText(this, it.label + ": at the X (centre the map on me first to mark at me)", Toast.LENGTH_SHORT).show();
            return;
        }
        if (it.atMapCentre) {
            double lat, lon;
            if (homeMap != null) {
                lat = homeMap.centerLat();
                lon = homeMap.centerLon();
            } else {
                org.communitycomms.app.geo.MapPrefs mp = new org.communitycomms.app.geo.MapPrefs(this);
                lat = mp.centerLat();
                lon = mp.centerLon();
            }
            sendQuick(it, lat, lon);
            return;
        }
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            pendingQuick = q;
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOCATION);
            return;
        }
        Toast.makeText(this, "Getting a GPS fix…", Toast.LENGTH_SHORT).show();
        org.communitycomms.app.geo.LocationHelper.getFix(this, 15000, new org.communitycomms.app.geo.LocationHelper.Callback() {
            @Override
            public void onFix(android.location.Location l, String problem) {
                if (l == null) {
                    Toast.makeText(MainActivity.this, problem, Toast.LENGTH_LONG).show();
                    return;
                }
                sendQuick(it, l.getLatitude(), l.getLongitude());
            }
        });
    }

    private void sendQuick(org.communitycomms.app.geo.QuickProfiles.Item it, double lat, double lon) {
        String me = prefs.callsign().length() == 0 ? "?" : prefs.callsign();
        String note = it.noteFor(me);
        org.communitycomms.app.geo.Poi p = org.communitycomms.app.geo.Poi.create(lat, lon, it.icon, note, it.lifeMs, me);
        boolean sent = service != null && service.sendPoi(p);
        Toast.makeText(MainActivity.this, sent ? "Sent map point: " + note
                : "Saved on this phone. Join a channel to share it.", Toast.LENGTH_SHORT).show();
        refreshHomeMap();
    }

    // ---- rapid location share ----

    /** Someone on A or B asked everyone to share (automatic accept off): ask here, then share as usual. */
    private final RadioService.LocationAsk homeLocationAsk = new RadioService.LocationAsk() {
        @Override
        public void ask(String from) {
            ShareLocation.answerRequest(MainActivity.this, from, new Runnable() {
                @Override
                public void run() {
                    if (service != null && service.rapidShareLeftMs() > 0) return;
                    toggleRapidShare();
                }
            });
        }
    };

    private void toggleRapidShare() {
        if (ShareLocation.omTak(this)) return; // OM/TAK: to TAK, after asking
        if (service == null || service.engine() == null) {
            Toast.makeText(this, "Join a channel first", Toast.LENGTH_SHORT).show();
            return;
        }
        if (service.rapidShareLeftMs() > 0) {
            askShareMode();
            return;
        } else if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            pendingQuick = SHARE_AFTER_PERMISSION;
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOCATION);
            return;
        } else if (org.communitycomms.app.geo.FakeGps.enabled(this) && !fakeAsked) {
            askFakeBeforeShare();
            return;
        } else {
            fakeAsked = false;
            service.setRapidShare(true);
            Toast.makeText(this, "Sharing your location every 30 s for 30 minutes", Toast.LENGTH_SHORT).show();
        }
        renderShare();
    }

    private boolean fakeAsked;

    /** Share location while Fake GPS is on: keep the made-up spot, or share the real one (obscured or exact). */
    private void askFakeBeforeShare() {
        new android.app.AlertDialog.Builder(this)
                .setTitle("Fake GPS is on")
                .setMessage("Others would see a made-up spot near " + org.communitycomms.app.geo.FakeGps.centre(this)
                        + ", not where you are. Turn Fake GPS off and share your real position?")
                .setPositiveButton("Share real position", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        org.communitycomms.app.geo.FakeGps.set(MainActivity.this, false,
                                org.communitycomms.app.geo.FakeGps.centre(MainActivity.this));
                        askObscureBeforeShare();
                    }
                })
                .setNeutralButton("Keep fake", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        fakeAsked = true;
                        toggleRapidShare();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void askObscureBeforeShare() {
        final int m = org.communitycomms.app.geo.FakeGps.obscureM(this);
        final int keep = m > 0 ? m : org.communitycomms.app.geo.FakeGps.OBSCURE_DEFAULT_M;
        new android.app.AlertDialog.Builder(this)
                .setTitle("Obscure your position?")
                .setMessage("Share a spot up to " + org.communitycomms.app.geo.Geo.range(keep) + " from you (the same offset "
                        + "each time, shown as approximate), or your exact position? Change the range in Settings > "
                        + "Mission and data > Obscure location.")
                .setPositiveButton("Obscure (" + org.communitycomms.app.geo.Geo.range(keep) + ")",
                        new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                org.communitycomms.app.geo.FakeGps.setObscureM(MainActivity.this, keep);
                                fakeAsked = true;
                                toggleRapidShare();
                            }
                        })
                .setNeutralButton("Exact", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        org.communitycomms.app.geo.FakeGps.setObscureM(MainActivity.this, 0);
                        fakeAsked = true;
                        toggleRapidShare();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** Already sharing: stop, or keep sharing for 2 hours, until the app restarts, or always. */
    private void askShareMode() {
        final String[] names = {"Stop sharing", "Share for 2 hours", "Share until the app restarts", "Always share (every time the app runs)"};
        final int[] modes = {RadioService.SHARE_STOP, RadioService.SHARE_2H, RadioService.SHARE_UNTIL_RESTART, RadioService.SHARE_ALWAYS};
        final String[] said = {"Stopped sharing location", "Sharing your location for 2 hours",
                "Sharing your location until the app restarts", "Always sharing your location (tap Share location to change)"};
        new android.app.AlertDialog.Builder(this)
                .setTitle("Sharing your location")
                .setItems(names, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        if (service == null) return;
                        service.setRapidShareMode(modes[which]);
                        Toast.makeText(MainActivity.this, said[which], Toast.LENGTH_SHORT).show();
                        renderShare();
                        renderQuick();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** "Share location until stop" (4WD, convoy): like the 30-minute share, but until tapped again. */
    private void toggleShareUntilStopped() {
        if (service == null || service.engine() == null) {
            Toast.makeText(this, "Join a channel first", Toast.LENGTH_SHORT).show();
            return;
        }
        if (service.rapidShareLeftMs() > 0) {
            service.setRapidShare(false);
            Toast.makeText(this, "Stopped sharing location", Toast.LENGTH_SHORT).show();
        } else if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOCATION);
            return;
        } else {
            service.setRapidShareUntilStopped();
            Toast.makeText(this, "Sharing your location every 30 s until you tap it again", Toast.LENGTH_LONG).show();
        }
        renderShare();
        renderQuick();
    }

    private static final int SHARE_AFTER_PERMISSION = 100;

    private void renderShare() {
        Button b = (Button) findViewById(R.id.share_loc);
        long left = service == null ? 0 : service.rapidShareLeftMs();
        if (service != null && service.takSharing()) { // OM/TAK: to TAK every 30 s
            b.setText(mapHome ? "Sharing" : "Sharing location with TAK (tap to stop)");
            b.setTextColor(0xffa5d6a7);
        } else if (left > 24 * 3600000L) { // "until stop" (4WD, convoy), until restart, or always
            String how = service.rapidShareAlways() ? "always" : service.rapidShareUntilRestart() ? "until restart" : "on";
            b.setText(mapHome ? "Sharing" : "Sharing location: " + how + " (tap for options)");
            b.setTextColor(0xffa5d6a7);
        } else if (left > 0) {
            long min = (left + 59999) / 60000;
            b.setText(mapHome ? "Sharing " + min + "m" : "Sharing: " + (min > 90 ? (min + 30) / 60 + " h" : min + " min") + " left (tap for options)");
            b.setTextColor(0xffa5d6a7);
        } else {
            b.setText(mapHome ? R.string.share_loc_short : R.string.share_loc);
            b.setTextColor(0xffffffff);
        }
        Button sc = (Button) findViewById(R.id.shortcuts); // radio home: sharing shows on the Shortcuts button
        if (sc != null) {
            String t = left > 0 ? "Shortcuts\n(sharing location: " + shareState() + ")" : "Shortcuts";
            if (!t.contentEquals(sc.getText())) sc.setText(t);
            sc.setTextColor(left > 0 ? 0xffa5d6a7 : 0xffffffff);
            boolean dot = shortcutsDot(); // an update, or black screen not set up: a small red dot on the button
            if (dot != (sc.getTag() != null)) {
                sc.setTag(dot ? "dot" : null);
                sc.setCompoundDrawables(null, null, dot ? redDot() : null, null);
                sc.setContentDescription(dot ? "Shortcuts, something to look at" : "Shortcuts");
            }
        }
    }

    /** The four channel buttons; which channel each shows is set by the eyes on the Channels page. */
    private static final int[] SLOT_IDS = {R.id.slot_a, R.id.slot_b, R.id.slot_public, R.id.slot_openmanet};
    /** Channel shown on each of the buttons above (homeSlots[i] on SLOT_IDS[i]). */
    private int[] homeSlots = new int[0];
    private boolean quietCheck;
    private RadioGroup slotGroup;
    private int slot;
    private String lastStatus = "";

    private android.app.AlertDialog omOffer;

    /**
     * OpenMANET* just turned on (or given a new talk group): it is its own channel, so offer to talk there now
     * rather than leaving the phone on Public. Asked once per talk group.
     */
    private void offerOpenManet() {
        if (!prefs.setupDone() || !prefs.showOpenManet() || prefs.appMode() == Prefs.MODE_INTERCOM || prefs.walkie()) return;
        final String group = prefs.openManetGroup().trim();
        if (group.length() == 0 || slot == Prefs.SLOT_OPENMANET || (omOffer != null && omOffer.isShowing())) return;
        final android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
        if (group.equals(sp.getString("omOffered", ""))) return;
        sp.edit().putString("omOffered", group).commit();
        omOffer = new android.app.AlertDialog.Builder(this)
                .setTitle("OM/TAK channel")
                .setMessage("OM/TAK (OpenMANET / TAK) is on, with talk group " + group + ". It is a channel of its own (not Public): "
                        + "not encrypted, heard by OpenMANET Comms and TAK on the same talk group (voice; chat and positions with TAK too).\n\n"
                        + "Talk on the OM/TAK channel now?")
                .setPositiveButton("Switch to OpenMANET*", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        handleChannelAction(ChannelsActivity.JOIN, Prefs.SLOT_OPENMANET);
                    }
                })
                .setNegativeButton("Stay on " + label(slot), null)
                .show();
        TvFocus.watch(omOffer.getWindow());
    }

    /** "Channel A", "Channel D", "Public", "OpenMANET (experimental)". */
    static String label(int slot) {
        return slot == Prefs.SLOT_PUBLIC ? "Public" : slot == Prefs.SLOT_OPENMANET ? "OM/TAK"
                : slot == Prefs.SLOT_CLOUD ? "Cloud group" : "Channel " + Prefs.letter(slot);
    }

    /** Ticks the button of the channel on air, if it is on the home screen, without switching anything. */
    private void showChecked() {
        quietCheck = true;
        int id = -1;
        for (int i = 0; i < homeSlots.length; i++) if (homeSlots[i] == slot) id = SLOT_IDS[i];
        if (id == -1) slotGroup.clearCheck();
        else slotGroup.check(id);
        quietCheck = false;
    }

    /** Channel switch from code (wizard, Channels page): same as tapping its button. */
    private void selectSlot(int s) {
        switchSlot(s);
        showChecked();
    }

    /** A/B/Public switch. While on air it re-joins straight away, like flipping a radio's A/B. */
    private void switchSlot(int newSlot) {
        if (newSlot == slot) return;
        slot = newSlot;
        prefs.setActiveSlot(slot);
        status.setText(label(slot) + " · " + lastStatus);
        if (prefs.channel(slot).length() == 0) {
            Toast.makeText(this, label(slot) + " has no channel name yet: set it on the Channels page", Toast.LENGTH_LONG).show();
            if (joined && service != null) service.leave();
            return;
        }
        if (joined && service != null) {
            setTransmit(false);
            doJoin();
        }
    }

    /**
     * Opens the OpenMANET node's own web UI (its Comms page talks to OpenMANET/TAK Vx voice).
     * The node is usually the WiFi gateway; the address can be edited.
     */
    @SuppressWarnings("deprecation")
    private void openOpenManet() {
        String guess = "";
        android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE);
        if (wm != null && wm.getDhcpInfo() != null && wm.getDhcpInfo().gateway != 0) {
            int g = wm.getDhcpInfo().gateway;
            guess = (g & 0xff) + "." + ((g >> 8) & 0xff) + "." + ((g >> 16) & 0xff) + "." + ((g >> 24) & 0xff);
        }
        final EditText host = new EditText(this);
        host.setText(getSharedPreferences("settings", MODE_PRIVATE).getString("openmanetHost", guess));
        host.setHint("Node IP, e.g. 10.41.0.1");
        new android.app.AlertDialog.Builder(this)
                .setTitle("OpenMANET node")
                .setMessage("Comms (push-to-talk) needs HTTPS on port 8081 and a modern browser. "
                        + "Node management is on port 8080.")
                .setView(host)
                .setPositiveButton("Comms", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        browse("https://" + host.getText().toString().trim() + ":8081/");
                    }
                })
                .setNeutralButton("Manage", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        browse("http://" + host.getText().toString().trim() + ":8080/");
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void browse(String url) {
        String h = android.net.Uri.parse(url).getHost();
        getSharedPreferences("settings", MODE_PRIVATE).edit().putString("openmanetHost", h == null ? "" : h).commit();
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)));
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(this, "No web browser on this phone", Toast.LENGTH_LONG).show();
        }
    }

    /** Channel QR payload: UBC1|<slot letter>|<channel name>. */
    public static final String CHANNEL_QR_PREFIX = "UBC1|";

    private static final int MENU_DRYAD = 1, MENU_PIGPEN = 2, MENU_CHANNEL_QR = 3, MENU_SCAN = 4, MENU_FILES = 5,
            MENU_OPENMANET = 6, MENU_BLACKOUT = 7, MENU_RED = 8, MENU_SETTINGS = 9, MENU_CHAT = 10, MENU_AUDIO = 11, MENU_ABOUT = 12, MENU_EXIT = 13,
            MENU_STREAMS = 14, MENU_INTERCOM = 15, MENU_VIDEOS = 16, MENU_TV = 17, MENU_GATEWAY = 18,
            MENU_HOME_TOGGLE = 19, MENU_TOP_CHAT = 20, MENU_TOP_BLACK = 21, MENU_NOMAD = 22, MENU_TV_MENU = 23, MENU_TASKS = 24, MENU_ARRAY = 25, MENU_REPORT_UP = 26, MENU_CAST = 27, MENU_CALENDAR = 28, MENU_RELAY_ADMIN = 29, MENU_BLUETTI = 30, MENU_SHORTCUTS = 31, MENU_MORE = 32, MENU_MESHCTL = 33, MENU_MESHRADIO = 34;

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        // Channel QR and Scan QR live in Settings (under the channel names) to keep this menu short.
        menu.add(0, MENU_CHAT, 0, R.string.chat);
        menu.add(0, MENU_TASKS, 2, "Tasks and notes");
        menu.add(0, MENU_ARRAY, 3, "Channel array");
        menu.add(0, MENU_REPORT_UP, 0, "Report to leaders");
        menu.add(0, MENU_AUDIO, 1, "Audio");
        menu.add(0, MENU_SETTINGS, 9, R.string.settings); // just above Exit
        menu.add(0, MENU_FILES, 2, "Data / files");
        menu.add(0, MENU_DRYAD, 3, R.string.dryad); // Pigpen is a button on the DRYAD screen
        menu.add(0, MENU_OPENMANET, 6, "OpenMANET node (browser)");
        // About is reached from Settings.
        menu.add(0, MENU_BLACKOUT, 7, "Blackout screen");
        menu.add(0, MENU_RED, 8, "Red light mode").setCheckable(true).setChecked(LightDiscipline.redMode(this));
        menu.add(0, MENU_STREAMS, 6, "Radio streams (internet)");
        menu.add(0, MENU_INTERCOM, 0, "Intercom screen");
        // Advanced home: quick icons in the top bar (beside ▲ and the dots).
        menu.add(0, MENU_HOME_TOGGLE, 0, "Map / buttons home").setIcon(mapHome
                ? android.R.drawable.ic_menu_agenda : android.R.drawable.ic_menu_mapmode)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(0, MENU_SHORTCUTS, 0, "Shortcuts").setIcon(shortcutsIcon(shortcutsDot()))
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(0, MENU_MESHRADIO, 0, "OpenMANET Mesh").setIcon(meshBarsIcon(MeshRadio.bars()))
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(0, MENU_TOP_CHAT, 0, "Chat").setIcon(android.R.drawable.sym_action_chat)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(0, MENU_TOP_BLACK, 0, "Blackout (double-tap to wake)").setIcon(android.R.drawable.ic_lock_power_off)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(0, MENU_VIDEOS, 5, "Video feed"); // TV mode is in Settings (and in the title bar for the TV / display role)
        if (Prefs.ROLE_TV.equals(prefs.role()) || prefs.homeStart() == Prefs.HOME_TV) {
            menu.add(0, MENU_TV, 0, "TV mode").setIcon(android.R.drawable.ic_menu_slideshow)
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        }
        menu.add(0, MENU_NOMAD, 5, "Project NOMAD (local AI, library)");
        menu.add(0, MENU_CAST, 5, "Cast screen to TV");
        menu.add(0, MENU_CALENDAR, 2, "Calendar and notes");
        menu.add(0, MENU_RELAY_ADMIN, 6, "Relay admin");
        menu.add(0, MENU_MESHCTL, 6, "OpenMANET mesh (nodes, Change the mesh)");
        menu.add(0, MENU_BLUETTI, 2, "Battery power");
        menu.add(0, MENU_GATEWAY, 6, "OpenMANET node (connect, DHCP, gateway, DNS)");
        menu.add(0, MENU_EXIT, 10, "Exit (go off air and close)");
        menu.add(0, MENU_MORE, 8, "Feature menus…");
        AnchorButton.add(this, menu); // shows while plugged in (or anchored): one tap sets or clears Anchored
        if (needMenuButton()) { // a TV: the title bar has its own buttons and ⋮ list (tvBar), so nothing doubles up
            for (int i = 0; i < menu.size(); i++) menu.getItem(i).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
        }
        return true;
    }

    // ---- Shortcuts: every shortcut in one place, with the current state at the top ----

    private android.app.AlertDialog shortcutsDlg;

    /** The quick map point buttons shown on the radio home (picked on the Shortcuts page; the first four by default). */
    private List<Integer> homeQuick() {
        List<Integer> out = new ArrayList<Integer>();
        String saved = getSharedPreferences("settings", MODE_PRIVATE).getString("homeQuick", "");
        if (saved.length() > 0) {
            for (String label : saved.split("\n")) {
                for (int i = 0; i < quickItems.size(); i++) {
                    if (quickItems.get(i).label.equals(label) && !out.contains(i) && out.size() < QUICK_IDS.length) out.add(i);
                }
            }
        }
        if (out.isEmpty()) for (int i = 0; i < Math.min(QUICK_IDS.length, quickItems.size()); i++) out.add(i);
        return out;
    }

    /** Pick up to four quick map point buttons for the radio home. */
    private void chooseHomeQuick() {
        final String[] labels = new String[quickItems.size()];
        final boolean[] on = new boolean[labels.length];
        List<Integer> now = homeQuick();
        for (int i = 0; i < labels.length; i++) {
            labels[i] = quickItems.get(i).label;
            on[i] = now.contains(i);
        }
        new android.app.AlertDialog.Builder(this).setTitle("Buttons on the radio home (up to 4)")
                .setMultiChoiceItems(labels, on, new DialogInterface.OnMultiChoiceClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which, boolean checked) {
                        on[which] = checked;
                    }
                })
                .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        StringBuilder sb = new StringBuilder();
                        int n = 0;
                        for (int i = 0; i < labels.length && n < QUICK_IDS.length; i++) {
                            if (on[i]) {
                                sb.append(n++ > 0 ? "\n" : "").append(labels[i]);
                            }
                        }
                        getSharedPreferences("settings", MODE_PRIVATE).edit().putString("homeQuick", sb.toString()).commit();
                        renderQuick();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private String shortStatus() {
        int s = prefs.status();
        if (service != null && service.stealthFromVolume()) return "Available · stealth (" + quietWord(this) + ": voice to Chat)";
        return s == 1 ? "Away" : s == 2 ? "Stealth" : "Available";
    }

    private String shareState() {
        if (service != null && service.takSharing()) return "with TAK";
        long left = service == null ? 0 : service.rapidShareLeftMs();
        if (left > 24 * 3600000L) return service.rapidShareAlways() ? "always" : service.rapidShareUntilRestart() ? "until restart" : "on";
        if (left > 0) {
            long min = (left + 59999) / 60000;
            return min > 90 ? (min + 30) / 60 + " h left" : min + " min left";
        }
        return "off";
    }

    /** Shortcuts page: state at the top (tap to change), then every shortcut. Works the same on both home screens. */
    private void showShortcuts() {
        if (shortcutsDlg != null && shortcutsDlg.isShowing()) shortcutsDlg.dismiss();
        final float d = getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) (10 * d), (int) (6 * d), (int) (10 * d), (int) (6 * d));
        final int upd = UpdateCheck.available(this);
        stateRow(box, upd > 0 ? "Update available: 0.1." + upd + ", tap to update  ›" : "Check for updates (this is 0.1." + LanSync.installedVersion(this) + ")  ›", new Runnable() {
            @Override
            public void run() {
                if (upd > 0) UpdateFromUrl.downloadFrom(MainActivity.this, UpdateCheck.source(MainActivity.this));
                else UpdateCheck.checkNow(MainActivity.this, new Runnable() {
                    @Override
                    public void run() {
                        invalidateOptionsMenu();
                        renderShare();
                        if (UpdateCheck.available(MainActivity.this) > 0) showShortcuts();
                    }
                }, true);
            }
        });
        if (upd > 0 && box.getChildCount() > 0) ((TextView) box.getChildAt(0)).setTextColor(0xfff0c75e);
        String[] modes = {"Normal", "Power saver", "Ultra low", "Offline"};
        int pm = PowerMode.mode();
        boolean mission = PowerMode.missionMine() || PowerMode.missionOthers();
        boolean plugged = AnchorButton.pluggedIn(this);
        int bat = RadioEngine.myBattery;
        String power = (plugged ? "plugged in" : "on battery") + (bat >= 0 ? " " + bat + "%" : "");
        stateRow(box, "Power: " + modes[Math.max(0, Math.min(3, pm))] + (mission ? " · Mission mode" : "") + "  ›", new Runnable() {
            @Override
            public void run() {
                SettingsActivity.open(MainActivity.this, "power");
            }
        });
        stateRow(box, (prefs.anchor() ? "Anchored" : "Not anchored") + " · " + power + "  ›", new Runnable() {
            @Override
            public void run() {
                AnchorButton.ask(MainActivity.this, null);
            }
        });
        int bs = prefs.blackAfterSec();
        TextView blackRow = stateRow(box, "Black screen: " + (bs <= 0 ? "never by itself" : "after " + (bs < 60 ? bs + " s" : bs / 60 + " min")) + (prefs.blackScreenButton() ? " · button on the home" : "") + "  ›", new Runnable() {
            @Override
            public void run() {
                chooseBlackScreen();
            }
        });
        if (blackDot()) blackRow.setCompoundDrawables(null, null, redDot(), null); // not looked at yet
        String[] qn = org.communitycomms.app.audio.BurstVoice.QUALITY_NAMES;
        stateRow(box, "Voice: " + (prefs.burstVoice() ? "burst mode, quality " + qn[Math.max(0, Math.min(qn.length - 1, prefs.burstQuality()))]
                : "live" + (prefs.burstBlocked() ? " (TAK / OpenMANET on)" : "")) + "  ›", new Runnable() {
            @Override
            public void run() {
                chooseVoice();
            }
        });
        stateRow(box, "Status: " + shortStatus() + "  ›", new Runnable() {
            @Override
            public void run() {
                chooseStatus();
            }
        });
        stateRow(box, "Location sharing: " + shareState() + "  ›", new Runnable() {
            @Override
            public void run() {
                toggleRapidShare();
            }
        });
        stateRow(box, "Radio silent: " + (prefs.radioSilent() ? "ON (nothing is sent)" : "off") + "  ›", new Runnable() {
            @Override
            public void run() {
                toggleRadioSilent();
            }
        });
        if (MeshRadio.available(this)) {
            int best = MeshNode.LOCAL.bestSignal();
            String node = MeshRadio.myNode();
            boolean onMesh = MeshRadio.onMeshLan(this);
            if (!onMesh) best = Integer.MIN_VALUE; // the last reading is from a node this phone no longer reaches
            stateRow(box, "OpenMANET Mesh: " + (!onMesh && !MeshRadio.picked() ? "not on the mesh network" : !MeshRadio.hasLogin() ? "not logged in" : (node.length() > 0 ? node : "my node ?")
                    + (best != Integer.MIN_VALUE ? ", best neighbour " + best + " dBm" : "")) + "  ›", new Runnable() {
                @Override
                public void run() {
                    MeshRadioActivity.open(MainActivity.this);
                }
            });
        }
        if (MeshTest.anyOn(prefs)) {
            String mt = MeshTest.bannerText();
            stateRow(box, "Mesh testing: " + (mt.length() > 0 ? mt : "nothing running") + "  ›", new Runnable() {
                @Override
                public void run() {
                    startActivity(new Intent(MainActivity.this, MeshTestingActivity.class));
                }
            });
        }
        boolean fake = org.communitycomms.app.geo.FakeGps.enabled(this);
        int obs = org.communitycomms.app.geo.FakeGps.obscureM(this);
        stateRow(box, "Fake GPS: " + (fake ? "ON" : "off") + (obs > 0 ? " · location obscured " + org.communitycomms.app.geo.Geo.range(obs) : "") + "  ›", new Runnable() {
            @Override
            public void run() {
                SettingsActivity.open(MainActivity.this, "location");
            }
        });
        stateRow(box, "Data: " + DataControl.label(this) + "  ›", new Runnable() {
            @Override
            public void run() {
                DataControl.choose(MainActivity.this, new Runnable() {
                    @Override
                    public void run() {
                        invalidateOptionsMenu();
                    }
                });
            }
        });
        // Servers: checked only when tapped (the window runs the checks); shows the last result.
        TextView srv = stateRow(box, ServerStatus.summary(this) + "  ›", new Runnable() {
            @Override
            public void run() {
                ServerStatus.show(MainActivity.this, new Runnable() {
                    @Override
                    public void run() {
                        if (!isFinishing()) showShortcuts();
                    }
                });
            }
        });
        if (ServerStatus.lastColour(this) != 0) srv.setTextColor(ServerStatus.lastColour(this));

        final org.communitycomms.app.geo.QuickProfiles qp = new org.communitycomms.app.geo.QuickProfiles(this);
        Button layout = new Button(this);
        layout.setAllCaps(false);
        layout.setText("Edit current layout (" + org.communitycomms.app.geo.QuickProfiles.NAMES[qp.profile()] + ")");
        layout.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (shortcutsDlg != null) shortcutsDlg.dismiss();
                editLayout();
            }
        });
        Button use = new Button(this); // one of the layout's buttons now (the whole list)
        use.setAllCaps(false);
        use.setText("Use a button");
        use.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (shortcutsDlg != null) shortcutsDlg.dismiss();
                pickQuick();
            }
        });
        LinearLayout row = new LinearLayout(this);
        row.addView(layout, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2));
        row.addView(use, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (10 * d);
        box.addView(row, lp);        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(box);
        shortcutsDlg = new android.app.AlertDialog.Builder(this).setTitle("Shortcuts").setView(sv)
                .setNegativeButton("Close", null).show();
        TvFocus.watch(shortcutsDlg.getWindow()); // its coloured rows hide the usual focus look
    }

    /** Shortcuts > Edit current layout: switch profile, edit the buttons (a copy you can change), pick the radio home's four. */
    private void editLayout() {
        final org.communitycomms.app.geo.QuickProfiles qp = new org.communitycomms.app.geo.QuickProfiles(this);
        final String name = org.communitycomms.app.geo.QuickProfiles.NAMES[qp.profile()];
        List<String> items = new ArrayList<String>();
        final List<Runnable> runs = new ArrayList<Runnable>();
        items.add("Change layout (profile): now " + name);
        runs.add(new Runnable() {
            @Override
            public void run() {
                chooseProfile(MainActivity.this);
            }
        });
        items.add(qp.profile() == org.communitycomms.app.geo.QuickProfiles.CUSTOM ? "Edit the buttons" : "Edit the buttons (makes an editable copy of " + name + ")");
        runs.add(new Runnable() {
            @Override
            public void run() {
                if (qp.profile() != org.communitycomms.app.geo.QuickProfiles.CUSTOM) qp.setProfile(org.communitycomms.app.geo.QuickProfiles.CUSTOM);
                startActivity(new Intent(MainActivity.this, QuickProfileActivity.class));
            }
        });
        if (!mapHome) {
            items.add("Pick the 4 on the radio home");
            runs.add(new Runnable() {
                @Override
                public void run() {
                    chooseHomeQuick();
                }
            });
        }
        new android.app.AlertDialog.Builder(this).setTitle("Layout: " + name)
                .setItems(items.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        runs.get(which).run();
                    }
                })
                .setNegativeButton("Close", null).show();
    }

    /** Shortcuts > Voice: burst (with its quality) or live. Burst is not offered while TAK or OpenMANET is on. */
    private void chooseVoice() {
        final String[] qn = org.communitycomms.app.audio.BurstVoice.QUALITY_NAMES;
        final String[] items = new String[qn.length + 1];
        items[0] = "Live voice (heard as you speak)";
        for (int i = 0; i < qn.length; i++) items[i + 1] = "Burst mode, quality " + qn[i] + (i == 0 ? " (smallest, fastest on a weak link)" : i == qn.length - 1 ? " (clearest)" : "");
        int cur = prefs.burstVoice() ? 1 + Math.max(0, Math.min(qn.length - 1, prefs.burstQuality())) : 0;
        if (prefs.burstBlocked()) {
            new android.app.AlertDialog.Builder(this).setTitle("Voice: live")
                    .setMessage("Burst mode can't be used while TAK compatibility or OpenMANET is on: they need live voice. "
                            + "Turn them off in Settings > Advanced and Region features to use burst mode.")
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        new android.app.AlertDialog.Builder(this).setTitle("Voice")
                .setSingleChoiceItems(items, cur, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        d.dismiss();
                        if (which == 0) {
                            prefs.setBurstVoice(false);
                        } else {
                            prefs.setBurstVoice(true);
                            prefs.setBurstQuality(which - 1);
                        }
                        Toast.makeText(MainActivity.this, which == 0 ? "Live voice" : "Burst mode, quality " + qn[which - 1], Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    /** Shortcuts > Black screen: after how long without a touch, and the button on the home screen. */
    private void chooseBlackScreen() {
        blackScreenDialog(this);
    }

    /** After a black screen change: the home screen's timer, button and title bar follow it. */
    private void blackScreenChanged() {
        restartBlackTimer();
        View black = findViewById(R.id.black_screen);
        if (black != null) black.setVisibility(prefs.blackScreenButton() ? View.VISIBLE : View.GONE);
        showBlackDot();
        invalidateOptionsMenu(); // the title bar button follows the tick too
        refreshTvBar();
    }

    /** "After 30 s", "Off" etc.: the black screen setting in a few words (the Anchored dialog's button). */
    static String blackScreenShort(Prefs p) {
        int s = p.blackAfterSec();
        return s == 0 ? "off" : s < 60 ? s + " s" : (s / 60) + " min";
    }

    /** The black screen choice, from the home screen (Shortcuts) or any page's Anchored dialog. */
    static void blackScreenDialog(final android.app.Activity a) {
        final Prefs p = new Prefs(a);
        final int[] secs = {0, 30, 60, 120, 300, 600};
        String[] names = {"Never by itself", "After 30 s", "After 1 min", "After 2 min", "After 5 min", "After 10 min"};
        int cur = 0;
        for (int i = 0; i < secs.length; i++) if (secs[i] == p.blackAfterSec()) cur = i;
        final int[] pick = {cur};
        final android.widget.CheckBox btn = new android.widget.CheckBox(a);
        btn.setText("Show the Black screen button (home screen and title bar)");
        btn.setChecked(p.blackScreenButton());
        int pd = (int) (20 * a.getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(a);
        box.setPadding(pd, pd / 2, pd, 0);
        box.addView(btn, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        final Runnable changed = new Runnable() {
            @Override
            public void run() {
                if (a instanceof MainActivity) ((MainActivity) a).blackScreenChanged();
                else a.invalidateOptionsMenu();
            }
        };
        new android.app.AlertDialog.Builder(a).setTitle("Black screen (double-tap to wake)")
                .setSingleChoiceItems(names, cur, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        pick[0] = which;
                    }
                })
                .setView(box)
                .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        p.setBlackAfterSec(secs[pick[0]]);
                        p.setBlackScreenButton(btn.isChecked());
                        p.setBlackAccepted();
                        changed.run();
                    }
                })
                .setNeutralButton("Never sleep…", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        ScreenAwake.choose(a, changed);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    /** A small red dot: something to look at (an update, or black screen settings never looked at). */
    private android.graphics.drawable.GradientDrawable redDot() {
        int sz = (int) (10 * getResources().getDisplayMetrics().density);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        g.setColor(0xffff3b30);
        g.setSize(sz, sz);
        g.setBounds(0, 0, sz, sz);
        return g;
    }

    /** The Shortcuts icon and button dot: an update, or black screen settings never looked at. */
    private boolean shortcutsDot() {
        return UpdateCheck.available(this) > 0 || blackDot();
    }

    /** Black screen settings or warning never looked at (only once the phone is set up). */
    private boolean blackDot() {
        return prefs.setupDone() && !prefs.blackAccepted();
    }

    /** The home screen's Black screen button gets the dot until its settings or warning have been seen once. */
    private void showBlackDot() {
        View v = findViewById(R.id.black_screen);
        if (v instanceof TextView) ((TextView) v).setCompoundDrawables(null, null, blackDot() ? redDot() : null, null);
    }

    /** The title bar Blackout icon, with the red dot drawn on it when needed. */
    private android.graphics.drawable.Drawable blackIcon(boolean dot) {
        android.graphics.drawable.Drawable base = getResources().getDrawable(android.R.drawable.ic_lock_power_off);
        if (!dot) return base;
        int w = Math.max(1, base.getIntrinsicWidth()), h = Math.max(1, base.getIntrinsicHeight());
        android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(bm);
        base.setBounds(0, 0, w, h);
        base.draw(c);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xffff3b30);
        c.drawCircle(w - w / 7f, h / 7f, w / 7f, p);
        return new android.graphics.drawable.BitmapDrawable(getResources(), bm);
    }

    private TextView stateRow(LinearLayout box, String text, final Runnable r) {        float d = getResources().getDisplayMetrics().density;
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(15);
        t.setTextColor(0xffe8f5e9);
        t.setBackgroundColor(0xff1f3d2b);
        t.setPadding((int) (10 * d), (int) (9 * d), (int) (10 * d), (int) (9 * d));
        t.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (shortcutsDlg != null) shortcutsDlg.dismiss();
                r.run();
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (3 * d);
        box.addView(t, lp);
        return t;
    }

    /** A 3 × 3 grid of dots for the Shortcuts title bar button (drawn, so it works on Android 4.1). */
    private android.graphics.drawable.BitmapDrawable shortcutsIcon(boolean dot) {
        float d = getResources().getDisplayMetrics().density;
        int s = (int) (32 * d);
        android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(s, s, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(bm);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xfff0c75e);
        float step = s / 3.6f, r = s / 11f;
        for (int x = 0; x < 3; x++) for (int y = 0; y < 3; y++) c.drawCircle(s / 2f + (x - 1) * step, s / 2f + (y - 1) * step, r, p);
        if (dot) { // an update is available
            p.setColor(0xffff3b30);
            c.drawCircle(s - s / 7f, s / 7f, s / 7f, p);
        }
        return new android.graphics.drawable.BitmapDrawable(getResources(), bm);
    }

    /** Phones set up before the map home became the default: offered once. */
    private void offerMapHomeOnce() {
        final android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
        if (!sp.getBoolean("mapHomeOffer", false) || mapHome || !prefs.setupDone() || prefs.appMode() == Prefs.MODE_INTERCOM
                || prefs.walkie() || (setupAsk != null && setupAsk.isShowing())) return;
        sp.edit().putBoolean("mapHomeOffer", false).commit();
        setupAsk = new android.app.AlertDialog.Builder(this).setTitle("New: map home")
                .setMessage("The map home (map, PTT and the main buttons) is now the default screen. The radio buttons home "
                        + "stays one tap away: the map / buttons icon in the title bar. Every other shortcut is on the new "
                        + "Shortcuts page (title bar, or the Shortcuts button).\n\nSwitch to the map home now?")
                .setPositiveButton("Map home", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        prefs.setHomeMap(true);
                        recreate();
                    }
                })
                .setNegativeButton("Keep the buttons", null).show();
    }

    /** Menu items that live on the More screen instead of the overflow menu. */
    private static final int[] MORE_IDS = {MENU_AUDIO, MENU_STREAMS, MENU_FILES, MENU_TASKS, MENU_CALENDAR, MENU_ARRAY, MENU_REPORT_UP,
            MENU_VIDEOS, MENU_BLUETTI, MENU_CAST, MENU_DRYAD, MENU_RELAY_ADMIN, MENU_OPENMANET, MENU_MESHCTL, MENU_GATEWAY, MENU_NOMAD, MENU_BLACKOUT, MENU_RED};
    private final java.util.Set<Integer> moreAllowed = new java.util.HashSet<Integer>();

    /** More: the rest of the menu grouped by job. Groups only show what is switched on (role, Advanced and Region features). */
    private void showMore() {
        if (lastMenu != null) onPrepareOptionsMenu(lastMenu);
        final float d = getResources().getDisplayMetrics().density;
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) (12 * d), (int) (4 * d), (int) (12 * d), (int) (8 * d));
        final android.app.AlertDialog[] dlg = new android.app.AlertDialog[1];
        final boolean adv = !prefs.simple();
        Object[][] groups = {
                {"Talk and chat", MENU_AUDIO, "Audio (recordings, tests)", MENU_STREAMS, "Radio streams (internet)"},
                {"Map and location", "map", "Full map", MENU_FILES, "Data / files (send location, photos, tiles)"},
                {"Team", MENU_TASKS, "Tasks and notes", MENU_CALENDAR, "Calendar and notes", MENU_ARRAY, "Channel array", MENU_REPORT_UP, "Report to leaders"},
                {"Cameras and power", MENU_VIDEOS, "Video feed", MENU_BLUETTI, "Battery power", MENU_CAST, "Cast screen to TV"},
                {"Codes", MENU_DRYAD, "DRYAD sheets", "pigpen", "Pigpen", "enigma", "Enigma / CW (Morse)", "challenge", "Challenge and response"},
                {"Network", "cloud", "Cloud group", MENU_RELAY_ADMIN, "Relay admin (Cloud Server)", MENU_OPENMANET, "OpenMANET node (browser)",
                        MENU_MESHCTL, "OpenMANET mesh (nodes, Change the mesh: channel, mesh name, gateway)", MENU_GATEWAY, "OpenMANET node (connect, DHCP gateway, DNS servers)", MENU_NOMAD, "Project NOMAD (local AI, library)",
                        "meshradio", "OpenMANET Mesh (my node's neighbours and signal)", "meshtest", "Mesh testing (test audio, Echo Test, Map mesh, walk)"},
                {"Tools", "tools", "Tools (QR codes, open in browser)", "scan", "Scan a QR code"},
                {"Screen", MENU_BLACKOUT, "Blackout screen", MENU_RED, LightDiscipline.redMode(this) ? "Red light mode: on (tap for off)" : "Red light mode"}};
        for (Object[] g : groups) {
            List<Button> buttons = new ArrayList<Button>();
            for (int i = 1; i < g.length; i += 2) {
                final Object what = g[i];
                boolean show;
                if (what instanceof Integer) show = moreAllowed.contains(what);
                else if ("pigpen".equals(what) || "enigma".equals(what)) show = adv;
                else if ("challenge".equals(what)) show = prefs.appMode() == Prefs.MODE_ADVANCED;
                else if ("cloud".equals(what)) show = prefs.cloudFeature();
                else if ("meshtest".equals(what)) show = MeshTest.anyOn(prefs);
                else if ("meshradio".equals(what)) show = MeshRadio.available(this);
                else show = true;
                if (!show) continue;
                Button b = new Button(this);
                b.setText((String) g[i + 1]);
                b.setAllCaps(false);
                b.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
                b.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dlg[0].dismiss();
                        moreAction(what);
                    }
                });
                buttons.add(b);
            }
            if (buttons.isEmpty()) continue;
            TextView h = new TextView(this);
            h.setText((String) g[0]);
            h.setTextColor(0xfff0c75e);
            h.setPadding(0, (int) (10 * d), 0, (int) (2 * d));
            box.addView(h);
            for (Button b : buttons) box.addView(b, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        // At the bottom: where the specialised menus are switched on and off.
        TextView eh = new TextView(this);
        eh.setText("Not seeing a menu you need?");
        eh.setTextColor(0xfff0c75e);
        eh.setPadding(0, (int) (14 * d), 0, (int) (2 * d));
        box.addView(eh);
        Button ex = new Button(this);
        ex.setText("Enable extra features… (Advanced and Region features)");
        ex.setAllCaps(false);
        ex.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
        ex.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dlg[0].dismiss();
                if (!blockedByLock()) SettingsActivity.open(MainActivity.this, "features");
            }
        });
        box.addView(ex, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(box);
        dlg[0] = new android.app.AlertDialog.Builder(this).setTitle("Feature menus").setView(sv).setNegativeButton("Close", null).show();
    }

    private void moreAction(Object what) {
        if (what instanceof Integer) {
            MenuItem it = lastMenu == null ? null : lastMenu.findItem((Integer) what);
            if (it != null) onOptionsItemSelected(it);
        } else if ("map".equals(what)) {
            startActivity(new Intent(this, MapActivity.class));
        } else if ("meshtest".equals(what)) {
            startActivity(new Intent(this, MeshTestingActivity.class));
        } else if ("meshradio".equals(what)) {
            MeshRadioActivity.open(this);
        } else if ("pigpen".equals(what)) {
            startActivity(new Intent(this, PigpenActivity.class));
        } else if ("enigma".equals(what)) {
            startActivity(new Intent(this, EnigmaActivity.class));
        } else if ("challenge".equals(what)) {
            startActivity(new Intent(this, ChallengeActivity.class));
        } else if ("cloud".equals(what)) {
            startActivity(new Intent(this, CloudGroupActivity.class));
        } else if ("tools".equals(what)) {
            startActivity(new Intent(this, ToolsActivity.class));
        } else if ("scan".equals(what)) {
            if (!blockedByLock()) startActivity(new Intent(this, QrScanActivity.class));
        }
    }

    private Menu lastMenu;
    static final String EXTRA_SHOW_MENU = "showMenu";
    static final String EXTRA_SHOW_SHORTCUTS = "showShortcuts";

    /**
     * A TV (or TV box): it has a remote's Menu key and so no ⋮ dots in the title bar, so a ⋮ button is added and the
     * Menu key opens the whole list. Only how the menu is reached changes: the screens and modes stay as on a phone.
     */
    private boolean needMenuButton() {
        return TvActivity.isTv(this);
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_MENU && needMenuButton()) {
            showMenuList();
            return true;
        }
        return super.onKeyUp(code, e);
    }

    /** The whole menu as a list (TVs, where the overflow dots may not show). */
    private void showMenuList() {
        Menu m = lastMenu;
        if (m == null) {
            invalidateOptionsMenu();
            m = lastMenu;
        }
        if (m == null) { // the title bar menu was never built (seen on Android TV): build one just for the list
            m = new android.widget.PopupMenu(this, getWindow().getDecorView()).getMenu();
            onCreateOptionsMenu(m);
        }
        onPrepareOptionsMenu(m);
        final java.util.List<MenuItem> items = new java.util.ArrayList<MenuItem>();
        for (int i = 0; i < m.size(); i++) {
            MenuItem it = m.getItem(i);
            if (it.isVisible() && it.isEnabled() && it.getItemId() != MENU_TV_MENU) items.add(it);
        }
        for (int i = items.size() - 1; i >= 0; i--) { // the title bar Chat and the menu Chat: once in the list
            for (int j = 0; j < i; j++) {
                if (String.valueOf(items.get(j).getTitle()).equals(String.valueOf(items.get(i).getTitle()))) {
                    items.remove(i);
                    break;
                }
            }
        }
        java.util.Collections.sort(items, new java.util.Comparator<MenuItem>() {
            @Override
            public int compare(MenuItem a, MenuItem b) {
                return a.getOrder() - b.getOrder();
            }
        });
        String[] names = new String[items.size()];
        for (int i = 0; i < names.length; i++) names[i] = String.valueOf(items.get(i).getTitle());
        TvFocus.watch(new android.app.AlertDialog.Builder(this)
                .setTitle("Menu")
                .setItems(names, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        onOptionsItemSelected(items.get(which));
                    }
                })
                .show().getWindow());
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        lastMenu = menu;
        for (int id : MORE_IDS) { // shown again here, so the rules below decide (they were hidden for the More screen)
            MenuItem it = menu.findItem(id);
            if (it != null) it.setVisible(true);
        }
        boolean l = prefs.locked();
        // Locked: nothing that changes setup (settings, channels, PIN) is reachable.
        for (int id : new int[]{MENU_SETTINGS, MENU_DRYAD, MENU_CHANNEL_QR, MENU_SCAN, MENU_OPENMANET, MENU_GATEWAY}) {
            MenuItem it = menu.findItem(id);
            if (it != null) it.setEnabled(!l);
        }
        // Simple modes (Scouts, Staff, 4WD…): no DRYAD, Pigpen or OpenMANET.
        for (int id : new int[]{MENU_DRYAD, MENU_PIGPEN, MENU_OPENMANET, MENU_GATEWAY, MENU_NOMAD}) {
            MenuItem it = menu.findItem(id);
            if (it != null) it.setVisible(!prefs.simple());
        }
        // OpenMANET menus only once OpenMANET support is switched on (Settings).
        for (int id : new int[]{MENU_OPENMANET, MENU_GATEWAY}) {
            MenuItem it = menu.findItem(id);
            if (it != null && !prefs.showOpenManet()) it.setVisible(false);
        }
        // Top bar icons: Advanced mode only; the tablet commander view is always the map.
        boolean adv = prefs.appMode() == Prefs.MODE_ADVANCED;
        MenuItem ht = menu.findItem(MENU_HOME_TOGGLE);
        // Map / buttons home: every mode with a home screen (the simple modes too), not intercom or the commander view.
        if (ht != null) {
            ht.setVisible(prefs.appMode() != Prefs.MODE_INTERCOM && (!commander() || wideLandscape()));
            ht.setTitle(!wideLandscape() ? "Map / buttons home" : builtCommander ? "Home view: commander (next: map)"
                    : mapHome ? "Home view: map (next: buttons)" : "Home view: buttons (next: commander)");
        }
        MenuItem sc = menu.findItem(MENU_SHORTCUTS);
        if (sc != null) {
            sc.setVisible(prefs.appMode() != Prefs.MODE_INTERCOM);
            boolean upd = UpdateCheck.available(this) > 0;
            sc.setIcon(shortcutsIcon(shortcutsDot()));
            sc.setTitle(upd ? "Shortcuts (update available)" : blackDot() ? "Shortcuts (black screen not set up)" : "Shortcuts");
        }
        MenuItem tb = menu.findItem(MENU_TOP_BLACK);
        if (tb != null) tb.setIcon(blackIcon(blackDot()));
        MenuItem mr = menu.findItem(MENU_MESHRADIO);
        if (mr != null) {
            shownBars = MeshRadio.bars();
            shownMeshIcon = TitleIcons.meshShown(this);
            mr.setVisible(shownMeshIcon); // only on the OpenMANET network (10.41.x.x by default)
            mr.setIcon(meshBarsIcon(shownBars));
            String dn = MeshRadio.myNode();
            mr.setTitle(shownBars < 0 ? "OpenMANET Mesh" + (dn.length() > 0 ? " (" + dn + (MeshRadio.hasLogin() ? ")" : ", log in for signal)") : "")
                    : "OpenMANET Mesh (" + MeshNode.LOCAL.bestSignal() + " dBm best neighbour)");
        }
        MenuItem tc = menu.findItem(MENU_TOP_CHAT);
        if (tc != null) tc.setVisible(adv);
        // The title bar Black screen button: every mode with a home screen (not intercom).
        if (tb != null) tb.setVisible(prefs.appMode() != Prefs.MODE_INTERCOM && prefs.blackScreenButton()); // the Black screen tick hides it
        MenuItem st = menu.findItem(MENU_STREAMS);
        if (st != null) st.setVisible(prefs.streamsEnabled()); // Settings: Internet audio
        // Specialised menus: only when ticked (Settings > Advanced and Region features, or a setup QR code).
        int[] special = {MENU_ARRAY, MENU_REPORT_UP, MENU_TASKS, MENU_NOMAD, MENU_CAST, MENU_CALENDAR, MENU_RELAY_ADMIN, MENU_BLUETTI, MENU_MESHCTL};
        String[] keys = {"array", "report", "tasks", "nomad", "cast", "calendar", "relayadmin", "bluetti", "meshctl"};
        for (int i = 0; i < special.length; i++) {
            MenuItem it = menu.findItem(special[i]);
            if (it != null && !prefs.menuOn(keys[i])) it.setVisible(false);
        }
        MenuItem ic = menu.findItem(MENU_INTERCOM);
        if (ic != null) ic.setVisible(prefs.appMode() == Prefs.MODE_INTERCOM);
        AnchorButton.update(this, menu);
        MenuItem anc = menu.findItem(AnchorButton.MENU_ID);
        if (anc != null && prefs.appMode() == Prefs.MODE_INTERCOM) anc.setVisible(false);
        // A short menu: everything else is on the More screen, grouped by job (only what is switched on).
        moreAllowed.clear();
        for (int id : MORE_IDS) {
            MenuItem it = menu.findItem(id);
            if (it == null) continue;
            if (it.isVisible() && it.isEnabled()) moreAllowed.add(id);
            it.setVisible(false);
        }
        return super.onPrepareOptionsMenu(menu);
    }

    /**
     * Once: YCC's own black screen is off and Android locks the screen quickly. YCC keeps running locked (radio,
     * talk group reports, TAK beacons), but the screen and on-screen PTT are gone until it is unlocked.
     */
    private void screenTimeoutHint() {
        final android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
        if (sp.getBoolean("timeoutHinted", false) || ScreenAwake.on() || prefs.blackAfterSec() > 0 || !prefs.setupDone() || TvActivity.isTv(this)) return;
        int ms;
        try {
            ms = android.provider.Settings.System.getInt(getContentResolver(), android.provider.Settings.System.SCREEN_OFF_TIMEOUT, 60000);
        } catch (RuntimeException e) {
            return;
        }
        if (ms <= 0 || ms > 120000) return;
        sp.edit().putBoolean("timeoutHinted", true).commit();
        new android.app.AlertDialog.Builder(this)
                .setTitle("Android locks the screen after " + (ms >= 60000 ? ms / 60000 + " min" : ms / 1000 + " s"))
                .setMessage("YCC keeps working while the phone is locked: you still hear and are heard by others, and a "
                        + "Bluetooth or hardware PTT button still works. Only the screen and its PTT button go until you unlock.\n\n"
                        + "To keep the screen ready but dark, use YCC's black screen instead (Settings > Screen > black screen "
                        + "after a time), or make Android's screen timeout longer.")
                .setPositiveButton("OK", null)
                .setNeutralButton("Android display settings", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        try {
                            startActivity(new Intent(android.provider.Settings.ACTION_DISPLAY_SETTINGS));
                        } catch (RuntimeException ignored) {
                        }
                    }
                }).show();
    }

    // ---- black screen after a time without a touch (Settings) ----

    private final android.os.Handler blackTimer = new android.os.Handler();
    private final Runnable goBlack = new Runnable() {
        @Override
        public void run() {
            // Never under a dialog (it would block the double tap), nor while casting to a TV.
            if (hasWindowFocus() && !CastWatch.casting(MainActivity.this)) LightDiscipline.blackout(MainActivity.this);
            else restartBlackTimer();
        }
    };

    private void restartBlackTimer() {
        blackTimer.removeCallbacks(goBlack);
        int s = prefs.blackAfterSec();
        if (s > 0) blackTimer.postDelayed(goBlack, s * 1000L);
    }

    @Override
    public void onUserInteraction() {
        CastWatch.touched();
        super.onUserInteraction();
        wokeForVoice = false;
        restartBlackTimer();
    }

    /** Exit: off air, background service stopped, every screen closed. Rejoin on start still applies next time. */
    private void confirmExit() {
        confirmExit(this);
    }

    /** Exit (off air and close), telling the channel first when others are on it. Also from Walkie mode's screens. */
    static void confirmExit(final Activity a) {
        RadioService rs = RadioService.instance();
        if (rs != null && rs.engine() != null && Contacts.get(a).onlineCount() > 0 && !new Prefs(a).radioSilent()) {
            exitWithNotice(a, rs);
            return;
        }
        exitPlain(a);
    }

    static void doExit(Activity a) {
        RadioService s = RadioService.instance();
        boolean onAir = s != null && (s.engine() != null || s.compat() != null);
        new Prefs(a).setExitSlots(onAir ? s.slotsOnAir() : "");
        startupRejoinDone = false; // the next open asks, even if Android keeps this process
        if (s != null) s.stopEverything();
        a.finishAffinity();
    }

    /** Others are on the channel: tell them this is planned (and when back), so nobody worries. */
    private static void exitWithNotice(final Activity a, final RadioService rs) {
        float d = a.getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = (int) (16 * d);
        box.setPadding(p, (int) (8 * d), p, 0);
        TextView t = new TextView(a);
        t.setText("Others are on the channel. Let them know you are going offline, so nobody gets a lost contact "
                + "warning for you?");
        box.addView(t);
        final AlertDialog[] dlg = new AlertDialog[1];
        Button planned = new Button(a);
        planned.setAllCaps(false);
        planned.setText("Going offline as planned");
        planned.setTextSize(18);
        planned.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dlg[0].dismiss();
                sayOfflineAndExit(a, rs, 0);
            }
        });
        LinearLayout.LayoutParams big = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (int) (64 * d));
        big.topMargin = (int) (10 * d);
        box.addView(planned, big);
        TextView back = new TextView(a);
        back.setText("Or say when you will be back:");
        back.setPadding(0, (int) (10 * d), 0, 0);
        box.addView(back);
        LinearLayout row = new LinearLayout(a);
        for (final int h : new int[]{1, 4, 8, 12, 24}) {
            Button b = new Button(a);
            b.setAllCaps(false);
            b.setText(h + " h");
            b.setTextSize(14);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dlg[0].dismiss();
                    sayOfflineAndExit(a, rs, System.currentTimeMillis() + h * 3600000L);
                }
            });
            row.addView(b, new LinearLayout.LayoutParams(0, (int) (48 * d), 1));
        }
        box.addView(row);
        dlg[0] = new AlertDialog.Builder(a).setTitle("Exit").setView(box)
                .setNeutralButton("Exit without notice", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int w) {
                        doExit(a);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void sayOfflineAndExit(final Activity a, RadioService rs, long backAt) {
        boolean sent = rs.sayGoingOffline(backAt);
        Toast.makeText(a, sent ? "Told the channel you are offline as planned" : "Could not tell the channel", Toast.LENGTH_SHORT).show();
        // A moment for the message to go out (it is repeated for loss) before going off air.
        new Handler().postDelayed(new Runnable() {
            @Override
            public void run() {
                doExit(a);
            }
        }, sent ? 1500 : 0);
    }

    private static void exitPlain(final Activity a) {
        new AlertDialog.Builder(a)
                .setTitle("Exit")
                .setMessage("Go off air and close the app? Nothing will be heard or received until it is opened again.")
                .setPositiveButton("Exit", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        doExit(a);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Opened again after Exit: which channels it was on, and their remote state, then reconnect or stay off air. */
    private void askReconnect() {
        String[] slots = prefs.exitSlots().split(",");
        prefs.setExitSlots("");
        StringBuilder list = new StringBuilder();
        for (int i = 0; i < slots.length; i++) {
            int s;
            try {
                s = Integer.parseInt(slots[i].trim());
            } catch (NumberFormatException e) {
                continue;
            }
            list.append(label(s)).append(i == 0 ? " (talking)" : " (listening)");
            if (prefs.tunnelSetUp() && s != Prefs.SLOT_OPENMANET) {
                list.append(": remote ").append(prefs.tunnelClientOn() || prefs.tunnelSlot(s) ? "on" : "off");
            }
            list.append('\n');
        }
        new AlertDialog.Builder(this).setTitle("Reconnect last channels?").setMessage(list.toString().trim())
                .setCancelable(false)
                .setPositiveButton("Reconnect", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        requestJoin();
                    }
                })
                .setNegativeButton("Stay off air", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        prefs.setWasOnAir(false);
                    }
                }).show();
    }

    /**
     * Home network set up (Settings > LAN storage) and the tunnel for every channel: on reaching home with it
     * on, or another WiFi with it off, asks once whether to change it. Never over a dialog or the black screen.
     */
    private void checkRemoteNetwork() {
        if (PowerMode.offline() || !prefs.tunnelSetUp() || !LanSync.homeEnabled(this) || LanSync.homeSsid(this).length() == 0) return;
        if (!hasWindowFocus() || LightDiscipline.blackedOut(this)) return;
        String now = LanSync.currentSsid(this);
        if (now.length() == 0) return;
        final boolean home = LanSync.atHome(this);
        String where = home ? "home" : now;
        if (where.equals(prefs.remoteNetSeen())) return;
        prefs.setRemoteNetSeen(where);
        if (home != prefs.tunnelClientOn()) return; // already right for this network
        new AlertDialog.Builder(this)
                .setMessage(home ? "You are on your home network, do you want to disable remote?"
                        : "You appear away from your home network, enable remote?")
                .setPositiveButton(home ? "Disable remote" : "Enable remote", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        prefs.setTunnelClientOn(!home);
                        RadioService rs = RadioService.instance();
                        if (rs != null) rs.applyTunnelNow();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    /** Asks once as the battery passes each level set in Power and sleep. Never in Offline or on charge. */
    private void checkBatteryAsk() {
        int pct = RadioEngine.myBattery, saver = prefs.powerAskSaver(), ultra = prefs.powerAskUltra();
        if (pct < 0 || PowerMode.charging || pct > Math.max(saver, ultra) + 5) {
            if (prefs.powerAsked() != 0) prefs.setPowerAsked(0);
            return;
        }
        if (PowerMode.offline() || !hasWindowFocus() || LightDiscipline.blackedOut(this)) return;
        final int want = ultra > 0 && pct <= ultra ? PowerMode.ULTRA : saver > 0 && pct <= saver ? PowerMode.SAVER : PowerMode.NORMAL;
        if (want <= PowerMode.mode() || want <= prefs.powerAsked()) return;
        prefs.setPowerAsked(want);
        new AlertDialog.Builder(this).setTitle("Battery " + pct + "%")
                .setMessage(want == PowerMode.ULTRA ? "Switch to Ultra low? With the screen off the radio sleeps and checks in every 4 minutes, "
                        + "so live voice is missed until you use it, and a sound plays for missed messages."
                        : "Switch to Power saver? Slower check-ins and GPS and no background data. Live voice still works.")
                .setPositiveButton("Switch", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        PowerMode.set(MainActivity.this, want);
                        if (!ScreenAwake.on()) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    }
                })
                .setNegativeButton("Not now", null).show();
    }

    private boolean wokeForVoice;

    /** Power and sleep: the black screen comes back while someone is heard, and goes black again after. */
    private void checkBlackWake() {
        RadioService s = RadioService.instance();
        if (s == null || !s.blackWakes()) return;
        // The OpenMANET / TAK talk group never wakes it: anyone on the mesh can talk there, often and unasked.
        if (s.compat() != null && !wokeForVoice) return;
        if (shownTalker != null && LightDiscipline.blackedOut(this)) {
            LightDiscipline.endBlackout(this);
            wokeForVoice = true;
        } else if (shownTalker == null && wokeForVoice) {
            wokeForVoice = false;
            LightDiscipline.blackout(this);
        }
    }

    // ---- mesh testing banner: test audio, Echo Test or a walk running, with Stop, so none is left on by accident ----

    private final android.os.Handler meshBannerUi = new android.os.Handler();
    private TextView meshBanner;
    private final Runnable meshBannerTick = new Runnable() {
        @Override
        public void run() {
            renderMeshBanner();
            meshBannerUi.postDelayed(this, 1000);
        }
    };

    private int shownBars = -2;
    private boolean shownMeshIcon;

    /** The title bar mesh signal icon: four bars, lit by my node's best neighbour signal; grey when not read. */
    private android.graphics.drawable.BitmapDrawable meshBarsIcon(int bars) {
        float d = getResources().getDisplayMetrics().density;
        int s = (int) (32 * d);
        android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(s, s, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(bm);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        float w = s / 7f, gap = s / 14f, x = s / 2f - 2 * w - 1.5f * gap;
        for (int i = 0; i < 4; i++) {
            p.setColor(bars < 0 ? 0xff78909c : i < bars ? 0xff9ccc65 : 0x55cfd8dc);
            float h = s * (0.3f + 0.18f * i);
            c.drawRect(x, s * 0.88f - h, x + w, s * 0.88f, p);
            x += w + gap;
        }
        return new android.graphics.drawable.BitmapDrawable(getResources(), bm);
    }

    private void renderMeshBanner() {
        if ((MeshRadio.bars() != shownBars || TitleIcons.meshShown(this) != shownMeshIcon) && lastMenu != null) invalidateOptionsMenu(); // the signal icon changed
        NodeShare.showPending(this); // a node login offer or acceptance waiting
        renderHalowBar();
        String t = MeshTest.bannerText();
        if (t.length() == 0) {
            if (meshBanner != null) meshBanner.setVisibility(View.GONE);
            return;
        }
        if (meshBanner == null) {
            float d = getResources().getDisplayMetrics().density;
            meshBanner = new TextView(this);
            meshBanner.setTextColor(0xffffffff);
            meshBanner.setBackgroundColor(0xffb71c1c); // opaque: the HaLow bar sits underneath
            meshBanner.setTextSize(15);
            meshBanner.setPadding((int) (10 * d), (int) (8 * d), (int) (10 * d), (int) (8 * d));
            meshBanner.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    new AlertDialog.Builder(MainActivity.this).setTitle("Mesh testing").setMessage(MeshTest.bannerText())
                            .setPositiveButton("Stop all", new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface di, int w) {
                                    MeshTest.stopAll();
                                    renderMeshBanner();
                                }
                            })
                            .setNeutralButton("Open", new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface di, int w) {
                                    startActivity(new Intent(MainActivity.this, MeshTestingActivity.class));
                                }
                            })
                            .setNegativeButton("Keep running", null).show();
                }
            });
            addContentView(meshBanner, new android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, android.view.Gravity.TOP));
        }
        meshBanner.setText("● " + t + "   [ STOP ]");
        meshBanner.setVisibility(View.VISIBLE);
        meshBanner.bringToFront();
    }

    private TextView halowBar;
    private int halowBarH;

    /** Under the title bar: my node's HaLow state (green on, red off) once the HaLow toggle has been used; the screen moves down for it. */
    private void renderHalowBar() {
        android.widget.FrameLayout content = (android.widget.FrameLayout) findViewById(android.R.id.content);
        if (content == null || content.getChildCount() == 0) return;
        Object[] b = HalowToggle.bar(this);
        View screen = content.getChildAt(0);
        if (halowBar == null && b == null) return;
        if (halowBar == null) {
            float d = getResources().getDisplayMetrics().density;
            halowBarH = (int) (28 * d);
            halowBar = new TextView(this);
            halowBar.setTextColor(0xffffffff);
            halowBar.setTextSize(14);
            halowBar.setSingleLine(true);
            halowBar.setEllipsize(android.text.TextUtils.TruncateAt.END);
            halowBar.setGravity(android.view.Gravity.CENTER_VERTICAL);
            halowBar.setPadding((int) (10 * d), 0, (int) (10 * d), 0);
            halowBar.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    HalowToggle.dialog(MainActivity.this); // opens the dialog only: the buttons work straight away, nothing is sent by the tap
                }
            });
            content.addView(halowBar, new android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    halowBarH, android.view.Gravity.TOP));
        }
        int want = b == null ? 0 : halowBarH;
        if (screen != halowBar && screen.getLayoutParams() instanceof android.view.ViewGroup.MarginLayoutParams) {
            android.view.ViewGroup.MarginLayoutParams lp = (android.view.ViewGroup.MarginLayoutParams) screen.getLayoutParams();
            if (lp.topMargin != want) {
                lp.topMargin = want;
                screen.setLayoutParams(lp);
            }
        }
        if (b == null) {
            halowBar.setVisibility(View.GONE);
            return;
        }
        halowBar.setText((String) b[0]);
        halowBar.setBackgroundColor((Integer) b[1]);
        halowBar.setVisibility(View.VISIBLE);
    }

    /** A smaller button beside PTT: type a message that every phone on the channel reads aloud. */
    private void addSayButton() {
        if (!(ptt.getParent() instanceof LinearLayout)) return;
        LinearLayout row = (LinearLayout) ptt.getParent();
        float d = getResources().getDisplayMetrics().density;
        Button say = new Button(this);
        sayButton = say;
        say.setAllCaps(false);
        say.setText(row.getOrientation() == LinearLayout.HORIZONTAL ? "Text as\nvoice" : "Text as voice");
        say.setTextSize(14);
        say.setContentDescription("Send text as voice");
        say.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                askSay(-1);
            }
        });
        LinearLayout.LayoutParams lp = row.getOrientation() == LinearLayout.HORIZONTAL
                ? new LinearLayout.LayoutParams((int) (88 * d), LinearLayout.LayoutParams.MATCH_PARENT)
                : new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (int) (52 * d));
        row.addView(say, row.indexOfChild(ptt) + 1, lp);
    }

    private Button sayButton;

    /** slot -1: the channel on air; otherwise a pinned listened channel. */
    private void askSay(final int slot) {
        float d = getResources().getDisplayMetrics().density;
        final EditText text = new EditText(this);
        text.setHint(slot < 0 ? "Read aloud on every phone on the channel" : "Read aloud on every phone on " + label(slot));
        android.widget.FrameLayout box = new android.widget.FrameLayout(this);
        box.setPadding((int) (20 * d), (int) (8 * d), (int) (20 * d), 0);
        box.addView(text);
        new AlertDialog.Builder(this).setTitle(slot < 0 ? "Text as voice" : "Text as voice on " + label(slot)).setView(box)
                .setPositiveButton("Send", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int w) {
                        String t = text.getText().toString().trim();
                        if (t.length() == 0) return;
                        if (t.length() > 400) t = t.substring(0, 400);
                        RadioService s = RadioService.instance();
                        if (prefs.radioSilent()) {
                            Toast.makeText(MainActivity.this, "Radio silent: not sent", Toast.LENGTH_SHORT).show();
                        } else if (slot >= 0) {
                            if (s == null || !s.sendTextTo(slot, RadioService.SAY + t))
                                Toast.makeText(MainActivity.this, "Not listening to " + label(slot) + " right now", Toast.LENGTH_SHORT).show();
                        } else if (s == null || s.messages() == null || !s.messages().sendText(RadioService.SAY + t)) {
                            Toast.makeText(MainActivity.this, "Join a channel first", Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void showChannelQr() {
        showChannelQr(this, slot);
    }
    /** Shows the QR that carries a channel's name (the passcode). Also used from Settings. */
    static void showChannelQr(Activity a, int slot) {
        if (slot == Prefs.SLOT_CLOUD) { // the cloud group has its own link (with its relay)
            a.startActivity(new android.content.Intent(a, CloudGroupActivity.class));
            return;
        }
        String name = new Prefs(a).channel(slot);
        if (name.length() == 0) {
            Toast.makeText(a, "Set a channel name in Settings first", Toast.LENGTH_SHORT).show();
            return;
        }
        String letter = slot == Prefs.SLOT_B ? "B" : slot == Prefs.SLOT_PUBLIC ? "P" : "A";
        ArrayList<String> p = new ArrayList<String>();
        p.add(CHANNEL_QR_PREFIX + letter + "|" + name);
        ArrayList<String> t = new ArrayList<String>();
        t.add(label(slot) + " (this QR is the passcode)");
        QrShowActivity.start(a, p, t, null);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (AnchorButton.onSelected(this, item)) return true;
        int id = item.getItemId();
        if ((id == MENU_SETTINGS || id == MENU_DRYAD || id == MENU_CHANNEL_QR || id == MENU_SCAN || id == MENU_OPENMANET || id == MENU_MESHCTL)
                && blockedByLock()) {
            return true;
        }
        if (id == MENU_SETTINGS) {
            startActivity(new Intent(this, SettingsActivity.class));
        } else if (id == MENU_ABOUT) {
            startActivity(new Intent(this, AboutActivity.class));
        } else if (id == MENU_EXIT) {
            confirmExit();
        } else if (id == MENU_STREAMS) {
            startActivity(new Intent(this, StreamsActivity.class));
        } else if (id == MENU_NOMAD) {
            startActivity(new Intent(this, NomadActivity.class));
        } else if (id == MENU_HOME_TOGGLE) {
            // Map home -> buttons home -> commander view (wide landscape screens such as a TV) -> map home…
            android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
            if (builtCommander) {
                sp.edit().putBoolean("homeCommander", false).commit();
                prefs.setHomeMap(true);
            } else if (mapHome) {
                prefs.setHomeMap(false);
            } else if (wideLandscape()) {
                sp.edit().putBoolean("homeCommander", true).commit();
            } else {
                prefs.setHomeMap(true);
            }
            recreate();
        } else if (id == MENU_MORE) {
            showMore();
        } else if (id == MENU_SHORTCUTS) {
            showShortcuts();
        } else if (id == MENU_TOP_CHAT) {
            startActivity(new Intent(this, ChatActivity.class));
        } else if (id == MENU_TOP_BLACK) {
            if (LightDiscipline.legacyBlackout(this)) Toast.makeText(this, "Double-tap to wake", Toast.LENGTH_SHORT).show();
            LightDiscipline.blackout(this);
        } else if (id == MENU_VIDEOS) {
            startActivity(new Intent(this, TacticalVideoActivity.class));
        } else if (id == MENU_TV_MENU) {
            showMenuList();
        } else if (id == MENU_TV) {
            startActivity(new Intent(this, TvActivity.class));
        } else if (id == MENU_GATEWAY) {
            startActivity(new Intent(this, org.communitycomms.app.omt.OmtActivity.class).putExtra(org.communitycomms.app.omt.OmtActivity.EXTRA_TAB, 0));
        } else if (id == MENU_INTERCOM) {
            IntercomActivity.showFullRadio = false;
            startActivity(new Intent(this, IntercomActivity.class));
        } else if (id == MENU_AUDIO) {
            startActivity(new Intent(this, AudioActivity.class));
        } else if (id == MENU_CHAT) {
            startActivity(new Intent(this, ChatActivity.class));
        } else if (id == MENU_CHANNEL_QR) {
            PinLock.require(this, "Enter your PIN to show the channel QR code.", new PinLock.Done() {
                @Override
                public void onUnlocked() {
                    showChannelQr();
                }
            }, null);
        } else if (id == MENU_CALENDAR) {
            startActivity(new Intent(this, CalendarActivity.class));
        } else if (id == MENU_BLUETTI) {
            startActivity(new Intent(this, BatteryActivity.class));
        } else if (id == MENU_RELAY_ADMIN) {
            startActivity(new Intent(this, RelayAdminActivity.class));
        } else if (id == MENU_MESHCTL) {
            startActivity(new Intent(this, org.communitycomms.app.omt.OmtActivity.class).putExtra(org.communitycomms.app.omt.OmtActivity.EXTRA_TAB, 1));
        } else if (id == MENU_MESHRADIO) {
            MeshRadioActivity.open(this);
        } else if (id == MENU_CAST) {
            castScreen(this);
        } else if (id == MENU_TASKS) {
            startActivity(new Intent(this, TasksActivity.class));
        } else if (id == MENU_ARRAY) {
            startActivity(new Intent(this, ChannelArrayActivity.class));
        } else if (id == MENU_REPORT_UP) {
            startActivity(new Intent(this, ReportUpActivity.class));
        } else if (id == MENU_BLACKOUT) {
            LightDiscipline.blackout(this);
        } else if (id == MENU_RED) {
            boolean on = !LightDiscipline.redMode(this);
            LightDiscipline.setRedMode(this, on);
            item.setChecked(on);
        } else if (id == MENU_OPENMANET) {
            openOpenManet();
        } else if (id == MENU_FILES) {
            startActivity(new Intent(this, FilesActivity.class));
        } else if (id == MENU_SCAN) {
            startActivity(new Intent(this, QrScanActivity.class));
        } else if (id == MENU_DRYAD) {
            startActivity(new Intent(this, DryadActivity.class));
        } else if (id == MENU_PIGPEN) {
            startActivity(new Intent(this, PigpenActivity.class));
        } else {
            return super.onOptionsItemSelected(item);
        }
        return true;
    }

    // ---- PTT ----

    // ---- call and radio silent ----

    /** Call asks first: a radio call (rings, replies go to everyone) or a private call (one person, only you two hear). */
    private void callEveryone() {
        if (prefs.radioSilent()) {
            Toast.makeText(this, "Radio silent: call not sent", Toast.LENGTH_SHORT).show();
            return;
        }
        RadioEngine e = engine();
        if (e == null) {
            Toast.makeText(this, "Join a channel first", Toast.LENGTH_SHORT).show();
            return;
        }
        if (PrivateCall.busy()) { // back to the call screen
            startActivity(new android.content.Intent(this, PrivateCallActivity.class).putExtra(PrivateCallActivity.EXTRA_OUT, true));
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Call")
                .setItems(new String[]{"Radio call (everyone)\nRings their phones; they acknowledge and replies go to everyone",
                        "Private call (one person)\nOnly you two hear it; if they do not answer, leave a voice message or text"},
                        new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int which) {
                                if (which == 0) radioCall();
                                else privateCall();
                            }
                        })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** Private call: anyone whose private key is known; those on the channel now first. */
    private void privateCall() {
        RadioEngine e = engine();
        if (e == null) return;
        final List<String> all = PrivateCall.callable();
        long now = System.currentTimeMillis();
        final List<String> names = new ArrayList<String>();
        List<String> labels = new ArrayList<String>();
        for (int pass = 0; pass < 2; pass++) {
            for (String n : all) {
                boolean on = false;
                for (RadioEngine.Station s : e.stations()) on |= s.name.equalsIgnoreCase(n) && now - s.lastSeenMs < Contacts.ONLINE_MS;
                if (on != (pass == 0)) continue;
                names.add(n);
                labels.add(n + (on ? "  (on " + label(slot) + " now)" : "  (not heard now)"));
            }
        }
        if (names.isEmpty()) {
            Toast.makeText(this, "Nobody's private key is known yet: it arrives within a minute of them joining a channel with you", Toast.LENGTH_LONG).show();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Private call to")
                .setItems(labels.toArray(new String[0]), new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        PrivateCallActivity.call(MainActivity.this, names.get(which));
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** Radio call: everyone, or one person on the channel (replies still go to everyone). */
    private void radioCall() {
        RadioEngine e = engine();
        if (e == null) return;
        final List<String> who = new ArrayList<String>();
        long now = System.currentTimeMillis();
        for (RadioEngine.Station s : e.stations()) {
            if (now - s.lastSeenMs < Contacts.ONLINE_MS && !who.contains(s.name)) who.add(s.name);
        }
        Collections.sort(who, String.CASE_INSENSITIVE_ORDER);
        final List<String> items = new ArrayList<String>();
        items.add("Everyone on " + label(slot));
        for (String n : who) items.add(n);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Radio call (rings their phone)")
                .setItems(items.toArray(new String[0]), new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        String target = which == 0 ? null : who.get(which - 1);
                        if (service == null || !service.sendCall(target)) {
                            Toast.makeText(MainActivity.this, "Not sent: join a channel first", Toast.LENGTH_SHORT).show();
                        } else {
                            Toast.makeText(MainActivity.this, target == null ? "Calling everyone on " + label(slot)
                                    : "Calling " + target, Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void toggleRadioSilent() {
        if (!prefs.radioSilent()) {
            setTransmit(false);
            prefs.setRadioSilent(true);
            renderSilent();
            Toast.makeText(this, "Radio silent: receive only, nothing is sent", Toast.LENGTH_LONG).show();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("End radio silence?")
                .setMessage("The phone will transmit again: voice, messages, positions, acks and catch-up sync.")
                .setPositiveButton("Transmit again", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        prefs.setRadioSilent(false);
                        renderSilent();
                        if (ptt.isEnabled()) onTransmitChanged(false); // restore the PTT label
                    }
                })
                .setNegativeButton("Stay silent", null)
                .show();
    }

    // ---- settings from another phone ----

    private void checkPendingConfig() {
        java.io.File f = ConfigShare.pending;
        if (f == null) return;
        ConfigShare.pending = null;
        ConfigShare.offerApply(this, f, ConfigShare.pendingFrom, new Runnable() {
            @Override
            public void run() {
                // New channels / options: rebuild the screen; onResume re-joins with the new settings.
                slot = prefs.activeSlot();
                recreate();
            }
        });
    }

    // ---- which channels have a button on the home screen (the eyes on the Channels page) ----

    private void renderSlots() {
        // Simple modes: just the private channel (A) and Public.
        if (!prefs.simple()) {
            homeSlots = prefs.homeSlots();
        } else { // Private (A), Public and the Cloud group, each with its eye on the Keys page
            List<Integer> l = new ArrayList<Integer>();
            if (prefs.shown(Prefs.SLOT_A)) l.add(Prefs.SLOT_A);
            if (prefs.showPublic()) l.add(Prefs.SLOT_PUBLIC);
            if (prefs.shown(Prefs.SLOT_CLOUD)) l.add(Prefs.SLOT_CLOUD);
            homeSlots = new int[l.size()];
            for (int i = 0; i < homeSlots.length; i++) homeSlots[i] = l.get(i);
        }
        for (int i = 0; i < SLOT_IDS.length; i++) {
            android.widget.RadioButton rb = (android.widget.RadioButton) findViewById(SLOT_IDS[i]);
            if (i >= homeSlots.length) {
                rb.setVisibility(View.GONE);
                continue;
            }
            int s = homeSlots[i];
            rb.setVisibility(View.VISIBLE);
            boolean cloudIcon = s == Prefs.SLOT_CLOUD && mapHome; // short label: a little cloud, not "Cld"
            rb.setText(cloudIcon ? "" : s == Prefs.SLOT_PUBLIC ? (mapHome ? "Pub" : "Public")
                    : s == Prefs.SLOT_OPENMANET ? (mapHome ? "OM/TAK" : "OM/TAK*")
                    : s == Prefs.SLOT_CLOUD ? "Cloud"
                    : s == Prefs.SLOT_A && prefs.simple() ? "Private" : Prefs.letter(s));
            rb.setCompoundDrawables(null, null, cloudIcon
                    ? CloudIcon.drawable(this, (int) (rb.getTextSize() * 1.1f), rb.getCurrentTextColor()) : null, null);
            rb.setContentDescription(cloudIcon ? "Cloud group" : null);
        }
        showChecked(); // the channel on air may have no button now: then none is ticked
        shownWatch = "";
    }

    // ---- first start: name, public key, first DRYAD sheet ----

    private void firstStartWizard() {
        if (prefs.setupDone()) return;
        android.content.SharedPreferences wz = getSharedPreferences("settings", MODE_PRIVATE);
        boolean rerun = wz.getBoolean("rerunWizard", false); // Settings > Run the setup wizard again
        if (rerun) wz.edit().putBoolean("rerunWizard", false).commit();
        if (!rerun && prefs.channel(Prefs.SLOT_A).length() > 0) { // already set up before the wizard existed
            prefs.setSetupDone();
            return;
        }
        wz.edit().putBoolean("wizardSummary", true).commit(); // the closing summary, once the wizard is done
        wizardQuickSet(); // a setup QR code first: it can set the callsign too
    }

    /** Callsign and units (skipped when a setup QR code set the callsign). */
    private void wizardName(final Runnable next) {
        final EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setText(prefs.callsign());
        name.setSelectAllOnFocus(true);
        name.setEnabled(!prefs.nameLocked()); // set and locked by a setup QR code
        // Units below the callsign: metric by default.
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(name);
        final android.widget.RadioGroup units = new android.widget.RadioGroup(this);
        units.setOrientation(LinearLayout.HORIZONTAL);
        final android.widget.RadioButton metric = new android.widget.RadioButton(this), imperial = new android.widget.RadioButton(this);
        metric.setText("Metric (m, km)");
        imperial.setText("Imperial (ft, mi)");
        units.addView(metric);
        units.addView(imperial);
        metric.setId(1);
        imperial.setId(2);
        units.check(org.communitycomms.app.geo.Geo.imperial ? 2 : 1);
        box.addView(units);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Your callsign")
                .setMessage("The name others see when you talk or send, and the units for distances. You can change "
                        + "both later in Settings.")
                .setView(pad(box))
                .setCancelable(false)
                .setPositiveButton("Next", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        String n = name.getText().toString().trim();
                        if (n.length() > 0 && !prefs.nameLocked()) prefs.setCallsign(n);
                        org.communitycomms.app.geo.Geo.setImperial(MainActivity.this, units.getCheckedRadioButtonId() == 2);
                        next.run();
                    }
                })
                .show();
    }

    /** A phone setup QR code (LAN storage admin page, or another phone) sets everything at once. */
    /** New installs start in burst voice; this page says so and offers live voice instead. */
    private void wizardBurst(final Runnable next) {
        if (!prefs.hasBurstChoice()) prefs.setBurstVoice(true);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Voice: burst mode")
                .setMessage("Each press of PTT is recorded, squeezed small and sent as one clip when you let go. It "
                        + "arrives a moment later than live voice, but gets through more reliably, saves battery and "
                        + "works with the power saving and silence features.\n\nLive voice is heard as you speak. "
                        + "You can change this any time in Settings > Voice and PTT. The OpenMANET / TAK talk group always "
                        + "uses live voice.")
                .setCancelable(false)
                .setPositiveButton("Keep burst (recommended)", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        prefs.setBurstVoice(true);
                        wizardRecord(next);
                    }
                })
                .setNegativeButton("Use live voice", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        prefs.setBurstVoice(false);
                        wizardRecord(next);
                    }
                })
                .show();
    }

    /** A stamp offered once per wizard run (Not now goes on to the QR code step). */
    private boolean stampAsked;

    /**
     * This APK came stamped from a LAN server (a site or personal APK): offer to set up from it. Stage 1 is the
     * stamp (callsign, update address, Public key, a cloud group); stage 2 fetches the rest from the server. Asked
     * every time (also after the app's own wipe), never applied silently.
     */
    private boolean wizardStamp() {
        if (stampAsked || !StampSetup.available(this)) return false;
        stampAsked = true;
        StampSetup.run(this, new Runnable() {
            @Override
            public void run() {
                if (prefs.nameLocked() || getSharedPreferences("settings", MODE_PRIVATE).getBoolean("qrSetCall", false)) {
                    recreate();
                } else {
                    wizardName(new Runnable() {
                        @Override
                        public void run() {
                            recreate();
                        }
                    });
                }
            }
        }, new Runnable() {
            @Override
            public void run() {
                wizardQuickSet();
            }
        });
        return true;
    }
    private void wizardQuickSet() {
        if (wizardStamp()) return;
        new android.app.AlertDialog.Builder(this)
                .setTitle("Welcome: quick set from a QR code")
                .setMessage("Has your group given you a phone setup QR code? It is on the LAN storage's admin page, or "
                        + "another phone shows it (Settings > Phone setup QR code). Scanning it sets everything in one go: "
                        + "the device role, group type, channels, Cloud Server, tunnel, LAN storage and the group's defaults.")
                .setCancelable(false)
                .setPositiveButton("Scan QR code", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        startActivityForResult(new android.content.Intent(MainActivity.this, QrScanActivity.class)
                                .putExtra(QrScanActivity.EXTRA_SETUP_ONLY, true), REQ_SETUP_QR);
                    }
                })
                .setNegativeButton("No code: set up by hand", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        wizardName(new Runnable() {
                            @Override
                            public void run() {
                                wizardRole();
                            }
                        });
                    }
                })
                .show();
    }

    /** Before the mode choice: what DRYAD sheets are for, and what Simple modes give up. */
    private void wizardAboutModes() {
        final float d = getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        String[][] modes = {
                {"Walkie (simplest)", "One page: a map, a big round push-to-talk button, and Status, Share location, Add POI and "
                        + "Chat around it. One channel. YCC or TAK. Like a walkie-talkie with a map."},
                {"Simple", "One private key for your group, plus Public and the Cloud group. Quick buttons that suit your "
                        + "group type (Scouts, Staff, 4WD, convoy, camping) and the full map. No DRYAD sheets to manage."},
                {"Advanced", "Channels A to H, listening to several at once, DRYAD sheets (encryption, secure messages, "
                        + "channel names), Pigpen and Enigma, and every tool and setting."}};
        for (int i = 0; i < modes.length; i++) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(0, (int) (6 * d), 0, (int) (6 * d));
            row.addView(new ModePicture(this, i), new LinearLayout.LayoutParams((int) (54 * d), (int) (86 * d)));
            TextView t = new TextView(this);
            android.text.SpannableString s = new android.text.SpannableString(modes[i][0] + "\n" + modes[i][1]);
            s.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, modes[i][0].length(), 0);
            s.setSpan(new android.text.style.ForegroundColorSpan(0xfff0c75e), 0, modes[i][0].length(), 0);
            t.setText(s);
            t.setTextSize(14);
            t.setPadding((int) (12 * d), 0, 0, 0);
            row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            box.addView(row);
        }
        TextView end = new TextView(this);
        end.setText("You can switch any time: Walkie's Settings > Advanced modes, or Settings > Me > Group type.");
        end.setTextSize(12);
        end.setTextColor(0xff99aabb);
        end.setPadding(0, (int) (6 * d), 0, 0);
        box.addView(end);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(box);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Walkie, Simple or Advanced")
                .setView(pad(sv))
                .setCancelable(false)
                .setPositiveButton("Next", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        wizardMode();
                    }
                })
                .show();
    }

    @Override
    protected void onActivityResult(int req, int res, android.content.Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_WALKIE_SCAN) {
            if (res == RESULT_OK && data != null) walkieScanned(data.getStringExtra(QrScanActivity.EXTRA_RESULT));
            return;
        }
        if (req != REQ_SETUP_QR) return;
        if (res == RESULT_OK && prefs.setupDone()) {
            android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
            if (sp.getBoolean("qrSetCall", false) || prefs.nameLocked()) {
                recreate(); // the new channels and settings show at once
            } else { // the code had no callsign: ask for it, then show the new setup
                wizardName(new Runnable() {
                    @Override
                    public void run() {
                        recreate();
                    }
                });
            }
        } else {
            wizardQuickSet(); // came back without a code: ask again (or skip)
        }
    }

    /**
     * End of setup (once, after the wizard and the Permissions screen): offer the black screen, which
     * keeps the app in front, because a closed or backgrounded app may miss live messages.
     */
    /**
     * Commander view: "X has been offline for Y min and missed N messages on B. Send?" for 10 s.
     * Send puts everything since then on the channel again; others drop what they already have.
     */
    private final RadioService.MissedListener missedOffer = new RadioService.MissedListener() {
        @Override
        public void onMissedWhileOffline(final String name, final int minutes, final int count, final String channel,
                                         final long since) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (isFinishing() || (missedAsk != null && missedAsk.isShowing())) return;
                    missedAsk = new android.app.AlertDialog.Builder(MainActivity.this)
                            .setTitle(name + " is back")
                            .setMessage(name + " has been offline for " + Math.max(1, minutes) + " min and missed " + count
                                    + " message" + (count == 1 ? "" : "s") + " on " + channel + ". Send?")
                            .setPositiveButton("Send", new android.content.DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(android.content.DialogInterface d, int w) {
                                    RadioService rs = service;
                                    if (rs != null) rs.sendMissedSince(since);
                                    Toast.makeText(MainActivity.this, "Sending what " + name + " missed", Toast.LENGTH_SHORT).show();
                                }
                            })
                            .setNeutralButton("Don't ask again", new android.content.DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(android.content.DialogInterface d, int w) {
                                    prefs.setOfferMissed(false);
                                    Toast.makeText(MainActivity.this, "Turned off (Settings, below Record all voice)",
                                            Toast.LENGTH_LONG).show();
                                }
                            })
                            .setNegativeButton("Not now", null)
                            .show();
                    final android.app.AlertDialog shown = missedAsk;
                    handler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (shown.isShowing()) shown.dismiss(); // gone by itself after 10 s
                        }
                    }, 10000);
                }
            });
        }
    };
    private android.app.AlertDialog missedAsk;

    /** The setup question on screen (one at a time). */
    private android.app.AlertDialog setupAsk;

    /** Location: share when asked (or automatically), how far to obscure it, and Public / Cloud sharing (off). */
    private void wizardLocation(final Runnable next) {
        final float d = getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final android.widget.CheckBox auto = new android.widget.CheckBox(this);
        auto.setText("Share automatically when someone on my private channels asks (30 minutes). Off: I am asked each time.");
        auto.setChecked(RadioService.autoAcceptLocation(this));
        box.addView(auto);
        TextView ol = new TextView(this);
        ol.setText("Obscure my position (others get a spot up to this far away):");
        ol.setPadding(0, (int) (10 * d), 0, 0);
        box.addView(ol);
        final int[] metres = {0, 500, 1000, 2000, 5000, 10000};
        String[] labels = {"Exact position", "Up to 500 m", "Up to 1 km", "Up to 2 km (default)", "Up to 5 km", "Up to 10 km"};
        final android.widget.Spinner obs = new android.widget.Spinner(this);
        android.widget.ArrayAdapter<String> ad = new android.widget.ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, labels);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        obs.setAdapter(ad);
        int now = org.communitycomms.app.geo.FakeGps.obscureM(this), sel = 3;
        for (int i = 0; i < metres.length; i++) if (metres[i] == now) sel = i;
        obs.setSelection(sel);
        box.addView(obs);
        final android.widget.CheckBox pub = new android.widget.CheckBox(this);
        pub.setText("Share my location with Public and cloud groups (anyone there could see it)");
        pub.setChecked(prefs.shareLocationPublic());
        box.addView(pub);
        new android.app.AlertDialog.Builder(this).setTitle("Location")
                .setView(pad(box)).setCancelable(false)
                .setPositiveButton("Next", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface di, int w) {
                        getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("autoAcceptLocation", auto.isChecked()).commit();
                        org.communitycomms.app.geo.FakeGps.setObscureM(MainActivity.this, metres[Math.max(0, obs.getSelectedItemPosition())]);
                        prefs.setShareLocationPublic(pub.isChecked());
                        next.run();
                    }
                }).show();
    }

    /**
     * Data control: Always online (default for simple group types), User control (default for Advanced: then the
     * Maps question) or Offline. Skipped when the group's server set and locked it.
     */
    private void wizardData(boolean advanced, final Runnable next) {
        if (DataControl.locked(this)) {
            next.run();
            return;
        }
        final float d = getResources().getDisplayMetrics().density;
        boolean given = getSharedPreferences("settings", MODE_PRIVATE).contains("dataMode");
        int def = given ? DataControl.mode(this) : advanced ? DataControl.USER : DataControl.ONLINE;
        final android.widget.RadioGroup g = new android.widget.RadioGroup(this);
        String[] text = {"User control: I choose each setting (online maps next)",
                "Always online: online maps, update checks and live feeds, and the relay over mobile data without asking (unlimited data)",
                "Offline: nothing from the internet; my WiFi / MANET and LAN server still work"};
        for (int m : new int[]{DataControl.ONLINE, DataControl.USER, DataControl.OFFLINE}) {
            android.widget.RadioButton b = new android.widget.RadioButton(this);
            b.setId(100 + m);
            b.setText(text[m]);
            b.setPadding(b.getPaddingLeft(), (int) (6 * d), 0, (int) (6 * d));
            g.addView(b);
        }
        g.check(100 + def);
        new android.app.AlertDialog.Builder(this).setTitle("How should the app use mobile data?")
                .setMessage("Change it any time: Shortcuts > Data.")
                .setView(pad(g)).setCancelable(false)
                .setPositiveButton("Next", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface di, int w) {
                        int m = g.getCheckedRadioButtonId() - 100;
                        DataControl.set(MainActivity.this, m, null);
                        if (m == DataControl.USER) wizardMaps(next);
                        else next.run();
                    }
                }).show();
    }

    /** Maps: where tiles come from (the LAN cache, online when there is internet, or ask), and how to get an area offline. */
    private void wizardMaps(final Runnable next) {
        final org.communitycomms.app.geo.MapPrefs mp = new org.communitycomms.app.geo.MapPrefs(this);
        boolean lan = new org.communitycomms.app.geo.LanTiles(this).configured();
        final android.widget.RadioGroup g = new android.widget.RadioGroup(this);
        final android.widget.RadioButton ask = new android.widget.RadioButton(this), online = new android.widget.RadioButton(this);
        ask.setText("Ask when the map has no offline tiles (recommended: the app stays offline unless you say)");
        online.setText("Always fetch online map tiles when there is internet");
        ask.setId(1);
        online.setId(2);
        g.addView(ask);
        g.addView(online);
        g.check(mp.onlineEnabled() ? 2 : 1);
        new android.app.AlertDialog.Builder(this).setTitle("Maps")
                .setMessage((lan ? "Map tiles come from your LAN maps cache when you are on its network.\n\n" : "")
                        + "To keep an area for use with no internet: Data / files > Data Tile Management (prefetch around a "
                        + "point or the current screen). T.REX topo maps are an Advanced feature.")
                .setView(pad(g)).setCancelable(false)
                .setPositiveButton("Next", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface di, int w) {
                        mp.setOnlineEnabled(g.getCheckedRadioButtonId() == 2);
                        next.run();
                    }
                }).show();
    }

    /** Once, after the wizard and the Permissions screen: what was set, and a setup QR code for the next device. */
    private boolean offerWizardSummary() {
        final android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
        if (!sp.getBoolean("wizardSummary", false)) return false;
        sp.edit().putBoolean("wizardSummary", false).commit();
        org.communitycomms.app.geo.QuickProfiles qp = new org.communitycomms.app.geo.QuickProfiles(this);
        StringBuilder s = new StringBuilder();
        s.append("Callsign: ").append(prefs.callsign()).append(prefs.nameLocked() ? " (locked)" : "").append('\n');
        s.append("Device role: ").append(prefs.roleName()).append(prefs.lead() ? ", team leader" : "").append('\n');
        s.append("Group type: ").append(Prefs.MODE_NAMES[prefs.appMode()]).append('\n');
        s.append("Profile: ").append(org.communitycomms.app.geo.QuickProfiles.NAMES[qp.profile()]).append('\n');
        s.append("Voice: ").append(prefs.burstVoice() ? "burst" : "live").append('\n');
        s.append("Anchored: ").append(prefs.anchor() ? "yes" : "no").append('\n');
        s.append("Data: ").append(DataControl.label(this)).append('\n');
        s.append("Channel A: ").append(prefs.channel(Prefs.SLOT_A).length() > 0 ? "set" : "not set").append('\n');
        String f = prefs.menusOn();
        s.append("Advanced and Region features: ").append(f.length() > 0 ? f.replace(",", ", ") : "none");
        s.append("\n\nChange any of these in Settings. The next device can copy this setup from a setup QR code.");
        setupAsk = new android.app.AlertDialog.Builder(this).setTitle("All set")
                .setMessage(s.toString())
                .setPositiveButton("Done", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        if (wizardBlackChanged) { // the home screen's Black screen button, chosen in the wizard
                            wizardBlackChanged = false;
                            recreate();
                        } else {
                            askBlackScreenOnce();
                        }
                    }
                })
                .setNeutralButton("Setup QR for the next device", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        SetupQr.show(MainActivity.this);
                    }
                })
                .setCancelable(false).show();
        return true;
    }

    private void askBlackScreenOnce() {        if (setupAsk != null && setupAsk.isShowing()) return;
        final android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
        if (!prefs.setupDone() || !sp.getBoolean("permissionsShown", false) || prefs.appMode() == Prefs.MODE_INTERCOM
                || prefs.walkie()) { // Walkie mode: its own page has the Black screen button and settings
            return;
        }
        if (offerWizardSummary()) return; // the black screen question comes after it
        if (sp.getBoolean("blackPromptShown", false)) {
            askRecordAllOnce();
            return;
        }
        sp.edit().putBoolean("blackPromptShown", true).commit();
        setupAsk = new android.app.AlertDialog.Builder(this)
                .setTitle("Keep the app on screen (black screen)")
                .setMessage("For live voice and messages, leave this app open on screen. The black screen turns the "
                        + "display black with the backlight off while the app stays in front and on air; double-tap "
                        + "to wake it.\n\nIf the app is closed, or another app is in front, Android may pause it and "
                        + "live voice and messages might not arrive reliably. When you come back, the app asks the "
                        + "others for what was sent meanwhile (messages, reports, map points, files) and shows it "
                        + "unread in Chat; live voice that was missed cannot be fetched.\n\nUse the black screen?")
                .setPositiveButton("After 1 min without a touch", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        prefs.setBlackAfterSec(60);
                        prefs.setBlackScreenButton(true);
                        prefs.setBlackAccepted();
                        Toast.makeText(MainActivity.this, "Black screen after 1 min; double-tap to wake. Change it in Settings.",
                                Toast.LENGTH_LONG).show();
                        recreate();
                    }
                })
                .setNeutralButton("Just a button", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        prefs.setBlackScreenButton(true);
                        prefs.setBlackAccepted();
                        recreate();
                    }
                })
                .setNegativeButton("Not now", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        askRecordAllOnce();
                    }
                })
                .setCancelable(false)
                .show();
    }

    /** Setup, after the black screen: Record all voice (on unless unticked), the same as the Settings option. */
    private void askRecordAllOnce() {
        final android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
        if (sp.getBoolean("recordPromptShown", false) || (setupAsk != null && setupAsk.isShowing())) return;
        recordDialog(null);
    }

    /** Setup wizard, after the voice page: Record all voice, then the black screen; nothing pops up after the wizard. */
    private void wizardRecord(final Runnable next) {
        recordDialog(new Runnable() {
            @Override
            public void run() {
                wizardBlack(next);
            }
        });
    }

    private boolean wizardBlackChanged;

    /** Setup wizard: the black screen question (once answered here, it is not asked again after setup). */
    private void wizardBlack(final Runnable next) {
        final android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
        if (sp.getBoolean("blackPromptShown", false) || prefs.appMode() == Prefs.MODE_INTERCOM) {
            next.run();
            return;
        }
        sp.edit().putBoolean("blackPromptShown", true).commit();
        new android.app.AlertDialog.Builder(this)
                .setTitle("Keep the app on screen (black screen)")
                .setMessage("For live voice and messages, leave this app open on screen. The black screen turns the "
                        + "display black with the backlight off while the app stays in front and on air; double-tap "
                        + "to wake it.\n\nIf the app is closed, or another app is in front, Android may pause it and "
                        + "live voice might be missed; messages are caught up when you come back.\n\nUse the black screen?")
                .setPositiveButton("After 1 min without a touch", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        prefs.setBlackAfterSec(60);
                        prefs.setBlackScreenButton(true);
                        prefs.setBlackAccepted();
                        wizardBlackChanged = true;
                        next.run();
                    }
                })
                .setNeutralButton("Just a button", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        prefs.setBlackScreenButton(true);
                        prefs.setBlackAccepted();
                        wizardBlackChanged = true;
                        next.run();
                    }
                })
                .setNegativeButton("Not now", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        next.run();
                    }
                })
                .setCancelable(false)
                .show();
    }

    private void recordDialog(final Runnable next) {
        final android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
        sp.edit().putBoolean("recordPromptShown", true).commit();
        final android.widget.CheckBox box = new android.widget.CheckBox(this);
        box.setText(R.string.record_all);
        box.setChecked(true);
        // With Record all voice: also catch up on missed messages when coming back (Settings, below it).
        final android.widget.CheckBox missed = new android.widget.CheckBox(this);
        missed.setText("Request catch-ups (missed messages and voice) on my channels, not Public. Each channel has this tick on the Channels page.");
        missed.setChecked(true);
        box.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                missed.setVisibility(on ? View.VISIBLE : View.GONE);
            }
        });
        android.widget.LinearLayout boxes = new android.widget.LinearLayout(this);
        boxes.setOrientation(android.widget.LinearLayout.VERTICAL);
        boxes.addView(box);
        boxes.addView(missed);
        setupAsk = new android.app.AlertDialog.Builder(this)
                .setTitle("Record all voice")
                .setMessage("Saves every transmission on your channels (heard and sent) to Chat as a recording, so "
                        + "you can play back anything you missed, for example while the app was in the background. "
                        + "About 1 MB a minute; Clear mission data removes them.\n\nThis sets the option "
                        + "Settings > \"Record all voice\", where you can change it at any time.")
                .setView(pad(boxes))
                .setPositiveButton("OK", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        prefs.setRecordAllVoice(box.isChecked());
                        if (box.isChecked()) {
                            for (int s : Prefs.order()) {
                                if (s != Prefs.SLOT_PUBLIC && s != Prefs.SLOT_OPENMANET) prefs.setChannelCatchUp(s, missed.isChecked());
                            }
                        }
                        if (next != null) next.run();
                        else Toast.makeText(MainActivity.this, box.isChecked() ? "Recording all voice (Settings to change)"
                                : "Not recording all voice (Settings to change)", Toast.LENGTH_SHORT).show();
                    }
                })
                .setCancelable(false)
                .show();
    }

    /** Role first: what this device is for. Phone radio goes on to the group type; the others have fixed homes. */
    private void wizardRole() {
        final int[] pick = {prefs.roleIndex()};
        keepButtons(new android.app.AlertDialog.Builder(this)
                .setTitle("What is this device for?")
                .setCancelable(false)
                .setSingleChoiceItems(RoleDefaults.roleList(this), pick[0], new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        pick[0] = which;
                    }
                })
                .setPositiveButton("Next", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        String role = Prefs.ROLE_KEYS[pick[0]];
                        RoleDefaults.apply(MainActivity.this, role, true);
                        prefs.setRole(role);
                        if (Prefs.ROLE_CAMERA.equals(role) || Prefs.ROLE_GATEWAY.equals(role)) {
                            getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("roleSetupOffer", true).commit();
                        }
                        if (Prefs.ROLE_PHONE.equals(role)) {
                            wizardAboutModes(); // then the group type
                        } else if (Prefs.ROLE_INTERCOM.equals(role)) {
                            applyMode(MainActivity.this, Prefs.MODE_INTERCOM);
                            wizardBurst(new Runnable() {
                                @Override
                                public void run() {
                                    wizardPower(new Runnable() {
                                        @Override
                                        public void run() {
                                            wizardPrivateKey();
                                        }
                                    });
                                }
                            });
                        } else {
                            applyMode(MainActivity.this, Prefs.MODE_ADVANCED);
                            afterGroup(true);
                        }
                    }
                })
                .show());
    }

    /**
     * A long list can push a dialog's buttons off a short, wide screen (a 1080p TV): then the list is cut down so
     * Next shows. Where the buttons already show (phones), nothing changes.
     */
    static android.app.AlertDialog keepButtons(final android.app.AlertDialog dlg) {
        final android.widget.ListView lv = dlg.getListView();
        final android.widget.Button b = dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
        if (lv == null || b == null) return dlg;
        lv.post(new Runnable() {
            @Override
            public void run() {
                int screen = dlg.getContext().getResources().getDisplayMetrics().heightPixels;
                int[] at = new int[2];
                b.getLocationOnScreen(at);
                if (b.getHeight() > 0 && at[1] + b.getHeight() <= screen) return;
                int want = Math.max(lv.getHeight() - Math.max(b.getHeight(), (int) (64 * dlg.getContext().getResources()
                        .getDisplayMetrics().density)) - Math.max(0, at[1] + b.getHeight() - screen), screen / 3);
                lv.getLayoutParams().height = want;
                lv.requestLayout();
            }
        });
        return dlg;
    }

    /** Quick button profiles offered in the wizard and their names (General first: the default). */
    static final int[] WIZARD_PROFILES = {org.communitycomms.app.geo.QuickProfiles.GENERAL, org.communitycomms.app.geo.QuickProfiles.FRIENDS,
            org.communitycomms.app.geo.QuickProfiles.SECURITY, org.communitycomms.app.geo.QuickProfiles.FIRE,
            org.communitycomms.app.geo.QuickProfiles.MILITARY, org.communitycomms.app.geo.QuickProfiles.EMERGENCY,
            org.communitycomms.app.geo.QuickProfiles.SCOUTS, org.communitycomms.app.geo.QuickProfiles.STAFF,
            org.communitycomms.app.geo.QuickProfiles.FOURWD, org.communitycomms.app.geo.QuickProfiles.CONVOY,
            org.communitycomms.app.geo.QuickProfiles.CAMPING};
    static final String[] WIZARD_PROFILE_NAMES = {"General (arrived, on my way, late, help now…)", "Friends and family (meet-ups, events)",
            "Security", "Firefighting", "Military", "Emergency services (response)", "Scouts", "Staff", "4WDing", "Friends convoy",
            "Caravan / camping"};
    private boolean profileChosen;

    /** Phone radio: Walkie, Simple or Advanced; for Simple and Advanced the quick button profile and "I lead a team". */
    private void wizardMode() {
        final float d = getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final android.widget.RadioGroup kind = new android.widget.RadioGroup(this);
        final android.widget.RadioButton walkie = new android.widget.RadioButton(this), adv = new android.widget.RadioButton(this),
                simple = new android.widget.RadioButton(this);
        walkie.setText("Walkie: one page, one channel, a big PTT (simplest)");
        simple.setText("Simple: one private key, Public and the Cloud group");
        adv.setText("Advanced: channels A to H, DRYAD sheets, every tool");
        walkie.setId(3);
        adv.setId(1);
        simple.setId(2);
        kind.addView(walkie);
        kind.addView(simple);
        kind.addView(adv);
        kind.check(prefs.walkie() ? 3 : prefs.simple() ? 2 : 1);
        box.addView(kind);
        final TextView pl = new TextView(this);
        pl.setText("Profile (the quick buttons and map points)");
        pl.setTextColor(0xfff0c75e);
        pl.setPadding(0, (int) (12 * d), 0, 0);
        box.addView(pl);
        final android.widget.Spinner prof = new android.widget.Spinner(this);
        android.widget.ArrayAdapter<String> ad = new android.widget.ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, WIZARD_PROFILE_NAMES);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        prof.setAdapter(ad);
        int cur = new org.communitycomms.app.geo.QuickProfiles(this).profile();
        for (int i = 0; i < WIZARD_PROFILES.length; i++) if (WIZARD_PROFILES[i] == cur) prof.setSelection(i);
        box.addView(prof);
        final android.widget.CheckBox lead = new android.widget.CheckBox(this);
        lead.setText("I lead a team (Channel array, Report to leaders, Tasks and notes, Calendar and notes)");
        lead.setChecked(prefs.lead());
        box.addView(lead);
        final Runnable showExtras = new Runnable() {
            @Override
            public void run() {
                int v = kind.getCheckedRadioButtonId() == 3 ? View.GONE : View.VISIBLE; // Walkie: nothing more to choose here
                pl.setVisibility(v);
                prof.setVisibility(v);
                lead.setVisibility(v);
            }
        };
        showExtras.run();
        kind.setOnCheckedChangeListener(new android.widget.RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.RadioGroup g, int id) {
                showExtras.run();
            }
        });
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(box);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Walkie, Simple or Advanced")
                .setCancelable(false)
                .setView(pad(sv))
                .setPositiveButton("Next", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface di, int w) {
                        if (kind.getCheckedRadioButtonId() == 3) {
                            wizardWalkie();
                            return;
                        }
                        int p = WIZARD_PROFILES[Math.max(0, prof.getSelectedItemPosition())];
                        boolean advanced = kind.getCheckedRadioButtonId() != 2;
                        int mode = Prefs.MODE_ADVANCED;
                        if (!advanced) { // a simple group type: the one that matches the profile, else General
                            mode = Prefs.MODE_GENERAL;
                            for (int m = Prefs.MODE_SCOUTS; m <= Prefs.MODE_CAMPING; m++) if (Prefs.profileForMode(m) == p) mode = m;
                        }
                        applyMode(MainActivity.this, mode);
                        new org.communitycomms.app.geo.QuickProfiles(MainActivity.this).setProfile(p);
                        profileChosen = true;
                        prefs.setLead(lead.isChecked());
                        if (lead.isChecked()) RoleDefaults.turnOnLeadFeatures(prefs);
                        renderQuick();
                        afterGroup(advanced);
                    }
                })
                .show();
    }
    // ---- Walkie mode's part of the wizard: YCC or TAK (Burst or Live for YCC), then the one channel ----

    private static final int REQ_WALKIE_SCAN = 4;

    private void wizardWalkie() {
        walkieWizard = true;
        applyMode(this, Prefs.MODE_WALKIE);
        final android.widget.RadioGroup g = new android.widget.RadioGroup(this);
        String[] names = {"YCC with burst voice (recommended): each press is sent as one clip when you let go",
                "YCC with live voice: heard as you speak",
                "TAK: the OpenMANET / TAK Vx talk group, TAK contacts and chat (NOT encrypted)"};
        for (int i = 0; i < names.length; i++) {
            android.widget.RadioButton r = new android.widget.RadioButton(this);
            r.setId(10 + i);
            r.setText(names[i]);
            r.setPadding(r.getPaddingLeft(), (int) (6 * getResources().getDisplayMetrics().density), 0, (int) (6 * getResources().getDisplayMetrics().density));
            g.addView(r);
        }
        g.check(prefs.walkieTak() ? 12 : prefs.hasBurstChoice() && !prefs.burstVoice() ? 11 : 10);
        new android.app.AlertDialog.Builder(this)
                .setTitle("YCC or TAK")
                .setMessage("YCC: encrypted voice, positions and chat with other YCC phones. TAK: works with OpenMANET "
                        + "Comms and TAK on the same mesh. Change it later in Walkie's Settings.")
                .setView(pad(g))
                .setCancelable(false)
                .setPositiveButton("Next", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        int id = g.getCheckedRadioButtonId();
                        WalkieActivity.applyKind(MainActivity.this, id == 12, id == 12 ? null : id == 10);
                        wizardWalkieKey();
                    }
                })
                .show();
    }

    private android.app.AlertDialog walkieKeyDialog;

    private void wizardWalkieKey() {
        final EditText key = new EditText(this);
        key.setSingleLine(true);
        key.setHint("e.g. three or four random words");
        key.setText(prefs.channel(Prefs.SLOT_A));
        final boolean tak = prefs.walkieTak();
        walkieKeyDialog = new android.app.AlertDialog.Builder(this)
                .setTitle("Your channel")
                .setMessage("Everyone in your group uses the same channel key (type it, or scan its QR code from another "
                        + "phone). It is the password for your channel: make it long and hard to guess. Make one picks a "
                        + "strong random key." + (tak ? "\n\nTAK mode talks on the TAK talk group; this key is for YCC "
                        + "phones' positions and can be left empty." : ""))
                .setView(pad(key))
                .setCancelable(false)
                .setPositiveButton("Done", null)
                .setNeutralButton("Make one", null)
                .setNegativeButton("Scan QR", null)
                .create();
        final android.app.AlertDialog dlg = walkieKeyDialog;
        dlg.setOnShowListener(new android.content.DialogInterface.OnShowListener() {
            @Override
            public void onShow(android.content.DialogInterface di) {
                dlg.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        key.setText(randomKey());
                    }
                });
                dlg.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        startActivityForResult(new Intent(MainActivity.this, QrScanActivity.class)
                                .putExtra(QrScanActivity.EXTRA_ANY_TEXT, true), REQ_WALKIE_SCAN);
                    }
                });
                dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String k = key.getText().toString().trim();
                        if (k.length() < 8 && !(tak && k.length() == 0)) {
                            Toast.makeText(MainActivity.this, "At least 8 characters (longer is safer)", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        prefs.setChannel(Prefs.SLOT_A, k);
                        dlg.dismiss();
                        wizardWalkieRelay();
                    }
                });
            }
        });
        dlg.show();
    }

    /** The scanner's answer for the Walkie channel step: a channel QR fills the key, a setup QR sets everything. */
    private void walkieScanned(String t) {
        if (t == null) return;
        if (t.startsWith(CHANNEL_QR_PREFIX)) {
            String[] f = t.substring(CHANNEL_QR_PREFIX.length()).split("\\|", 2);
            if (f.length == 2 && f[1].length() > 0) {
                prefs.setChannel(Prefs.SLOT_A, f[1]);
                if (walkieKeyDialog != null) walkieKeyDialog.dismiss();
                Toast.makeText(this, "Channel key set from the QR code", Toast.LENGTH_SHORT).show();
                walkieWizardDone();
                return;
            }
        }
        if (SetupQr.is(t)) {
            if (walkieKeyDialog != null) walkieKeyDialog.dismiss();
            SetupQr.offer(this, t, new Runnable() {
                @Override
                public void run() {
                    wizardWalkieKey();
                }
            }, new Runnable() {
                @Override
                public void run() {
                    walkieWizardDone();
                }
            });
            return;
        }
        Toast.makeText(this, "That is not a channel QR code from this app", Toast.LENGTH_LONG).show();
    }

    /** Walkie: an optional relay server; everything is then sent through it too (for patchy or separate networks). */
    private void wizardWalkieRelay() {
        final EditText addr = new EditText(this), key = new EditText(this);
        addr.setSingleLine(true);
        addr.setHint("Relay address, e.g. relay.example.org:47100");
        addr.setText(prefs.vpsServer());
        key.setSingleLine(true);
        key.setHint("Relay key");
        key.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(addr);
        box.addView(key);
        final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle("Relay server (optional)")
                .setMessage("If your group has a relay server (internet relay / Cloud Server), everything you send also goes "
                        + "through it, so people on another network or a patchy link still get it. Skip if you don't have one; "
                        + "it can be set later in Walkie's Settings.")
                .setView(pad(box))
                .setCancelable(false)
                .setPositiveButton("Save", null)
                .setNegativeButton("Skip", null)
                .create();
        dlg.setOnShowListener(new android.content.DialogInterface.OnShowListener() {
            @Override
            public void onShow(android.content.DialogInterface di) {
                dlg.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dlg.dismiss();
                        walkieWizardDone();
                    }
                });
                dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String a = addr.getText().toString().trim(), k = key.getText().toString().trim();
                        if (k.length() == 0) k = prefs.vpsKey();
                        if (!a.matches("[^\\s:]+:\\d{1,5}") || k.length() == 0) {
                            Toast.makeText(MainActivity.this, "Give the address as host:port, and the key (or Skip)", Toast.LENGTH_LONG).show();
                            return;
                        }
                        prefs.setVps("both", a, k);
                        dlg.dismiss();
                        walkieWizardDone();
                    }
                });
            }
        });
        dlg.show();
    }

    private void walkieWizardDone() {
        walkieWizard = false;
        getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("wizardSummary", false).commit();
        prefs.setSetupDone();
        WalkieActivity.rejoin = true;
        if (!showPermissionsOnce() && prefs.walkie()) {
            startActivity(new Intent(this, WalkieActivity.class));
        } else if (!prefs.walkie()) {
            recreate(); // a setup QR code chose another mode
        }
    }

    /** Small drawings of the three modes for the wizard: Walkie, Simple, Advanced. */
    static final class ModePicture extends View {
        private final int which;
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF r = new android.graphics.RectF();

        ModePicture(Context c, int which) {
            super(c);
            this.which = which;
        }

        @Override
        protected void onDraw(android.graphics.Canvas c) {
            float w = getWidth(), h = getHeight(), dd = getResources().getDisplayMetrics().density;
            r.set(2, 2, w - 2, h - 2);
            p.setStyle(android.graphics.Paint.Style.FILL);
            p.setColor(0xff11161b);
            c.drawRoundRect(r, 6 * dd, 6 * dd, p);
            p.setStyle(android.graphics.Paint.Style.STROKE);
            p.setStrokeWidth(dd);
            p.setColor(0xff8a96a3);
            c.drawRoundRect(r, 6 * dd, 6 * dd, p);
            p.setStyle(android.graphics.Paint.Style.FILL);
            float in = 5 * dd, top = in + 2, x0 = in + 2, x1 = w - in - 2;
            float mapB = which == 2 ? h * 0.38f : h * 0.52f;
            p.setColor(0xffcfd8c8);
            c.drawRect(x0, top, x1, mapB, p);
            p.setColor(0xff8fbf8f);
            c.drawRect(x0 + (x1 - x0) * 0.55f, top + 3 * dd, x1 - 2 * dd, top + (mapB - top) * 0.45f, p);
            p.setColor(0xff2979ff);
            c.drawCircle((x0 + x1) / 2, (top + mapB) / 2, 2.5f * dd, p);
            float y0 = mapB + 3 * dd, y1 = h - in - 2;
            if (which == 0) { // four tiles and the round PTT
                float mx = (x0 + x1) / 2, my = (y0 + y1) / 2, g = 1.5f * dd;
                p.setColor(0xff3a424d);
                c.drawRect(x0, y0, mx - g, my - g, p);
                c.drawRect(mx + g, y0, x1, my - g, p);
                c.drawRect(x0, my + g, mx - g, y1, p);
                c.drawRect(mx + g, my + g, x1, y1, p);
                p.setColor(0xff11161b);
                c.drawCircle(mx, my, (y1 - y0) * 0.36f, p);
                p.setColor(0xffd83a30);
                c.drawCircle(mx, my, (y1 - y0) * 0.3f, p);
            } else if (which == 1) { // a row of quick buttons and a PTT bar
                p.setColor(0xff3a424d);
                float bw = (x1 - x0 - 4 * dd) / 3;
                for (int i = 0; i < 3; i++) c.drawRect(x0 + i * (bw + 2 * dd), y0, x0 + i * (bw + 2 * dd) + bw, y0 + (y1 - y0) * 0.35f, p);
                p.setColor(0xffd83a30);
                c.drawRect(x0, y0 + (y1 - y0) * 0.45f, x1, y1, p);
            } else { // many small buttons
                p.setColor(0xff3a424d);
                float bw = (x1 - x0 - 4 * dd) / 3, bh = (y1 - y0 - 8 * dd) / 5;
                for (int rr = 0; rr < 4; rr++) {
                    for (int i = 0; i < 3; i++) {
                        float bx = x0 + i * (bw + 2 * dd), by = y0 + rr * (bh + 2 * dd);
                        c.drawRect(bx, by, bx + bw, by + bh, p);
                    }
                }
                p.setColor(0xffd83a30);
                c.drawRect(x0, y1 - bh, x1, y1, p);
            }
        }
    }

    /** Voice, then power (Anchored), then the keys (the key steps finish the wizard). */
    private void afterGroup(final boolean advanced) {
        wizardBurst(new Runnable() {
            @Override
            public void run() {
                wizardPower(new Runnable() {
                    @Override
                    public void run() {
                        wizardLocation(new Runnable() {
                            @Override
                            public void run() {
                                wizardData(advanced, new Runnable() {
                                    @Override
                                    public void run() {
                                        if (advanced) wizardPublicKey();
                                        else wizardPrivateKey();
                                    }
                                });
                            }
                        });
                    }
                });
            }
        });
    }

    /** Power: Normal with rest GPS by default; Anchored only if this device is on stable power (never set by a role). */
    private void wizardPower(final Runnable next) {
        final android.widget.CheckBox anchored = new android.widget.CheckBox(this);
        anchored.setText("Anchored: this device is on stable power (mains, not a power bank)");
        anchored.setChecked(prefs.anchor());
        boolean always = Prefs.ROLE_INTERCOM.equals(prefs.role()) || Prefs.ROLE_TV.equals(prefs.role());
        new android.app.AlertDialog.Builder(this)
                .setTitle("Power")
                .setMessage("The app starts in Normal power, with GPS resting while you are still. Power saver and Ultra low "
                        + "are in Settings > Power and batteries" + (always ? ". An intercom or TV usually stays plugged in and on." : ".")
                        + "\n\nAn anchored device stays awake, holds what sleeping phones miss and tells the channel if its "
                        + "power is lost. The anchor button in the title bar changes it while plugged in.")
                .setView(pad(anchored))
                .setCancelable(false)
                .setPositiveButton("Next", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        if (anchored.isChecked() != prefs.anchor()) PowerMode.setAnchor(MainActivity.this, anchored.isChecked());
                        next.run();
                    }
                })
                .show();
    }

    /** After the wizard (and the permissions screen): the camera or gateway setup the role asked for, once. */
    private void offerRoleSetupOnce() {
        final android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
        if (!sp.getBoolean("roleSetupOffer", false) || !prefs.setupDone() || !sp.getBoolean("permissionsShown", false)
                || (setupAsk != null && setupAsk.isShowing()) || !hasWindowFocus()) return;
        sp.edit().putBoolean("roleSetupOffer", false).commit();
        AdvancedSetup.offerForRole(this, prefs.role());
    }

    /** A setup step or question is showing here: Walkie mode's page waits until it is answered. */
    private boolean walkieHeld() {
        return walkieWizard || (setupAsk != null && setupAsk.isShowing());
    }

    /** The Walkie part of the setup wizard is running. */
    private boolean walkieWizard;

    /** Sets the mode and what goes with it (quick buttons, recording for the intercom). Also from Settings. */
    static void applyMode(Activity a, int mode) {
        Prefs p = new Prefs(a);
        p.setAppMode(mode);
        org.communitycomms.app.geo.QuickProfiles qp = new org.communitycomms.app.geo.QuickProfiles(a);
        boolean simple = mode >= Prefs.MODE_SCOUTS && mode <= Prefs.MODE_GENERAL;
        if (simple || mode == Prefs.MODE_INTERCOM) qp.setProfile(Prefs.profileForMode(mode));
        if (mode == Prefs.MODE_INTERCOM) p.setRecordAllVoice(true); // tap History to hear any call again
        if (simple) p.setShowSlots(p.showPublic(), false); // simple modes: OpenMANET off
        if (mode == Prefs.MODE_WALKIE) {
            WalkieActivity.enter(a); // one channel, real GPS, maps always online
            WalkieActivity.rejoin = true; // its own listening, recording and relay rules apply from the next join
        }
        else if (p.activeSlot() == Prefs.SLOT_OPENMANET && !p.showOpenManet()) p.setActiveSlot(Prefs.SLOT_A);
        IntercomActivity.showFullRadio = false;
    }

    /** Simple modes and the intercom: one private key (channel A) everyone in the group types or scans. */
    private void wizardPrivateKey() {
        final EditText key = new EditText(this);
        key.setSingleLine(true);
        key.setHint("e.g. three or four random words");
        final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle("Your group's private key")
                .setMessage("Everyone in your group types the same private key (or scans its QR code: Settings > QR of A). "
                        + "It is the password for your private channel: make it long and hard to guess. "
                        + "Make one picks a strong random key.")
                .setView(pad(key))
                .setCancelable(false)
                .setPositiveButton("Next", null)
                .setNeutralButton("Make one", null)
                .create();
        dlg.setOnShowListener(new android.content.DialogInterface.OnShowListener() {
            @Override
            public void onShow(android.content.DialogInterface di) {
                dlg.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        key.setText(randomKey());
                    }
                });
                dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String k = key.getText().toString().trim();
                        if (k.length() < 8) {
                            Toast.makeText(MainActivity.this, "At least 8 characters (longer is safer)", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        prefs.setChannel(Prefs.SLOT_A, k);
                        dlg.dismiss();
                        if (prefs.appMode() == Prefs.MODE_INTERCOM) wizardIntercomPin();
                        else wizardSimplePublic();
                    }
                });
            }
        });
        dlg.show();
    }

    /** Intercom units sit in public places: a settings PIN keeps passers-by out (never wipes on wrong guesses). */
    private void wizardIntercomPin() {
        final EditText p1 = new EditText(this), p2 = new EditText(this);
        for (EditText e : new EditText[]{p1, p2}) {
            e.setSingleLine(true);
            e.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        }
        p1.setHint("PIN (4 or more digits)");
        p2.setHint("PIN again");
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(p1);
        box.addView(p2);
        final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle("Settings PIN")
                .setMessage("Set a PIN so only you can change settings or leave the intercom screen. "
                        + "Wrong guesses never erase anything on an intercom.")
                .setView(pad(box))
                .setCancelable(false)
                .setPositiveButton("Next", null)
                .setNeutralButton("No PIN", null)
                .create();
        dlg.setOnShowListener(new android.content.DialogInterface.OnShowListener() {
            @Override
            public void onShow(android.content.DialogInterface di) {
                dlg.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dlg.dismiss();
                        wizardSimplePublic();
                    }
                });
                dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String a = p1.getText().toString(), b = p2.getText().toString();
                        if (a.length() < 4) {
                            Toast.makeText(MainActivity.this, "At least 4 digits", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (!a.equals(b)) {
                            Toast.makeText(MainActivity.this, "The two PINs differ", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        PinLock.set(MainActivity.this, a);
                        prefs.setWipeOnBadPin(false);
                        dlg.dismiss();
                        wizardSimplePublic();
                    }
                });
            }
        });
        dlg.show();
    }

    private static String randomKey() {
        String abc = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        java.security.SecureRandom r = new java.security.SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            if (i > 0 && i % 5 == 0) sb.append('-');
            sb.append(abc.charAt(r.nextInt(abc.length())));
        }
        return sb.toString();
    }

    /** Simple modes: the public key, then straight onto the private channel. */
    private void wizardSimplePublic() {
        final EditText key = new EditText(this);
        key.setSingleLine(true);
        key.setText(prefs.publicKey());
        new android.app.AlertDialog.Builder(this)
                .setTitle("Public key")
                .setMessage("For meeting other groups on the Public channel. Keep the default unless told otherwise.")
                .setView(pad(key))
                .setCancelable(false)
                .setPositiveButton("Done", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        prefs.setPublicKey(key.getText().toString());
                        prefs.setSetupDone();
                        renderQuick();
                        selectSlot(Prefs.SLOT_A);
                        boolean perms = showPermissionsOnce();
                        if (!perms) requestJoin();
                        else joinWhenBack = true; // after the permissions screen
                        // Intercom mode: up now, or by onResume once the permissions screen is closed.
                        if (prefs.appMode() == Prefs.MODE_INTERCOM && !perms) {
                            startActivity(new Intent(MainActivity.this, IntercomActivity.class));
                        }
                    }
                })
                .show();
    }

    private void wizardPublicKey() {
        final EditText key = new EditText(this);
        key.setSingleLine(true);
        key.setText(prefs.publicKey());
        new android.app.AlertDialog.Builder(this)
                .setTitle("Public channel key")
                .setMessage("Everyone using the same key shares the Public channel. Keep the default unless your "
                        + "group uses its own. Public is not private: anyone with the key can listen.")
                .setView(pad(key))
                .setCancelable(false)
                .setPositiveButton("Next", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        prefs.setPublicKey(key.getText().toString());
                        if (profileChosen) wizardDryad(); // the profile was picked with Advanced / Simple
                        else wizardProfile();
                    }
                })
                .show();
    }

    /** What the group is for: sets the map point buttons (and the commander view's list). Shared with settings. */
    private void wizardProfile() {
        final org.communitycomms.app.geo.QuickProfiles qp = new org.communitycomms.app.geo.QuickProfiles(this);
        final String[] names = WIZARD_PROFILE_NAMES;
        final int[] profiles = WIZARD_PROFILES;
        int sel = 0;
        for (int i = 0; i < profiles.length; i++) if (profiles[i] == qp.profile()) sel = i;
        new android.app.AlertDialog.Builder(this)
                .setTitle("What is your group for?")
                .setCancelable(false)
                .setSingleChoiceItems(names, sel, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        qp.setProfile(profiles[which]);
                    }
                })
                .setPositiveButton("Next", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        renderQuick();
                        renderCommanderPoints();
                        wizardDryad();
                    }
                })
                .show();
    }

    private void wizardDryad() {
        new android.app.AlertDialog.Builder(this)
                .setTitle("Set up your group")
                .setMessage("Create a DRYAD sheet now? It never expires. Row A becomes channel A and row B "
                        + "channel B, so share the sheet (DRYAD > Show QR, or Settings > Share settings) with "
                        + "your group to give them the same channels.\n\nNo: join the Public channel and wait "
                        + "for someone to send you their settings.")
                .setCancelable(false)
                .setPositiveButton("Create sheet", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        try {
                            org.communitycomms.app.dryad.DryadSheet s = org.communitycomms.app.dryad.DryadSheet.random(
                                    prefs.callsign() + " group sheet");
                            s.colour = org.communitycomms.app.dryad.SheetColour.random(new java.security.SecureRandom(), null);
                            new org.communitycomms.app.dryad.SheetStore(MainActivity.this).add(s);
                            prefs.setChannel(Prefs.SLOT_A, new String(s.row('A')));
                            prefs.setChannel(Prefs.SLOT_B, new String(s.row('B')));
                            prefs.setSetupDone();
                            selectSlot(Prefs.SLOT_A);
                            Toast.makeText(MainActivity.this, "Sheet made: channels A and B are set. Tap Channels, then Talk here.",
                                    Toast.LENGTH_LONG).show();
                            showPermissionsOnce();
                        } catch (Exception e) {
                            Toast.makeText(MainActivity.this, "Could not make a sheet: " + e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    }
                })
                .setNegativeButton("Join Public", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        prefs.setSetupDone();
                        prefs.setShowSlots(true, prefs.showOpenManet());
                        renderSlots();
                        selectSlot(Prefs.SLOT_PUBLIC);
                        Toast.makeText(MainActivity.this, "On Public. When someone sends their settings you will be "
                                + "asked whether to accept them.", Toast.LENGTH_LONG).show();
                        if (!showPermissionsOnce()) requestJoin();
                        else joinWhenBack = true; // after the permissions screen
                    }
                })
                .show();
    }

    private boolean joinWhenBack;

    /**
     * First start: the permissions screen asks for everything up front (microphone, location,
     * camera, notifications, running in the background) instead of one at a time later.
     */
    private boolean showPermissionsOnce() {
        if (prefs.permissionsShown()) return false;
        prefs.setPermissionsShown();
        startActivity(new Intent(this, PermissionsActivity.class));
        return true;
    }

    private View pad(View v) {
        int p = (int) (20 * getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(p, p / 2, p, 0);
        box.addView(v, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return box;
    }

    private int shownUnread = -1;

    /** Chat button turns amber with a count while messages are waiting unread. */
    private void renderChat() {
        int n = org.communitycomms.app.msg.MessageLog.unread;
        if (n == shownUnread) return;
        shownUnread = n;
        Button b = (Button) findViewById(R.id.chat);
        b.setText(n > 0 ? getString(R.string.chat) + " (" + n + ")" : getString(R.string.chat));
        b.setTextColor(n > 0 ? 0xff000000 : 0xffffffff);
        // mutate(): the background drawable is shared with the other buttons.
        if (n > 0) b.getBackground().mutate().setColorFilter(0xffffb300, android.graphics.PorterDuff.Mode.SRC_ATOP);
        else b.getBackground().mutate().clearColorFilter();
    }

    private void renderSilent() {
        boolean s = prefs.radioSilent();
        Button b = (Button) findViewById(R.id.radio_silent);
        b.setText(s ? R.string.radio_silent_on : R.string.radio_silent_off);
        b.setTextColor(s ? 0xffff5252 : 0xffffffff);
        View call = findViewById(R.id.call);
        call.setVisibility(prefs.callEnabled() ? View.VISIBLE : View.GONE);
        call.setEnabled(!s);
        if (s && joined) {
            String t = getString(R.string.ptt_silent);
            if (!t.contentEquals(ptt.getText())) ptt.setText(t);
            return;
        }
        if (PowerMode.offline() && joined) {
            String t = pttWord();
            if (!isTransmitting() && !t.contentEquals(ptt.getText())) ptt.setText(t);
            shownNetDown = true; // back to the normal words when Offline ends
            return;
        }
        // No WiFi / Ethernet (no MANET) and no working tunnel: say so on the PTT button.
        if (++netTicks % 7 == 0 || netDown == null) netDown = shownOnline <= 0 && !NetCheck.canReachAnyone(this);
        if (netDown && joined && !isTransmitting()) {
            String t = "PUSH TO TALK\n(network not connected)";
            if (!t.contentEquals(ptt.getText())) ptt.setText(t);
            shownNetDown = true;
        } else if (shownNetDown) {
            shownNetDown = false;
            RadioEngine e = engine();
            if (e != null && e.voxOn()) applyVox();
            else if (!isTransmitting()) ptt.setText(pttWord());
        }
    }

    private int netTicks;
    private Boolean netDown;
    private boolean shownNetDown;

    /** Offline: PTT records a message, shown with how many are waiting to send. */
    private String pttWord() {
        if (!PowerMode.offline()) return getString(R.string.ptt);
        int n = org.communitycomms.app.audio.BurstVoice.waiting(this);
        return "RECORD OFFLINE MESSAGE" + (n > 0 ? "\n" + n + " waiting to send" : "");
    }

    // ---- conference call (Simple and Advanced: off by default; Settings > Voice and PTT) ----

    private ConferenceBar confBar;
    private Button confButton;
    /** Whether this screen was built with the PTT split for conference calls (a change recreates it). */
    private boolean builtConference;

    /** With conference calls on: the big PTT gives its lower third to a Start conference call / Leave button. */
    private void addConferencePart() {
        builtConference = prefs.conferenceOn() && !prefs.walkie();
        if (!builtConference || ptt == null || !(ptt.getParent() instanceof android.view.ViewGroup)) return;
        android.view.ViewGroup parent = (android.view.ViewGroup) ptt.getParent();
        int at = parent.indexOfChild(ptt);
        android.view.ViewGroup.LayoutParams lp = ptt.getLayoutParams();
        parent.removeView(ptt);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(ptt, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 2));
        confButton = new Button(this) {
            @Override
            protected void onDraw(android.graphics.Canvas c) {
                super.onDraw(c);
                if (!Conference.inCall) {
                    float s = Math.min(getWidth(), getHeight()) * 0.7f;
                    Conference.drawLogo(c, getWidth() / 2f, getHeight() / 2f, s, 0xffffffff);
                }
            }
        };
        confButton.setAllCaps(false);
        confButton.setContentDescription("Start conference call");
        confButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Conference.inCall) Conference.leave(MainActivity.this);
                else if (Conference.usable(MainActivity.this)) Conference.askStart(MainActivity.this, null);
                else Toast.makeText(MainActivity.this, "Conference calls need a YCC channel on air (not OM/TAK)", Toast.LENGTH_SHORT).show();
                renderConference();
            }
        });
        box.addView(confButton, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        parent.addView(box, at, lp);
        renderConference();
    }

    private boolean shownInCall;

    private PrivateCallBar privBar;
    private boolean shownPrivate;

    /** PTT and the conference button follow the call: Mute / Unmute and Leave while in it. */
    private void renderConference() {
        if (confBar != null) confBar.refresh();
        if (privBar != null) privBar.refresh();
        String pw = PrivateCallBar.pttWords(isTransmitting());
        if (pw != null && ptt != null) { // private call: the PTT says who hears it
            if (!pw.contentEquals(ptt.getText())) ptt.setText(pw);
            shownPrivate = true;
        } else if (shownPrivate && ptt != null) {
            shownPrivate = false;
            if (!isTransmitting()) ptt.setText(pttWord());
        }
        if (confButton == null) return;
        boolean call = Conference.inCall;
        confButton.setText(call ? "Leave call" : "");
        confButton.getBackground().mutate().setColorFilter(call ? 0xffb71c1c : 0xff1e5631, android.graphics.PorterDuff.Mode.SRC_ATOP);
        confButton.setTextColor(0xffffffff);
        confButton.invalidate();
        if (call) {
            ptt.setText(Conference.muted ? "MUTED\ntap to talk" : "LIVE\ntap to mute");
            shownInCall = true;
        } else if (shownInCall) {
            shownInCall = false;
            ptt.setText(pttWord());
        }
    }

    private final Runnable confTick = new Runnable() {
        @Override
        public void run() {
            renderConference();
            handler.postDelayed(this, 1000);
        }
    };

    private void pttPressed() {
        if (Conference.inCall) { // in a conference call the PTT mutes and unmutes
            Conference.toggleMute();
            renderConference();
            return;
        }
        if (prefs.radioSilent()) {
            Toast.makeText(this, "Radio silent: not transmitting. Tap Silent to end it.", Toast.LENGTH_SHORT).show();
            return;
        }
        RadioEngine le = engine();
        if (le != null && le.listenOnly()) {
            Toast.makeText(this, "Listen-only key: you can hear and read this channel, but not send on it.", Toast.LENGTH_LONG).show();
            return;
        }
        if (prefs.latch()) {
            setTransmit(!isTransmitting());
        } else {
            setTransmit(true);
        }
    }

    private boolean isTransmitting() {
        if (org.communitycomms.app.audio.BurstVoice.recording()) return true;
        CompatVoice c = service == null ? null : service.compat();
        if (c != null) return c.isTransmitting();
        RadioEngine e = engine();
        return e != null && e.isTransmitting();
    }

    private void pttReleased() {
        if (Conference.inCall) return;
        if (!prefs.latch()) setTransmit(false);
    }

    private void setTransmit(boolean on) {
        if (on && RadioEngine.cwMode) {
            Toast.makeText(this, "CW mode is on: PTT and voice are off. Send CW from DRYAD Enigma (tap the lock there to end CW mode).",
                    Toast.LENGTH_LONG).show();
            return;
        }
        // Between radio silence windows or during a burst nap, what is said is kept and sent at the next window.
        boolean offline = PowerMode.offline() || PowerMode.outsideWindow || PowerMode.burstNapping;
        CompatVoice cv = service == null ? null : service.compat();
        // Burst never applies to the OpenMANET / TAK talk group (it keeps its own live audio).
        if (cv == null && (prefs.burstNow() || offline)) {
            // Burst mode: record while held, send the recording as one file on release. Offline: keep it to send later.
            if (on && !org.communitycomms.app.audio.BurstVoice.recording()) {
                if (org.communitycomms.app.audio.BurstVoice.start(this, prefs.burstQuality())) {
                    ptt.setText(offline ? "RECORDING…\nlet go to save" : "RECORDING BURST…\nlet go to send");
                    ptt.setSelected(true);
                } else {
                    Toast.makeText(this, "The microphone is busy", Toast.LENGTH_SHORT).show();
                }
            } else if (!on && org.communitycomms.app.audio.BurstVoice.recording()) {
                String r = offline ? org.communitycomms.app.audio.BurstVoice.stopAndKeep(this) : org.communitycomms.app.audio.BurstVoice.stopAndSend(this);
                ptt.setSelected(false);
                ptt.setText(pttWord());
                if (r != null) Toast.makeText(this, r, Toast.LENGTH_SHORT).show();
            }
            return;
        }
        CompatVoice c = service == null ? null : service.compat();
        if (c != null) {
            if (!c.setTransmit(on)) Toast.makeText(this, "Channel busy: someone else is talking (half duplex)", Toast.LENGTH_SHORT).show();
            return;
        }
        RadioEngine e = engine();
        if (e != null) e.setTransmit(on);
    }

    private RadioEngine engine() {
        return service == null ? null : service.engine();
    }

    // ---- one-touch PTTs for pinned listened channels (radio screen only: the big PTT is split) ----

    private LinearLayout pttRow;
    private final List<Button> pinButtons = new ArrayList<Button>();
    private final List<Integer> pinSlots = new ArrayList<Integer>();
    private String pinKey = "";
    private static final int PIN_MAX = 3;
    private static final int PTT_GREEN = 0xff2e7d32, PTT_BLUE = 0xff1565c0, PTT_GREY = 0xff616161;

    /** Puts the big PTT in a row (side by side in portrait, stacked in landscape) that pins can join. */
    private void wrapPtt() {
        if (!(ptt.getParent() instanceof LinearLayout)) return;
        LinearLayout parent = (LinearLayout) ptt.getParent();
        int at = parent.indexOfChild(ptt);
        android.view.ViewGroup.LayoutParams lp = ptt.getLayoutParams();
        parent.removeView(ptt);
        pttRow = new LinearLayout(this);
        boolean land = parent.getOrientation() == LinearLayout.HORIZONTAL;
        pttRow.setOrientation(land ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        parent.addView(pttRow, at, lp);
        pttRow.addView(ptt, new LinearLayout.LayoutParams(land ? LinearLayout.LayoutParams.MATCH_PARENT : 0,
                land ? 0 : LinearLayout.LayoutParams.MATCH_PARENT, 1));
        // Text as voice splits the same way, one per pin, lined up with the PTTs.
        if (sayButton != null && sayButton.getParent() == parent) {
            int sat = parent.indexOfChild(sayButton);
            android.view.ViewGroup.LayoutParams slp = sayButton.getLayoutParams();
            parent.removeView(sayButton);
            sayRow = new LinearLayout(this);
            sayRow.setOrientation(pttRow.getOrientation());
            parent.addView(sayRow, sat, slp);
            sayRow.addView(sayButton, new LinearLayout.LayoutParams(land ? LinearLayout.LayoutParams.MATCH_PARENT : 0,
                    land ? 0 : LinearLayout.LayoutParams.MATCH_PARENT, 1));
        }
    }

    private LinearLayout sayRow;
    private final List<Button> saySplit = new ArrayList<Button>();

    /** The pins that can be used now: pinned on the Channels page, being listened to, not the channel on air. */
    private void renderPins() {
        if (pttRow == null) return;
        List<Integer> want = new ArrayList<Integer>();
        if (service != null && joined && service.compat() == null) {
            List<Integer> hear = service.watchingSlots();
            RadioEngine e = engine();
            for (int s : prefs.pttPins()) {
                if (want.size() >= PIN_MAX || !hear.contains(s)) continue;
                if (!prefs.shown(s) && !Prefs.isExtra(s)) continue; // hidden from the home screen: no PTT of its own (C-H keep theirs)
                RadioEngine m = service.engineFor(s);
                if (m != null && m != e) want.add(s);
            }
        }
        String key = want.toString();
        if (!key.equals(pinKey)) {
            pinKey = key;
            for (Button b : pinButtons) pttRow.removeView(b);
            pinButtons.clear();
            pinSlots.clear();
            if (sayRow != null) for (Button b : saySplit) sayRow.removeView(b);
            saySplit.clear();
            boolean land = pttRow.getOrientation() == LinearLayout.VERTICAL;
            float d = getResources().getDisplayMetrics().density;
            for (final int s : want) {
                Button b = new Button(this);
                b.setAllCaps(false);
                b.setText("PTT\n" + label(s));
                b.setTextColor(0xffffffff);
                b.setTextSize(18);
                b.setTypeface(null, android.graphics.Typeface.BOLD);
                b.setContentDescription("Push to talk on " + label(s));
                b.setOnTouchListener(new View.OnTouchListener() {
                    @Override
                    public boolean onTouch(View v, MotionEvent ev) {
                        switch (ev.getActionMasked()) {
                            case MotionEvent.ACTION_DOWN:
                                pinPressed(s);
                                return true;
                            case MotionEvent.ACTION_UP:
                            case MotionEvent.ACTION_CANCEL:
                                if (!prefs.latch()) pinTransmit(s, false);
                                return true;
                        }
                        return false;
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(land ? LinearLayout.LayoutParams.MATCH_PARENT : 0,
                        land ? 0 : LinearLayout.LayoutParams.MATCH_PARENT, 1);
                if (land) lp.topMargin = (int) (6 * d);
                else lp.leftMargin = (int) (6 * d);
                pttRow.addView(b, lp);
                pinButtons.add(b);
                pinSlots.add(s);
                if (sayRow != null) {
                    Button sb = new Button(this);
                    sb.setAllCaps(false);
                    sb.setTextSize(land ? 12 : 14);
                    sb.setText(land ? "Text as\nvoice\n" + label(s) : "Text as voice\n" + label(s));
                    sb.setContentDescription("Send text as voice on " + label(s));
                    sb.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            askSay(s);
                        }
                    });
                    LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(land ? LinearLayout.LayoutParams.MATCH_PARENT : 0,
                            land ? 0 : LinearLayout.LayoutParams.MATCH_PARENT, 1);
                    sayRow.addView(sb, sl);
                    saySplit.add(sb);
                }
            }
            if (sayButton != null) {
                sayButton.setText(want.isEmpty() ? (land ? "Text as\nvoice" : "Text as voice")
                        : (land ? "Text as\nvoice\n" + label(slot) : "Text as voice\n" + label(slot)));
                sayButton.setTextSize(want.isEmpty() ? 14 : land ? 12 : 14);
            }
            if (sayRow != null && !land) { // two lines with a channel name: a little taller
                sayRow.getLayoutParams().height = (int) ((want.isEmpty() ? 52 : 68) * d);
                sayRow.requestLayout();
            }
            ptt.setTextSize(want.isEmpty() ? 28 : 20);
            if (want.isEmpty()) {
                ptt.setTag(null);
                ptt.setBackgroundResource(R.drawable.ptt_background);
            }
        }
        renderPinColours();
    }

    /** Green: the channel on air. Grey: a listened channel. Blue: the one the last voice was heard on. Red: talking. */
    private void renderPinColours() {
        if (pttRow == null || pinButtons.isEmpty()) return;
        RadioEngine e = engine();
        if (e == null) return;
        RadioEngine last = e.lastVoiceMs() > 0 ? e : null;
        long best = e.lastVoiceMs();
        for (RadioEngine m : e.monitors()) {
            if (m.lastVoiceMs() > best) {
                best = m.lastVoiceMs();
                last = m;
            }
        }
        RadioEngine txOn = e.transmittingOn();
        setPttColour(ptt, last == e ? PTT_BLUE : PTT_GREEN);
        for (int i = 0; i < pinButtons.size(); i++) {
            Button b = pinButtons.get(i);
            RadioEngine m = service == null ? null : service.engineFor(pinSlots.get(i));
            setPttColour(b, m != null && m == last ? PTT_BLUE : PTT_GREY);
            b.setSelected(m != null && m == txOn);
        }
    }

    private void setPttColour(Button b, int colour) {
        if (Integer.valueOf(colour).equals(b.getTag())) return;
        b.setTag(colour);
        float r = 16 * getResources().getDisplayMetrics().density;
        android.graphics.drawable.StateListDrawable s = new android.graphics.drawable.StateListDrawable();
        s.addState(new int[]{android.R.attr.state_selected}, rounded(0xffc62828, r));
        s.addState(new int[]{-android.R.attr.state_enabled}, rounded(0xff455a64, r));
        s.addState(new int[0], rounded(colour, r));
        b.setBackgroundDrawable(s);
    }

    private static android.graphics.drawable.GradientDrawable rounded(int colour, float r) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(colour);
        g.setCornerRadius(r);
        return g;
    }

    private void pinPressed(int s) {
        if (prefs.latch()) {
            RadioEngine e = engine();
            RadioEngine m = service == null ? null : service.engineFor(s);
            pinTransmit(s, !(e != null && m != null && e.transmittingOn() == m));
        } else {
            pinTransmit(s, true);
        }
    }

    private void pinTransmit(int s, boolean on) {
        RadioEngine e = engine();
        RadioEngine m = service == null ? null : service.engineFor(s);
        if (e == null || m == null || m == e) {
            if (on) Toast.makeText(this, "Not listening to " + label(s) + " right now", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!on) {
            e.setTransmitOn(m, false);
            return;
        }
        if (prefs.radioSilent()) {
            Toast.makeText(this, "Radio silent: not transmitting. Tap Silent to end it.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (RadioEngine.cwMode) {
            Toast.makeText(this, "CW mode is on: PTT and voice are off.", Toast.LENGTH_SHORT).show();
            return;
        }
        // Burst mode: a pinned PTT still talks live (bursts go only to the channel on air).
        if (PowerMode.offline() || e.voxOn() || (service != null && service.compat() != null)) {
            Toast.makeText(this, "One-touch PTT on a listened channel works with push to talk (not offline or VOX)",
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (m.listenOnly()) {
            Toast.makeText(this, "Listen-only key on " + label(s) + ": you can hear it, but not send on it.", Toast.LENGTH_LONG).show();
            return;
        }
        if (e.isTransmitting()) return; // already talking (here or on another pin)
        e.setTransmitOn(m, true);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent ev) {
        int code = ev.getKeyCode();
        if (code != KeyEvent.KEYCODE_UNKNOWN && code == prefs.pttKey()) {
            if (ev.getAction() == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) pttPressed();
            else if (ev.getAction() == KeyEvent.ACTION_UP) pttReleased();
            return true;
        }
        if (tvShortcuts != null && code == KeyEvent.KEYCODE_DPAD_UP && ev.getAction() == KeyEvent.ACTION_DOWN
                && !LightDiscipline.blackedOut(this)) {
            // TV: Up from the top row of the screen goes to the title bar buttons.
            View f = getCurrentFocus();
            if (f != null && f.getParent() != tvShortcuts.getParent()) {
                View n = f.focusSearch(View.FOCUS_UP);
                if (n == null || n == f) {
                    View first = tvShortcuts.getVisibility() == View.VISIBLE ? tvShortcuts
                            : ((android.view.ViewGroup) tvShortcuts.getParent()).getChildAt(2);
                    if (first.requestFocus()) return true;
                }
            }
        }
        return super.dispatchKeyEvent(ev);
    }

    // ---- join ----

    /** Everything a join depends on; a change made in Settings while on air triggers a re-join. */
    private String joinSettings() {
        return slot + "|" + prefs.channel(slot) + "|" + prefs.callsign() + "|" + prefs.netMode() + "|" + prefs.port()
                + "|" + prefs.extraPeers() + "|" + prefs.netInterface()
                // Dual watch settings and the other channel's name: changing them re-joins too.
                + "|" + prefs.dualWatch() + prefs.dualWatchPlay() + prefs.dualWatchSave() + prefs.dualWatchStereo() + prefs.recordAllVoice()
                // Tunnel comms: a new relay address, key or remote list re-joins too.
                + "|" + prefs.tunnelServer() + prefs.tunnelKey().hashCode() + prefs.tunnelRelayOn() + prefs.tunnelRemotes().hashCode()
                + prefs.tunnelClientOn()
                + "|" + prefs.keyRotation() + prefs.teamName()
                + "|" + ChannelArray.read(this, "channel-array.json").hashCode() + ChannelArray.read(this, "private-contacts.json").hashCode()
                + "|" + watchNames();
    }

    /** Every channel listened to with its name: a change (Listen, swap, new name) re-joins. */
    private String watchNames() {
        StringBuilder sb = new StringBuilder();
        for (int s : prefs.watchSlots(slot)) sb.append(s).append('=').append(prefs.channel(s)).append(prefs.channelMuted(s)).append(';');
        return sb.toString();
    }

    private void rejoinIfSettingsChanged() {
        if (!joined || service == null || joinedWith == null || joinedWith.equals(joinSettings())) return;
        if (prefs.channel(slot).length() == 0) {
            service.leave();
            return;
        }
        Toast.makeText(this, "Settings changed: re-joining", Toast.LENGTH_SHORT).show();
        setTransmit(false);
        doJoin();
    }

    private void requestJoin() {
        if (prefs.channel(slot).length() == 0) {
            Toast.makeText(this, "Set a name for " + label(slot) + " in Settings (menu)", Toast.LENGTH_LONG).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 23 && !hasPermissions()) {
            askPermissions();
            return;
        }
        startRadioService();
        if (service != null) doJoin();
        else joinAfterPermission = true;
    }

    /** Joining a channel not joined before needs the PIN (when one is set). */
    private void doJoin() {
        final String ch = prefs.channel(slot);
        if (PinLock.isSet(this) && PinLock.isNewChannel(this, ch)) {
            PinLock.require(this, "Enter your PIN to join a new channel.", new PinLock.Done() {
                @Override
                public void onUnlocked() {
                    PinLock.rememberChannel(MainActivity.this, ch);
                    doJoinNow();
                }
            }, null);
            return;
        }
        PinLock.rememberChannel(this, ch);
        doJoinNow();
    }

    private void doJoinNow() {
        if (service == null) return;
        String cs = prefs.callsign();
        if (cs.length() == 0) {
            cs = "Station-" + Integer.toHexString((int) (Math.random() * 0xffff));
            prefs.setCallsign(cs);
        }
        cs = prefs.airName();
        String ch = prefs.channel(slot);
        joinedWith = joinSettings();
        if (slot == Prefs.SLOT_OPENMANET) {
            service.joinCompat(ch);
            return;
        }
        service.join(ch, cs, prefs.netMode(), prefs.port(), prefs.extraPeers());
    }

    private void startRadioService() {
        Intent i = new Intent(this, RadioService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }

    @TargetApi(23)
    private boolean hasPermissions() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    @TargetApi(23)
    private void askPermissions() {
        List<String> want = new ArrayList<String>();
        want.add(Manifest.permission.RECORD_AUDIO);
        // Asked together, so "send location on transmit" (on by default) works from the first talk.
        if (prefs.locationOnTransmit()) want.add(Manifest.permission.ACCESS_FINE_LOCATION);
        if (Build.VERSION.SDK_INT >= 33) want.add("android.permission.POST_NOTIFICATIONS");
        requestPermissions(want.toArray(new String[0]), REQ_PERMS);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        TrackUi.onPermission(requestCode, results); // path tracking: Physical activity for steps
        if (requestCode == TrackUi.REQ_LOCATION || requestCode == TrackUi.REQ_STEPS) return;
        if (requestCode == REQ_LOCATION) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED && pendingQuick == SHARE_AFTER_PERMISSION) toggleRapidShare();
            else if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED && pendingQuick >= 0) quickPoi(pendingQuick);
            else Toast.makeText(this, "Location permission is needed for map points", Toast.LENGTH_LONG).show();
            pendingQuick = -1;
            return;
        }
        if (requestCode != REQ_PERMS) return;
        if (Build.VERSION.SDK_INT >= 23 && hasPermissions()) requestJoin();
        else Toast.makeText(this, R.string.need_mic, Toast.LENGTH_LONG).show();
    }

    // ---- service callbacks ----

    @Override
    public void onJoinState(String s, boolean isJoined) {
        joined = isJoined;
        lastStatus = s;
        status.setText(label(slot) + " · " + s);
        final boolean missionBanner = s.startsWith("MISSION MODE") || s.startsWith("Mission mode on by");
        status.setClickable(missionBanner);
        status.setOnClickListener(!missionBanner ? null : new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String txt = lastStatus.contains(" · ") ? lastStatus.substring(0, lastStatus.indexOf(" · ")) : lastStatus;
                new AlertDialog.Builder(MainActivity.this).setTitle("Mission mode").setMessage(txt + "\n\nHide this banner? "
                        + "Mission mode carries on; a new or extended mission shows it again.")
                        .setPositiveButton("Acknowledge and hide", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                if (service != null) service.ackMission();
                            }
                        })
                        .setNegativeButton("Keep showing", null).show();
            }
        });
        if (missionBanner) status.setText(label(slot) + " · " + s + "  (tap to hide)");
        int down = s.indexOf(RadioService.RELAY_DOWN);
        if (down >= 0) {
            // Internet relay link down (gateway or remote): a red badge; tap for the site list.
            String txt = status.getText().toString();
            int i = txt.indexOf(RadioService.RELAY_DOWN);
            android.text.SpannableString ss = new android.text.SpannableString(txt);
            ss.setSpan(new android.text.style.ForegroundColorSpan(0xffe53935), i, i + RadioService.RELAY_DOWN.length(), 0);
            status.setText(ss);
            if (!missionBanner) {
                status.setClickable(true);
                status.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        TunnelSetup.sites(MainActivity.this);
                    }
                });
            }
        }
        renderJoinButton();
        renderBroadcast();
        ptt.setEnabled(isJoined);
        if (isJoined) applyVox();
        else ptt.setText(pttWord());
        renderRoster();
    }

    @Override
    public void onTransmitResult(List<String> heardBy, boolean reminder) {
        TextView ack = (TextView) findViewById(R.id.ack_status);
        View resend = findViewById(R.id.resend);
        View dismiss = findViewById(R.id.dismiss);
        findViewById(R.id.ack_bar).setVisibility(View.VISIBLE);
        View later = findViewById(R.id.retry_later);
        if (heardBy.isEmpty() && prefs.silentListeners()) {
            // Radio silent support: no acknowledgements expected, so no "failed" warning.
            ack.setTextColor(0xffcfe3d4);
            ack.setText("Sent (radio silent support: listeners do not acknowledge)");
            resend.setVisibility(View.GONE);
            later.setVisibility(View.GONE);
            dismiss.setVisibility(View.VISIBLE);
        } else if (heardBy.isEmpty()) {
            String retry = service == null ? null : service.retryStatus();
            ack.setTextColor(0xffff8a80);
            ack.setText(retry != null ? "Not acknowledged. " + retry
                    : reminder ? "Last message still not acknowledged. Retry?"
                    : "Transmission failed: nobody acknowledged it.");
            resend.setVisibility(View.VISIBLE);
            later.setVisibility(retry == null ? View.VISIBLE : View.GONE);
            dismiss.setVisibility(View.VISIBLE);
        } else {
            ack.setTextColor(0xffa5d6a7);
            StringBuilder sb = new StringBuilder("Heard by ");
            for (int i = 0; i < heardBy.size(); i++) sb.append(i == 0 ? "" : ", ").append(heardBy.get(i));
            ack.setText(sb);
            resend.setVisibility(View.GONE);
            later.setVisibility(View.GONE);
            dismiss.setVisibility(View.GONE);
        }
    }

    // ---- VOX (set up in Settings) ----

    /** Turns VOX on or off in the engine to match the setting (only on encrypted channels). */
    private void applyVox() {
        RadioEngine e = engine();
        if (e == null) return;
        e.setVoxThresholdDb(prefs.voxThresholdDb());
        e.setVox(prefs.vox() && !RadioEngine.cwMode);
        renderVox();
    }

    private void renderVox() {
        RadioEngine e = engine();
        if (e != null && e.voxOn() != (prefs.vox() && !RadioEngine.cwMode)) e.setVox(prefs.vox() && !RadioEngine.cwMode);
        if (prefs.vox() && e != null && e.voxOn()) {
            ptt.setEnabled(false);
            ptt.setText(e.isTransmitting() ? "VOX: TRANSMITTING" : "VOX: listening");
            ptt.setSelected(e.isTransmitting());
        }
    }

    /** Friendly kind of network from the interface name Android gives it. */
    static String kindOf(String name) {
        String n = name.toLowerCase(java.util.Locale.US);
        if (n.startsWith("wlan") || n.startsWith("wifi") || n.startsWith("ap") || n.startsWith("swlan")) return "WiFi";
        if (n.startsWith("tun") || n.startsWith("ppp") || n.startsWith("wg") || n.startsWith("tap")
                || n.startsWith("ipsec") || n.startsWith("zt")) return "VPN";
        if (n.startsWith("rndis") || n.startsWith("usb") || n.startsWith("ncm")) return "USB tethering";
        if (n.startsWith("eth") || n.startsWith("en")) return "Ethernet (USB adapter)";
        if (n.startsWith("bt-pan") || n.startsWith("bnep")) return "Bluetooth";
        if (n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("radio")) return "Mobile data";
        return "Network";
    }

    /** "Retry in…": 5 min / 15 min / 1 hour / at a time of day, repeated 1–99 times. */
    private void askRetryLater() {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) (16 * d), (int) (8 * d), (int) (16 * d), 0);
        final RadioGroup when = new RadioGroup(this);
        final String[] labels = {"In 5 minutes", "In 15 minutes", "In 1 hour", "At a time…"};
        final long[] delays = {5 * 60000L, 15 * 60000L, 60 * 60000L, -1};
        for (int i = 0; i < labels.length; i++) {
            android.widget.RadioButton rb = new android.widget.RadioButton(this);
            rb.setId(100 + i);
            rb.setText(labels[i]);
            when.addView(rb);
        }
        when.check(100);
        box.addView(when);
        TextView tl = new TextView(this);
        tl.setText("Number of tries (1–99):");
        box.addView(tl);
        final android.widget.NumberPicker times = new android.widget.NumberPicker(this);
        times.setMinValue(1);
        times.setMaxValue(99);
        times.setValue(3);
        times.setWrapSelectorWheel(false);
        box.addView(times);
        TextView note = new TextView(this);
        note.setTextSize(12);
        note.setText("Tries stop as soon as anyone acknowledges. \"At a time\" tries then repeat every 5 minutes.");
        box.addView(note);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Retry the message")
                .setView(box)
                .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface di, int w) {
                        int i = when.getCheckedRadioButtonId() - 100;
                        final int n = times.getValue();
                        if (delays[i] > 0) {
                            startRetries(delays[i], delays[i], n);
                        } else {
                            java.util.Calendar now = java.util.Calendar.getInstance();
                            new android.app.TimePickerDialog(MainActivity.this, new android.app.TimePickerDialog.OnTimeSetListener() {
                                @Override
                                public void onTimeSet(android.widget.TimePicker tp, int h, int m) {
                                    java.util.Calendar at = java.util.Calendar.getInstance();
                                    at.set(java.util.Calendar.HOUR_OF_DAY, h);
                                    at.set(java.util.Calendar.MINUTE, m);
                                    at.set(java.util.Calendar.SECOND, 0);
                                    if (at.getTimeInMillis() <= System.currentTimeMillis()) at.add(java.util.Calendar.DAY_OF_MONTH, 1);
                                    startRetries(at.getTimeInMillis() - System.currentTimeMillis(), 5 * 60000L, n);
                                }
                            }, now.get(java.util.Calendar.HOUR_OF_DAY), now.get(java.util.Calendar.MINUTE),
                                    android.text.format.DateFormat.is24HourFormat(MainActivity.this)).show();
                        }
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void startRetries(long first, long interval, int n) {
        if (service == null) return;
        service.scheduleRetries(first, interval, n);
        ((TextView) findViewById(R.id.ack_status)).setText(service.retryStatus());
        findViewById(R.id.resend).setVisibility(View.VISIBLE);
        findViewById(R.id.retry_later).setVisibility(View.GONE);
        findViewById(R.id.dismiss).setVisibility(View.VISIBLE);
    }

    private void hideAckBar() {
        findViewById(R.id.ack_bar).setVisibility(View.GONE);
        ((TextView) findViewById(R.id.ack_status)).setText("");
        findViewById(R.id.resend).setVisibility(View.GONE);
        findViewById(R.id.retry_later).setVisibility(View.GONE);
        findViewById(R.id.dismiss).setVisibility(View.GONE);
    }


    @Override
    public void onDryadOffer(String fromName, String text) {
        final java.util.List<org.communitycomms.app.dryad.DryadSheet> sheets;
        try {
            sheets = org.communitycomms.app.dryad.DryadSheet.parseAll(text);
        } catch (IllegalArgumentException e) {
            return;
        }
        StringBuilder names = new StringBuilder();
        for (org.communitycomms.app.dryad.DryadSheet s : sheets) names.append("\n• ").append(s.name);
        new android.app.AlertDialog.Builder(this)
                .setTitle(fromName + " sent " + sheets.size() + " DRYAD sheet(s)")
                .setMessage("Import these?" + names)
                .setPositiveButton("Import", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        org.communitycomms.app.dryad.SheetStore store = new org.communitycomms.app.dryad.SheetStore(MainActivity.this);
                        try {
                            int added = store.importAll(sheets);
                            int dup = sheets.size() - added;
                            Toast.makeText(MainActivity.this, "Imported " + added + " sheet(s)"
                                    + (dup > 0 ? ", " + dup + " already held" : ""), Toast.LENGTH_SHORT).show();
                        } catch (java.io.IOException e) {
                            Toast.makeText(MainActivity.this, "Import failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    }
                })
                .setNegativeButton("Ignore", null)
                .show();
    }

    @Override
    public void onRosterChanged() {
        renderRoster();
    }

    @Override
    public void onTransmitChanged(boolean on) {
        RadioEngine pe = engine();
        if (on && pe != null && pe.transmittingOn() != null) { // a pinned PTT: the big one stays as it is
            renderPinColours();
            return;
        }
        renderPinColours();
        ptt.setSelected(on);
        if (miniPtt != null) miniPtt.setSelected(on);
        RadioEngine e = engine();
        if (e != null && e.voxOn()) {
            ptt.setText(on ? "VOX: TRANSMITTING" : "VOX: listening");
        } else {
            ptt.setEnabled(joined);
            String pw = PrivateCallBar.pttWords(on);
            if (pw != null) ptt.setText(pw);
            else if (on) ptt.setText(R.string.ptt_tx);
        else ptt.setText(pttWord());
        }
    }

    private int shownOnline = -1;
    private String shownTalker;

    /**
     * Contacts (n): n = online now, red when nobody is. Whoever is talking shows on the button,
     * so the home screen still says who you are hearing. The full list is on the Contacts screen.
     */
    private void renderRoster() {
        long now = System.currentTimeMillis();
        String talker = null;
        CompatVoice cv = service == null ? null : service.compat();
        RadioEngine e = engine();
        if (cv != null) {
            for (CompatVoice.Talker t : cv.talkers()) if (t.talking(now)) talker = t.label();
            if (ptt.isSelected() != cv.isTransmitting()) onTransmitChanged(cv.isTransmitting());
        } else if (e != null) {
            for (RadioEngine.Station s : e.stations()) if (s.isTalking(now)) talker = s.name;
            for (RadioEngine m : e.monitors()) {
                if (talker == null) for (RadioEngine.Station s : m.stations()) if (s.isTalking(now)) talker = s.name;
            }
            boolean tx = e.isTransmitting();
            if (ptt.isSelected() != tx) onTransmitChanged(tx);
        }
        int online = Contacts.get(this).onlineCount();
        if (online == shownOnline && (talker == null ? shownTalker == null : talker.equals(shownTalker))) {
            renderStatus();
            renderWatch();
            return;
        }
        renderWatch();
        shownOnline = online;
        shownTalker = talker;
        contactsButton.setText(talker != null ? "▶ " + talker : getString(R.string.contacts) + " (" + online + ")");
        if (online == 0 && talker == null && !prefs.silentListeners()) {
            contactsButton.setTextColor(0xffffffff);
            contactsButton.getBackground().mutate().setColorFilter(0xffc62828, android.graphics.PorterDuff.Mode.SRC_ATOP);
        } else {
            contactsButton.setTextColor(talker != null ? 0xffa5d6a7 : 0xffffffff);
            contactsButton.getBackground().mutate().clearColorFilter();
        }
        renderStatus();
    }

    private String shownWatch = "";

    /**
     * Dual watch: channels only listened to get a white-centred circle; the one on air keeps the
     * normal (yellow) checked circle.
     */
    private void renderWatch() {
        RadioService rs = service;
        List<Integer> w = rs == null ? new ArrayList<Integer>() : rs.watchingSlots();
        int linked = rs == null ? -1 : rs.linkedSlot(); // channel link: that channel and OM/TAK show purple
        String key = w.toString() + java.util.Arrays.toString(homeSlots) + linked;
        if (key.equals(shownWatch)) return;
        shownWatch = key;
        android.content.res.TypedArray ta = obtainStyledAttributes(new int[]{android.R.attr.listChoiceIndicatorSingle});
        int normal = ta.getResourceId(0, 0);
        ta.recycle();
        for (int i = 0; i < SLOT_IDS.length; i++) {
            android.widget.RadioButton rb = (android.widget.RadioButton) findViewById(SLOT_IDS[i]);
            int slot = i < homeSlots.length ? homeSlots[i] : -1;
            rb.setButtonDrawable(slot >= 0 && w.contains(slot) ? R.drawable.radio_listen : normal);
            boolean purple = linked >= 0 && (slot == linked || slot == Prefs.SLOT_OPENMANET);
            rb.setTextColor(purple ? 0xffce93d8 : 0xffffffff);
            if (android.os.Build.VERSION.SDK_INT >= 21) {
                // Gold when ticked, grey when not (the app's colours), purple for a linked channel.
                rb.setButtonTintList(purple ? android.content.res.ColorStateList.valueOf(0xffba68c8)
                        : new android.content.res.ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                        new int[]{0xfff0c75e, 0xffcfd8dc}));
            }
            // A new (animated) radio drawable starts on its unticked frame: show the ticked one now, without animating.
            rb.refreshDrawableState();
            rb.jumpDrawablesToCurrentState();
        }
    }

    private int shownStatus = -2;

    /** Quiet only because the volume (or silent / vibrate) is down: ringer back to normal, radio volume to 2/3. */
    static void turnVolumeUp(android.app.Activity a) {
        android.media.AudioManager am = (android.media.AudioManager) a.getSystemService(AUDIO_SERVICE);
        if (am == null) return;
        int st = org.communitycomms.app.audio.AudioLevels.voiceStream;
        try {
            if (am.getRingerMode() != android.media.AudioManager.RINGER_MODE_NORMAL)
                am.setRingerMode(android.media.AudioManager.RINGER_MODE_NORMAL);
        } catch (SecurityException e) { // Do not Disturb: Android keeps that for the person
            Toast.makeText(a, "Turn silent / Do not Disturb off in Android first", Toast.LENGTH_LONG).show();
        }
        int max = am.getStreamMaxVolume(st);
        am.setStreamVolume(st, Math.max(1, max * 2 / 3), android.media.AudioManager.FLAG_SHOW_UI);
    }

    /** "Volume 0" / "Silent" / "Vibrate": why the phone is quiet while the chosen status is not Stealth. */
    static String quietWord(android.content.Context c) {
        android.media.AudioManager am = (android.media.AudioManager) c.getSystemService(AUDIO_SERVICE);
        int ringer = am == null ? android.media.AudioManager.RINGER_MODE_NORMAL : am.getRingerMode();
        return ringer == android.media.AudioManager.RINGER_MODE_VIBRATE ? "Vibrate"
                : ringer == android.media.AudioManager.RINGER_MODE_SILENT ? "Silent" : "Volume 0";
    }

    private void renderStatus() {
        int s = service == null ? prefs.status() : service.radioStatus();
        boolean vol = service != null && service.stealthFromVolume();
        if (s * 2 + (vol ? 1 : 0) == shownStatus) return;
        shownStatus = s * 2 + (vol ? 1 : 0);
        android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        int ringer = am == null ? android.media.AudioManager.RINGER_MODE_NORMAL : am.getRingerMode();
        // Turned all the way down: say why it is quiet, not a status the person never picked (tap offers volume up).
        statusButton.setText(!vol ? Contacts.statusName(s)
                : ringer == android.media.AudioManager.RINGER_MODE_VIBRATE ? "Vibrate: voice to Chat"
                : ringer == android.media.AudioManager.RINGER_MODE_SILENT ? "Silent: voice to Chat" : "Volume 0: voice to Chat");
        statusButton.setTextColor(Contacts.statusColour(s, true));
    }

    /** Available / Away (voice heard is also saved to Chat) / Stealth (silent, saved and buzzes). */
    private void chooseStatus() {
        final String[] names = {"Available", "Away: with the screen off the phone sleeps and checks in by itself; voice heard is also saved in Chat",
                "Stealth: no sound, no ringing; saved in Chat" + (prefs.stealthVibrate() ? ", buzzes" : "")};
        int cur = prefs.status();
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this);
        if (service != null && service.stealthFromVolume()) {
            // Quiet only because the volume (or silent / vibrate) is all the way down: one tap turns it up.
            b.setNeutralButton("Turn the volume up", new android.content.DialogInterface.OnClickListener() {
                @Override
                public void onClick(android.content.DialogInterface d, int w) {
                    turnVolumeUp(MainActivity.this);
                }
            });
        }
        b.setTitle("My status (others see it in Contacts)")
                .setSingleChoiceItems(names, cur, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        d.dismiss();
                        if (service != null) service.chooseStatus(which);
                        else prefs.setStatus(which);
                        shownStatus = -2;
                        renderStatus();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}

