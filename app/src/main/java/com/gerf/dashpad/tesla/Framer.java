package com.gerf.dashpad.tesla;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/** BLE framing used by the car: 2-byte big-endian length, then the message, split into chunks. */
public final class Framer {
    public static final int MAX_MESSAGE = 1024;
    private static final long RX_GAP_MS = 1000;

    private byte[] buf = new byte[0];
    private long lastRx;

    public static byte[] frame(byte[] message) {
        byte[] out = new byte[message.length + 2];
        out[0] = (byte) (message.length >>> 8);
        out[1] = (byte) message.length;
        System.arraycopy(message, 0, out, 2, message.length);
        return out;
    }

    public static List<byte[]> chunks(byte[] framed, int blockLength) {
        List<byte[]> l = new ArrayList<>();
        for (int i = 0; i < framed.length; i += blockLength) {
            int n = Math.min(blockLength, framed.length - i);
            byte[] c = new byte[n];
            System.arraycopy(framed, i, c, 0, n);
            l.add(c);
        }
        return l;
    }

    /** Adds one received chunk; returns any messages it completed. */
    public synchronized List<byte[]> add(byte[] chunk, long nowMs) {
        if (nowMs - lastRx > RX_GAP_MS) buf = new byte[0];
        lastRx = nowMs;
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(buf, 0, buf.length);
        b.write(chunk, 0, chunk.length);
        buf = b.toByteArray();
        List<byte[]> out = new ArrayList<>();
        while (buf.length >= 2) {
            int len = ((buf[0] & 0xFF) << 8) | (buf[1] & 0xFF);
            if (len > MAX_MESSAGE) {
                buf = new byte[0];
                break;
            }
            if (buf.length < 2 + len) break;
            byte[] m = new byte[len];
            System.arraycopy(buf, 2, m, 0, len);
            out.add(m);
            byte[] rest = new byte[buf.length - 2 - len];
            System.arraycopy(buf, 2 + len, rest, 0, rest.length);
            buf = rest;
        }
        return out;
    }
}
