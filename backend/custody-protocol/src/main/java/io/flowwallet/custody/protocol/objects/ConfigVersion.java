package io.flowwallet.custody.protocol.objects;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;

import io.flowwallet.custody.protocol.KeyEntry;

/**
 * Une version de la configuration ({@code custody.config}).
 *
 * @param seq numéro d'ordre : 0 pour la version initiale
 * @param prev empreinte de la version précédente ; {@code null} pour la version initiale
 * @param adminQuorum nombre d'approbations exigé pour publier la version suivante
 * @param maxIntentLifetime durée de vie maximale d'une intention, en secondes
 */
public record ConfigVersion(
        ObjectHeader header,
        String hash,
        long seq,
        String prev,
        int adminQuorum,
        List<Person> admins,
        List<Person> users,
        List<Group> groups,
        List<Network> networks,
        List<Account> accounts,
        List<Workflow> workflows,
        long maxIntentLifetime) implements SignedObject {

    /** Type d'intention : transfert d'ETH. */
    public static final String KIND_ETH_TRANSFER = "eth.transfer";

    /** Administrateur ou utilisateur. */
    public record Person(String id, String name, List<KeyEntry> keys) {
        public Person {
            keys = List.copyOf(keys);
        }
    }

    /** Groupe d'utilisateurs. */
    public record Group(String id, String name, List<String> members) {
        public Group {
            members = List.copyOf(members);
        }
    }

    /** Réseau blockchain et ses plafonds de frais, en wei. */
    public record Network(String id, String name, long chainId, BigInteger maxFeePerGasWei, BigInteger maxPriorityFeePerGasWei) {
    }

    /** Compte : une adresse sur un réseau, et la référence de sa clé dans le HSM. */
    public record Account(String id, String name, String network, String address, String keyRef, boolean active) {
    }

    /** Étape d'un workflow : un groupe et le nombre exact de validations attendues. */
    public record Step(String group, int quorum) {
    }

    /** Workflow attaché à un compte et à un type d'intention. */
    public record Workflow(
            String id,
            String name,
            String account,
            String intentKind,
            String initiatorGroup,
            List<Step> steps,
            String senderGroup) {
        public Workflow {
            steps = List.copyOf(steps);
        }
    }

    public ConfigVersion {
        admins = List.copyOf(admins);
        users = List.copyOf(users);
        groups = List.copyOf(groups);
        networks = List.copyOf(networks);
        accounts = List.copyOf(accounts);
        workflows = List.copyOf(workflows);
    }

    public Optional<Person> admin(String id) {
        return admins.stream().filter(person -> person.id().equals(id)).findFirst();
    }

    public Optional<Person> user(String id) {
        return users.stream().filter(person -> person.id().equals(id)).findFirst();
    }

    public Optional<Group> group(String id) {
        return groups.stream().filter(group -> group.id().equals(id)).findFirst();
    }

    public Optional<Network> network(String id) {
        return networks.stream().filter(network -> network.id().equals(id)).findFirst();
    }

    public Optional<Account> account(String id) {
        return accounts.stream().filter(account -> account.id().equals(id)).findFirst();
    }

    /** Le workflow d'un compte pour un type d'intention ; sans lui, le compte n'émet rien. */
    public Optional<Workflow> workflow(String accountId, String intentKind) {
        return workflows.stream()
                .filter(workflow -> workflow.account().equals(accountId) && workflow.intentKind().equals(intentKind))
                .findFirst();
    }
}
