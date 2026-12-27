package com.budgetai.backend.service;

import com.budgetai.backend.model.Account;
import com.budgetai.backend.repository.AccountRepository;
import com.budgetai.backend.repository.ImportRuleRepository;
import com.budgetai.backend.repository.RecurringTransactionRepository;
import com.budgetai.backend.repository.TransactionRepository;
import com.budgetai.backend.repository.TransferRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

@Service
public class AccountService {

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private TransferRepository transferRepository;

    @Autowired
    private ImportRuleRepository importRuleRepository;

    @Autowired
    private RecurringTransactionRepository recurringTransactionRepository;

    public List<Account> getAllAccounts() {
        return accountRepository.findAll();
    }

    public List<Account> getActiveAccounts() {
        return accountRepository.findByActiveTrue();
    }

    public Optional<Account> getAccountById(Long id) {
        return accountRepository.findById(id);
    }

    @Transactional
    public Account createAccount(Account account) {
        account.setName(requireName(account.getName()));
        return accountRepository.save(account);
    }

    /** Un nom de només espais deixava una targeta sense nom que no se sabia què era. */
    private static String requireName(String name) {
        if (name == null || name.isBlank()) throw new InvalidInputException("common.name-missing");
        InputLimits.requireNameFits(name.strip(), InputLimits.SHORT_NAME);
        return name.strip();
    }

    // Actualització parcial: només s'apliquen els camps que arriben informats.
    // Abans es copiaven a cegues, de manera que un formulari que no enviés
    // "activa" i "moneda" deixava el compte desactivat i sense divisa.
    @Transactional
    public Account updateAccount(Long id, Account updatedAccount) {
        return accountRepository.findById(id)
                .map(account -> {
                    if (updatedAccount.getName() != null) account.setName(requireName(updatedAccount.getName()));
                    if (updatedAccount.getType() != null) account.setType(updatedAccount.getType());
                    if (updatedAccount.getCurrentBalance() != null) account.setCurrentBalance(updatedAccount.getCurrentBalance());
                    if (updatedAccount.getCurrency() != null) account.setCurrency(updatedAccount.getCurrency());
                    if (updatedAccount.getActive() != null) account.setActive(updatedAccount.getActive());
                    if (updatedAccount.getColor() != null) account.setColor(updatedAccount.getColor());
                    return accountRepository.save(account);
                })
                .orElseThrow(() -> new NotFoundException("not-found.account", id));
    }

    // Esborrar un compte amb moviments associats trencava la clau forana i
    // arribava a la interfície com un 500 genèric.
    @Transactional
    public void deleteAccount(Long id) {
        long transactionCount = transactionRepository.countByAccountId(id);
        if (transactionCount > 0) {
            throw new ConflictException("accounts.delete-has-transactions", "count", transactionCount);
        }

        if (!transferRepository.findByAccountId(id).isEmpty()) {
            throw new ConflictException("accounts.delete-has-transfers");
        }

        // Els traspassos en què és l'altre costat pengen d'un altre compte, i
        // la clau forana els deixava sense destí en esborrar-lo: els diners
        // desapareixien amb el compte i el moviment no deia on havien anat.
        long counterpartCount = transactionRepository.findTransfersWithCounterpart(id).size();
        if (counterpartCount > 0) {
            throw new ConflictException("accounts.delete-is-counterpart", "count", counterpartCount);
        }

        long recurringCount = recurringTransactionRepository.countByAccount(id);
        if (recurringCount > 0) {
            throw new ConflictException("accounts.delete-has-recurring", "count", recurringCount);
        }

        // La regla es quedaria activa i sense fer res.
        long ruleCount = importRuleRepository.countByTransferAccount(id);
        if (ruleCount > 0) {
            throw new ConflictException("accounts.delete-has-rules", "count", ruleCount);
        }

        recurringTransactionRepository.clearAccount(id);
        accountRepository.deleteById(id);
    }

    @Transactional
    public void updateAccountBalance(Long accountId, BigDecimal amount, String operation) {
        if (amount == null) {
            throw new InvalidInputException("accounts.adjust-amount-missing");
        }

        Account account = accountRepository.findById(accountId)
                .orElseThrow(() -> new NotFoundException("not-found.account", accountId));

        // Un compte creat abans que la columna tingués valor per defecte pot
        // tenir el saldo a null; tractar-lo com a zero evita un NPE.
        BigDecimal balance = account.getCurrentBalance() != null
                ? account.getCurrentBalance()
                : BigDecimal.ZERO;

        if ("ADD".equals(operation)) {
            account.setCurrentBalance(balance.add(amount));
        } else if ("SUBTRACT".equals(operation)) {
            account.setCurrentBalance(balance.subtract(amount));
        } else {
            throw new InvalidInputException("accounts.adjust-operation", "operation", operation);
        }

        accountRepository.save(account);
    }
}
