package io.flowwallet.gateway;

import java.io.IOException;
import java.util.Set;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import io.flowwallet.support.Tokens;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Contrôle 0, première moitié : l'appelant est authentifié et sa requête est bornée.
 *
 * <p>Le refus est la règle. Trois lectures sont publiques, parce que les deux applications
 * doivent pouvoir connaître la configuration courante sans passer par le serveur de workflows :
 * le point d'état, la version courante et la liste des versions. Tout le reste exige le jeton du
 * serveur de workflows.
 */
@Component
class AccessFilter extends OncePerRequestFilter {

    /** Taille maximale d'un corps de requête : un dossier complet tient largement dedans. */
    static final int MAX_BODY_BYTES = 4 * 1024 * 1024;

    private static final Set<String> PUBLIC_READS =
            Set.of("/gateway/v1/status", "/gateway/v1/config/head", "/gateway/v1/config-versions");

    private final GatewayProperties properties;
    private final GatewayJournal journal;

    AccessFilter(GatewayProperties properties, GatewayJournal journal) {
        this.properties = properties;
        this.journal = journal;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        boolean publicRead = "GET".equals(request.getMethod()) && PUBLIC_READS.contains(request.getRequestURI());
        if (!publicRead && !Tokens.matches(Tokens.bearer(request.getHeader(HttpHeaders.AUTHORIZATION)), properties.accessToken())) {
            journal.record("ACCES", GatewayCodes.UNAUTHORIZED, null, request.getMethod());
            refuse(response, HttpServletResponse.SC_UNAUTHORIZED, GatewayCodes.UNAUTHORIZED);
            return;
        }
        if (request.getContentLengthLong() > MAX_BODY_BYTES) {
            refuse(response, 413, "GW_REQUEST_TOO_LARGE");
            return;
        }
        chain.doFilter(request, response);
    }

    private static void refuse(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"error\":\"" + code + "\"}");
    }
}
