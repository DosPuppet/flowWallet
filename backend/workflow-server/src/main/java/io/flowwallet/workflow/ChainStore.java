package io.flowwallet.workflow;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import io.flowwallet.custody.protocol.ProtocolException;
import io.flowwallet.custody.protocol.objects.ConfigVersion;
import io.flowwallet.custody.rules.ConfigChain;

/**
 * La chaîne de configuration vue par le serveur de workflows.
 *
 * <p>C'est une copie : une version n'y entre qu'après avoir été acceptée par la passerelle, qui
 * seule fait foi. Elle est revérifiée en entier à chaque démarrage, à partir de l'empreinte de sa
 * propre version initiale.
 */
@Component
class ChainStore {

    /** Une version enregistrée, telle qu'elle a été reçue. */
    record StoredVersion(int seq, String hash, byte[] envelope, List<byte[]> approvals) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private ConfigChain chain;

    ChainStore(JdbcClient jdbc, TransactionTemplate transactions, Clock clock) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.clock = clock;
        reload();
    }

    /** Relit la chaîne enregistrée et la revérifie. */
    final synchronized void reload() {
        ConfigChain rebuilt = null;
        for (StoredVersion version : versions()) {
            try {
                rebuilt = rebuilt == null
                        ? ConfigChain.start(version.hash(), version.envelope())
                        : rebuilt.append(version.envelope(), version.approvals());
            } catch (ProtocolException e) {
                throw new IllegalStateException(
                        "la chaîne de configuration enregistrée est refusée à la version " + version.seq() + " : " + e.code(), e);
            }
        }
        chain = rebuilt;
    }

    synchronized Optional<ConfigChain> chain() {
        return Optional.ofNullable(chain);
    }

    /** La chaîne, ou le refus {@code API_NOT_INITIALIZED}. */
    synchronized ConfigChain requireChain() {
        if (chain == null) {
            throw ApiCodes.notInitialized();
        }
        return chain;
    }

    /** Enregistre la version initiale, une fois acceptée par la passerelle. */
    synchronized void start(byte[] initialEnvelope) throws ProtocolException {
        String anchor = io.flowwallet.custody.protocol.EnvelopeCodec.parse(initialEnvelope).contentHash();
        ConfigChain started = ConfigChain.start(anchor, initialEnvelope);
        store(started.head(), initialEnvelope, List.of());
        chain = started;
    }

    /** Enregistre la version suivante, une fois acceptée par la passerelle. */
    synchronized ConfigVersion append(byte[] configEnvelope, List<byte[]> approvalEnvelopes) throws ProtocolException {
        ConfigChain extended = requireChain().append(configEnvelope, approvalEnvelopes);
        store(extended.head(), configEnvelope, approvalEnvelopes);
        chain = extended;
        return extended.head();
    }

    private void store(ConfigVersion version, byte[] envelope, List<byte[]> approvals) {
        transactions.executeWithoutResult(status -> {
            jdbc.sql("insert into config_version (seq, hash, envelope, accepted_at) values (?, ?, ?, ?)")
                    .params((int) version.seq(), version.hash(), envelope, Timestamp.from(clock.instant()))
                    .update();
            for (int i = 0; i < approvals.size(); i++) {
                jdbc.sql("insert into config_approval (config_seq, position, envelope) values (?, ?, ?)")
                        .params((int) version.seq(), i, approvals.get(i))
                        .update();
            }
        });
    }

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
