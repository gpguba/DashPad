package com.gerf.dashpad;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import com.gerf.dashpad.tesla.Client;
import com.gerf.dashpad.tesla.Cmd;
import com.gerf.dashpad.tesla.EcdhKey;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/**
 * The Remote tab's engine (also used by Home screen shortcuts): one BLE link + one protocol
 * client, shared by the whole app. Callbacks arrive on the main thread.
 */
final class Car {
    interface Listener {
        void onCarState();

        /** Something the car reported on its own (e.g. add-key progress). */
        default void onNotice(boolean ok, String message) {}
    }

    /** Marker for results that shouldn't trigger a widget refresh (status reads themselves). */
    interface Quiet extends Client.Result {}

    /** Step-by-step progress for a longer action (shortcuts show it). */
    interface Progress {
        void step(String s);
    }

    static final int CP_TOGGLE = 0, CP_OPEN = 1, CP_CLOSE = 2;
    private static final long IDLE_MS = 3 * 60_000; // drop the BLE link after this long unused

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
    private final List<Runnable> onUp = new ArrayList<>();
    private final List<Client.Result> onDown = new ArrayList<>();
    private CarLink link;
    private Client client;
    private boolean noScan;
    String linkState = "Not connected";
    boolean linkUp, vcsecReady, infoReady;
    private final Runnable idle = () -> {
        if (linkUp) {
            AppLog.add("car", "idle, disconnecting");
            disconnect();
        }
    };

    private Car(Context ctx) {
        this.ctx = ctx;
        prefs = ctx.getSharedPreferences("car", Context.MODE_PRIVATE);
    }

    String vin() {
        return prefs.getString("vin", "");
    }

    void setVin(String v) {
        prefs.edit().putString("vin", v).remove("addr").apply();
        disconnect();
    }

    String savedAddress() {
        return prefs.getString("addr", null);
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

    private void touch() {
        main.removeCallbacks(idle);
        main.postDelayed(idle, IDLE_MS);
    }

    /** Connects if needed, then runs {@code then}; {@code fail} gets the reason if it can't. */
    private void connect(Runnable then, Client.Result fail) {
        String vin = vin();
        if (!validVin(vin)) {
            linkState = "Enter the car's VIN first";
            changed();
            post(fail, false, "Enter and save the car's VIN in DashPad first.");
            return;
        }
        touch();
        if (linkUp) {
            main.post(then);
            return;
        }
        onUp.add(then);
        onDown.add(fail);
        if (link != null) return; // already trying
        EcdhKey key = key();
        link = new CarLink(ctx, new CarLink.Listener() {
            @Override
            public void onState(String state, boolean connected) {
                main.post(() -> linkState(state, connected));
            }

            @Override
            public void onMessage(byte[] message) {
                Client c = client;
                if (c != null) c.onMessage(message);
            }

            @Override
            public void onAddress(String address) {
                prefs.edit().putString("addr", address).apply();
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
            public void late(boolean ok, String label, String detail) {
                main.post(() -> {
                    String m = ok ? label + " went through ✓" : label + ": " + detail;
                    tellListeners(ok, m);
                    if (CarWidget.hasWidgets(ctx)) {
                        CarStatus.setMessage(ctx, ok, ok ? "Done ✓ (late reply)" : detail);
                        CarWidget.updateAll(ctx);
                        if (ok) commandDone(true);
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
        link.connect(vin, savedAddress(), !noScan);
        noScan = false;
        changed();
    }

    private void linkState(String state, boolean connected) {
        linkState = state;
        boolean was = linkUp;
        linkUp = connected;
        if (connected && !was) {
            List<Runnable> run = new ArrayList<>(onUp);
            onUp.clear();
            onDown.clear();
            for (Runnable r : run) r.run();
            // Any connection (app, shortcut or widget) also freshens the widget's status and battery.
            if (CarWidget.hasWidgets(ctx)) {
                main.removeCallbacks(widgetRefresh);
                main.postDelayed(widgetRefresh, 1500);
            }
        }
        if (!connected) {
            if (client != null) client.reset("Bluetooth link dropped");
            boolean trying = state.startsWith("Looking") || state.startsWith("Connecting");
            if (!trying) {
                link = null;
                vcsecReady = infoReady = false;
                List<Client.Result> fails = new ArrayList<>(onDown);
                onUp.clear();
                onDown.clear();
                for (Client.Result f : fails) post(f, false, state);
            }
        }
        changed();
    }

    /** The next connection uses only the saved address (background status checks). */
    void noScanNextConnect() {
        noScan = true;
    }

    /** Drop the link after background work, unless a screen is using it. */
    void releaseIfUnused() {
        main.post(() -> {
            if (listeners.isEmpty() && linkUp) {
                AppLog.add("car", "widget done, disconnecting");
                disconnect();
            }
        });
    }

    void disconnect() {
        main.removeCallbacks(idle);
        CarLink l = link;
        link = null;
        if (l != null) l.close();
        if (client != null) client.close();
        client = null;
        linkUp = vcsecReady = infoReady = false;
        linkState = "Not connected";
        List<Client.Result> fails = new ArrayList<>(onDown);
        onUp.clear();
        onDown.clear();
        for (Client.Result f : fails) post(f, false, "Disconnected");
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
                    ok2 ? "DashPad is a key for the car" : "Security OK, infotainment: " + msg2));
        }), r);
    }

    void addKey(Client.Result r) {
        connect(() -> client.sendAddKeyRequest(Cmd.ROLE_DRIVER, (ok, msg) -> post(r, ok, msg)), r);
    }

    void send(int domain, byte[] payload, String label, Client.Result r) {
        send(domain, payload, label, null, r);
    }

    void send(int domain, byte[] payload, String label, Progress pr, Client.Result r) {
        if (domain == Client.INFOTAINMENT) {
            connect(() -> sendInfo(payload, label, pr, r, true), r);
        } else {
            connect(() -> client.send(domain, payload, label, (ok, msg) -> post(r, ok, msg)), r);
        }
    }

    /**
     * Infotainment commands need the screen awake. If it doesn't answer, wake the car through
     * VCSEC (always listening) and try again while it boots.
     */
    private void sendInfo(byte[] payload, String label, Progress pr, Client.Result r, boolean firstTry) {
        Client c = client;
        if (c == null) {
            post(r, false, "Disconnected");
            return;
        }
        if (firstTry && !infoReady) {
            wakeThenSend(payload, label, pr, r);
            return;
        }
        c.send(Client.INFOTAINMENT, payload, label, (ok, msg) -> {
            if (ok || !asleep(msg)) post(r, ok, msg);
            else main.post(() -> wakeThenSend(payload, label, pr, r));
        });
    }

    private void wakeThenSend(byte[] payload, String label, Progress pr, Client.Result r) {
        Client c = client;
        if (c == null) {
            post(r, false, "Disconnected");
            return;
        }
        step(pr, "Waking the car…");
        c.send(Client.VCSEC, Cmd.rke(Cmd.RKE_WAKE), "wake", (ok, msg) -> {
            if (!ok) post(r, false, msg);
            else main.post(() -> retrySend(payload, label, pr, r, 4));
        });
    }

    private void retrySend(byte[] payload, String label, Progress pr, Client.Result r, int left) {
        Client c = client;
        if (c == null) {
            post(r, false, "Disconnected");
            return;
        }
        step(pr, "Sending " + label + "…");
        c.send(Client.INFOTAINMENT, payload, label, (ok, msg) -> {
            if (ok || left <= 1 || !asleep(msg)) {
                post(r, ok, msg);
            } else {
                step(pr, "Waiting for the car's screen to start…");
                main.postDelayed(() -> retrySend(payload, label, pr, r, left - 1), 1500);
            }
        });
    }

    private static boolean asleep(String msg) {
        return msg != null && msg.startsWith("No reply");
    }

    /**
     * What's playing, for the play slider. Only while already connected: never connects or wakes
     * the car by itself. Keeps the link alive while the Remote tab is on screen.
     */
    void media(Client.Reply r) {
        Client c = client;
        if (!linkUp || c == null) {
            main.post(() -> r.done(false, "not connected", null));
            return;
        }
        touch();
        c.request(Client.INFOTAINMENT, com.gerf.dashpad.tesla.MediaInfo.request(), "media state", true,
                (ok, msg, payload) -> main.post(() -> r.done(ok, msg, payload)));
    }

    /** Opens, closes, or (CP_TOGGLE) flips the charge port, checking its state first. */
    void chargePort(int what, Progress pr, Client.Result r) {
        if (what == CP_OPEN) {
            step(pr, "Connecting…");
            send(Client.INFOTAINMENT, Cmd.chargePortOpen(), "open charge port", pr, (ok, msg) -> {
                if (ok || !notAllowed(msg)) post(r, ok, ok ? "Charge port opened" : msg);
                else main.post(() -> openRefused(pr, r));
            });
            return;
        }
        if (what == CP_CLOSE) {
            step(pr, "Connecting…");
            send(Client.INFOTAINMENT, Cmd.chargePortClose(), "close charge port", pr,
                    (ok, msg) -> post(r, ok, ok ? "Charge port closed" : msg));
            return;
        }
        step(pr, "Connecting…");
        connect(() -> {
            step(pr, "Checking the charge port…");
            client.queryVcsec(Cmd.vcsecStatus(), "car status", (ok, msg, payload) -> main.post(() -> {
                int st = ok ? Cmd.chargePortState(payload) : -1;
                boolean isOpen = st == Cmd.CLOSURE_OPEN || st == Cmd.CLOSURE_AJAR || st == Cmd.CLOSURE_OPENING
                        || st == Cmd.CLOSURE_FAILED_UNLATCH;
                AppLog.add("car", "charge port state " + st + (ok ? "" : " (" + msg + ")") + " -> "
                        + (isOpen ? "close" : "open"));
                if (isOpen) {
                    sendInfo(Cmd.chargePortClose(), "close charge port", pr, (ok2, m2) -> post(r, ok2,
                            ok2 ? "Charge port closed" : m2), true);
                } else {
                    sendInfo(Cmd.chargePortOpen(), "open charge port", pr, (ok2, m2) -> {
                        if (ok2 || !notAllowed(m2)) post(r, ok2, ok2 ? "Charge port opened" : m2);
                        else main.post(() -> openRefused(pr, r));
                    }, true);
                }
            }));
        }, r);
    }

    private static boolean notAllowed(String msg) {
        return msg != null && msg.toLowerCase(java.util.Locale.ROOT).contains("not allowed");
    }

    /**
     * The car said "not allowed" to opening the port. While charging, the cable latch stays
     * locked: stop the charge (what the Tesla app does), then release. Otherwise it's Tesla's rule
     * that the car must be in Park and not switched on for driving.
     */
    private void openRefused(Progress pr, Client.Result r) {
        step(pr, "Checking whether it's charging…");
        infoRequest(com.gerf.dashpad.tesla.CarState.chargeOnlyRequest(), "charge state", NO_WAKE, (ok, msg, payload) -> {
            com.gerf.dashpad.tesla.CarState.Charge c = ok ? com.gerf.dashpad.tesla.CarState.charge(payload) : null;
            if (c == null || !c.charging) {
                post(r, false, "Car won't open the port now. Tesla only allows it in Park with the car "
                        + "not switched on for driving (nobody pressing the brake in the driver's seat).");
                return;
            }
            AppLog.add("car", "charging, so stopping the charge before releasing the cable");
            step(pr, "Stopping the charge…");
            sendInfo(Cmd.chargeStop(), "stop charging", pr, (ok2, m2) -> {
                if (!ok2) {
                    post(r, false, "Couldn't stop charging: " + m2);
                    return;
                }
                main.postDelayed(() -> {
                    step(pr, "Releasing the cable…");
                    sendInfo(Cmd.chargePortOpen(), "open charge port", pr, (ok3, m3) -> post(r, ok3,
                            ok3 ? "Charging stopped, cable released" : "Charging stopped, but " + m3), true);
                }, 2000);
            }, true);
        });
    }

    /** VCSEC vehicle status (locks, doors, trunk, frunk, charge port); answers while the car sleeps. */
    void vehicleStatus(Client.Reply r) {
        connect(() -> client.queryVcsec(Cmd.vcsecStatus(), "car status",
                (ok, msg, payload) -> main.post(() -> r.done(ok, msg, payload))),
                (ok, msg) -> r.done(false, msg, null));
    }

    static final int NO_WAKE = 0, WAKE_IF_NEEDED = 1, WAKE_FIRST = 2;

    /**
     * Infotainment data request (vehicle data). NO_WAKE: ask once. WAKE_IF_NEEDED: ask, and if the
     * screen doesn't answer, wake the car and ask again. WAKE_FIRST: wake, then ask.
     */
    void infoRequest(byte[] req, String label, int wake, Client.Reply r) {
        connect(() -> {
            Client c = client;
            if (c == null) {
                r.done(false, "Disconnected", null);
                return;
            }
            if (wake == WAKE_FIRST && !infoReady) {
                wakeThenRequest(req, label, r);
                return;
            }
            c.request(Client.INFOTAINMENT, req, label, true, (ok, msg, p) -> main.post(() -> {
                if (!ok && wake != NO_WAKE && asleep(msg)) wakeThenRequest(req, label, r);
                else r.done(ok, msg, p);
            }));
        }, (ok, msg) -> r.done(false, msg, null));
    }

    private void wakeThenRequest(byte[] req, String label, Client.Reply r) {
        Client c = client;
        if (c == null) {
            r.done(false, "Disconnected", null);
            return;
        }
        AppLog.add("car", "waking the car to read " + label);
        c.send(Client.VCSEC, Cmd.rke(Cmd.RKE_WAKE), "wake", (ok, msg) -> {
            if (!ok) main.post(() -> r.done(false, msg, null));
            else main.post(() -> requestRetry(req, label, r, 5));
        });
    }

    private void requestRetry(byte[] req, String label, Client.Reply r, int left) {
        Client c = client;
        if (c == null) {
            r.done(false, "Disconnected", null);
            return;
        }
        c.request(Client.INFOTAINMENT, req, label, true, (ok, msg, p) -> main.post(() -> {
            if (ok || left <= 1 || !asleep(msg)) r.done(ok, msg, p);
            else main.postDelayed(() -> requestRetry(req, label, r, left - 1), 1500);
        }));
    }

    private final Runnable widgetRefresh = this::refreshWidget;

    private void refreshWidget() {
        CarStatus.refresh(ctx, false, false, null);
    }

    /** After a command that changes the car, refresh the widget's status (no wake). */
    void commandDone(boolean ok) {
        if (ok && CarWidget.hasWidgets(ctx)) {
            main.removeCallbacks(widgetRefresh);
            main.postDelayed(widgetRefresh, 900);
        }
    }

    private void step(Progress pr, String s) {
        if (pr != null) main.post(() -> pr.step(s));
    }

    private void post(Client.Result r, boolean ok, String msg) {
        touch();
        if (r != null && !(r instanceof Quiet)) commandDone(ok);
        main.post(() -> {
            if (r != null) r.done(ok, msg);
        });
    }
}
