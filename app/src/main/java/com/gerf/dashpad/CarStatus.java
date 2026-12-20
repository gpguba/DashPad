package com.gerf.dashpad;

import android.content.Context;
import android.content.SharedPreferences;

import com.gerf.dashpad.tesla.CarState;
import com.gerf.dashpad.tesla.Client;

/** Last known car status for the widget, kept in prefs so it survives the app being closed. */
final class CarStatus {
    private static final long BATTERY_STALE_MS = 30 * 60_000;
    private static final long BUSY_MAX_MS = 120_000;

    private CarStatus() {}

    static SharedPreferences p(Context c) {
        return c.getSharedPreferences("status", Context.MODE_PRIVATE);
    }

    static boolean hasStatus(Context c) {
        return p(c).getLong("statusAt", 0) > 0;
    }

    static boolean locked(Context c) {
        int l = p(c).getInt("lock", -1);
        return l == CarState.LOCKED || l == CarState.INTERNAL_LOCKED;
    }

    static boolean open(Context c, String which) {
        return CarState.isOpen(p(c).getInt(which, 0));
    }

    static void setBusy(Context c, String what) {
        p(c).edit().putString("busy", what).putLong("busyAt", System.currentTimeMillis()).apply();
    }

    static String busy(Context c) {
        SharedPreferences s = p(c);
        String b = s.getString("busy", null);
        if (b == null || System.currentTimeMillis() - s.getLong("busyAt", 0) > BUSY_MAX_MS) return null;
        return b;
    }

    static void setMessage(Context c, boolean ok, String msg) {
        p(c).edit().remove("busy").putString("msg", msg).putBoolean("msgOk", ok)
                .putLong("msgAt", System.currentTimeMillis()).apply();
    }

    static void clearBusy(Context c) {
        p(c).edit().remove("busy").apply();
    }

    interface Done {
        void done(boolean ok);
    }

    /**
     * Battery and Sentry from the screen. Tries the combined request first, then one at a time
     * (some firmware may only answer single requests). Saves whatever comes back.
     */
    static void readInfo(Context c, Car car, int wakeMode, Done done) {
        car.infoRequest(CarState.chargeRequest(), "battery and sentry", wakeMode, (ok, msg, p) -> {
            CarState.Charge ch = ok ? CarState.charge(p) : null;
            boolean got = save(c, ch);
            AppLog.add("widget", "battery+sentry read: " + (ok ? (ch == null ? "no vehicle data" : "battery "
                    + ch.battery + " sentry " + ch.sentry) : msg));
            if (got || (!ok && msg != null && msg.startsWith("No reply"))) {
                done.done(got);
                return;
            }
            car.infoRequest(CarState.closuresRequest(), "sentry", Car.NO_WAKE, (ok2, m2, p2) -> {
                CarState.Charge s2 = ok2 ? CarState.charge(p2) : null;
                save(c, s2);
                AppLog.add("widget", "sentry read: " + (ok2 ? (s2 == null ? "no data" : "sentry " + s2.sentry) : m2));
                car.infoRequest(CarState.chargeOnlyRequest(), "battery", Car.NO_WAKE, (ok3, m3, p3) -> {
                    CarState.Charge s3 = ok3 ? CarState.charge(p3) : null;
                    boolean g3 = save(c, s3);
                    AppLog.add("widget", "battery read: " + (ok3 ? (s3 == null ? "no data" : s3.battery + "%") : m3));
                    done.done(g3 || (s2 != null && s2.sentry >= 0));
                });
            });
        });
    }

    /** Saves battery / Sentry if present; true if anything was saved. */
    static boolean save(Context c, CarState.Charge ch) {
        if (ch == null) return false;
        SharedPreferences.Editor e = p(c).edit();
        boolean any = false;
        if (ch.sentry >= 0) {
            e.putInt("sentry", ch.sentry).putLong("sentryAt", System.currentTimeMillis());
            any = true;
        }
        if (ch.battery >= 0) {
            e.putInt("battery", ch.battery).putBoolean("charging", ch.charging)
                    .putInt("rangeKm", ch.rangeMiles >= 0 ? Math.round(ch.rangeMiles * 1.609344f) : -1)
                    .putLong("batteryAt", System.currentTimeMillis());
            any = true;
        }
        e.apply();
        return any;
    }

    private static void finish(Context c, Client.Result done, boolean ok) {
        clearBusy(c);
        CarWidget.updateAll(c);
        if (done != null) done.done(ok, "updated");
    }

    /**
     * Reads the car's body status (works while it sleeps) and, if it's awake or {@code wake} and
     * the battery reading is old, the battery. {@code report}: show failures on the widget.
     */
    static void refresh(Context ctx, boolean wake, boolean report, Client.Result done) {
        Context c = ctx.getApplicationContext();
        Car car = Car.get(c);
        car.vehicleStatus((ok, msg, payload) -> {
            CarState.Body b = ok ? CarState.body(payload) : null;
            if (b == null) {
                if (report) setMessage(c, false, ok ? "Car didn't send its status" : msg);
                else clearBusy(c);
                CarWidget.updateAll(c);
                if (done != null) done.done(false, msg);
                return;
            }
            p(c).edit()
                    .putInt("lock", b.lock).putInt("sleep", b.sleep)
                    .putInt("trunk", b.trunk).putInt("frunk", b.frunk).putInt("chargePort", b.chargePort)
                    .putBoolean("doorOpen", b.anyDoorOpen())
                    .putLong("statusAt", System.currentTimeMillis())
                    .apply();
            AppLog.add("widget", "status lock=" + b.lock + " trunk=" + b.trunk + " frunk=" + b.frunk + " port="
                    + b.chargePort + " sleep=" + b.sleep);
            // The car often reports sleep as unknown, so don't rely on it: ask the screen unless the
            // car says it's asleep. Wake only on a manual refresh with old or missing data.
            boolean asleep = b.sleep == CarState.ASLEEP;
            boolean stale = System.currentTimeMillis() - p(c).getLong("batteryAt", 0) > BATTERY_STALE_MS
                    || p(c).getInt("sentry", -1) < 0;
            boolean wakeOk = wake && stale;
            if (asleep && !wakeOk) {
                finish(c, done, true);
                return;
            }
            if (wakeOk) {
                setBusy(c, "Reading car…");
                CarWidget.updateAll(c);
            }
            readInfo(c, car, wakeOk ? (asleep ? Car.WAKE_FIRST : Car.WAKE_IF_NEEDED) : Car.NO_WAKE,
                    ok2 -> finish(c, done, true));
        });
    }
}
