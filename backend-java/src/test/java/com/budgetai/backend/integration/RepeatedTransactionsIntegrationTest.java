package com.budgetai.backend.integration;

import com.budgetai.backend.model.Account;
import com.budgetai.backend.model.Category;
import com.budgetai.backend.repository.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Un gasto desat dues vegades, per HTTP com el troba l'usuari: s'apunta el
 * sopar a mà i després puja l'extracte on surt.
 */
@AutoConfigureMockMvc
class RepeatedTransactionsIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private TransactionRepository transactionRepository;
    @Autowired private AccountRepository accountRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private BudgetRepository budgetRepository;
    @Autowired private RecurringTransactionRepository recurringRepository;

    private Cookie session;
    private Account principal;

    @BeforeEach
    void setUp() throws Exception {
        transactionRepository.deleteAll();
        recurringRepository.deleteAll();
        budgetRepository.deleteAll();
        accountRepository.deleteAll();
        categoryRepository.deleteAll();

        categoryRepository.save(new Category("Altres"));
        Account account = new Account();
        account.setName("Compte Principal");
        account.setType("CORRIENTE");
        account.setCurrentBalance(new BigDecimal("1000.00"));
        principal = accountRepository.save(account);

        session = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("username", "test-user", "password", "test-password"))))
                .andReturn().getResponse().getCookie("budget_session");
    }

    @Test
    @DisplayName("El que s'ha apuntat a mà surt avisat a la revisió; si s'importa igualment, es llista i es pot esborrar")
    void aDinnerTypedByHandAndThenImported() throws Exception {
        mockMvc.perform(post("/gastos").cookie(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "data", "2026-10-02", "type", "EXPENSE", "cost", new BigDecimal("32.50"),
                                "categoria", "Altres", "empresa", "Ca la Maria", "account", Map.of("id", principal.getId())))))
                .andExpect(status().isOk());
        Long dinnerId = transactionRepository.findAll().getFirst().getId();

        JsonNode rows = review("Fecha;Concepto;Importe\n"
                + "03/10/2026;TPV 0231 RESTAURACIO;-32,50 EUR\n"
                + "03/10/2026;SUPERMERCAT;-14,20 EUR\n");
        JsonNode charge = rowOf(rows, "32.50");
        assertThat(charge.get("possible_repetit").get("id").asLong()).isEqualTo(dinnerId);
        assertThat(charge.get("possible_repetit").get("data").asString()).isEqualTo("2026-10-02");
        assertThat(charge.get("possible_repetit").get("descripcio").asString()).isEqualTo("Ca la Maria");
        assertThat(charge.get("possible_repetit").get("manual").asBoolean()).isTrue();
        assertThat(rowOf(rows, "14.20").get("possible_repetit").isNull()).isTrue();

        // L'usuari ho importa tot igualment, amb el que ha rebut tal com ho ha rebut.
        mockMvc.perform(post("/confirm-upload").cookie(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(rows)))
                .andExpect(status().isOk());

        JsonNode pairs = possibleRepeats();
        assertThat(pairs.size()).isEqualTo(1);
        JsonNode pair = pairs.get(0);
        assertThat(pair.get("compte").asString()).isEqualTo("Compte Principal");
        assertThat(pair.get("import").decimalValue()).isEqualByComparingTo("32.50");
        assertThat(pair.get("moviments").get(0).get("id").asLong()).isEqualTo(dinnerId);
        assertThat(pair.get("moviments").get(0).get("manual").asBoolean()).isTrue();
        assertThat(pair.get("moviments").get(1).get("manual").asBoolean()).isFalse();
        assertThat(pair.get("moviments").get(1).get("dividit").asBoolean()).isFalse();
        assertThat(balance()).isEqualByComparingTo("920.80");

        mockMvc.perform(delete("/gastos/" + dinnerId).cookie(session)).andExpect(status().isOk());
        assertThat(possibleRepeats().size()).isZero();
        assertThat(balance()).isEqualByComparingTo("953.30");
    }

    private JsonNode review(String statement) throws Exception {
        String response = mockMvc.perform(multipart("/upload-csv")
                        .file(new MockMultipartFile("file", "extracte.csv", "text/csv",
                                statement.getBytes(StandardCharsets.UTF_8)))
                        .param("accountId", String.valueOf(principal.getId()))
                        .cookie(session))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(response).get("data");
    }

    private JsonNode possibleRepeats() throws Exception {
        return objectMapper.readTree(mockMvc.perform(get("/gastos/possibles-repetits").cookie(session))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static JsonNode rowOf(JsonNode rows, String amount) {
        for (JsonNode row : rows) {
            if (row.get("cost").decimalValue().compareTo(new BigDecimal(amount)) == 0) return row;
        }
        throw new AssertionError("Cap línia de " + amount);
    }

    private BigDecimal balance() {
        return accountRepository.findById(principal.getId()).orElseThrow().getCurrentBalance();
    }
}
