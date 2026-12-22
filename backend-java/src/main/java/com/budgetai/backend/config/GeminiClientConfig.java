package com.budgetai.backend.config;

import com.google.genai.Client;
import com.google.genai.types.HttpOptions;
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
 * Només amb clau: sense, no hi ha model (ChatModelWithoutKey), i amb Vertex AI
 * el client es configura d'una altra manera i el fa Spring AI.
 */
@Configuration
public class GeminiClientConfig {

    static final Duration TIMEOUT = Duration.ofSeconds(120);

    @Bean
    @ConditionalOnExpression("""
            !environment.getProperty('spring.ai.google.genai.api-key', '').isBlank()
            and !environment.getProperty('spring.ai.google.genai.vertex-ai', 'false').equals('true')""")
    Client googleGenAiClient(@Value("${spring.ai.google.genai.api-key}") String apiKey) {
        return Client.builder().apiKey(apiKey).httpOptions(httpOptions()).build();
    }

    static HttpOptions httpOptions() {
        return HttpOptions.builder().timeout(Math.toIntExact(TIMEOUT.toMillis())).build();
    }
}
