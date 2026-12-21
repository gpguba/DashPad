package com.gerf.dashpad;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.bluetooth.BluetoothHidDeviceAppSdpSettings;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * Makes the phone a Bluetooth HID device (mouse/keyboard, tablet, touch screen or gamepad) with
 * Android's BluetoothHidDevice profile. Lives for the app's lifetime.
 */
@SuppressLint("MissingPermission")
final class HidPad {
    interface Listener {
        void onHidState();
    }

    private static HidPad instance;

    static synchronized HidPad get(Context c) {
        if (instance == null) instance = new HidPad(c.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Executor onMain = main::post;
    private final List<Listener> listeners = new ArrayList<>();
    private BluetoothHidDevice hid;
    private boolean registered, registering, proxyRequested;
    private int registeredMode = -1;
    private BluetoothDevice host; // connected host (the car)
    private BluetoothDevice connecting;
    String state = "Starting…";

    private HidPad(Context ctx) {
        this.ctx = ctx;
        prefs = ctx.getSharedPreferences("hid", Context.MODE_PRIVATE);
    }

    int mode() {
        return prefs.getInt("mode", Hid.MODE_TOUCHPAD);
    }

    boolean registered() {
        return registered;
    }

    BluetoothDevice host() {
        return host;
    }

    boolean connected() {
        return host != null;
    }

    void listen(Listener l) {
        listeners.add(l);
    }

    void unlisten(Listener l) {
        listeners.remove(l);
    }

    private void changed(String s) {
        if (s != null) {
            state = s;
            AppLog.add("hid", s);
        }
        for (Listener l : new ArrayList<>(listeners)) l.onHidState();
    }

    BluetoothAdapter adapter() {
        BluetoothManager bm = ctx.getSystemService(BluetoothManager.class);
        return bm == null ? null : bm.getAdapter();
    }

    /** Gets the HID profile and registers in the saved mode. Safe to call repeatedly. */
    void start() {
        if (ctx.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            changed("Allow Nearby devices so DashPad can use Bluetooth");
            return;
        }
        BluetoothAdapter a = adapter();
        if (a == null) {
            changed("This phone has no Bluetooth");
            return;
        }
        if (!a.isEnabled()) {
            changed("Bluetooth is off");
            return;
        }
        if (hid != null) {
            if (!registered && !registering) register();
            return;
        }
        if (proxyRequested) return; // already asked; the listener will register
        proxyRequested = true;
        boolean ok = a.getProfileProxy(ctx, new BluetoothProfile.ServiceListener() {
            @Override
            public void onServiceConnected(int profile, BluetoothProfile proxy) {
                main.post(() -> {
                    hid = (BluetoothHidDevice) proxy;
                    AppLog.add("hid", "HID device profile available");
                    register();
                });
            }

            @Override
            public void onServiceDisconnected(int profile) {
                main.post(() -> {
                    hid = null;
                    proxyRequested = false;
                    registered = false;
                    host = null;
                    changed("HID profile went away");
                });
            }
        }, BluetoothProfile.HID_DEVICE);
        if (!ok) {
            proxyRequested = false;
            changed("This phone doesn't offer the Bluetooth HID device profile");
        }
    }

    /** Leave the HID profile alone when the Touchpad tab isn't in use. */
    void stop() {
        if (hid != null && registered) {
            try {
                if (host != null) hid.disconnect(host);
                hid.unregisterApp();
            } catch (SecurityException ignored) {
            }
            registered = false;
            host = null;
            AppLog.add("hid", "touchpad off (tab closed)");
        }
    }

    void setMode(int mode) {
        if (mode == mode()) return;
        prefs.edit().putInt("mode", mode).apply();
        if (hid != null && registered) {
            AppLog.add("hid", "switching to " + Hid.MODE_NAMES[mode]);
            if (host != null) hid.disconnect(host);
            hid.unregisterApp(); // onAppStatusChanged(false) re-registers in the new mode
            registered = false;
            registering = true;
        } else {
            register();
        }
        changed(null);
    }

    private void register() {
        if (hid == null) return;
        int mode = mode();
        String name = "DashPad " + Hid.MODE_NAMES[mode];
        byte subclass = mode == Hid.MODE_GAMEPAD ? (byte) BluetoothHidDevice.SUBCLASS2_GAMEPAD
                : (byte) BluetoothHidDevice.SUBCLASS1_COMBO;
        BluetoothHidDeviceAppSdpSettings sdp = new BluetoothHidDeviceAppSdpSettings(name, "DashPad car controller",
                "DashPad", subclass, Hid.descriptor(mode));
        registering = true;
        boolean ok;
        try {
            ok = hid.registerApp(sdp, null, null, onMain, callback);
        } catch (SecurityException e) {
            ok = false;
        }
        AppLog.add("hid", "register " + name + " -> " + ok);
        if (!ok) {
            registering = false;
            changed("Couldn't register as a Bluetooth " + Hid.MODE_NAMES[mode]
                    + ". Another app may be using the HID profile.");
        }
    }

    private final BluetoothHidDevice.Callback callback = new BluetoothHidDevice.Callback() {
        @Override
        public void onAppStatusChanged(BluetoothDevice plugged, boolean reg) {
            registering = false;
            registered = reg;
            if (reg) {
                registeredMode = mode();
                changed("Ready as a Bluetooth " + Hid.MODE_NAMES[registeredMode]
                        + (plugged != null ? " (last host " + label(plugged) + ")" : ""));
                if (plugged != null && host == null) {
                    AppLog.add("hid", "reconnecting to " + label(plugged));
                    hid.connect(plugged);
                }
            } else {
                host = null;
                if (registeredMode != mode()) {
                    AppLog.add("hid", "unregistered; registering in the new mode");
                    register();
                } else {
                    changed("HID unregistered (Android does this when DashPad goes to the background)");
                }
            }
        }

        @Override
        public void onConnectionStateChanged(BluetoothDevice d, int st) {
            String n = label(d);
            switch (st) {
                case BluetoothProfile.STATE_CONNECTED:
                    host = d;
                    connecting = null;
                    changed("Connected to " + n);
                    break;
                case BluetoothProfile.STATE_CONNECTING:
                    changed("Connecting to " + n + "…");
                    break;
                case BluetoothProfile.STATE_DISCONNECTING:
                    changed("Disconnecting from " + n + "…");
                    break;
                default:
                    boolean wasHost = d.equals(host);
                    if (wasHost) host = null;
                    if (d.equals(connecting)) {
                        connecting = null;
                        changed(n + " didn't accept the HID connection");
                    } else {
                        changed(wasHost ? "Disconnected from " + n : n + " disconnected");
                    }
            }
        }

        @Override
        public void onGetReport(BluetoothDevice d, byte type, byte id, int bufferSize) {
            AppLog.add("hid", "host asked for report type " + type + " id " + id);
            byte[] r;
            switch (id) {
                case Hid.ID_MOUSE: r = Hid.mouse(0, 0, 0, 0, 0); break;
                case Hid.ID_KEYBOARD: r = Hid.keyboard(0, 0); break;
                case Hid.ID_CONSUMER: r = Hid.consumer(0); break;
                case Hid.ID_TABLET: r = Hid.tablet(0, 0, 0, 0); break;
                case Hid.ID_TOUCH: r = Hid.touch(false, 0, 0); break;
                case Hid.ID_GAMEPAD: r = Hid.gamepad(0, 8, 128, 128, 128, 128, 0, 0); break;
                default:
                    hid.reportError(d, BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID);
                    return;
            }
            hid.replyReport(d, type, id, r);
        }

        @Override
        public void onSetReport(BluetoothDevice d, byte type, byte id, byte[] data) {
            AppLog.add("hid", "host set report type " + type + " id " + id);
            hid.reportError(d, BluetoothHidDevice.ERROR_RSP_SUCCESS);
        }

        @Override
        public void onSetProtocol(BluetoothDevice d, byte protocol) {
            AppLog.add("hid", "host set protocol " + (protocol == 0 ? "boot" : "report"));
        }

        @Override
        public void onInterruptData(BluetoothDevice d, byte id, byte[] data) {
            AppLog.add("hid", "host sent output report " + id);
        }

        @Override
        public void onVirtualCableUnplug(BluetoothDevice d) {
            host = null;
            changed(label(d) + " unplugged the virtual cable (forgot this device)");
        }
    };

    /** Connects to a paired host (e.g. the car, if this phone is already paired with it). */
    void connectTo(BluetoothDevice d) {
        if (hid == null || !registered) {
            changed("Not registered yet");
            return;
        }
        connecting = d;
        boolean ok = hid.connect(d);
        AppLog.add("hid", "connect " + label(d) + " -> " + ok);
        if (!ok) changed("Couldn't start a connection to " + label(d));
    }

    void disconnect() {
        if (hid != null && host != null) hid.disconnect(host);
    }

    List<BluetoothDevice> pairedDevices() {
        List<BluetoothDevice> out = new ArrayList<>();
        BluetoothAdapter a = adapter();
        if (a == null) return out;
        Set<BluetoothDevice> bonded = a.getBondedDevices();
        if (bonded == null) return out;
        for (BluetoothDevice d : bonded) {
            // Hosts that would take a mouse: cars, computers, phones/tablets, TVs.
            BluetoothClass c = d.getBluetoothClass();
            int major = c == null ? -1 : c.getMajorDeviceClass();
            if (major == BluetoothClass.Device.Major.PERIPHERAL || major == BluetoothClass.Device.Major.WEARABLE
                    || major == BluetoothClass.Device.Major.HEALTH) {
                continue;
            }
            out.add(d);
        }
        // Likely cars first
        out.sort((x, y) -> Integer.compare(score(y), score(x)));
        return out;
    }

    private static int score(BluetoothDevice d) {
        String n = label(d).toLowerCase();
        int s = 0;
        if (n.contains("tesla") || n.contains("model")) s += 10;
        BluetoothClass c = d.getBluetoothClass();
        if (c != null && c.getMajorDeviceClass() == BluetoothClass.Device.Major.AUDIO_VIDEO) s += 2;
        return s;
    }

    static String label(BluetoothDevice d) {
        if (d == null) return "?";
        String n = null;
        try {
            n = d.getAlias();
            if (n == null) n = d.getName();
        } catch (SecurityException ignored) {
        }
        return n == null ? d.getAddress() : n;
    }

    // ---- sending ----

    boolean send(int id, byte[] report) {
        BluetoothDevice h = host;
        if (hid == null || h == null) return false;
        try {
            return hid.sendReport(h, id, report);
        } catch (RuntimeException e) {
            return false;
        }
    }

    void key(int usageWithMods) {
        if (usageWithMods < 0) return;
        int mods = (usageWithMods >> 8) & 0xFF, usage = usageWithMods & 0xFF;
        send(Hid.ID_KEYBOARD, Hid.keyboard(mods, usage));
        send(Hid.ID_KEYBOARD, Hid.keyboard(0, 0));
    }

    void consumer(int usage) {
        send(Hid.ID_CONSUMER, Hid.consumer(usage));
        send(Hid.ID_CONSUMER, Hid.consumer(0));
    }

    void type(CharSequence s) {
        for (int i = 0; i < s.length(); i++) key(Hid.usageFor(s.charAt(i)));
    }
}
