package com.budgetai.backend.service;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClient.ChatClientRequestSpec;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Les crides de l'assistent al model, amb límits: cada volta i cada paraula es paguen. */
final class ModelCalls {

    /** Una resposta curta; compta també el que el model pensa abans d'escriure-la. */
    static final int ANSWER_TOKENS = 2048;

    /** Quantes vegades el model pot demanar eines abans de respondre. */
    static final int MAX_TOOL_ROUNDS = 8;

    private ModelCalls() {}

    /**
     * Amb un Prompt i no amb user(String): seria una plantilla, i un «{» a la
     * pregunta la tombaria.
     *
     * Si el model continua demanant eines després de MAX_TOOL_ROUNDS, ja no
     * s'executen i la resposta arriba sense text.
     */
    static ChatClientRequestSpec prepare(ChatModel chatModel, String instructions, String text, int maxTokens) {
        AtomicInteger rounds = new AtomicInteger();
        return ChatClient.create(chatModel)
                .prompt(new Prompt(List.of(new SystemMessage(instructions), new UserMessage(text))))
                .options(ChatOptions.builder().maxTokens(maxTokens))
                .advisors(ToolCallingAdvisor.builder()
                        .toolExecutionEligibilityChecker(response -> response != null && response.hasToolCalls()
                                && rounds.incrementAndGet() <= MAX_TOOL_ROUNDS)
                        .build());
    }

    /** La resposta, que ha de portar alguna cosa: buida, la pantalla no ensenyaria res. */
    static String requireAnswer(String answer) {
        if (answer == null || answer.isBlank()) {
            throw new IllegalStateException("El model no ha tornat cap resposta");
        }
        return answer;
    }
}
