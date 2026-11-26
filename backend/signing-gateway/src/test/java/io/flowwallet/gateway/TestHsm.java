package io.flowwallet.gateway;

import java.math.BigInteger;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

import org.bouncycastle.asn1.sec.SECNamedCurves;
import org.bouncycastle.asn1.x9.X9ECParameters;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.params.ECDomainParameters;
import org.bouncycastle.crypto.params.ECPrivateKeyParameters;
import org.bouncycastle.crypto.signers.ECDSASigner;
import org.bouncycastle.crypto.signers.HMacDSAKCalculator;
import org.bouncycastle.math.ec.FixedPointCombMultiplier;
import org.web3j.utils.Numeric;

import io.flowwallet.hsm.api.HsmClient;
import io.flowwallet.hsm.api.HsmException;
import io.flowwallet.hsm.api.HsmException.Reason;

/**
 * HSM de test, en mémoire. Il tient le contrat {@link HsmClient}, et l'on peut y charger les clés
 * de test des comptes des vecteurs, le rendre injoignable, ou le faire signer avec une autre clé
 * que celle qu'on lui demande — ce qu'un vrai HSM ne doit jamais faire, et que la passerelle doit
 * savoir reconnaître.
 */
final class TestHsm implements HsmClient {

    private static final X9ECParameters CURVE = SECNamedCurves.getByName("secp256k1");
    private static final ECDomainParameters DOMAIN =
            new ECDomainParameters(CURVE.getCurve(), CURVE.getG(), CURVE.getN(), CURVE.getH());

    private final Map<String, BigInteger> keys = new HashMap<>();
    private final SecureRandom random = new SecureRandom();

    /** Quand il est vrai, tout appel échoue comme si le HSM ne répondait pas. */
    volatile boolean unavailable;

    /** Référence de la clé avec laquelle signer à la place de celle demandée, ou {@code null}. */
    volatile String signWithInstead;

    /** Charge une clé de test connue sous une référence donnée. */
    void load(String keyRef, String privateKeyHex) {
        keys.put(keyRef, new BigInteger(1, HexFormat.of().parseHex(privateKeyHex)));
    }

    @Override
    public String createKey() {
        check();
        String keyRef = "ref-" + HexFormat.of().formatHex(random.generateSeed(16));
        keys.put(keyRef, new BigInteger(255, random).add(BigInteger.ONE));
        return keyRef;
    }

    @Override
    public byte[] publicKey(String keyRef) {
        check();
        return new FixedPointCombMultiplier().multiply(DOMAIN.getG(), key(keyRef)).getEncoded(false);
    }

    @Override
    public byte[] signDigest(String keyRef, byte[] digest) {
        check();
        BigInteger key = key(signWithInstead != null ? signWithInstead : keyRef);
        ECDSASigner signer = new ECDSASigner(new HMacDSAKCalculator(new SHA256Digest()));
        signer.init(true, new ECPrivateKeyParameters(key, DOMAIN));
        BigInteger[] rs = signer.generateSignature(digest);
        byte[] raw = new byte[64];
        System.arraycopy(Numeric.toBytesPadded(rs[0], 32), 0, raw, 0, 32);
        System.arraycopy(Numeric.toBytesPadded(rs[1], 32), 0, raw, 32, 32);
        return raw;
    }

    private void check() {
        if (unavailable) {
            throw new HsmException(Reason.UNAVAILABLE);
        }
    }

    private BigInteger key(String keyRef) {
        BigInteger key = keys.get(keyRef);
        if (key == null) {
            throw new HsmException(Reason.KEY_UNKNOWN);
        }
        return key;
    }
}
