package com.budgetai.backend.controller;

import com.budgetai.backend.i18n.Messages;
import com.budgetai.backend.service.AssistantService;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * L'assistent. Com la resta de l'API, només amb la sessió iniciada
 * (SecurityConfig): no cal fer res aquí.
 */
@RestController
public class AssistantController {

    private final AssistantService assistant;

    public AssistantController(AssistantService assistant) {
        this.assistant = assistant;
    }

    public record Question(@JsonProperty("pregunta") String text) {}

    public record Answer(@JsonProperty("resposta") String text) {}

    /** Comprova que Gemini respon. */
    @GetMapping("/ia/prova")
    public Answer check() {
        return new Answer(AiResponses.orError(AiResponses.Feature.ASSISTANT, assistant::checkConnection));
    }

    /** Una pregunta sobre les despeses, resposta en l'idioma de la pantalla. */
    @PostMapping("/asistente")
    public Answer ask(@RequestBody Question question) {
        return new Answer(AiResponses.orError(AiResponses.Feature.ASSISTANT,
                () -> assistant.answer(question.text(), Messages.current())));
    }

}
