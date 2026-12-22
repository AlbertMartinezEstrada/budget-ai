package com.budgetai.backend.service;

import com.budgetai.backend.service.PdfTextReader.PageFragment;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** El text dels PDF dels tests, que són inventats. */
class PdfTextReaderTest {

    private final PdfTextReader reader = new PdfTextReader();

    private static byte[] pdf(String name) throws IOException {
        try (InputStream file = PdfTextReaderTest.class.getResourceAsStream("/documents/" + name)) {
            return file.readAllBytes();
        }
    }

    @Test
    @DisplayName("Cada tros sap de quina pàgina és, i el text arriba sense els espais de la maquetació")
    void fragmentsKnowTheirPage() throws IOException {
        List<PageFragment> fragments = reader.read(pdf("contracte_gimnas_inventat.pdf"));

        assertThat(fragments).extracting(PageFragment::page).containsExactly(1, 2, 3);
        assertThat(fragments.get(1).text())
                .startsWith("2. Baixa")
                .contains("avís previ de 15 dies")
                .doesNotContain("  ");
    }

    @Test
    @DisplayName("Un document escanejat no té text, i es diu")
    void scannedDocument() throws IOException {
        byte[] scanned = pdf("escanejat_inventat.pdf");
        assertThatThrownBy(() -> reader.read(scanned))
                .isInstanceOf(InvalidInputException.class).hasMessageContaining("escanejat");
    }

    @Test
    @DisplayName("Un fitxer que no és cap PDF es rebutja, i no és un error intern")
    void notAPdf() {
        assertThatThrownBy(() -> reader.read("hola".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(InvalidInputException.class).hasMessageContaining("PDF");
        assertThatThrownBy(() -> reader.read(new byte[0])).isInstanceOf(InvalidInputException.class);
    }
}
