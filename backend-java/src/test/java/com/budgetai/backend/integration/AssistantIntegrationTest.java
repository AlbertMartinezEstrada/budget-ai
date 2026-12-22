package com.budgetai.backend.integration;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * L'assistent sense clau de Gemini, com al CI: el backend arrenca, no hi ha
 * cap model de xat, i /ia/prova diu què falta en l'idioma de la pantalla.
 */
@AutoConfigureMockMvc
class AssistantIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ObjectProvider<ChatModel> chatModels;

    /** Les credencials que AbstractIntegrationTest dona al backend. */
    @Value("${app.auth.username}")
    private String username;
    @Value("${app.auth.password}")
    private String rightPassword;

    private Cookie logIn() throws Exception {
        return mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", username, "password", rightPassword))))
                .andReturn().getResponse().getCookie("budget_session");
    }

    @Test
    @DisplayName("Sense clau no hi ha model de xat, i el context arrenca igualment")
    void noKeyNoChatModel() {
        assertThat(chatModels.getIfAvailable()).isNull();
    }

    @Test
    @DisplayName("/ia/prova sense clau és un 503 que diu que falta la clau, no un error intern")
    void checkWithoutKeySaysWhatIsMissing() throws Exception {
        mockMvc.perform(get("/ia/prova").cookie(logIn()).header("Accept-Language", "es"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message", containsString("GEMINI_API_KEY")))
                .andExpect(jsonPath("$.message", containsString("asistente")));
    }

    @Test
    @DisplayName("/ia/prova sense sessió no respon")
    void checkNeedsSession() throws Exception {
        mockMvc.perform(get("/ia/prova")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("POST /asistente sense clau és el mateix 503, i sense sessió un 401")
    void askingWithoutKeyOrSession() throws Exception {
        String question = objectMapper.writeValueAsString(Map.of("pregunta", "Quant he gastat aquest mes?"));

        mockMvc.perform(post("/asistente").contentType(MediaType.APPLICATION_JSON).content(question))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/asistente").cookie(logIn()).header("Accept-Language", "pt")
                        .contentType(MediaType.APPLICATION_JSON).content(question))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message", containsString("GEMINI_API_KEY")));
    }

    @Test
    @DisplayName("La cerca per significat sense clau és un 503 que diu què falta, i sense sessió un 401")
    void searchWithoutKeyOrSession() throws Exception {
        mockMvc.perform(get("/gastos/cerca").param("text", "sopar")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/gastos/cerca").param("text", "sopar").cookie(logIn()).header("Accept-Language", "es"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message", containsString("GEMINI_API_KEY")));
        mockMvc.perform(get("/gastos/cerca").cookie(logIn()).header("Accept-Language", "es"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Escribe qué quieres buscar."));
    }

    @Test
    @DisplayName("Pujar un PDF: sense sessió 401, sense clau 503, i un fitxer que no és un PDF 400")
    void uploadingDocuments() throws Exception {
        MockMultipartFile contract = new MockMultipartFile("file", "contracte.pdf", "application/pdf",
                getClass().getResourceAsStream("/documents/contracte_gimnas_inventat.pdf"));
        MockMultipartFile notAPdf = new MockMultipartFile("file", "nota.pdf", "application/pdf", new byte[] {1, 2, 3});

        mockMvc.perform(multipart("/documents").file(contract)).andExpect(status().isUnauthorized());
        mockMvc.perform(multipart("/documents").file(contract).cookie(logIn()).header("Accept-Language", "es"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message", containsString("GEMINI_API_KEY")));
        mockMvc.perform(multipart("/documents").file(notAPdf).cookie(logIn()).header("Accept-Language", "es"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("PDF sin contraseña")));
        mockMvc.perform(delete("/documents").param("nom", "no-hi-es.pdf").cookie(logIn()))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("POST /asistente sense pregunta és un 400 en l'idioma de la pantalla")
    void emptyQuestionIsABadRequest() throws Exception {
        mockMvc.perform(post("/asistente").cookie(logIn()).header("Accept-Language", "es")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"pregunta\":\"  \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Escribe una pregunta."));
    }
}
