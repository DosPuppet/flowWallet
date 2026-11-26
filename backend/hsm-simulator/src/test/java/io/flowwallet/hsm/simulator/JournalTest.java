package io.flowwallet.hsm.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.flowwallet.hsm.simulator.Journal.Event;

/** Journal du HSM : il ne fait que s'allonger, et toute retouche se voit au démarrage suivant. */
class JournalTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-26T10:00:00Z"), ZoneOffset.UTC);
    private static final String KEY = "ref-00000000000000000000000000000001";

    @TempDir
    Path dir;

    private Path file;

    @BeforeEach
    void locateFile() {
        file = dir.resolve("journal.jsonl");
    }

    private Journal open() {
        return new Journal(file, CLOCK);
    }

    private List<String> threeLines() throws Exception {
        Journal journal = open();
        journal.record(Event.KEY_CREATED, KEY, null, "04ab");
        journal.record(Event.DIGEST_SIGNED, KEY, "00".repeat(32), null);
        journal.record(Event.REFUSED_UNAUTHORIZED, null, null, "GET /hsm/v1/keys");
        return new ArrayList<>(Files.readAllLines(file));
    }

    @Test
    void eachOperationIsOneNumberedLineChainedToThePrevious() throws Exception {
        List<String> lines = threeLines();

        assertThat(lines).hasSize(3);
        assertThat(lines.get(0))
                .startsWith("{\"seq\":1,\"time\":\"2026-11-26T10:00:00Z\",\"event\":\"KEY_CREATED\"")
                .contains("\"keyRef\":\"" + KEY + "\"")
                .contains("\"prev\":\"" + "0".repeat(64) + "\"")
                .doesNotContain("digest");
        assertThat(lines.get(1)).contains("\"seq\":2").contains("\"event\":\"DIGEST_SIGNED\"").contains("\"digest\":\"" + "00".repeat(32) + "\"");
        assertThat(lines.get(2)).contains("\"seq\":3").contains("\"detail\":\"GET /hsm/v1/keys\"").doesNotContain("keyRef");
    }

    @Test
    void reopenedJournalContinuesTheChain() throws Exception {
        threeLines();

        Journal reopened = open();
        reopened.record(Event.PUBLIC_KEY_READ, KEY, null, null);

        assertThat(reopened.size()).isEqualTo(4);
        assertThat(open().size()).isEqualTo(4);
        assertThat(Files.readAllLines(file).get(3)).contains("\"seq\":4");
    }

    @Test
    void modifiedLineIsDetected() throws Exception {
        List<String> lines = threeLines();
        lines.set(1, lines.get(1).replace("DIGEST_SIGNED", "PUBLIC_KEY_READ"));
        Files.write(file, lines);

        assertThatThrownBy(this::open).isInstanceOf(IllegalStateException.class).hasMessageContaining("rompue à la ligne 3");
    }

    @Test
    void removedLineIsDetected() throws Exception {
        List<String> lines = threeLines();
        lines.remove(1);
        Files.write(file, lines);

        assertThatThrownBy(this::open).isInstanceOf(IllegalStateException.class).hasMessageContaining("ligne 2");
    }

    @Test
    void removedFirstLinesAreDetected() throws Exception {
        List<String> lines = threeLines();
        Files.write(file, lines.subList(1, 3));

        assertThatThrownBy(this::open).isInstanceOf(IllegalStateException.class).hasMessageContaining("ligne 1");
    }

    @Test
    void insertedOrUnreadableLineIsDetected() throws Exception {
        List<String> lines = threeLines();
        lines.add(1, lines.get(0));
        Files.write(file, lines);
        assertThatThrownBy(this::open).isInstanceOf(IllegalStateException.class);

        lines.set(1, "{\"seq\":2");
        Files.write(file, lines);
        assertThatThrownBy(this::open).isInstanceOf(IllegalStateException.class).hasMessageContaining("illisible");
    }

    @Test
    void operationFailsWhenTheLineCannotBeWritten() throws Exception {
        Journal journal = open();
        Files.delete(file);
        Files.createDirectory(file);

        assertThatThrownBy(() -> journal.record(Event.DIGEST_SIGNED, KEY, "00".repeat(32), null))
                .isInstanceOf(java.io.UncheckedIOException.class);
        assertThat(journal.size()).isZero();
    }
}
