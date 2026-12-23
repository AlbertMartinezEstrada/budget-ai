package com.budgetai.backend.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Un token fix a Authorization: Bearer, per al servidor MCP (MCP_TOKEN) i per
 * preguntar a l'assistent des d'una altra web (ASSISTANT_TOKEN).
 *
 * És un altre que el de la sessió, i cada un només obre la seva ruta
 * (SecurityConfig): qui el tingui pot consultar les despeses, però no entrar a
 * l'aplicació ni canviar res. Sense token configurat no hi entra ningú.
 *
 * No és un @Component: Spring Boot el posaria a totes les rutes.
 */
class BearerTokenFilter extends OncePerRequestFilter {

    static final int MIN_TOKEN_LENGTH = 32;
    private static final String BEARER = "Bearer ";

    private final byte[] token;
    private final String role;

    /**
     * @param variable la variable del .env d'on surt, per dir quina s'ha de corregir
     * @param role     el rol que dona, sense "ROLE_"
     */
    BearerTokenFilter(String token, String variable, String role) {
        this.role = role;
        String configured = token == null ? "" : token.strip();
        if (!configured.isEmpty() && configured.length() < MIN_TOKEN_LENGTH) {
            throw new IllegalStateException(variable + " ha de tenir com a mínim " + MIN_TOKEN_LENGTH
                    + " caràcters (en té " + configured.length() + "). Canvieu-lo al fitxer .env, o traieu-lo.");
        }
        this.token = configured.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (matches(request.getHeader(HttpHeaders.AUTHORIZATION))) {
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                    role.toLowerCase(Locale.ROOT), null, AuthorityUtils.createAuthorityList("ROLE_" + role)));
        }
        filterChain.doFilter(request, response);
    }

    private boolean matches(String authorization) {
        if (token.length == 0 || authorization == null
                || !authorization.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            return false;
        }
        // Temps constant: comparar lletra a lletra diria, a poc a poc, com comença.
        return MessageDigest.isEqual(token,
                authorization.substring(BEARER.length()).strip().getBytes(StandardCharsets.UTF_8));
    }
}
