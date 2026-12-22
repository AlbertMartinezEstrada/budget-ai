package com.budgetai.backend.support;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Un model d'embeddings que sempre dona el mateix i no surt de l'ordinador.
 *
 * Cada paraula coneguda té un tema, i cada tema una dimensió: «sopar» i
 * «restaurant» cauen al mateix lloc sense compartir cap lletra, que és el que fa
 * un model de debò. Un text sense cap paraula coneguda va a una dimensió pròpia.
 */
public final class FakeEmbeddingModel implements EmbeddingModel {

    public static final int DIMENSIONS = 768;

    private final Map<String, Integer> topicByWord;
    private final List<String> embeddedTexts = new ArrayList<>();

    public FakeEmbeddingModel(Map<String, Integer> topicByWord) {
        this.topicByWord = topicByWord;
    }

    @Override
    public synchronized EmbeddingResponse call(EmbeddingRequest request) {
        List<Embedding> embeddings = new ArrayList<>();
        for (String text : request.getInstructions()) {
            embeddedTexts.add(text);
            embeddings.add(new Embedding(vectorOf(text), embeddings.size()));
        }
        return new EmbeddingResponse(embeddings);
    }

    @Override
    public float[] embed(Document document) {
        return embed(document.getText());
    }

    @Override
    public int dimensions() {
        return DIMENSIONS;
    }

    /** Els textos que se li han demanat, en ordre. */
    public synchronized List<String> embeddedTexts() {
        return List.copyOf(embeddedTexts);
    }

    private float[] vectorOf(String text) {
        float[] vector = new float[DIMENSIONS];
        boolean known = false;
        for (String word : text.toLowerCase(Locale.ROOT).split("[^\\p{L}]+")) {
            Integer topic = topicByWord.get(word);
            if (topic == null) continue;
            vector[topic] += 1;
            known = true;
        }
        if (!known) vector[DIMENSIONS / 2 + Math.floorMod(text.hashCode(), DIMENSIONS / 2)] = 1;
        return vector;
    }
}
