package io.flowwallet.hsm.simulator;

/** Secrets des tests : publics, ils ne protègent rien. */
final class TestSecrets {

    static final String ACCESS_TOKEN = "jeton-de-test-0123456789abcdef-0123456789";
    static final String MASTER_KEY = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f";
    static final String OTHER_MASTER_KEY = "ff0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f";

    private TestSecrets() {
    }
}
