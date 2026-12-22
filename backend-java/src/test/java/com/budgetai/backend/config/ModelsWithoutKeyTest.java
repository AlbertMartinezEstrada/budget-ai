package com.budgetai.backend.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.mock.env.MockEnvironment;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Sense clau de Gemini, els models s'apaguen i el backend arrenca: amb
 * Spring AI, la seva autoconfiguració llançava una excepció i no arrencava
 * res.
 */
class ModelsWithoutKeyTest {

    private static String chatModelAfter(MockEnvironment environment) {
        new ModelsWithoutKey().postProcessEnvironment(environment, new SpringApplication());
        return environment.getProperty(ModelsWithoutKey.CHAT_MODEL);
    }

    @Test
    @DisplayName("Sense clau, o amb la clau buida de .env, el model de xat queda apagat")
    void noKeyTurnsTheChatModelOff() {
        assertThat(chatModelAfter(new MockEnvironment())).isEqualTo("none");
        assertThat(chatModelAfter(new MockEnvironment().withProperty(ModelsWithoutKey.API_KEY, "  ")))
                .isEqualTo("none");
    }

    @Test
    @DisplayName("Amb clau no es toca res: l'autoconfiguració de Gemini fa la seva feina")
    void keyLeavesItAlone() {
        // Una clau qualsevol, generada: un literal aquí semblaria una clau de debò.
        String anyKey = UUID.randomUUID().toString();
        assertThat(chatModelAfter(new MockEnvironment().withProperty(ModelsWithoutKey.API_KEY, anyKey)))
                .isNull();
    }

    @Test
    @DisplayName("Els embeddings i el magatzem de vectors s'apaguen junts, també amb Vertex AI")
    void embeddingsNeedTheKey() {
        MockEnvironment withoutKey = new MockEnvironment();
        chatModelAfter(withoutKey);
        assertThat(withoutKey.getProperty(ModelsWithoutKey.EMBEDDING_MODEL)).isEqualTo("none");
        assertThat(withoutKey.getProperty(ModelsWithoutKey.VECTOR_STORE)).isEqualTo("none");

        MockEnvironment vertex = new MockEnvironment().withProperty(ModelsWithoutKey.VERTEX_AI, "true");
        chatModelAfter(vertex);
        assertThat(vertex.getProperty(ModelsWithoutKey.EMBEDDING_MODEL)).isEqualTo("none");

        MockEnvironment withKey = new MockEnvironment()
                .withProperty(ModelsWithoutKey.API_KEY, UUID.randomUUID().toString());
        chatModelAfter(withKey);
        assertThat(withKey.getProperty(ModelsWithoutKey.EMBEDDING_MODEL)).isNull();
        assertThat(withKey.getProperty(ModelsWithoutKey.VECTOR_STORE)).isNull();
    }

    @Test
    @DisplayName("Un spring.ai.model.chat explícit mana, i amb Vertex AI la clau no fa falta")
    void explicitChoiceAndVertexAreRespected() {
        assertThat(chatModelAfter(new MockEnvironment().withProperty(ModelsWithoutKey.CHAT_MODEL, "google-genai")))
                .isEqualTo("google-genai");
        assertThat(chatModelAfter(new MockEnvironment().withProperty(ModelsWithoutKey.VERTEX_AI, "true")))
                .isNull();
    }
}
