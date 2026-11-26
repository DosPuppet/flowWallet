package io.flowwallet.hsm.simulator;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Journal du HSM simulé : une ligne JSON par opération, acceptée ou refusée.
 *
 * <p>Le journal ne fait que s'allonger, et chaque ligne porte l'empreinte de la précédente : on
 * ne peut ni retirer ni modifier une ligne sans casser celles qui la suivent. Il est relu en
 * entier au démarrage ; le HSM ne démarre pas sur un journal altéré.
 *
 * <p>Limite : rien ne suit la dernière ligne. La retoucher, ou couper la fin du journal, ne se
 * voit donc pas ; il y faudrait un témoin gardé hors de la machine.
 *
 * <p>Une opération n'a lieu que si sa ligne a pu être écrite. Le journal ne contient jamais ni
 * clé privée ni jeton.
 */
final class Journal {

    /** Ce que le journal consigne. */
    enum Event {
        /** Démarrage du service. */
        STARTED,
        /** Clé créée. */
        KEY_CREATED,
        /** Clé publique lue. */
        PUBLIC_KEY_READ,
        /** Condensat signé. */
        DIGEST_SIGNED,
        /** Appel sans jeton, ou avec un mauvais jeton. */
        REFUSED_UNAUTHORIZED,
        /** Référence de clé inconnue. */
        REFUSED_KEY_UNKNOWN,
        /** Condensat qui n'est pas fait de 32 octets. */
        REFUSED_DIGEST_INVALID,
        /** Requête mal formée. */
        REFUSED_REQUEST_INVALID
    }

    /**
     * Une ligne du journal.
     *
     * @param seq numéro de la ligne, à partir de 1
     * @param time instant, au format ISO 8601
     * @param event ce qui s'est passé
     * @param keyRef référence de la clé concernée, s'il y en a une
     * @param digest condensat signé, en hexadécimal, pour une signature
     * @param detail précision : clé publique créée, méthode et chemin d'un appel refusé…
     * @param prev SHA-256 de la ligne précédente ; 64 zéros pour la première
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Entry(long seq, String time, Event event, String keyRef, String digest, String detail, String prev) {
    }

    private static final String GENESIS = "0".repeat(64);

    private final Path file;
    private final Clock clock;
    private final JsonMapper json =
            JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();
    private long lastSeq;
    private String lastHash = GENESIS;

    /**
     * Ouvre le journal, ou le crée ; s'il existe, vérifie toute sa chaîne.
     *
     * @throws IllegalStateException si une ligne est illisible ou si la chaîne est rompue
     */
    Journal(Path file, Clock clock) {
        this.file = file;
        this.clock = clock;
        try {
            EncryptedKeyStore.prepareDirectory(file.getParent());
            if (Files.exists(file)) {
                verify(Files.readAllLines(file, StandardCharsets.UTF_8));
            } else {
                Files.createFile(file);
            }
            EncryptedKeyStore.restrictToOwner(file);
        } catch (IOException e) {
            throw new UncheckedIOException("journal inaccessible : " + file, e);
        }
    }

    private void verify(List<String> lines) {
        for (String line : lines) {
            Entry entry;
            try {
                entry = json.readValue(line, Entry.class);
            } catch (JacksonException e) {
                throw new IllegalStateException("journal altéré : ligne " + (lastSeq + 1) + " illisible", e);
            }
            if (entry.seq() != lastSeq + 1 || !lastHash.equals(entry.prev())) {
                throw new IllegalStateException("journal altéré : la chaîne est rompue à la ligne " + (lastSeq + 1));
            }
            lastSeq = entry.seq();
            lastHash = sha256Hex(line);
        }
    }

    /**
     * Ajoute une ligne et la force sur le disque.
     *
     * @throws UncheckedIOException si la ligne n'a pas pu être écrite : l'opération ne doit alors pas avoir lieu
     */
    synchronized void record(Event event, String keyRef, String digest, String detail) {
        Entry entry = new Entry(lastSeq + 1, clock.instant().toString(), event, keyRef, digest, detail, lastHash);
        String line = json.writeValueAsString(entry);
        try {
            Files.writeString(
                    file, line + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND, StandardOpenOption.SYNC);
        } catch (IOException e) {
            throw new UncheckedIOException("écriture du journal impossible : " + file, e);
        }
        lastSeq = entry.seq();
        lastHash = sha256Hex(line);
    }

    /** Nombre de lignes du journal. */
    synchronized long size() {
        return lastSeq;
    }

    private static String sha256Hex(String line) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(line.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
