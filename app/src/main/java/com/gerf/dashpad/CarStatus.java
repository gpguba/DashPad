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

    /** A charging cable is in, per a reading from the last 30 minutes. */
    static boolean plugged(Context c) {
        SharedPreferences s = p(c);
        return s.getInt("plugged", -1) == 1 && System.currentTimeMillis() - s.getLong("pluggedAt", 0) < 30 * 60_000;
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
                    + ch.battery + " sentry " + ch.sentry + (Double.isNaN(ch.lat) ? " no location" : " location ok"))
                    : msg));
            if (got && Double.isNaN(ch.lat)) {
                // Battery/Sentry came back but no position: ask for the location on its own.
                car.infoRequest(CarState.locationRequest(), "location", Car.NO_WAKE, (okL, mL, pL) -> {
                    CarState.Charge sl = okL ? CarState.charge(pL) : null;
                    save(c, sl);
                    AppLog.add("widget", "location read: " + (okL ? (sl == null || Double.isNaN(sl.lat)
                            ? "car didn't send a position" : "ok") : mL));
                    done.done(true);
                });
                return;
            }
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
                    car.infoRequest(CarState.locationRequest(), "location", Car.NO_WAKE, (ok4, m4, p4) -> {
                        CarState.Charge s4 = ok4 ? CarState.charge(p4) : null;
                        save(c, s4);
                        AppLog.add("widget", "location read: " + (ok4 ? (s4 == null || Double.isNaN(s4.lat)
                                ? "no data" : "ok") : m4));
                        done.done(g3 || (s2 != null && s2.sentry >= 0));
                    });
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
        if (ch.plugged >= 0) e.putInt("plugged", ch.plugged).putLong("pluggedAt", System.currentTimeMillis());
        if (ch.battery >= 0) {
            e.putInt("battery", ch.battery).putBoolean("charging", ch.charging)
                    .putInt("rangeKm", ch.rangeMiles >= 0 ? Math.round(ch.rangeMiles * 1.609344f) : -1)
                    .putLong("batteryAt", System.currentTimeMillis());
            any = true;
        }
        boolean hasLoc = !Double.isNaN(ch.lat) && !Double.isNaN(ch.lon);
        if (hasLoc) {
            e.putFloat("lat", (float) ch.lat).putFloat("lon", (float) ch.lon).putLong("locAt", System.currentTimeMillis());
            any = true;
        }
        e.apply();
        if (hasLoc) geocode(c, ch.lat, ch.lon);
        return any;
    }

    /**
     * Car position -> short street address ("89 Station Rd") with Android's geocoder, like the
     * Tesla app. Only looks it up again if the car moved more than 30 m. Needs internet; if it
     * fails, the last address stays.
     */
    static void geocode(Context ctx, double lat, double lon) {
        Context c = ctx.getApplicationContext();
        SharedPreferences s = p(c);
        if (s.contains("address")) {
            float[] d = new float[1];
            android.location.Location.distanceBetween(lat, lon, s.getFloat("addrLat", 0), s.getFloat("addrLon", 0), d);
            if (d[0] < 30) return;
        }
        if (!android.location.Geocoder.isPresent()) return;
        android.location.Geocoder g = new android.location.Geocoder(c, java.util.Locale.getDefault());
        java.util.function.Consumer<java.util.List<android.location.Address>> use = list -> {
            if (list == null || list.isEmpty()) return;
            String a = shortAddress(list.get(0));
            if (a == null || a.isEmpty()) return;
            p(c).edit().putString("address", a).putFloat("addrLat", (float) lat).putFloat("addrLon", (float) lon).apply();
            AppLog.add("widget", "car is at " + a);
            CarWidget.updateAll(c);
        };
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            g.getFromLocation(lat, lon, 1, new android.location.Geocoder.GeocodeListener() {
                @Override
                public void onGeocode(java.util.List<android.location.Address> list) {
                    use.accept(list);
                }

                @Override
                public void onError(String err) {
                    AppLog.add("widget", "address lookup failed: " + err);
                }
            });
        } else {
            new Thread(() -> {
                try {
                    @SuppressWarnings("deprecation")
                    java.util.List<android.location.Address> l = g.getFromLocation(lat, lon, 1);
                    use.accept(l);
                } catch (Exception ex) {
                    AppLog.add("widget", "address lookup failed: " + ex.getMessage());
                }
            }).start();
        }
    }

    /**
     * If the car didn't send its position just now, use this phone's: DashPad only reaches the
     * car within Bluetooth range (about 9 m), so it's the same street. Android only gives the
     * phone's location in the background with "Allow all the time"; otherwise this works while
     * DashPad or a shortcut is on screen.
     */
    static void phoneLocationIfNeeded(Context ctx) {
        Context c = ctx.getApplicationContext();
        if (System.currentTimeMillis() - p(c).getLong("locAt", 0) < 60_000) return; // car just sent one
        if (c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                != android.content.pm.PackageManager.PERMISSION_GRANTED
                && c.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            AppLog.add("widget", "no car position and no location permission");
            return;
        }
        android.location.LocationManager lm = c.getSystemService(android.location.LocationManager.class);
        if (lm == null) return;
        android.location.Location best = null;
        for (String prov : new String[] {android.location.LocationManager.FUSED_PROVIDER,
                android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER}) {
            try {
                android.location.Location l = lm.getLastKnownLocation(prov);
                if (l != null && System.currentTimeMillis() - l.getTime() < 2 * 60_000
                        && (best == null || l.getAccuracy() < best.getAccuracy())) best = l;
            } catch (Exception ignored) {
            }
        }
        if (best != null) {
            usePhoneLocation(c, best);
            return;
        }
        try {
            String prov = lm.isProviderEnabled(android.location.LocationManager.FUSED_PROVIDER)
                    ? android.location.LocationManager.FUSED_PROVIDER : android.location.LocationManager.NETWORK_PROVIDER;
            lm.getCurrentLocation(prov, null, c.getMainExecutor(), l -> {
                if (l != null) usePhoneLocation(c, l);
                else AppLog.add("widget", "phone location unavailable (DashPad not on screen?)");
            });
        } catch (Exception e) {
            AppLog.add("widget", "phone location failed: " + e.getMessage());
        }
    }

    private static void usePhoneLocation(Context c, android.location.Location l) {
        if (l.hasAccuracy() && l.getAccuracy() > 150) return; // too rough to name a street
        AppLog.add("widget", "using the phone's position (car didn't send one), ±" + Math.round(l.getAccuracy()) + " m");
        p(c).edit().putFloat("lat", (float) l.getLatitude()).putFloat("lon", (float) l.getLongitude())
                .putLong("locAt", System.currentTimeMillis()).apply();
        geocode(c, l.getLatitude(), l.getLongitude());
    }

    /** "89 Station Road" -> "89 Station Rd"; falls back to the place name or suburb. */
    static String shortAddress(android.location.Address a) {
        String street = a.getThoroughfare();
        if (street != null && !street.isEmpty()) {
            String[][] abbr = {{"Road", "Rd"}, {"Street", "St"}, {"Avenue", "Ave"}, {"Drive", "Dr"},
                    {"Court", "Ct"}, {"Place", "Pl"}, {"Crescent", "Cres"}, {"Parade", "Pde"}, {"Highway", "Hwy"},
                    {"Lane", "Ln"}, {"Boulevard", "Blvd"}, {"Terrace", "Tce"}, {"Close", "Cl"}, {"Grove", "Gr"},
                    {"Circuit", "Cct"}, {"Square", "Sq"}, {"Esplanade", "Esp"}};
            for (String[] x : abbr) {
                if (street.endsWith(" " + x[0])) {
                    street = street.substring(0, street.length() - x[0].length()) + x[1];
                    break;
                }
            }
            String no = a.getSubThoroughfare();
            return (no != null && !no.isEmpty() ? no + " " : "") + street;
        }
        if (a.getFeatureName() != null && !a.getFeatureName().matches("[0-9 ]+")) return a.getFeatureName();
        return a.getLocality();
    }

    private static void finish(Context c, Client.Result done, boolean ok) {
        clearBusy(c);
        CarWidget.updateAll(c);
        if (done != null) done.done(ok, "updated");
    }

    /**
     * Body status only (locks, doors, trunk, frunk, port): VCSEC answers while the car sleeps and
     * this never wakes it. Used for the quick re-checks after the trunk or frunk moves.
     * Returns the reading (null if the car didn't answer) through {@code done}.
     */
    static void refreshBody(Context ctx, java.util.function.Consumer<CarState.Body> done) {
        Context c = ctx.getApplicationContext();
        Car.get(c).vehicleStatus((ok, msg, payload) -> {
            CarState.Body b = ok ? CarState.body(payload) : null;
            if (b != null) {
                SharedPreferences s = p(c);
                boolean changed = s.getInt("lock", -9) != b.lock || s.getInt("trunk", -9) != b.trunk
                        || s.getInt("frunk", -9) != b.frunk || s.getInt("chargePort", -9) != b.chargePort;
                s.edit().putInt("lock", b.lock).putInt("trunk", b.trunk).putInt("frunk", b.frunk)
                        .putInt("chargePort", b.chargePort).putBoolean("doorOpen", b.anyDoorOpen())
                        .putLong("statusAt", System.currentTimeMillis()).apply();
                if (changed) AppLog.add("widget", "status now lock=" + b.lock + " trunk=" + b.trunk
                        + " frunk=" + b.frunk + " port=" + b.chargePort);
                CarWidget.updateAll(c);
            }
            if (done != null) done.accept(b);
        });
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
                phoneLocationIfNeeded(c);
                finish(c, done, true);
                return;
            }
            if (wakeOk) {
                setBusy(c, "Reading car…");
                CarWidget.updateAll(c);
            }
            readInfo(c, car, wakeOk ? (asleep ? Car.WAKE_FIRST : Car.WAKE_IF_NEEDED) : Car.NO_WAKE, ok2 -> {
                phoneLocationIfNeeded(c);
                finish(c, done, true);
            });
        });
    }
}
