package com.budgetai.backend.controller;

import com.budgetai.backend.i18n.Messages;
import com.budgetai.backend.service.InvalidInputException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.function.Supplier;

/** Com respon l'API quan el que es demana depèn de Gemini. */
final class AiResponses {

    private static final Logger LOG = LoggerFactory.getLogger(AiResponses.class);

    private AiResponses() {}

    /** Què s'ha demanat, amb els missatges de quan no hi ha clau i de quan Gemini no respon. */
    enum Feature {
        ASSISTANT("assistant.not-configured", "assistant.no-answer"),
        SEARCH("search.not-configured", "search.no-answer"),
        DOCUMENTS("documents.not-configured", "documents.no-answer");

        private final String notConfigured;
        private final String noAnswer;

        Feature(String notConfigured, String noAnswer) {
            this.notConfigured = notConfigured;
            this.noAnswer = noAnswer;
        }
    }

    /**
     * El resultat, o l'error que toca. Sense clau, un 503 que diu què falta en
     * lloc d'un error intern: no és cap fallada, és que no està configurat. Si
     * Gemini no respon (o s'ha acabat la quota), un 502: el problema tampoc és
     * del backend.
     */
    static <T> T orError(Feature feature, Supplier<Optional<T>> call) {
        Optional<T> result;
        try {
            result = call.get();
        } catch (InvalidInputException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            LOG.warn("Gemini no ha pogut respondre ({}): {}", feature, exception.getMessage(), exception);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, Messages.get(feature.noAnswer));
        }
        return result.orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                Messages.get(feature.notConfigured)));
    }
}
