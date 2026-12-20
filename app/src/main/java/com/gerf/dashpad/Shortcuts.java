package com.gerf.dashpad;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.Icon;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/** Home screen and app-icon shortcuts that run a car action without opening the app. */
final class Shortcuts {
    static final String ACTION = "com.gerf.dashpad.RUN";
    static final String CP_TOGGLE = "charge_toggle", CP_OPEN = "charge_open", CP_CLOSE = "charge_close";
    static final String[] IDS = {CP_TOGGLE, CP_OPEN, CP_CLOSE};
    static final String[] LABELS = {"Charge port", "Open charge port", "Close charge port"};
    private static final int[] COLORS = {Ui.ACCENT, Ui.GOOD, Ui.WARN};

    private Shortcuts() {}

    /** Per-install secret so only DashPad's own shortcuts can trigger car actions. */
    static String token(Context c) {
        SharedPreferences p = c.getSharedPreferences("shortcuts", Context.MODE_PRIVATE);
        String t = p.getString("token", null);
        if (t == null) {
            byte[] b = new byte[16];
            new SecureRandom().nextBytes(b);
            StringBuilder s = new StringBuilder();
            for (byte x : b) s.append(String.format("%02x", x & 0xFF));
            t = s.toString();
            p.edit().putString("token", t).apply();
        }
        return t;
    }

    static int index(String id) {
        for (int i = 0; i < IDS.length; i++) if (IDS[i].equals(id)) return i;
        return -1;
    }

    static ShortcutInfo info(Context c, int i) {
        Intent in = new Intent(c, ShortcutActivity.class)
                .setAction(ACTION)
                .putExtra("cmd", IDS[i])
                .putExtra("token", token(c))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        return new ShortcutInfo.Builder(c, IDS[i])
                .setShortLabel(LABELS[i])
                .setLongLabel(LABELS[i])
                .setIcon(Icon.createWithAdaptiveBitmap(icon(COLORS[i], i)))
                .setIntent(in)
                .build();
    }

    /** Long-press the app icon: the three charge port actions. */
    static void publish(Context c) {
        ShortcutManager sm = c.getSystemService(ShortcutManager.class);
        if (sm == null) return;
        List<ShortcutInfo> l = new ArrayList<>();
        for (int i = 0; i < IDS.length; i++) l.add(info(c, i));
        try {
            sm.setDynamicShortcuts(l);
        } catch (Exception e) {
            AppLog.add("app", "couldn't publish app shortcuts: " + e);
        }
    }

    /** Asks the launcher to put one shortcut on the Home screen. */
    static boolean pin(Context c, int i) {
        ShortcutManager sm = c.getSystemService(ShortcutManager.class);
        if (sm == null || !sm.isRequestPinShortcutSupported()) return false;
        return sm.requestPinShortcut(info(c, i), null);
    }

    /** Adaptive icon: a charging bolt in the safe zone, with an arrow for open/close. */
    private static Bitmap icon(int color, int kind) {
        int n = 216;
        Bitmap b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Ui.BG);
        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(n * 0.035f);
        ring.setColor(color);
        c.drawCircle(n / 2f, n / 2f, n * 0.28f, ring);
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor(Ui.TEXT);
        float s = n / 108f; // draw in 108-unit adaptive-icon coordinates
        Path bolt = new Path();
        bolt.moveTo(57 * s, 36 * s);
        bolt.lineTo(44 * s, 57 * s);
        bolt.lineTo(53 * s, 57 * s);
        bolt.lineTo(50 * s, 72 * s);
        bolt.lineTo(64 * s, 50 * s);
        bolt.lineTo(55 * s, 50 * s);
        bolt.close();
        c.drawPath(bolt, fill);
        if (kind != 0) {
            Paint arrow = new Paint(Paint.ANTI_ALIAS_FLAG);
            arrow.setColor(color);
            Path a = new Path();
            float cx = 70 * s, cy = 70 * s, r = 6 * s;
            if (kind == 1) { // open: arrow out
                a.moveTo(cx - r, cy + r);
                a.lineTo(cx + r, cy - r);
                a.lineTo(cx + r, cy + r * 0.2f);
                a.moveTo(cx + r, cy - r);
                a.lineTo(cx - r * 0.2f, cy - r);
            } else { // close: arrow in
                a.moveTo(cx + r, cy - r);
                a.lineTo(cx - r, cy + r);
                a.lineTo(cx - r, cy - r * 0.2f);
                a.moveTo(cx - r, cy + r);
                a.lineTo(cx + r * 0.2f, cy + r);
            }
            arrow.setStyle(Paint.Style.STROKE);
            arrow.setStrokeWidth(3 * s);
            arrow.setStrokeCap(Paint.Cap.ROUND);
            c.drawPath(a, arrow);
        }
        return b;
    }
}
