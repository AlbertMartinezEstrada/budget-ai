package com.budgetai.backend.service;

import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.repository.TransactionRepository;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Buscar moviments pel que volen dir: «sopar amb amics» troba «Restaurant La
 * Tasca» encara que no comparteixin cap paraula.
 *
 * De cada moviment es desa a vector_store el text (concepte, empresa i
 * descripció) i el seu embedding. El text és també el que diu si està al dia:
 * si el moviment canvia, deixa de coincidir i es torna a fer.
 *
 * Sense clau de Gemini no hi ha VectorStore (ModelsWithoutKey): no s'indexa res
 * i la cerca torna buit.
 */
@Service
public class TransactionSearchService {

    static final int MAX_RESULTS = 10;
    static final int MAX_TEXT_LENGTH = 200;

    /** Gemini accepta com a molt 100 textos per petició. */
    static final int BATCH_SIZE = 50;

    /**
     * El que falta per indexar o ha canviat. Es compara amb el text desat perquè
     * així no cal apuntar enlloc quins moviments s'han editat, i si es canvia què
     * s'indexa, es refà tot sol.
     */
    private static final String PENDING = """
            WITH textos AS (
                SELECT moviment.id, concat_ws(' · ',
                    nullif(trim(moviment.concepte_original), ''),
                    nullif(nullif(trim(coalesce(empresa.nom, moviment.empresa)), ''), ?),
                    nullif(trim(moviment.descripcio_curta), '')) AS text
                FROM transactions moviment LEFT JOIN companies empresa ON empresa.id = moviment.company_id
            )
            SELECT textos.id, textos.text
            FROM textos LEFT JOIN vector_store indexat
                ON indexat.metadata->>'kind' = 'transaction' AND indexat.metadata->>'transaction_id' = textos.id::text
            WHERE textos.text <> '' AND indexat.content IS DISTINCT FROM textos.text
            ORDER BY textos.id DESC""";

    private static final String DELETE_ORPHANS = """
            DELETE FROM vector_store indexat
            WHERE indexat.metadata->>'kind' = 'transaction'
                AND NOT EXISTS (SELECT 1 FROM transactions moviment
                                WHERE moviment.id::text = indexat.metadata->>'transaction_id')""";

    private final ObjectProvider<VectorStore> vectorStores;
    private final TransactionRepository transactions;
    private final JdbcTemplate jdbc;
    private final double minSimilarity;

    public TransactionSearchService(ObjectProvider<VectorStore> vectorStores, TransactionRepository transactions,
                                    JdbcTemplate jdbc,
                                    @Value("${app.search.min-similarity}") double minSimilarity) {
        this.vectorStores = vectorStores;
        this.transactions = transactions;
        this.jdbc = jdbc;
        this.minSimilarity = minSimilarity;
    }

    /** @param similarity de 0 a 1 */
    public record SimilarTransaction(@JsonProperty("similitud") Double similarity,
                                     @JsonProperty("moviment") Transaction transaction) {}

    /** Els moviments més semblants al text, del més al menys; buit si no hi ha model d'embeddings. */
    public Optional<List<SimilarTransaction>> search(String text) {
        String wanted = text == null ? "" : text.strip();
        if (wanted.isEmpty()) throw new InvalidInputException("search.empty-text");
        if (wanted.length() > MAX_TEXT_LENGTH) {
            throw new InvalidInputException("search.text-too-long", "max", MAX_TEXT_LENGTH);
        }

        VectorStore vectorStore = vectorStores.getIfAvailable();
        if (vectorStore == null) return Optional.empty();

        List<Document> found = vectorStore.similaritySearch(SearchRequest.builder()
                .query(wanted)
                .topK(MAX_RESULTS)
                .similarityThreshold(minSimilarity)
                .filterExpression("kind == 'transaction'")
                .build());

        Map<Long, Transaction> byId = transactions.findAllById(
                        found.stream().map(TransactionSearchService::transactionIdOf).toList()).stream()
                .collect(Collectors.toMap(Transaction::getId, Function.identity()));
        // Un d'acabat d'esborrar encara pot ser a l'índex.
        return Optional.of(found.stream()
                .map(document -> new SimilarTransaction(document.getScore(), byId.get(transactionIdOf(document))))
                .filter(similar -> Objects.nonNull(similar.transaction()))
                .toList());
    }

    /**
     * Indexa els moviments que falten o han canviat i treu els esborrats.
     *
     * Per lots, i cada un queda desat: si Gemini talla a mitges (la quota per
     * minut), el que s'ha fet no es perd i la propera vegada continua per on era.
     *
     * @return quants se n'han indexat
     */
    public int indexPending() {
        VectorStore vectorStore = vectorStores.getIfAvailable();
        if (vectorStore == null) return 0;

        jdbc.update(DELETE_ORPHANS);
        List<Document> pending = jdbc.query(PENDING,
                (row, position) -> documentOf(row.getLong("id"), row.getString("text")),
                Transaction.UNKNOWN_COMPANY);
        for (int start = 0; start < pending.size(); start += BATCH_SIZE) {
            vectorStore.add(pending.subList(start, Math.min(start + BATCH_SIZE, pending.size())));
        }
        return pending.size();
    }

    /** L'identificador surt del moviment: tornar-lo a indexar substitueix el que hi havia. */
    private static Document documentOf(long transactionId, String text) {
        UUID documentId = UUID.nameUUIDFromBytes(("transaction:" + transactionId).getBytes(StandardCharsets.UTF_8));
        return new Document(documentId.toString(), text, Map.of("kind", "transaction", "transaction_id", transactionId));
    }

    private static Long transactionIdOf(Document document) {
        return ((Number) document.getMetadata().get("transaction_id")).longValue();
    }
}
