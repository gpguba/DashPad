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
                // A frunk only closes by hand: when it's open, a tap re-checks it instead.
                if (CarStatus.open(c, "frunk")) start(c, WidgetJob.WATCH, "Checking frunk…");
                else confirmThen(c, WidgetJob.FRUNK_OPEN, "Opening frunk…");
                break;
            case A_PORT:
                // Like the Tesla app: with a cable in, the port button releases the cable.
                if (CarStatus.plugged(c)) start(c, WidgetJob.PORT_RELEASE, "Releasing cable…");
                else if (CarStatus.open(c, "chargePort")) start(c, WidgetJob.PORT_CLOSE, "Closing port…");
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

        // left side, like the Tesla app: name + time since the reading, battery + range,
        // street address, and a status line while something is happening
        v.setTextViewText(R.id.w_name, modelName(Car.get(c).vin()));
        long statusAt = s.getLong("statusAt", 0);
        if (!has) {
            v.setViewVisibility(R.id.w_ago, View.GONE);
            v.setViewVisibility(R.id.w_ago_text, View.GONE);
        } else if (now - statusAt < DateUtils.DAY_IN_MILLIS) {
            // Ticks on its own: "00:42 ago", "1:02:13 ago".
            long base = android.os.SystemClock.elapsedRealtime() - (now - statusAt);
            v.setChronometer(R.id.w_ago, base, "%s ago", true);
            v.setViewVisibility(R.id.w_ago, View.VISIBLE);
            v.setViewVisibility(R.id.w_ago_text, View.GONE);
        } else {
            v.setTextViewText(R.id.w_ago_text, time(statusAt));
            v.setViewVisibility(R.id.w_ago, View.GONE);
            v.setViewVisibility(R.id.w_ago_text, View.VISIBLE);
        }

        int bat = s.getInt("battery", -1);
        boolean charging = s.getBoolean("charging", false) && now - s.getLong("batteryAt", 0) < 30 * 60_000;
        v.setImageViewBitmap(R.id.w_batt, battery(c, bat, charging));
        v.setContentDescription(R.id.w_batt, bat >= 0 ? "Battery " + bat + "%" : "Battery unknown");
        int km = s.getInt("rangeKm", -1);
        v.setTextViewText(R.id.w_range, km >= 0 ? km + " km" : "-- km");

        String addr = s.getString("address", null);
        String where = addr != null ? addr
                : s.getLong("locAt", 0) > 0 ? String.format(Locale.US, "%.4f, %.4f", s.getFloat("lat", 0), s.getFloat("lon", 0))
                : "No location yet";
        v.setTextViewText(R.id.w_addr, !has ? "Tap to update" : where);
        v.setViewVisibility(R.id.w_addr, View.VISIBLE);

        String confirm = now < s.getLong("confirmUntil", 0) ? s.getString("confirm", "") : "";
        String busy = CarStatus.busy(c);
        String msg = s.getString("msg", null);
        long msgAt = s.getLong("msgAt", 0);
        if (!confirm.isEmpty()) {
            line(v, "Tap again", Ui.ACCENT);
        } else if (busy != null) {
            line(v, busy, Ui.ACCENT);
        } else if (msg != null && now - msgAt < 2 * 60_000) {
            boolean ok = s.getBoolean("msgOk", true);
            line(v, ok ? msg : shortError(msg), ok ? Ui.GOOD : Ui.BAD);
        } else if (has && s.getBoolean("doorOpen", false)) {
            line(v, "Door open", Ui.WARN);
        } else {
            v.setViewVisibility(R.id.w_status, View.GONE);
        }

        // icons: white = on / open / locked, grey = off / closed, faint = not known yet
        int sentry = s.getInt("sentry", -1);
        boolean plugged = CarStatus.plugged(c);
        boolean portOpen = CarState.isOpen(s.getInt("chargePort", 0));
        icon(v, R.id.i_port, has ? (portOpen || plugged) : null, false,
                plugged ? "Charge cable connected" : "Charge port " + (portOpen ? "open" : "closed"));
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
        v.setTextViewText(R.id.w_status, text);
        v.setTextColor(R.id.w_status, color);
        v.setViewVisibility(R.id.w_status, View.VISIBLE);
    }

    /** "Model 3" from the VIN's model letter (5YJ3… → Model 3). */
    static String modelName(String vin) {
        if (vin == null || vin.length() < 4) return "Tesla";
        switch (vin.charAt(3)) {
            case '3': return "Model 3";
            case 'Y': return "Model Y";
            case 'S': return "Model S";
            case 'X': return "Model X";
            case 'C': return "Cybertruck";
            default: return "Tesla";
        }
    }

    /**
     * Battery like the Tesla app (dark body, lighter fill, small nub) filled to the real level,
     * with the % inside: dark text over the fill, light text over the empty part.
     */
    static android.graphics.Bitmap battery(Context c, int pct, boolean charging) {
        float d = c.getResources().getDisplayMetrics().density;
        int w = Math.round(36 * d), h = Math.round(13 * d);
        android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas cv = new android.graphics.Canvas(b);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        float nubW = 2.2f * d, gap = 1.1f * d, r = 3f * d;
        android.graphics.RectF body = new android.graphics.RectF(0, 0, w - nubW - gap, h);
        p.setColor(0xFF3A3C40);
        cv.drawRoundRect(body, r, r, p);
        cv.drawRoundRect(new android.graphics.RectF(w - nubW, h * 0.3f, w, h * 0.7f), nubW / 2, nubW / 2, p);
        float level = pct < 0 ? 0 : Math.max(0, Math.min(100, pct)) / 100f;
        int fill = pct >= 0 && pct <= 20 ? RED : charging ? Ui.GOOD : 0xFFC9CBCE;
        float fx = body.width() * level;
        if (fx > 0) {
            cv.save();
            cv.clipRect(0, 0, fx, h);
            p.setColor(fill);
            cv.drawRoundRect(body, r, r, p);
            cv.restore();
        }
        String t = pct >= 0 ? pct + "%" : "--";
        android.graphics.Paint tp = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        tp.setTextSize(9f * d);
        tp.setFakeBoldText(true);
        tp.setTextAlign(android.graphics.Paint.Align.CENTER);
        float tx = body.centerX(), ty = body.centerY() - (tp.descent() + tp.ascent()) / 2;
        cv.save();
        cv.clipRect(0, 0, fx, h);
        tp.setColor(0xFF17181A);
        cv.drawText(t, tx, ty, tp);
        cv.restore();
        cv.save();
        cv.clipRect(fx, 0, w, h);
        tp.setColor(0xFFE6E8EB);
        cv.drawText(t, tx, ty, tp);
        cv.restore();
        return b;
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
        if (l.startsWith("car won't open the port")) return "Car must be in Park, not on";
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
