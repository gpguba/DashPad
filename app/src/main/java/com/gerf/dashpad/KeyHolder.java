package com.gerf.dashpad;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import com.gerf.dashpad.tesla.EcdhKey;
import com.gerf.dashpad.tesla.SoftKey;

import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;

import javax.crypto.KeyAgreement;

/**
 * The phone's car key. Kept in Android's secure hardware (Keystore ECDH) when the phone supports
 * it, otherwise as a software key in app storage. Generated once; the car must add it as a key.
 */
final class KeyHolder {
    private static final String ALIAS = "dashpad-car-key";
    private static EcdhKey cached;

    private KeyHolder() {}

    static synchronized EcdhKey get(Context ctx) {
        if (cached != null) return cached;
        SharedPreferences p = ctx.getSharedPreferences("key", Context.MODE_PRIVATE);
        String kind = p.getString("kind", "");
        try {
            if (kind.equals("keystore")) {
                EcdhKey k = loadKeystore();
                if (k != null) return cached = k;
            } else if (kind.equals("soft")) {
                return cached = SoftKey.decode(Base64.decode(p.getString("priv", ""), Base64.NO_WRAP),
                        Base64.decode(p.getString("pub", ""), Base64.NO_WRAP));
            }
        } catch (Exception e) {
            AppLog.add("key", "couldn't load saved key: " + e);
        }
        // New key: secure hardware first.
        try {
            EcdhKey k = makeKeystore();
            if (selfTest(k)) {
                p.edit().putString("kind", "keystore").apply();
                AppLog.add("key", "new key in secure hardware");
                return cached = k;
            }
        } catch (Exception e) {
            AppLog.add("key", "secure hardware ECDH unavailable: " + e);
        }
        try {
            SoftKey s = SoftKey.generate();
            p.edit().putString("kind", "soft")
                    .putString("priv", Base64.encodeToString(s.privateEncoded(), Base64.NO_WRAP))
                    .putString("pub", Base64.encodeToString(s.publicEncoded(), Base64.NO_WRAP))
                    .apply();
            AppLog.add("key", "new key in app storage");
            return cached = s;
        } catch (Exception e) {
            throw new IllegalStateException("can't create a key", e);
        }
    }

    /** Short fingerprint of the public key, to recognise it in the car's key list. */
    static String fingerprint(EcdhKey k) {
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-1").digest(k.publicBytes());
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < 4; i++) s.append(String.format("%02X", h[i] & 0xFF));
            return s.toString();
        } catch (Exception e) {
            return "?";
        }
    }

    private static EcdhKey makeKeystore() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS);
        KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
        g.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_AGREE_KEY)
                .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                .build());
        g.generateKeyPair();
        return loadKeystore();
    }

    private static EcdhKey loadKeystore() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        KeyStore.Entry e = ks.getEntry(ALIAS, null);
        if (!(e instanceof KeyStore.PrivateKeyEntry)) return null;
        KeyStore.PrivateKeyEntry pe = (KeyStore.PrivateKeyEntry) e;
        PrivateKey priv = pe.getPrivateKey();
        ECPublicKey pub = (ECPublicKey) pe.getCertificate().getPublicKey();
        return new HardKey(priv, pub);
    }

    /** ECDH both ways with a throwaway key must agree. */
    private static boolean selfTest(EcdhKey k) throws Exception {
        SoftKey other = SoftKey.generate();
        return Arrays.equals(k.sharedX(other.publicBytes()), other.sharedX(k.publicBytes()));
    }

    private static final class HardKey implements EcdhKey {
        private final PrivateKey priv;
        private final ECPublicKey pub;
        private final byte[] pubBytes;

        HardKey(PrivateKey priv, ECPublicKey pub) {
            this.priv = priv;
            this.pub = pub;
            byte[] x = unsigned32(pub.getW().getAffineX().toByteArray());
            byte[] y = unsigned32(pub.getW().getAffineY().toByteArray());
            pubBytes = new byte[65];
            pubBytes[0] = 4;
            System.arraycopy(x, 0, pubBytes, 1, 32);
            System.arraycopy(y, 0, pubBytes, 33, 32);
        }

        @Override
        public byte[] publicBytes() {
            return pubBytes.clone();
        }

        @Override
        public byte[] sharedX(byte[] peerPublic) throws Exception {
            PublicKey peer = SoftKey.decodePoint(peerPublic, pub.getParams());
            KeyAgreement ka = KeyAgreement.getInstance("ECDH", "AndroidKeyStore");
            ka.init(priv);
            ka.doPhase(peer, true);
            return unsigned32(ka.generateSecret());
        }

        @Override
        public String where() {
            return "secure hardware";
        }

        private static byte[] unsigned32(byte[] v) {
            if (v.length == 32) return v;
            byte[] out = new byte[32];
            if (v.length > 32) System.arraycopy(v, v.length - 32, out, 0, 32);
            else System.arraycopy(v, 0, out, 32 - v.length, v.length);
            return out;
        }
    }
}
