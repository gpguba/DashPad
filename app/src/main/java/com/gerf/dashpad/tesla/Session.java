package com.gerf.dashpad.tesla;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * One authenticated session with one part of the car (VCSEC or infotainment), following
 * internal/authentication in teslamotors/vehicle-command: ECDH -> SHA-1 -> 16-byte AES key,
 * AES-GCM over the command with SHA-256 of the metadata as associated data.
 */
public final class Session {
    // Signatures.Tag
    static final int TAG_SIGNATURE_TYPE = 0, TAG_DOMAIN = 1, TAG_PERSONALIZATION = 2, TAG_EPOCH = 3,
            TAG_EXPIRES_AT = 4, TAG_COUNTER = 5, TAG_CHALLENGE = 6, TAG_FLAGS = 7, TAG_REQUEST_HASH = 8,
            TAG_FAULT = 9, TAG_END = 255;
    // Signatures.SignatureType
    static final int SIG_AES_GCM_PERSONALIZED = 5, SIG_HMAC = 6, SIG_AES_GCM_RESPONSE = 9;

    private static final SecureRandom RNG = new SecureRandom();

    final int domain;
    final byte[] vin;
    final byte[] key; // 16 bytes
    final byte[] localPublic;
    final byte[] carPublic;
    byte[] epoch = new byte[16];
    long counter; // uint32
    long setTime; // car clock at last session info (uint32)
    long timeZeroMs; // our clock when the car's clock read zero
    boolean detached; // car advertises detached encryption (not used: GCM over BLE)

    private Session(int domain, byte[] vin, byte[] key, byte[] localPublic, byte[] carPublic) {
        this.domain = domain;
        this.vin = vin;
        this.key = key;
        this.localPublic = localPublic;
        this.carPublic = carPublic;
    }

    /** Parsed Signatures.SessionInfo. */
    public static final class Info {
        public long counter;
        public byte[] publicKey;
        public byte[] epoch;
        public long clockTime;
        public int status; // 0 OK, 1 KEY_NOT_ON_WHITELIST
        public long handle;
        public long flags;

        public static Info parse(byte[] b) {
            Pb.R r = Pb.parse(b);
            Info i = new Info();
            i.counter = r.u(1);
            i.publicKey = r.bytes(2);
            i.epoch = r.bytes(3);
            i.clockTime = r.u(4);
            i.status = (int) r.u(5);
            i.handle = r.u(6);
            i.flags = r.u(7);
            return i;
        }
    }

    /** Builds a session from the car's signed session info, checking the car's HMAC tag first. */
    public static Session fromSessionInfo(EcdhKey me, int domain, String vin, byte[] challenge, byte[] encodedInfo,
            byte[] tag) throws Exception {
        Info info = Info.parse(encodedInfo);
        if (info.publicKey == null) throw new SecurityException("session info has no car key");
        byte[] shared = me.sharedX(info.publicKey);
        byte[] k = Arrays.copyOf(MessageDigest.getInstance("SHA-1").digest(shared), 16);
        Session s = new Session(domain, vin.getBytes(StandardCharsets.UTF_8), k, me.publicBytes(), info.publicKey);
        if (!MessageDigest.isEqual(s.sessionInfoHmac(challenge, encodedInfo), tag))
            throw new SecurityException("session info tag doesn't match (wrong VIN or not the car)");
        s.counter = info.counter;
        s.epoch = info.epoch == null ? new byte[16] : info.epoch.clone();
        s.setTime = info.clockTime;
        s.timeZeroMs = System.currentTimeMillis() - info.clockTime * 1000L;
        s.detached = (info.flags & 1) != 0;
        return s;
    }

    /** Updates counter / epoch / clock from newer signed session info (sent with some faults). */
    public void update(byte[] challenge, byte[] encodedInfo, byte[] tag) throws Exception {
        if (!MessageDigest.isEqual(sessionInfoHmac(challenge, encodedInfo), tag))
            throw new SecurityException("session info tag doesn't match");
        Info info = Info.parse(encodedInfo);
        if (!Arrays.equals(info.publicKey, carPublic)) throw new SecurityException("car key changed");
        if (!Arrays.equals(epoch, info.epoch) || setTime <= info.clockTime) {
            if (counter < info.counter) counter = info.counter;
            epoch = info.epoch == null ? new byte[16] : info.epoch.clone();
            setTime = info.clockTime;
            timeZeroMs = System.currentTimeMillis() - info.clockTime * 1000L;
        }
    }

    byte[] sessionInfoHmac(byte[] challenge, byte[] encodedInfo) throws Exception {
        Meta m = new Meta();
        m.add(TAG_SIGNATURE_TYPE, new byte[] {(byte) SIG_HMAC});
        m.add(TAG_PERSONALIZATION, vin);
        m.add(TAG_CHALLENGE, challenge);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(subkey("session info"), "HmacSHA256"));
        mac.update(m.end());
        mac.update(encodedInfo);
        return mac.doFinal();
    }

    private byte[] subkey(String label) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(label.getBytes(StandardCharsets.UTF_8));
    }

    /** Result of signing a command. */
    public static final class Sealed {
        public byte[] ciphertext, nonce, tag, epoch;
        public long counter, expiresAt;

        /** Request id used to check the car's encrypted reply: signature type || tag. */
        public byte[] requestId() {
            byte[] id = new byte[1 + tag.length];
            id[0] = (byte) SIG_AES_GCM_PERSONALIZED;
            System.arraycopy(tag, 0, id, 1, tag.length);
            return id;
        }
    }

    /** Encrypts a command for this domain (AES_GCM_PERSONALIZED), bumping the counter. */
    public Sealed seal(byte[] plaintext, long flags, long expiresInMs) throws Exception {
        if (counter >= 0xFFFFFFFFL) throw new IllegalStateException("counter rollover");
        counter++;
        Sealed s = new Sealed();
        s.counter = counter;
        s.epoch = epoch.clone();
        s.expiresAt = ((System.currentTimeMillis() + expiresInMs - timeZeroMs) / 1000L) & 0xFFFFFFFFL;

        Meta m = new Meta();
        m.add(TAG_SIGNATURE_TYPE, new byte[] {(byte) SIG_AES_GCM_PERSONALIZED});
        m.add(TAG_DOMAIN, new byte[] {(byte) domain});
        m.add(TAG_PERSONALIZATION, vin);
        m.add(TAG_EPOCH, s.epoch);
        m.addU32(TAG_EXPIRES_AT, s.expiresAt);
        m.addU32(TAG_COUNTER, s.counter);
        if (flags > 0) m.addU32(TAG_FLAGS, flags);
        byte[] aad = MessageDigest.getInstance("SHA-256").digest(m.end());

        s.nonce = new byte[12];
        RNG.nextBytes(s.nonce);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, s.nonce));
        c.updateAAD(aad);
        byte[] out = c.doFinal(plaintext);
        s.ciphertext = Arrays.copyOf(out, out.length - 16);
        s.tag = Arrays.copyOfRange(out, out.length - 16, out.length);
        return s;
    }

    /** Decrypts the car's encrypted reply (AES_GCM_RESPONSE). */
    public byte[] open(int fromDomain, long respCounter, long respFlags, byte[] requestId, long fault, byte[] nonce,
            byte[] ciphertext, byte[] tag) throws Exception {
        Meta m = new Meta();
        m.add(TAG_SIGNATURE_TYPE, new byte[] {(byte) SIG_AES_GCM_RESPONSE});
        m.add(TAG_DOMAIN, new byte[] {(byte) fromDomain});
        m.add(TAG_PERSONALIZATION, vin);
        m.addU32(TAG_COUNTER, respCounter);
        m.addU32(TAG_FLAGS, respFlags);
        m.add(TAG_REQUEST_HASH, requestId);
        m.addU32(TAG_FAULT, fault);
        byte[] aad = MessageDigest.getInstance("SHA-256").digest(m.end());
        if (nonce == null || nonce.length != 12) throw new SecurityException("bad reply nonce");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        c.updateAAD(aad);
        byte[] ct = ciphertext == null ? new byte[0] : ciphertext;
        byte[] both = new byte[ct.length + (tag == null ? 0 : tag.length)];
        System.arraycopy(ct, 0, both, 0, ct.length);
        if (tag != null) System.arraycopy(tag, 0, both, ct.length, tag.length);
        return c.doFinal(both);
    }

    /** Tag-length-value metadata, in increasing tag order, closed with TAG_END. */
    static final class Meta {
        private final ByteArrayOutputStream b = new ByteArrayOutputStream();
        private int last = -1;

        void add(int tag, byte[] v) {
            if (tag < last) throw new IllegalStateException("metadata out of order");
            if (v == null) return;
            if (v.length > 255) throw new IllegalArgumentException("metadata field too long");
            last = tag;
            b.write(tag);
            b.write(v.length);
            b.write(v, 0, v.length);
        }

        void addU32(int tag, long v) {
            add(tag, new byte[] {(byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v});
        }

        byte[] end() {
            b.write(TAG_END);
            return b.toByteArray();
        }
    }
}
