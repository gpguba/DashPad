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
            boolean awake = b.sleep == CarState.AWAKE;
            boolean batteryOld = System.currentTimeMillis() - p(c).getLong("batteryAt", 0) > BATTERY_STALE_MS;
            if (awake || (wake && batteryOld)) {
                if (!awake) {
                    setBusy(c, "Waking the car for the battery…");
                    CarWidget.updateAll(c);
                }
                car.chargeState(!awake, (ok2, msg2, p2) -> {
                    CarState.Charge ch = ok2 ? CarState.charge(p2) : null;
                    if (ch != null && ch.sentry >= 0) p(c).edit().putInt("sentry", ch.sentry).apply();
                    if (ch != null && ch.battery >= 0) {
                        p(c).edit().putInt("battery", ch.battery).putBoolean("charging", ch.charging)
                                .putInt("rangeKm", ch.rangeMiles >= 0 ? Math.round(ch.rangeMiles * 1.609344f) : -1)
                                .putLong("batteryAt", System.currentTimeMillis()).apply();
                    }
                    clearBusy(c);
                    CarWidget.updateAll(c);
                    if (done != null) done.done(true, "updated");
                });
            } else {
                clearBusy(c);
                CarWidget.updateAll(c);
                if (done != null) done.done(true, "updated");
            }
        });
    }
}
