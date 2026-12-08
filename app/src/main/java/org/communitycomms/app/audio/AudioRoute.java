package org.communitycomms.app.audio;

import android.annotation.TargetApi;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;

/**
 * Where radio audio, the microphone and the Call ring go (Audio page, cog buttons).
 * <ul>
 * <li>Sound: Automatic (loudspeaker unless a headset is in), Loudspeaker always, or Earpiece /
 * headset (never the loudspeaker).</li>
 * <li>Microphone: Automatic, or one input device picked by type (Android 6+).</li>
 * <li>Ringer: Automatic (follows media audio), or Loudspeaker always (Android 6+), so a Call is
 * heard even with headphones in.</li>
 * </ul>
 */
public final class AudioRoute {
    public static final int OUT_AUTO = 0, OUT_SPEAKER = 1, OUT_EARPIECE = 2;
    public static final String[] OUT_NAMES = {"Automatic (loudspeaker unless a headset is plugged in)",
            "Loudspeaker always", "Earpiece or headset (never the loudspeaker)"};

    private AudioRoute() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    public static int out(Context c) {
        return sp(c).getInt("audioOut", OUT_AUTO);
    }

    public static void setOut(Context c, int v) {
        sp(c).edit().putInt("audioOut", v).commit();
    }

    /** 0 = automatic, else an AudioDeviceInfo type. Read by Capture on every start. */
    public static volatile int micType;
    public static volatile boolean ringSpeaker;

    public static void load(Context c) {
        micType = sp(c).getInt("micType", 0);
        ringSpeaker = sp(c).getBoolean("ringSpeaker", true); // the loudspeaker unless chosen otherwise (Audio page)
    }

    public static void setMicType(Context c, int t) {
        micType = t;
        sp(c).edit().putInt("micType", t).commit();
    }

    public static void setRingSpeaker(Context c, boolean on) {
        ringSpeaker = on;
        sp(c).edit().putBoolean("ringSpeaker", on).commit();
    }

    /** Loudspeaker on or off for radio audio, given the setting and what is plugged in. */
    @SuppressWarnings("deprecation")
    public static boolean wantSpeaker(Context c, AudioManager am, boolean wiredIn) {
        int o = out(c);
        if (o == OUT_SPEAKER) return true;
        if (o == OUT_EARPIECE) return false;
        return !wiredIn && !am.isBluetoothScoOn();
    }

    /**
     * Radio audio would go only to the person's own ears right now: wired / USB headphones, or a
     * Bluetooth headset that is actually carrying the radio, and "Loudspeaker always" is not chosen.
     * Then silent / vibrate does not mean "keep quiet" for the radio. This follows where the sound
     * really goes, not just what is connected: Bluetooth headphones whose call link (SCO) is not up
     * would leave the radio on the loudspeaker, so they do not count.
     *
     * @param media the radio plays on the media stream (stereo pan, a TV), which Bluetooth audio (A2DP) carries
     */
    @SuppressWarnings("deprecation")
    public static boolean privateOut(Context c, AudioManager am, boolean media) {
        if (am == null || out(c) == OUT_SPEAKER) return false;
        if (am.isWiredHeadsetOn()) return true; // wired headset or headphones (and USB headsets on newer Android)
        if (am.isBluetoothScoOn()) return true; // the radio is on the Bluetooth headset's call link
        if (Build.VERSION.SDK_INT >= 31) {
            AudioDeviceInfo cd = am.getCommunicationDevice();
            if (cd != null && isEars(cd.getType())) return true;
        }
        if (Build.VERSION.SDK_INT >= 23) {
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                int t = d.getType();
                if (t == 4 || t == 22) return true; // wired headphones, USB headset (older isWiredHeadsetOn misses some)
            }
        }
        return media && musicHeadphones(am); // voice on the media stream goes to Bluetooth audio
    }

    /** Bluetooth headphones that play media are connected (A2DP, BLE audio headset, hearing aid). */
    @SuppressWarnings("deprecation")
    public static boolean musicHeadphones(AudioManager am) {
        if (am == null) return false;
        if (Build.VERSION.SDK_INT >= 23) {
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                int t = d.getType();
                if (t == 8 || t == 26 || t == 23) return true;
            }
            return false;
        }
        return am.isBluetoothA2dpOn();
    }

    /** Wired headset 3, headphones 4, Bluetooth SCO 7, A2DP 8, USB headset 22, hearing aid 23, BLE headset 26 (not BLE speaker 27). */
    private static boolean isEars(int t) {
        return t == 3 || t == 4 || t == 7 || t == 8 || t == 22 || t == 23 || t == 26;
    }

    @SuppressWarnings("deprecation")
    public static String describeOut(Context c, AudioManager am) {
        if (am.isBluetoothScoOn()) return "Bluetooth headset";
        boolean wired = am.isWiredHeadsetOn();
        if (wantSpeaker(c, am, wired)) return "Loudspeaker";
        return wired ? "Wired headset" : "Earpiece";
    }

    @SuppressWarnings("deprecation")
    public static String describeMic(Context c, AudioManager am) {
        if (micType != 0) return typeName(micType) + " (chosen)";
        if (am.isBluetoothScoOn()) return "Bluetooth headset microphone";
        if (Build.VERSION.SDK_INT >= 23) {
            for (AudioDeviceInfo d : inputs(am)) if (d.getType() == AudioDeviceInfo.TYPE_WIRED_HEADSET) return "Headset microphone";
        } else if (am.isWiredHeadsetOn()) {
            return "Headset microphone (if the headset has one)";
        }
        return "Phone microphone";
    }

    @SuppressWarnings("deprecation")
    public static String describeRing(AudioManager am) {
        if (ringSpeaker && Build.VERSION.SDK_INT >= 23) return "Loudspeaker (always)";
        if (am.isWiredHeadsetOn()) return "Wired headset";
        if (am.isBluetoothA2dpOn()) return "Bluetooth audio";
        return "Loudspeaker";
    }

    @TargetApi(23)
    public static List<AudioDeviceInfo> inputs(AudioManager am) {
        List<AudioDeviceInfo> out = new ArrayList<AudioDeviceInfo>();
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            boolean dup = false;
            for (AudioDeviceInfo o : out) if (o.getType() == d.getType()) dup = true;
            // Only real microphones (not tuners, telephony or the system's internal "submix").
            boolean mic = false;
            for (int t : MIC_TYPES) if (t == d.getType()) mic = true;
            if (!dup && mic) out.add(d);
        }
        return out;
    }

    /** Built-in mic, wired headset, line in, Bluetooth SCO, USB device, USB headset, Bluetooth LE headset. */
    private static final int[] MIC_TYPES = {15, 3, 5, 7, 11, 22, 26};

    public static String typeName(int t) {
        switch (t) {
            case 5: return "Line in";
            case 26: return "Bluetooth LE headset microphone";
            case 15: return "Phone microphone";          // TYPE_BUILTIN_MIC
            case 3: return "Wired headset microphone";   // TYPE_WIRED_HEADSET
            case 7: return "Bluetooth headset microphone"; // TYPE_BLUETOOTH_SCO
            case 11: return "USB microphone";            // TYPE_USB_DEVICE
            case 22: return "USB headset microphone";    // TYPE_USB_HEADSET
            default: return "Input type " + t;
        }
    }

    /** Capture: point the recording at the chosen microphone, when there is one. */
    @TargetApi(23)
    public static void applyMic(android.media.AudioRecord r, Context c) {
        if (micType == 0 || Build.VERSION.SDK_INT < 23) return;
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (d.getType() == micType) {
                r.setPreferredDevice(d);
                return;
            }
        }
    }

    /** CallRinger: the ring on the loudspeaker even with a headset in, when chosen. */
    @TargetApi(23)
    public static void applyRing(android.media.AudioTrack t, Context c) {
        if (!ringSpeaker || Build.VERSION.SDK_INT < 23) return;
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (d.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                t.setPreferredDevice(d);
                return;
            }
        }
    }
}
