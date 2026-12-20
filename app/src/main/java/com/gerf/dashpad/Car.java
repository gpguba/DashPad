package com.gerf.dashpad;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import com.gerf.dashpad.tesla.Client;
import com.gerf.dashpad.tesla.EcdhKey;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/** The Remote tab's engine: one BLE link + one protocol client, kept for the app's lifetime. */
final class Car {
    interface Listener {
        void onCarState();

        /** Something the car reported on its own (e.g. add-key progress). */
        default void onNotice(boolean ok, String message) {}
    }

    private static Car instance;

    static synchronized Car get(Context c) {
        if (instance == null) instance = new Car(c.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor();
    private final List<Listener> listeners = new ArrayList<>();
    private CarLink link;
    private Client client;
    String linkState = "Not connected";
    boolean linkUp, vcsecReady, infoReady;
    private Runnable afterConnect;

    private Car(Context ctx) {
        this.ctx = ctx;
        prefs = ctx.getSharedPreferences("car", Context.MODE_PRIVATE);
    }

    String vin() {
        return prefs.getString("vin", "");
    }

    void setVin(String v) {
        prefs.edit().putString("vin", v).apply();
        disconnect();
    }

    static boolean validVin(String v) {
        return v != null && v.matches("[A-HJ-NPR-Z0-9]{17}");
    }

    EcdhKey key() {
        return KeyHolder.get(ctx);
    }

    void listen(Listener l) {
        listeners.add(l);
    }

    void unlisten(Listener l) {
        listeners.remove(l);
    }

    private void tellListeners(boolean ok, String message) {
        for (Listener l : new ArrayList<>(listeners)) l.onNotice(ok, message);
    }

    private void changed() {
        main.post(() -> {
            for (Listener l : new ArrayList<>(listeners)) l.onCarState();
        });
    }

    boolean connected() {
        return linkUp;
    }

    /** Connects (if needed) and then runs {@code then} on the main thread. */
    void connect(Runnable then) {
        String vin = vin();
        if (!validVin(vin)) {
            linkState = "Enter the car's VIN first";
            changed();
            return;
        }
        if (linkUp) {
            if (then != null) main.post(then);
            return;
        }
        afterConnect = then;
        if (link != null) return; // already trying
        EcdhKey key = key();
        link = new CarLink(ctx, new CarLink.Listener() {
            @Override
            public void onState(String state, boolean connected) {
                main.post(() -> {
                    linkState = state;
                    boolean was = linkUp;
                    linkUp = connected;
                    if (connected && !was) {
                        Runnable r = afterConnect;
                        afterConnect = null;
                        if (r != null) r.run();
                    }
                    if (!connected) {
                        if (client != null) client.reset("Bluetooth link dropped");
                        if (!state.startsWith("Looking") && !state.startsWith("Connecting")) {
                            link = null;
                            afterConnect = null;
                        }
                    }
                    changed();
                });
            }

            @Override
            public void onMessage(byte[] message) {
                if (client != null) client.onMessage(message);
            }
        });
        client = new Client(key, vin, msg -> {
            CarLink l = link;
            if (l != null) l.write(msg);
        }, new Client.Events() {
            @Override
            public void log(String line) {
                AppLog.add("car", line);
            }

            @Override
            public void notice(boolean ok, boolean done, String message) {
                main.post(() -> {
                    tellListeners(ok, message);
                    if (ok && done) {
                        // Key added: confirm it works.
                        main.postDelayed(() -> checkKey((ok2, msg2) -> tellListeners(ok2, msg2)), 1500);
                    }
                });
            }

            @Override
            public void session(int domain, boolean ready) {
                main.post(() -> {
                    if (domain == Client.VCSEC) vcsecReady = ready;
                    if (domain == Client.INFOTAINMENT) infoReady = ready;
                    changed();
                });
            }
        }, ex);
        link.connect(vin);
        changed();
    }

    void disconnect() {
        if (link != null) link.close();
        link = null;
        if (client != null) client.close();
        client = null;
        linkUp = vcsecReady = infoReady = false;
        linkState = "Not connected";
        changed();
    }

    /** Sets up both sessions; reports whether the car accepts this phone's key. */
    void checkKey(Client.Result r) {
        connect(() -> client.handshake(Client.VCSEC, (ok, msg) -> {
            if (!ok) {
                post(r, false, msg);
                return;
            }
            client.handshake(Client.INFOTAINMENT, (ok2, msg2) -> post(r, ok2,
                    ok2 ? "This phone is a key for the car" : "Security OK, infotainment: " + msg2));
        }));
    }

    void addKey(Client.Result r) {
        connect(() -> client.sendAddKeyRequest(com.gerf.dashpad.tesla.Cmd.ROLE_DRIVER, (ok, msg) -> post(r, ok, msg)));
    }

    void send(int domain, byte[] payload, String label, Client.Result r) {
        connect(() -> client.send(domain, payload, label, (ok, msg) -> post(r, ok, msg)));
    }

    private void post(Client.Result r, boolean ok, String msg) {
        main.post(() -> {
            if (r != null) r.done(ok, msg);
        });
    }
}
