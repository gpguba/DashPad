package com.gerf.dashpad;

/**
 * HID report descriptors and report builders. Each mode is a separate descriptor because the
 * car caches the descriptor when it pairs; switching mode means re-pairing.
 */
final class Hid {
    private Hid() {}

    static final int MODE_TOUCHPAD = 0, MODE_TABLET = 1, MODE_TOUCHSCREEN = 2, MODE_GAMEPAD = 3;
    static final String[] MODE_NAMES = {"Touchpad", "Tablet", "Touch screen", "Gamepad"};
    static final String[] CHIP_NAMES = {"Touchpad", "Tablet", "Touch", "Gamepad"};
    static final String[] MODE_HELP = {
            "Mouse + keyboard. Slide to move the pointer, tap to click. Most likely to work.",
            "Absolute pointer: the pad is the car's screen. Slide to point, tap to click.",
            "Acts like a second touch screen: touching the pad touches the car's screen.",
            "Game controller for Arcade games (the car already supports Bluetooth controllers)."};

    static final int ID_MOUSE = 1, ID_KEYBOARD = 2, ID_CONSUMER = 3, ID_TABLET = 4, ID_TOUCH = 5, ID_GAMEPAD = 6;

    private static final int[] MOUSE = {
            0x05, 0x01, 0x09, 0x02, 0xA1, 0x01, 0x85, ID_MOUSE, 0x09, 0x01, 0xA1, 0x00,
            0x05, 0x09, 0x19, 0x01, 0x29, 0x03, 0x15, 0x00, 0x25, 0x01, 0x95, 0x03, 0x75, 0x01, 0x81, 0x02,
            0x95, 0x01, 0x75, 0x05, 0x81, 0x03,
            0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x15, 0x81, 0x25, 0x7F, 0x75, 0x08, 0x95, 0x02, 0x81, 0x06,
            0x09, 0x38, 0x15, 0x81, 0x25, 0x7F, 0x75, 0x08, 0x95, 0x01, 0x81, 0x06,
            0x05, 0x0C, 0x0A, 0x38, 0x02, 0x15, 0x81, 0x25, 0x7F, 0x75, 0x08, 0x95, 0x01, 0x81, 0x06,
            0xC0, 0xC0};

    private static final int[] KEYBOARD = {
            0x05, 0x01, 0x09, 0x06, 0xA1, 0x01, 0x85, ID_KEYBOARD,
            0x05, 0x07, 0x19, 0xE0, 0x29, 0xE7, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02,
            0x95, 0x01, 0x75, 0x08, 0x81, 0x01,
            0x95, 0x06, 0x75, 0x08, 0x15, 0x00, 0x25, 0x65, 0x05, 0x07, 0x19, 0x00, 0x29, 0x65, 0x81, 0x00,
            0xC0};

    private static final int[] CONSUMER = {
            0x05, 0x0C, 0x09, 0x01, 0xA1, 0x01, 0x85, ID_CONSUMER,
            0x15, 0x00, 0x26, 0xFF, 0x03, 0x19, 0x00, 0x2A, 0xFF, 0x03, 0x75, 0x10, 0x95, 0x01, 0x81, 0x00,
            0xC0};

    /** Absolute pointer, like a VM's USB tablet: X/Y 0..32767. */
    private static final int[] TABLET = {
            0x05, 0x01, 0x09, 0x02, 0xA1, 0x01, 0x85, ID_TABLET, 0x09, 0x01, 0xA1, 0x00,
            0x05, 0x09, 0x19, 0x01, 0x29, 0x03, 0x15, 0x00, 0x25, 0x01, 0x95, 0x03, 0x75, 0x01, 0x81, 0x02,
            0x95, 0x01, 0x75, 0x05, 0x81, 0x03,
            0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x15, 0x00, 0x26, 0xFF, 0x7F, 0x75, 0x10, 0x95, 0x02, 0x81, 0x02,
            0x09, 0x38, 0x15, 0x81, 0x25, 0x7F, 0x75, 0x08, 0x95, 0x01, 0x81, 0x06,
            0xC0, 0xC0};

    /** Single-touch digitizer (no contact id, so hosts treat it as a plain touch screen). */
    private static final int[] TOUCH = {
            0x05, 0x0D, 0x09, 0x04, 0xA1, 0x01, 0x85, ID_TOUCH,
            0x09, 0x22, 0xA1, 0x02,
            0x09, 0x42, 0x09, 0x32, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x02, 0x81, 0x02,
            0x95, 0x06, 0x81, 0x03,
            0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x15, 0x00, 0x26, 0xFF, 0x7F, 0x75, 0x10, 0x95, 0x02, 0x81, 0x02,
            0xC0, 0xC0};

    /** 16 buttons, hat, two sticks (X/Y, Rx/Ry) and two triggers (Z/Rz), like a PS-style pad. */
    private static final int[] GAMEPAD = {
            0x05, 0x01, 0x09, 0x05, 0xA1, 0x01, 0x85, ID_GAMEPAD,
            0x05, 0x09, 0x19, 0x01, 0x29, 0x10, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x10, 0x81, 0x02,
            0x05, 0x01, 0x09, 0x39, 0x15, 0x00, 0x25, 0x07, 0x35, 0x00, 0x46, 0x3B, 0x01, 0x65, 0x14,
            0x75, 0x04, 0x95, 0x01, 0x81, 0x42,
            0x65, 0x00, 0x45, 0x00, 0x75, 0x04, 0x95, 0x01, 0x81, 0x03,
            0x09, 0x30, 0x09, 0x31, 0x09, 0x33, 0x09, 0x34, 0x09, 0x32, 0x09, 0x35,
            0x15, 0x00, 0x26, 0xFF, 0x00, 0x75, 0x08, 0x95, 0x06, 0x81, 0x02,
            0xC0};

    static byte[] descriptor(int mode) {
        switch (mode) {
            case MODE_TABLET:
                return join(TABLET, KEYBOARD, CONSUMER);
            case MODE_TOUCHSCREEN:
                return join(TOUCH, KEYBOARD, CONSUMER);
            case MODE_GAMEPAD:
                return join(GAMEPAD);
            default:
                return join(MOUSE, KEYBOARD, CONSUMER);
        }
    }

    private static byte[] join(int[]... parts) {
        int n = 0;
        for (int[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int i = 0;
        for (int[] p : parts) for (int v : p) out[i++] = (byte) v;
        return out;
    }

    // ---- reports (without the report id byte; sendReport adds it) ----

    static byte[] mouse(int buttons, int dx, int dy, int wheel, int pan) {
        return new byte[] {(byte) buttons, (byte) clamp8(dx), (byte) clamp8(dy), (byte) clamp8(wheel),
                (byte) clamp8(pan)};
    }

    static byte[] tablet(int buttons, int x, int y, int wheel) {
        return new byte[] {(byte) buttons, (byte) x, (byte) (x >> 8), (byte) y, (byte) (y >> 8),
                (byte) clamp8(wheel)};
    }

    static byte[] touch(boolean down, int x, int y) {
        return new byte[] {(byte) (down ? 0x03 : 0x00), (byte) x, (byte) (x >> 8), (byte) y, (byte) (y >> 8)};
    }

    static byte[] keyboard(int mods, int key) {
        return new byte[] {(byte) mods, 0, (byte) key, 0, 0, 0, 0, 0};
    }

    static byte[] consumer(int usage) {
        return new byte[] {(byte) usage, (byte) (usage >> 8)};
    }

    /** buttons: bit n = button n+1. hat: 0..7 clockwise from up, 8 = centred. axes 0..255. */
    static byte[] gamepad(int buttons, int hat, int lx, int ly, int rx, int ry, int lt, int rt) {
        return new byte[] {(byte) buttons, (byte) (buttons >> 8), (byte) (hat & 0x0F), (byte) lx, (byte) ly,
                (byte) rx, (byte) ry, (byte) lt, (byte) rt};
    }

    static int clamp8(int v) {
        return Math.max(-127, Math.min(127, v));
    }

    // Gamepad buttons, numbered as Linux maps a generic gamepad (button 1 = south, ...).
    static final int BTN_A = 0, BTN_B = 1, BTN_X = 3, BTN_Y = 4, BTN_L1 = 6, BTN_R1 = 7, BTN_L2 = 8, BTN_R2 = 9,
            BTN_SELECT = 10, BTN_START = 11, BTN_HOME = 12, BTN_L3 = 13, BTN_R3 = 14;

    // Consumer usages
    static final int CC_VOL_UP = 0xE9, CC_VOL_DOWN = 0xEA, CC_MUTE = 0xE2, CC_PLAY = 0xCD, CC_NEXT = 0xB5,
            CC_PREV = 0xB6;

    // Keyboard usages
    static final int K_ENTER = 0x28, K_ESC = 0x29, K_BACKSPACE = 0x2A, K_TAB = 0x2B, K_SPACE = 0x2C,
            K_RIGHT = 0x4F, K_LEFT = 0x50, K_DOWN = 0x51, K_UP = 0x52, MOD_SHIFT = 0x02;

    /** US-layout usage for a character; returns (mods << 8) | usage, or -1. */
    static int usageFor(char c) {
        if (c >= 'a' && c <= 'z') return 0x04 + (c - 'a');
        if (c >= 'A' && c <= 'Z') return (MOD_SHIFT << 8) | (0x04 + (c - 'A'));
        if (c >= '1' && c <= '9') return 0x1E + (c - '1');
        if (c == '0') return 0x27;
        switch (c) {
            case '\n': return K_ENTER;
            case '\t': return K_TAB;
            case ' ': return K_SPACE;
            case '-': return 0x2D;
            case '=': return 0x2E;
            case '[': return 0x2F;
            case ']': return 0x30;
            case '\\': return 0x31;
            case ';': return 0x33;
            case '\'': return 0x34;
            case '`': return 0x35;
            case ',': return 0x36;
            case '.': return 0x37;
            case '/': return 0x38;
            default: break;
        }
        String shifted = "!@#$%^&*()";
        int i = shifted.indexOf(c);
        if (i >= 0) return (MOD_SHIFT << 8) | (0x1E + i);
        switch (c) {
            case '_': return (MOD_SHIFT << 8) | 0x2D;
            case '+': return (MOD_SHIFT << 8) | 0x2E;
            case '{': return (MOD_SHIFT << 8) | 0x2F;
            case '}': return (MOD_SHIFT << 8) | 0x30;
            case '|': return (MOD_SHIFT << 8) | 0x31;
            case ':': return (MOD_SHIFT << 8) | 0x33;
            case '"': return (MOD_SHIFT << 8) | 0x34;
            case '~': return (MOD_SHIFT << 8) | 0x35;
            case '<': return (MOD_SHIFT << 8) | 0x36;
            case '>': return (MOD_SHIFT << 8) | 0x37;
            case '?': return (MOD_SHIFT << 8) | 0x38;
            default: return -1;
        }
    }
}
