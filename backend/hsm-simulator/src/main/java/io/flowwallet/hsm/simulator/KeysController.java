package io.flowwallet.hsm.simulator;

import java.io.UncheckedIOException;
import java.util.HexFormat;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.flowwallet.hsm.api.HsmException;
import io.flowwallet.hsm.simulator.Journal.Event;

/**
 * Interface HTTP du HSM simulé (docs/API.md) : trois opérations, pas une de plus.
 *
 * <p>Les octets (clé publique, condensat, signature) voyagent en hexadécimal minuscule, sans
 * préfixe.
 */
@RestController
@RequestMapping("/hsm/v1/keys")
class KeysController {

    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final HexFormat HEX = HexFormat.of();

    /** Réponse à la création d'une clé. */
    record CreatedKey(String keyRef) {
    }

    /** Clé publique d'une clé : point non compressé de 65 octets. */
    record PublicKey(String keyRef, String publicKey) {
    }

    /** Demande de signature : le condensat de 32 octets. */
    record SignRequest(String digest) {
    }

    /** Signature brute de 64 octets, {@code r || s}. */
    record Signed(String signature) {
    }

    /** Refus, avec son code. */
    record Refusal(String error) {
    }

    private final KeyVault vault;
    private final Journal journal;

    KeysController(KeyVault vault, Journal journal) {
        this.vault = vault;
        this.journal = journal;
    }

    @PostMapping
    ResponseEntity<CreatedKey> create() {
        return ResponseEntity.status(HttpStatus.CREATED).body(new CreatedKey(vault.createKey()));
    }

    @GetMapping("/{keyRef}/public")
    PublicKey publicKey(@PathVariable String keyRef) {
        return new PublicKey(keyRef, HEX.formatHex(vault.publicKey(keyRef)));
    }

    @PostMapping("/{keyRef}/sign")
    Signed sign(@PathVariable String keyRef, @RequestBody SignRequest request) {
        String digest = request.digest();
        // Un condensat mal écrit est remis tel quel au coffre, qui le refuse et le consigne.
        byte[] bytes = digest != null && DIGEST.matcher(digest).matches() ? HEX.parseHex(digest) : null;
        return new Signed(HEX.formatHex(vault.signDigest(keyRef, bytes)));
    }

    @ExceptionHandler(HsmException.class)
    ResponseEntity<Refusal> refused(HsmException refusal) {
        HttpStatus status = switch (refusal.reason()) {
            case UNAUTHORIZED -> HttpStatus.UNAUTHORIZED;
            case KEY_UNKNOWN -> HttpStatus.NOT_FOUND;
            case DIGEST_INVALID, REQUEST_INVALID -> HttpStatus.BAD_REQUEST;
            case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        return ResponseEntity.status(status).body(new Refusal(refusal.code()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Refusal> unreadable(HttpMessageNotReadableException unreadable) {
        journal.record(Event.REFUSED_REQUEST_INVALID, null, null, null);
        return ResponseEntity.badRequest().body(new Refusal("HSM_REQUEST_INVALID"));
    }

    /** Magasin ou journal en défaut : l'opération n'a pas eu lieu. */
    @ExceptionHandler({IllegalStateException.class, UncheckedIOException.class})
    ResponseEntity<Refusal> unavailable(RuntimeException failure) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new Refusal("HSM_UNAVAILABLE"));
    }
}
