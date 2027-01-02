package com.budgetai.backend.service;

import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.Company;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.repository.TransactionRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Què recorda la importació del que l'usuari ha posat altres vegades. */
class CategoryMemoryTest {

    private static final LocalDateTime START = LocalDateTime.of(2026, 1, 1, 12, 0);

    private final List<Transaction> decided = new ArrayList<>();
    private final Map<String, Long> categoryIds = new HashMap<>();

    @Test
    @DisplayName("El que canvia a cada moviment (dates, targeta, operació) no fa que sembli un altre comerç")
    void namesTheMerchant() {
        assertThat(CategoryMemory.merchantName("COMPRA TARJ. *1234 MERCAT INVENTAT 12/03")).isEqualTo("MERCAT INVENTAT");
        assertThat(CategoryMemory.merchantName("Pagament amb targeta 0231 Mercat Inventat")).contains("MERCAT INVENTAT");
        assertThat(CategoryMemory.merchantName("WWW.BOTIGA.COM 884213")).isEqualTo("BOTIGA");
        assertThat(CategoryMemory.merchantName("CAFÈ")).isEqualTo("CAFE");
        // Sense nom no s'aprèn res: si no, tots els Bizums anirien a la mateixa categoria.
        for (String nothing : new String[]{null, "", "BIZUM", "COMPRA TARJETA 1234", "Transferència 99", "Desconegut"}) {
            assertThat(CategoryMemory.merchantName(nothing)).as(nothing).isNull();
        }
    }

    @Test
    @DisplayName("El mateix comerç torna a la seva categoria, encara que la IA digui una altra cosa")
    void rememberedCategoryWinsOverTheAi() {
        decide(1, "COMPRA 001 MERCAT INVENTAT", "Mercat", "Supermercat");
        Transaction line = proposed("COMPRA 002 MERCAT INVENTAT", "MERCAT INV.", "Regals");
        line.setDoubtfulCategory(true);

        apply(line);

        assertThat(line.getCategoryName()).isEqualTo("Supermercat");
        assertThat(line.getEmpresa()).isEqualTo("Mercat");
        assertThat(line.getDoubtfulCategory()).isFalse();
    }

    @Test
    @DisplayName("Una correcció val des d'aquell moment, encara que abans hi hagués moltes vegades l'altra")
    void aCorrectionWins() {
        for (int day = 1; day <= 5; day++) decide(day, "GIMNAS INVENTAT", "Gimnas", "Oci");
        decide(6, "GIMNAS INVENTAT", "Gimnas", "Esport");

        Transaction line = apply(proposed("GIMNAS INVENTAT", "Gimnas", "Oci"));

        assertThat(line.getCategoryName()).isEqualTo("Esport");
        assertThat(line.getDoubtfulCategory()).isFalse();
    }

    @Test
    @DisplayName("Una botiga on es compra de tot es pregunta, fins que va tres cops seguits al mateix lloc")
    void mixedMerchantsAreAsked() {
        decide(1, "GRAN BOTIGA", "Gran Botiga", "Roba");
        decide(2, "GRAN BOTIGA", "Gran Botiga", "Casa");
        decide(3, "GRAN BOTIGA", "Gran Botiga", "Roba");
        Transaction line = apply(proposed("GRAN BOTIGA", "Gran Botiga", "Regals"));
        assertThat(line.getDoubtfulCategory()).isTrue();
        assertThat(line.getCategoryName()).isEqualTo("Regals");

        decide(4, "GRAN BOTIGA", "Gran Botiga", "Roba");
        decide(5, "GRAN BOTIGA", "Gran Botiga", "Roba");
        line = apply(proposed("GRAN BOTIGA", "Gran Botiga", "Regals"));
        assertThat(line.getDoubtfulCategory()).isFalse();
        assertThat(line.getCategoryName()).isEqualTo("Roba");
    }

    @Test
    @DisplayName("Dues categories al mateix extracte no són cap correcció")
    void sameBatchIsNotACorrection() {
        decide(1, "GRAN BOTIGA", "Gran Botiga", "Roba");
        decide(1, "GRAN BOTIGA", "Gran Botiga", "Casa");
        assertThat(apply(proposed("GRAN BOTIGA", "Gran Botiga", "Casa")).getDoubtfulCategory()).isTrue();
    }

    @Test
    @DisplayName("La mateixa cadena en una altra ciutat es reconeix per l'empresa; un ingrés no és la despesa del mateix nom")
    void fallsBackToTheCompany() {
        decide(1, "MERCAT INVENTAT GIRONA", "Mercat Inventat", "Supermercat");
        assertThat(apply(proposed("MERCAT INVENTAT LISBOA", "Mercat Inventat", "Altres")).getCategoryName())
                .isEqualTo("Supermercat");

        Transaction refund = proposed("MERCAT INVENTAT GIRONA", "Mercat Inventat", "Altres ingressos");
        refund.setType("INCOME");
        assertThat(apply(refund).getCategoryName()).isEqualTo("Altres ingressos");
    }

    private Transaction apply(Transaction line) {
        TransactionRepository repository = mock(TransactionRepository.class);
        when(repository.findDecidedCategories(anyString())).thenReturn(decided.stream()
                .sorted(Comparator.comparing(Transaction::getCategoryDecidedAt).reversed()).toList());
        new CategoryMemory(repository).apply(List.of(line));
        return line;
    }

    private void decide(int day, String concept, String company, String categoryName) {
        Transaction transaction = proposed(concept, company, categoryName);
        Category category = new Category(categoryName);
        category.setId(categoryIds.computeIfAbsent(categoryName, name -> (long) categoryIds.size() + 1));
        transaction.setCategory(category);
        transaction.setCompany(new Company(company));
        transaction.setCategoryDecidedAt(START.plusDays(day));
        decided.add(transaction);
    }

    private static Transaction proposed(String concept, String company, String category) {
        Transaction transaction = new Transaction();
        transaction.setType("EXPENSE");
        transaction.setOriginalConcept(concept);
        transaction.setCompanyName(company);
        transaction.setCategoryName(category);
        return transaction;
    }
}
