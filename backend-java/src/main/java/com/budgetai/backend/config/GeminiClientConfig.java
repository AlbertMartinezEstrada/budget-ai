package com.budgetai.backend.config;

import com.google.genai.Client;
import com.google.genai.types.HttpOptions;
import org.springframework.ai.google.genai.embedding.GoogleGenAiEmbeddingConnectionDetails;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * El client de Gemini, amb un límit de temps.
 *
 * El que crea Spring AI no en té cap ni té cap propietat per posar-n'hi: si
 * Gemini acceptava la connexió i no responia, la importació d'un extracte es
 * quedava esperant per sempre. En trobar aquest, Spring AI no crea el seu.
 *
 * Només amb clau: sense, no hi ha model (ModelsWithoutKey), i amb Vertex AI
 * el client es configura d'una altra manera i el fa Spring AI.
 */
@Configuration(proxyBeanMethods = false)
public class GeminiClientConfig {

    static final Duration TIMEOUT = Duration.ofSeconds(120);

    private static final String WITH_KEY = """
            !environment.getProperty('spring.ai.google.genai.api-key', '').isBlank()
            and !environment.getProperty('spring.ai.google.genai.vertex-ai', 'false').equals('true')""";

    @Bean
    @ConditionalOnExpression(WITH_KEY)
    Client googleGenAiClient(@Value("${spring.ai.google.genai.api-key}") String apiKey) {
        return Client.builder().apiKey(apiKey).httpOptions(httpOptions()).build();
    }

    /**
     * La connexió dels embeddings, amb el mateix client.
     *
     * La de Spring AI es crea encara que els embeddings estiguin apagats, i sense
     * clau no deixava arrencar: BudgetAiApplication l'exclou i aquesta la
     * substitueix.
     */
    @Bean
    @ConditionalOnExpression(WITH_KEY)
    GoogleGenAiEmbeddingConnectionDetails embeddingConnection(Client client) {
        return GoogleGenAiEmbeddingConnectionDetails.builder().genAiClient(client).build();
    }

    static HttpOptions httpOptions() {
        return HttpOptions.builder().timeout(Math.toIntExact(TIMEOUT.toMillis())).build();
    }
}
