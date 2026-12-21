package com.gerf.dashpad;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.PersistableBundle;

import com.gerf.dashpad.tesla.CarState;
import com.gerf.dashpad.tesla.Client;
import com.gerf.dashpad.tesla.Cmd;

/**
 * Background work for the widget: runs one car action (or a status read) over BLE, then
 * refreshes the widget. Widget taps use expedited jobs so they start straight away.
 */
public class WidgetJob extends JobService {
    static final String RENDER = "render", REFRESH = "refresh", POLL = "poll", LOCK = "lock", UNLOCK = "unlock",
            TRUNK_OPEN = "trunk_open", TRUNK_CLOSE = "trunk_close", FRUNK_OPEN = "frunk_open",
            PORT_OPEN = "port_open", PORT_CLOSE = "port_close", PORT_RELEASE = "port_release", SENTRY_ON = "sentry_on", SENTRY_OFF = "sentry_off",
            SENTRY_TOGGLE = "sentry_toggle", WATCH = "watch";
    private static final String[] ALL = {REFRESH, POLL, LOCK, UNLOCK, TRUNK_OPEN, TRUNK_CLOSE, FRUNK_OPEN,
            PORT_OPEN, PORT_CLOSE, SENTRY_ON, SENTRY_OFF, SENTRY_TOGGLE, PORT_RELEASE, WATCH};
    /** After the trunk or frunk moves: re-check every 5 s while either is open, for up to 2.5 min. */
    private static final long WATCH_EVERY_MS = 5_000, WATCH_FOR_MS = 150_000;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private volatile boolean stopped;
    private static final int POLL_ID = 4100, RENDER_ID = 4101, RUN_BASE = 4200;
    private static final long POLL_MS = 30 * 60_000;

    static void run(Context c, String act) {
        int idx = 0;
        for (int i = 0; i < ALL.length; i++) if (ALL[i].equals(act)) idx = i;
        PersistableBundle b = new PersistableBundle();
        b.putString("act", act);
        JobScheduler js = c.getSystemService(JobScheduler.class);
        ComponentName cn = new ComponentName(c, WidgetJob.class);
        int r;
        try {
            r = js.schedule(new JobInfo.Builder(RUN_BASE + idx, cn).setExtras(b).setExpedited(true).build());
        } catch (Exception e) {
            r = JobScheduler.RESULT_FAILURE;
        }
        if (r != JobScheduler.RESULT_SUCCESS) {
            // Out of expedited quota: run as a normal job (usually still within seconds).
            js.schedule(new JobInfo.Builder(RUN_BASE + idx, cn).setExtras(b).setOverrideDeadline(0).build());
        }
    }

    /** Redraw the widget later (clears an expired "Tap again" even if the app process has gone). */
    static void renderLater(Context c, long delayMs) {
        PersistableBundle b = new PersistableBundle();
        b.putString("act", RENDER);
        c.getSystemService(JobScheduler.class).schedule(new JobInfo.Builder(RENDER_ID,
                new ComponentName(c, WidgetJob.class)).setExtras(b).setMinimumLatency(delayMs)
                .setOverrideDeadline(delayMs + 2000).build());
    }

    /** Every 30 min: read the car's status if it's nearby (no wake, no battery unless awake). */
    static void schedulePoll(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js.getPendingJob(POLL_ID) != null) return;
        PersistableBundle b = new PersistableBundle();
        b.putString("act", POLL);
        js.schedule(new JobInfo.Builder(POLL_ID, new ComponentName(c, WidgetJob.class))
                .setExtras(b).setPeriodic(POLL_MS).build());
    }

    static void cancelPoll(Context c) {
        c.getSystemService(JobScheduler.class).cancel(POLL_ID);
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        String act = params.getExtras().getString("act", REFRESH);
        Context c = getApplicationContext();
        if (RENDER.equals(act)) {
            CarWidget.updateAll(c);
            return false;
        }
        Car car = Car.get(c);
        if (!Car.validVin(car.vin())) {
            CarStatus.setMessage(c, false, "Set VIN in app");
            CarWidget.updateAll(c);
            return false;
        }
        if (POLL.equals(act)) {
            if (car.savedAddress() == null) return false; // never found the car yet: nothing to poll
            car.noScanNextConnect(); // background check: saved address only, don't scan
            CarStatus.refresh(c, false, false, (ok, msg) -> finish(car, params));
            return true;
        }
        if (REFRESH.equals(act)) {
            CarStatus.refresh(c, true, true, (ok, msg) -> {
                if (ok) CarStatus.setMessage(c, true, "Updated");
                CarWidget.updateAll(c);
                finish(car, params);
            });
            return true;
        }
        AppLog.add("widget", "button: " + act);
        if (WATCH.equals(act)) {
            CarStatus.refreshBody(c, b -> {
                boolean open = b != null && CarState.isOpen(b.frunk);
                CarStatus.setMessage(c, b != null, b == null ? "No reply"
                        : open ? "Frunk closes by hand" : "Frunk closed ✓");
                CarWidget.updateAll(c);
                if (open) watch(c, car, params, System.currentTimeMillis());
                else finish(car, params);
            });
            return true;
        }
        boolean moves = TRUNK_OPEN.equals(act) || TRUNK_CLOSE.equals(act) || FRUNK_OPEN.equals(act);
        Car.Quiet after = (ok, msg) -> {
            CarStatus.setMessage(c, ok, ok ? done(act) : msg);
            CarWidget.updateAll(c);
            // Read back the new state (no wake). After the trunk or frunk, keep checking every 5 s
            // while it's open or moving, so the icon follows it closing (by motor or by hand).
            CarStatus.refresh(c, false, false, (ok2, m2) -> {
                if (moves) watch(c, car, params, System.currentTimeMillis());
                else finish(car, params);
            });
        };
        switch (act) {
            case LOCK:
                car.send(Client.VCSEC, Cmd.rke(Cmd.RKE_LOCK), "lock", after);
                break;
            case UNLOCK:
                car.send(Client.VCSEC, Cmd.rke(Cmd.RKE_UNLOCK), "unlock", after);
                break;
            case TRUNK_OPEN:
                car.send(Client.VCSEC, Cmd.trunkOpen(), "open trunk", after);
                break;
            case TRUNK_CLOSE:
                // Tesla's own client toggles the trunk with MOVE; it closes a powered tailgate.
                car.send(Client.VCSEC, Cmd.trunkOpen(), "close trunk (move)", after);
                break;
            case FRUNK_OPEN:
                car.send(Client.VCSEC, Cmd.frunkOpen(), "open frunk", after);
                break;
            case PORT_OPEN:
                car.chargePort(Car.CP_OPEN, null, after);
                break;
            case PORT_CLOSE:
                car.chargePort(Car.CP_CLOSE, null, after);
                break;
            case PORT_RELEASE:
                // Charge port "open" with a cable in unlatches the cable.
                car.chargePort(Car.CP_OPEN, null, after);
                break;
            case SENTRY_TOGGLE:
                toggleSentry(c, car, params);
                break;
            case SENTRY_ON:
                car.send(Client.INFOTAINMENT, Cmd.sentry(true), "sentry on", after);
                break;
            case SENTRY_OFF:
                car.send(Client.INFOTAINMENT, Cmd.sentry(false), "sentry off", after);
                break;
            default:
                return false;
        }
        return true;
    }

    /**
     * Sentry needs the screen awake anyway, so read its real state first (waking if needed),
     * flip it, then read it back. If the car won't report it, flip what DashPad last sent.
     */
    private void toggleSentry(Context c, Car car, JobParameters params) {
        CarStatus.readInfo(c, car, Car.WAKE_IF_NEEDED, got -> {
            android.content.SharedPreferences s = CarStatus.p(c);
            boolean fresh = System.currentTimeMillis() - s.getLong("sentryAt", 0) < 60_000;
            int cur = fresh ? s.getInt("sentry", -1) : s.getInt("sentryLastSent", 0);
            boolean on = cur != 1;
            AppLog.add("widget", "sentry is " + (fresh ? (cur == 1 ? "on" : "off") : "unknown (last sent "
                    + cur + ")") + ", turning it " + (on ? "on" : "off"));
            CarStatus.setBusy(c, on ? "Sentry on…" : "Sentry off…");
            CarWidget.updateAll(c);
            car.send(Client.INFOTAINMENT, Cmd.sentry(on), on ? "sentry on" : "sentry off", (Car.Quiet) (ok, msg) -> {
                if (ok) {
                    s.edit().putInt("sentryLastSent", on ? 1 : 0).putInt("sentry", on ? 1 : 0)
                            .putLong("sentryAt", System.currentTimeMillis()).apply();
                }
                CarStatus.setMessage(c, ok, ok ? (on ? "Sentry on ✓" : "Sentry off ✓") : msg);
                CarWidget.updateAll(c);
                // Give the car a moment to switch, then read everything back.
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() ->
                        CarStatus.refresh(c, false, false, (ok2, m2) -> finish(car, params)), 2000);
            });
        });
    }

    private void watch(Context c, Car car, JobParameters params, long since) {
        handler.postDelayed(() -> {
            if (stopped) return;
            CarStatus.refreshBody(c, b -> {
                if (stopped) return;
                boolean busy = b != null && (moving(b.trunk) || moving(b.frunk));
                boolean timeUp = System.currentTimeMillis() - since > WATCH_FOR_MS;
                if (busy && !timeUp) watch(c, car, params, since);
                else {
                    if (b != null) AppLog.add("widget", busy ? "stopped re-checking (still open)"
                            : "trunk and frunk closed");
                    finish(car, params);
                }
            });
        }, WATCH_EVERY_MS);
    }

    private static boolean moving(int closure) {
        return CarState.isOpen(closure) || closure == Cmd.CLOSURE_CLOSING;
    }

    /** Let go of the car's BLE link unless the app is on screen using it. */
    private void finish(Car car, JobParameters params) {
        car.releaseIfUnused();
        jobFinished(params, false);
    }

    private static String done(String act) {
        switch (act) {
            case LOCK: return "Locked ✓";
            case UNLOCK: return "Unlocked ✓";
            case TRUNK_OPEN: return "Trunk open ✓";
            case TRUNK_CLOSE: return "Trunk closed ✓";
            case FRUNK_OPEN: return "Frunk open ✓";
            case PORT_OPEN: return "Port open ✓";
            case PORT_CLOSE: return "Port closed ✓";
            case PORT_RELEASE: return "Cable released ✓";
            case SENTRY_ON: return "Sentry on ✓";
            case SENTRY_OFF: return "Sentry off ✓";
            default: return "Done ✓";
        }
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        stopped = true;
        handler.removeCallbacksAndMessages(null);
        return false;
    }
}
