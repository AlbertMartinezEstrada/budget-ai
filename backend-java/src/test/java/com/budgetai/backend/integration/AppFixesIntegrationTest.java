package com.budgetai.backend.integration;

import com.budgetai.backend.model.Account;
import com.budgetai.backend.model.Budget;
import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.Debt;
import com.budgetai.backend.model.FinancialGoal;
import com.budgetai.backend.model.ImportRule;
import com.budgetai.backend.model.RecurringTransaction;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.repository.*;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Els errors trobats provant tota l'aplicació amb casos d'ús, per HTTP i com
 * els fa la pantalla. Cap no donava un error que expliqués què passava.
 */
@AutoConfigureMockMvc
class AppFixesIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private RecurringTransactionRepository recurringRepository;
    @Autowired private BudgetRepository budgetRepository;
    @Autowired private TransactionRepository transactionRepository;
    @Autowired private AccountRepository accountRepository;
    @Autowired private FinancialGoalRepository goalRepository;
    @Autowired private ImportRuleRepository ruleRepository;
    @Autowired private DebtRepository debtRepository;

    private Category rent;
    private Account main;
    private Cookie session;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        rent = categoryRepository.save(new Category("Lloguer"));
        main = account("Principal", "CORRIENTE");
        session = mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"test-user\",\"password\":\"test-password\"}"))
                .andReturn().getResponse().getCookie("budget_session");
    }

    @AfterEach
    void clean() {
        ruleRepository.deleteAll();
        transactionRepository.deleteAll();
        recurringRepository.deleteAll();
        budgetRepository.deleteAll();
        debtRepository.deleteAll();
        goalRepository.deleteAll();
        accountRepository.deleteAll();
        categoryRepository.deleteAll();
    }

    private Account account(String name, String type) {
        Account account = new Account();
        account.setName(name);
        account.setType(type);
        account.setCurrentBalance(new BigDecimal("1000.00"));
        return accountRepository.save(account);
    }

    private RecurringTransaction recurring(String name, LocalDate nextDate, Account account) {
        RecurringTransaction recurring = new RecurringTransaction();
        recurring.setName(name);
        recurring.setCategory(rent);
        recurring.setType("EXPENSE");
        recurring.setAmount(new BigDecimal("30.00"));
        recurring.setFrequency("MENSUAL");
        recurring.setNextDate(nextDate);
        recurring.setAccount(account);
        return recurringRepository.save(recurring);
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String body) throws Exception {
        return mockMvc.perform(request.cookie(session).header("Accept-Language", "es")
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private BigDecimal balanceOf(Account account) {
        return accountRepository.findById(account.getId()).orElseThrow().getCurrentBalance();
    }

    // ============ RECURRENTS ============

    @Test
    @DisplayName("Processar crea tots els mesos vençuts de cop, i el saldo quadra")
    void processingCatchesUp() throws Exception {
        LocalDate firstDue = LocalDate.now().minusMonths(2);
        RecurringTransaction gym = recurring("Gimnàs", firstDue, main);

        send(post("/recurring/process"), "").andExpect(status().isOk())
                .andExpect(jsonPath("$.creats").value(3));

        assertThat(transactionRepository.findAll()).hasSize(3)
                .allSatisfy(transaction -> assertThat(transaction.getAccount().getId()).isEqualTo(main.getId()));
        assertThat(balanceOf(main)).isEqualByComparingTo("910.00");
        assertThat(recurringRepository.findById(gym.getId()).orElseThrow().getNextDate()).isAfter(LocalDate.now());
        send(post("/recurring/process"), "").andExpect(jsonPath("$.creats").value(0));
    }

    @Test
    @DisplayName("Un recurrent sense compte no crea cap moviment, i es diu quin és")
    void processingSkipsWithoutAccount() throws Exception {
        recurring("Lloguer pis", LocalDate.now(), null);

        send(post("/recurring/process"), "").andExpect(status().isOk())
                .andExpect(jsonPath("$.creats").value(0))
                .andExpect(jsonPath("$.sense_compte", contains("Lloguer pis")));

        assertThat(transactionRepository.count()).isZero();
    }

    @Test
    @DisplayName("Una versió tancada no genera càrrecs de després del seu tancament")
    void processingStopsWhenClosed() throws Exception {
        LocalDate firstDue = LocalDate.now().minusMonths(2);
        RecurringTransaction closed = recurring("Lloguer d'abans", firstDue, main);
        closed.setValidUntil(firstDue.plusDays(5));
        recurringRepository.save(closed);

        send(post("/recurring/process"), "").andExpect(jsonPath("$.creats").value(1));
    }

    @Test
    @DisplayName("El compte d'un recurrent es pot posar i treure")
    void recurringAccountCanBeChanged() throws Exception {
        RecurringTransaction gym = recurring("Gimnàs", LocalDate.now(), null);

        send(put("/recurring/" + gym.getId()), "{\"account\":{\"id\":" + main.getId() + "}}")
                .andExpect(jsonPath("$.account.nom").value("Principal"));
        send(put("/recurring/" + gym.getId()), "{\"nom\":\"Gym\"}")
                .andExpect(jsonPath("$.account.nom").value("Principal"));
        send(put("/recurring/" + gym.getId()), "{\"account\":{\"id\":-1}}").andExpect(status().isOk());

        assertThat(recurringRepository.findById(gym.getId()).orElseThrow().getAccount()).isNull();
    }

    // ============ COMPTES ============

    @Test
    @DisplayName("Un compte que és l'altre costat d'un traspàs no es pot esborrar")
    void counterpartAccountIsKept() throws Exception {
        Account savings = account("Estalvi", "AHORRO");
        Transaction transfer = new Transaction();
        transfer.setDate(LocalDate.now());
        transfer.setAmount(new BigDecimal("75.00"));
        transfer.setType("EXPENSE");
        transfer.setAccount(main);
        transfer.setCounterpartAccount(savings);
        transactionRepository.save(transfer);

        send(delete("/accounts/" + savings.getId()), "").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error", containsString("el otro lado de 1 traspaso")));

        assertThat(accountRepository.existsById(savings.getId())).isTrue();
    }

    @Test
    @DisplayName("Un compte que fa servir un recurrent tampoc, i ho explica")
    void accountUsedByRecurringIsKept() throws Exception {
        recurring("Gimnàs", LocalDate.now(), main);

        send(delete("/accounts/" + main.getId()), "").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error", containsString("1 recurrente")));
    }

    @Test
    @DisplayName("Un compte necessita un nom")
    void accountNeedsName() throws Exception {
        send(post("/accounts"), "{\"nom\":\"   \"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Falta el nombre."));
        send(put("/accounts/" + main.getId()), "{\"nom\":\" \"}").andExpect(status().isBadRequest());
        assertThat(balanceOf(main)).isEqualByComparingTo("1000.00");
    }

    // ============ CATEGORIES ============

    @Test
    @DisplayName("Repetir el nom d'una categoria diu que ja existeix")
    void repeatedCategoryNameIsExplained() throws Exception {
        send(post("/categories"), "{\"nom\":\" Lloguer \"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("se llama «Lloguer»")));
        // Desar-la sense canviar-li el nom no és repetir-lo.
        send(put("/categories/" + rent.getId()), "{\"nom\":\"Lloguer\",\"parent_id\":-1}").andExpect(status().isOk());
    }

    @Test
    @DisplayName("Una categoria amb recurrents no es pot esborrar, i ho explica")
    void categoryWithRecurringIsKept() throws Exception {
        recurring("Lloguer pis", LocalDate.now(), null);

        send(delete("/categories/" + rent.getId()), "").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error", containsString("1 recurrente")));
    }

    // ============ METES ============

    private FinancialGoal goal() {
        FinancialGoal goal = new FinancialGoal();
        goal.setName("Viatge");
        goal.setTargetAmount(new BigDecimal("100.00"));
        goal.setCurrentAmount(new BigDecimal("100.00"));
        goal.setTargetDate(LocalDate.of(2027, 6, 1));
        goal.setCompleted(true);
        return goalRepository.save(goal);
    }

    @Test
    @DisplayName("Editar una meta: apujar l'objectiu la torna a obrir, i la data es pot treure")
    void goalCanBeEdited() throws Exception {
        FinancialGoal goal = goal();

        send(put("/goals/" + goal.getId()), "{\"quantitat_objectiu\":200,\"data_objectiu\":null}")
                .andExpect(jsonPath("$.completat").value(false))
                .andExpect(jsonPath("$.data_objectiu").value("2027-06-01"));
        send(put("/goals/" + goal.getId()), "{\"quantitat_actual\":40,\"treure_data_objectiu\":true}")
                .andExpect(status().isOk());

        FinancialGoal stored = goalRepository.findById(goal.getId()).orElseThrow();
        assertThat(stored.getCurrentAmount()).isEqualByComparingTo("40.00");
        assertThat(stored.getTargetDate()).isNull();
    }

    @Test
    @DisplayName("Una meta de −50 € o sense nom es rebutja")
    void impossibleGoalIsRejected() throws Exception {
        for (String body : List.of("{\"nom\":\"Viatge\",\"quantitat_objectiu\":-50}",
                "{\"nom\":\" \",\"quantitat_objectiu\":50}", "{\"nom\":\"Viatge\"}")) {
            send(post("/goals"), body).andExpect(status().isBadRequest());
        }
        assertThat(goalRepository.count()).isZero();
    }

    // ============ PRESSUPOST ============

    @Test
    @DisplayName("Un període que acaba abans de començar es rebutja, en crear i en editar")
    void reversedPeriodIsRejected() throws Exception {
        String body = "{\"category\":{\"id\":%d},\"quantitat_limit\":10,\"periode_inici\":\"%s\",\"periode_fi\":\"%s\",\"actiu\":true}";
        send(post("/budgets"), body.formatted(rent.getId(), "2026-12-31", "2026-12-01"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("no puede ser anterior")));
        send(post("/budgets"), body.formatted(rent.getId(), "2026-12-01", "2026-12-31")).andExpect(status().isOk());

        Budget stored = budgetRepository.findAll().getFirst();
        send(put("/budgets/" + stored.getId()), "{\"periode_fi\":\"2026-11-30\"}").andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Un recurrent del 31 torna al 31 els mesos que el tenen")
    void lastDayOfMonthIsRemembered() {
        RecurringTransaction rentAtMonthEnd = new RecurringTransaction();
        rentAtMonthEnd.setFrequency("MENSUAL");
        rentAtMonthEnd.scheduleFrom(LocalDate.of(2026, 1, 31));

        List<LocalDate> dates = new java.util.ArrayList<>();
        for (int month = 0; month < 3; month++) {
            rentAtMonthEnd.advanceNextDate();
            dates.add(rentAtMonthEnd.getNextDate());
        }

        assertThat(dates).containsExactly(LocalDate.of(2026, 2, 28), LocalDate.of(2026, 3, 31), LocalDate.of(2026, 4, 30));
    }

    @Test
    @DisplayName("Pujar l'import d'un recurrent tanca la versió vella el mes passat i n'obre una de nova")
    void editingARecurringKeepsThePast() throws Exception {
        RecurringTransaction old = recurring("Lloguer pis", LocalDate.now(), null);
        LocalDate monthStart = LocalDate.now().withDayOfMonth(1);

        send(put("/recurring/" + old.getId()), "{\"import\":700,\"proxima_data\":\"" + LocalDate.now() + "\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.import").value(700));

        List<RecurringTransaction> versions = recurringRepository.findAll();
        assertThat(versions).hasSize(2);
        assertThat(versions).filteredOn(version -> version.getId().equals(old.getId())).first().satisfies(version -> {
            assertThat(version.getAmount()).isEqualByComparingTo("30.00");
            assertThat(version.getValidUntil()).isEqualTo(monthStart.minusDays(1));
        });
        assertThat(versions).filteredOn(version -> !version.getId().equals(old.getId())).first().satisfies(version -> {
            assertThat(version.getValidFrom()).isEqualTo(monthStart);
            assertThat(version.getNextDate()).isEqualTo(LocalDate.now());
        });
        // Un segon canvi el mateix mes ja no necessita una altra versió.
        Long currentId = versions.stream().filter(version -> !version.getId().equals(old.getId())).findFirst().orElseThrow().getId();
        send(put("/recurring/" + currentId), "{\"import\":710}").andExpect(status().isOk());
        assertThat(recurringRepository.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("Esborrar un recurrent d'altres mesos el tanca, sense crear els càrrecs pendents; un d'aquest mes s'esborra")
    void deletingARecurringKeepsThePast() throws Exception {
        RecurringTransaction mistake = recurring("Per error", LocalDate.now(), null);
        RecurringTransaction old = new RecurringTransaction();
        old.setName("Gimnàs");
        old.setCategory(rent);
        old.setType("EXPENSE");
        old.setAmount(new BigDecimal("30.00"));
        old.setFrequency("MENSUAL");
        old.setNextDate(LocalDate.now().minusMonths(2));
        old.setAccount(main);
        old.setCreatedAt(LocalDate.now().minusMonths(6).atStartOfDay());
        recurringRepository.save(old);

        send(delete("/recurring/" + mistake.getId()), "").andExpect(status().isOk());
        send(delete("/recurring/" + old.getId()), "").andExpect(status().isOk());

        assertThat(recurringRepository.findAll()).singleElement().satisfies(stored ->
                assertThat(stored.getValidUntil()).isEqualTo(LocalDate.now().withDayOfMonth(1).minusDays(1)));
        send(post("/recurring/process"), "").andExpect(jsonPath("$.creats").value(0));
        send(delete("/accounts/" + main.getId()), "").andExpect(status().isOk());
    }

    // ============ NOMS, GRUPS I REGLES ============

    @Test
    @DisplayName("Amb dos comptes que es diuen Compte Principal es poden afegir moviments")
    void twoMainAccounts() throws Exception {
        account("Compte Principal", "CORRIENTE");
        account("Compte Principal", "CORRIENTE");

        addExpense("Lloguer", 10).andExpect(status().isOk());
    }

    @Test
    @DisplayName("Canviar el nom d'una categoria es porta les seves regles, i els moviments no en perden la categoria")
    void renamingACategoryKeepsItsRules() throws Exception {
        rule("NETFLIX", "Lloguer", null);
        addExpense("Lloguer", 10).andExpect(status().isOk());

        send(put("/categories/" + rent.getId()), "{\"nom\":\"Casa\"}").andExpect(status().isOk());
        Long expenseId = transactionRepository.findAll().getFirst().getId();
        send(put("/gastos/" + expenseId), "{\"cost\":12}").andExpect(status().isOk());

        assertThat(ruleRepository.findAll().getFirst().getCategoryName()).isEqualTo("Casa");
        assertThat(transactionRepository.findAll().getFirst().getCategory().getName()).isEqualTo("Casa");
    }

    @Test
    @DisplayName("Una categoria o un compte que fa servir una regla no s'esborren, i ho expliquen")
    void whatARuleUsesIsKept() throws Exception {
        rule("NETFLIX", "Lloguer", null);
        rule("REVOLUT", null, main);

        send(delete("/categories/" + rent.getId()), "").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error", containsString("1 regla")));
        send(delete("/accounts/" + main.getId()), "").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error", containsString("1 regla")));
    }

    @Test
    @DisplayName("«Altres» no es pot canviar de nom ni esborrar; si ja no hi era, es torna a crear")
    void uncategorizedIsKept() throws Exception {
        addExpense("Una que no existeix", 10).andExpect(status().isOk());
        Category uncategorized = categoryRepository.findByName(Category.UNCATEGORIZED).orElseThrow();

        send(put("/categories/" + uncategorized.getId()), "{\"nom\":\"Varis\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("«Altres»")));
        send(delete("/categories/" + uncategorized.getId()), "").andExpect(status().isConflict());
        send(post("/categories"), "{\"nom\":\"Metro\",\"parent_id\":" + uncategorized.getId() + "}")
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Crear una subcategoria dins d'una categoria amb moviments ho pregunta, i els hi passa si es diu que sí")
    void newGroupHandsOverItsTransactions() throws Exception {
        addExpense("Lloguer", 10).andExpect(status().isOk());
        RecurringTransaction gym = recurring("Lloguer pis", LocalDate.now(), null);
        String metro = "{\"nom\":\"Pis\",\"parent_id\":" + rent.getId() + "}";

        send(post("/categories"), metro).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("tiene 2 movimientos, recurrentes o deudas")));
        assertThat(categoryRepository.findByName("Pis")).isEmpty();

        send(post("/categories").param("moure_moviments", "true"), metro).andExpect(status().isOk());
        assertThat(transactionRepository.findAll().getFirst().getCategory().getName()).isEqualTo("Pis");
        assertThat(recurringRepository.findById(gym.getId()).orElseThrow().getCategory().getName()).isEqualTo("Pis");
    }

    @Test
    @DisplayName("La quota d'un deute passa a la subcategoria nova, i la seva categoria no es pot esborrar")
    void newGroupHandsOverItsDebts() throws Exception {
        Debt debt = new Debt();
        debt.setName("Cotxe a terminis");
        debt.setDirection(Debt.I_OWE);
        debt.setAmount(new BigDecimal("1200.00"));
        debt.setDate(LocalDate.now());
        debt.setCategory(rent);
        debt = debtRepository.save(debt);
        String child = "{\"nom\":\"Pis\",\"parent_id\":" + rent.getId() + "}";

        send(delete("/categories/" + rent.getId()), "").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error", containsString("1 deuda")));
        send(post("/categories"), child).andExpect(status().isConflict());
        send(post("/categories").param("moure_moviments", "true"), child).andExpect(status().isOk());

        assertThat(debtRepository.findById(debt.getId()).orElseThrow().getCategory().getName()).isEqualTo("Pis");
    }

    @Test
    @DisplayName("Una categoria amb despeses no pot passar a ingressos: deixarien de comptar")
    void expensesCannotHideInsideIncome() throws Exception {
        Category income = new Category("Ingressos");
        income.setCostType("INCOME");
        income = categoryRepository.save(income);
        addExpense("Lloguer", 10).andExpect(status().isOk());
        recurring("Lloguer pis", LocalDate.now(), null);

        send(put("/categories/" + rent.getId()), "{\"parent_id\":" + income.getId() + "}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("tiene 2 gastos, recurrentes")));
        send(put("/categories/" + rent.getId()), "{\"tipus_cost\":\"INCOME\"}").andExpect(status().isBadRequest());
        assertThat(categoryRepository.findById(rent.getId()).orElseThrow().getParentId()).isNull();
    }

    @Test
    @DisplayName("Una categoria amb un ingrés recurrent no pot sortir d'ingressos; buida, sí")
    void recurringIncomeStaysInsideIncome() throws Exception {
        rent.setCostType("INCOME");
        rent = categoryRepository.save(rent);
        RecurringTransaction salary = recurring("Nòmina", LocalDate.now(), null);
        salary.setType("INCOME");
        recurringRepository.save(salary);

        send(put("/categories/" + rent.getId()), "{\"tipus_cost\":\"VARIABLE\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("1 ingreso recurrente")));

        recurringRepository.deleteAll();
        send(put("/categories/" + rent.getId()), "{\"tipus_cost\":\"VARIABLE\"}").andExpect(status().isOk());
    }

    @Test
    @DisplayName("Un nom que només canvia en majúscules o espais és el mateix; el propi es pot retocar")
    void namesDifferingOnlyInCaseAreTheSame() throws Exception {
        send(post("/categories"), "{\"nom\":\"lloguer\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("«Lloguer»")));
        send(post("/categories"), "{\"nom\":\"Llum  i   gas\"}").andExpect(status().isOk());
        assertThat(categoryRepository.findByName("Llum i gas")).isPresent();

        send(put("/categories/" + rent.getId()), "{\"nom\":\"LLOGUER\"}").andExpect(status().isOk());
    }

    @Test
    @DisplayName("Dues categories no poden quedar l'una dins de l'altra")
    void categoriesCannotContainEachOther() throws Exception {
        Category child = new Category("Pis");
        child.setParentId(rent.getId());
        child = categoryRepository.save(child);
        Category grandchild = new Category("Traster");
        grandchild.setParentId(child.getId());
        categoryRepository.save(grandchild);

        send(put("/categories/" + rent.getId()), "{\"parent_id\":" + child.getId() + "}").andExpect(status().isBadRequest());
    }

    // ============ MISSATGES D'ERROR ============

    @Test
    @DisplayName("Un nom que no hi cap diu quant en sobra, a cada pantalla")
    void longNamesSayTheLimit() throws Exception {
        String longName = "x".repeat(300);
        String named = "{\"nom\":\"" + longName + "\"";
        String category = ",\"category\":{\"id\":" + rent.getId() + "}";
        Map<String, String> requests = Map.of(
                "/accounts", named + ",\"tipus\":\"CORRIENTE\"}",
                "/categories", named + "}",
                "/goals", named + ",\"quantitat_objectiu\":100}",
                "/debts", named + ",\"direccio\":\"DEC\",\"import\":100,\"data\":\"2026-10-01\"}",
                "/recurring", named + ",\"tipus\":\"EXPENSE\",\"import\":10,\"frequencia\":\"MENSUAL\",\"proxima_data\":\"2026-10-01\"" + category + "}");

        for (Map.Entry<String, String> request : requests.entrySet()) {
            send(post(request.getKey()), request.getValue()).andExpect(status().isBadRequest())
                    .andExpect(content().string(containsString("El nombre es demasiado largo: tiene 300 caracteres")));
        }
        send(post("/gastos"), "{\"type\":\"EXPENSE\",\"cost\":1,\"data\":\"2026-10-01\",\"empresa\":\"" + longName + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("El nombre de la empresa es demasiado largo")));
    }

    @Test
    @DisplayName("Un import que no hi cap ho diu, en comptes d'un error intern")
    void hugeAmountsSayTheLimit() throws Exception {
        send(post("/goals"), "{\"nom\":\"Cotxe\",\"quantitat_objectiu\":99999999999999999}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("El importe es demasiado grande")));
    }

    @Test
    @DisplayName("Passar un moviment importat al compte que ja té la mateixa línia ho explica")
    void movingOntoTheSameLineIsExplained() throws Exception {
        Account second = account("Segon", "CORRIENTE");
        addExpense("Lloguer", 10).andExpect(status().isOk());
        addExpense("Lloguer", 10).andExpect(status().isOk());
        List<Transaction> both = transactionRepository.findAll();
        both.forEach(transaction -> transaction.setVerificationHash("mateixa-linia"));
        both.getLast().setAccount(second);
        transactionRepository.saveAll(both);

        send(put("/gastos/" + both.getLast().getId()), "{\"account\":{\"id\":" + main.getId() + "}}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("ya tiene esta misma línea")));
        assertThat(balanceOf(main)).isEqualByComparingTo("980.00");
    }

    @Test
    @DisplayName("Un percentatge de més de 100 i el mes 13 es rebutgen dient-ho")
    void impossibleValuesAreExplained() throws Exception {
        send(post("/budgets"), "{\"category\":{\"id\":" + rent.getId() + "},\"quantitat_limit\":0,\"percentatge\":150,"
                + "\"periode_inici\":\"2026-10-01\",\"periode_fi\":\"2026-10-31\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("entre 0 y 100")));
        send(get("/budgets/monthly-summary?year=2026&month=13"), "").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("Esa fecha no existe")));
    }

    private ResultActions addExpense(String category, int amount) throws Exception {
        return send(post("/gastos"), "{\"type\":\"EXPENSE\",\"cost\":" + amount + ",\"data\":\"2026-10-01\",\"categoria\":\""
                + category + "\",\"account\":{\"id\":" + main.getId() + "}}");
    }

    private void rule(String pattern, String category, Account transferAccount) {
        ImportRule rule = new ImportRule();
        rule.setPattern(pattern);
        rule.setCategoryName(category);
        rule.setTransferAccount(transferAccount);
        ruleRepository.save(rule);
    }
}
