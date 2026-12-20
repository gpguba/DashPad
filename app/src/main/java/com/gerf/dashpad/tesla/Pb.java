package com.gerf.dashpad.tesla;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Just enough protobuf to talk to the car: a writer for the few messages we send and a
 * reader that splits a message into its fields. Field numbers come from Tesla's .proto files
 * in github.com/teslamotors/vehicle-command (pkg/protocol/protobuf).
 */
public final class Pb {
    private Pb() {}

    private static final int VARINT = 0, FIXED64 = 1, LEN = 2, FIXED32 = 5;

    /** Message writer. Fields are written in the order they are added. */
    public static final class W {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        private void tag(int field, int wire) {
            raw(((long) field << 3) | wire);
        }

        private void raw(long v) {
            while ((v & ~0x7FL) != 0) {
                out.write((int) ((v & 0x7F) | 0x80));
                v >>>= 7;
            }
            out.write((int) v);
        }

        /** uint32 / int32 / enum / bool. proto3 skips zero values, and so do we. */
        public W u(int field, long v) {
            if (v == 0) return this;
            tag(field, VARINT);
            raw(v);
            return this;
        }

        /** Like u() but writes zero too (used inside oneofs, where presence matters). */
        public W uAlways(int field, long v) {
            tag(field, VARINT);
            raw(v);
            return this;
        }

        public W bool(int field, boolean v) {
            return u(field, v ? 1 : 0);
        }

        /** sint32 (zig-zag). Written even when zero, because callers only use it inside oneofs. */
        public W s32(int field, int v) {
            tag(field, VARINT);
            raw(((long) ((v << 1) ^ (v >> 31))) & 0xFFFFFFFFL);
            return this;
        }

        public W fixed32(int field, long v) {
            if (v == 0) return this;
            tag(field, FIXED32);
            for (int i = 0; i < 4; i++) out.write((int) (v >>> (8 * i)) & 0xFF);
            return this;
        }

        public W f32(int field, float f) {
            if (f == 0f) return this;
            return fixed32Always(field, Float.floatToIntBits(f) & 0xFFFFFFFFL);
        }

        public W f32Always(int field, float f) {
            return fixed32Always(field, Float.floatToIntBits(f) & 0xFFFFFFFFL);
        }

        private W fixed32Always(int field, long v) {
            tag(field, FIXED32);
            for (int i = 0; i < 4; i++) out.write((int) (v >>> (8 * i)) & 0xFF);
            return this;
        }

        /** bytes field; null skips it, an empty array is written (presence in a oneof). */
        public W bytes(int field, byte[] b) {
            if (b == null) return this;
            tag(field, LEN);
            raw(b.length);
            out.write(b, 0, b.length);
            return this;
        }

        public W str(int field, String s) {
            return s == null ? this : bytes(field, s.getBytes(StandardCharsets.UTF_8));
        }

        /** Embedded message (always written, even when empty). */
        public W msg(int field, W m) {
            return bytes(field, m.toBytes());
        }

        public W msg(int field, byte[] encoded) {
            return bytes(field, encoded);
        }

        public byte[] toBytes() {
            return out.toByteArray();
        }
    }

    public static W w() {
        return new W();
    }

    /** Parsed message: field number -> values in arrival order (Long for numbers, byte[] for LEN). */
    public static final class R {
        private final Map<Integer, List<Object>> f = new LinkedHashMap<>();

        public boolean has(int field) {
            return f.containsKey(field);
        }

        public long u(int field) {
            List<Object> l = f.get(field);
            if (l == null) return 0;
            Object o = l.get(l.size() - 1);
            return o instanceof Long ? (Long) o : 0;
        }

        public byte[] bytes(int field) {
            List<Object> l = f.get(field);
            if (l == null) return null;
            Object o = l.get(l.size() - 1);
            return o instanceof byte[] ? (byte[]) o : null;
        }

        public R msg(int field) {
            byte[] b = bytes(field);
            return b == null ? null : parse(b);
        }

        public String str(int field) {
            byte[] b = bytes(field);
            return b == null ? null : new String(b, StandardCharsets.UTF_8);
        }

        public List<byte[]> all(int field) {
            List<byte[]> r = new ArrayList<>();
            List<Object> l = f.get(field);
            if (l != null) for (Object o : l) if (o instanceof byte[]) r.add((byte[]) o);
            return r;
        }

        public java.util.Set<Integer> fields() {
            return f.keySet();
        }

        void put(int field, Object v) {
            f.computeIfAbsent(field, k -> new ArrayList<>()).add(v);
        }
    }

    public static R parse(byte[] b) {
        R r = new R();
        int[] p = {0};
        while (p[0] < b.length) {
            long key = readVarint(b, p);
            int field = (int) (key >>> 3), wire = (int) (key & 7);
            if (field == 0) throw new IllegalArgumentException("bad protobuf field 0");
            switch (wire) {
                case VARINT:
                    r.put(field, readVarint(b, p));
                    break;
                case FIXED64: {
                    need(b, p[0], 8);
                    long v = 0;
                    for (int i = 0; i < 8; i++) v |= (b[p[0] + i] & 0xFFL) << (8 * i);
                    p[0] += 8;
                    r.put(field, v);
                    break;
                }
                case LEN: {
                    int n = (int) readVarint(b, p);
                    need(b, p[0], n);
                    byte[] v = new byte[n];
                    System.arraycopy(b, p[0], v, 0, n);
                    p[0] += n;
                    r.put(field, v);
                    break;
                }
                case FIXED32: {
                    need(b, p[0], 4);
                    long v = 0;
                    for (int i = 0; i < 4; i++) v |= (b[p[0] + i] & 0xFFL) << (8 * i);
                    p[0] += 4;
                    r.put(field, v);
                    break;
                }
                default:
                    throw new IllegalArgumentException("unsupported protobuf wire type " + wire);
            }
        }
        return r;
    }

    private static void need(byte[] b, int at, int n) {
        if (n < 0 || at + n > b.length) throw new IllegalArgumentException("truncated protobuf");
    }

    private static long readVarint(byte[] b, int[] p) {
        long v = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            if (p[0] >= b.length) throw new IllegalArgumentException("truncated varint");
            int x = b[p[0]++] & 0xFF;
            v |= (long) (x & 0x7F) << shift;
            if ((x & 0x80) == 0) return v;
        }
        throw new IllegalArgumentException("varint too long");
    }

    public static String hex(byte[] b) {
        if (b == null) return "null";
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte x : b) s.append(String.format("%02x", x & 0xFF));
        return s.toString();
    }
}
