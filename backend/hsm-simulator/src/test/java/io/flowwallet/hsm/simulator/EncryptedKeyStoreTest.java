package io.flowwallet.hsm.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.SecureRandom;
import java.util.HexFormat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Clés chiffrées au repos : ce que le fichier du magasin contient, et ce qui le fait refuser. */
class EncryptedKeyStoreTest {

    private static final HexFormat HEX = HexFormat.of();
    private static final byte[] MASTER_KEY = HEX.parseHex(TestSecrets.MASTER_KEY);
    private static final byte[] OTHER_MASTER_KEY = HEX.parseHex(TestSecrets.OTHER_MASTER_KEY);
    private static final String FIRST = "ref-00000000000000000000000000000001";
    private static final String SECOND = "ref-00000000000000000000000000000002";

    private final SecureRandom random = new SecureRandom();

    @TempDir
    Path dir;

    private Path file;

    @BeforeEach
    void locateFile() {
        file = dir.resolve("hsm").resolve("keystore.json");
    }

    private EncryptedKeyStore open(byte[] masterKey) {
        return new EncryptedKeyStore(file, masterKey, random);
    }

    private byte[] addKey(EncryptedKeyStore store, String keyRef) {
        byte[] privateKey = Secp256k1.generatePrivateKey(random);
        store.add(keyRef, "2026-11-26T10:00:00Z", privateKey);
        return privateKey;
    }

    private String content() throws Exception {
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    @Test
    void privateKeyIsNotReadableInTheFile() throws Exception {
        byte[] privateKey = addKey(open(MASTER_KEY), FIRST);

        String content = content();

        assertThat(content).doesNotContain(HEX.formatHex(privateKey));
        assertThat(content).contains(FIRST).contains(HEX.formatHex(Secp256k1.publicKey(privateKey)));
        assertThat(content).contains("\"ciphertext\"").contains("\"iv\"").contains("\"check\"");
    }

    @Test
    void keysSurviveARestart() {
        byte[] first = addKey(open(MASTER_KEY), FIRST);

        EncryptedKeyStore reopened = open(MASTER_KEY);
        byte[] second = addKey(reopened, SECOND);

        EncryptedKeyStore again = open(MASTER_KEY);
        assertThat(again.size()).isEqualTo(2);
        assertThat(again.privateKey(FIRST)).isEqualTo(first);
        assertThat(again.privateKey(SECOND)).isEqualTo(second);
        assertThat(again.publicKey(FIRST)).isEqualTo(Secp256k1.publicKey(first));
        assertThat(again.contains("ref-00000000000000000000000000000003")).isFalse();
        assertThat(again.publicKey("ref-00000000000000000000000000000003")).isNull();
        assertThat(again.privateKey("ref-00000000000000000000000000000003")).isNull();
    }

    @Test
    void anotherMasterKeyIsRefusedEvenOnAnEmptyStore() {
        open(MASTER_KEY);

        assertThatThrownBy(() -> open(OTHER_MASTER_KEY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("clé maîtresse");
    }

    @Test
    void anotherMasterKeyIsRefusedOnAStoreWithKeys() {
        addKey(open(MASTER_KEY), FIRST);

        assertThatThrownBy(() -> open(OTHER_MASTER_KEY)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void modifiedCiphertextIsRefusedAtStartup() throws Exception {
        addKey(open(MASTER_KEY), FIRST);
        String content = content();
        int at = content.indexOf("\"ciphertext\"") + 20;
        char flipped = content.charAt(at) == '0' ? '1' : '0';
        Files.writeString(file, content.substring(0, at) + flipped + content.substring(at + 1));

        assertThatThrownBy(() -> open(MASTER_KEY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("altérée");
    }

    @Test
    void entriesCannotBeSwapped() throws Exception {
        EncryptedKeyStore store = open(MASTER_KEY);
        addKey(store, FIRST);
        addKey(store, SECOND);
        // On échange les références : chaque chiffré se retrouve sous le nom de l'autre.
        String swapped = content().replace(FIRST, "TEMP").replace(SECOND, FIRST).replace("TEMP", SECOND);
        Files.writeString(file, swapped);

        assertThatThrownBy(() -> open(MASTER_KEY)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void announcedPublicKeyCannotBeReplaced() throws Exception {
        byte[] privateKey = addKey(open(MASTER_KEY), FIRST);
        String genuine = HEX.formatHex(Secp256k1.publicKey(privateKey));
        String foreign = HEX.formatHex(Secp256k1.publicKey(Secp256k1.generatePrivateKey(random)));
        Files.writeString(file, content().replace(genuine, foreign));

        assertThatThrownBy(() -> open(MASTER_KEY)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void unreadableOrForeignFileIsRefused() throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "-----BEGIN PRIVATE KEY-----");
        assertThatThrownBy(() -> open(MASTER_KEY)).isInstanceOf(IllegalStateException.class).hasMessageContaining("illisible");

        Files.writeString(file, "{\"v\":2,\"check\":\"00\",\"keys\":{}}");
        assertThatThrownBy(() -> open(MASTER_KEY)).isInstanceOf(IllegalStateException.class).hasMessageContaining("format inconnu");

        Files.writeString(file, "{\"v\":1,\"check\":\"00\",\"keys\":{},\"export\":true}");
        assertThatThrownBy(() -> open(MASTER_KEY)).isInstanceOf(IllegalStateException.class).hasMessageContaining("illisible");
    }

    @Test
    void sameReferenceIsNeverReused() {
        EncryptedKeyStore store = open(MASTER_KEY);
        byte[] first = addKey(store, FIRST);

        assertThatThrownBy(() -> addKey(store, FIRST)).isInstanceOf(IllegalStateException.class);
        assertThat(store.privateKey(FIRST)).isEqualTo(first);
    }

    @Test
    void fileIsWrittenInOnePieceAndReservedToItsOwner() throws Exception {
        addKey(open(MASTER_KEY), FIRST);

        assertThat(Files.list(file.getParent()).map(path -> path.getFileName().toString())).containsExactly("keystore.json");
        assertThat(Files.getPosixFilePermissions(file))
                .containsExactlyInAnyOrder(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
        assertThat(Files.getPosixFilePermissions(file.getParent())).containsExactlyInAnyOrder(
                PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE);
    }
}
