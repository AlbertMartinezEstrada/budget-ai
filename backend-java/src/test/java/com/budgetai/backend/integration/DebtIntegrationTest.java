package com.budgetai.backend.integration;

import com.budgetai.backend.controller.DebtController;
import com.budgetai.backend.controller.TransactionController;
import com.budgetai.backend.model.Account;
import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.Debt;
import com.budgetai.backend.model.Person;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.repository.*;
import com.budgetai.backend.service.BudgetService;
import com.budgetai.backend.service.PersonService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Deutes amb la base de dades pel mig.
 *
 * L'escenari: el germà em deixa 1.000 € el setembre i li torno 100 € al mes a
 * partir del 5 d'octubre. L'entrada i les devolucions són moviments normals,
 * vinculats al deute; el que queda per tornar surt d'ells.
 */
class DebtIntegrationTest extends AbstractIntegrationTest {

    @Autowired private DebtController debtController;
    @Autowired private TransactionController transactionController;
    @Autowired private BudgetService budgetService;
    @Autowired private DebtRepository debtRepository;
    @Autowired private TransactionRepository transactionRepository;
    @Autowired private RecurringTransactionRepository recurringRepository;
    @Autowired private BudgetRepository budgetRepository;
    @Autowired private AccountRepository accountRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private DebtRemovedReceiptRepository removedReceiptRepository;
    @Autowired private PersonService personService;

    private Long accountId;
    private Long repaymentLeafId;

    @BeforeEach
    void setUp() {
        transactionRepository.deleteAll();
        debtRepository.deleteAll();
        recurringRepository.deleteAll();
        budgetRepository.deleteAll();
        accountRepository.deleteAll();
        categoryRepository.deleteAll();

        // L'alta manual cau a "Altres" quan no se li diu res.
        categoryRepository.save(new Category("Altres"));
        Category block = new Category("Deutes i préstecs");
        block.setCostType(Category.FIXED);
        block = categoryRepository.save(block);
        Category leaf = new Category("Pagament de deutes");
        leaf.setParentId(block.getId());
        leaf.setCostType(Category.FIXED);
        repaymentLeafId = categoryRepository.save(leaf).getId();

        Account account = new Account();
        account.setName("Compte Principal");
        account.setType("CORRIENTE");
        account.setCurrentBalance(new BigDecimal("500.00"));
        accountId = accountRepository.save(account).getId();
    }

    private Debt createDebt(boolean withInstallments) {
        Debt request = new Debt();
        request.setName("Germà, portàtil");
        request.setDirection(Debt.I_OWE);
        request.setAmount(new BigDecimal("1000.00"));
        request.setDate(LocalDate.of(2026, 9, 10));
        if (withInstallments) {
            request.setRepaymentPlan(Debt.PLAN_INSTALLMENTS);
            request.setInstallment(new BigDecimal("100.00"));
            request.setFrequency("MENSUAL");
            request.setFirstPaymentDate(LocalDate.of(2026, 10, 5));
            Category reference = new Category();
            reference.setId(repaymentLeafId);
            request.setCategory(reference);
        }
        ResponseEntity<?> response = debtController.create(request);
        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        return (Debt) response.getBody();
    }

    private ResponseEntity<?> recordMovement(String type, String amount, LocalDate date, Long debtId) {
        return recordMovement("Altres", type, amount, date, debtId);
    }

    private ResponseEntity<?> recordMovement(String category, String type, String amount, LocalDate date, Long debtId) {
        Transaction transaction = new Transaction();
        transaction.setType(type);
        transaction.setAmount(new BigDecimal(amount));
        transaction.setDate(date);
        transaction.setCategoryName(category);
        if (debtId != null) transaction.setDebtId(debtId);
        return transactionController.createTransaction(transaction);
    }

    private Long idOf(ResponseEntity<?> response) {
        return (Long) ((Map<?, ?>) response.getBody()).get("id");
    }

    private Debt reload(Long debtId) {
        return (Debt) debtController.get(debtId).getBody();
    }

    private BigDecimal balance() {
        return accountRepository.findById(accountId).orElseThrow().getCurrentBalance();
    }

    @Test
    @DisplayName("Les devolucions vinculades descompten del pendent; l'entrada del préstec no")
    void repaymentsReducePending() {
        Debt debt = createDebt(false);

        recordMovement("INCOME", "1000.00", LocalDate.of(2026, 9, 10), debt.getId());
        recordMovement("EXPENSE", "100.00", LocalDate.of(2026, 10, 5), debt.getId());
        recordMovement("EXPENSE", "150.00", LocalDate.of(2026, 11, 5), debt.getId());

        Debt described = reload(debt.getId());
        assertThat(described.getRepaid()).isEqualByComparingTo("250.00");
        assertThat(described.getPending()).isEqualByComparingTo("750.00");
        assertThat(described.getMovements()).hasSize(3);
        // Els saldos es mouen com qualsevol altre moviment.
        assertThat(balance()).isEqualByComparingTo("1250.00");
    }

    @Test
    @DisplayName("Editar un moviment el vincula, el conserva si no s'envia i el desvincula amb un negatiu")
    void editingLinksAndUnlinks() {
        Debt debt = createDebt(false);
        Long movementId = idOf(recordMovement("EXPENSE", "100.00", LocalDate.of(2026, 10, 5), null));

        Transaction link = new Transaction();
        link.setDebtId(debt.getId());
        transactionController.updateTransaction(movementId, link);
        assertThat(reload(debt.getId()).getRepaid()).isEqualByComparingTo("100.00");

        // Una edició que no parla del deute no el toca.
        Transaction rename = new Transaction();
        rename.setShortDescription("primera quota");
        transactionController.updateTransaction(movementId, rename);
        assertThat(reload(debt.getId()).getRepaid()).isEqualByComparingTo("100.00");

        Transaction unlink = new Transaction();
        unlink.setDebtId(-1L);
        transactionController.updateTransaction(movementId, unlink);
        assertThat(reload(debt.getId()).getRepaid()).isEqualByComparingTo("0");
        // I el saldo, ni desfet dues vegades ni aplicat dues vegades.
        assertThat(balance()).isEqualByComparingTo("400.00");
    }

    @Test
    @DisplayName("Un deute que no existeix es rebutja abans de moure cap saldo")
    void unknownDebtIsRejectedBeforeTouchingBalance() {
        ResponseEntity<?> response = recordMovement("EXPENSE", "100.00", LocalDate.of(2026, 10, 5), 999_999L);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(transactionRepository.findAll()).isEmpty();
        assertThat(balance()).isEqualByComparingTo("500.00");
    }

    @Test
    @DisplayName("Esborrar un deute deixa els moviments i el saldo com estaven")
    void deletingDebtKeepsMovements() {
        Debt debt = createDebt(false);
        recordMovement("EXPENSE", "100.00", LocalDate.of(2026, 10, 5), debt.getId());

        debtController.delete(debt.getId(), false);

        assertThat(debtRepository.findAll()).isEmpty();
        List<Transaction> movements = transactionRepository.findAll();
        assertThat(movements).hasSize(1);
        assertThat(movements.get(0).getDebt()).isNull();
        assertThat(balance()).isEqualByComparingTo("400.00");
    }

    @Test
    @DisplayName("Una forma de retorn incoherent arriba com un 400 amb el motiu")
    void invalidPlanIsABadRequest() {
        Debt request = new Debt();
        request.setName("Germà");
        request.setDirection(Debt.I_OWE);
        request.setAmount(new BigDecimal("1000.00"));
        request.setDate(LocalDate.of(2026, 9, 10));
        request.setRepaymentPlan(Debt.PLAN_INSTALLMENTS);
        request.setFirstPaymentDate(LocalDate.of(2026, 10, 5));

        ResponseEntity<?> response = debtController.create(request);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody().toString()).contains("quota");
        assertThat(debtRepository.findAll()).isEmpty();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> repaymentLeaf(int year, int month) {
        List<Map<String, Object>> groups =
                (List<Map<String, Object>>) budgetService.getMonthlySummary(year, month).get("grups");
        Map<String, Object> block = groups.stream()
                .filter(node -> "Deutes i préstecs".equals(((Category) node.get("categoria")).getName()))
                .findFirst()
                .orElseThrow();
        return ((List<Map<String, Object>>) block.get("subcategories")).get(0);
    }

    @Test
    @DisplayName("El pressupost reserva la quota pactada a la fulla, i el que s'ha tornat de debò és el gastat")
    void budgetReservesTheInstallment() {
        Debt debt = createDebt(true);
        recordMovement("Pagament de deutes", "EXPENSE", "100.00", LocalDate.of(2026, 10, 5), debt.getId());

        // El setembre encara no hi ha cap quota.
        assertThat((BigDecimal) repaymentLeaf(2026, 9).get("cost_vida_pla")).isEqualByComparingTo("0");

        Map<String, Object> october = repaymentLeaf(2026, 10);
        assertThat((BigDecimal) october.get("quotes_deutes")).isEqualByComparingTo("100.00");
        assertThat((BigDecimal) october.get("cost_vida_pla")).isEqualByComparingTo("100.00");
        assertThat((BigDecimal) october.get("caixa_real")).isEqualByComparingTo("100.00");
    }

    // ============ REBUTS ============

    private static final LocalDate JANUARY_5 = LocalDate.of(2025, 1, 5);
    private static final LocalDate FEBRUARY_5 = LocalDate.of(2025, 2, 5);

    /**
     * 1.000 € a 100 € al mes des del 5 de gener de 2025: tots els mesos del
     * principi ja s'han acabat, i els estats no depenen de quin dia és avui.
     */
    private Debt createPastDebt() {
        Debt request = new Debt();
        request.setName("Steam Deck");
        request.setDirection(Debt.I_OWE);
        request.setAmount(new BigDecimal("1000.00"));
        request.setDate(LocalDate.of(2024, 12, 20));
        request.setRepaymentPlan(Debt.PLAN_INSTALLMENTS);
        request.setInstallment(new BigDecimal("100.00"));
        request.setFrequency("MENSUAL");
        request.setFirstPaymentDate(JANUARY_5);
        return (Debt) debtController.create(request).getBody();
    }

    private Long recordPaymentFor(Long debtId, LocalDate date, LocalDate receipt) {
        Transaction transaction = new Transaction();
        transaction.setType("EXPENSE");
        transaction.setAmount(new BigDecimal("100.00"));
        transaction.setDate(date);
        transaction.setCategoryName("Altres");
        transaction.setDebtId(debtId);
        transaction.setDebtReceipt(receipt);
        ResponseEntity<?> response = transactionController.createTransaction(transaction);
        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        return idOf(response);
    }

    private static List<String> firstStatuses(Debt debt, int count) {
        return debt.getSchedule().stream().limit(count).map(Debt.Installment::status).toList();
    }

    @Test
    @DisplayName("Un pagament paga el rebut triat; sense, el que toca. Editant-lo es canvia")
    void paymentPaysTheChosenReceipt() {
        Debt debt = createPastDebt();
        Long paymentId = recordPaymentFor(debt.getId(), LocalDate.of(2025, 2, 3), FEBRUARY_5);

        Debt chosen = reload(debt.getId());
        assertThat(firstStatuses(chosen, 2)).containsExactly("ENDARRERIT", "PAGAT");
        assertThat(chosen.getMovements().get(0).receipt()).isEqualTo(FEBRUARY_5);
        assertThat(chosen.getMovements().get(0).receiptChosen()).isTrue();
        assertThat(transactionRepository.findById(paymentId).orElseThrow().getDebtReceipt()).isEqualTo(FEBRUARY_5);

        // El formulari envia sempre el deute; sense rebut, és el que toca.
        Transaction automatic = new Transaction();
        automatic.setDebtId(debt.getId());
        transactionController.updateTransaction(paymentId, automatic);

        Debt reassigned = reload(debt.getId());
        assertThat(firstStatuses(reassigned, 2)).containsExactly("PAGAT", "ENDARRERIT");
        assertThat(reassigned.getMovements().get(0).receipt()).isEqualTo(JANUARY_5);
        assertThat(reassigned.getMovements().get(0).receiptChosen()).isFalse();
    }

    /** Una fila de l'extracte tal com la confirma la revisió, vinculada a un deute. */
    private Transaction importedPayment(String concept, LocalDate date, Long debtId, LocalDate receipt) {
        Transaction row = new Transaction();
        row.setOriginalConcept(concept);
        row.setCompanyName(concept);
        row.setCategoryName("Pagament de deutes");
        row.setType("EXPENSE");
        row.setAmount(new BigDecimal("100.00"));
        row.setDate(date);
        row.setDebtId(debtId);
        row.setDebtReceipt(receipt);
        return row;
    }

    @Test
    @DisplayName("Una fila vinculada a la revisió de l'extracte paga el deute: el rebut triat o, sense, el que toca")
    void importedRowsPayTheDebt() {
        Debt debt = createPastDebt();

        ResponseEntity<?> response = transactionController.confirmUpload(List.of(
                importedPayment("QUOTA STEAM DECK FEBRER", LocalDate.of(2025, 2, 3), debt.getId(), FEBRUARY_5),
                importedPayment("QUOTA STEAM DECK", LocalDate.of(2025, 2, 10), debt.getId(), null)));
        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();

        // Abans calia importar-les i editar-les després per vincular-les.
        Debt paid = reload(debt.getId());
        assertThat(paid.getRepaid()).isEqualByComparingTo("200.00");
        assertThat(firstStatuses(paid, 2)).containsExactly("PAGAT", "PAGAT");
        Debt.Movement chosen = paid.getMovements().stream()
                .filter(movement -> FEBRUARY_5.equals(movement.receipt())).findFirst().orElseThrow();
        assertThat(chosen.receiptChosen()).isTrue();
        assertThat(paid.getMovements()).anySatisfy(movement -> {
            assertThat(movement.receipt()).isEqualTo(JANUARY_5);
            assertThat(movement.receiptChosen()).isFalse();
        });
    }

    @Test
    @DisplayName("Desvincular el deute buida el rebut: sense deute no en paga cap")
    void unlinkingClearsTheReceipt() {
        Debt debt = createPastDebt();
        Long paymentId = recordPaymentFor(debt.getId(), LocalDate.of(2025, 2, 3), FEBRUARY_5);

        Transaction unlink = new Transaction();
        unlink.setDebtId(-1L);
        transactionController.updateTransaction(paymentId, unlink);

        Transaction stored = transactionRepository.findById(paymentId).orElseThrow();
        assertThat(stored.getDebt()).isNull();
        assertThat(stored.getDebtReceipt()).isNull();
    }

    @Test
    @DisplayName("Saltar un rebut el treu del calendari i el pla s'allarga; desfer-ho el torna")
    void skipAndRestoreAReceipt() {
        Debt debt = createPastDebt();
        recordPaymentFor(debt.getId(), LocalDate.of(2025, 2, 3), null);
        assertThat(firstStatuses(reload(debt.getId()), 2)).containsExactly("PAGAT", "ENDARRERIT");

        ResponseEntity<?> skipped = debtController.removeReceipt(debt.getId(),
                new DebtController.ReceiptRemoval(JANUARY_5, false));
        assertThat(skipped.getStatusCode().is2xxSuccessful()).isTrue();

        Debt afterSkip = reload(debt.getId());
        assertThat(firstStatuses(afterSkip, 2)).containsExactly("SALTAT", "PAGAT");
        assertThat(afterSkip.getSchedule().stream().filter(receipt -> !"SALTAT".equals(receipt.status())))
                .hasSize(10);
        assertThat(afterSkip.getSchedule().get(afterSkip.getSchedule().size() - 1).date())
                .isEqualTo(LocalDate.of(2025, 11, 5));
        assertThat(afterSkip.getPending()).isEqualByComparingTo("900.00");

        debtController.restoreReceipt(debt.getId(), JANUARY_5);
        assertThat(firstStatuses(reload(debt.getId()), 2)).containsExactly("PAGAT", "ENDARRERIT");
    }

    @Test
    @DisplayName("Descomptar un rebut el resta del deute")
    void discountAReceipt() {
        Debt debt = createPastDebt();

        debtController.removeReceipt(debt.getId(), new DebtController.ReceiptRemoval(JANUARY_5, true));

        Debt discounted = reload(debt.getId());
        assertThat(discounted.getDiscounted()).isEqualByComparingTo("100.00");
        assertThat(discounted.getPending()).isEqualByComparingTo("900.00");
        assertThat(discounted.getAmount()).isEqualByComparingTo("1000.00");
        assertThat(discounted.getSchedule().get(0).status()).isEqualTo("DESCOMPTAT");
        assertThat(discounted.getSchedule().stream().filter(receipt -> "DESCOMPTAT".equals(receipt.status())
                || "SALTAT".equals(receipt.status()))).hasSize(1);
        assertThat(discounted.getSchedule()).hasSize(10);
    }

    @Test
    @DisplayName("Un rebut que un pagament ha triat no es pot treure: 400 amb el motiu")
    void chosenReceiptCannotBeRemoved() {
        Debt debt = createPastDebt();
        recordPaymentFor(debt.getId(), LocalDate.of(2025, 2, 3), FEBRUARY_5);

        ResponseEntity<?> response = debtController.removeReceipt(debt.getId(),
                new DebtController.ReceiptRemoval(FEBRUARY_5, false));

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody().toString()).contains("canvia'ls de rebut");
    }

    @Test
    @DisplayName("Esborrar un deute esborra també els seus rebuts trets")
    void deletingDebtDeletesRemovedReceipts() {
        Debt debt = createPastDebt();
        debtController.removeReceipt(debt.getId(), new DebtController.ReceiptRemoval(JANUARY_5, false));

        debtController.delete(debt.getId(), false);

        assertThat(removedReceiptRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("Quan el deute ja està saldat, les quotes que quedaven al calendari no es reserven")
    void settledDebtStopsReserving() {
        Debt debt = createDebt(true);
        recordMovement("EXPENSE", "1000.00", LocalDate.of(2026, 10, 5), debt.getId());

        assertThat((BigDecimal) repaymentLeaf(2026, 10).get("cost_vida_pla")).isEqualByComparingTo("100.00");
        assertThat((BigDecimal) repaymentLeaf(2026, 11).get("cost_vida_pla")).isEqualByComparingTo("0");
        assertThat(reload(debt.getId()).isSettled()).isTrue();
    }

    // ============ PERSONES I PAGAT A MÀ ============

    private static Person person(Long id, String name) {
        Person person = new Person();
        person.setId(id);
        person.setName(name);
        return person;
    }

    @Test
    @DisplayName("Un deute pot dir amb qui és: pel nom es crea la persona, i un identificador negatiu la treu")
    void debtWithPerson() {
        Debt request = new Debt();
        request.setName("Entrada del pis");
        request.setDirection(Debt.I_OWE);
        request.setAmount(new BigDecimal("1000.00"));
        request.setDate(LocalDate.of(2026, 9, 10));
        request.setPerson(person(null, "Pares"));
        Debt created = (Debt) debtController.create(request).getBody();

        assertThat(created.getPerson().getName()).isEqualTo("Pares");
        assertThat(personService.list()).extracting(Person::getName).contains("Pares");

        // Sense persona a la petició, l'edició no la toca.
        Debt rename = new Debt();
        rename.setName("Entrada del pis (pares)");
        assertThat(((Debt) debtController.update(created.getId(), rename).getBody()).getPerson()).isNotNull();

        Debt unlink = new Debt();
        unlink.setPerson(person(-1L, null));
        assertThat(((Debt) debtController.update(created.getId(), unlink).getBody()).getPerson()).isNull();
        // La persona es queda: pot tenir altres deutes.
        assertThat(personService.list()).extracting(Person::getName).contains("Pares");
    }

    @Test
    @DisplayName("Marcar-lo com a pagat a mà: no queda res, no es mou cap saldo ni es reserva cap quota, i es pot desfer")
    void manualSettlement() {
        Debt debt = createDebt(true);
        recordMovement("Pagament de deutes", "EXPENSE", "100.00", LocalDate.of(2026, 10, 5), debt.getId());
        BigDecimal balanceBefore = balance();

        Debt settled = (Debt) debtController.settleManually(debt.getId(),
                new DebtController.ManualSettlement(LocalDate.of(2026, 10, 20))).getBody();

        assertThat(settled.getPending()).isEqualByComparingTo("0");
        assertThat(settled.isSettled()).isTrue();
        assertThat(settled.getManuallySettledOn()).isEqualTo(LocalDate.of(2026, 10, 20));
        // El que han tornat els moviments segueix sent el que és; la resta, a mà.
        assertThat(settled.getRepaid()).isEqualByComparingTo("100.00");
        assertThat(settled.getManuallyPaid()).isEqualByComparingTo("900.00");
        assertThat(balance()).isEqualByComparingTo(balanceBefore);
        assertThat(transactionRepository.findAll()).hasSize(1);
        // Ja no es reserva la quota del novembre.
        assertThat((BigDecimal) repaymentLeaf(2026, 11).get("quotes_deutes")).isEqualByComparingTo("0");

        assertThat(debtController.settleManually(debt.getId(), null).getStatusCode().value()).isEqualTo(400);

        Debt undone = (Debt) debtController.undoManualSettlement(debt.getId()).getBody();
        assertThat(undone.getPending()).isEqualByComparingTo("900.00");
        assertThat(undone.getManuallyPaid()).isEqualByComparingTo("0");
        assertThat((BigDecimal) repaymentLeaf(2026, 11).get("quotes_deutes")).isEqualByComparingTo("100.00");
        assertThat(debtController.undoManualSettlement(debt.getId()).getStatusCode().value()).isEqualTo(400);
    }

    @Test
    @DisplayName("Un deute ja saldat pels moviments no es pot marcar com a pagat a mà")
    void settledDebtCannotBeMarked() {
        Debt debt = createDebt(false);
        recordMovement("EXPENSE", "1000.00", LocalDate.of(2026, 10, 5), debt.getId());

        assertThat(debtController.settleManually(debt.getId(), null).getStatusCode().value()).isEqualTo(400);
    }
}
