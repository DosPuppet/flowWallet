package io.flowwallet.chain.evm;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Nœud Ethereum local (anvil, de Foundry) lancé pour la durée d'un test.
 *
 * <p>anvil doit être dans le PATH : {@code source ./env.sh} à la racine du dépôt.
 */
final class AnvilNode implements AutoCloseable {

    private final Process process;
    private final String url;
    private final HttpClient http = HttpClient.newHttpClient();

    AnvilNode() throws IOException, InterruptedException {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        try {
            process = new ProcessBuilder("anvil", "--port", String.valueOf(port), "--silent")
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
        } catch (IOException e) {
            throw new IOException("anvil introuvable : lancer « source ./env.sh » avant la construction", e);
        }
        url = "http://127.0.0.1:" + port;
        waitUntilReady();
    }

    String url() {
        return url;
    }

    private void waitUntilReady() throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (System.nanoTime() < deadline) {
            try {
                if (call("eth_chainId", "[]").contains("\"result\"")) {
                    return;
                }
            } catch (IOException e) {
                // le nœud n'écoute pas encore
            }
            if (!process.isAlive()) {
                break;
            }
            Thread.sleep(100);
        }
        close();
        throw new IllegalStateException("anvil n'a pas démarré sur " + url);
    }

    /** Appel JSON-RPC direct, pour les méthodes propres à anvil. */
    String call(String method, String params) throws IOException, InterruptedException {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":" + params + "}";
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString()).body();
    }

    /** Alimente un compte : le nœud local n'a ni robinet ni besoin d'Internet. */
    void setBalance(String address, String weiHex) throws IOException, InterruptedException {
        String response = call("anvil_setBalance", "[\"" + address + "\",\"" + weiHex + "\"]");
        if (response.contains("\"error\"")) {
            throw new IllegalStateException("anvil_setBalance refusé : " + response);
        }
    }

    @Override
    public void close() {
        process.destroy();
    }
}
