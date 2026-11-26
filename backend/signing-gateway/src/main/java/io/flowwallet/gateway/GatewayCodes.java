package io.flowwallet.gateway;

/**
 * Codes de refus propres à la passerelle (docs/API.md). Ceux du protocole et des règles
 * ({@code ENV_*}, {@code OBJ_*}, {@code CFG_*}, {@code TX_*}) sont dans {@code ErrorCode}.
 */
public final class GatewayCodes {

    /** Issue favorable, dans le journal. */
    public static final String OK = "OK";

    public static final String UNAUTHORIZED = "GW_UNAUTHORIZED";
    public static final String NOT_INITIALIZED = "GW_NOT_INITIALIZED";
    /** L'adresse d'un compte n'est pas celle de sa clé dans le HSM. */
    public static final String ACCOUNT_KEY_MISMATCH = "GW_ACCOUNT_KEY_MISMATCH";
    /** Aucun point d'accès n'est réglé pour ce réseau. */
    public static final String NETWORK_NOT_CONFIGURED = "GW_NETWORK_NOT_CONFIGURED";
    /** Le point d'accès n'est pas sur la chaîne que dit la configuration. */
    public static final String CHAIN_MISMATCH = "GW_CHAIN_MISMATCH";
    public static final String NODE_UNAVAILABLE = "GW_NODE_UNAVAILABLE";
    /** Les frais du moment dépassent les plafonds de la configuration. */
    public static final String FEE_ABOVE_CAP = "GW_FEE_ABOVE_CAP";
    public static final String INSUFFICIENT_BALANCE = "GW_INSUFFICIENT_BALANCE";
    /** Une exécution est déjà en cours pour ce compte. */
    public static final String EXECUTION_PENDING = "GW_EXECUTION_PENDING";
    public static final String EXECUTION_UNKNOWN = "GW_EXECUTION_UNKNOWN";
    public static final String HSM_UNAVAILABLE = "GW_HSM_UNAVAILABLE";
    public static final String HSM_KEY_UNKNOWN = "GW_HSM_KEY_UNKNOWN";
    /** La signature rendue par le HSM n'est pas celle du compte. */
    public static final String SIGNATURE_MISMATCH = "GW_SIGNATURE_MISMATCH";
    /** Le nœud a refusé la transaction. */
    public static final String BROADCAST_REFUSED = "GW_BROADCAST_REFUSED";
    /** La transaction a été minée et a échoué. */
    public static final String TRANSACTION_REVERTED = "GW_TRANSACTION_REVERTED";
    /** L'exécution n'est pas en attente de confirmation : rien à remplacer. */
    public static final String NOT_REPLACEABLE = "GW_NOT_REPLACEABLE";

    private GatewayCodes() {
    }
}
