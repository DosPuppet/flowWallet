package io.flowwallet.workflow;

import jakarta.servlet.http.HttpServletRequest;

/**
 * La personne connectée, telle que la session la donne.
 *
 * @param personId identifiant de la personne dans la configuration
 * @param role administrateur ou utilisateur
 */
record Caller(String personId, Role role) {

    /** Rôle d'une personne dans la version courante de la configuration. */
    enum Role {
        ADMIN,
        USER
    }

    static final String ATTRIBUTE = Caller.class.getName();

    /** La personne connectée ; {@code API_UNAUTHORIZED} s'il n'y en a pas. */
    static Caller of(HttpServletRequest request) {
        if (request.getAttribute(ATTRIBUTE) instanceof Caller caller) {
            return caller;
        }
        throw ApiCodes.unauthorized();
    }

    /** La personne connectée, qui doit être administrateur. */
    static Caller admin(HttpServletRequest request) {
        return of(request).require(Role.ADMIN);
    }

    /** La personne connectée, qui doit être utilisateur. */
    static Caller user(HttpServletRequest request) {
        return of(request).require(Role.USER);
    }

    private Caller require(Role expected) {
        if (role != expected) {
            throw ApiCodes.forbidden();
        }
        return this;
    }

    /** L'objet présenté doit être signé par la personne connectée, et par elle seule. */
    void mustBe(String signer) {
        if (!personId.equals(signer)) {
            throw ApiCodes.signerMismatch();
        }
    }
}
