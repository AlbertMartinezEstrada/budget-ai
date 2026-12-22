package com.budgetai.backend;

import org.springframework.ai.model.google.genai.autoconfigure.embedding.GoogleGenAiEmbeddingConnectionAutoConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

// La programació esborra cada hora les sessions caducades (SessionService).
// La connexió dels embeddings de Gemini la fa config/GeminiClientConfig.
@SpringBootApplication(exclude = GoogleGenAiEmbeddingConnectionAutoConfiguration.class)
@EnableScheduling
public class BudgetAiApplication {

    public static void main(String[] args) {
        SpringApplication.run(BudgetAiApplication.class, args);
    }

}
