package io.flowwallet.hsm.simulator;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Magasin de clés du HSM simulé : un fichier où chaque clé privée est chiffrée.
 *
 * <p>Chaque clé privée est chiffrée à part en AES-256-GCM sous la clé maîtresse, avec son propre
 * vecteur d'initialisation. La référence et la clé publique sont liées au chiffré : on ne peut
 * pas échanger deux entrées du fichier. Une marque de contrôle, chiffrée elle aussi, permet de
 * reconnaître une mauvaise clé maîtresse même quand le magasin est vide.
 *
 * <p>Le fichier est réécrit en entier à chaque création de clé, par un fichier temporaire
 * renommé d'un coup : une coupure ne laisse jamais un magasin à moitié écrit.
 *
 * <p>Les clés privées ne restent pas déchiffrées en mémoire : {@link #privateKey} les déchiffre
 * à la demande, et l'appelant efface le tableau après usage.
 */
final class EncryptedKeyStore {

    private static final int VERSION = 1;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final byte[] CHECK_PLAINTEXT = "flowWallet hsm keystore v1".getBytes(StandardCharsets.UTF_8);
    private static final String CHECK_AAD = "check";
    private static final HexFormat HEX = HexFormat.of();

    /** Fichier du magasin. */
    record StoreFile(int v, String check, Map<String, StoredKey> keys) {
    }

    /**
     * Une clé du magasin.
     *
     * @param createdAt date de création
     * @param publicKey clé publique, point non compressé en hexadécimal
     * @param iv vecteur d'initialisation, en hexadécimal
     * @param ciphertext clé privée chiffrée suivie de l'étiquette d'authentification, en hexadécimal
     */
    record StoredKey(String createdAt, String publicKey, String iv, String ciphertext) {
    }

    private final Path file;
    private final SecretKeySpec masterKey;
    private final SecureRandom random;
    private final JsonMapper json = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(SerializationFeature.INDENT_OUTPUT)
            .build();
    private final Map<String, StoredKey> keys = new TreeMap<>();

    /**
     * Ouvre le magasin, ou le crée s'il n'existe pas.
     *
     * @throws IllegalStateException si le fichier est illisible, altéré, ou chiffré sous une autre
     *     clé maîtresse : le HSM ne démarre pas sur un magasin douteux
     */
    EncryptedKeyStore(Path file, byte[] masterKey, SecureRandom random) {
        this.file = file;
        this.masterKey = new SecretKeySpec(masterKey, "AES");
        this.random = random;
        if (Files.exists(file)) {
            load();
        } else {
            persist();
        }
    }

    private void load() {
        StoreFile stored;
        try {
            stored = json.readValue(Files.readAllBytes(file), StoreFile.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (JacksonException e) {
            throw new IllegalStateException("magasin de clés illisible : " + file, e);
        }
        if (stored.v() != VERSION || stored.check() == null || stored.keys() == null) {
            throw new IllegalStateException("magasin de clés d'un format inconnu : " + file);
        }
        try {
            byte[] check = HEX.parseHex(stored.check());
            decrypt(Arrays.copyOfRange(check, 0, IV_BYTES), Arrays.copyOfRange(check, IV_BYTES, check.length), CHECK_AAD);
        } catch (AEADBadTagException | IllegalArgumentException e) {
            throw new IllegalStateException("la clé maîtresse ne déchiffre pas le magasin de clés " + file, e);
        }
        keys.putAll(stored.keys());
        // Chaque entrée doit se déchiffrer et redonner la clé publique qu'elle annonce.
        for (String keyRef : keys.keySet()) {
            byte[] privateKey = privateKey(keyRef);
            Arrays.fill(privateKey, (byte) 0);
        }
    }

    /** Vrai si la référence désigne une clé du magasin. */
    synchronized boolean contains(String keyRef) {
        return keys.containsKey(keyRef);
    }

    synchronized int size() {
        return keys.size();
    }

    /** Clé publique d'une clé du magasin, ou {@code null}. */
    synchronized byte[] publicKey(String keyRef) {
        StoredKey stored = keys.get(keyRef);
        return stored == null ? null : HEX.parseHex(stored.publicKey());
    }

    /**
     * Ajoute une clé et réécrit le fichier.
     *
     * @param privateKey clé privée de 32 octets ; l'appelant l'efface après l'appel
     */
    synchronized void add(String keyRef, String createdAt, byte[] privateKey) {
        if (keys.containsKey(keyRef)) {
            throw new IllegalStateException("référence de clé déjà utilisée");
        }
        String publicKey = HEX.formatHex(Secp256k1.publicKey(privateKey));
        byte[] iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        byte[] ciphertext = encrypt(iv, privateKey, keyRef + ":" + publicKey);
        keys.put(keyRef, new StoredKey(createdAt, publicKey, HEX.formatHex(iv), HEX.formatHex(ciphertext)));
        try {
            persist();
        } catch (RuntimeException e) {
            // Une clé qui n'est pas sur le disque n'existe pas.
            keys.remove(keyRef);
            throw e;
        }
    }

    /**
     * Déchiffre une clé privée. L'appelant doit effacer le tableau rendu dès qu'il a servi.
     *
     * @return la clé privée, ou {@code null} si la référence est inconnue
     * @throws IllegalStateException si l'entrée est altérée
     */
    synchronized byte[] privateKey(String keyRef) {
        StoredKey stored = keys.get(keyRef);
        if (stored == null) {
            return null;
        }
        byte[] privateKey;
        try {
            privateKey = decrypt(HEX.parseHex(stored.iv()), HEX.parseHex(stored.ciphertext()), keyRef + ":" + stored.publicKey());
        } catch (AEADBadTagException | IllegalArgumentException e) {
            throw new IllegalStateException("entrée altérée dans le magasin de clés : " + keyRef, e);
        }
        if (!HEX.formatHex(Secp256k1.publicKey(privateKey)).equals(stored.publicKey())) {
            Arrays.fill(privateKey, (byte) 0);
            throw new IllegalStateException("entrée incohérente dans le magasin de clés : " + keyRef);
        }
        return privateKey;
    }

    private void persist() {
        byte[] iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        byte[] check = encrypt(iv, CHECK_PLAINTEXT, CHECK_AAD);
        StoreFile stored = new StoreFile(VERSION, HEX.formatHex(iv) + HEX.formatHex(check), keys);
        try {
            prepareDirectory(file.getParent());
            Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(
                    temporary,
                    json.writeValueAsBytes(stored),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.SYNC);
            restrictToOwner(temporary);
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException("écriture du magasin de clés impossible : " + file, e);
        }
    }

    /** Crée le dossier de données s'il manque, et le réserve à son propriétaire. */
    static void prepareDirectory(Path directory) throws IOException {
        Files.createDirectories(directory);
        try {
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        } catch (UnsupportedOperationException e) {
            // Système de fichiers sans droits POSIX : rien à faire.
        }
    }

    /** Lecture et écriture réservées au propriétaire, là où le système de fichiers le permet. */
    static void restrictToOwner(Path path) throws IOException {
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException e) {
            // Système de fichiers sans droits POSIX : rien à faire.
        }
    }

    private byte[] encrypt(byte[] iv, byte[] plaintext, String aad) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, masterKey, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(plaintext);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("chiffrement AES-256-GCM indisponible", e);
        }
    }

    private byte[] decrypt(byte[] iv, byte[] ciphertext, String aad) throws AEADBadTagException {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, masterKey, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(ciphertext);
        } catch (AEADBadTagException e) {
            throw e;
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("entrée chiffrée mal formée", e);
        }
    }
}
