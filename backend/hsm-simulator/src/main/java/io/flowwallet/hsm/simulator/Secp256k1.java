package io.flowwallet.hsm.simulator;

import java.math.BigInteger;
import java.security.SecureRandom;

import org.bouncycastle.asn1.sec.SECNamedCurves;
import org.bouncycastle.asn1.x9.X9ECParameters;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.generators.ECKeyPairGenerator;
import org.bouncycastle.crypto.params.ECDomainParameters;
import org.bouncycastle.crypto.params.ECKeyGenerationParameters;
import org.bouncycastle.crypto.params.ECPrivateKeyParameters;
import org.bouncycastle.crypto.params.ECPublicKeyParameters;
import org.bouncycastle.crypto.signers.ECDSASigner;
import org.bouncycastle.crypto.signers.HMacDSAKCalculator;
import org.bouncycastle.math.ec.FixedPointCombMultiplier;

/**
 * Courbe secp256k1 : création d'une clé, clé publique, signature ECDSA d'un condensat.
 *
 * <p>Le JDK ne propose plus cette courbe : elle vient de BouncyCastle. Rien ici ne connaît
 * Ethereum ; la signature rendue est une signature ECDSA ordinaire, que la passerelle met ensuite
 * à la forme qu'Ethereum attend.
 */
final class Secp256k1 {

    /** Longueur d'une clé privée, d'un condensat et de chaque moitié d'une signature. */
    static final int SCALAR_BYTES = 32;

    private static final X9ECParameters CURVE = SECNamedCurves.getByName("secp256k1");
    private static final ECDomainParameters DOMAIN =
            new ECDomainParameters(CURVE.getCurve(), CURVE.getG(), CURVE.getN(), CURVE.getH());

    private Secp256k1() {
    }

    /** Tire une clé privée : 32 octets, gros-boutiste. */
    static byte[] generatePrivateKey(SecureRandom random) {
        ECKeyPairGenerator generator = new ECKeyPairGenerator();
        generator.init(new ECKeyGenerationParameters(DOMAIN, random));
        ECPrivateKeyParameters privateKey = (ECPrivateKeyParameters) generator.generateKeyPair().getPrivate();
        return toFixedLength(privateKey.getD());
    }

    /** Clé publique d'une clé privée : point non compressé de 65 octets. */
    static byte[] publicKey(byte[] privateKey) {
        return new FixedPointCombMultiplier().multiply(DOMAIN.getG(), scalar(privateKey)).getEncoded(false);
    }

    /**
     * Signe un condensat de 32 octets.
     *
     * <p>L'aléa de la signature est dérivé de la clé et du condensat (RFC 6979) : une panne du
     * générateur de nombres aléatoires ne peut pas révéler la clé.
     *
     * @return la signature brute de 64 octets, {@code r || s}, sans mise en forme basse de {@code s}
     */
    static byte[] sign(byte[] privateKey, byte[] digest) {
        ECDSASigner signer = new ECDSASigner(new HMacDSAKCalculator(new SHA256Digest()));
        signer.init(true, new ECPrivateKeyParameters(scalar(privateKey), DOMAIN));
        BigInteger[] rs = signer.generateSignature(digest);
        byte[] signature = new byte[2 * SCALAR_BYTES];
        System.arraycopy(toFixedLength(rs[0]), 0, signature, 0, SCALAR_BYTES);
        System.arraycopy(toFixedLength(rs[1]), 0, signature, SCALAR_BYTES, SCALAR_BYTES);
        return signature;
    }

    /** Vérifie une signature brute ; sert au contrôle du magasin et aux tests. */
    static boolean verify(byte[] publicKey, byte[] digest, byte[] signature) {
        ECDSASigner verifier = new ECDSASigner();
        verifier.init(false, new ECPublicKeyParameters(DOMAIN.getCurve().decodePoint(publicKey), DOMAIN));
        BigInteger r = new BigInteger(1, signature, 0, SCALAR_BYTES);
        BigInteger s = new BigInteger(1, signature, SCALAR_BYTES, SCALAR_BYTES);
        return verifier.verifySignature(digest, r, s);
    }

    private static BigInteger scalar(byte[] privateKey) {
        BigInteger d = new BigInteger(1, privateKey);
        if (privateKey.length != SCALAR_BYTES || d.signum() == 0 || d.compareTo(DOMAIN.getN()) >= 0) {
            throw new IllegalArgumentException("clé privée secp256k1 mal formée");
        }
        return d;
    }

    private static byte[] toFixedLength(BigInteger value) {
        byte[] raw = value.toByteArray();
        byte[] fixed = new byte[SCALAR_BYTES];
        int length = Math.min(raw.length, SCALAR_BYTES);
        // toByteArray peut ajouter un octet de signe en tête, ou rendre moins de 32 octets.
        System.arraycopy(raw, raw.length - length, fixed, SCALAR_BYTES - length, length);
        return fixed;
    }
}
