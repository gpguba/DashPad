package com.gerf.dashpad;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.SparseArray;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/** On-screen game controller: two sticks, D-pad, ABXY, shoulders, triggers, Select/Home/Start. */
@SuppressLint("ViewConstructor")
final class GamepadView extends View {
    private static final int STICK_L = 100, STICK_R = 101, DPAD = 102;

    private final HidPad hid;
    private final float d;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);

    private static final class Btn {
        final int bit;
        final String name;
        final RectF r = new RectF();
        final boolean round;

        Btn(int bit, String name, boolean round) {
            this.bit = bit;
            this.name = name;
            this.round = round;
        }
    }

    private final Btn[] btns = {
            new Btn(Hid.BTN_A, "A", true), new Btn(Hid.BTN_B, "B", true), new Btn(Hid.BTN_X, "X", true),
            new Btn(Hid.BTN_Y, "Y", true), new Btn(Hid.BTN_L1, "L1", false), new Btn(Hid.BTN_L2, "L2", false),
            new Btn(Hid.BTN_R1, "R1", false), new Btn(Hid.BTN_R2, "R2", false),
            new Btn(Hid.BTN_SELECT, "Select", false), new Btn(Hid.BTN_HOME, "Home", false),
            new Btn(Hid.BTN_START, "Start", false), new Btn(Hid.BTN_L3, "L3", false), new Btn(Hid.BTN_R3, "R3", false)};

    private float lcx, lcy, rcx, rcy, sr, dcx, dcy, dr;
    private float lx, ly, rx, ry; // -1..1
    private int hat = 8;
    private int buttons;
    private final SparseArray<Object> owner = new SparseArray<>(); // pointer id -> Btn or stick/dpad id
    private byte[] lastReport;

    GamepadView(Context c, HidPad hid) {
        super(c);
        this.hid = hid;
        d = c.getResources().getDisplayMetrics().density;
        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(Ui.TEXT);
        text.setFakeBoldText(true);
        setHapticFeedbackEnabled(true);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        float m = Math.min(w, h);
        sr = m * 0.17f;
        lcx = w * 0.2f;
        lcy = h * 0.5f;
        dr = m * 0.13f;
        dcx = w * 0.38f;
        dcy = h * 0.8f;
        rcx = w * 0.62f;
        rcy = h * 0.8f;
        float br = m * 0.075f, ax = w * 0.82f, ay = h * 0.5f, off = br * 1.6f;
        place(btns[0], ax, ay + off, br); // A south
        place(btns[1], ax + off, ay, br); // B east
        place(btns[2], ax - off, ay, br); // X west
        place(btns[3], ax, ay - off, br); // Y north
        float sh = h * 0.13f, top = h * 0.03f;
        btns[5].r.set(w * 0.03f, top, w * 0.18f, top + sh); // L2
        btns[4].r.set(w * 0.20f, top, w * 0.35f, top + sh); // L1
        btns[6].r.set(w * 0.65f, top, w * 0.80f, top + sh); // R1
        btns[7].r.set(w * 0.82f, top, w * 0.97f, top + sh); // R2
        float sy = h * 0.27f, sw = w * 0.09f, shh = h * 0.08f;
        btns[8].r.set(w * 0.355f - sw / 2, sy, w * 0.355f + sw / 2, sy + shh);
        btns[9].r.set(w * 0.5f - sw / 2, sy, w * 0.5f + sw / 2, sy + shh);
        btns[10].r.set(w * 0.645f - sw / 2, sy, w * 0.645f + sw / 2, sy + shh);
        btns[11].r.set(lcx - sw / 2, lcy + sr + 6 * d, lcx + sw / 2, lcy + sr + 6 * d + shh); // L3
        btns[12].r.set(rcx + sr * 0.8f, rcy - shh / 2, rcx + sr * 0.8f + sw, rcy + shh / 2); // R3
        text.setTextSize(Math.max(11 * d, m * 0.04f));
    }

    private static void place(Btn b, float cx, float cy, float r) {
        b.r.set(cx - r, cy - r, cx + r, cy + r);
    }

    @Override
    protected void onDraw(Canvas c) {
        fill.setColor(Ui.CARD);
        c.drawRoundRect(0, 0, getWidth(), getHeight(), 18 * d, 18 * d, fill);
        // sticks
        drawStick(c, lcx, lcy, sr, lx, ly);
        drawStick(c, rcx, rcy, sr * 0.75f, rx, ry);
        // dpad
        String[] arrows = {"▲", "▶", "▼", "◀"};
        for (int i = 0; i < 4; i++) {
            double ang = Math.toRadians(-90 + i * 90);
            float cx = dcx + (float) Math.cos(ang) * dr * 0.62f, cy = dcy + (float) Math.sin(ang) * dr * 0.62f;
            boolean on = hat != 8 && (hat == i * 2 || hat == (i * 2 + 1) % 8 || hat == (i * 2 + 7) % 8);
            fill.setColor(on ? Ui.ACCENT : Ui.CARD2);
            c.drawCircle(cx, cy, dr * 0.36f, fill);
            c.drawText(arrows[i], cx, cy + text.getTextSize() * 0.35f, text);
        }
        for (Btn b : btns) {
            boolean on = (buttons & (1 << b.bit)) != 0;
            fill.setColor(on ? Ui.ACCENT : Ui.CARD2);
            if (b.round) c.drawOval(b.r, fill);
            else c.drawRoundRect(b.r, 10 * d, 10 * d, fill);
            c.drawText(b.name, b.r.centerX(), b.r.centerY() + text.getTextSize() * 0.35f, text);
        }
        if (!hid.connected()) {
            Paint p = new Paint(text);
            p.setColor(Ui.DIM);
            p.setFakeBoldText(false);
            c.drawText("Not connected to the car yet", getWidth() / 2f, getHeight() * 0.62f, p);
        }
    }

    private void drawStick(Canvas c, float cx, float cy, float r, float x, float y) {
        fill.setColor(Ui.CARD2);
        c.drawCircle(cx, cy, r, fill);
        fill.setColor(Ui.ACCENT_BG);
        c.drawCircle(cx + x * r * 0.6f, cy + y * r * 0.6f, r * 0.42f, fill);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int act = e.getActionMasked();
        int idx = e.getActionIndex();
        switch (act) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                getParent().requestDisallowInterceptTouchEvent(true);
                float x = e.getX(idx), y = e.getY(idx);
                Object o = hit(x, y);
                if (o != null) {
                    owner.put(e.getPointerId(idx), o);
                    if (o instanceof Btn) {
                        buttons |= 1 << ((Btn) o).bit;
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    } else {
                        drag((Integer) o, x, y);
                    }
                }
                break;
            }
            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < e.getPointerCount(); i++) {
                    Object o = owner.get(e.getPointerId(i));
                    if (o instanceof Integer) drag((Integer) o, e.getX(i), e.getY(i));
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (act == MotionEvent.ACTION_CANCEL) {
                    owner.clear();
                    buttons = 0;
                    lx = ly = rx = ry = 0;
                    hat = 8;
                } else {
                    int id = e.getPointerId(idx);
                    Object o = owner.get(id);
                    owner.remove(id);
                    if (o instanceof Btn) buttons &= ~(1 << ((Btn) o).bit);
                    else if (o instanceof Integer) release((Integer) o);
                }
                break;
            }
            default:
                break;
        }
        report();
        invalidate();
        return true;
    }

    private Object hit(float x, float y) {
        for (Btn b : btns) {
            RectF r = new RectF(b.r);
            r.inset(-6 * d, -6 * d);
            if (r.contains(x, y)) return b;
        }
        if (Math.hypot(x - lcx, y - lcy) < sr * 1.3f) return STICK_L;
        if (Math.hypot(x - rcx, y - rcy) < sr * 1.0f) return STICK_R;
        if (Math.hypot(x - dcx, y - dcy) < dr * 1.2f) return DPAD;
        return null;
    }

    private void drag(int which, float x, float y) {
        if (which == DPAD) {
            float dx = x - dcx, dy = y - dcy;
            if (Math.hypot(dx, dy) < dr * 0.2f) {
                hat = 8;
                return;
            }
            double ang = Math.toDegrees(Math.atan2(dx, -dy)); // 0 = up, clockwise
            if (ang < 0) ang += 360;
            hat = (int) Math.round(ang / 45.0) % 8;
            return;
        }
        float cx = which == STICK_L ? lcx : rcx, cy = which == STICK_L ? lcy : rcy;
        float r = which == STICK_L ? sr : sr * 0.75f;
        float nx = (x - cx) / r, ny = (y - cy) / r;
        float len = (float) Math.hypot(nx, ny);
        if (len > 1) {
            nx /= len;
            ny /= len;
        }
        if (which == STICK_L) {
            lx = nx;
            ly = ny;
        } else {
            rx = nx;
            ry = ny;
        }
    }

    private void release(int which) {
        if (which == DPAD) hat = 8;
        else if (which == STICK_L) lx = ly = 0;
        else rx = ry = 0;
    }

    private static int axis(float v) {
        return Math.round(Ui.clamp((v + 1) / 2f, 0, 1) * 255);
    }

    private void report() {
        int lt = (buttons & (1 << Hid.BTN_L2)) != 0 ? 255 : 0;
        int rt = (buttons & (1 << Hid.BTN_R2)) != 0 ? 255 : 0;
        byte[] r = Hid.gamepad(buttons, hat, axis(lx), axis(ly), axis(rx), axis(ry), lt, rt);
        if (lastReport != null && java.util.Arrays.equals(r, lastReport)) return;
        lastReport = r;
        hid.send(Hid.ID_GAMEPAD, r);
    }
}
