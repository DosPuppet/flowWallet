package io.flowwallet.hsm.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;

/** Le service ne démarre pas sans ses deux secrets, et ne les affiche jamais. */
class HsmPropertiesTest {

    @Test
    void missingOrShortAccessTokenIsRefused() {
        assertThatThrownBy(() -> new HsmProperties(null, TestSecrets.MASTER_KEY, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("HSM_ACCESS_TOKEN");
        assertThatThrownBy(() -> new HsmProperties("trop-court", TestSecrets.MASTER_KEY, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("HSM_ACCESS_TOKEN");
    }

    @Test
    void missingOrMalformedMasterKeyIsRefused() {
        assertThatThrownBy(() -> new HsmProperties(TestSecrets.ACCESS_TOKEN, null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("HSM_MASTER_KEY");
        assertThatThrownBy(() -> new HsmProperties(TestSecrets.ACCESS_TOKEN, "00".repeat(31), null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("HSM_MASTER_KEY");
        assertThatThrownBy(() -> new HsmProperties(TestSecrets.ACCESS_TOKEN, "zz".repeat(32), null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("HSM_MASTER_KEY");
    }

    @Test
    void dataDirectoryDefaultsToVarHsm() {
        HsmProperties properties = new HsmProperties(TestSecrets.ACCESS_TOKEN, TestSecrets.MASTER_KEY, null);

        assertThat(properties.dataDir()).isEqualTo(Path.of("var", "hsm"));
        assertThat(properties.masterKeyBytes()).hasSize(32);
    }

    @Test
    void secretsAreNeverPrinted() {
        HsmProperties properties = new HsmProperties(TestSecrets.ACCESS_TOKEN, TestSecrets.MASTER_KEY, Path.of("x"));

        assertThat(properties.toString()).doesNotContain(TestSecrets.ACCESS_TOKEN).doesNotContain(TestSecrets.MASTER_KEY);
    }
}
