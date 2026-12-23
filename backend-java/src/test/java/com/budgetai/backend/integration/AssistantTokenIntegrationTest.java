package com.budgetai.backend.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Preguntar a l'assistent des d'una altra web: el token només obre això. */
@AutoConfigureMockMvc
class AssistantTokenIntegrationTest extends AbstractIntegrationTest {

    /** Generat: un literal aquí semblaria un token de debò. */
    private static final String ACCESS = UUID.randomUUID().toString();
    private static final String LIFERAY = "http://localhost:8080";

    @DynamicPropertySource
    static void assistantToken(DynamicPropertyRegistry registry) {
        registry.add("app.assistant.token", () -> ACCESS);
        registry.add("app.assistant.allowed-origins", () -> LIFERAY);
    }

    @Autowired private MockMvc mockMvc;

    private static MockHttpServletRequestBuilder question(String path) {
        return post(path).contentType(MediaType.APPLICATION_JSON).content("{\"pregunta\":\"Quant he gastat?\"}");
    }

    @Test
    @DisplayName("Amb el token es pot preguntar; sense, o amb un altre, 401")
    void theTokenOpensTheAssistant() throws Exception {
        // El 503 vol dir que ha entrat: als tests no hi ha clau de Gemini.
        mockMvc.perform(question("/asistente").header("Authorization", "Bearer " + ACCESS))
                .andExpect(status().isServiceUnavailable());
        mockMvc.perform(question("/asistente")).andExpect(status().isUnauthorized());
        mockMvc.perform(question("/asistente").header("Authorization", "Bearer " + UUID.randomUUID()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("El token no obre res més de l'API")
    void theTokenOpensNothingElse() throws Exception {
        String authorization = "Bearer " + ACCESS;
        mockMvc.perform(get("/gastos").header("Authorization", authorization)).andExpect(status().isUnauthorized());
        mockMvc.perform(question("/asistente/propostes").header("Authorization", authorization)).andExpect(status().isUnauthorized());
        mockMvc.perform(question("/mcp").header("Authorization", authorization)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("L'altra web pot cridar l'assistent des del navegador, sense cookies, i cap altra ruta")
    void corsIsOnlyForTheAssistant() throws Exception {
        mockMvc.perform(options("/asistente").header("Origin", LIFERAY)
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "authorization,content-type"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", LIFERAY))
                .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
        mockMvc.perform(options("/gastos").header("Origin", LIFERAY).header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isForbidden());
        mockMvc.perform(options("/asistente").header("Origin", "http://una-altra.example")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("El frontend continua cridant l'assistent amb la seva cookie")
    void theFrontendKeepsItsCookies() throws Exception {
        mockMvc.perform(options("/asistente").header("Origin", "http://localhost:3000")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Credentials", "true"));
    }
}
