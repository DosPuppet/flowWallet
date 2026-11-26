package io.flowwallet.hsm.simulator;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import io.flowwallet.hsm.simulator.Journal.Event;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Refuse tout appel qui ne présente pas le jeton d'accès.
 *
 * <p>Le refus est la règle : seul le point d'état, qui ne dit rien des clés, est ouvert. Tout
 * autre chemin, même inconnu, exige l'en-tête {@code Authorization: Bearer <jeton>}. Le jeton
 * n'est accepté nulle part ailleurs (ni paramètre d'adresse, ni corps de requête).
 */
@Component
class AccessTokenFilter extends OncePerRequestFilter {

    static final String STATUS_PATH = "/hsm/v1/status";
    private static final String BEARER = "Bearer ";

    private final byte[] expectedTokenHash;
    private final Journal journal;

    AccessTokenFilter(HsmProperties properties, Journal journal) {
        this.expectedTokenHash = sha256(properties.accessToken());
        this.journal = journal;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        boolean isStatus = "GET".equals(request.getMethod()) && STATUS_PATH.equals(request.getRequestURI());
        if (isStatus || hasValidToken(request)) {
            chain.doFilter(request, response);
            return;
        }
        // Méthode et longueur du chemin seulement : le chemin vient d'un appelant inconnu.
        journal.record(Event.REFUSED_UNAUTHORIZED, null, null, request.getMethod() + " " + describe(request.getRequestURI()));
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"error\":\"HSM_UNAUTHORIZED\"}");
    }

    private boolean hasValidToken(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.startsWith(BEARER)) {
            return false;
        }
        // Comparaison en temps constant, sur des empreintes de même longueur.
        return MessageDigest.isEqual(sha256(header.substring(BEARER.length())), expectedTokenHash);
    }

    /** Le chemin tel quel s'il est court et sans surprise, sinon sa seule longueur. */
    private static String describe(String path) {
        return path.length() <= 80 && path.matches("[A-Za-z0-9/_.-]*") ? path : "chemin de " + path.length() + " caractères";
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
