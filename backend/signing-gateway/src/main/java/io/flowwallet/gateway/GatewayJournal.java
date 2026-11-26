package io.flowwallet.gateway;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Journal de la passerelle (contrôle 13) : une ligne par issue, avec son code.
 *
 * <p>Tout ce qui est accepté ou refusé y figure : publication d'une version, dossier présenté,
 * étape d'une exécution, appel sans jeton.
 */
@Component
class GatewayJournal {

    /** Une ligne du journal. */
    record Entry(long id, String at, String event, String code, String subject, String detail) {
    }

    private final JdbcClient jdbc;
    private final Clock clock;

    GatewayJournal(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * Ajoute une ligne.
     *
     * @param event ce qui a été tenté
     * @param code {@code OK} ou le code du refus
     * @param subject empreinte de l'intention ou de la version concernée, s'il y en a une
     * @param detail précision libre, sans secret
     */
    void record(String event, String code, String subject, String detail) {
        jdbc.sql("insert into journal (at, event, code, subject, detail) values (?, ?, ?, ?, ?)")
                .params(Timestamp.from(clock.instant()), event, code, subject, detail)
                .update();
    }

    List<Entry> entries(long afterId) {
        return jdbc.sql("select id, at, event, code, subject, detail from journal where id > ? order by id limit 1000")
                .param(afterId)
                .query((row, n) -> new Entry(
                        row.getLong("id"),
                        row.getTimestamp("at").toInstant().toString(),
                        row.getString("event"),
                        row.getString("code"),
                        row.getString("subject"),
                        row.getString("detail")))
                .list();
    }
}
