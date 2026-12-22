package com.budgetai.backend.service;

import com.budgetai.backend.i18n.Message;
import org.springframework.ai.document.Document;
import org.springframework.ai.reader.pdf.PagePdfDocumentReader;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** El text d'un PDF, partit en trossos que saben de quina pàgina són. */
@Component
public class PdfTextReader {

    /** Un document més llarg no és un contracte ni una factura, i cada pàgina es paga. */
    static final int MAX_PAGES = 200;

    /** En tokens, unes tres-centes paraules: prou per a una clàusula sencera. */
    private static final int CHUNK_SIZE = 400;

    /** @param page la pàgina del PDF, des de la 1 */
    public record PageFragment(int page, String text) {}

    public List<PageFragment> read(byte[] content) {
        List<Document> pages;
        try {
            pages = new PagePdfDocumentReader(new ByteArrayResource(content)).get();
        } catch (RuntimeException exception) {
            // Tant un fitxer que no és cap PDF com un de protegit amb contrasenya.
            throw new InvalidInputException(Message.of("documents.unreadable"), exception);
        }

        TokenTextSplitter splitter = TokenTextSplitter.builder().withChunkSize(CHUNK_SIZE).build();
        List<PageFragment> fragments = new ArrayList<>();
        for (Document page : pages) {
            int pageNumber = (int) page.getMetadata().get(PagePdfDocumentReader.METADATA_START_PAGE_NUMBER);
            if (pageNumber > MAX_PAGES) throw new InvalidInputException("documents.too-many-pages", "max", MAX_PAGES);
            // El lector conserva la posició a la pàgina amb espais; aquí només fan nosa.
            String text = page.getText().replaceAll("[ \\t\\u00A0]+", " ").replaceAll("\\s*\\n\\s*", "\n").strip();
            if (text.isEmpty()) continue;
            for (Document fragment : splitter.split(new Document(text))) {
                fragments.add(new PageFragment(pageNumber, fragment.getText()));
            }
        }
        // Un document escanejat és una foto: no hi ha text per llegir.
        if (fragments.isEmpty()) throw new InvalidInputException("documents.no-text");
        return fragments;
    }
}
