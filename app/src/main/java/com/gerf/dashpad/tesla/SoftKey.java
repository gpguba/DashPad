package com.gerf.dashpad.tesla;

import java.math.BigInteger;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

import javax.crypto.KeyAgreement;

/** P-256 key held in app storage (used when the phone's secure hardware can't do ECDH). */
public final class SoftKey implements EcdhKey {
    private final PrivateKey priv;
    private final ECPublicKey pub;

    public SoftKey(PrivateKey priv, ECPublicKey pub) {
        this.priv = priv;
        this.pub = pub;
    }

    public static SoftKey generate() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        return new SoftKey(kp.getPrivate(), (ECPublicKey) kp.getPublic());
    }

    /** Restore from PKCS#8 private + X.509 public encodings. */
    public static SoftKey decode(byte[] pkcs8, byte[] x509) throws Exception {
        KeyFactory f = KeyFactory.getInstance("EC");
        PrivateKey p = f.generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
        ECPublicKey q = (ECPublicKey) f.generatePublic(new X509EncodedKeySpec(x509));
        return new SoftKey(p, q);
    }

    public byte[] privateEncoded() {
        return priv.getEncoded();
    }

    public byte[] publicEncoded() {
        return pub.getEncoded();
    }

    @Override
    public byte[] publicBytes() {
        return encodePoint(pub.getW());
    }

    @Override
    public byte[] sharedX(byte[] peerPublic) throws Exception {
        PublicKey peer = decodePoint(peerPublic, pub.getParams());
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(priv);
        ka.doPhase(peer, true);
        return fixed32(ka.generateSecret());
    }

    @Override
    public String where() {
        return "app storage";
    }

    static byte[] encodePoint(ECPoint w) {
        byte[] out = new byte[65];
        out[0] = 4;
        System.arraycopy(fixed32(w.getAffineX().toByteArray()), 0, out, 1, 32);
        System.arraycopy(fixed32(w.getAffineY().toByteArray()), 0, out, 33, 32);
        return out;
    }

    /** Uncompressed point -> public key using the same curve parameters as {@code params}. */
    public static PublicKey decodePoint(byte[] b, ECParameterSpec params) throws Exception {
        if (b == null || b.length != 65 || b[0] != 4) throw new IllegalArgumentException("bad public key");
        byte[] x = new byte[32], y = new byte[32];
        System.arraycopy(b, 1, x, 0, 32);
        System.arraycopy(b, 33, y, 0, 32);
        ECPoint p = new ECPoint(new BigInteger(1, x), new BigInteger(1, y));
        return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(p, params));
    }

    /** Big-endian unsigned to exactly 32 bytes. */
    static byte[] fixed32(byte[] v) {
        if (v.length == 32) return v;
        byte[] out = new byte[32];
        if (v.length > 32) {
            int skip = v.length - 32;
            for (int i = 0; i < skip; i++) if (v[i] != 0) throw new IllegalArgumentException("value too long");
            System.arraycopy(v, skip, out, 0, 32);
        } else {
            System.arraycopy(v, 0, out, 32 - v.length, v.length);
        }
        return out;
    }
}
