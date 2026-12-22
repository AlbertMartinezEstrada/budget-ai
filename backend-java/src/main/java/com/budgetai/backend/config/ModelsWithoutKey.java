package com.budgetai.backend.config;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

/**
 * Sense clau de Gemini, els models de Spring AI (xat i embeddings) queden
 * apagats i el backend arrenca igual.
 *
 * L'autoconfiguració de Google GenAI s'activa sempre que spring.ai.model.*
 * no digui el contrari, i sense clau (ni projecte de Vertex AI) llança una
 * excepció: no arrencava res, ni l'API, quan fins ara sense clau només es
 * quedava sense classificar. Aquí, abans de crear cap bean, si no hi ha clau
 * es posa a «none».
 *
 * El magatzem de vectors va amb els embeddings: sense model no pot existir.
 * Tots dos necessiten la clau, també amb Vertex AI (GeminiClientConfig).
 *
 * Només si ningú ho ha posat: una propietat explícita (a l'entorn o a les
 * propietats) mana. Va a la font de menys prioritat per això mateix.
 *
 * Es registra a META-INF/spring.factories: ha de passar abans que existeixi
 * el context, i un @Configuration arribaria tard.
 */
public class ModelsWithoutKey implements EnvironmentPostProcessor {

    static final String CHAT_MODEL = "spring.ai.model.chat";
    static final String EMBEDDING_MODEL = "spring.ai.model.embedding.text";
    static final String VECTOR_STORE = "spring.ai.vectorstore.type";
    static final String API_KEY = "spring.ai.google.genai.api-key";
    static final String VERTEX_AI = "spring.ai.google.genai.vertex-ai";
    static final String NO_MODEL = "none";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        boolean hasKey = !environment.getProperty(API_KEY, "").isBlank();
        boolean vertexAi = environment.getProperty(VERTEX_AI, Boolean.class, false);

        if (!hasKey && !vertexAi) turnOff(environment, CHAT_MODEL);
        if (!hasKey || vertexAi) {
            turnOff(environment, EMBEDDING_MODEL);
            turnOff(environment, VECTOR_STORE);
        }
    }

    private static void turnOff(ConfigurableEnvironment environment, String property) {
        if (environment.containsProperty(property)) return;
        environment.getPropertySources()
                .addLast(new MapPropertySource("senseClau." + property, Map.of(property, NO_MODEL)));
    }
}
