package io.flowwallet.custody.protocol.objects;

/** Un objet du protocole, dont la forme a été contrôlée. */
public sealed interface SignedObject
        permits ConfigVersion, ConfigApproval, Enrolment, Login, Intent, Validation, SendOrder, Cancellation {

    /** Champs communs. */
    ObjectHeader header();

    /** Empreinte du contenu : c'est par elle que les autres objets citent celui-ci. */
    String hash();

    /** Identifiant de la personne qui signe. */
    default String signer() {
        return header().signer();
    }
}
