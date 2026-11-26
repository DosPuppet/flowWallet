package io.flowwallet.workflow;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import io.flowwallet.custody.protocol.Base64Url;
import io.flowwallet.custody.protocol.Envelope;
import io.flowwallet.custody.protocol.EnvelopeCodec;
import io.flowwallet.custody.protocol.EnvelopeVerifier;
import io.flowwallet.custody.protocol.ErrorCode;
import io.flowwallet.custody.protocol.KeyEntry;
import io.flowwallet.custody.protocol.ProtocolException;
import io.flowwallet.custody.protocol.objects.Enrolment;
import io.flowwallet.custody.protocol.objects.ObjectReader;
import io.flowwallet.custody.rules.ConfigChain;
import io.flowwallet.support.ApiException;
import io.flowwallet.support.Tokens;

/**
 * Initialisation et enrôlement : comment la première configuration et les clés des personnes
 * arrivent dans le système.
 *
 * <p><b>Initialisation.</b> Tant qu'aucune configuration n'existe, celui qui détient le code
 * d'initialisation propose la version initiale, signée par l'un de ses administrateurs. Son
 * empreinte est l'ancre de confiance : elle doit être inscrite à la main dans la passerelle, qui
 * n'accepte que cette version-là. Le serveur n'est initialisé qu'une fois la passerelle d'accord.
 *
 * <p><b>Enrôlement.</b> Une personne crée sa clé dans son navigateur et dépose une demande signée
 * par cette clé, avec le code d'invitation qu'un administrateur lui a remis. La demande n'inscrit
 * rien : les administrateurs reprennent la clé dans une version de configuration, qu'ils
 * approuvent. Avant l'initialisation, le code d'invitation est le code d'initialisation.
 */
@Component
class Onboarding {

    /** État de l'initialisation. */
    record BootstrapState(String state, String anchor, String gatewayError) {
    }

    /** Demande d'enrôlement reçue. */
    record EnrolmentView(long id, String personId, List<KeyEntry> keys, List<String> keyIds, String receivedAt, String envelope) {
    }

    private static final String ENROLMENT = "custody.enrolment";

    private final JdbcClient jdbc;
    private final ChainStore chains;
    private final Gateway gateway;
    private final WorkflowProperties properties;
    private final SecureRandom random;
    private final Clock clock;

    Onboarding(JdbcClient jdbc, ChainStore chains, Gateway gateway, WorkflowProperties properties, SecureRandom random, Clock clock) {
        this.jdbc = jdbc;
        this.chains = chains;
        this.gateway = gateway;
        this.properties = properties;
        this.random = random;
        this.clock = clock;
    }

    // --- Initialisation ------------------------------------------------------------------------

    BootstrapState state() {
        Optional<ConfigChain> chain = chains.chain();
        if (chain.isPresent()) {
            return new BootstrapState("INITIALIZED", chain.get().versions().getFirst().hash(), null);
        }
        return jdbc.sql("select hash, gateway_error from bootstrap_proposal where id = 1")
                .query((row, n) -> new BootstrapState("PROPOSED", row.getString("hash"), row.getString("gateway_error")))
                .optional()
                .orElse(new BootstrapState("EMPTY", null, null));
    }

    /** Vrai si l'en-tête porte le code d'initialisation ({@code Authorization: Bootstrap <code>}). */
    boolean hasBootstrapCode(String authorizationHeader) {
        String prefix = "Bootstrap ";
        return authorizationHeader != null
                && authorizationHeader.startsWith(prefix)
                && Tokens.matches(authorizationHeader.substring(prefix.length()), properties.bootstrapCode());
    }

    /**
     * Propose la version initiale et tente de la faire accepter par la passerelle.
     *
     * <p>Peut être rappelée avec la même version tant que la passerelle n'a pas l'ancre.
     *
     * @throws ProtocolException si la version n'est pas une version initiale valable
     */
    synchronized BootstrapState bootstrap(byte[] initialEnvelope) throws ProtocolException {
        if (chains.chain().isPresent()) {
            throw ApiCodes.alreadyInitialized();
        }
        String anchor = EnvelopeCodec.parse(initialEnvelope).contentHash();
        ConfigChain.start(anchor, initialEnvelope);

        String gatewayError = null;
        try {
            gateway.publish(initialEnvelope, List.of());
        } catch (ApiException refusal) {
            gatewayError = refusal.code();
        }
        jdbc.sql("delete from bootstrap_proposal").update();
        if (gatewayError == null) {
            chains.start(initialEnvelope);
        } else {
            jdbc.sql("insert into bootstrap_proposal (id, hash, envelope, gateway_error) values (1, ?, ?, ?)")
                    .params(anchor, initialEnvelope, gatewayError)
                    .update();
        }
        return state();
    }

    // --- Enrôlement ----------------------------------------------------------------------------

    /** Crée une invitation pour une personne ; rend le code, qui n'est pas gardé en clair. */
    String invite(String personId, String createdBy) {
        if (!personId.matches("[a-z0-9][a-z0-9._-]{0,63}")) {
            throw new ApiException(400, "API_REQUEST_INVALID");
        }
        String code = Tokens.random(random);
        jdbc.sql("insert into invitation (code_hash, person_id, created_by, created_at) values (?, ?, ?, ?)")
                .params(Tokens.sha256Hex(code), personId, createdBy, Timestamp.from(clock.instant()))
                .update();
        return code;
    }

    /**
     * Reçoit une demande d'enrôlement.
     *
     * @return l'identifiant de la personne qui s'enrôle
     * @throws ProtocolException si l'objet est refusé, ou si la clé présentée n'a pas signé
     */
    String enrol(byte[] enrolmentEnvelope) throws ProtocolException {
        Envelope envelope = EnvelopeCodec.parse(enrolmentEnvelope);
        if (!ENROLMENT.equals(envelope.typ())) {
            throw new ProtocolException(ErrorCode.ENV_TYPE_UNEXPECTED, envelope.typ());
        }
        Enrolment enrolment = ObjectReader.read(envelope, Enrolment.class);
        // Preuve de possession : les clés que l'objet présente sont celles qui le signent.
        EnvelopeVerifier.verify(envelope, enrolment.keys(), ENROLMENT);

        if (chains.chain().isEmpty()) {
            if (!Tokens.matches(enrolment.invitation(), properties.bootstrapCode())) {
                throw ApiCodes.invitationInvalid();
            }
        } else {
            int used = jdbc.sql("update invitation set used_at = ? where code_hash = ? and person_id = ? and used_at is null")
                    .params(Timestamp.from(clock.instant()), Tokens.sha256Hex(enrolment.invitation()), enrolment.signer())
                    .update();
            if (used != 1) {
                throw ApiCodes.invitationInvalid();
            }
        }
        jdbc.sql("insert into enrolment (person_id, envelope, received_at) values (?, ?, ?)")
                .params(enrolment.signer(), enrolmentEnvelope, Timestamp.from(clock.instant()))
                .update();
        return enrolment.signer();
    }

    /** Les demandes reçues, de la plus récente à la plus ancienne. */
    List<EnrolmentView> enrolments() {
        return jdbc.sql("select id, person_id, envelope, received_at from enrolment order by id desc limit 500")
                .query((row, n) -> {
                    byte[] envelope = row.getBytes("envelope");
                    List<KeyEntry> keys = keysOf(envelope);
                    return new EnrolmentView(
                            row.getLong("id"),
                            row.getString("person_id"),
                            keys,
                            keys.stream().map(KeyEntry::kid).toList(),
                            row.getTimestamp("received_at").toInstant().toString(),
                            Base64Url.encode(envelope));
                })
                .list();
    }

    private static List<KeyEntry> keysOf(byte[] envelope) {
        try {
            return ObjectReader.read(EnvelopeCodec.parse(envelope), Enrolment.class).keys();
        } catch (ProtocolException e) {
            return List.of();
        }
    }
}
