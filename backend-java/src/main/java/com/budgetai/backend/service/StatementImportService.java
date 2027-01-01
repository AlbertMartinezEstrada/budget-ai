package com.budgetai.backend.service;

import com.budgetai.backend.i18n.Message;
import com.budgetai.backend.i18n.Messages;
import com.budgetai.backend.model.Account;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.model.TransactionPart;
import com.budgetai.backend.repository.TransactionRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Preparar i desar un lot de línies del banc, vinguin d'un CSV o de la
 * connexió amb el banc.
 */
@Service
public class StatementImportService {

    private final TransactionLedger ledger;
    private final TransactionHasher transactionHasher;
    private final TransactionRepository transactionRepository;
    private final TransactionPartService transactionPartService;
    private final DebtService debtService;
    private final SharedExpenseService sharedExpenseService;
    private final ImportRuleService importRuleService;
    private final InternalTransferService internalTransfers;
    private final RepeatedTransactionService repeatedTransactions;
    private final CategoryMemory categoryMemory;
    private final ApplicationEventPublisher eventPublisher;

    public StatementImportService(TransactionLedger ledger, TransactionHasher transactionHasher,
                                  TransactionRepository transactionRepository,
                                  TransactionPartService transactionPartService, DebtService debtService,
                                  SharedExpenseService sharedExpenseService, ImportRuleService importRuleService,
                                  InternalTransferService internalTransfers,
                                  RepeatedTransactionService repeatedTransactions,
                                  CategoryMemory categoryMemory, ApplicationEventPublisher eventPublisher) {
        this.ledger = ledger;
        this.transactionHasher = transactionHasher;
        this.transactionRepository = transactionRepository;
        this.transactionPartService = transactionPartService;
        this.debtService = debtService;
        this.sharedExpenseService = sharedExpenseService;
        this.importRuleService = importRuleService;
        this.internalTransfers = internalTransfers;
        this.repeatedTransactions = repeatedTransactions;
        this.categoryMemory = categoryMemory;
        this.eventPublisher = eventPublisher;
    }

    /** @param joined els traspassos que han absorbit l'altra pota, ja desada com un moviment normal */
    public record Result(int saved, int skipped, long joined) {
    }

    /**
     * Marca el que la revisió ha d'ensenyar. No desa res.
     *
     * @param hashesInStatement els de totes les línies de l'extracte, també les ja importades
     * @param fromConnection si venen de la connexió amb el banc i no d'un CSV: el text i la data
     *                       poden canviar, i els repetits es busquen amb més marge
     */
    public void prepareForReview(List<Transaction> lines, Account importAccount, Collection<String> hashesInStatement,
                                 boolean fromConnection) {
        // 0. El que l'usuari ja va decidir per a aquell comerç mana sobre la IA.
        categoryMemory.apply(lines);

        // 1. Les regles de l'usuari. Van després de la IA a
        //    posta: una regla és una decisió explícita seva i ha de manar
        //    sobre el que endevini el model.
        importRuleService.apply(lines);

        // 2. Els traspassos: els que ha marcat una regla, i les línies que
        //    són l'altra pota d'un traspàs ja desat des de l'altre compte.
        internalTransfers.prepareForReview(lines, importAccount);

        // 3. El que s'assembla a un moviment que el compte ja té: el que
        //    s'havia apuntat a mà, o el mateix extracte en un altre format.
        repeatedTransactions.prepareForReview(lines, importAccount, hashesInStatement, fromConnection);

        // 4. La moneda només es diu si no és la del compte.
        String accountCurrency = importAccount != null && importAccount.getCurrency() != null
                ? importAccount.getCurrency() : "EUR";
        lines.stream()
                .filter(transaction -> accountCurrency.equalsIgnoreCase(transaction.getStatementCurrency()))
                .forEach(transaction -> transaction.setStatementCurrency(null));
    }

    /**
     * Desa les línies i mou els saldos, tot o res. Les que el compte ja té se salten.
     */
    @Transactional
    public Result confirm(List<Transaction> confirmedTransactions) {
        // Obtener la cuenta principal por defecto
        Account defaultAccount = ledger.defaultAccount();

        // El hash es torna a calcular aquí, no arriba del client.
        //
        // Porta @JsonIgnore a propòsit —no ha de sortir mai cap al
        // navegador—, i per tant tampoc pot tornar-ne. Mentre es llegia del
        // cos de la petició era sempre null: la comprovació de duplicats no
        // descartava mai res, els moviments es desaven amb el hash a null i
        // la columna única no ho impedia perquè PostgreSQL admet tants
        // nulls com vulguis. Confirmar dues vegades el mateix lot —un doble
        // clic, un reintent després d'un error— el desava repetit.
        // El compte s'assigna abans de comparar, perquè forma part de la
        // identitat del moviment.
        for (Transaction transaction : confirmedTransactions) {
            transaction.setAccount(ledger.ownAccountOf(transaction, defaultAccount));
            transaction.setVerificationHash(transactionHasher.hash(transaction));
            // La revisió vincula a un deute el Bizum que torna una despesa
            // compartida d'abans. deute_id es llegeix igual per les tres
            // portes d'entrada: sense resoldre'l, un -1 arribaria a la base
            // de dades com a clau forana.
            transaction.setDebt(debtService.resolveForLink(transaction.getDebt()));
            if (transaction.getDebt() == null) transaction.setDebtReceipt(null);
        }

        Set<String> incomingHashes = confirmedTransactions.stream()
                .map(Transaction::getVerificationHash)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        Set<String> alreadyStored = incomingHashes.isEmpty()
                ? Set.of()
                : transactionRepository.findByVerificationHashIn(incomingHashes).stream()
                        .map(StatementImportService::identityOf)
                        .collect(Collectors.toSet());

        // Un lot pot portar dues vegades la mateixa fila, amb el saldo i
        // tot, si algú ha enganxat dos extractes; sense el segon filtre passarien totes dues i la columna
        // única rebentaria la transacció sencera.
        Set<String> seen = new HashSet<>();
        List<Transaction> toPersist = confirmedTransactions.stream()
                .filter(transaction -> !alreadyStored.contains(identityOf(transaction)))
                .filter(transaction -> seen.add(identityOf(transaction)))
                .collect(Collectors.toList());

        int skipped = confirmedTransactions.size() - toPersist.size();

        if (toPersist.isEmpty()) return new Result(0, skipped, 0);

        // Les despeses compartides (el sopar i els Bizums que el tornen)
        // creen el seu deute i posen les parts al pagament abans de validar
        // les parts de totes les files: també es comproven com les altres.
        sharedExpenseService.applyToImport(toPersist);

        // Les parts de totes les files es comproven abans de moure cap
        // saldo: si una no quadra, no s'ha d'importar res, i el missatge ha
        // de dir quina és.
        Map<Transaction, List<TransactionPart>> partsByTransaction = new IdentityHashMap<>();
        for (Transaction transaction : toPersist) {
            List<TransactionPart> parts;
            try {
                internalTransfers.link(transaction, transaction.getAccount(),
                        internalTransfers.resolve(transaction.getCounterpartAccount(), transaction.getAccount()));
                parts = ledger.splitBeforeSaving(transaction);
            } catch (IllegalArgumentException exception) {
                throw new InvalidInputException(Message.of("upload.row-failed",
                        "row", describe(transaction), "reason", Messages.reasonOf(exception)), exception);
            }
            if (!parts.isEmpty()) partsByTransaction.put(transaction, parts);
        }

        for (Transaction transaction : toPersist) {
            ledger.linkAndApplyToBalance(transaction, defaultAccount);
        }

        transactionRepository.saveAll(toPersist);
        eventPublisher.publishEvent(new TransactionsChanged());
        partsByTransaction.forEach(transactionPartService::store);

        // Una regla pot marcar com a traspàs una línia l'altra pota de la
        // qual ja s'havia importat de l'altre extracte, com un moviment
        // normal: es treu, perquè el traspàs ja mou aquell saldo.
        long joined = toPersist.stream()
                .filter(Transaction::isTransfer)
                .map(ledger::absorbOtherLeg)
                .filter(Objects::nonNull)
                .count();

        return new Result(toPersist.size(), skipped, joined);
    }

    /**
     * Identitat d'un moviment importat: la seva línia d'extracte i el compte.
     *
     * El hash sol no basta des que hi ha diversos comptes. Un traspàs produeix
     * el mateix import el mateix dia a dos extractes diferents, i mirant només
     * el hash el segon es prenia per un duplicat i es descartava en silenci
     * —just el moviment que l'usuari vol veure a l'altre compte—.
     */
    private static String identityOf(Transaction transaction) {
        Long accountId = transaction.getAccount() != null ? transaction.getAccount().getId() : null;
        return transaction.getVerificationHash() + "@" + accountId;
    }

    /** «Moviment del 2026-10-01, Trade Republic, 500,00 €»: per dir quina fila falla. */
    private static Message describe(Transaction transaction) {
        return Message.of("upload.row", "date", transaction.getDate(), "company", transaction.getEmpresa(),
                "amount", transaction.getAmount() != null ? transaction.getAmount() : "?");
    }
}
