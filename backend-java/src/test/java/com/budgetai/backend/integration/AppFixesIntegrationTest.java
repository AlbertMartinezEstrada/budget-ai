package com.budgetai.backend.integration;

import com.budgetai.backend.model.Account;
import com.budgetai.backend.model.Budget;
import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.FinancialGoal;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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
        transactionRepository.deleteAll();
        recurringRepository.deleteAll();
        budgetRepository.deleteAll();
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
}
