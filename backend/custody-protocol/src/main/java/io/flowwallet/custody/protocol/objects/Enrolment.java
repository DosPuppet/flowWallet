package io.flowwallet.custody.protocol.objects;

import java.util.List;

import io.flowwallet.custody.protocol.KeyEntry;

/**
 * Demande d'enrôlement ({@code custody.enrolment}) ; format provisoire jusqu'au lot 4.
 *
 * @param invitation code d'invitation remis par un administrateur
 * @param keys clés présentées ; ce sont elles qui signent l'objet
 */
public record Enrolment(ObjectHeader header, String hash, String invitation, List<KeyEntry> keys) implements SignedObject {
    public Enrolment {
        keys = List.copyOf(keys);
    }
}
