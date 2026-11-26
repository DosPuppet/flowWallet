package io.flowwallet.workflow;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import io.flowwallet.custody.protocol.ProtocolException;
import io.flowwallet.support.ApiException;

/**
 * Journal du serveur de workflows : qui a tenté quoi, et avec quelle issue.
 *
 * <p>Ce journal aide à suivre et à comprendre ; il ne fait pas autorité. Ce qui fait autorité, ce
 * sont les objets signés eux-mêmes, que le serveur garde tels qu'il les a reçus.
 */
@Component
class AuditLog {

    /** Une ligne du journal. */
    record Entry(long id, String at, String actor, String event, String code, String subject, String detail) {
    }

    /** Une opération qui peut être refusée par une règle. */
    @FunctionalInterface
    interface Action<T> {
        T run() throws ProtocolException;
    }

    private final JdbcClient jdbc;
    private final Clock clock;

    AuditLog(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    void record(String actor, String event, String code, String subject, String detail) {
        jdbc.sql("insert into audit (at, actor, event, code, subject, detail) values (?, ?, ?, ?, ?, ?)")
                .params(Timestamp.from(clock.instant()), actor, event, code, subject, detail)
                .update();
    }

    /**
     * Exécute une opération et en consigne l'issue : {@code OK}, ou le code de son refus.
     *
     * @param actor la personne connectée, s'il y en a une
     * @param event ce qui est tenté
     * @param subject empreinte ou identifiant de ce sur quoi porte l'opération
     */
    <T> T audited(String actor, String event, String subject, Action<T> action) throws ProtocolException {
        try {
            T result = action.run();
            record(actor, event, ApiCodes.OK, subject, null);
            return result;
        } catch (ProtocolException e) {
            record(actor, event, e.code().name(), subject, e.getMessage());
            throw e;
        } catch (ApiException e) {
            record(actor, event, e.code(), subject, null);
            throw e;
        }
    }

    List<Entry> entries(long afterId) {
        return jdbc.sql("select id, at, actor, event, code, subject, detail from audit where id > ? order by id limit 1000")
                .param(afterId)
                .query((row, n) -> new Entry(
                        row.getLong("id"),
                        row.getTimestamp("at").toInstant().toString(),
                        row.getString("actor"),
                        row.getString("event"),
                        row.getString("code"),
                        row.getString("subject"),
                        row.getString("detail")))
                .list();
    }
}
