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
    static final int WHITE = 0xFFFFFFFF, GREY = 0xFF8A8D93, FAINT = 0xFF4A4D53;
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
                start(c, WidgetJob.REFRESH, "Checking the car…");
                break;
            case A_LOCK:
                if (CarStatus.locked(c)) confirmThen(c, WidgetJob.UNLOCK, "Unlocking…");
                else start(c, WidgetJob.LOCK, "Locking…");
                break;
            case A_TRUNK:
                if (CarStatus.open(c, "trunk")) start(c, WidgetJob.TRUNK_CLOSE, "Closing the trunk…");
                else confirmThen(c, WidgetJob.TRUNK_OPEN, "Opening the trunk…");
                break;
            case A_FRUNK:
                confirmThen(c, WidgetJob.FRUNK_OPEN, "Opening the frunk…");
                break;
            case A_PORT:
                if (CarStatus.open(c, "chargePort")) start(c, WidgetJob.PORT_CLOSE, "Closing the charge port…");
                else start(c, WidgetJob.PORT_OPEN, "Opening the charge port…");
                break;
            case A_SENTRY:
                if (CarStatus.p(c).getInt("sentry", -1) == 1) start(c, WidgetJob.SENTRY_OFF, "Turning Sentry off…");
                else start(c, WidgetJob.SENTRY_ON, "Turning Sentry on…");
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

        // headline: battery, then lock + time
        int bat = s.getInt("battery", -1);
        if (bat >= 0) {
            int km = s.getInt("rangeKm", -1);
            boolean oldBat = now - s.getLong("batteryAt", 0) > 30 * 60_000;
            String t = bat + "%" + (km >= 0 ? "  " + km + " km" : "");
            if (s.getBoolean("charging", false) && !oldBat) t += " · charging";
            v.setTextViewText(R.id.w_battery, t);
            v.setTextColor(R.id.w_battery, bat <= 20 ? Ui.BAD : WHITE);
        } else {
            v.setTextViewText(R.id.w_battery, "DashPad");
            v.setTextColor(R.id.w_battery, WHITE);
        }
        if (!has) {
            v.setTextViewText(R.id.w_lock, "Tap ↻ near the car");
        } else {
            String line = (locked ? "Locked" : "Unlocked") + " · " + time(s.getLong("statusAt", 0));
            if (bat >= 0 && now - s.getLong("batteryAt", 0) > 30 * 60_000)
                line += " · battery " + ago(s.getLong("batteryAt", 0));
            v.setTextViewText(R.id.w_lock, line);
        }

        // message line: work in progress, last result, tap-again hint, or an open door
        String confirm = now < s.getLong("confirmUntil", 0) ? s.getString("confirm", "") : "";
        String busy = CarStatus.busy(c);
        String msg = s.getString("msg", null);
        long msgAt = s.getLong("msgAt", 0);
        if (!confirm.isEmpty()) {
            message(v, "Tap again to " + verb(confirm), Ui.ACCENT);
        } else if (busy != null) {
            message(v, busy, Ui.ACCENT);
        } else if (msg != null && now - msgAt < 10 * 60_000) {
            message(v, msg, s.getBoolean("msgOk", true) ? Ui.GOOD : Ui.BAD);
        } else if (has && s.getBoolean("doorOpen", false)) {
            message(v, "A door is open", Ui.WARN);
        } else {
            v.setViewVisibility(R.id.w_msg, View.GONE);
        }

        // icons: white = on / open / locked, grey = off / closed, faint = not known yet
        int sentry = s.getInt("sentry", -1);
        icon(v, R.id.i_port, has ? CarState.isOpen(s.getInt("chargePort", 0)) : null, false,
                "Charge port " + (CarState.isOpen(s.getInt("chargePort", 0)) ? "open" : "closed"));
        icon(v, R.id.i_sentry, sentry < 0 ? null : sentry == 1, false, "Sentry Mode " + (sentry == 1 ? "on" : "off"));
        v.setImageViewResource(R.id.i_lock, has && !locked ? R.drawable.ic_w_unlock : R.drawable.ic_w_lock);
        icon(v, R.id.i_lock, has ? locked : null, WidgetJob.UNLOCK.equals(confirm), locked ? "Locked" : "Unlocked");
        icon(v, R.id.i_frunk, has ? CarState.isOpen(s.getInt("frunk", 0)) : null, WidgetJob.FRUNK_OPEN.equals(confirm),
                "Frunk " + (CarState.isOpen(s.getInt("frunk", 0)) ? "open" : "closed"));
        icon(v, R.id.i_trunk, has ? CarState.isOpen(s.getInt("trunk", 0)) : null, WidgetJob.TRUNK_OPEN.equals(confirm),
                "Trunk " + (CarState.isOpen(s.getInt("trunk", 0)) ? "open" : "closed"));

        v.setOnClickPendingIntent(R.id.w_refresh, tap(c, A_REFRESH, 1));
        v.setOnClickPendingIntent(R.id.i_lock, tap(c, A_LOCK, 2));
        v.setOnClickPendingIntent(R.id.i_trunk, tap(c, A_TRUNK, 3));
        v.setOnClickPendingIntent(R.id.i_frunk, tap(c, A_FRUNK, 4));
        v.setOnClickPendingIntent(R.id.i_port, tap(c, A_PORT, 5));
        v.setOnClickPendingIntent(R.id.i_sentry, tap(c, A_SENTRY, 7));
        Intent open = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        v.setOnClickPendingIntent(R.id.w_head, PendingIntent.getActivity(c, 6, open, PendingIntent.FLAG_IMMUTABLE));
        return v;
    }

    private static void message(RemoteViews v, String text, int color) {
        v.setTextViewText(R.id.w_msg, text);
        v.setTextColor(R.id.w_msg, color);
        v.setViewVisibility(R.id.w_msg, View.VISIBLE);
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
