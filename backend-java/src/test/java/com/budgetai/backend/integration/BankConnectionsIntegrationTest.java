package com.budgetai.backend.integration;

import com.budgetai.backend.bank.BankSyncService;
import com.budgetai.backend.model.Account;
import com.budgetai.backend.model.BankAccount;
import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.ImportRule;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.repository.*;
import com.budgetai.backend.support.FakeEnableBanking;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** Connectar un banc i portar-ne els moviments, amb un Enable Banking de mentida. */
@AutoConfigureMockMvc
class BankConnectionsIntegrationTest extends AbstractIntegrationTest {

    private static final FakeEnableBanking BANK = new FakeEnableBanking();
    private static final String TRANSACTIONS = "GET /accounts/uid-1/transactions";
    private static final LocalDate TODAY = LocalDate.now();

    @DynamicPropertySource
    static void bankProperties(DynamicPropertyRegistry registry) {
        registry.add("app.banks.url", BANK::url);
        registry.add("app.banks.key-directory", BANK.keyDirectory::toString);
        // Aquí només es consulta quan ho diu el test.
        registry.add("app.banks.first-check", () -> "PT24H");
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private AccountRepository accounts;
    @Autowired private CategoryRepository categories;
    @Autowired private ImportRuleRepository rules;
    @Autowired private TransactionRepository transactions;
    @Autowired private BankAccountRepository bankAccounts;
    @Autowired private BankSyncService syncService;

    private Cookie session;
    private Account principal;

    @BeforeEach
    void setUp() throws Exception {
        emptyDatabase(jdbc);
        jdbc.execute("TRUNCATE bank_connections, import_rules CASCADE");
        BANK.reset();
        BANK.on("GET /aspsps", """
                {"aspsps":[{"name":"Banc Inventat","country":"ES","maximum_consent_validity":7776000,"beta":false},
                           {"name":"Altre Banc","country":"ES","maximum_consent_validity":15552000,"beta":true}]}""");
        BANK.on("POST /auth", "{\"url\":\"https://banc.example/autoritza\",\"authorization_id\":\"a\"}");
        sessionAnswers("sessio-1", "uid-1");

        categories.save(new Category("Altres"));
        principal = account("Compte Principal", "1000.00");
        session = mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"test-user\",\"password\":\"test-password\"}"))
                .andReturn().getResponse().getCookie("budget_session");
    }

    // ---- Connectar ----

    @Test
    @DisplayName("Connectar: s'autoritza al banc, tornen els comptes i no es porta res fins que es diu on van")
    void connects() throws Exception {
        JsonNode connection = connect();

        assertThat(connection.get("banc").asString()).isEqualTo("Banc Inventat");
        assertThat(connection.get("caducada").asBoolean()).isFalse();
        JsonNode found = connection.get("comptes").get(0);
        assertThat(found.get("iban_final").asString()).isEqualTo("1234");
        assertThat(found.get("account_id").isNull()).isTrue();
        assertThat(BANK.lastAuthorization).startsWith("Bearer ");
        // El permís no passa del màxim d'aquest banc (90 dies).
        assertThat(BANK.requests).anyMatch(request -> request.startsWith("POST /auth")
                && request.contains(TODAY.plusDays(90).toString().substring(0, 7)));
        assertThat(call(post("/bank-connections/accounts/" + found.get("id").asLong() + "/sync"), null, 409)
                .get("message").asString()).contains("Abans tria a quin compte");
    }

    @Test
    @DisplayName("Només es diu que t'identifiques a la web del banc si Enable Banking ho confirma")
    void saysWhereTheCredentialsAreTyped() throws Exception {
        String redirect = "{\"psu_type\":\"personal\",\"approach\":\"REDIRECT\",\"hidden_method\":false}";
        assertThat(signsInAtBank("[" + redirect + "]")).isTrue();
        // El d'empreses i els amagats no els farà servir l'usuari.
        assertThat(signsInAtBank("[" + redirect + ",{\"psu_type\":\"business\",\"approach\":\"EMBEDDED\",\"hidden_method\":false},"
                + "{\"psu_type\":\"personal\",\"approach\":\"DECOUPLED\",\"hidden_method\":true}]")).isTrue();
        assertThat(signsInAtBank("[" + redirect + "," + redirect.replace("REDIRECT", "DECOUPLED") + "]")).isFalse();
        assertThat(signsInAtBank("[" + redirect.replace("}", ",\"credentials\":[{\"name\":\"userId\"}]}") + "]")).isFalse();
        assertThat(signsInAtBank("[]")).isFalse();
    }

    private boolean signsInAtBank(String methods) throws Exception {
        BANK.on("GET /aspsps", "{\"aspsps\":[{\"name\":\"Banc Inventat\",\"country\":\"ES\",\"auth_methods\":" + methods + "}]}");
        return call(post("/bank-connections"), Map.of("banc", "Banc Inventat", "pais", "ES"), 200)
                .get("web_del_banc").asBoolean();
    }

    @Test
    @DisplayName("Un codi que no hem demanat no s'accepta, i un de bo només serveix una vegada")
    void rejectsUnknownState() throws Exception {
        call(post("/bank-connections/finish"), Map.of("code", "codi", "state", "inventat"), 400);
        String state = start();
        call(post("/bank-connections/finish"), Map.of("code", "codi", "state", state), 200);
        call(post("/bank-connections/finish"), Map.of("code", "codi", "state", state), 400);
    }

    @Test
    @DisplayName("Sense sessió no es veu res dels bancs")
    void requiresSession() throws Exception {
        assertThat(mockMvc.perform(get("/bank-connections")).andReturn().getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("Renovar el permís conserva el compte i no torna a portar el que ja hi era")
    void renewingKeepsTheAccount() throws Exception {
        Long bankAccountId = connectAndAssign();
        BANK.on(TRANSACTIONS, statement(line(TODAY, "DBIT", "20.00", "SUPERMERCAT")));
        sync(bankAccountId);

        sessionAnswers("sessio-2", "uid-2");
        BANK.on("GET /accounts/uid-2/transactions", statement(line(TODAY, "DBIT", "20.00", "SUPERMERCAT")));
        JsonNode renewed = connect();

        assertThat(renewed.get("comptes").get(0).get("id").asLong()).isEqualTo(bankAccountId);
        assertThat(renewed.get("comptes").get(0).get("account_id").asLong()).isEqualTo(principal.getId());
        assertThat(call(get("/bank-connections"), null, 200).get("connexions").size()).isEqualTo(1);
        assertThat(sync(bankAccountId).get("saved").asInt()).isZero();
        assertThat(balance()).isEqualByComparingTo("980.00");
    }

    @Test
    @DisplayName("Dos comptes del banc no poden anar al mateix compte, i treure la connexió deixa els moviments")
    void assignmentIsExclusiveAndDeletingKeepsTransactions() throws Exception {
        Long bankAccountId = connectAndAssign();
        BankAccount other = new BankAccount();
        other.setConnection(bankAccounts.findById(bankAccountId).orElseThrow().getConnection());
        other.setIdentifier("un-altre");
        other.setUid("uid-9");
        Long otherId = bankAccounts.save(other).getId();
        call(put("/bank-connections/accounts/" + otherId), Map.of("account_id", principal.getId()), 409);

        BANK.on(TRANSACTIONS, statement(line(TODAY, "DBIT", "20.00", "SUPERMERCAT")));
        sync(bankAccountId);
        // Enable Banking no respon a l'esborrat (404): s'ha de poder treure igualment.
        call(delete("/bank-connections/" + other.getConnection().getId()), null, 204);
        assertThat(bankAccounts.count()).isZero();
        assertThat(transactions.count()).isEqualTo(1);
    }

    // ---- Portar els moviments ----

    @Test
    @DisplayName("El que és clar es desa sol, mou el saldo una vegada i totes les pàgines compten")
    void savesClearLines() throws Exception {
        Long bankAccountId = connectAndAssign();
        BANK.on(TRANSACTIONS, "{\"transactions\":[" + line(TODAY, "DBIT", "20.00", "SUPERMERCAT")
                + "],\"continuation_key\":\"a+b=&c\"}");
        BANK.on(TRANSACTIONS + "#2", statement(line(TODAY, "CRDT", "100.00", "BIZUM INVENTAT")));

        JsonNode result = sync(bankAccountId);
        assertThat(result.get("saved").asInt()).isEqualTo(2);
        assertThat(result.get("per_revisar").asInt()).isZero();
        assertThat(BANK.requests).anyMatch(request -> request.contains("continuation_key=a%2Bb%3D%26c"));
        assertThat(balance()).isEqualByComparingTo("1080.00");

        assertThat(sync(bankAccountId).get("saved").asInt()).isZero();
        assertThat(balance()).isEqualByComparingTo("1080.00");
    }

    @Test
    @DisplayName("Un moviment esborrat per l'usuari no torna")
    void deletedTransactionsStayDeleted() throws Exception {
        Long bankAccountId = connectAndAssign();
        BANK.on(TRANSACTIONS, statement(line(TODAY, "DBIT", "20.00", "SUPERMERCAT")));
        sync(bankAccountId);
        call(delete("/gastos/" + transactions.findAll().getFirst().getId()), null, 200);

        sync(bankAccountId);
        assertThat(transactions.count()).isZero();
        assertThat(balance()).isEqualByComparingTo("1000.00");
    }

    @Test
    @DisplayName("ActivoBank: l'autorització de la targeta i, dies després, el càrrec amb un altre text no es desen tots dos")
    void cardAuthorisationThenCharge() throws Exception {
        Long bankAccountId = connectAndAssign();
        BANK.on(TRANSACTIONS, statement(line(TODAY.minusDays(2), "DBIT", "34.90", "WWW BOTIGA INVENTADA")));
        sync(bankAccountId);
        assertThat(balance()).isEqualByComparingTo("965.10");

        BANK.on(TRANSACTIONS, statement(line(TODAY, "DBIT", "34.90", "COMPRA 0000 BOTIGA INV")));
        JsonNode result = sync(bankAccountId);
        assertThat(result.get("saved").asInt()).isZero();
        assertThat(result.get("per_revisar").asInt()).isEqualTo(1);
        assertThat(balance()).isEqualByComparingTo("965.10");

        JsonNode review = review(bankAccountId);
        assertThat(review.get("data").get(0).get("possible_repetit").get("descripcio").asString())
                .contains("WWW BOTIGA INVENTADA");
        closeReview(bankAccountId, review);
        assertThat(sync(bankAccountId).get("per_revisar").asInt()).isZero();
        assertThat(balance()).isEqualByComparingTo("965.10");
    }

    @Test
    @DisplayName("Si el banc envia alhora l'autorització i el càrrec, tampoc no es desen tots dos")
    void cardAuthorisationAndChargeTogether() throws Exception {
        Long bankAccountId = connectAndAssign();
        String authorisation = line(TODAY.minusDays(2), "DBIT", "34.90", "WWW BOTIGA INVENTADA");
        String charge = line(TODAY, "DBIT", "34.90", "COMPRA 0000 BOTIGA INV");
        BANK.on(TRANSACTIONS, statement(charge, authorisation));
        assertThat(sync(bankAccountId).get("saved").asInt()).isEqualTo(1);
        assertThat(review(bankAccountId).get("data").get(0).get("possible_repetit").get("descripcio").asString())
                .contains("WWW BOTIGA INVENTADA");

        // I si l'autorització ja s'havia desat en una consulta anterior i encara hi és.
        BANK.on(TRANSACTIONS, statement(line(TODAY.minusDays(8), "DBIT", "7.00", "WWW CINEMA")));
        sync(bankAccountId);
        BANK.on(TRANSACTIONS, statement(line(TODAY.minusDays(8), "DBIT", "7.00", "WWW CINEMA"),
                line(TODAY.minusDays(7), "DBIT", "7.00", "COMPRA 0000 CINEMA")));
        assertThat(sync(bankAccountId).get("saved").asInt()).isZero();
        assertThat(balance()).isEqualByComparingTo("958.10");
    }

    @Test
    @DisplayName("Un cafè igual cada dia es desa cada dia")
    void theSameAmountEveryDayIsNotARepeat() throws Exception {
        Long bankAccountId = connectAndAssign();
        BANK.on(TRANSACTIONS, statement(line(TODAY.minusDays(1), "DBIT", "1.50", "CAFETERIA")));
        sync(bankAccountId);
        BANK.on(TRANSACTIONS, statement(line(TODAY.minusDays(1), "DBIT", "1.50", "CAFETERIA"),
                line(TODAY, "DBIT", "1.50", "CAFETERIA")));
        assertThat(sync(bankAccountId).get("saved").asInt()).isEqualTo(1);
        assertThat(balance()).isEqualByComparingTo("997.00");
    }

    @Test
    @DisplayName("El que ja s'havia importat amb un CSV, amb un altre text, queda per revisar")
    void alreadyImportedFromACsv() throws Exception {
        Transaction imported = new Transaction();
        imported.setDate(TODAY.minusDays(1));
        imported.setType("EXPENSE");
        imported.setAmount(new BigDecimal("20.00"));
        imported.setOriginalConcept("TARGETA SUPER");
        imported.setVerificationHash("hash-del-csv");
        imported.setAccount(principal);
        transactions.save(imported);

        Long bankAccountId = connectAndAssign();
        BANK.on(TRANSACTIONS, statement(line(TODAY, "DBIT", "20.00", "SUPERMERCAT")));
        JsonNode result = sync(bankAccountId);
        assertThat(result.get("saved").asInt()).isZero();
        assertThat(result.get("per_revisar").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("Sense concepte o en una altra moneda no es desa sol; revisat i confirmat, sí")
    void doubtfulLinesWaitForTheUser() throws Exception {
        Long bankAccountId = connectAndAssign();
        BANK.on(TRANSACTIONS, statement(
                "{\"status\":\"BOOK\",\"booking_date\":\"" + TODAY + "\",\"credit_debit_indicator\":\"DBIT\","
                        + "\"transaction_amount\":{\"currency\":\"EUR\",\"amount\":\"-50.00\"}}",
                line(TODAY, "DBIT", "9.00", "HOTEL LLUNY").replace("EUR", "USD")));
        assertThat(sync(bankAccountId).get("per_revisar").asInt()).isEqualTo(2);
        assertThat(balance()).isEqualByComparingTo("1000.00");

        JsonNode review = review(bankAccountId);
        JsonNode dollars = rowOf(review, "9.00");
        assertThat(dollars.get("moneda_extracte").asString()).isEqualTo("USD");
        call(post("/confirm-upload"), List.of(rowOf(review, "50.00")), 200);
        closeReview(bankAccountId, review);

        assertThat(balance()).isEqualByComparingTo("950.00");
        assertThat(review(bankAccountId).get("data").size()).isZero();
        JsonNode again = sync(bankAccountId);
        assertThat(again.get("saved").asInt()).isZero();
        assertThat(again.get("per_revisar").asInt()).isZero();
    }

    @Test
    @DisplayName("Un traspàs a un altre compte connectat mou els dos saldos una sola vegada")
    void transferBetweenConnectedAccounts() throws Exception {
        Account revolut = account("Revolut", "0.00");
        ImportRule rule = new ImportRule();
        rule.setPattern("REVOLUT");
        rule.setTransferAccount(revolut);
        rules.save(rule);
        Long principalBank = connectAndAssign();
        sessionAnswers("sessio-2", "uid-2");
        BANK.on("POST /sessions", BANK_SESSION.formatted("sessio-2", validUntil(), "uid-2", "identificador-2"));
        Long revolutBank = connect().get("comptes").get(0).get("id").asLong();
        assign(revolutBank, revolut);

        // Com Trade Republic: arriba abans que l'altra pota i sense dir què és.
        String received = line(TODAY, "CRDT", "100.00", "").replace("[\"\"]", "[]");
        BANK.on("GET /accounts/uid-2/transactions", statement(received));
        BANK.on(TRANSACTIONS, statement(line(TODAY, "DBIT", "100.00", "TRANSF REVOLUT")));
        assertThat(sync(revolutBank).get("per_revisar").asInt()).isEqualTo(1);
        assertThat(sync(principalBank).get("saved").asInt()).isEqualTo(1);

        assertThat(balance()).isEqualByComparingTo("900.00");
        assertThat(accounts.findById(revolut.getId()).orElseThrow().getCurrentBalance()).isEqualByComparingTo("100.00");
        // El traspàs ja l'explica: no hi ha res per revisar.
        assertThat(review(revolutBank).get("data").size()).isZero();

        // Una altra entrada igual l'endemà ja no pot ser aquell traspàs: s'ha de preguntar.
        BANK.on("GET /accounts/uid-2/transactions",
                statement(received, received.replace(TODAY.toString(), TODAY.minusDays(1).toString())));
        assertThat(sync(revolutBank).get("per_revisar").asInt()).isEqualTo(1);
        assertThat(accounts.findById(revolut.getId()).orElseThrow().getCurrentBalance()).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("Una categoria que és un grup no es desa sola ni fa perdre la resta")
    void groupCategoryWaits() throws Exception {
        Category group = categories.save(new Category("Grup"));
        Category leaf = new Category("Fulla");
        leaf.setParentId(group.getId());
        categories.save(leaf);
        ImportRule rule = new ImportRule();
        rule.setPattern("QUOTA");
        rule.setMarksExcluded(false);
        rule.setCategoryName("Grup");
        rules.save(rule);
        Long bankAccountId = connectAndAssign();
        BANK.on(TRANSACTIONS, statement(line(TODAY, "DBIT", "10.00", "QUOTA CLUB"), line(TODAY, "DBIT", "5.00", "PA")));

        JsonNode result = sync(bankAccountId);
        assertThat(result.get("saved").asInt()).isEqualTo(1);
        assertThat(result.get("per_revisar").asInt()).isEqualTo(1);
        assertThat(balance()).isEqualByComparingTo("995.00");
    }

    // ---- Quan el banc falla ----

    @Test
    @DisplayName("Massa consultes, permís caducat o un error: es diu, no es mou res i es recorda")
    void failuresAreExplained() throws Exception {
        Long bankAccountId = connectAndAssign();
        String path = "/bank-connections/accounts/" + bankAccountId + "/sync";

        BANK.fail(TRANSACTIONS, 429, "{\"error\":\"ASPSP_RATE_LIMIT_EXCEEDED\"}");
        assertThat(call(post(path), null, 409).get("message").asString()).contains("no admet més consultes");
        assertThat(bankAccounts.findById(bankAccountId).orElseThrow().getLastError()).isEqualTo("LIMIT");

        BANK.fail(TRANSACTIONS, 400, "{\"error\":\"ASPSP_ERROR\",\"message\":\"dades privades\"}");
        assertThat(call(post(path), null, 409).get("message").asString())
                .contains("ASPSP_ERROR").doesNotContain("dades privades");

        BANK.fail(TRANSACTIONS, 401, "{\"error\":\"EXPIRED_SESSION\"}");
        assertThat(call(post(path), null, 409).get("message").asString()).contains("ha caducat");
        assertThat(call(get("/bank-connections"), null, 200).get("connexions").get(0).get("caducada").asBoolean()).isTrue();
        assertThat(balance()).isEqualByComparingTo("1000.00");
    }

    @Test
    @DisplayName("Sol, cada compte es consulta com a molt cada vuit hores")
    void scheduledSyncRespectsTheLimit() throws Exception {
        Long bankAccountId = connectAndAssign();
        BANK.on(TRANSACTIONS, statement(line(TODAY, "DBIT", "20.00", "SUPERMERCAT")));
        syncService.syncDue();
        syncService.syncDue();
        assertThat(transactionRequests()).isEqualTo(1);
        assertThat(balance()).isEqualByComparingTo("980.00");

        BankAccount bankAccount = bankAccounts.findById(bankAccountId).orElseThrow();
        bankAccount.setLastAttemptAt(Instant.now().minus(Duration.ofHours(8)));
        bankAccounts.save(bankAccount);
        syncService.syncDue();
        assertThat(transactionRequests()).isEqualTo(2);
    }

    // ---- Eines ----

    private static final String BANK_SESSION = """
            {"session_id":"%s","access":{"valid_until":"%s"},"accounts":[
              {"uid":"%s","identification_hash":"%s","name":"Compte corrent",
               "account_id":{"iban":"ES0000000000000000001234"},"currency":"EUR"}]}""";

    private static String validUntil() {
        return Instant.now().plus(Duration.ofDays(90)).toString().replace("Z", "+00:00");
    }

    private static void sessionAnswers(String sessionId, String uid) {
        BANK.on("POST /sessions", BANK_SESSION.formatted(sessionId, validUntil(), uid, "identificador-1"));
    }

    private static String line(LocalDate date, String indicator, String amount, String concept) {
        return """
                {"status":"BOOK","booking_date":"%s","credit_debit_indicator":"%s",
                 "transaction_amount":{"currency":"EUR","amount":"%s"},"remittance_information":["%s"]}"""
                .formatted(date, indicator, amount, concept);
    }

    private static String statement(String... lines) {
        return "{\"transactions\":[" + String.join(",", Arrays.asList(lines)) + "],\"continuation_key\":null}";
    }

    private static long transactionRequests() {
        return BANK.requests.stream().filter(request -> request.startsWith(TRANSACTIONS)).count();
    }

    private Account account(String name, String balance) {
        Account account = new Account();
        account.setName(name);
        account.setType("CORRIENTE");
        account.setCurrentBalance(new BigDecimal(balance));
        return accounts.save(account);
    }

    private String start() throws Exception {
        call(post("/bank-connections"), Map.of("banc", "Banc Inventat", "pais", "ES"), 200);
        String request = BANK.requests.stream().filter(sent -> sent.startsWith("POST /auth")).toList().getLast();
        Matcher state = Pattern.compile("\"state\":\"([^\"]+)\"").matcher(request);
        assertThat(state.find()).isTrue();
        return state.group(1);
    }

    private JsonNode connect() throws Exception {
        return call(post("/bank-connections/finish"), Map.of("code", "codi", "state", start()), 200);
    }

    private Long connectAndAssign() throws Exception {
        Long bankAccountId = connect().get("comptes").get(0).get("id").asLong();
        assign(bankAccountId, principal);
        return bankAccountId;
    }

    private void assign(Long bankAccountId, Account account) throws Exception {
        call(put("/bank-connections/accounts/" + bankAccountId),
                Map.of("account_id", account.getId(), "des_de", TODAY.minusDays(30).toString()), 200);
    }

    private JsonNode sync(Long bankAccountId) throws Exception {
        return call(post("/bank-connections/accounts/" + bankAccountId + "/sync"), null, 200);
    }

    private JsonNode review(Long bankAccountId) throws Exception {
        return call(get("/bank-connections/accounts/" + bankAccountId + "/review"), null, 200);
    }

    private void closeReview(Long bankAccountId, JsonNode review) throws Exception {
        call(post("/bank-connections/accounts/" + bankAccountId + "/reviewed"),
                Map.of("fins_a", review.get("fins_a").asLong()), 204);
    }

    private static JsonNode rowOf(JsonNode review, String amount) {
        for (JsonNode row : review.get("data")) {
            if (row.get("cost").decimalValue().compareTo(new BigDecimal(amount)) == 0) return row;
        }
        throw new AssertionError("No hi ha cap línia de " + amount);
    }

    private BigDecimal balance() {
        return accounts.findById(principal.getId()).orElseThrow().getCurrentBalance();
    }

    private JsonNode call(MockHttpServletRequestBuilder request, Object body, int expectedStatus) throws Exception {
        request.cookie(session);
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        var response = mockMvc.perform(request).andReturn().getResponse();
        String text = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(response.getStatus()).as(text).isEqualTo(expectedStatus);
        return text.isBlank() ? null : objectMapper.readTree(text);
    }
}
