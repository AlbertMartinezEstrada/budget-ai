package com.budgetai.backend.service;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Quan s'indexen els moviments per a la cerca per significat.
 *
 * Després de cada canvi, un cop desat i en segon pla: qui importa un extracte no
 * ha d'esperar Gemini, i si falla, la importació ja està feta. I en arrencar i
 * cada hora: la primera vegada hi posa tots els moviments que ja hi havia, i
 * després reprèn el que hagués quedat a mitges.
 */
@Component
public class TransactionIndexer {

    private static final Logger LOG = LoggerFactory.getLogger(TransactionIndexer.class);

    private final TransactionSearchService search;

    /**
     * Una indexació alhora, i una més en espera: qui en demana una altra quan ja
     * n'hi ha una esperant no cal que faci res, perquè aquella ho agafarà tot.
     */
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), Thread.ofPlatform().name("indexador").daemon().factory(),
            new ThreadPoolExecutor.DiscardPolicy());

    public TransactionIndexer(TransactionSearchService search) {
        this.search = search;
    }

    @TransactionalEventListener
    public void onChange(TransactionsChanged change) {
        executor.execute(this::indexPending);
    }

    @Scheduled(initialDelay = 5, fixedDelay = 3600, timeUnit = TimeUnit.SECONDS)
    public void catchUp() {
        executor.execute(this::indexPending);
    }

    private void indexPending() {
        try {
            int indexed = search.indexPending();
            if (indexed > 0) LOG.info("Cerca per significat: {} moviments indexats.", indexed);
        } catch (RuntimeException exception) {
            LOG.warn("Cerca per significat: no s'han pogut indexar tots els moviments, es tornarà a provar: {}",
                    exception.getMessage());
        }
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }
}
