package io.flowwallet.custody.rules;

import java.util.List;

import io.flowwallet.custody.protocol.Envelope;
import io.flowwallet.custody.protocol.EnvelopeCodec;
import io.flowwallet.custody.protocol.EnvelopeVerifier;
import io.flowwallet.custody.protocol.ErrorCode;
import io.flowwallet.custody.protocol.KeyEntry;
import io.flowwallet.custody.protocol.ProtocolException;
import io.flowwallet.custody.protocol.objects.ObjectReader;
import io.flowwallet.custody.protocol.objects.SignedObject;

/** Lecture d'un objet signé d'un type attendu, puis vérification de ses signatures. */
final class SignedObjects {

    private SignedObjects() {
    }

    /**
     * Enveloppe lue et objet dont la forme est contrôlée ; les signatures restent à vérifier.
     */
    record Opened<T extends SignedObject>(Envelope envelope, T object) {

        /** Vérifie que toutes les clés du signataire, et elles seules, ont signé. */
        void verifySignatures(List<KeyEntry> signerKeys) throws ProtocolException {
            EnvelopeVerifier.verify(envelope, signerKeys, null);
        }
    }

    /**
     * Lit une enveloppe, exige un type et contrôle la forme de l'objet.
     *
     * <p>Le type est contrôlé avant la forme : une connexion présentée comme validation est
     * refusée pour son type, pas pour ses champs.
     */
    static <T extends SignedObject> Opened<T> open(byte[] data, String typ, Class<T> type) throws ProtocolException {
        Envelope envelope = EnvelopeCodec.parse(data);
        if (!typ.equals(envelope.typ())) {
            throw new ProtocolException(ErrorCode.ENV_TYPE_UNEXPECTED, envelope.typ());
        }
        return new Opened<>(envelope, ObjectReader.read(envelope, type));
    }
}
