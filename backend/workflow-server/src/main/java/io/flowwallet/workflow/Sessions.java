package io.flowwallet.workflow;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import io.flowwallet.custody.protocol.Base64Url;
import io.flowwallet.custody.protocol.Envelope;
import io.flowwallet.custody.protocol.EnvelopeCodec;
import io.flowwallet.custody.protocol.EnvelopeVerifier;
import io.flowwallet.custody.protocol.ErrorCode;
import io.flowwallet.custody.protocol.ProtocolException;
import io.flowwallet.custody.protocol.objects.ConfigVersion;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Person;
import io.flowwallet.custody.protocol.objects.Login;
import io.flowwallet.custody.protocol.objects.ObjectReader;
import io.flowwallet.custody.rules.TransactionRules;
import io.flowwallet.support.Tokens;
import io.flowwallet.workflow.Caller.Role;

/**
 * Connexion par défi signé, et sessions.
 *
 * <p>Le serveur rend un défi aléatoire ; le navigateur le signe dans un objet
 * {@code custody.login} ; le serveur vérifie la signature avec les clés de la version courante de
 * la configuration et ouvre une session. Aucun mot de passe ne voyage : le mot de passe de la
 * personne ne sert qu'à déverrouiller sa clé, dans son navigateur.
 *
 * <p>Une session ne donne aucune autorité : elle dit seulement qui parle. Chaque acte qui compte
 * est un objet signé, que la passerelle revérifie.
 */
@Component
class Sessions {

    /** Défi rendu au navigateur. */
    record Challenge(String challenge, String aud, long expiresAt) {
    }

    /** Session ouverte. */
    record Opened(String token, String signer, String role, long expiresAt) {
    }

    private static final String LOGIN = "custody.login";

    private final JdbcClient jdbc;
    private final ChainStore chains;
    private final WorkflowProperties properties;
    private final SecureRandom random;
    private final Clock clock;

    Sessions(JdbcClient jdbc, ChainStore chains, WorkflowProperties properties, SecureRandom random, Clock clock) {
        this.jdbc = jdbc;
        this.chains = chains;
        this.properties = properties;
        this.random = random;
        this.clock = clock;
    }

    /** Tire un défi à usage unique. */
    Challenge challenge() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String challenge = Base64Url.encode(bytes);
        Instant expiresAt = clock.instant().plusSeconds(properties.challengeSeconds());
        jdbc.sql("delete from auth_challenge where expires_at < ?").param(Timestamp.from(clock.instant())).update();
        jdbc.sql("insert into auth_challenge (challenge, expires_at) values (?, ?)")
                .params(challenge, Timestamp.from(expiresAt))
                .update();
        return new Challenge(challenge, properties.publicUrl(), expiresAt.getEpochSecond());
    }

    /**
     * Ouvre une session à partir d'une réponse de connexion signée.
     *
     * @throws ProtocolException si l'objet ou sa signature est refusé
     */
    Opened login(byte[] loginEnvelope) throws ProtocolException {
        ConfigVersion head = chains.requireChain().head();
        Envelope envelope = EnvelopeCodec.parse(loginEnvelope);
        // Le type d'abord : une validation ou un ordre d'envoi ne peut pas servir de connexion.
        if (!LOGIN.equals(envelope.typ())) {
            throw new ProtocolException(ErrorCode.ENV_TYPE_UNEXPECTED, envelope.typ());
        }
        Login login = ObjectReader.read(envelope, Login.class);

        Role role;
        Person person;
        if (head.admin(login.signer()).isPresent()) {
            role = Role.ADMIN;
            person = head.admin(login.signer()).get();
        } else {
            role = Role.USER;
            person = head.user(login.signer()).orElseThrow(ApiCodes::personUnknown);
        }
        EnvelopeVerifier.verify(envelope, person.keys(), LOGIN);

        long now = clock.instant().getEpochSecond();
        if (!properties.publicUrl().equals(login.aud())) {
            throw ApiCodes.loginAudience();
        }
        if (now >= login.exp() || login.header().iat() > now + TransactionRules.CLOCK_SKEW_SECONDS) {
            throw ApiCodes.loginExpired();
        }
        // Le défi est consommé en dernier, et d'un seul geste : une réponse ne sert qu'une fois.
        int consumed = jdbc.sql("update auth_challenge set used = true where challenge = ? and used = false and expires_at > ?")
                .params(login.challenge(), Timestamp.from(clock.instant()))
                .update();
        if (consumed != 1) {
            throw ApiCodes.challengeInvalid();
        }

        String token = Tokens.random(random);
        Instant expiresAt = clock.instant().plusSeconds(60L * properties.sessionMinutes());
        jdbc.sql("insert into session (token_hash, person_id, role, expires_at) values (?, ?, ?, ?)")
                .params(Tokens.sha256Hex(token), person.id(), role.name(), Timestamp.from(expiresAt))
                .update();
        return new Opened(token, person.id(), role.name(), expiresAt.getEpochSecond());
    }

    /**
     * La personne d'une session, si le jeton est valable et si elle a toujours ce rôle dans la
     * version courante : une personne retirée de la configuration perd sa session.
     */
    Optional<Caller> resolve(String token) {
        if (token == null) {
            return Optional.empty();
        }
        Optional<Caller> caller = jdbc.sql("select person_id, role from session where token_hash = ? and expires_at > ?")
                .params(Tokens.sha256Hex(token), Timestamp.from(clock.instant()))
                .query((row, n) -> new Caller(row.getString("person_id"), Role.valueOf(row.getString("role"))))
                .optional();
        return caller.filter(this::stillThere);
    }

    private boolean stillThere(Caller caller) {
        return chains.chain()
                .map(chain -> caller.role() == Role.ADMIN
                        ? chain.head().admin(caller.personId()).isPresent()
                        : chain.head().user(caller.personId()).isPresent())
                .orElse(false);
    }

    void logout(String token) {
        jdbc.sql("delete from session where token_hash = ?").param(Tokens.sha256Hex(token)).update();
    }
}
