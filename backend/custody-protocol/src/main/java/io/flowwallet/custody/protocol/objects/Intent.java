package io.flowwallet.custody.protocol.objects;

import java.math.BigInteger;

/**
 * Intention de transaction ({@code custody.intent}).
 *
 * @param config empreinte de la version de configuration selon laquelle l'intention est jugée
 * @param account compte émetteur
 * @param kind type d'intention
 * @param params paramètres du transfert
 * @param exp expiration
 */
public record Intent(ObjectHeader header, String hash, String config, String account, String kind, EthTransfer params, long exp)
        implements SignedObject {

    /**
     * Paramètres d'un transfert d'ETH.
     *
     * @param network réseau ; doit être celui du compte
     * @param to adresse du destinataire, en hexadécimal minuscule
     * @param amountWei montant en wei, strictement positif
     */
    public record EthTransfer(String network, String to, BigInteger amountWei) {
    }
}
