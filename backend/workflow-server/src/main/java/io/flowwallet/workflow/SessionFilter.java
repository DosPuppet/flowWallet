package io.flowwallet.workflow;

import java.io.IOException;
import java.util.Optional;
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
 * Exige une session sur tout ce qui n'est pas explicitement ouvert.
 *
 * <p>Sont ouverts sans session : le point d'état, l'état de l'initialisation, la demande de défi,
 * la connexion, et le dépôt d'une demande d'enrôlement (celui qui s'enrôle n'a pas encore de
 * clé inscrite). L'initialisation et la lecture des demandes d'enrôlement se contrôlent dans
 * leurs propres traitements, qui acceptent le code d'initialisation tant qu'aucune configuration
 * n'existe.
 */
@Component
class SessionFilter extends OncePerRequestFilter {

    /** Taille maximale d'un corps de requête. */
    static final int MAX_BODY_BYTES = 4 * 1024 * 1024;

    private static final Set<String> OPEN = Set.of(
            "GET /api/status",
            "GET /api/bootstrap",
            "POST /api/bootstrap",
            "POST /api/auth/challenge",
            "POST /api/auth/login",
            "POST /api/enrolments",
            "GET /api/enrolments");

    private final Sessions sessions;
    private final AuditLog audit;

    SessionFilter(Sessions sessions, AuditLog audit) {
        this.sessions = sessions;
        this.audit = audit;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if ("OPTIONS".equals(request.getMethod())) {
            // Requête préalable du navigateur (CORS) : elle ne porte ni session ni donnée.
            chain.doFilter(request, response);
            return;
        }
        if (request.getContentLengthLong() > MAX_BODY_BYTES) {
            refuse(response, 413, "API_REQUEST_TOO_LARGE");
            return;
        }
        Optional<Caller> caller = sessions.resolve(Tokens.bearer(request.getHeader(HttpHeaders.AUTHORIZATION)));
        caller.ifPresent(value -> request.setAttribute(Caller.ATTRIBUTE, value));
        if (caller.isEmpty() && !OPEN.contains(request.getMethod() + " " + request.getRequestURI())) {
            audit.record(null, "ACCES", "API_UNAUTHORIZED", null, request.getMethod());
            refuse(response, HttpServletResponse.SC_UNAUTHORIZED, "API_UNAUTHORIZED");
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
