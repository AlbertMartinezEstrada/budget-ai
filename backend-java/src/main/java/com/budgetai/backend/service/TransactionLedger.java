package com.budgetai.backend.service;

import com.budgetai.backend.model.Account;
import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.Company;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.model.TransactionPart;
import com.budgetai.backend.repository.AccountRepository;
import com.budgetai.backend.repository.CategoryRepository;
import com.budgetai.backend.repository.CompanyRepository;
import com.budgetai.backend.repository.TransactionRepository;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * El que un moviment fa als saldos quan es desa, s'edita o s'esborra.
 *
 * Ho fan servir l'alta manual, l'edició, la importació d'un extracte i la
 * sincronització amb el banc: una sola còpia del codi que mou diners.
 *
 * Qui el cridi ha de ser @Transactional i deixar passar les excepcions.
 */
@Service
public class TransactionLedger {

    private final AccountRepository accountRepository;
    private final CategoryRepository categoryRepository;
    private final CompanyRepository companyRepository;
    private final TransactionRepository transactionRepository;
    private final AccountService accountService;
    private final CategoryHierarchyService categoryHierarchyService;
    private final InternalTransferService internalTransfers;
    private final TransactionPartService transactionPartService;

    public TransactionLedger(AccountRepository accountRepository, CategoryRepository categoryRepository,
                             CompanyRepository companyRepository, TransactionRepository transactionRepository,
                             AccountService accountService, CategoryHierarchyService categoryHierarchyService,
                             InternalTransferService internalTransfers, TransactionPartService transactionPartService) {
        this.accountRepository = accountRepository;
        this.categoryRepository = categoryRepository;
        this.companyRepository = companyRepository;
        this.transactionRepository = transactionRepository;
        this.accountService = accountService;
        this.categoryHierarchyService = categoryHierarchyService;
        this.internalTransfers = internalTransfers;
        this.transactionPartService = transactionPartService;
    }

    /** El compte on va un moviment que no en diu cap. */
    public Account defaultAccount() {
        return accountRepository.findFirstByNameOrderById("Compte Principal")
                .orElseGet(() -> accountRepository.findAll().stream().findFirst().orElse(null));
    }

    /**
     * El compte d'un moviment, sencer. De la petició només n'arriba l'id, i per
     * saber si un traspàs compta cal el tipus: un compte a mig carregar
     * semblaria sempre del dia a dia.
     */
    public Account ownAccountOf(Transaction transaction, Account fallback) {
        if (transaction.getAccount() == null || transaction.getAccount().getId() == null) return fallback;
        return accountRepository.findById(transaction.getAccount().getId()).orElse(fallback);
    }

    /**
     * Lliga un moviment amb la seva categoria, empresa i compte, i li aplica
     * el saldo.
     *
     * Ho comparteixen la confirmació d'una importació i l'alta manual. És el
     * codi que mou diners, i tenir-ne dues còpies voldria dir que un arranjament
     * al saldo o a la regla de les fulles s'aplicaria només a una de les dues
     * portes d'entrada.
     *
     * Qui la cridi ha de ser @Transactional i deixar passar les excepcions:
     * si peta a la meitat, el saldo ja s'ha mogut i cal el rollback.
     */
    public void linkAndApplyToBalance(Transaction transaction, Account defaultAccount) {
        // Category (Sempre n'ha d'haver una de les oficials)
        String categoryName = transaction.getCategoryName();
        if (categoryName == null || categoryName.isEmpty()) categoryName = Category.UNCATEGORIZED;

        final String finalCategoryName = categoryName;
        Category category = categoryRepository.findByName(finalCategoryName)
                .orElseGet(this::uncategorized);

        // Les transaccions només s'assignen a fulles: un grup existeix
        // per agregar els seus fills, no per rebre moviments. Si la
        // categoria triada és un grup, el moviment aniria a parar a un
        // node que després tornaria a sumar-lo pels fills i es
        // comptaria dues vegades.
        if (categoryHierarchyService.isGroup(category.getId())) {
            throw new GroupCategoryException(category.getName());
        }
        transaction.setCategory(category);

        // Company (Si no existeix la creem)
        String companyName = transaction.getCompanyName();
        if (companyName == null || companyName.isEmpty()) companyName = "Desconegut";

        InputLimits.requireFits("transactions.company-too-long", companyName, InputLimits.LONG_NAME);
        final String finalCompName = companyName;
        Company company = companyRepository.findByName(finalCompName)
                .orElseGet(() -> companyRepository.save(new Company(finalCompName)));
        transaction.setCompany(company);

        // Assegurar que el tipus es manté (INCOME/EXPENSE)
        if (transaction.getType() == null) {
            transaction.setType("EXPENSE");
        }

        // Asignar cuenta si no tiene
        if (transaction.getAccount() == null && defaultAccount != null) {
            transaction.setAccount(defaultAccount);
        }

        // Actualizar el saldo de la cuenta
        if (transaction.getAccount() != null) {
            if ("EXPENSE".equals(transaction.getType())) {
                accountService.updateAccountBalance(transaction.getAccount().getId(), transaction.getAmount(), "SUBTRACT");
            } else if ("INCOME".equals(transaction.getType())) {
                accountService.updateAccountBalance(transaction.getAccount().getId(), transaction.getAmount(), "ADD");
            }
        }

        // Un traspàs mou també el saldo de l'altre compte: el que surt d'aquí
        // hi entra. És el que fa que Trade Republic pugi sense importar-ne
        // l'extracte.
        internalTransfers.applyToCounterpart(transaction);
    }

    /** Si el nom és el d'un grup, que no pot rebre moviments. */
    public boolean isGroupCategory(String categoryName) {
        return categoryName != null && categoryRepository.findByName(categoryName)
                .map(category -> categoryHierarchyService.isGroup(category.getId())).orElse(false);
    }

    /** Es torna a crear si no hi és: abans se li podia canviar el nom, i importar fallava. */
    private Category uncategorized() {
        return categoryRepository.findByName(Category.UNCATEGORIZED)
                .orElseGet(() -> categoryRepository.save(new Category(Category.UNCATEGORIZED)));
    }

    /**
     * Desfà el que un moviment va fer al saldo del seu compte.
     *
     * A l'inrevés que en desar-lo: una despesa va restar, així que ara suma.
     * Ho comparteixen esborrar i editar —editar és desfer i tornar a aplicar—,
     * i el compte que es toca és el que tenia abans, no el nou.
     */
    public void revertFromBalance(Transaction transaction) {
        internalTransfers.revertFromCounterpart(transaction);
        if (transaction.getAccount() == null || transaction.getAmount() == null) return;

        if ("EXPENSE".equals(transaction.getType())) {
            accountService.updateAccountBalance(
                    transaction.getAccount().getId(), transaction.getAmount(), "ADD");
        } else if ("INCOME".equals(transaction.getType())) {
            accountService.updateAccountBalance(
                    transaction.getAccount().getId(), transaction.getAmount(), "SUBTRACT");
        }
    }

    /**
     * Si el traspàs té l'altra pota desada com un moviment normal, la treu.
     *
     * És el mateix diner: el traspàs ja mou el saldo de l'altre compte, i
     * l'altra pota el mouria un segon cop i sortiria a l'anàlisi com un
     * ingrés o una despesa que no han existit. Es desfà el seu saldo i
     * s'esborra; tornar a importar aquell extracte la reconeixerà com l'altra
     * pota i no la tornarà a desar.
     *
     * @return el moviment tret, o null si no n'hi havia cap
     */
    public Transaction absorbOtherLeg(Transaction transfer) {
        if (!transfer.isTransfer()) return null;
        return internalTransfers.findUnmarkedOtherLeg(transfer)
                .map(otherLeg -> {
                    revertFromBalance(otherLeg);
                    transactionRepository.delete(otherLeg);
                    return otherLeg;
                })
                .orElse(null);
    }

    /**
     * Les parts que porta un moviment que encara no s'ha desat, validades.
     *
     * Un moviment dividit agafa com a categoria la de la primera part: la
     * seva ja no compta, però si es treu la divisió és la que tornarà a valer,
     * i la que hagués proposat la IA podria ser un grup i fer fallar el desat.
     */
    public List<TransactionPart> splitBeforeSaving(Transaction transaction) {
        List<TransactionPart> parts = transactionPartService.validate(transaction, transaction.getParts());
        if (!parts.isEmpty()) {
            transaction.setCategoryName(parts.get(0).getCategory().getName());
            transaction.setDebt(null);
            transaction.setDebtReceipt(null);
        }
        return parts;
    }
}
