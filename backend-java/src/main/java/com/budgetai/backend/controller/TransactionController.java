package com.budgetai.backend.controller;

import com.budgetai.backend.i18n.Messages;
import com.budgetai.backend.service.CategoryMemory;
import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.Account;
import com.budgetai.backend.model.Company;
import com.budgetai.backend.model.Debt;
import com.budgetai.backend.model.PossibleRepeat;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.model.TransactionPart;
import com.budgetai.backend.repository.AccountRepository;
import com.budgetai.backend.repository.CompanyRepository;
import com.budgetai.backend.repository.TransactionRepository;
import com.budgetai.backend.service.AiEngineService;
import com.budgetai.backend.service.BankReaderService;
import com.budgetai.backend.service.DebtService;
import com.budgetai.backend.service.InternalTransferService;
import com.budgetai.backend.service.RepeatedTransactionService;
import com.budgetai.backend.service.SharedExpenseService;
import com.budgetai.backend.service.StatementImportService;
import com.budgetai.backend.service.GroupCategoryException;
import com.budgetai.backend.service.TransactionLedger;
import com.budgetai.backend.service.TransactionPartService;
import com.budgetai.backend.service.TransactionsChanged;
import com.budgetai.backend.service.InvalidInputException;
import com.budgetai.backend.service.NotFoundException;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@RestController
@RequestMapping("/")
public class TransactionController {

    @Autowired
    private BankReaderService bankReaderService;

    @Autowired
    private AiEngineService aiEngineService;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private CompanyRepository companyRepository;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private DebtService debtService;

    /** Avisa la cerca per significat (TransactionIndexer) que hi ha moviments nous o canviats. */
    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @Autowired
    private TransactionLedger ledger;

    @Autowired
    private StatementImportService statementImport;

    @Autowired
    private TransactionPartService transactionPartService;

    @Autowired
    private InternalTransferService internalTransfers;

    @Autowired
    private RepeatedTransactionService repeatedTransactions;

    @Autowired
    private SharedExpenseService sharedExpenseService;

    @GetMapping("/")
    public Map<String, String> readRoot() {
        return Map.of("status", "API Budget AI (Java) con BBDD profesional funcionant correctament", "version", "2.0");
    }

    @PostMapping("/upload-csv")
    public ResponseEntity<?> uploadCsv(@RequestParam("file") MultipartFile file,
                                      @RequestParam(required = false) Long accountId) {
        try {
            // 1. Read and clean CSV
            List<Transaction> initialTransactions = bankReaderService.readBankCsv(file);

            if (initialTransactions.isEmpty()) {
                return ResponseEntity.badRequest().body(Map.of("error", Messages.get("upload.no-transactions")));
            }

            // 2. Es descarta el que ja s'ha importat en aquest mateix compte.
            //
            // El compte hi entra perquè un traspàs deixa el mateix import el
            // mateix dia als extractes dels dos comptes. Mirant només el hash,
            // la segona pota es filtrava aquí i l'usuari no arribava ni a
            // veure-la a la pantalla de revisió.
            Account importAccount = accountId != null
                    ? accountRepository.findById(accountId).orElse(null)
                    : ledger.defaultAccount();
            Long importAccountId = importAccount != null ? importAccount.getId() : null;
            Set<String> hashesInFile = initialTransactions.stream()
                    .map(Transaction::getVerificationHash).collect(Collectors.toSet());
            Set<String> alreadyInAccount = transactionRepository.findByVerificationHashIn(hashesInFile).stream()
                    .filter(stored -> Objects.equals(importAccountId,
                            stored.getAccount() != null ? stored.getAccount().getId() : null))
                    .map(Transaction::getVerificationHash)
                    .collect(Collectors.toSet());
            List<Transaction> newTransactions = initialTransactions.stream()
                    .filter(transaction -> !alreadyInAccount.contains(transaction.getVerificationHash()))
                    .collect(Collectors.toList());

            if (newTransactions.isEmpty()) {
                return ResponseEntity.ok(Map.of(
                        "status", "info",
                        "message", Messages.get("upload.all-exist"),
                        "data", new ArrayList<>()
                ));
            }

            // 3. La IA, i al damunt les regles, els traspassos i els repetits.
            List<Transaction> classifiedTransactions = aiEngineService.classifyTransactions(newTransactions);
            statementImport.prepareForReview(classifiedTransactions, importAccount, hashesInFile, false);

            return ResponseEntity.ok(Map.of(
                    "status", "review",
                    "message", Messages.get("upload.review", "found", classifiedTransactions.size()),
                    "data", classifiedTransactions
            ));

        } catch (Exception exception) {
            // Un CSV il·legible és culpa del fitxer (400) i el motiu ha
            // d'arribar; qualsevol altra cosa és nostra (500) i va al log.
            HttpStatus status = ClientErrors.isForTheUser(exception)
                    ? HttpStatus.BAD_REQUEST
                    : HttpStatus.INTERNAL_SERVER_ERROR;
            // El nom del fitxer i el compte, perquè la línia del log digui
            // quin extracte ha fallat sense haver de demanar-lo.
            String context = "Pujar extracte «" + file.getOriginalFilename() + "» ("
                    + (file.getSize() / 1024) + " KB, compte " + (accountId != null ? accountId : "per defecte") + ")";
            return ResponseEntity.status(status).body(Map.of("error",
                    Messages.get("upload.processing-failed", "reason", ClientErrors.messageFor(exception, context))));
        }
    }

    /**
     * Alta manual d'un moviment: efectiu, un préstec entre amics, qualsevol
     * cosa que no surti de l'extracte.
     *
     * NO se li calcula hash de verificació, i és a posta. El hash vol dir
     * "aquesta és una línia concreta d'un extracte i la sabré reconèixer".
     * Una alta manual no en té cap, i posar-n'hi un faria que dos cafès de
     * 2,50 € el mateix dia al mateix lloc es prenguessin per un duplicat i el
     * segon es descartés en silenci.
     *
     * @Transactional i sense capturar l'excepció, com la resta del que mou
     * diners: si el desat falla després d'haver tocat el saldo, cal el rollback.
     */
    @PostMapping("/gastos")
    @Transactional
    public ResponseEntity<?> createTransaction(@RequestBody Transaction transaction) {
        if (transaction.getAmount() == null || transaction.getAmount().signum() <= 0) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "error",
                    "message", Messages.get("common.amount-positive")));
        }
        if (transaction.getDate() == null) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "error",
                    "message", Messages.get("transactions.date-missing")));
        }

        // L'import es desa sempre en positiu i el signe viu al tipus, igual que
        // als moviments del CSV. Un negatiu no es normalitza amb abs(): es
        // rebutja a la validació de dalt. Girar-li el signe en silenci seria
        // endevinar què volia dir qui escriu "-12,50" en un ingrés, i pot ser
        // tant "és una despesa" com "m'he equivocat de camp".
        transaction.setVerificationHash(null);

        // El saldo resultant només té sentit quan ve de l'extracte: allà és el
        // que deia el banc en aquell moment. Inventar-lo aquí faria que les
        // dues fonts diguessin coses diferents amb el mateix nom.
        transaction.setBalance(null);

        Account defaultAccount = ledger.defaultAccount();
        Account own = ledger.ownAccountOf(transaction, defaultAccount);
        transaction.setAccount(own);

        // Abans de tocar cap saldo: si el deute no existeix, les parts no
        // quadren o el traspàs va al mateix compte, no s'ha mogut res i es pot
        // respondre sense haver de desfer.
        List<TransactionPart> parts;
        try {
            transaction.setDebt(debtService.resolveForLink(transaction.getDebt()));
            // Un rebut sense deute no vol dir res.
            if (transaction.getDebt() == null) transaction.setDebtReceipt(null);
            internalTransfers.link(transaction, own,
                    internalTransfers.resolve(transaction.getCounterpartAccount(), own));
            parts = ledger.splitBeforeSaving(transaction);
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "error",
                    "message", Messages.forUser(exception)));
        }

        CategoryMemory.decidedByUser(List.of(transaction));
        ledger.linkAndApplyToBalance(transaction, defaultAccount);
        Transaction saved = transactionRepository.save(transaction);
        if (!parts.isEmpty()) transactionPartService.store(saved, parts);
        Transaction joined = ledger.absorbOtherLeg(saved);
        eventPublisher.publishEvent(new TransactionsChanged());

        return ResponseEntity.ok(Map.of(
                "status", "success",
                "message", Messages.get("transactions.added") + joinedNote(joined),
                "id", saved.getId()));
    }

    /**
     * Edita un moviment ja desat.
     *
     * Editar és **desfer i tornar a aplicar**: primer es reverteix el que el
     * moviment havia fet al saldo del seu compte d'abans, i després s'aplica
     * el nou. Sense la reversió, canviar l'import de 40 a 50 restaria 50 més
     * en comptes de 10, i canviar-lo de compte deixaria el saldo mogut als
     * dos.
     *
     * El hash NO es toca. Identifica de quina línia d'extracte ve el moviment,
     * i corregir-ne l'empresa o la categoria no el converteix en una altra
     * línia: recalcular-lo faria que tornar a importar el mateix fitxer el
     * dupliqués, que és justament el que el hash evita.
     *
     * Actualització parcial: un camp absent no s'ha de tocar.
     *
     * @Transactional i sense capturar l'excepció, com la resta del que mou
     * diners.
     */
    @PutMapping("/gastos/{id}")
    @Transactional
    public ResponseEntity<?> updateTransaction(@PathVariable Long id,
                                               @RequestBody Transaction changes) {
        // Abans de tocar cap saldo: no hi ha res a desfer.
        Transaction existing = transactionRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("not-found.transaction", id));

        if (changes.getAmount() != null && changes.getAmount().signum() <= 0) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "error",
                    "message", Messages.get("common.amount-positive")));
        }

        // Les parts tenen el seu camí, que comprova que sumin el total. Si
        // arribessin aquí, s'ignorarien sense dir res.
        if (changes.getParts() != null) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "error",
                    "message", Messages.get("transactions.parts-use-split")));
        }

        // Un moviment dividit no pot canviar d'import sense que les parts
        // deixin de sumar-lo, ni portar el deute al moviment: el vincle és de
        // la part. Es comprova abans de tocar el saldo, com la resta.
        if (transactionPartService.isSplit(id)) {
            if (changes.getAmount() != null && changes.getAmount().compareTo(existing.getAmount()) != 0) {
                return ResponseEntity.badRequest().body(Map.of(
                        "status", "error",
                        "message", Messages.get("transactions.split-amount-change")));
            }
            if (changes.getDebt() != null && changes.getDebt().getId() != null && changes.getDebt().getId() > 0) {
                return ResponseEntity.badRequest().body(Map.of(
                        "status", "error",
                        "message", Messages.get("transactions.split-debt")));
            }
        }

        // El deute es resol abans de desfer el saldo, pel mateix motiu que a
        // l'alta. Null vol dir que no l'han enviat; un negatiu, que el volen
        // desvincular, i resolveForLink el torna com a null.
        Debt debt = existing.getDebt();
        if (changes.getDebt() != null) {
            try {
                debt = debtService.resolveForLink(changes.getDebt());
            } catch (IllegalArgumentException exception) {
                return ResponseEntity.badRequest().body(Map.of(
                        "status", "error",
                        "message", Messages.forUser(exception)));
            }
        }

        // El traspàs també: amb el compte que tindrà després, que pot ser
        // precisament el de l'altre costat.
        Account ownAfter = changes.getAccount() != null && changes.getAccount().getId() != null
                ? accountRepository.findById(changes.getAccount().getId()).orElse(existing.getAccount())
                : existing.getAccount();
        // La mateixa línia d'extracte només pot ser una vegada a cada compte:
        // abans ho rebutjava la base de dades amb un error intern.
        if (existing.getVerificationHash() != null && ownAfter != null
                && transactionRepository.findByVerificationHashIn(List.of(existing.getVerificationHash())).stream()
                        .anyMatch(other -> !other.getId().equals(id) && other.getAccount() != null
                                && ownAfter.getId().equals(other.getAccount().getId()))) {
            throw new InvalidInputException("transactions.same-line-in-account", "account", ownAfter.getName());
        }
        boolean counterpartSent = changes.getCounterpartAccount() != null;
        Account counterpartAfter;
        try {
            counterpartAfter = internalTransfers.resolve(
                    counterpartSent ? changes.getCounterpartAccount() : existing.getCounterpartAccount(), ownAfter);
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "error",
                    "message", Messages.forUser(exception)));
        }
        boolean wasTransfer = existing.isTransfer();
        Category categoryBefore = existing.getCategory();
        Long counterpartBefore = existing.getCounterpartAccountId();

        ledger.revertFromBalance(existing);

        existing.setDebt(debt);
        // El rebut va amb el deute: qui envia el deute diu també quin rebut
        // paga, i null és el que toca. Sense deute, no en paga cap.
        if (changes.getDebt() != null || changes.getDebtReceipt() != null) {
            existing.setDebtReceipt(debt != null ? changes.getDebtReceipt() : null);
        }
        if (changes.getDate() != null) existing.setDate(changes.getDate());
        if (changes.getAmount() != null) existing.setAmount(changes.getAmount());
        if (changes.getType() != null) existing.setType(changes.getType());
        if (changes.getShortDescription() != null) existing.setShortDescription(changes.getShortDescription());
        // Sense categoria a la petició, la que té ara, amb el nom d'ara: el que
        // es va desar pot ser el d'abans de canviar-lo.
        if (changes.getCategoryName() != null) {
            existing.setCategoryName(changes.getCategoryName());
        } else if (existing.getCategory() != null) {
            existing.setCategoryName(existing.getCategory().getName());
        }
        if (changes.getCompanyName() != null) existing.setCompanyName(changes.getCompanyName());
        if (changes.getExcludedFromBudget() != null) {
            existing.setExcludedFromBudget(changes.getExcludedFromBudget());
        }

        if (changes.getAccount() != null && changes.getAccount().getId() != null) {
            accountRepository.findById(changes.getAccount().getId()).ifPresent(existing::setAccount);
        }

        // Si canvia l'altre compte, la marca d'exclòs l'havia posada el traspàs
        // d'abans: es torna a decidir amb el nou, tret que en la mateixa edició
        // diguin què volen. Sense això, passar de Revolut a Trade Republic
        // deixava l'estalvi marcat com a no comptat.
        if (wasTransfer && counterpartSent && changes.getExcludedFromBudget() == null) {
            existing.setExcludedFromBudget(false);
        }
        internalTransfers.link(existing, existing.getAccount(), counterpartAfter);

        // Torna a lligar categoria i empresa —poden haver canviat de nom— i
        // aplica el saldo nou al compte que toqui ara, i al de l'altre costat.
        ledger.linkAndApplyToBalance(existing, existing.getAccount());
        // Canviar-ne la data no vol dir que s'hagi mirat la categoria.
        if (categoryBefore == null || !categoryBefore.getId().equals(existing.getCategory().getId())) {
            CategoryMemory.decidedByUser(List.of(existing));
        }
        transactionRepository.save(existing);

        eventPublisher.publishEvent(new TransactionsChanged());

        // Només si ara és traspàs a un altre compte que abans: si ja ho era,
        // l'altra pota ja es va ajuntar o reconèixer, i un moviment igual que
        // hagi arribat després és un altre.
        Transaction joined = Objects.equals(counterpartBefore, existing.getCounterpartAccountId())
                ? null
                : ledger.absorbOtherLeg(existing);

        return ResponseEntity.ok(Map.of(
                "status", "success",
                "message", Messages.get("transactions.updated") + joinedNote(joined)));
    }

    private static String joinedNote(Transaction joined) {
        if (joined == null) return "";
        return " " + Messages.get("transactions.joined-note",
                "date", joined.getDate(), "account", joined.getAccount().getName());
    }

    /**
     * Els traspassos que no estan marcats: una despesa en un compte i un
     * ingrés del mateix import en un altre, a menys de tres dies. Compten
     * tots dos a l'anàlisi, com si fossin una despesa i un ingrés de debò.
     */
    @GetMapping("/traspassos/sense-marcar")
    public List<Map<String, Object>> unmarkedTransfers() {
        return internalTransfers.unmarkedPairs().stream()
                .map(pair -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("sortida", describeLeg(pair.outgoing()));
                    item.put("entrada", describeLeg(pair.incoming()));
                    item.put("import", pair.outgoing().getAmount());
                    return item;
                })
                .toList();
    }

    /**
     * Els parells de moviments que podrien ser el mateix desat dues vegades.
     * Només els llista: quin sobra, si en sobra algun, ho diu l'usuari
     * esborrant-lo.
     */
    @GetMapping("/gastos/possibles-repetits")
    public List<Map<String, Object>> possibleRepeats() {
        List<RepeatedTransactionService.Pair> pairs = repeatedTransactions.pairs();
        // Un moviment dividit o d'un deute té més feina feta: es diu, perquè
        // no s'esborri just el bo.
        transactionPartService.withParts(pairs.stream()
                .flatMap(pair -> Stream.of(pair.first(), pair.second()))
                .toList());
        return pairs.stream()
                .map(pair -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("compte", pair.first().getAccount().getName());
                    item.put("type", pair.first().getType());
                    item.put("import", pair.first().getAmount());
                    item.put("moviments", Stream.of(pair.first(), pair.second())
                            .map(TransactionController::describeRepeat)
                            .toList());
                    return item;
                })
                .toList();
    }

    private static Map<String, Object> describeRepeat(Transaction transaction) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", transaction.getId());
        item.put("data", transaction.getDate().toString());
        item.put("descripcio", PossibleRepeat.describe(transaction));
        item.put("categoria", transaction.getCategory() != null ? transaction.getCategory().getName() : null);
        item.put("manual", RepeatedTransactionService.isManual(transaction));
        item.put("dividit", transaction.getParts() != null && !transaction.getParts().isEmpty());
        item.put("deute", transaction.getDebt() != null);
        return item;
    }

    private static Map<String, Object> describeLeg(Transaction leg) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", leg.getId());
        item.put("data", leg.getDate() != null ? leg.getDate().toString() : null);
        item.put("compte", leg.getAccount().getName());
        item.put("compte_id", leg.getAccount().getId());
        item.put("descripcio", firstNonBlank(leg.getShortDescription(), leg.getOriginalConcept(), leg.getEmpresa()));
        item.put("categoria", leg.getCategory() != null ? leg.getCategory().getName() : null);
        return item;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value;
        }
        return "";
    }

    public record TransferJoin(
            @JsonProperty("sortida_id") Long outgoingId,
            @JsonProperty("entrada_id") Long incomingId) {
    }

    /**
     * Ajunta les dues potes d'un traspàs desades com a moviments normals.
     *
     * Es queda la sortida, que passa a ser el traspàs (com si s'hagués marcat
     * en importar-la), i l'entrada s'esborra. Els saldos no canvien: l'entrada
     * desfà el seu i el traspàs posa el mateix a l'altre compte.
     *
     * Compta al pressupost com qualsevol traspàs: entre comptes del dia a dia
     * no, i cap a un compte d'estalvi sí, a la categoria de la sortida.
     */
    @PostMapping("/traspassos/ajuntar")
    @Transactional
    public ResponseEntity<?> joinTransfer(@RequestBody TransferJoin request) {
        if (request.outgoingId() == null || request.incomingId() == null) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "error",
                    "message", Messages.get("transactions.join-needs-both")));
        }
        Transaction outgoing = transactionRepository.findById(request.outgoingId())
                .orElseThrow(() -> new NotFoundException("not-found.transaction", request.outgoingId()));
        Transaction incoming = transactionRepository.findById(request.incomingId())
                .orElseThrow(() -> new NotFoundException("not-found.transaction", request.incomingId()));
        try {
            internalTransfers.requireJoinable(outgoing, incoming);
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "error",
                    "message", Messages.forUser(exception)));
        }

        ledger.revertFromBalance(incoming);
        transactionRepository.delete(incoming);

        internalTransfers.link(outgoing, outgoing.getAccount(), incoming.getAccount());
        internalTransfers.applyToCounterpart(outgoing);
        transactionRepository.save(outgoing);
        eventPublisher.publishEvent(new TransactionsChanged());

        return ResponseEntity.ok(Map.of(
                "status", "success",
                "message", Messages.get("transactions.transfer-joined",
                        "from", outgoing.getAccount().getName(), "to", incoming.getAccount().getName()),
                "id", outgoing.getId()));
    }

    /**
     * Esborra un moviment i **desfà** el que va fer al saldo.
     *
     * No n'hi ha prou d'esborrar la fila: el saldo del compte es va moure en
     * desar-lo i quedaria descompensat per sempre. És el mateix criteri que
     * amb les transferències.
     *
     * @Transactional i sense capturar l'excepció: si l'esborrat falla després
     * de tocar el saldo, cal el rollback.
     */
    @DeleteMapping("/gastos/{id}")
    @Transactional
    public ResponseEntity<?> deleteTransaction(@PathVariable Long id,
            @RequestParam(name = "desfer_deutes", defaultValue = "false") boolean undoDebts) {
        Transaction transaction = transactionRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("not-found.transaction", id));
        if (undoDebts) undoDebtsOf(id);

        ledger.revertFromBalance(transaction);
        // Les parts primer: si ja s'han carregat, Hibernate les desaria apuntant
        // a un moviment que ja no hi és, i la cascada és de la base de dades.
        transactionPartService.deleteOf(id);
        transactionRepository.delete(transaction);
        eventPublisher.publishEvent(new TransactionsChanged());

        return ResponseEntity.ok(Map.of(
                "status", "success",
                "message", Messages.get("transactions.deleted")));
    }

    // @Transactional: desar els moviments i ajustar els saldos ha de ser una
    // sola operació. Abans els saldos es tocaven dins del bucle i el saveAll
    // era l'últim pas, així que un error deixava saldos moguts sense moviments.
    @PostMapping("/confirm-upload")
    @Transactional
    public ResponseEntity<?> confirmUpload(@RequestBody List<Transaction> confirmedTransactions) {
        try {
            CategoryMemory.decidedByUser(confirmedTransactions);
            StatementImportService.Result result = statementImport.confirm(confirmedTransactions);
            if (result.saved() == 0) {
                return ResponseEntity.ok(Map.of(
                        "status", "info",
                        "message", Messages.get("upload.all-existed"),
                        "saved", 0,
                        "skipped", result.skipped()
                ));
            }

            String message = (result.skipped() > 0
                    ? Messages.get("upload.saved-skipped", "count", result.saved(), "skipped", result.skipped())
                    : Messages.get("upload.saved", "count", result.saved()))
                    + (result.joined() > 0 ? " " + Messages.get("upload.joined", "count", result.joined()) : "");

            return ResponseEntity.ok(Map.of(
                    "status", "success",
                    "message", message,
                    "saved", result.saved(),
                    "skipped", result.skipped()
            ));
        } catch (GroupCategoryException exception) {
            // Ja porta un missatge pensat per a l'usuari: es rellança tal qual.
            throw exception;
        } catch (Exception exception) {
            // Es rellança perquè la transacció faci rollback: capturar-la i
            // retornar un ResponseEntity deixaria els saldos ja modificats.
            // Una validació és culpa de les dades (400); la resta, nostra (500).
            throw new ConfirmUploadException(
                    Messages.get("upload.nothing-imported", "reason", ClientErrors.messageFor(exception, "Confirmar importació")),
                    exception,
                    ClientErrors.isForTheUser(exception) ? HttpStatus.BAD_REQUEST : HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    /** Un error en importar, amb el codi que toca: 400 si és de les dades, 500 si és nostre. */
    private static class ConfirmUploadException extends RuntimeException {
        private final HttpStatus status;

        ConfirmUploadException(String message, Throwable cause, HttpStatus status) {
            super(message, cause);
            this.status = status;
        }
    }

    /**
     * Deixa arribar el motiu de l'error al client.
     *
     * Sense això la resposta era el cos d'error per defecte de Spring, que
     * porta el missatge buit si no s'activa server.error.include-message. El
     * frontend ensenyava "Error 500" i l'usuari no sabia què havia passat, per
     * exemple que la categoria triada era un grup.
     *
     * Capturar-la aquí no impedeix el rollback, a diferència de fer-ho amb un
     * try/catch dins del mètode: quan arriba en aquest punt, la transacció ja
     * s'ha desfet perquè l'excepció ha travessat el límit de @Transactional.
     */
    @ExceptionHandler(ConfirmUploadException.class)
    public ResponseEntity<Map<String, String>> handleConfirmUploadError(ConfirmUploadException exception) {
        return ResponseEntity.status(exception.status).body(Map.of(
                "status", "error",
                "message", exception.getMessage() != null ? exception.getMessage() : Messages.get("errors.unknown")));
    }

    @GetMapping("/gastos")
    public List<Transaction> getTransactions(
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) Long companyId,
            @RequestParam(required = false) Long accountId,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {

        if (startDate != null && endDate != null && startDate.isAfter(endDate)) {
            throw new InvalidInputException("transactions.date-range-reversed");
        }

        if (categoryId != null || companyId != null || accountId != null
                || (type != null && !type.isBlank()) || startDate != null || endDate != null) {
            Specification<Transaction> specification = Specification.unrestricted();

            // D'un moviment dividit manen les parts: surt si alguna és de la
            // categoria, i no per la categoria que encara porta el moviment.
            if (categoryId != null) {
                specification = specification.and((root, query, criteriaBuilder) -> {
                    Subquery<Long> anyPart = query.subquery(Long.class);
                    Root<TransactionPart> part = anyPart.from(TransactionPart.class);
                    anyPart.select(part.get("id")).where(criteriaBuilder.equal(part.get("transaction"), root));

                    Subquery<Long> partInCategory = query.subquery(Long.class);
                    Root<TransactionPart> categoryPart = partInCategory.from(TransactionPart.class);
                    partInCategory.select(categoryPart.get("id")).where(
                            criteriaBuilder.equal(categoryPart.get("transaction"), root),
                            criteriaBuilder.equal(categoryPart.get("category").get("id"), categoryId));

                    return criteriaBuilder.or(
                            criteriaBuilder.and(
                                    criteriaBuilder.equal(root.get("category").get("id"), categoryId),
                                    criteriaBuilder.not(criteriaBuilder.exists(anyPart))),
                            criteriaBuilder.exists(partInCategory));
                });
            }

            if (companyId != null) {
                specification = specification.and((root, query, criteriaBuilder) ->
                        criteriaBuilder.equal(root.get("company").get("id"), companyId));
            }

            // L'import es desa en positiu i el signe viu al tipus, així que
            // separar despeses d'ingressos només es pot fer per aquí.
            if (type != null && !type.isBlank()) {
                specification = specification.and((root, query, criteriaBuilder) ->
                        criteriaBuilder.equal(root.get("type"), type));
            }

            // Amb diversos comptes, mirar-los per separat és el que permet
            // quadrar el saldo de cadascun amb el seu extracte.
            // Un traspàs és del compte d'on surt i també del de l'altre costat:
            // Trade Republic té els seus moviments encara que no se n'importi
            // l'extracte.
            if (accountId != null) {
                specification = specification.and((root, query, criteriaBuilder) -> criteriaBuilder.or(
                        criteriaBuilder.equal(root.get("account").get("id"), accountId),
                        // LEFT: la majoria de moviments no en tenen, i un join normal els deixaria fora.
                        criteriaBuilder.equal(root.join("counterpartAccount", JoinType.LEFT).get("id"), accountId)));
            }

            if (startDate != null) {
                specification = specification.and((root, query, criteriaBuilder) ->
                        criteriaBuilder.greaterThanOrEqualTo(root.get("date"), startDate));
            }

            if (endDate != null) {
                specification = specification.and((root, query, criteriaBuilder) ->
                        criteriaBuilder.lessThanOrEqualTo(root.get("date"), endDate));
            }

            return transactionPartService.withParts(
                    transactionRepository.findAll(specification, Sort.by(Sort.Direction.DESC, "date")));
        }
        return transactionPartService.withParts(transactionRepository.findAllByOrderByDateDesc());
    }

    /**
     * Divideix un moviment en parts, o treu la divisió amb una llista buida.
     *
     * No toca cap saldo: el moviment ja el va moure pel total, i les parts
     * només diuen com es reparteix. Per això no va pel camí de linkAndApplyToBalance.
     */
    @PutMapping("/gastos/{id}/parts")
    @Transactional
    public ResponseEntity<?> replaceParts(@PathVariable Long id, @RequestBody List<TransactionPart> parts,
            @RequestParam(name = "desfer_deutes", defaultValue = "false") boolean undoDebts) {
        if (undoDebts) undoDebtsOf(id);
        // Un moviment que no existeix o unes parts que no quadren arriben amb
        // el seu missatge pel gestor d'errors global.
        return ResponseEntity.ok(transactionPartService.replace(id, parts));
    }

    /** Els deutes que va obrir un pagament compartit, per preguntar què se'n fa abans d'esborrar-lo. */
    @GetMapping("/gastos/{id}/deutes-oberts")
    public List<Map<String, Object>> openedDebts(@PathVariable Long id) {
        return sharedExpenseService.openedBy(id).stream()
                .map(debt -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", debt.getId());
                    item.put("nom", debt.getPerson() != null ? debt.getPerson().getName() : debt.getName());
                    item.put("import", debt.getAmount());
                    item.put("retornat", debt.getRepaid());
                    return item;
                })
                .toList();
    }

    /** Treu els deutes d'un pagament compartit i torna a comptar els Bizums que el tornaven. */
    private void undoDebtsOf(Long paymentId) {
        sharedExpenseService.openedBy(paymentId).forEach(debt -> debtService.delete(debt.getId(), true));
    }

    @GetMapping("/companies")
    public List<Company> getCompanies() {
        return companyRepository.findAll();
    }
}
