package io.flowwallet.hsm.simulator;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.regex.Pattern;

import io.flowwallet.hsm.api.HsmClient;
import io.flowwallet.hsm.api.HsmException;
import io.flowwallet.hsm.api.HsmException.Reason;
import io.flowwallet.hsm.simulator.Journal.Event;

/**
 * Le HSM simulé lui-même : les trois opérations du contrat {@link HsmClient}, et rien d'autre.
 *
 * <p>Il n'existe ni export, ni import, ni suppression de clé : aucune méthode ne rend une clé
 * privée, n'en accepte une ou n'en retire une. Comme un vrai HSM, il ne juge pas ce qu'on lui
 * fait signer ; c'est la passerelle qui vérifie tout avant de l'appeler.
 *
 * <p>Chaque opération est consignée au journal avant de rendre son résultat.
 */
final class KeyVault implements HsmClient {

    /** Forme d'une référence de clé : {@code key-} suivi de 32 chiffres hexadécimaux. */
    static final Pattern KEY_REF = Pattern.compile("ref-[0-9a-f]{32}");

    private static final HexFormat HEX = HexFormat.of();

    private final EncryptedKeyStore store;
    private final Journal journal;
    private final SecureRandom random;
    private final Clock clock;

    KeyVault(EncryptedKeyStore store, Journal journal, SecureRandom random, Clock clock) {
        this.store = store;
        this.journal = journal;
        this.random = random;
        this.clock = clock;
        journal.record(Event.STARTED, null, null, store.size() + " clé(s) dans le magasin");
    }

    @Override
    public String createKey() {
        byte[] reference = new byte[16];
        random.nextBytes(reference);
        String keyRef = "ref-" + HEX.formatHex(reference);
        byte[] privateKey = Secp256k1.generatePrivateKey(random);
        try {
            store.add(keyRef, clock.instant().toString(), privateKey);
        } finally {
            Arrays.fill(privateKey, (byte) 0);
        }
        journal.record(Event.KEY_CREATED, keyRef, null, HEX.formatHex(store.publicKey(keyRef)));
        return keyRef;
    }

    @Override
    public byte[] publicKey(String keyRef) {
        byte[] publicKey = known(keyRef) ? store.publicKey(keyRef) : null;
        if (publicKey == null) {
            throw refuseUnknownKey(keyRef);
        }
        journal.record(Event.PUBLIC_KEY_READ, keyRef, null, null);
        return publicKey;
    }

    @Override
    public byte[] signDigest(String keyRef, byte[] digest) {
        if (!known(keyRef)) {
            throw refuseUnknownKey(keyRef);
        }
        if (digest == null || digest.length != Secp256k1.SCALAR_BYTES) {
            journal.record(Event.REFUSED_DIGEST_INVALID, keyRef, null, null);
            throw new HsmException(Reason.DIGEST_INVALID);
        }
        // Le journal d'abord : pas de signature sans trace.
        journal.record(Event.DIGEST_SIGNED, keyRef, HEX.formatHex(digest), null);
        byte[] privateKey = store.privateKey(keyRef);
        try {
            return Secp256k1.sign(privateKey, digest);
        } finally {
            Arrays.fill(privateKey, (byte) 0);
        }
    }

    private boolean known(String keyRef) {
        return keyRef != null && KEY_REF.matcher(keyRef).matches() && store.contains(keyRef);
    }

    private HsmException refuseUnknownKey(String keyRef) {
        // La référence vient de l'appelant : on ne la recopie au journal que si elle a la bonne forme.
        boolean wellFormed = keyRef != null && KEY_REF.matcher(keyRef).matches();
        journal.record(Event.REFUSED_KEY_UNKNOWN, wellFormed ? keyRef : null, null, wellFormed ? null : "référence mal formée");
        return new HsmException(Reason.KEY_UNKNOWN);
    }
}
