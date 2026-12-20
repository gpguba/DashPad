package com.gerf.dashpad;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateUtils;
import android.view.View;
import android.widget.RemoteViews;

import com.gerf.dashpad.tesla.CarState;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Home screen widget: lock, battery, trunk, frunk and charge port status, with buttons. Taps
 * go to {@link WidgetJob}, which talks to the car over BLE in the background. Unlock, open
 * trunk and open frunk need a second tap within 4 seconds.
 */
public class CarWidget extends AppWidgetProvider {
    static final String A_REFRESH = "com.gerf.dashpad.W_REFRESH", A_LOCK = "com.gerf.dashpad.W_LOCK",
            A_TRUNK = "com.gerf.dashpad.W_TRUNK", A_FRUNK = "com.gerf.dashpad.W_FRUNK",
            A_PORT = "com.gerf.dashpad.W_PORT", A_SENTRY = "com.gerf.dashpad.W_SENTRY";
    static final int WHITE = 0xFFFFFFFF, GREY = 0xFF8A8D93, FAINT = 0xFF4A4D53, RED = 0xFFE82127;
    private static final long CONFIRM_MS = 4000;
    private static final Handler main = new Handler(Looper.getMainLooper());

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        for (int id : ids) m.updateAppWidget(id, views(c));
        WidgetJob.schedulePoll(c);
    }

    @Override
    public void onEnabled(Context c) {
        WidgetJob.schedulePoll(c);
    }

    @Override
    public void onDisabled(Context c) {
        WidgetJob.cancelPoll(c);
    }

    @Override
    public void onReceive(Context c, Intent in) {
        super.onReceive(c, in);
        String a = in.getAction();
        if (a == null) return;
        switch (a) {
            case A_REFRESH:
                start(c, WidgetJob.REFRESH, "Checking…");
                break;
            case A_LOCK:
                if (CarStatus.locked(c)) confirmThen(c, WidgetJob.UNLOCK, "Unlocking…");
                else start(c, WidgetJob.LOCK, "Locking…");
                break;
            case A_TRUNK:
                if (CarStatus.open(c, "trunk")) start(c, WidgetJob.TRUNK_CLOSE, "Closing trunk…");
                else confirmThen(c, WidgetJob.TRUNK_OPEN, "Opening trunk…");
                break;
            case A_FRUNK:
                confirmThen(c, WidgetJob.FRUNK_OPEN, "Opening frunk…");
                break;
            case A_PORT:
                if (CarStatus.open(c, "chargePort")) start(c, WidgetJob.PORT_CLOSE, "Closing port…");
                else start(c, WidgetJob.PORT_OPEN, "Opening port…");
                break;
            case A_SENTRY:
                start(c, WidgetJob.SENTRY_TOGGLE, "Sentry…");
                break;
            default:
                break;
        }
    }

    /** First tap arms the button ("Tap again"), a second tap within 4 s runs it. */
    private static void confirmThen(Context c, String job, String busy) {
        SharedPreferences s = CarStatus.p(c);
        long now = System.currentTimeMillis();
        if (job.equals(s.getString("confirm", "")) && now < s.getLong("confirmUntil", 0)) {
            s.edit().remove("confirm").apply();
            start(c, job, busy);
            return;
        }
        s.edit().putString("confirm", job).putLong("confirmUntil", now + CONFIRM_MS).apply();
        updateAll(c);
        main.postDelayed(() -> updateAll(c), CONFIRM_MS + 100);
        WidgetJob.renderLater(c, CONFIRM_MS + 300);
    }

    private static void start(Context c, String job, String busy) {
        CarStatus.p(c).edit().remove("confirm").apply();
        CarStatus.setBusy(c, busy);
        updateAll(c);
        WidgetJob.run(c, job);
    }

    static boolean hasWidgets(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        return m != null && m.getAppWidgetIds(new ComponentName(c, CarWidget.class)).length > 0;
    }

    static void updateAll(Context ctx) {
        Context c = ctx.getApplicationContext();
        main.post(() -> {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            if (m == null) return;
            int[] ids = m.getAppWidgetIds(new ComponentName(c, CarWidget.class));
            if (ids.length == 0) return;
            RemoteViews v = views(c);
            for (int id : ids) m.updateAppWidget(id, v);
        });
    }

    private static PendingIntent tap(Context c, String action, int code) {
        Intent i = new Intent(c, CarWidget.class).setAction(action);
        return PendingIntent.getBroadcast(c, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static RemoteViews views(Context c) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.car_widget);
        SharedPreferences s = CarStatus.p(c);
        long now = System.currentTimeMillis();
        boolean has = s.getLong("statusAt", 0) > 0;
        int lock = s.getInt("lock", -1);
        boolean locked = lock == CarState.LOCKED || lock == CarState.INTERNAL_LOCKED;

        // left block: battery %, then one short line (range + time, or what's happening)
        int bat = s.getInt("battery", -1);
        boolean oldBat = now - s.getLong("batteryAt", 0) > 30 * 60_000;
        v.setTextViewText(R.id.w_battery, bat >= 0 ? bat + "%" : "--%");
        v.setTextColor(R.id.w_battery, bat < 0 ? GREY : bat <= 20 ? Ui.BAD
                : s.getBoolean("charging", false) && !oldBat ? Ui.GOOD : WHITE);

        String confirm = now < s.getLong("confirmUntil", 0) ? s.getString("confirm", "") : "";
        String busy = CarStatus.busy(c);
        String msg = s.getString("msg", null);
        long msgAt = s.getLong("msgAt", 0);
        int km = s.getInt("rangeKm", -1);
        if (!confirm.isEmpty()) {
            line(v, "Tap again", Ui.ACCENT);
        } else if (busy != null) {
            line(v, busy, Ui.ACCENT);
        } else if (msg != null && now - msgAt < 2 * 60_000) {
            boolean ok = s.getBoolean("msgOk", true);
            line(v, ok ? msg : shortError(msg), ok ? Ui.GOOD : Ui.BAD);
        } else if (has && s.getBoolean("doorOpen", false)) {
            line(v, "Door open", Ui.WARN);
        } else if (!has) {
            line(v, "Tap to update", GREY);
        } else {
            line(v, (km >= 0 ? km + " km · " : "") + time(s.getLong("statusAt", 0)), GREY);
        }

        // icons: white = on / open / locked, grey = off / closed, faint = not known yet
        int sentry = s.getInt("sentry", -1);
        icon(v, R.id.i_port, has ? CarState.isOpen(s.getInt("chargePort", 0)) : null, false,
                "Charge port " + (CarState.isOpen(s.getInt("chargePort", 0)) ? "open" : "closed"));
        icon(v, R.id.i_sentry, sentry < 0 ? null : sentry == 1, false, "Sentry Mode " + (sentry == 1 ? "on" : "off"));
        if (sentry == 1) v.setInt(R.id.i_sentry, "setColorFilter", RED); // Sentry on: red, like the car
        v.setImageViewResource(R.id.i_lock, has && !locked ? R.drawable.ic_w_unlock : R.drawable.ic_w_lock);
        // Lock: white when UNLOCKED (needs attention), grey when locked.
        icon(v, R.id.i_lock, has ? !locked : null, WidgetJob.UNLOCK.equals(confirm), locked ? "Locked" : "Unlocked");
        icon(v, R.id.i_frunk, has ? CarState.isOpen(s.getInt("frunk", 0)) : null, WidgetJob.FRUNK_OPEN.equals(confirm),
                "Frunk " + (CarState.isOpen(s.getInt("frunk", 0)) ? "open" : "closed"));
        icon(v, R.id.i_trunk, has ? CarState.isOpen(s.getInt("trunk", 0)) : null, WidgetJob.TRUNK_OPEN.equals(confirm),
                "Trunk " + (CarState.isOpen(s.getInt("trunk", 0)) ? "open" : "closed"));

        v.setOnClickPendingIntent(R.id.w_head, tap(c, A_REFRESH, 1));
        v.setOnClickPendingIntent(R.id.i_lock, tap(c, A_LOCK, 2));
        v.setOnClickPendingIntent(R.id.i_trunk, tap(c, A_TRUNK, 3));
        v.setOnClickPendingIntent(R.id.i_frunk, tap(c, A_FRUNK, 4));
        v.setOnClickPendingIntent(R.id.i_port, tap(c, A_PORT, 5));
        v.setOnClickPendingIntent(R.id.i_sentry, tap(c, A_SENTRY, 7));
        return v;
    }

    private static void line(RemoteViews v, String text, int color) {
        v.setTextViewText(R.id.w_lock, text);
        v.setTextColor(R.id.w_lock, color);
    }

    /** Errors trimmed to fit the widget's one short line (the Log tab has the full text). */
    private static String shortError(String m) {
        if (m == null) return "Failed";
        String l = m.toLowerCase(Locale.US);
        if (l.contains("not found") || l.contains("not in range") || l.contains("disconnected")
                || l.contains("dropped")) return "Out of range";
        if (l.contains("bluetooth is off")) return "Bluetooth off";
        if (l.contains("no reply")) return "No reply";
        if (l.contains("vin")) return "Set VIN in app";
        if (l.contains("allow nearby")) return "Open DashPad";
        if (m.startsWith("Car said no: ")) return m.substring(13);
        if (m.startsWith("Car refused: ")) return m.substring(13);
        return m;
    }

    /** on: true = white, false = grey, null = not known yet (faint). armed: waiting for a second tap. */
    private static void icon(RemoteViews v, int id, Boolean on, boolean armed, String desc) {
        int color = armed ? WHITE : on == null ? FAINT : on ? WHITE : GREY;
        v.setInt(id, "setColorFilter", color);
        v.setInt(id, "setBackgroundResource", armed ? R.drawable.widget_icon_armed : R.drawable.widget_icon_idle);
        v.setContentDescription(id, desc);
    }

    private static String verb(String job) {
        switch (job) {
            case WidgetJob.UNLOCK: return "unlock";
            case WidgetJob.TRUNK_OPEN: return "open the trunk";
            case WidgetJob.FRUNK_OPEN: return "open the frunk";
            default: return "confirm";
        }
    }

    private static String time(long t) {
        if (System.currentTimeMillis() - t < DateUtils.DAY_IN_MILLIS)
            return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(t));
        return new SimpleDateFormat("d MMM", Locale.getDefault()).format(new Date(t));
    }

    private static String ago(long t) {
        return DateUtils.getRelativeTimeSpanString(t, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
                DateUtils.FORMAT_ABBREV_RELATIVE).toString();
    }
}
