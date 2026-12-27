package com.budgetai.backend.integration;

import com.budgetai.backend.model.Account;
import com.budgetai.backend.model.Category;
import com.budgetai.backend.repository.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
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
    @Autowired private TransferRepository transferRepository;
    @Autowired private RecurringTransactionRepository recurringRepository;

    private Cookie session;
    private Account principal;

    @BeforeEach
    void setUp() throws Exception {
        transactionRepository.deleteAll();
        transferRepository.deleteAll();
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

    @Test
    @DisplayName("Dos viatges de metro iguals el mateix dia es desen tots dos, i tornar a pujar el fitxer no en duplica cap")
    void twoIdenticalLinesAreTwoTransactions() throws Exception {
        String statement = "Fecha;Concepto;Importe\n10/12/2026;METRO;-1,50\n10/12/2026;METRO;-1,50\n11/12/2026;PA;-2,00\n";
        JsonNode rows = review(statement);
        assertThat(rows.size()).isEqualTo(3);

        confirm(rows);
        // Un doble clic o un reintent no els torna a desar.
        confirm(rows);

        assertThat(transactionRepository.count()).isEqualTo(3);
        assertThat(balance()).isEqualByComparingTo("995.00");
        assertThat(review(statement).size()).isZero();
    }

    @Test
    @DisplayName("Si abans només se'n va desar un, tornar a pujar l'extracte ofereix el que falta")
    void theLostLineCanBeRecovered() throws Exception {
        confirm(review("Fecha;Concepto;Importe\n10/12/2026;METRO;-1,50\n"));

        JsonNode rows = review("Fecha;Concepto;Importe\n10/12/2026;METRO;-1,50\n10/12/2026;METRO;-1,50\n");
        assertThat(rows.size()).isEqualTo(1);
        confirm(rows);

        assertThat(balance()).isEqualByComparingTo("997.00");
    }

    @Test
    @DisplayName("Una línia que ja és en dos comptes no impedeix pujar un extracte que la porta")
    void lineStoredInTwoAccounts() throws Exception {
        String line = "Fecha;Concepto;Importe\n10/12/2026;TRASPAS;-100,00\n";
        Account second = secondAccount();
        confirm(review(line));
        confirm(inAccount(review(line, second), second));

        JsonNode rows = review(line + "11/12/2026;PA;-2,00\n");

        assertThat(rows.size()).isEqualTo(1);
        assertThat(rows.get(0).get("cost").decimalValue()).isEqualByComparingTo("2.00");
    }

    @Test
    @DisplayName("Una transferència apuntada a mà es reconeix als dos extractes")
    void transferTypedByHandIsRecognised() throws Exception {
        Account savings = secondAccount();
        send("/gastos", Map.of("data", "2026-12-10", "type", "EXPENSE", "cost", 300, "categoria", "Altres",
                "empresa", "Estalvi", "account", Map.of("id", principal.getId()), "compte_contrapart_id", savings.getId()));

        JsonNode outgoing = review("Fecha;Concepto;Importe\n10/12/2026;TRASPAS A ESTALVI;-300,00\n");
        JsonNode incoming = review("Fecha;Concepto;Importe\n10/12/2026;TRASPAS REBUT;300,00\n", savings);

        assertThat(outgoing.get(0).get("possible_repetit").get("manual").asBoolean()).isTrue();
        assertThat(incoming.get(0).get("traspas_registrat").isNull()).isFalse();
        assertThat(balance()).isEqualByComparingTo("700.00");
    }

    @Test
    @DisplayName("Una transferència de la taula d'abans també es reconeix als dos extractes")
    void oldTransferIsRecognised() throws Exception {
        Account savings = secondAccount();
        send("/transfers", Map.of("data", "2026-12-10", "import", 300,
                "sourceAccount", Map.of("id", principal.getId()), "destinationAccount", Map.of("id", savings.getId())));

        // Dues línies iguals: una és la transferència, l'altra no.
        JsonNode outgoing = review("Fecha;Concepto;Importe\n10/12/2026;TRASPAS A ESTALVI;-300,00\n12/12/2026;SOFA;-300,00\n");
        JsonNode incoming = review("Fecha;Concepto;Importe\n11/12/2026;TRASPAS REBUT;300,00\n", savings);

        assertThat(outgoing.get(0).get("traspas_registrat").isNull()).isFalse();
        assertThat(outgoing.get(0).get("compte_contrapart_id").asLong()).isEqualTo(savings.getId());
        assertThat(outgoing.get(1).get("traspas_registrat").isNull()).isTrue();
        assertThat(incoming.get(0).get("compte_contrapart_id").asLong()).isEqualTo(principal.getId());
    }

    private Account secondAccount() {
        Account account = new Account();
        account.setName("Estalvi");
        account.setType("AHORRO");
        account.setCurrentBalance(BigDecimal.ZERO);
        return accountRepository.save(account);
    }

    private void send(String path, Object body) throws Exception {
        mockMvc.perform(post(path).cookie(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk());
    }

    /** El compte triat a la pantalla, que va a totes les files. */
    private static JsonNode inAccount(JsonNode rows, Account account) {
        rows.forEach(row -> ((ObjectNode) row).putObject("account").put("id", account.getId()));
        return rows;
    }

    /** Ho confirma com la pantalla: les files tal com han arribat, al compte triat. */
    private void confirm(JsonNode rows) throws Exception {
        send("/confirm-upload", rows);
    }

    private JsonNode review(String statement) throws Exception {
        return review(statement, principal);
    }

    private JsonNode review(String statement, Account account) throws Exception {
        String response = mockMvc.perform(multipart("/upload-csv")
                        .file(new MockMultipartFile("file", "extracte.csv", "text/csv",
                                statement.getBytes(StandardCharsets.UTF_8)))
                        .param("accountId", String.valueOf(account.getId()))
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
