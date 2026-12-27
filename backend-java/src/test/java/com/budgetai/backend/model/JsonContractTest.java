package com.budgetai.backend.model;

import com.budgetai.backend.controller.BankConnectionController;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Fixa els noms dels camps JSON que el frontend consumeix.
 *
 * Aquests tests existeixen perquè el frontend llegia camps que el backend no
 * ha produït mai. Un camp que no existeix en JavaScript és `undefined`, no un
 * error, així que la interfície ensenyava zeros i graelles buides sense que
 * res petés: l'única manera d'adonar-se'n era mirar-ho a ull.
 *
 * Si algú reanomena una propietat aquí, aquests tests han de fallar. Quan
 * fallin, cal actualitzar també el frontend que la llegeix.
 */
class JsonContractTest {

    // Les entitats porten LocalDate i LocalDateTime. Jackson 3 ja porta
    // java.time i escriu les dates com a text (2026-10-05), com Spring Boot.
    private final ObjectMapper mapper = JsonMapper.builder().build();

    @Test
    @DisplayName("Account: el frontend llegeix nom, tipus, saldo_actual, moneda, activa i color")
    void accountKeys() throws Exception {
        Account account = new Account();
        account.setName("Compte Principal");
        account.setType("CORRIENTE");
        account.setCurrentBalance(new BigDecimal("112.97"));
        account.setCurrency("EUR");
        account.setActive(true);
        account.setColor("#4CAF50");

        JsonNode json = mapper.valueToTree(account);

        assertThat(json.has("nom")).isTrue();
        assertThat(json.has("tipus")).isTrue();
        assertThat(json.has("saldo_actual")).isTrue();
        assertThat(json.has("moneda")).isTrue();
        assertThat(json.has("activa")).isTrue();
        assertThat(json.has("color")).isTrue();

        assertThat(json.get("nom").asText()).isEqualTo("Compte Principal");
        assertThat(json.get("saldo_actual").asText()).isEqualTo("112.97");
    }

    @Test
    @DisplayName("FinancialGoal: nom, quantitat_objectiu i quantitat_actual, no name/target_amount")
    void goalKeys() throws Exception {
        FinancialGoal goal = new FinancialGoal();
        goal.setName("Viatge");
        goal.setTargetAmount(new BigDecimal("1500.00"));
        goal.setCurrentAmount(new BigDecimal("250.00"));
        goal.setTargetDate(LocalDate.of(2026, 12, 31));

        JsonNode json = mapper.valueToTree(goal);

        assertThat(json.has("nom")).isTrue();
        assertThat(json.has("quantitat_objectiu")).isTrue();
        assertThat(json.has("quantitat_actual")).isTrue();
        assertThat(json.has("data_objectiu")).isTrue();
        assertThat(json.has("progres_percentatge")).isTrue();

        // Els noms que el formulari feia servir per error: enviar-los feia que
        // Jackson els descartés i la inserció petava amb un 500, perquè
        // quantitat_objectiu és NOT NULL.
        assertThat(json.has("name")).isFalse();
        assertThat(json.has("target_amount")).isFalse();
        assertThat(json.has("current_amount")).isFalse();
        assertThat(json.has("deadline")).isFalse();
    }

    @Test
    @DisplayName("FinancialGoal: es pot crear des del JSON que envia el formulari")
    void goalDeserializesFromFormPayload() throws Exception {
        String payload = """
            {"nom":"Viatge","quantitat_objectiu":1500.00,"data_objectiu":"2026-12-31"}
            """;

        FinancialGoal goal = mapper.readValue(payload, FinancialGoal.class);

        assertThat(goal.getName()).isEqualTo("Viatge");
        assertThat(goal.getTargetAmount()).isEqualByComparingTo("1500.00");
        assertThat(goal.getTargetDate()).isEqualTo(LocalDate.of(2026, 12, 31));
    }

    @Test
    @DisplayName("Transfer: els comptes són sourceAccount i destinationAccount")
    void transferKeys() throws Exception {
        Account source = new Account();
        source.setName("Origen");
        Account destination = new Account();
        destination.setName("Destí");

        Transfer transfer = new Transfer();
        transfer.setSourceAccount(source);
        transfer.setDestinationAccount(destination);
        transfer.setAmount(new BigDecimal("25.50"));
        transfer.setDate(LocalDate.of(2026, 8, 5));

        JsonNode json = mapper.valueToTree(transfer);

        assertThat(json.has("sourceAccount")).isTrue();
        assertThat(json.has("destinationAccount")).isTrue();
        assertThat(json.has("import")).isTrue();
        assertThat(json.has("data")).isTrue();

        // Els noms de les columnes de la base de dades no són els del JSON.
        // El formulari els enviava i crear una transferència no funcionava mai.
        assertThat(json.has("account_origen_id")).isFalse();
        assertThat(json.has("account_desti_id")).isFalse();
    }

    @Test
    @DisplayName("Transfer: es pot crear des del JSON que envia el formulari")
    void transferDeserializesFromFormPayload() throws Exception {
        String payload = """
            {"sourceAccount":{"id":1},"destinationAccount":{"id":2},
             "import":25.50,"data":"2026-08-05","descripcio":"prova"}
            """;

        Transfer transfer = mapper.readValue(payload, Transfer.class);

        assertThat(transfer.getSourceAccount().getId()).isEqualTo(1L);
        assertThat(transfer.getDestinationAccount().getId()).isEqualTo(2L);
        assertThat(transfer.getAmount()).isEqualByComparingTo("25.50");
    }

    @Test
    @DisplayName("Transaction: l'import és 'cost' i la data és 'data'")
    void transactionKeys() throws Exception {
        Transaction transaction = new Transaction();
        transaction.setAmount(new BigDecimal("45.30"));
        transaction.setDate(LocalDate.of(2026, 2, 15));
        transaction.setType("EXPENSE");
        transaction.setCompanyName("CONDIS");
        transaction.setCategoryName("Menjar i supermercat");

        JsonNode json = mapper.valueToTree(transaction);

        assertThat(json.has("cost")).isTrue();
        assertThat(json.has("data")).isTrue();
        assertThat(json.has("empresa")).isTrue();
        assertThat(json.has("categoria")).isTrue();
        assertThat(json.has("descripcio_curta")).isTrue();

        // Sobre l'import es comprova la sortida real: valueToTree normalitza
        // el BigDecimal i li lleva el zero final, cosa que no passa en
        // serialitzar de debò.
        assertThat(mapper.writeValueAsString(transaction)).contains("\"cost\":45.30");
        assertThat(json.get("data").asText()).isEqualTo("2026-02-15");

        // El hash no ha de sortir mai cap al client.
        assertThat(json.has("verificationHash")).isFalse();
        assertThat(json.has("hash_verificacio")).isFalse();
    }

    @Test
    @DisplayName("Transaction: el deute vinculat surt com a deute_id, no com l'objecte sencer")
    void transactionExposesDebtId() throws Exception {
        Debt debt = new Debt();
        debt.setId(4L);
        debt.setName("Germà");
        Transaction transaction = new Transaction();
        transaction.setDebt(debt);

        JsonNode json = mapper.valueToTree(transaction);

        assertThat(json.get("deute_id").asLong()).isEqualTo(4L);
        // El deute porta els seus moviments: si el moviment portés el deute
        // sencer, la resposta seria un cercle.
        assertThat(json.has("debt")).isFalse();
        assertThat(json.has("debtId")).isFalse();
    }

    @Test
    @DisplayName("Transaction: categoria_dubtosa surt per a la revisió, i no es llegeix de la petició")
    void doubtfulCategoryKey() throws Exception {
        Transaction transaction = new Transaction();
        transaction.setDoubtfulCategory(true);

        assertThat(mapper.valueToTree(transaction).get("categoria_dubtosa").asBoolean()).isTrue();
        assertThat(mapper.readValue("{\"categoria_dubtosa\":true}", Transaction.class).getDoubtfulCategory()).isNull();
    }

    @Test
    @DisplayName("Transaction: el rebut del deute que paga surt i es llegeix com a deute_rebut")
    void transactionDebtReceipt() throws Exception {
        Transaction transaction = new Transaction();
        transaction.setDebtReceipt(LocalDate.of(2026, 10, 8));

        JsonNode json = mapper.valueToTree(transaction);

        assertThat(json.get("deute_rebut").asText()).isEqualTo("2026-10-08");
        assertThat(json.has("debtReceipt")).isFalse();
        assertThat(mapper.readValue("{\"deute_rebut\":\"2026-10-08\"}", Transaction.class).getDebtReceipt())
                .isEqualTo(LocalDate.of(2026, 10, 8));
    }

    @Test
    @DisplayName("Transaction: l'altre compte d'un traspàs surt i es llegeix com a compte_contrapart_id")
    void transactionExposesCounterpartAccountId() throws Exception {
        Account revolut = new Account();
        revolut.setId(7L);
        revolut.setName("Revolut");
        Transaction transfer = new Transaction();
        transfer.setCounterpartAccount(revolut);

        JsonNode json = mapper.valueToTree(transfer);
        assertThat(json.get("compte_contrapart_id").asLong()).isEqualTo(7L);
        assertThat(json.has("counterpartAccount")).isFalse();
        assertThat(json.has("transfer")).isFalse();

        assertThat(mapper.readValue("{\"compte_contrapart_id\":7}", Transaction.class)
                .getCounterpartAccount().getId()).isEqualTo(7L);
        // Un negatiu vol dir "ja no és un traspàs", com deute_id.
        assertThat(mapper.readValue("{\"compte_contrapart_id\":-1}", Transaction.class)
                .getCounterpartAccount().getId()).isEqualTo(-1L);
        assertThat(mapper.readValue("{\"cost\":10}", Transaction.class).getCounterpartAccount()).isNull();
    }

    @Test
    @DisplayName("ImportRule: el compte d'un traspàs surt i es llegeix com a compte_traspas_id")
    void importRuleExposesTransferAccountId() throws Exception {
        ImportRule rule = mapper.readValue("{\"patro\":\"REVOLUT\",\"compte_traspas_id\":7}", ImportRule.class);
        assertThat(rule.getTransferAccount().getId()).isEqualTo(7L);

        JsonNode json = mapper.valueToTree(rule);
        assertThat(json.get("compte_traspas_id").asLong()).isEqualTo(7L);
        assertThat(json.has("transferAccount")).isFalse();
    }

    @Test
    @DisplayName("Transaction: deute_id es llegeix del formulari, i un negatiu vol dir desvincular")
    void transactionReadsDebtId() throws Exception {
        Transaction linked = mapper.readValue("{\"deute_id\":4}", Transaction.class);
        Transaction unlinked = mapper.readValue("{\"deute_id\":-1}", Transaction.class);
        Transaction untouched = mapper.readValue("{\"cost\":10}", Transaction.class);

        assertThat(linked.getDebt().getId()).isEqualTo(4L);
        assertThat(unlinked.getDebt().getId()).isEqualTo(-1L);
        assertThat(untouched.getDebt()).isNull();
    }

    @Test
    @DisplayName("Debt: els noms que llegeix la pestanya de deutes")
    void debtKeys() throws Exception {
        Debt debt = new Debt();
        debt.setName("Germà, portàtil");
        debt.setDirection(Debt.I_OWE);
        debt.setAmount(new BigDecimal("1000.00"));
        debt.setDate(LocalDate.of(2026, 9, 10));
        debt.setRepaymentPlan(Debt.PLAN_INSTALLMENTS);
        debt.setInstallment(new BigDecimal("100.00"));
        debt.setFrequency("MENSUAL");
        debt.setFirstPaymentDate(LocalDate.of(2026, 10, 1));
        debt.setRepaid(new BigDecimal("250.00"));
        debt.setOverdue(new BigDecimal("50.00"));
        debt.setDiscounted(new BigDecimal("100.00"));
        debt.setNextPayment(new Debt.Installment(LocalDate.of(2026, 12, 1), new BigDecimal("50.00"),
                new BigDecimal("50.00"), "PARCIAL", true));
        debt.setSchedule(java.util.List.of(
                new Debt.Installment(LocalDate.of(2026, 10, 1), new BigDecimal("100.00"),
                        new BigDecimal("100.00"), "PAGAT", false)));
        debt.setMovements(java.util.List.of());

        JsonNode json = mapper.valueToTree(debt);

        for (String key : new String[] {"nom", "direccio", "import", "data", "forma_retorn", "quota",
                "frequencia", "data_primer_pagament", "category", "notes", "retornat", "pendent",
                "saldat", "endarrerit", "proper_pagament", "calendari", "moviments", "descomptat",
                "persona", "saldat_a_ma", "pagat_a_ma"}) {
            assertThat(json.has(key)).as(key).isTrue();
        }
        // El descomptat es resta del que queda, però "import" segueix sent el
        // que es va deixar.
        assertThat(json.get("pendent").decimalValue()).isEqualByComparingTo("650.00");
        assertThat(json.get("import").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(json.get("saldat").asBoolean()).isFalse();
        assertThat(json.get("data_primer_pagament").asText()).isEqualTo("2026-10-01");

        JsonNode installment = json.get("calendari").get(0);
        assertThat(installment.get("data").asText()).isEqualTo("2026-10-01");
        assertThat(installment.has("import")).isTrue();
        assertThat(installment.has("pagat")).isTrue();
        assertThat(installment.get("estat").asText()).isEqualTo("PAGAT");
        assertThat(installment.get("eliminable").asBoolean()).isFalse();
        assertThat(json.get("proper_pagament").get("data").asText()).isEqualTo("2026-12-01");

        // Els noms Java no s'exposen.
        assertThat(json.has("amount")).isFalse();
        assertThat(json.has("repaymentPlan")).isFalse();
        assertThat(json.has("repaid")).isFalse();
        assertThat(json.has("pending")).isFalse();
        assertThat(json.has("owedByMe")).isFalse();
        assertThat(json.has("discounted")).isFalse();
        assertThat(installment.has("removable")).isFalse();
    }

    @Test
    @DisplayName("Debt: es crea des del JSON del formulari, i el que es calcula no es pot escriure")
    void debtDeserializesFromFormPayload() throws Exception {
        String payload = """
            {"nom":"Joan, sopar","direccio":"EM_DEUEN","import":45.50,"data":"2026-09-20",
             "forma_retorn":"UNIC","data_primer_pagament":"2026-10-01","category":{"id":3},
             "retornat":999,"descomptat":999}
            """;

        Debt debt = mapper.readValue(payload, Debt.class);

        assertThat(debt.getName()).isEqualTo("Joan, sopar");
        assertThat(debt.getDirection()).isEqualTo(Debt.OWED_TO_ME);
        assertThat(debt.getAmount()).isEqualByComparingTo("45.50");
        assertThat(debt.getRepaymentPlan()).isEqualTo(Debt.PLAN_SINGLE);
        assertThat(debt.getFirstPaymentDate()).isEqualTo(LocalDate.of(2026, 10, 1));
        assertThat(debt.getCategory().getId()).isEqualTo(3L);
        // El retornat surt dels moviments, i el descomptat dels rebuts trets:
        // el que digui la petició no compta.
        assertThat(debt.getRepaid()).isNull();
        assertThat(debt.getDiscounted()).isNull();
    }

    @Test
    @DisplayName("TransactionPart: els noms que llegeix el formulari de dividir")
    void transactionPartKeys() throws Exception {
        Category category = new Category("Trade Republic");
        category.setId(3L);
        Debt debt = new Debt();
        debt.setId(5L);
        TransactionPart part = new TransactionPart();
        part.setTransaction(new Transaction());
        part.setAmount(new BigDecimal("100.00"));
        part.setCategory(category);
        part.setExcludedFromBudget(true);
        part.setDebt(debt);
        part.setDescription("Autopréstec");

        JsonNode json = mapper.valueToTree(part);

        for (String key : new String[] {"import", "category", "exclos_pressupost", "deute_id", "descripcio"}) {
            assertThat(json.has(key)).as(key).isTrue();
        }
        assertThat(json.get("deute_id").asLong()).isEqualTo(5L);
        assertThat(json.get("exclos_pressupost").asBoolean()).isTrue();
        // La part viatja dins del seu moviment: portar-lo faria un cercle.
        assertThat(json.has("transaction")).isFalse();
        assertThat(json.has("amount")).isFalse();
        assertThat(json.has("debt")).isFalse();
        assertThat(json.has("excludedFromBudget")).isFalse();
    }

    @Test
    @DisplayName("TransactionPart: es llegeix del JSON que envia el formulari de dividir")
    void transactionPartDeserializesFromFormPayload() throws Exception {
        String payload = """
            {"import":100.50,"category":{"id":3},"exclos_pressupost":true,"deute_id":5,"descripcio":"seguro"}
            """;

        TransactionPart part = mapper.readValue(payload, TransactionPart.class);

        assertThat(part.getAmount()).isEqualByComparingTo("100.50");
        assertThat(part.getCategory().getId()).isEqualTo(3L);
        assertThat(part.getExcludedFromBudget()).isTrue();
        assertThat(part.getDebt().getId()).isEqualTo(5L);
        assertThat(part.getDescription()).isEqualTo("seguro");
    }

    @Test
    @DisplayName("Transaction: les parts surten com a 'parts' i es llegeixen de la revisió d'un extracte")
    void transactionExposesAndReadsParts() throws Exception {
        TransactionPart part = new TransactionPart();
        part.setAmount(new BigDecimal("40.00"));
        Transaction transaction = new Transaction();
        transaction.setParts(java.util.List.of(part));

        JsonNode json = mapper.valueToTree(transaction);
        // El que envia la pantalla de revisió en confirmar un moviment dividit.
        Transaction fromReview = mapper.readValue(
                "{\"cost\":100,\"parts\":[{\"import\":60,\"category\":{\"id\":3}},"
                        + "{\"import\":40,\"category\":{\"id\":4},\"exclos_pressupost\":true}]}",
                Transaction.class);

        assertThat(json.get("parts").get(0).get("import").decimalValue()).isEqualByComparingTo("40.00");
        assertThat(fromReview.getParts()).hasSize(2);
        assertThat(fromReview.getParts().get(1).getExcludedFromBudget()).isTrue();
        assertThat(fromReview.getParts().get(0).getCategory().getId()).isEqualTo(3L);
    }

    @Test
    @DisplayName("Debt: els moviments vinculats porten els noms d'un moviment, i diuen si són una part i si compten")
    void debtMovementKeys() throws Exception {
        Debt debt = new Debt();
        debt.setMovements(java.util.List.of(new Debt.Movement(
                10L, LocalDate.of(2026, 10, 5), "EXPENSE", new BigDecimal("100.00"),
                "Trade Republic", "Autopréstec", true, true, LocalDate.of(2026, 10, 8), true)));

        JsonNode movement = mapper.valueToTree(debt).get("moviments").get(0);

        for (String key : new String[] {"id", "data", "type", "cost", "empresa", "descripcio_curta", "es_part",
                "exclos_pressupost", "rebut", "rebut_triat"}) {
            assertThat(movement.has(key)).as(key).isTrue();
        }
        assertThat(movement.get("data").asText()).isEqualTo("2026-10-05");
        assertThat(movement.get("es_part").asBoolean()).isTrue();
        // El Bizum que arriba tard només s'ofereix per als deutes que no compten.
        assertThat(movement.get("exclos_pressupost").asBoolean()).isTrue();
        assertThat(movement.get("rebut").asText()).isEqualTo("2026-10-08");
        assertThat(movement.get("rebut_triat").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("Debt: la persona surt amb id i nom, i marcat com a pagat a mà no queda res pendent")
    void debtPersonAndManualSettlement() throws Exception {
        Debt debt = new Debt();
        debt.setAmount(new BigDecimal("15.00"));
        debt.setRepaid(new BigDecimal("5.00"));
        Person joan = new Person("Joan");
        joan.setId(3L);
        debt.setPerson(joan);
        debt.setManuallySettledOn(LocalDate.of(2026, 12, 12));

        JsonNode json = mapper.valueToTree(debt);
        assertThat(json.get("persona").get("id").asLong()).isEqualTo(3L);
        assertThat(json.get("persona").get("nom").asString()).isEqualTo("Joan");
        assertThat(json.get("saldat_a_ma").asString()).isEqualTo("2026-12-12");
        assertThat(json.get("pendent").decimalValue()).isEqualByComparingTo("0");
        assertThat(json.get("pagat_a_ma").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(json.get("saldat").asBoolean()).isTrue();

        // Una petició pot portar la persona només pel nom, i no pot marcar-lo com a pagat.
        Debt request = mapper.readValue("{\"persona\": {\"nom\": \"Marta\"}, \"saldat_a_ma\": \"2026-01-01\"}", Debt.class);
        assertThat(request.getPerson().getName()).isEqualTo("Marta");
        assertThat(request.getManuallySettledOn()).isNull();
    }

    @Test
    @DisplayName("SharedExpense: deutors amb persona, import i cobraments; cobrament_deutor a la fila del Bizum")
    void sharedExpenseDebtors() throws Exception {
        Transaction payment = mapper.readValue("""
                {"despesa_compartida": {"clau": "fila-0", "nom": "Sopar",
                  "deutors": [{"persona": {"nom": "Joan"}, "import": 15, "cobraments": [7]}]}}""", Transaction.class);
        SharedExpense.Debtor debtor = payment.getSharedExpense().debtors().get(0);
        assertThat(debtor.person().getName()).isEqualTo("Joan");
        assertThat(debtor.amount()).isEqualByComparingTo("15");
        assertThat(debtor.repaymentIds()).containsExactly(7L);

        Transaction bizum = mapper.readValue("{\"cobrament_de\": \"fila-0\", \"cobrament_deutor\": 1}", Transaction.class);
        assertThat(bizum.getRepaysDebtorIndex()).isEqualTo(1);
        assertThat(mapper.valueToTree(bizum).has("cobrament_deutor")).isFalse();
    }

    @Test
    @DisplayName("Budget: quantitat_limit i gasto_actual")
    void budgetKeys() throws Exception {
        Budget budget = new Budget();
        budget.setLimitAmount(new BigDecimal("300.00"));
        budget.setCurrentSpent(new BigDecimal("120.50"));
        budget.setPeriodStart(LocalDate.of(2026, 8, 1));
        budget.setPeriodEnd(LocalDate.of(2026, 8, 31));

        JsonNode json = mapper.valueToTree(budget);

        assertThat(json.has("quantitat_limit")).isTrue();
        assertThat(json.has("gasto_actual")).isTrue();
        assertThat(json.has("periode_inici")).isTrue();
        assertThat(json.has("periode_fi")).isTrue();
    }

    @Test
    @DisplayName("Category: parent_id i tipus_cost per a l'arbre de categories")
    void categoryHierarchyKeys() throws Exception {
        Category category = new Category();
        category.setName("Assegurança cotxe");
        category.setParentId(7L);
        category.setCostType(Category.FIXED);

        JsonNode json = mapper.valueToTree(category);

        assertThat(json.has("nom")).isTrue();
        assertThat(json.has("parent_id")).isTrue();
        assertThat(json.has("tipus_cost")).isTrue();
        assertThat(json.has("es_fix")).isTrue();

        assertThat(json.get("parent_id").asLong()).isEqualTo(7L);
        assertThat(json.get("tipus_cost").asText()).isEqualTo("FIXED");
        assertThat(json.get("es_fix").asBoolean()).isTrue();

        // Els noms en anglès no s'exposen.
        assertThat(json.has("parentId")).isFalse();
        assertThat(json.has("costType")).isFalse();
    }

    @Test
    @DisplayName("Category: una categoria de primer nivell té parent_id nul")
    void rootCategoryHasNullParent() throws Exception {
        Category category = new Category("Gastos passius");

        JsonNode json = mapper.valueToTree(category);

        assertThat(json.get("parent_id").isNull()).isTrue();
        // Sense naturalesa declarada no és fixa: compta com a variable.
        assertThat(json.get("es_fix").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("Category: es pot crear des del JSON que envia el formulari")
    void categoryDeserializesFromFormPayload() throws Exception {
        String payload = """
            {"nom":"Combustible","parent_id":3,"tipus_cost":"VARIABLE"}
            """;

        Category category = mapper.readValue(payload, Category.class);

        assertThat(category.getName()).isEqualTo("Combustible");
        assertThat(category.getParentId()).isEqualTo(3L);
        assertThat(category.getCostType()).isEqualTo("VARIABLE");
    }

    @Test
    @DisplayName("RecurringTransaction exposa el prorrateig mensual")
    void recurringExposesProratedAmount() throws Exception {
        RecurringTransaction recurring = new RecurringTransaction();
        recurring.setName("Assegurança");
        recurring.setAmount(new BigDecimal("600.00"));
        recurring.setFrequency("ANUAL");
        recurring.setType("EXPENSE");

        JsonNode json = mapper.valueToTree(recurring);

        assertThat(json.has("import")).isTrue();
        assertThat(json.has("frequencia")).isTrue();
        assertThat(json.has("prorrateig_mensual")).isTrue();
        assertThat(json.get("prorrateig_mensual").decimalValue()).isEqualByComparingTo("50.00");
    }

    @Test
    @DisplayName("RecurringTransaction exposa la vigència com a vigent_des_de i vigent_fins")
    void recurringExposesValidity() throws Exception {
        RecurringTransaction recurring = new RecurringTransaction();
        recurring.setValidFrom(java.time.LocalDate.of(2026, 3, 1));
        recurring.setValidUntil(java.time.LocalDate.of(2026, 4, 30));

        JsonNode json = mapper.valueToTree(recurring);

        // El menú de costos fixos les llegeix per dir des de quan val cada import.
        assertThat(json.get("vigent_des_de").asText()).isEqualTo("2026-03-01");
        assertThat(json.get("vigent_fins").asText()).isEqualTo("2026-04-30");
    }

    @Test
    @DisplayName("Settings és l'única entitat en camelCase; queda documentat aquí")
    void settingsKeysAreCamelCase() throws Exception {
        Settings settings = new Settings();
        settings.setUserName("Usuario");
        settings.setNotificationsExpenses(true);

        JsonNode json = mapper.valueToTree(settings);

        // A diferència de la resta de models, Settings no porta @JsonProperty.
        // El frontend llegia user_name i notifications_expenses, que no
        // existeixen. Si algun dia s'unifica el criteri, aquest test fallarà i
        // caldrà actualitzar loadAppState() a api.js.
        assertThat(json.has("userName")).isTrue();
        assertThat(json.has("notificationsExpenses")).isTrue();
        assertThat(json.has("user_name")).isFalse();
        assertThat(json.has("notifications_expenses")).isFalse();
    }

    @Test
    @DisplayName("Despesa compartida a la importació: el pagament porta despesa_compartida i els Bizums cobrament_de")
    void importRowsCarryTheSharedExpense() throws Exception {
        Transaction payment = mapper.readValue(
                "{\"despesa_compartida\":{\"clau\":\"sopar\",\"nom\":\"Sopar\",\"part_meva\":10}}", Transaction.class);
        Transaction repayment = mapper.readValue("{\"cobrament_de\":\"sopar\"}", Transaction.class);

        assertThat(payment.getSharedExpense().key()).isEqualTo("sopar");
        assertThat(payment.getSharedExpense().name()).isEqualTo("Sopar");
        assertThat(payment.getSharedExpense().myShare()).isEqualByComparingTo("10");
        assertThat(repayment.getRepaysSharedExpense()).isEqualTo("sopar");
        // Només a la petició: no surten mai cap al navegador.
        JsonNode json = mapper.readTree(mapper.writeValueAsString(payment));
        assertThat(json.has("despesa_compartida")).isFalse();
        assertThat(json.has("cobrament_de")).isFalse();
    }

    @Test
    @DisplayName("Bancs connectats: els noms que llegeixen Importar i el tauler")
    void bankConnectionKeys() {
        var account = new BankConnectionController.BankAccountView(1L, "Compte", "1234", "EUR", 2L,
                LocalDate.of(2026, 12, 1), Instant.EPOCH, "LIMIT", 3);
        var connection = new BankConnectionController.ConnectionView(4L, "Banc Inventat", "ES", Instant.EPOCH, true,
                List.of(account));

        JsonNode overview = mapper.valueToTree(new BankConnectionController.Overview(true, List.of(connection)));

        assertThat(overview.propertyNames()).containsExactlyInAnyOrder("configurat", "connexions");
        assertThat(overview.get("connexions").get(0).propertyNames())
                .containsExactlyInAnyOrder("id", "banc", "pais", "valid_fins", "caducada", "comptes");
        assertThat(overview.get("connexions").get(0).get("comptes").get(0).propertyNames())
                .containsExactlyInAnyOrder("id", "nom", "iban_final", "moneda", "account_id", "des_de", "actualitzat",
                        "error", "per_revisar");
        assertThat(mapper.<JsonNode>valueToTree(new BankConnectionController.BankView("Banc", true)).propertyNames())
                .containsExactlyInAnyOrder("nom", "proves");
        assertThat(mapper.<JsonNode>valueToTree(new BankConnectionController.AuthorizationView("https://", true)).propertyNames())
                .containsExactlyInAnyOrder("url", "web_del_banc");
        assertThat(mapper.<JsonNode>valueToTree(new BankConnectionController.ReviewView(2L, List.of(), 9)).propertyNames())
                .containsExactlyInAnyOrder("account_id", "data", "fins_a");
    }

    @Test
    @DisplayName("Els imports se serialitzen amb dos decimals exactes, sense soroll binari")
    void amountsHaveNoFloatingPointNoise() throws Exception {
        Account account = new Account();
        // Aquest és el valor que hi havia realment desat a la base de dades
        // quan els imports eren Double.
        account.setCurrentBalance(new BigDecimal("112.97"));

        String json = mapper.writeValueAsString(account);

        assertThat(json).contains("\"saldo_actual\":112.97");
        assertThat(json).doesNotContain("112.97000000000018");
    }
}
