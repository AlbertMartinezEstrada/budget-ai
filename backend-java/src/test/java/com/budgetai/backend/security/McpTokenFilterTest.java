package com.budgetai.backend.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Qui entra al servidor MCP. */
class McpTokenFilterTest {

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private static boolean letsIn(String configured, String authorization) throws Exception {
        SecurityContextHolder.clearContext();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
        if (authorization != null) request.addHeader("Authorization", authorization);
        new McpTokenFilter(configured).doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
        return SecurityContextHolder.getContext().getAuthentication() != null;
    }

    @Test
    @DisplayName("Només hi entra el token configurat")
    void onlyTheConfiguredToken() throws Exception {
        String configured = UUID.randomUUID().toString();
        assertThat(letsIn(configured, "Bearer " + configured)).isTrue();
        assertThat(letsIn(configured, "Bearer " + configured + "x")).isFalse();
        assertThat(letsIn(configured, configured)).isFalse();
        assertThat(letsIn(configured, null)).isFalse();
    }

    @Test
    @DisplayName("Sense MCP_TOKEN no hi entra ningú, ni amb un token buit")
    void closedWithoutToken() throws Exception {
        assertThat(letsIn("", "Bearer ")).isFalse();
        assertThat(letsIn(null, "Bearer null")).isFalse();
    }

    @Test
    @DisplayName("Un token curt no deixa arrencar")
    void shortTokenIsRejected() {
        assertThatThrownBy(() -> new McpTokenFilter("curt")).hasMessageContaining("MCP_TOKEN");
    }
}
