package io.flowwallet.custody.protocol;

import java.math.BigInteger;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.SignatureException;
import java.security.spec.ECFieldFp;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;

/**
 * Vérification ES256 (ECDSA P-256, SHA-256) avec les seuls moyens du JDK.
 *
 * <p>La signature est au format brut de JWS : {@code r || s}, 32 octets chacun. Le JDK le lit
 * directement sous le nom d'algorithme {@value #JDK_ALGORITHM} (vérifié au lot 0).
 */
public final class Es256 {

    /** Nom JDK de ECDSA/SHA-256 avec signature au format brut (IEEE P1363), et non DER. */
    public static final String JDK_ALGORITHM = "SHA256withECDSAinP1363Format";

    /** Longueur de la clé publique : point non compressé {@code 0x04 || X || Y}. */
    public static final int PUBLIC_KEY_BYTES = 65;

    /** Longueur de la signature brute. */
    public static final int SIGNATURE_BYTES = 64;

    private static final ECParameterSpec P256 = p256();

    private Es256() {
    }

    private static ECParameterSpec p256() {
        try {
            AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
            parameters.init(new ECGenParameterSpec("secp256r1"));
            return parameters.getParameterSpec(ECParameterSpec.class);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("courbe P-256 indisponible dans ce JDK", e);
        }
    }

    /**
     * Construit la clé publique à partir du point non compressé.
     *
     * @throws IllegalArgumentException si les octets ne sont pas un point de la courbe P-256
     */
    public static PublicKey publicKey(byte[] uncompressedPoint) {
        if (uncompressedPoint.length != PUBLIC_KEY_BYTES || uncompressedPoint[0] != 0x04) {
            throw new IllegalArgumentException("point non compressé de 65 octets attendu");
        }
        BigInteger x = new BigInteger(1, Arrays.copyOfRange(uncompressedPoint, 1, 33));
        BigInteger y = new BigInteger(1, Arrays.copyOfRange(uncompressedPoint, 33, 65));

        // Le point doit être sur la courbe : y² = x³ + ax + b (mod p).
        BigInteger p = ((ECFieldFp) P256.getCurve().getField()).getP();
        BigInteger a = P256.getCurve().getA();
        BigInteger b = P256.getCurve().getB();
        if (x.compareTo(p) >= 0 || y.compareTo(p) >= 0) {
            throw new IllegalArgumentException("coordonnée hors du corps");
        }
        BigInteger left = y.multiply(y).mod(p);
        BigInteger right = x.multiply(x).multiply(x).add(a.multiply(x)).add(b).mod(p);
        if (!left.equals(right)) {
            throw new IllegalArgumentException("le point n'est pas sur la courbe P-256");
        }
        try {
            return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x, y), P256));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("clé publique refusée par le JDK", e);
        }
    }

    /**
     * Vérifie une signature brute de 64 octets.
     *
     * @return {@code false} si la signature est fausse ou mal formée
     */
    public static boolean verify(PublicKey key, byte[] data, byte[] signature) {
        if (signature.length != SIGNATURE_BYTES) {
            return false;
        }
        try {
            Signature verifier = Signature.getInstance(JDK_ALGORITHM);
            verifier.initVerify(key);
            verifier.update(data);
            return verifier.verify(signature);
        } catch (SignatureException e) {
            return false;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("vérification ES256 indisponible dans ce JDK", e);
        }
    }
}
