package com.budgetai.backend.controller;

import com.budgetai.backend.i18n.Messages;
import com.budgetai.backend.service.AssistantService;
import com.budgetai.backend.service.InvalidInputException;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * L'assistent. Com la resta de l'API, només amb la sessió iniciada
 * (SecurityConfig): no cal fer res aquí.
 */
@RestController
public class AssistantController {

    private static final Logger LOG = LoggerFactory.getLogger(AssistantController.class);

    private final AssistantService assistant;

    public AssistantController(AssistantService assistant) {
        this.assistant = assistant;
    }

    public record Question(@JsonProperty("pregunta") String text) {}

    public record Answer(@JsonProperty("resposta") String text) {}

    /** Comprova que Gemini respon. */
    @GetMapping("/ia/prova")
    public Answer check() {
        return new Answer(answerOf(assistant::checkConnection));
    }

    /** Una pregunta sobre les despeses, resposta en l'idioma de la pantalla. */
    @PostMapping("/asistente")
    public Answer ask(@RequestBody Question question) {
        return new Answer(answerOf(() -> assistant.answer(question.text(), Messages.current())));
    }

    /**
     * Sense clau, un 503 que diu què falta en lloc d'un error intern: no és cap
     * fallada, és que no està configurat. Si Gemini no respon (o s'ha acabat la
     * quota), un 502: el problema tampoc és del backend.
     */
    private static String answerOf(Supplier<Optional<String>> call) {
        Optional<String> answer;
        try {
            answer = call.get();
        } catch (InvalidInputException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            LOG.warn("L'assistent no ha pogut respondre: {}", exception.getMessage(), exception);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, Messages.get("assistant.no-answer"));
        }
        return answer.orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                Messages.get("assistant.not-configured")));
    }
}
