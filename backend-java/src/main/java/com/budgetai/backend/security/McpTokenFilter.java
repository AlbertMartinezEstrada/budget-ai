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

/**
 * El token del servidor MCP: Authorization: Bearer amb MCP_TOKEN.
 *
 * És un altre que el de la sessió, i no serveix per a res més: qui el tingui pot
 * consultar les despeses amb les eines de McpTools, però no entrar a l'aplicació
 * ni canviar res. Sense MCP_TOKEN no hi entra ningú.
 *
 * No és un @Component: Spring Boot el posaria a totes les rutes.
 */
class McpTokenFilter extends OncePerRequestFilter {

    static final int MIN_TOKEN_LENGTH = 32;
    private static final String BEARER = "Bearer ";

    private final byte[] token;

    McpTokenFilter(String token) {
        String configured = token == null ? "" : token.strip();
        if (!configured.isEmpty() && configured.length() < MIN_TOKEN_LENGTH) {
            throw new IllegalStateException("app.mcp.token ha de tenir com a mínim " + MIN_TOKEN_LENGTH
                    + " caràcters (en té " + configured.length() + "). Definiu MCP_TOKEN al fitxer .env, o traieu-lo.");
        }
        this.token = configured.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (matches(request.getHeader(HttpHeaders.AUTHORIZATION))) {
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                    "mcp", null, AuthorityUtils.createAuthorityList("ROLE_MCP")));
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
