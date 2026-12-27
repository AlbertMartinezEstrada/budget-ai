package com.budgetai.backend.bank;

import com.budgetai.backend.bank.BankServiceException.Reason;
import com.budgetai.backend.model.Account;
import com.budgetai.backend.model.BankAccount;
import com.budgetai.backend.model.BankLine;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.repository.BankAccountRepository;
import com.budgetai.backend.repository.BankConnectionRepository;
import com.budgetai.backend.repository.BankLineRepository;
import com.budgetai.backend.repository.TransactionRepository;
import com.budgetai.backend.service.AiEngineService;
import com.budgetai.backend.service.ConflictException;
import com.budgetai.backend.service.InternalTransferService;
import com.budgetai.backend.service.RepeatedTransactionService;
import com.budgetai.backend.service.StatementImportService;
import com.budgetai.backend.service.TransactionLedger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

/**
 * Porta els moviments nous dels bancs connectats.
 *
 * El que és clar es desa sol, pel mateix camí que un extracte confirmat. El que
 * demana una decisió —sembla repetit, és l'altra pota d'un traspàs, no diu què
 * és, ve en una altra moneda o la IA dubta— es queda per revisar i no mou cap
 * saldo.
 */
@Service
public class BankSyncService {

    private static final Logger LOG = LoggerFactory.getLogger(BankSyncService.class);

    /** Molts bancs admeten 4 consultes al dia: tres de soles, i en queda una per a l'usuari. */
    private static final Duration BETWEEN_SYNCS = Duration.ofHours(8);
    /** Es torna a mirar enrere: un càrrec pot arribar tard amb la data de fa dies. */
    private static final int OVERLAP_DAYS = 10;

    /** @param error per què no s'ha pogut consultar, o null */
    public record SyncResult(int saved, int pending, BankServiceException error) {
    }

    /** @param lastLineId l'última línia que s'ha ensenyat: les que arribin després no s'han revisat */
    public record Review(Account account, List<Transaction> transactions, long lastLineId) {
    }

    private final EnableBankingClient client;
    private final BankStatementReader reader;
    private final BankConnectionService connectionService;
    private final BankConnectionRepository connections;
    private final BankAccountRepository bankAccounts;
    private final BankLineRepository bankLines;
    private final TransactionRepository transactions;
    private final AiEngineService aiEngine;
    private final StatementImportService statementImport;
    private final TransactionLedger ledger;
    private final EnableBankingKey key;
    private final TransactionTemplate inTransaction;

    /** Una consulta alhora: dues del mateix compte desarien les mateixes línies. */
    private final ReentrantLock syncing = new ReentrantLock();

    public BankSyncService(EnableBankingClient client, BankStatementReader reader, BankConnectionService connectionService,
                           BankConnectionRepository connections, BankAccountRepository bankAccounts,
                           BankLineRepository bankLines, TransactionRepository transactions, AiEngineService aiEngine,
                           StatementImportService statementImport, TransactionLedger ledger, EnableBankingKey key,
                           TransactionTemplate inTransaction) {
        this.client = client;
        this.reader = reader;
        this.connectionService = connectionService;
        this.connections = connections;
        this.bankAccounts = bankAccounts;
        this.bankLines = bankLines;
        this.transactions = transactions;
        this.aiEngine = aiEngine;
        this.statementImport = statementImport;
        this.ledger = ledger;
        this.key = key;
        this.inTransaction = inTransaction;
    }

    /** Amb el PC apagat no es consulta res; en engegar-lo es posa al dia. */
    @Scheduled(initialDelayString = "${app.banks.first-check}", fixedDelayString = "${app.banks.check-every}")
    public void syncDue() {
        if (!key.isPresent()) return;
        Instant now = Instant.now();
        for (BankAccount bankAccount : bankAccounts.findByAccountIsNotNullOrderById()) {
            boolean due = bankAccount.getLastAttemptAt() == null
                    || !bankAccount.getLastAttemptAt().plus(BETWEEN_SYNCS).isAfter(now);
            if (!due || !bankAccount.getConnection().isUsableAt(now)) continue;
            try {
                SyncResult result = sync(bankAccount.getId());
                LOG.info("Banc {}: {} moviments desats, {} per revisar.",
                        bankAccount.getConnection().getBankName(), result.saved(), result.pending());
            } catch (RuntimeException exception) {
                // Un compte que falla no ha de deixar els altres sense consultar.
                LOG.error("Banc {}: no s'han pogut portar els moviments.",
                        bankAccount.getConnection().getBankName(), exception);
            }
        }
    }

    public SyncResult sync(Long bankAccountId) {
        syncing.lock();
        try {
            return syncLocked(connectionService.require(bankAccountId));
        } finally {
            syncing.unlock();
        }
    }

    private SyncResult syncLocked(BankAccount bankAccount) {
        Account account = bankAccount.getAccount();
        if (account == null) throw new ConflictException("banks.account-not-assigned");
        Instant now = Instant.now();
        if (!bankAccount.getConnection().isUsableAt(now)) {
            return failed(bankAccount, now, new BankServiceException(Reason.EXPIRED, "banks.service-expired"));
        }

        LocalDate from = firstDay(bankAccount);
        List<Transaction> statement;
        try {
            statement = reader.read(client.transactions(bankAccount.getUid(), from), from);
        } catch (BankServiceException exception) {
            return failed(bankAccount, now, exception);
        }

        List<BankLine> known = bankLines.findByBankAccountIdOrderByDateDescIdDesc(bankAccount.getId());
        Set<String> knownHashes = known.stream().map(BankLine::getHash).collect(Collectors.toSet());
        Set<String> statementHashes = hashesOf(statement);
        Set<String> alreadyInAccount = storedHashes(statementHashes, account);

        List<Transaction> unseen = statement.stream()
                .filter(line -> !knownHashes.contains(line.getVerificationHash())).toList();
        List<Transaction> incoming = unseen.stream()
                .filter(line -> !alreadyInAccount.contains(line.getVerificationHash())).toList();

        // Fora de la transacció: Gemini pot trigar dos minuts.
        aiEngine.classifyTransactions(incoming);
        statementImport.prepareForReview(incoming, account, statementHashes, true);
        List<Transaction> clear = clearLines(incoming);
        // Es copien abans de desar: desar un moviment el modifica.
        List<BankLine> newLines = unseen.stream()
                .map(line -> BankLine.of(bankAccount, line,
                        clear.contains(line) || alreadyInAccount.contains(line.getVerificationHash())
                                ? BankLine.Status.SAVED : BankLine.Status.PENDING))
                .toList();

        // Una línia que el banc ja no envia no existeix: l'autorització d'una
        // targeta que ha passat a ser un càrrec. Si no ha enviat res, no es treu
        // cap: sembla més un error del banc que un compte buidat.
        List<BankLine> gone = statement.isEmpty() ? List.of() : known.stream()
                .filter(line -> !line.getDate().isBefore(from) && !statementHashes.contains(line.getHash()))
                .toList();

        int saved = clear.size();
        try {
            inTransaction.executeWithoutResult(status -> {
                clear.forEach(line -> line.setAccount(account));
                if (!clear.isEmpty()) statementImport.confirm(clear);
                storeLines(bankAccount.getId(), newLines, gone, now);
            });
        } catch (RuntimeException exception) {
            // Desar-ho sol no ha pogut ser: que ho decideixi l'usuari, que veurà el motiu en confirmar.
            LOG.error("No s'han pogut desar sols els moviments del banc; queden per revisar.", exception);
            Set<String> clearHashes = hashesOf(clear);
            List<BankLine> toReview = newLines.stream().peek(line -> {
                line.setId(null);
                if (clearHashes.contains(line.getHash())) line.setStatus(BankLine.Status.PENDING);
            }).toList();
            saved = 0;
            inTransaction.executeWithoutResult(status -> storeLines(bankAccount.getId(), toReview, gone, now));
        }
        // De tots els comptes: el traspàs que s'acaba de desar pot explicar una línia que ja esperava en un altre.
        bankAccounts.findByAccountIsNotNullOrderById().forEach(this::settleTransferLegs);
        int pending = Math.toIntExact(bankLines.countByBankAccountIdAndStatus(bankAccount.getId(), BankLine.Status.PENDING));
        return new SyncResult(saved, pending, null);
    }

    /**
     * L'altra pota d'un traspàs ja desat no és cap decisió: aquells diners ja han mogut els dos saldos.
     * Sense això, un compte on només entren i surten diners propis demanaria revisar-ho tot.
     *
     * Si el compte té una altra línia igual aquells dies, el traspàs podria ser el de l'altra: es pregunta.
     */
    private void settleTransferLegs(BankAccount bankAccount) {
        inTransaction.executeWithoutResult(status -> {
            List<BankLine> lines = bankLines.findByBankAccountIdOrderByDateDescIdDesc(bankAccount.getId());
            List<BankLine> pending = lines.stream().filter(line -> line.getStatus() == BankLine.Status.PENDING).toList();
            if (pending.isEmpty()) return;
            List<Transaction> candidates = pending.stream().map(BankLine::toTransaction).toList();
            statementImport.prepareForReview(candidates, bankAccount.getAccount(),
                    lines.stream().map(BankLine::getHash).collect(Collectors.toSet()), true);
            for (int index = 0; index < pending.size(); index++) {
                BankLine line = pending.get(index);
                Transaction candidate = candidates.get(index);
                if (candidate.getRegisteredTransferId() == null || candidate.getStatementCurrency() != null) continue;
                if (lines.stream().anyMatch(other -> other != line && couldBeTheSameLeg(other, line))) continue;
                line.setStatus(BankLine.Status.SAVED);
                bankLines.save(line);
            }
        });
    }

    private static boolean couldBeTheSameLeg(BankLine first, BankLine second) {
        return first.getType().equals(second.getType()) && first.getAmount().compareTo(second.getAmount()) == 0
                && Math.abs(ChronoUnit.DAYS.between(first.getDate(), second.getDate())) <= 2 * InternalTransferService.MATCHING_DAYS;
    }

    private void storeLines(Long bankAccountId, List<BankLine> newLines, List<BankLine> gone, Instant now) {
        bankLines.deleteAllByIdInBatch(gone.stream().map(BankLine::getId).toList());
        bankLines.saveAll(newLines);
        BankAccount current = connectionService.require(bankAccountId);
        current.setLastAttemptAt(now);
        current.setSyncedAt(now);
        current.setLastError(null);
        bankAccounts.save(current);
    }

    private SyncResult failed(BankAccount bankAccount, Instant now, BankServiceException exception) {
        inTransaction.executeWithoutResult(status -> {
            BankAccount current = connectionService.require(bankAccount.getId());
            current.setLastAttemptAt(now);
            current.setLastError(exception.reason().name());
            if (exception.reason() == Reason.EXPIRED && current.getConnection().isUsableAt(now)) {
                // El banc l'ha tancat abans d'hora: a la pantalla ha de sortir que toca renovar-lo.
                current.getConnection().setValidUntil(now);
                connections.save(current.getConnection());
            }
            bankAccounts.save(current);
        });
        int pending = Math.toIntExact(bankLines.countByBankAccountIdAndStatus(bankAccount.getId(), BankLine.Status.PENDING));
        return new SyncResult(0, pending, exception);
    }

    private static LocalDate firstDay(BankAccount bankAccount) {
        LocalDate start = bankAccount.getSyncFrom();
        if (bankAccount.getSyncedAt() == null) return start;
        LocalDate overlap = bankAccount.getSyncedAt().atZone(ZoneId.systemDefault()).toLocalDate().minusDays(OVERLAP_DAYS);
        return overlap.isAfter(start) ? overlap : start;
    }

    /** Si dues de noves poden ser el mateix pagament, es desa la primera i l'altra es pregunta. */
    private List<Transaction> clearLines(List<Transaction> incoming) {
        List<Transaction> clear = new ArrayList<>();
        incoming.stream().filter(this::isClear).sorted(Comparator.comparing(Transaction::getDate)).forEach(line -> {
            if (clear.stream().noneMatch(earlier -> RepeatedTransactionService.maybeSamePayment(line, earlier))) {
                clear.add(line);
            }
        });
        return clear;
    }

    /** Si es pot desar sense preguntar res. */
    private boolean isClear(Transaction line) {
        // Sense concepte no se sap ni si és una despesa: Trade Republic no diu
        // si uns diners són un pagament o una compra d'accions.
        return line.getOriginalConcept() != null
                && line.getRegisteredTransferId() == null
                && line.getPossibleRepeat() == null
                && line.getStatementCurrency() == null
                && !Boolean.TRUE.equals(line.getDoubtfulCategory())
                && !ledger.isGroupCategory(line.getCategoryName());
    }

    /** Les línies per revisar, preparades com les d'un extracte acabat de pujar. */
    public Review review(Long bankAccountId) {
        BankAccount bankAccount = connectionService.require(bankAccountId);
        Account account = bankAccount.getAccount();
        if (account == null) throw new ConflictException("banks.account-not-assigned");
        List<BankLine> lines = bankLines.findByBankAccountIdOrderByDateDescIdDesc(bankAccountId);
        Set<String> hashes = lines.stream().map(BankLine::getHash).collect(Collectors.toCollection(HashSet::new));
        List<BankLine> pending = lines.stream().filter(line -> line.getStatus() == BankLine.Status.PENDING).toList();
        // Una confirmació que no va arribar a tancar la revisió: ja hi són.
        Set<String> stored = storedHashes(hashes, account);

        List<Transaction> toReview = new ArrayList<>(pending.stream()
                .filter(line -> !stored.contains(line.getHash())).map(BankLine::toTransaction).toList());
        statementImport.prepareForReview(toReview, account, hashes, true);
        return new Review(account, toReview, pending.stream().mapToLong(BankLine::getId).max().orElse(0));
    }

    /**
     * Tanca una revisió: el que s'ha desat, desat, i la resta no es torna a proposar.
     */
    public void closeReview(Long bankAccountId, long lastLineId) {
        inTransaction.executeWithoutResult(status -> {
            BankAccount bankAccount = connectionService.require(bankAccountId);
            if (bankAccount.getAccount() == null) throw new ConflictException("banks.account-not-assigned");
            List<BankLine> reviewed = bankLines.findByBankAccountIdOrderByDateDescIdDesc(bankAccountId).stream()
                    .filter(line -> line.getStatus() == BankLine.Status.PENDING && line.getId() <= lastLineId)
                    .toList();
            Set<String> stored = storedHashes(reviewed.stream().map(BankLine::getHash).collect(Collectors.toSet()),
                    bankAccount.getAccount());
            reviewed.forEach(line -> line.setStatus(
                    stored.contains(line.getHash()) ? BankLine.Status.SAVED : BankLine.Status.DISCARDED));
            bankLines.saveAll(reviewed);
        });
    }

    public long pendingCount(Long bankAccountId) {
        return bankLines.countByBankAccountIdAndStatus(bankAccountId, BankLine.Status.PENDING);
    }

    private Set<String> storedHashes(Set<String> hashes, Account account) {
        if (hashes.isEmpty()) return Set.of();
        return transactions.findByVerificationHashIn(hashes).stream()
                .filter(stored -> stored.getAccount() != null
                        && Objects.equals(stored.getAccount().getId(), account.getId()))
                .map(Transaction::getVerificationHash)
                .collect(Collectors.toSet());
    }

    private static Set<String> hashesOf(List<Transaction> lines) {
        return lines.stream().map(Transaction::getVerificationHash).collect(Collectors.toSet());
    }
}
