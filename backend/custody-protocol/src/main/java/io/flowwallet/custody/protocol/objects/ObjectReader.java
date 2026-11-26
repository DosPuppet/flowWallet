package io.flowwallet.custody.protocol.objects;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import io.flowwallet.custody.protocol.Base64Url;
import io.flowwallet.custody.protocol.Envelope;
import io.flowwallet.custody.protocol.ErrorCode;
import io.flowwallet.custody.protocol.KeyEntry;
import io.flowwallet.custody.protocol.ProtocolException;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Account;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Group;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Network;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Person;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Step;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Workflow;
import io.flowwallet.custody.protocol.objects.Intent.EthTransfer;
import io.flowwallet.custody.protocol.objects.Validation.Decision;

/**
 * Lit l'objet que porte une enveloppe et contrôle sa forme (docs/PROTOCOL.md, section 6).
 *
 * <p>Les bornes sont celles des schémas de {@code protocol/schemas/}. Cette lecture ne vérifie
 * aucune signature et ne consulte aucune configuration.
 */
public final class ObjectReader {

    /** Nombre maximal d'étapes d'un workflow. */
    public static final int MAX_STEPS = 10;

    private static final int MAX_NAME = 100;
    private static final int MAX_COMMENT = 500;
    private static final int MAX_KEYS = 4;
    private static final int MAX_HASHES = 50;
    private static final Pattern PUBLIC_KEY = Pattern.compile("B[A-Za-z0-9_-]{86}");

    private ObjectReader() {
    }

    /**
     * Lit l'objet d'une enveloppe.
     *
     * @throws ProtocolException {@code OBJ_UNKNOWN_TYPE}, {@code OBJ_MISSING_FIELD},
     *     {@code OBJ_FIELD_FORMAT} ou {@code OBJ_UNKNOWN_FIELD}
     */
    public static SignedObject read(Envelope envelope) throws ProtocolException {
        Fields fields = new Fields(envelope.payload(), "");
        // Champs communs : déjà contrôlés à la lecture de l'enveloppe.
        for (String name : List.of("typ", "v", "id", "signer", "iat")) {
            fields.skip(name);
        }
        ObjectHeader header = new ObjectHeader(
                envelope.typ(), envelope.payload().string("id"), envelope.signer(), envelope.payload().integer("iat"));
        String hash = envelope.contentHash();

        SignedObject object = switch (header.typ()) {
            case "custody.config" -> config(header, hash, fields);
            case "custody.config-approval" -> new ConfigApproval(
                    header, hash, fields.string("config", Fields.HASH), fields.integer("seq", 1, Long.MAX_VALUE));
            case "custody.enrolment" -> new Enrolment(header, hash, fields.text("invitation", 1, MAX_NAME), keys(fields));
            case "custody.login" -> new Login(
                    header, hash, fields.text("aud", 1, 200), challenge(fields), fields.timestamp("exp"));
            case "custody.intent" -> intent(header, hash, fields);
            case "custody.validation" -> new Validation(
                    header,
                    hash,
                    fields.string("intent", Fields.HASH),
                    (int) fields.integer("step", 1, MAX_STEPS),
                    fields.oneOf("decision", "approve", "reject").equals("approve") ? Decision.APPROVE : Decision.REJECT,
                    fields.sortedHashes("prev", 0, MAX_HASHES),
                    fields.optionalText("comment", MAX_COMMENT));
            case "custody.send-order" -> new SendOrder(
                    header,
                    hash,
                    fields.string("intent", Fields.HASH),
                    fields.sortedHashes("validations", 1, MAX_HASHES),
                    fields.timestamp("exp"));
            case "custody.cancellation" -> new Cancellation(
                    header, hash, fields.string("intent", Fields.HASH), fields.optionalText("comment", MAX_COMMENT));
            default -> throw new ProtocolException(ErrorCode.OBJ_UNKNOWN_TYPE, header.typ());
        };
        fields.done();
        return object;
    }

    /**
     * Lit l'objet d'une enveloppe et exige un type.
     *
     * @throws ProtocolException {@code ENV_TYPE_UNEXPECTED} si l'objet est d'un autre type
     */
    public static <T extends SignedObject> T read(Envelope envelope, Class<T> expected) throws ProtocolException {
        SignedObject object = read(envelope);
        if (!expected.isInstance(object)) {
            throw new ProtocolException(ErrorCode.ENV_TYPE_UNEXPECTED, envelope.typ());
        }
        return expected.cast(object);
    }

    private static String challenge(Fields fields) throws ProtocolException {
        String challenge = fields.string("challenge", Fields.BASE64URL);
        if (challenge.length() > 86) {
            throw fields.format("challenge");
        }
        return challenge;
    }

    private static List<KeyEntry> keys(Fields fields) throws ProtocolException {
        List<KeyEntry> keys = new ArrayList<>();
        for (Fields key : fields.objects("keys", 1, MAX_KEYS)) {
            String alg = key.oneOf("alg", "ES256");
            String pub = key.string("pub", PUBLIC_KEY);
            try {
                Base64Url.decode(pub);
            } catch (IllegalArgumentException e) {
                throw key.format("pub");
            }
            key.done();
            keys.add(new KeyEntry(alg, pub));
        }
        return keys;
    }

    private static List<Person> persons(Fields fields, String name, int minItems, int maxItems) throws ProtocolException {
        List<Person> persons = new ArrayList<>();
        for (Fields person : fields.objects(name, minItems, maxItems)) {
            persons.add(new Person(
                    person.string("id", Fields.ENTITY_ID), person.text("name", 1, MAX_NAME), keys(person)));
            person.done();
        }
        return persons;
    }

    private static ConfigVersion config(ObjectHeader header, String hash, Fields fields) throws ProtocolException {
        long seq = fields.integer("seq", 0, Long.MAX_VALUE);
        String prev = fields.hashOrNull("prev");
        int adminQuorum = (int) fields.integer("adminQuorum", 1, Integer.MAX_VALUE);
        List<Person> admins = persons(fields, "admins", 1, 50);
        List<Person> users = persons(fields, "users", 0, 1000);

        List<Group> groups = new ArrayList<>();
        for (Fields group : fields.objects("groups", 0, 200)) {
            groups.add(new Group(
                    group.string("id", Fields.ENTITY_ID),
                    group.text("name", 1, MAX_NAME),
                    group.distinctStrings("members", Fields.ENTITY_ID, 0, 1000)));
            group.done();
        }

        List<Network> networks = new ArrayList<>();
        for (Fields network : fields.objects("networks", 0, 20)) {
            networks.add(new Network(
                    network.string("id", Fields.ENTITY_ID),
                    network.text("name", 1, MAX_NAME),
                    network.integer("chainId", 1, Long.MAX_VALUE),
                    network.decimal("maxFeePerGasWei", Fields.DECIMAL),
                    network.decimal("maxPriorityFeePerGasWei", Fields.DECIMAL)));
            network.done();
        }

        List<Account> accounts = new ArrayList<>();
        for (Fields account : fields.objects("accounts", 0, 200)) {
            accounts.add(new Account(
                    account.string("id", Fields.ENTITY_ID),
                    account.text("name", 1, MAX_NAME),
                    account.string("network", Fields.ENTITY_ID),
                    account.string("address", Fields.ADDRESS),
                    account.text("keyRef", 1, MAX_NAME),
                    account.bool("active")));
            account.done();
        }

        List<Workflow> workflows = new ArrayList<>();
        for (Fields workflow : fields.objects("workflows", 0, 200)) {
            String id = workflow.string("id", Fields.ENTITY_ID);
            String name = workflow.text("name", 1, MAX_NAME);
            String account = workflow.string("account", Fields.ENTITY_ID);
            String intentKind = workflow.oneOf("intentKind", ConfigVersion.KIND_ETH_TRANSFER);
            String initiatorGroup = workflow.string("initiatorGroup", Fields.ENTITY_ID);
            List<Step> steps = new ArrayList<>();
            for (Fields step : workflow.objects("steps", 1, MAX_STEPS)) {
                steps.add(new Step(
                        step.string("group", Fields.ENTITY_ID), (int) step.integer("quorum", 1, Integer.MAX_VALUE)));
                step.done();
            }
            String senderGroup = workflow.string("senderGroup", Fields.ENTITY_ID);
            workflow.done();
            workflows.add(new Workflow(id, name, account, intentKind, initiatorGroup, steps, senderGroup));
        }

        long maxIntentLifetime = fields.integer("maxIntentLifetime", 60, 2_592_000);
        return new ConfigVersion(
                header, hash, seq, prev, adminQuorum, admins, users, groups, networks, accounts, workflows, maxIntentLifetime);
    }

    private static Intent intent(ObjectHeader header, String hash, Fields fields) throws ProtocolException {
        String config = fields.string("config", Fields.HASH);
        String account = fields.string("account", Fields.ENTITY_ID);
        String kind = fields.oneOf("kind", ConfigVersion.KIND_ETH_TRANSFER);
        Fields params = fields.object("params");
        EthTransfer transfer = new EthTransfer(
                params.string("network", Fields.ENTITY_ID),
                params.string("to", Fields.ADDRESS),
                params.decimal("amountWei", Fields.POSITIVE_DECIMAL));
        params.done();
        return new Intent(header, hash, config, account, kind, transfer, fields.timestamp("exp"));
    }
}
