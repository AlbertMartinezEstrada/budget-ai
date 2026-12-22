package com.budgetai.backend.config;

import com.google.genai.Client;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.model.google.genai.autoconfigure.chat.GoogleGenAiChatAutoConfiguration;
import org.springframework.ai.model.google.genai.autoconfigure.embedding.GoogleGenAiTextEmbeddingAutoConfiguration;
import org.springframework.ai.model.tool.autoconfigure.ToolCallingAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** El client de Gemini amb límit de temps, i que Spring AI faci servir aquest. No es connecta enlloc. */
class GeminiClientConfigTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ToolCallingAutoConfiguration.class,
                    GoogleGenAiChatAutoConfiguration.class, GoogleGenAiTextEmbeddingAutoConfiguration.class))
            .withUserConfiguration(GeminiClientConfig.class);

    @Test
    @DisplayName("Amb clau, el model fa servir el nostre client i no en crea cap altre")
    void theModelUsesOurClient() {
        // Generada: un literal aquí semblaria una clau de debò.
        String anyKey = UUID.randomUUID().toString();
        context.withPropertyValues(ModelsWithoutKey.API_KEY + "=" + anyKey).run(loaded -> {
            assertThat(loaded).hasNotFailed().hasSingleBean(ChatModel.class)
                    .hasSingleBean(EmbeddingModel.class).hasSingleBean(Client.class);
            assertThat(loaded.getBeanFactory().getBeanDefinition("googleGenAiClient").getFactoryBeanName())
                    .containsIgnoringCase("geminiClientConfig");
        });
    }

    @Test
    @DisplayName("Sense clau no es crea cap client, i el context arrenca")
    void noClientWithoutKey() {
        context.withPropertyValues(ModelsWithoutKey.API_KEY + "=", ModelsWithoutKey.CHAT_MODEL + "=none",
                        ModelsWithoutKey.EMBEDDING_MODEL + "=none")
                .run(loaded -> assertThat(loaded).hasNotFailed().doesNotHaveBean(Client.class));
    }

    @Test
    @DisplayName("Cada crida té un límit: sense, una importació podia quedar-se esperant per sempre")
    void callsHaveATimeout() {
        assertThat(GeminiClientConfig.httpOptions().timeout()).contains(120_000);
    }
}
