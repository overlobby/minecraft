package com.overlobby.core.impl;

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.NamedParameterSpec;
import java.security.spec.XECPrivateKeySpec;
import java.security.spec.XECPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.HexFormat;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** X25519, the proofs made with it, and Ed25519 checks. */
final class Keys {
    private static final byte[] ED25519_DER = HexFormat.of().parseHex("302a300506032b6570032100");
    private static final byte[] BASE_POINT = new byte[32];

    static {
        BASE_POINT[0] = 9;
    }

    private Keys() {}

    /** The mod's identity. Never printed. */
    static final class Pair {
        private final byte[] secret;
        private final byte[] pub;

        Pair(byte[] secret) throws GeneralSecurityException {
            if (secret.length != 32) throw new GeneralSecurityException("key length");
            this.secret = secret.clone();
            this.pub = agree(secret, BASE_POINT);
        }

        static Pair random() throws GeneralSecurityException {
            byte[] b = new byte[32];
            new SecureRandom().nextBytes(b);
            return new Pair(b);
        }

        byte[] publicKey() {
            return pub.clone();
        }

        byte[] secret() {
            return secret.clone();
        }

        /** The shared secret with a one-use key of the other side. */
        byte[] shared(byte[] other) throws GeneralSecurityException {
            return agree(secret, other);
        }
    }

    private static byte[] agree(byte[] secret, byte[] other) throws GeneralSecurityException {
        if (other.length != 32) throw new GeneralSecurityException("key length");
        // The wire has the other key as 32 little-endian bytes, of which the top bit is ignored
        // (RFC 7748). Java wants it as a number.
        byte[] be = new byte[32];
        for (int i = 0; i < 32; i++) be[i] = other[31 - i];
        be[0] &= 0x7f;
        KeyFactory f = KeyFactory.getInstance("X25519");
        KeyAgreement a = KeyAgreement.getInstance("X25519");
        a.init(f.generatePrivate(new XECPrivateKeySpec(NamedParameterSpec.X25519, secret)));
        // Refuses the points that give an all-zero secret; checked again below.
        a.doPhase(f.generatePublic(new XECPublicKeySpec(NamedParameterSpec.X25519, new BigInteger(1, be))), true);
        byte[] s = a.generateSecret();
        int any = 0;
        for (byte b : s) any |= b;
        if (any == 0) throw new GeneralSecurityException("all-zero secret");
        return s;
    }

    static byte[] hmac(byte[] key, byte[]... parts) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        for (byte[] p : parts) m.update(p);
        return m.doFinal();
    }

    /** Whether the Ed25519 signature over the parts is by this key. */
    static boolean signed(byte[] publicKey, byte[] signature, byte[]... parts) {
        if (publicKey.length != 32) return false;
        try {
            byte[] der = Arrays.copyOf(ED25519_DER, ED25519_DER.length + 32);
            System.arraycopy(publicKey, 0, der, ED25519_DER.length, 32);
            PublicKey k = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(der));
            Signature s = Signature.getInstance("Ed25519");
            s.initVerify(k);
            for (byte[] p : parts) s.update(p);
            return s.verify(signature);
        } catch (GeneralSecurityException e) {
            return false;
        }
    }
}
