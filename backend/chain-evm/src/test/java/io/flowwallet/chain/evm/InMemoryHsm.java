package io.flowwallet.chain.evm;

import java.math.BigInteger;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;

import org.bouncycastle.asn1.sec.SECNamedCurves;
import org.bouncycastle.asn1.x9.X9ECParameters;
import org.bouncycastle.crypto.AsymmetricCipherKeyPair;
import org.bouncycastle.crypto.generators.ECKeyPairGenerator;
import org.bouncycastle.crypto.params.ECDomainParameters;
import org.bouncycastle.crypto.params.ECKeyGenerationParameters;
import org.bouncycastle.crypto.params.ECPrivateKeyParameters;
import org.bouncycastle.crypto.params.ECPublicKeyParameters;
import org.bouncycastle.crypto.signers.ECDSASigner;
import org.web3j.utils.Numeric;

import io.flowwallet.hsm.api.HsmClient;

/**
 * HSM de test, en mémoire : il respecte le contrat {@link HsmClient} et ne sait rien d'Ethereum.
 *
 * <p>Il signe un condensat avec BouncyCastle (aléa ordinaire) et rend {@code r || s} sans
 * normaliser {@code s}. Avec {@code forceHighS}, il rend toujours la forme haute de {@code s},
 * pour prouver que l'assemblage la ramène à la forme basse.
 */
final class InMemoryHsm implements HsmClient {

    private static final X9ECParameters CURVE = SECNamedCurves.getByName("secp256k1");
    private static final ECDomainParameters DOMAIN =
            new ECDomainParameters(CURVE.getCurve(), CURVE.getG(), CURVE.getN(), CURVE.getH());

    private final Map<String, AsymmetricCipherKeyPair> keys = new HashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final boolean forceHighS;

    InMemoryHsm(boolean forceHighS) {
        this.forceHighS = forceHighS;
    }

    @Override
    public String createKey() {
        ECKeyPairGenerator generator = new ECKeyPairGenerator();
        generator.init(new ECKeyGenerationParameters(DOMAIN, random));
        String keyRef = "test-key-" + (keys.size() + 1);
        keys.put(keyRef, generator.generateKeyPair());
        return keyRef;
    }

    @Override
    public byte[] publicKey(String keyRef) {
        return ((ECPublicKeyParameters) keys.get(keyRef).getPublic()).getQ().getEncoded(false);
    }

    @Override
    public byte[] signDigest(String keyRef, byte[] digest) {
        ECDSASigner signer = new ECDSASigner();
        signer.init(true, (ECPrivateKeyParameters) keys.get(keyRef).getPrivate());
        BigInteger[] rs = signer.generateSignature(digest);
        BigInteger s = rs[1];
        boolean high = s.compareTo(DOMAIN.getN().shiftRight(1)) > 0;
        if (forceHighS != high) {
            s = DOMAIN.getN().subtract(s);
        }
        byte[] raw = new byte[64];
        System.arraycopy(Numeric.toBytesPadded(rs[0], 32), 0, raw, 0, 32);
        System.arraycopy(Numeric.toBytesPadded(s, 32), 0, raw, 32, 32);
        return raw;
    }
}
