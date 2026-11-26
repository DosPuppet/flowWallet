package io.flowwallet.custody.rules;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.flowwallet.custody.protocol.Base64Url;
import io.flowwallet.custody.protocol.ErrorCode;
import io.flowwallet.custody.protocol.Es256;
import io.flowwallet.custody.protocol.KeyEntry;
import io.flowwallet.custody.protocol.ProtocolException;
import io.flowwallet.custody.protocol.objects.ConfigVersion;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Account;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Group;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Network;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Person;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Step;
import io.flowwallet.custody.protocol.objects.ConfigVersion.Workflow;

/**
 * Règles de publication : ce qu'une version de configuration doit respecter par elle-même,
 * indépendamment de la version qui la précède (docs/PROTOCOL.md, section 7.1, règle 5).
 */
public final class ConfigRules {

    private ConfigRules() {
    }

    /**
     * Contrôle le contenu d'une version.
     *
     * @throws ProtocolException avec le code {@code CFG_*} de la première règle enfreinte
     */
    public static void check(ConfigVersion config) throws ProtocolException {
        checkIdentifiers(config);
        checkKeys(config);
        if (config.adminQuorum() > config.admins().size()) {
            // Sinon la version suivante ne pourrait jamais être approuvée.
            throw new ProtocolException(ErrorCode.CFG_ADMIN_QUORUM);
        }
        checkGroups(config);
        for (Network network : config.networks()) {
            if (network.maxPriorityFeePerGasWei().compareTo(network.maxFeePerGasWei()) > 0) {
                throw new ProtocolException(ErrorCode.CFG_FEE_CAPS, network.id());
            }
        }
        checkAccounts(config);
        checkWorkflows(config);
    }

    private static void unique(List<String> ids, String kind) throws ProtocolException {
        Set<String> seen = new HashSet<>();
        for (String id : ids) {
            if (!seen.add(id)) {
                throw new ProtocolException(ErrorCode.CFG_DUPLICATE_ID, kind + " " + id);
            }
        }
    }

    private static void checkIdentifiers(ConfigVersion config) throws ProtocolException {
        // Administrateurs et utilisateurs partagent un même espace de noms : « signer » désigne
        // une personne sans dire son rôle.
        List<String> persons = new ArrayList<>();
        config.admins().forEach(person -> persons.add(person.id()));
        config.users().forEach(person -> persons.add(person.id()));
        unique(persons, "personne");
        unique(config.groups().stream().map(Group::id).toList(), "groupe");
        unique(config.networks().stream().map(Network::id).toList(), "réseau");
        unique(config.accounts().stream().map(Account::id).toList(), "compte");
        unique(config.workflows().stream().map(Workflow::id).toList(), "workflow");
    }

    private static void checkKeys(ConfigVersion config) throws ProtocolException {
        List<Person> persons = new ArrayList<>(config.admins());
        persons.addAll(config.users());
        Map<String, String> ownerOfKey = new HashMap<>();
        for (Person person : persons) {
            Set<String> own = new HashSet<>();
            for (KeyEntry key : person.keys()) {
                try {
                    Es256.publicKey(Base64Url.decode(key.pub()));
                } catch (IllegalArgumentException e) {
                    throw new ProtocolException(ErrorCode.CFG_KEY_INVALID, person.id(), e);
                }
                if (!own.add(key.pub())) {
                    throw new ProtocolException(ErrorCode.CFG_KEY_REPEATED, person.id());
                }
                String other = ownerOfKey.putIfAbsent(key.pub(), person.id());
                if (other != null) {
                    throw new ProtocolException(ErrorCode.CFG_KEY_SHARED, other + " et " + person.id());
                }
            }
        }
    }

    private static void checkGroups(ConfigVersion config) throws ProtocolException {
        for (Group group : config.groups()) {
            for (String member : group.members()) {
                if (config.admin(member).isPresent()) {
                    // Celui qui approuve les règles ne doit pas être celui qui les applique.
                    throw new ProtocolException(ErrorCode.CFG_ADMIN_IN_GROUP, member + " dans " + group.id());
                }
                if (config.user(member).isEmpty()) {
                    throw new ProtocolException(ErrorCode.CFG_UNKNOWN_REFERENCE, "membre " + member + " de " + group.id());
                }
            }
        }
    }

    private static void checkAccounts(ConfigVersion config) throws ProtocolException {
        Set<String> addresses = new HashSet<>();
        Set<String> keyRefs = new HashSet<>();
        for (Account account : config.accounts()) {
            if (config.network(account.network()).isEmpty()) {
                throw new ProtocolException(ErrorCode.CFG_UNKNOWN_REFERENCE, "réseau " + account.network());
            }
            // Deux comptes sur la même clé auraient deux workflows pour les mêmes fonds.
            if (!addresses.add(account.network() + " " + account.address()) || !keyRefs.add(account.keyRef())) {
                throw new ProtocolException(ErrorCode.CFG_ACCOUNT_DUPLICATE, account.id());
            }
        }
    }

    private static void checkWorkflows(ConfigVersion config) throws ProtocolException {
        Set<String> targets = new HashSet<>();
        for (Workflow workflow : config.workflows()) {
            if (config.account(workflow.account()).isEmpty()) {
                throw new ProtocolException(ErrorCode.CFG_UNKNOWN_REFERENCE, "compte " + workflow.account());
            }
            List<String> groups = new ArrayList<>();
            groups.add(workflow.initiatorGroup());
            workflow.steps().forEach(step -> groups.add(step.group()));
            groups.add(workflow.senderGroup());
            for (String group : groups) {
                if (config.group(group).isEmpty()) {
                    throw new ProtocolException(ErrorCode.CFG_UNKNOWN_REFERENCE, "groupe " + group);
                }
            }
            if (!targets.add(workflow.account() + " " + workflow.intentKind())) {
                throw new ProtocolException(ErrorCode.CFG_WORKFLOW_DUPLICATE, workflow.id());
            }
            if (!isSatisfiable(config, workflow)) {
                throw new ProtocolException(ErrorCode.CFG_WORKFLOW_UNSATISFIABLE, workflow.id());
            }
        }
    }

    /**
     * Vrai si le workflow peut être déroulé par des personnes toutes distinctes : un créateur,
     * le quorum de chaque étape, un expéditeur.
     *
     * <p>Les groupes peuvent se recouvrir : il ne suffit pas de compter leurs membres. On cherche
     * donc une affectation d'une personne différente à chaque rôle (couplage dans un graphe
     * biparti, par chemins augmentants).
     */
    static boolean isSatisfiable(ConfigVersion config, Workflow workflow) {
        // Un rôle = un groupe dans lequel il faut trouver une personne de plus.
        List<List<String>> roles = new ArrayList<>();
        roles.add(members(config, workflow.initiatorGroup()));
        for (Step step : workflow.steps()) {
            List<String> members = members(config, step.group());
            if (step.quorum() > members.size()) {
                return false;
            }
            for (int i = 0; i < step.quorum(); i++) {
                roles.add(members);
            }
        }
        roles.add(members(config, workflow.senderGroup()));

        Map<String, Integer> roleOfPerson = new HashMap<>();
        for (int role = 0; role < roles.size(); role++) {
            if (!assign(role, roles, roleOfPerson, new HashSet<>())) {
                return false;
            }
        }
        return true;
    }

    private static List<String> members(ConfigVersion config, String groupId) {
        return config.group(groupId).map(Group::members).orElse(List.of());
    }

    /** Cherche une personne pour un rôle, quitte à déplacer une personne déjà affectée. */
    private static boolean assign(int role, List<List<String>> roles, Map<String, Integer> roleOfPerson, Set<String> visited) {
        for (String person : roles.get(role)) {
            if (!visited.add(person)) {
                continue;
            }
            Integer current = roleOfPerson.get(person);
            if (current == null || assign(current, roles, roleOfPerson, visited)) {
                roleOfPerson.put(person, role);
                return true;
            }
        }
        return false;
    }
}
