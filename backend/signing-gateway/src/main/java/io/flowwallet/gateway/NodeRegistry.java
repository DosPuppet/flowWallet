package io.flowwallet.gateway;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.flowwallet.chain.evm.EvmRpc;
import io.flowwallet.support.ApiException;

/** Points d'accès JSON-RPC de la passerelle, par identifiant de réseau de la configuration. */
final class NodeRegistry implements AutoCloseable {

    private final Map<String, GatewayProperties.Network> settings;
    private final Map<String, EvmRpc> nodes = new ConcurrentHashMap<>();

    NodeRegistry(Map<String, GatewayProperties.Network> settings) {
        this.settings = settings;
    }

    /**
     * Le point d'accès d'un réseau.
     *
     * @throws ApiException {@code GW_NETWORK_NOT_CONFIGURED} si aucun n'est réglé pour ce réseau
     */
    EvmRpc node(String networkId) {
        GatewayProperties.Network network = settings.get(networkId);
        if (network == null || network.rpcUrl() == null) {
            throw new ApiException(422, GatewayCodes.NETWORK_NOT_CONFIGURED);
        }
        return nodes.computeIfAbsent(networkId, id -> new EvmRpc(network.rpcUrl()));
    }

    @Override
    public void close() {
        nodes.values().forEach(EvmRpc::close);
    }
}
