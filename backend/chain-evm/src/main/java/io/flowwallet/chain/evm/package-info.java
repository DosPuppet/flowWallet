/**
 * Couche Ethereum : construction d'une transaction EIP-1559, assemblage d'une signature
 * produite ailleurs (HSM), accès JSON-RPC au nœud.
 *
 * <p>C'est le seul module du backend qui dépend de web3j. Seule la passerelle de signature
 * l'utilise.
 */
package io.flowwallet.chain.evm;
