package io.flowwallet.gateway;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import io.flowwallet.chain.evm.SignatureAssembler;
import io.flowwallet.custody.protocol.EnvelopeCodec;
import io.flowwallet.custody.protocol.ProtocolException;
import io.flowwallet.custody.protocol.objects.ConfigVersion;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Account;
import io.flowwallet.custody.rules.ConfigChain;
import io.flowwallet.hsm.api.HsmClient;
import io.flowwallet.hsm.api.HsmException;
import io.flowwallet.support.ApiException;

/**
 * La chaîne de configuration que la passerelle tient pour vraie.
 *
 * <p>Elle part de l'ancre inscrite dans les réglages. Chaque version présentée repasse toutes les
 * règles de publication ; à chaque démarrage, la chaîne enregistrée est revérifiée en entier
 * depuis l'ancre. La passerelle ajoute un contrôle qu'elle est seule à pouvoir faire : l'adresse
 * de chaque compte doit être celle de sa clé dans le HSM.
 */
@Component
class ConfigStore {

    /** Une version enregistrée, telle qu'elle a été reçue. */
    record StoredVersion(int seq, String hash, byte[] envelope, List<byte[]> approvals) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final GatewayProperties properties;
    private final HsmClient hsm;
    private final Clock clock;
    private ConfigChain chain;

    ConfigStore(JdbcClient jdbc, TransactionTemplate transactions, GatewayProperties properties, HsmClient hsm, Clock clock) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.properties = properties;
        this.hsm = hsm;
        this.clock = clock;
        reload();
    }

    /**
     * Relit la chaîne enregistrée et la revérifie depuis l'ancre.
     *
     * @throws IllegalStateException si la chaîne enregistrée ne passe plus les règles : la base a
     *     été altérée, ou l'ancre des réglages n'est plus celle de la chaîne
     */
    final synchronized void reload() {
        ConfigChain rebuilt = null;
        for (StoredVersion version : versions()) {
            try {
                rebuilt = rebuilt == null
                        ? ConfigChain.start(properties.anchor(), version.envelope())
                        : rebuilt.append(version.envelope(), version.approvals());
            } catch (ProtocolException e) {
                throw new IllegalStateException(
                        "la chaîne de configuration enregistrée est refusée à la version " + version.seq() + " : " + e.code(), e);
            }
        }
        chain = rebuilt;
    }

    /** La chaîne, si la version initiale a été reçue. */
    synchronized Optional<ConfigChain> chain() {
        return Optional.ofNullable(chain);
    }

    /**
     * La chaîne.
     *
     * @throws ApiException {@code GW_NOT_INITIALIZED} tant que la version initiale n'a pas été reçue
     */
    synchronized ConfigChain requireChain() {
        if (chain == null) {
            throw new ApiException(409, GatewayCodes.NOT_INITIALIZED);
        }
        return chain;
    }

    /**
     * Publie une version : la version initiale si la chaîne est vide, la suivante sinon.
     *
     * <p>Présenter une version déjà dans la chaîne est sans effet.
     *
     * @return la version publiée
     * @throws ProtocolException avec le code de la règle enfreinte
     * @throws ApiException {@code GW_ACCOUNT_KEY_MISMATCH}, {@code GW_HSM_KEY_UNKNOWN} ou {@code GW_HSM_UNAVAILABLE}
     */
    synchronized ConfigVersion publish(byte[] configEnvelope, List<byte[]> approvalEnvelopes) throws ProtocolException {
        ConfigChain extended;
        List<byte[]> approvals;
        if (chain == null) {
            extended = ConfigChain.start(properties.anchor(), configEnvelope);
            approvals = List.of();
        } else {
            Optional<ConfigVersion> known = chain.find(EnvelopeCodec.parse(configEnvelope).contentHash());
            if (known.isPresent()) {
                return known.get();
            }
            extended = chain.append(configEnvelope, approvalEnvelopes);
            approvals = approvalEnvelopes;
        }
        ConfigVersion version = extended.head();
        checkAccountKeys(version);

        transactions.executeWithoutResult(status -> {
            jdbc.sql("insert into config_version (seq, hash, envelope, accepted_at) values (?, ?, ?, ?)")
                    .params((int) version.seq(), version.hash(), configEnvelope, Timestamp.from(clock.instant()))
                    .update();
            for (int i = 0; i < approvals.size(); i++) {
                jdbc.sql("insert into config_approval (config_seq, position, envelope) values (?, ?, ?)")
                        .params((int) version.seq(), i, approvals.get(i))
                        .update();
            }
        });
        chain = extended;
        return version;
    }

    /**
     * L'adresse de chaque compte est celle de la clé que sa référence désigne dans le HSM.
     *
     * <p>Sans ce contrôle, une version approuvée pourrait donner à un compte une adresse que le
     * HSM ne sait pas signer — ou, pire, l'adresse d'une clé tenue ailleurs.
     */
    private void checkAccountKeys(ConfigVersion version) {
        for (Account account : version.accounts()) {
            String address;
            try {
                address = SignatureAssembler.addressOf(hsm.publicKey(account.keyRef()));
            } catch (HsmException e) {
                if (e.reason() == HsmException.Reason.KEY_UNKNOWN) {
                    throw new ApiException(422, GatewayCodes.HSM_KEY_UNKNOWN, e);
                }
                throw new ApiException(503, GatewayCodes.HSM_UNAVAILABLE, e);
            }
            if (!address.equals(account.address())) {
                throw new ApiException(422, GatewayCodes.ACCOUNT_KEY_MISMATCH);
            }
        }
    }

    /** Les versions enregistrées, de l'initiale à la courante, avec leurs approbations. */
    List<StoredVersion> versions() {
        List<StoredVersion> versions = new ArrayList<>();
        jdbc.sql("select seq, hash, envelope from config_version order by seq").query(row -> {
            int seq = row.getInt("seq");
            List<byte[]> approvals = jdbc.sql("select envelope from config_approval where config_seq = ? order by position")
                    .param(seq)
                    .query((approval, n) -> approval.getBytes("envelope"))
                    .list();
            versions.add(new StoredVersion(seq, row.getString("hash"), row.getBytes("envelope"), approvals));
        });
        return versions;
    }
}
