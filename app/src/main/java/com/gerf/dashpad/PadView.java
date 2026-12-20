package com.gerf.dashpad;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * The touch surface. Touchpad mode sends relative mouse moves; Tablet maps the pad onto the
 * car's screen as an absolute pointer; Touch screen mode sends touches at that position.
 */
@SuppressLint("ViewConstructor")
final class PadView extends View {
    private static final long TAP_MS = 220, DOUBLE_TAP_MS = 280, LONG_MS = 450;
    private static final float CAR_ASPECT = 1920f / 1200f; // Model 3 / Y centre screen

    private final HidPad hid;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG),
            label = new Paint(Paint.ANTI_ALIAS_FLAG), dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF(), area = new RectF();
    private final float density, slop;
    private int mode = Hid.MODE_TOUCHPAD;
    float speed = 1.0f;
    boolean naturalScroll = true;

    // gesture state
    private int buttons; // bit0 left, bit1 right
    private boolean hold; // Hold button latched
    private boolean longHeld, dragFromDoubleTap, moved, twoFinger, twoMoved;
    private long downAt, lastTapUp, lastMoveAt;
    private float downX, downY, lastX, lastY, lastTapX, lastTapY, twoLastX, twoLastY;
    private float accX, accY, scrollAccY, scrollAccX;
    private int absX, absY;
    private final float[] fx = new float[2], fy = new float[2];
    private int fingers;

    private final Runnable longPress = () -> {
        if (!moved && !twoFinger && fingers == 1 && mode != Hid.MODE_TOUCHSCREEN) {
            longHeld = true;
            buttons |= 1;
            sendPointer(0, 0);
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            invalidate();
        }
    };

    PadView(Context c, HidPad hid) {
        super(c);
        this.hid = hid;
        density = c.getResources().getDisplayMetrics().density;
        slop = 8 * density;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(1.5f * density);
        label.setTextAlign(Paint.Align.CENTER);
        label.setTextSize(14 * density);
        label.setColor(Ui.DIM);
        setHapticFeedbackEnabled(true);
    }

    void setMode(int m) {
        mode = m;
        releaseAll();
        invalidate();
    }

    void setHold(boolean on) {
        hold = on;
        if (on) buttons |= 1;
        else if (!longHeld && !dragFromDoubleTap) buttons &= ~1;
        sendPointer(0, 0);
        invalidate();
    }

    boolean hold() {
        return hold;
    }

    /** Click button 1 (left) or 2 (right) where the pointer is. */
    void click(int button) {
        int bit = button == 2 ? 2 : 1;
        buttons |= bit;
        sendPointer(0, 0);
        buttons &= ~bit;
        if (hold) buttons |= 1;
        sendPointer(0, 0);
    }

    private void releaseAll() {
        removeCallbacks(longPress);
        boolean had = buttons != 0;
        buttons = 0;
        hold = longHeld = dragFromDoubleTap = false;
        if (had) sendPointer(0, 0);
        if (mode == Hid.MODE_TOUCHSCREEN) hid.send(Hid.ID_TOUCH, Hid.touch(false, absX, absY));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        float pad = 2 * density;
        area.set(pad, pad, w - pad, h - pad);
        float bw = area.width(), bh = bw / CAR_ASPECT;
        if (bh > area.height()) {
            bh = area.height();
            bw = bh * CAR_ASPECT;
        }
        box.set(area.centerX() - bw / 2, area.centerY() - bh / 2, area.centerX() + bw / 2, area.centerY() + bh / 2);
    }

    private boolean absolute() {
        return mode == Hid.MODE_TABLET || mode == Hid.MODE_TOUCHSCREEN;
    }

    @Override
    protected void onDraw(Canvas c) {
        float r = 18 * density;
        fill.setColor(Ui.CARD);
        c.drawRoundRect(area, r, r, fill);
        stroke.setColor(Ui.LINE);
        c.drawRoundRect(area, r, r, stroke);
        String hint;
        if (absolute()) {
            fill.setColor(Ui.CARD2);
            c.drawRoundRect(box, r * 0.6f, r * 0.6f, fill);
            stroke.setColor(Ui.ACCENT_BG);
            c.drawRoundRect(box, r * 0.6f, r * 0.6f, stroke);
            hint = mode == Hid.MODE_TABLET ? "This box is the car's screen · slide to point · tap to click"
                    : "This box is the car's screen · touch to touch";
            if (fingers > 0 || mode == Hid.MODE_TABLET) {
                float px = box.left + box.width() * absX / 32767f, py = box.top + box.height() * absY / 32767f;
                dot.setColor((buttons & 1) != 0 || (mode == Hid.MODE_TOUCHSCREEN && fingers > 0) ? Ui.GOOD : Ui.ACCENT);
                c.drawCircle(px, py, 6 * density, dot);
            }
        } else {
            hint = twoFinger ? "Two fingers: scroll" : "Slide to move · tap to click · hold to drag · 2 fingers scroll";
        }
        if (!hid.connected()) hint = "Not connected to the car yet";
        c.drawText(hint, area.centerX(), area.bottom - 16 * density, label);
        if ((buttons & 1) != 0) {
            dot.setColor(Ui.GOOD);
            c.drawText(hold ? "HOLD" : "DRAG", area.centerX(), area.top + 26 * density, labelBold());
        }
        dot.setColor(0x44FFFFFF);
        for (int i = 0; i < Math.min(fingers, 2); i++) c.drawCircle(fx[i], fy[i], 22 * density, dot);
    }

    private Paint labelBold() {
        Paint p = new Paint(label);
        p.setColor(Ui.GOOD);
        p.setFakeBoldText(true);
        return p;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int act = e.getActionMasked();
        fingers = e.getPointerCount();
        for (int i = 0; i < Math.min(2, fingers); i++) {
            fx[i] = e.getX(i);
            fy[i] = e.getY(i);
        }
        switch (act) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                downAt = lastMoveAt = e.getEventTime();
                downX = lastX = e.getX();
                downY = lastY = e.getY();
                moved = twoFinger = twoMoved = false;
                accX = accY = 0;
                if (absolute()) setAbs(e.getX(), e.getY());
                if (mode == Hid.MODE_TOUCHSCREEN) {
                    hid.send(Hid.ID_TOUCH, Hid.touch(true, absX, absY));
                } else {
                    if (downAt - lastTapUp < DOUBLE_TAP_MS && Math.hypot(downX - lastTapX, downY - lastTapY) < 40 * density) {
                        dragFromDoubleTap = true; // tap, then press again and slide: drag
                        buttons |= 1;
                        sendPointer(0, 0);
                    } else {
                        postDelayed(longPress, LONG_MS);
                    }
                    if (mode == Hid.MODE_TABLET) sendPointer(0, 0);
                }
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (mode != Hid.MODE_TOUCHSCREEN && e.getPointerCount() == 2) {
                    twoFinger = true;
                    removeCallbacks(longPress);
                    twoLastX = (e.getX(0) + e.getX(1)) / 2;
                    twoLastY = (e.getY(0) + e.getY(1)) / 2;
                    scrollAccX = scrollAccY = 0;
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if (twoFinger && e.getPointerCount() >= 2) {
                    float ax = (e.getX(0) + e.getX(1)) / 2, ay = (e.getY(0) + e.getY(1)) / 2;
                    scroll(ax - twoLastX, ay - twoLastY);
                    twoLastX = ax;
                    twoLastY = ay;
                } else if (!twoFinger) {
                    float x = e.getX(), y = e.getY();
                    if (!moved && Math.hypot(x - downX, y - downY) > slop) {
                        moved = true;
                        removeCallbacks(longPress);
                    }
                    if (mode == Hid.MODE_TOUCHPAD) {
                        if (moved) relative(x - lastX, y - lastY, e);
                    } else {
                        setAbs(x, y);
                        if (mode == Hid.MODE_TOUCHSCREEN) hid.send(Hid.ID_TOUCH, Hid.touch(true, absX, absY));
                        else sendPointer(0, 0);
                    }
                    lastX = x;
                    lastY = y;
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                removeCallbacks(longPress);
                long dur = e.getEventTime() - downAt;
                if (mode == Hid.MODE_TOUCHSCREEN) {
                    hid.send(Hid.ID_TOUCH, Hid.touch(false, absX, absY));
                } else if (twoFinger) {
                    if (!twoMoved && dur < 300 && act == MotionEvent.ACTION_UP) click(2);
                } else if (longHeld || dragFromDoubleTap) {
                    longHeld = dragFromDoubleTap = false;
                    if (!hold) buttons &= ~1;
                    sendPointer(0, 0);
                } else if (!moved && dur < TAP_MS && act == MotionEvent.ACTION_UP) {
                    click(1);
                    lastTapUp = e.getEventTime();
                    lastTapX = downX;
                    lastTapY = downY;
                }
                twoFinger = false;
                fingers = 0;
                break;
            }
            default:
                break;
        }
        invalidate();
        return true;
    }

    /** Phone movement -> mouse counts, with a little acceleration for long swipes. */
    private void relative(float dxPx, float dyPx, MotionEvent e) {
        float dxDp = dxPx / density, dyDp = dyPx / density;
        long dt = Math.max(4, e.getEventTime() - lastMoveAt);
        lastMoveAt = e.getEventTime();
        float v = (float) Math.hypot(dxDp, dyDp) / dt; // dp per ms
        float gain = speed * 1.6f * (1f + Math.min(2.5f, v * 1.2f));
        accX += dxDp * gain;
        accY += dyDp * gain;
        int ix = (int) accX, iy = (int) accY;
        accX -= ix;
        accY -= iy;
        while (ix != 0 || iy != 0) {
            int sx = Hid.clamp8(ix), sy = Hid.clamp8(iy);
            sendPointer(sx, sy);
            ix -= sx;
            iy -= sy;
        }
    }

    private void scroll(float dx, float dy) {
        float step = 22 * density;
        if (Math.hypot(dx, dy) > 1) twoMoved = true;
        scrollAccY += dy;
        scrollAccX += dx;
        int wy = (int) (scrollAccY / step), wx = (int) (scrollAccX / step);
        if (wy != 0 || wx != 0) {
            scrollAccY -= wy * step;
            scrollAccX -= wx * step;
            int wheel = naturalScroll ? wy : -wy, pan = naturalScroll ? -wx : wx;
            if (mode == Hid.MODE_TABLET) hid.send(Hid.ID_TABLET, Hid.tablet(buttons, absX, absY, wheel));
            else hid.send(Hid.ID_MOUSE, Hid.mouse(buttons, 0, 0, wheel, pan));
        }
    }

    private void setAbs(float x, float y) {
        absX = Math.round(Ui.clamp((x - box.left) / box.width(), 0, 1) * 32767);
        absY = Math.round(Ui.clamp((y - box.top) / box.height(), 0, 1) * 32767);
    }

    private void sendPointer(int dx, int dy) {
        if (mode == Hid.MODE_TABLET) hid.send(Hid.ID_TABLET, Hid.tablet(buttons, absX, absY, 0));
        else if (mode == Hid.MODE_TOUCHPAD) hid.send(Hid.ID_MOUSE, Hid.mouse(buttons, dx, dy, 0, 0));
    }
}
