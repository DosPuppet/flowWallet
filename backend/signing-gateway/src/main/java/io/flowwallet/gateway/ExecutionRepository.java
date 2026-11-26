package io.flowwallet.gateway;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import io.flowwallet.gateway.Execution.Attempt;
import io.flowwallet.gateway.Execution.State;

/** Lecture et écriture des exécutions dans la base de la passerelle. */
@Component
class ExecutionRepository {

    private final JdbcClient jdbc;
    private final Clock clock;

    ExecutionRepository(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    Optional<Execution> find(String intentHash) {
        List<Attempt> attempts = jdbc.sql("""
                        select attempt, max_fee, max_priority_fee, digest, signed_tx, tx_hash
                        from execution_attempt where intent_hash = ? order by attempt""")
                .param(intentHash)
                .query((row, n) -> new Attempt(
                        row.getInt("attempt"),
                        row.getBigDecimal("max_fee").toBigIntegerExact(),
                        row.getBigDecimal("max_priority_fee").toBigIntegerExact(),
                        row.getString("digest"),
                        row.getBytes("signed_tx"),
                        row.getString("tx_hash")))
                .list();
        return jdbc.sql("select * from execution where intent_hash = ?")
                .param(intentHash)
                .query((row, n) -> new Execution(
                        row.getString("intent_hash"),
                        State.valueOf(row.getString("state")),
                        row.getString("code"),
                        row.getString("account_id"),
                        row.getString("address"),
                        row.getString("key_ref"),
                        row.getString("network_id"),
                        row.getLong("chain_id"),
                        row.getString("to_address"),
                        row.getBigDecimal("value_wei").toBigIntegerExact(),
                        row.getBigDecimal("gas_limit").toBigIntegerExact(),
                        row.getBigDecimal("nonce").toBigIntegerExact(),
                        attempts,
                        row.getString("confirmed_tx_hash")))
                .optional();
    }

    /** Empreintes des intentions dont l'exécution n'est pas terminée. */
    List<String> pending() {
        return jdbc.sql("select intent_hash from execution where state in ('RESERVED', 'SIGNED', 'BROADCAST') order by created_at")
                .query(String.class)
                .list();
    }

    /** Vrai si une exécution occupe déjà ce compte sur cette chaîne. */
    boolean hasPending(String address, long chainId) {
        return jdbc.sql("select count(*) from execution where address = ? and chain_id = ? and state in ('RESERVED', 'SIGNED', 'BROADCAST')")
                .params(address, chainId)
                .query(Long.class)
                .single() > 0;
    }

    /** Prend le verrou du compte jusqu'à la fin de la transaction de base de données en cours. */
    void lockAccount(String address, long chainId) {
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(?, 0))").param(address + "@" + chainId).query(row -> { });
    }

    void insert(Execution execution, String dossier) {
        Timestamp now = Timestamp.from(clock.instant());
        jdbc.sql("""
                        insert into execution (intent_hash, state, account_id, address, key_ref, network_id, chain_id,
                            to_address, value_wei, gas_limit, nonce, dossier, created_at, updated_at)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(
                        execution.intentHash(), execution.state().name(), execution.accountId(), execution.address(),
                        execution.keyRef(), execution.networkId(), execution.chainId(), execution.toAddress(),
                        new BigDecimal(execution.valueWei()), new BigDecimal(execution.gasLimit()),
                        new BigDecimal(execution.nonce()), dossier, now, now)
                .update();
        insertAttempt(execution.intentHash(), execution.latest());
    }

    void insertAttempt(String intentHash, Attempt attempt) {
        jdbc.sql("insert into execution_attempt (intent_hash, attempt, max_fee, max_priority_fee, digest) values (?, ?, ?, ?, ?)")
                .params(intentHash, attempt.number(), new BigDecimal(attempt.maxFee()), new BigDecimal(attempt.maxPriorityFee()), attempt.digest())
                .update();
    }

    void removeAttempt(String intentHash, int attempt) {
        jdbc.sql("delete from execution_attempt where intent_hash = ? and attempt = ?").params(intentHash, attempt).update();
    }

    void recordSignature(String intentHash, int attempt, byte[] signedTx, String txHash) {
        jdbc.sql("update execution_attempt set signed_tx = ?, tx_hash = ? where intent_hash = ? and attempt = ?")
                .params(signedTx, txHash, intentHash, attempt)
                .update();
    }

    void setState(String intentHash, State state, String code) {
        jdbc.sql("update execution set state = ?, code = ?, updated_at = ? where intent_hash = ?")
                .params(state.name(), code, Timestamp.from(clock.instant()), intentHash)
                .update();
    }

    void confirm(String intentHash, State state, String code, String txHash) {
        jdbc.sql("update execution set state = ?, code = ?, confirmed_tx_hash = ?, updated_at = ? where intent_hash = ?")
                .params(state.name(), code, txHash, Timestamp.from(clock.instant()), intentHash)
                .update();
    }
}
