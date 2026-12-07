package org.communitycomms.app;

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.hardware.usb.UsbConfiguration;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;

import java.net.Inet4Address;

/**
 * An HT-HD01 V2 node on the phone's USB-C (its CoreChips SR9900, 0fe6:9900, with the node's eth/usb switch on USB).
 * The chip has two USB configurations: 1 is a vendor one no phone has a driver for, 2 is standard CDC-ECM, which the
 * Linux kernel in most phones drives (cdc_ether). Switching the chip to 2 and letting go of it makes Android bring up
 * an ordinary wired Ethernet network (DHCP from the node). It has no validated internet, so it never becomes the
 * phone's default: YCC's mesh traffic goes over it (LanNet / per-network sockets), everything else stays on WiFi /
 * mobile data. Tested 2026-12-06 on a Pixel 8 (Android 17). The setting lasts until the node loses power or the phone
 * restarts.
 */
public final class HdUsb {
    private HdUsb() {
    }

    static final int VID = 0x0fe6, PID = 0x9900;
    static final String P_ASK = "hdusb_ask", P_AUTO = "hdusb_auto", P_BOOT = "hdusb_boot";
    private static final String CH = "hdusb";

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("hdusb", Context.MODE_PRIVATE);
    }

    static UsbDevice find(Context c) {
        if (Build.VERSION.SDK_INT < 21) return null;
        UsbManager um = (UsbManager) c.getSystemService(Context.USB_SERVICE);
        if (um == null) return null;
        try {
            for (UsbDevice d : um.getDeviceList().values())
                if (d.getVendorId() == VID && d.getProductId() == PID) return d;
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    /**
     * Puts the chip in its standard Ethernet configuration and releases it. Returns a sentence for the person.
     * Never sends any vendor command (those leave the chip in a framing Android cannot read until it loses power).
     */
    @TargetApi(21)
    static String toEthernet(Context c, UsbDevice d) {
        UsbManager um = (UsbManager) c.getSystemService(Context.USB_SERVICE);
        if (um == null || d == null) return "No HT-HD01 on the USB port.";
        if (!um.hasPermission(d)) return "YCC has no permission for the USB device yet.";
        for (int i = 0; i < d.getConfigurationCount(); i++) {
            UsbConfiguration cfg = d.getConfiguration(i);
            boolean ctl = false, data = false;
            for (int j = 0; j < cfg.getInterfaceCount(); j++) {
                UsbInterface f = cfg.getInterface(j);
                if (f.getInterfaceClass() == 2 && f.getInterfaceSubclass() == 6) ctl = true;
                if (f.getInterfaceClass() == 10) data = true;
            }
            if (!ctl || !data) continue;
            UsbDeviceConnection conn = um.openDevice(d);
            if (conn == null) return "Could not open the USB device.";
            try {
                byte[] b = new byte[1];
                int r = conn.controlTransfer(0x80, 0x08, 0, 0, b, 1, 1000); // GET_CONFIGURATION
                if (r == 1 && (b[0] & 0xff) == cfg.getId()) return "already";
                // setConfiguration fails if the chip is already in that configuration (checked above)
                boolean ok = conn.setConfiguration(cfg);
                r = conn.controlTransfer(0x80, 0x08, 0, 0, b, 1, 1000);
                if (r == 1 && (b[0] & 0xff) == cfg.getId()) return "switched";
                return "The chip did not switch (" + (ok ? "it stayed in configuration " + (r == 1 ? b[0] & 0xff : -1) : "Android refused") + ").";
            } finally {
                conn.close(); // hands the interfaces to Android's own USB Ethernet driver
            }
        }
        return "This USB device has no standard Ethernet configuration.";
    }

    /** The phone's wired Ethernet network (an Android "Ethernet" network), or null. */
    @TargetApi(21)
    static Network ethernet(Context c) {
        if (Build.VERSION.SDK_INT < 21) return null;
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return null;
        try {
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return n;
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    /** One line: "USB Ethernet: up, eth0 10.41.0.138, node 10.41.0.1" or why not. */
    @TargetApi(21)
    static String status(Context c) {
        if (Build.VERSION.SDK_INT < 21) return "USB Ethernet: needs Android 5 or newer.";
        Network n = ethernet(c);
        UsbDevice d = find(c);
        if (n == null) return d == null ? "USB Ethernet: no HT-HD01 on this phone's USB port."
                : "USB Ethernet: HT-HD01 plugged in, no Ethernet network yet (tap \"Use it as Ethernet\").";
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        LinkProperties lp = cm.getLinkProperties(n);
        StringBuilder s = new StringBuilder("USB Ethernet: up");
        if (lp != null) {
            s.append(", ").append(lp.getInterfaceName());
            for (android.net.LinkAddress la : lp.getLinkAddresses())
                if (la.getAddress() instanceof Inet4Address) s.append(' ').append(la.getAddress().getHostAddress());
            for (android.net.RouteInfo r : lp.getRoutes())
                if (r.getGateway() instanceof Inet4Address && !r.getGateway().isAnyLocalAddress()) {
                    s.append(", node ").append(r.getGateway().getHostAddress());
                    break;
                }
        }
        s.append(". YCC's mesh traffic uses it. Other apps (browser, ATAK) use the cable automatically when WiFi and mobile "
                + "data are off; while WiFi is on, Android keeps WiFi for them.");
        return s.toString();
    }

    /** Switch, then wait up to 20 s for Android's Ethernet network; result on the UI thread as a toast. */
    static void switchAndReport(final Context c, final UsbDevice d) {
        final Context app = c.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                String r = Build.VERSION.SDK_INT >= 21 ? toEthernet(app, d) : "Needs Android 5 or newer.";
                String msg;
                if ("switched".equals(r) || "already".equals(r)) {
                    Network n = null;
                    for (int i = 0; i < 20 && n == null; i++) {
                        n = ethernet(app);
                        if (n == null) try {
                            Thread.sleep(1000);
                        } catch (InterruptedException e) {
                            break;
                        }
                    }
                    msg = n != null ? status(app) : "HT-HD01 set to standard USB Ethernet, but Android brought up no Ethernet network in 20 s "
                            + "(this phone may lack the driver, or the node is still starting).";
                } else msg = "HT-HD01 USB: " + r;
                final String m = msg;
                new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(app, m, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }, "hdusb").start();
    }

    /** Asks Android for the USB permission (a system prompt), then switches. */
    static void request(final Activity a) {
        final UsbDevice d = find(a);
        if (d == null) {
            Toast.makeText(a, "No HT-HD01 on the USB port (is the node's USB mode on?)", Toast.LENGTH_LONG).show();
            return;
        }
        UsbManager um = (UsbManager) a.getSystemService(Context.USB_SERVICE);
        if (um.hasPermission(d)) {
            switchAndReport(a, d);
            return;
        }
        final String act = a.getPackageName() + ".HDUSB_PERMISSION";
        BroadcastReceiver br = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                try {
                    c.getApplicationContext().unregisterReceiver(this);
                } catch (RuntimeException ignored) {
                }
                if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) switchAndReport(c, d);
                else Toast.makeText(c, "USB permission not given", Toast.LENGTH_SHORT).show();
            }
        };
        if (Build.VERSION.SDK_INT >= 33)
            a.getApplicationContext().registerReceiver(br, new android.content.IntentFilter(act), Context.RECEIVER_NOT_EXPORTED);
        else a.getApplicationContext().registerReceiver(br, new android.content.IntentFilter(act));
        int fl = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        um.requestPermission(d, PendingIntent.getBroadcast(a, 7, new Intent(act).setPackage(a.getPackageName()), fl | PendingIntent.FLAG_UPDATE_CURRENT));
    }

    /**
     * Started by Android when an HT-HD01 is plugged in (USB_DEVICE_ATTACHED; the person picked YCC for it, which also
     * gives the USB permission). Asks once per plug-in, unless "always" was chosen.
     */
    public static final class AttachActivity extends Activity {
        @Override
        protected void onCreate(Bundle b) {
            super.onCreate(b);
            if (getIntent() != null && getIntent().getBooleanExtra("ask", false)) { // the start-up notification
                if (Build.VERSION.SDK_INT >= 21) request(this);
                finish();
                return;
            }
            final UsbDevice d = getIntent() == null ? null : (UsbDevice) getIntent().getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if (d == null || d.getVendorId() != VID || d.getProductId() != PID || Build.VERSION.SDK_INT < 21) {
                finish();
                return;
            }
            final SharedPreferences p = prefs(this);
            if (p.getBoolean(P_AUTO, false)) {
                switchAndReport(this, d);
                finish();
                return;
            }
            new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK).setTitle("HT-HD01 plugged in")
                    .setMessage("Use the node as wired Ethernet on this phone?\n\nYCC's mesh traffic (radio, chat, node settings) "
                            + "then goes over the cable; other apps stay on WiFi / mobile data. It lasts until the node loses power "
                            + "or the phone restarts.")
                    .setPositiveButton("Yes", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface di, int w) {
                            switchAndReport(AttachActivity.this, d);
                        }
                    })
                    .setNeutralButton("Always", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface di, int w) {
                            p.edit().putBoolean(P_AUTO, true).apply();
                            switchAndReport(AttachActivity.this, d);
                        }
                    })
                    .setNegativeButton("No", null)
                    .setOnDismissListener(new DialogInterface.OnDismissListener() {
                        @Override
                        public void onDismiss(DialogInterface di) {
                            finish();
                        }
                    }).show();
        }
    }

    /**
     * Optional (off by default, Mesh controller > More > HT-HD01 v2 mods): at phone start-up, put an HT-HD01 already on
     * the USB port in Ethernet mode. Needs the USB permission to have been kept ("Always open YCC" ticked when Android
     * asked); otherwise it leaves a notification to tap.
     */
    public static final class Boot extends BroadcastReceiver {
        @Override
        public void onReceive(final Context c, Intent i) {
            if (i == null || !Intent.ACTION_BOOT_COMPLETED.equals(i.getAction())) return;
            if (!prefs(c).getBoolean(P_BOOT, false) || Build.VERSION.SDK_INT < 21) return;
            final PendingResult pr = goAsync();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        UsbDevice d = null;
                        for (int k = 0; k < 15 && d == null; k++) { // the USB bus may still be coming up
                            d = find(c);
                            if (d == null) Thread.sleep(2000);
                        }
                        if (d == null) return;
                        UsbManager um = (UsbManager) c.getSystemService(Context.USB_SERVICE);
                        if (um.hasPermission(d)) {
                            String r = toEthernet(c, d);
                            if (!"switched".equals(r) && !"already".equals(r)) bootNote(c, "HT-HD01 USB: " + r);
                        } else bootNote(c, "HT-HD01 on USB: tap to use it as Ethernet");
                    } catch (Exception ignored) {
                    } finally {
                        pr.finish();
                    }
                }
            }, "hdusb-boot").start();
        }

        private static void bootNote(Context c, String text) {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(CH, "HT-HD01 USB", NotificationManager.IMPORTANCE_DEFAULT));
                b = new Notification.Builder(c, CH);
            } else b = new Notification.Builder(c);
            int fl = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
            Intent open = new Intent(c, AttachActivity.class).putExtra("ask", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            b.setContentTitle("YCC").setContentText(text).setSmallIcon(android.R.drawable.stat_notify_more).setAutoCancel(true)
                    .setContentIntent(PendingIntent.getActivity(c, 71, open, fl | PendingIntent.FLAG_UPDATE_CURRENT));
            nm.notify(71, b.build());
        }
    }
}
