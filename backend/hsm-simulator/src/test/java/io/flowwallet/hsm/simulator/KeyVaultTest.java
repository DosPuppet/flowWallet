package io.flowwallet.hsm.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.flowwallet.hsm.api.HsmClient;
import io.flowwallet.hsm.api.HsmException;
import io.flowwallet.hsm.api.HsmException.Reason;

/** Le coffre : trois opérations, chacune consignée, et aucune qui sorte ou retire une clé. */
class KeyVaultTest {

    private static final HexFormat HEX = HexFormat.of();
    private static final byte[] DIGEST = HEX.parseHex("11".repeat(32));

    @TempDir
    Path dir;

    private KeyVault vault;

    @BeforeEach
    void openVault() {
        vault = newVault();
    }

    private KeyVault newVault() {
        SecureRandom random = new SecureRandom();
        return new KeyVault(
                new EncryptedKeyStore(dir.resolve("keystore.json"), HEX.parseHex(TestSecrets.MASTER_KEY), random),
                new Journal(dir.resolve("journal.jsonl"), Clock.systemUTC()),
                random,
                Clock.systemUTC());
    }

    private List<String> journal() throws Exception {
        return Files.readAllLines(dir.resolve("journal.jsonl"));
    }

    private static Reason reasonOf(Throwable refusal) {
        return ((HsmException) refusal).reason();
    }

    @Test
    void createdKeySignsADigestItsPublicKeyVerifies() {
        String keyRef = vault.createKey();

        byte[] publicKey = vault.publicKey(keyRef);
        byte[] signature = vault.signDigest(keyRef, DIGEST);

        assertThat(keyRef).matches("ref-[0-9a-f]{32}");
        assertThat(publicKey).hasSize(65).startsWith(0x04);
        assertThat(signature).hasSize(64);
        assertThat(Secp256k1.verify(publicKey, DIGEST, signature)).isTrue();
    }

    @Test
    void eachKeyHasItsOwnReferenceAndItsOwnSignature() {
        String first = vault.createKey();
        String second = vault.createKey();

        assertThat(first).isNotEqualTo(second);
        assertThat(vault.publicKey(first)).isNotEqualTo(vault.publicKey(second));
        assertThat(vault.signDigest(first, DIGEST)).isNotEqualTo(vault.signDigest(second, DIGEST));
    }

    @Test
    void keysAreStillThereAfterARestart() {
        String keyRef = vault.createKey();
        byte[] publicKey = vault.publicKey(keyRef);
        byte[] signature = vault.signDigest(keyRef, DIGEST);

        KeyVault restarted = newVault();

        assertThat(restarted.publicKey(keyRef)).isEqualTo(publicKey);
        assertThat(restarted.signDigest(keyRef, DIGEST)).isEqualTo(signature);
    }

    @Test
    void unknownOrMalformedReferenceIsRefused() {
        vault.createKey();

        assertThatThrownBy(() -> vault.publicKey("ref-00000000000000000000000000000000"))
                .isInstanceOf(HsmException.class).extracting(KeyVaultTest::reasonOf).isEqualTo(Reason.KEY_UNKNOWN);
        assertThatThrownBy(() -> vault.signDigest("../keystore.json", DIGEST))
                .isInstanceOf(HsmException.class).extracting(KeyVaultTest::reasonOf).isEqualTo(Reason.KEY_UNKNOWN);
        assertThatThrownBy(() -> vault.signDigest(null, DIGEST))
                .isInstanceOf(HsmException.class).extracting(KeyVaultTest::reasonOf).isEqualTo(Reason.KEY_UNKNOWN);
    }

    @Test
    void onlyA32ByteDigestIsSigned() {
        String keyRef = vault.createKey();

        for (byte[] digest : new byte[][] {new byte[31], new byte[33], new byte[0], new byte[64], null}) {
            assertThatThrownBy(() -> vault.signDigest(keyRef, digest))
                    .isInstanceOf(HsmException.class).extracting(KeyVaultTest::reasonOf).isEqualTo(Reason.DIGEST_INVALID);
        }
    }

    @Test
    void everyOperationIsJournaledWithoutAnySecret() throws Exception {
        String keyRef = vault.createKey();
        vault.publicKey(keyRef);
        vault.signDigest(keyRef, DIGEST);
        try {
            vault.signDigest(keyRef, new byte[5]);
        } catch (HsmException expected) {
            // attendu
        }
        try {
            vault.publicKey("<script>");
        } catch (HsmException expected) {
            // attendu
        }

        List<String> lines = journal();

        assertThat(lines).hasSize(6);
        assertThat(lines.get(0)).contains("\"event\":\"STARTED\"").contains("0 clé(s)");
        assertThat(lines.get(1)).contains("\"event\":\"KEY_CREATED\"").contains(keyRef).contains(HEX.formatHex(vault.publicKey(keyRef)));
        assertThat(lines.get(2)).contains("\"event\":\"PUBLIC_KEY_READ\"").contains(keyRef);
        assertThat(lines.get(3)).contains("\"event\":\"DIGEST_SIGNED\"").contains(keyRef).contains(HEX.formatHex(DIGEST));
        assertThat(lines.get(4)).contains("\"event\":\"REFUSED_DIGEST_INVALID\"").contains(keyRef);
        assertThat(lines.get(5)).contains("\"event\":\"REFUSED_KEY_UNKNOWN\"").contains("référence mal formée").doesNotContain("script");
        assertThat(String.join("\n", lines)).doesNotContain(TestSecrets.MASTER_KEY);
    }

    @Test
    void noSignatureWithoutAJournalLine() throws Exception {
        String keyRef = vault.createKey();
        Path journalFile = dir.resolve("journal.jsonl");
        Files.delete(journalFile);
        Files.createDirectory(journalFile);

        assertThatThrownBy(() -> vault.signDigest(keyRef, DIGEST)).isInstanceOf(java.io.UncheckedIOException.class);
    }

    @Test
    void contractHasThreeOperationsAndTheVaultAddsNone() {
        List<String> contract = Arrays.stream(HsmClient.class.getDeclaredMethods()).map(Method::getName).sorted().toList();
        List<String> exposed = Arrays.stream(KeyVault.class.getDeclaredMethods())
                .filter(method -> !Modifier.isPrivate(method.getModifiers()))
                .filter(method -> !method.isSynthetic())
                .map(Method::getName)
                .sorted()
                .toList();

        // Ni export, ni import, ni suppression : il n'y a tout simplement pas de méthode pour cela.
        assertThat(contract).containsExactly("createKey", "publicKey", "signDigest");
        assertThat(exposed).containsExactly("createKey", "publicKey", "signDigest");
    }
}
