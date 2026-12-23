package com.budgetai.backend.service;

import com.budgetai.backend.i18n.Message;
import com.budgetai.backend.i18n.Messages;
import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.Debt;
import com.budgetai.backend.model.Person;
import com.budgetai.backend.model.SharedExpense;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.model.TransactionPart;
import com.budgetai.backend.repository.CategoryRepository;
import com.budgetai.backend.repository.TransactionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Una despesa compartida: un pagament que era de diverses persones i els
 * Bizums que me'n tornen la part.
 *
 * Pago 50 € d'un sopar; Joan em deu 15 € i la Marta 15 €. Sense res més, el
 * pressupost hi veia 50 € de despesa a Bars i restaurants i 30 € d'ingressos
 * que no són cap sou. Del sopar, de meu en són 20, i els Bizums només em tornen
 * el que vaig avançar.
 *
 * Queda així:
 *
 *   20 € Bars i restaurants   compta                  la meva part
 *   15 € Bars i restaurants   no compta → deute Joan  el que em deu
 *   15 € Bars i restaurants   no compta → deute Marta el que em deu
 *   els Bizums                no compten → el deute de qui l'envia
 *
 * Un deute per persona, dels que em deuen: Deutes ensenya junts els d'una
 * mateixa persona, i cadascun diu quant falta. És la regla dels préstecs
 * (AGENTS.md, 11) amb l'opció de no comptar ni el que avanço ni el que em
 * tornen: no és despesa meva ni ingrés.
 *
 * Sense persones (com abans, i les despeses compartides d'abans), hi ha un sol
 * deute sense persona amb tot el que no és meu.
 *
 * No es mou cap saldo: ni les parts ni la marca d'exclòs mouen diners, i el
 * pagament i els Bizums ja els van moure en desar-se.
 */
@Service
public class SharedExpenseService {

    private final TransactionRepository transactionRepository;
    private final CategoryRepository categoryRepository;
    private final CategoryHierarchyService hierarchyService;
    private final TransactionPartService partService;
    private final DebtService debtService;
    private final PersonService personService;

    public SharedExpenseService(TransactionRepository transactionRepository,
                                CategoryRepository categoryRepository,
                                CategoryHierarchyService hierarchyService,
                                TransactionPartService partService,
                                DebtService debtService,
                                PersonService personService) {
        this.transactionRepository = transactionRepository;
        this.categoryRepository = categoryRepository;
        this.hierarchyService = hierarchyService;
        this.partService = partService;
        this.debtService = debtService;
        this.personService = personService;
    }

    /** Una persona que em deu, amb els Bizums que ja me n'han tornat. Sense persona, el deute de tota la vida. */
    private record Share(Person person, BigDecimal amount, List<Transaction> repayments) {}

    /** Un deute creat i el que li toca del pagament. */
    private record Owed(Debt debt, BigDecimal amount, Person person) {}

    /**
     * Comparteix un pagament ja desat i hi vincula els Bizums ja desats que el
     * tornen.
     *
     * @param myShare      sense deutors, la meva part, i la resta és un sol
     *                     deute sense persona; amb deutors no es fa servir
     * @param name         el nom dels deutes; buit, el de l'empresa del pagament
     * @param repaymentIds sense deutors, els ingressos que el tornen
     * @param debtors      qui em deu què, amb els seus Bizums; la meva part és el que en queda
     * @return els deutes nous, un per persona, amb el que s'ha cobrat i el que en falta
     */
    @Transactional
    public List<Debt> share(Long paymentId, BigDecimal myShare, String name, List<Long> repaymentIds,
                            List<SharedExpense.Debtor> debtors) {
        Transaction payment = transactionRepository.findById(paymentId)
                .orElseThrow(() -> new NotFoundException("not-found.transaction", paymentId));
        if (partService.isSplit(payment.getId())) throw rowError(payment, "shared.payment-split");

        List<Share> shares;
        if (debtors == null || debtors.isEmpty()) {
            shares = List.of(new Share(null, owedWithoutPeople(payment, myShare), savedRepayments(repaymentIds, paymentId)));
        } else {
            Set<Long> seen = new HashSet<>();
            shares = new ArrayList<>();
            for (SharedExpense.Debtor debtor : debtors) {
                List<Long> ids = debtor.repaymentIds() == null ? List.of() : debtor.repaymentIds();
                // Un Bizum no pot tornar dues parts.
                ids.forEach(id -> { if (!seen.add(id)) throw new InvalidInputException("shared.repayment-twice"); });
                shares.add(new Share(debtor.person(), debtor.amount(), savedRepayments(ids, paymentId)));
            }
        }

        List<Owed> owed = open(payment, name, shares);
        List<TransactionPart> parts = partsOf(payment, payment.getCategory(), owed);
        if (parts.isEmpty()) {
            transactionRepository.save(payment);
        } else {
            partService.store(payment, partService.validate(payment, parts));
        }
        shares.forEach(share -> transactionRepository.saveAll(share.repayments()));
        return owed.stream().map(entry -> debtService.get(entry.debt().getId())).toList();
    }

    /**
     * Les despeses compartides d'un extracte que s'està important.
     *
     * Es crida dins de la mateixa transacció que la importació, abans de
     * validar les parts i de moure cap saldo: crea els deutes, posa les parts
     * al pagament (les validarà i desarà la importació, com les de qualsevol
     * fila dividida) i vincula els Bizums. Si alguna cosa no quadra, no
     * s'importa res.
     *
     * @param rows les files que es desaran, encara sense desar
     * @return quantes despeses compartides s'han creat
     */
    public int applyToImport(List<Transaction> rows) {
        Map<String, Transaction> payments = new LinkedHashMap<>();
        for (Transaction row : rows) {
            SharedExpense shared = row.getSharedExpense();
            if (shared == null) continue;
            if (shared.key() == null || shared.key().isBlank() || payments.putIfAbsent(shared.key(), row) != null) {
                throw rowError(row, "shared.import-key");
            }
        }

        Map<String, List<Transaction>> repaymentsByKey = new LinkedHashMap<>();
        for (Transaction row : rows) {
            String key = row.getRepaysSharedExpense();
            if (key == null || key.isBlank()) continue;
            // El pagament no s'importa (l'han desmarcat, o ja hi era): el
            // Bizum no tindria res a tornar.
            if (!payments.containsKey(key)) throw rowError(row, "shared.import-payment-missing");
            repaymentsByKey.computeIfAbsent(key, missingKey -> new ArrayList<>()).add(row);
        }

        payments.forEach((key, payment) -> {
            if (payment.getParts() != null && !payment.getParts().isEmpty()) {
                throw rowError(payment, "shared.payment-split");
            }
            SharedExpense shared = payment.getSharedExpense();
            List<Transaction> repayments = repaymentsByKey.getOrDefault(key, List.of());
            repayments.forEach(this::requireRepayable);

            List<Share> shares;
            if (shared.debtors() == null || shared.debtors().isEmpty()) {
                shares = List.of(new Share(null, owedWithoutPeople(payment, shared.myShare()), repayments));
            } else {
                shares = new ArrayList<>();
                for (SharedExpense.Debtor debtor : shared.debtors()) {
                    shares.add(new Share(debtor.person(), debtor.amount(), new ArrayList<>()));
                }
            }
            // Cada Bizum, a la part de la persona que l'envia.
            if (shares.size() > 1 || (shared.debtors() != null && !shared.debtors().isEmpty())) {
                for (Transaction repayment : repayments) {
                    int index = repayment.getRepaysDebtorIndex() == null ? 0 : repayment.getRepaysDebtorIndex();
                    if (index < 0 || index >= shares.size()) throw rowError(repayment, "shared.import-debtor");
                    shares.get(index).repayments().add(repayment);
                }
            }

            List<Owed> owed = open(payment, shared.name(), shares);
            List<TransactionPart> parts = partsOf(payment, categoryOfImportRow(payment), owed);
            if (!parts.isEmpty()) payment.setParts(parts);
        });
        return payments.size();
    }

    /**
     * Els deutes que va obrir un pagament: el que em deuen els altres d'aquell
     * sopar. En esborrar el pagament o treure'n la divisió ja no tenen sentit.
     *
     * No hi entra un deute que també té altres pagaments: encara hi ha què
     * tornar.
     */
    @Transactional(readOnly = true)
    public List<Debt> openedBy(Long paymentId) {
        Transaction payment = transactionRepository.findById(paymentId)
                .orElseThrow(() -> new NotFoundException("not-found.transaction", paymentId));
        if (!"EXPENSE".equals(payment.getType())) return List.of();

        Set<Long> debtIds = new LinkedHashSet<>();
        if (payment.getDebt() != null && Boolean.TRUE.equals(payment.getExcludedFromBudget())) {
            debtIds.add(payment.getDebt().getId());
        }
        for (TransactionPart part : partService.withParts(new ArrayList<>(List.of(payment))).get(0).getParts()) {
            if (part.getDebt() != null && part.isExcludedFromBudget()) debtIds.add(part.getDebt().getId());
        }
        return debtIds.stream()
                .map(debtService::get)
                .filter(debt -> Debt.OWED_TO_ME.equals(debt.getDirection()))
                .filter(debt -> debt.getMovements().stream()
                        .noneMatch(movement -> "EXPENSE".equals(movement.type())
                                && !paymentId.equals(movement.transactionId())))
                .toList();
    }

    /** Sense persones: em deuen tot el que no és la meva part, que ha de ser de 0 a menys del total. */
    private static BigDecimal owedWithoutPeople(Transaction payment, BigDecimal myShare) {
        return payment.getAmount().subtract(validShare(payment, myShare));
    }

    /**
     * Comprova el pagament, les parts i els Bizums, crea un deute per persona
     * i els hi vincula.
     *
     * Els Bizums queden exclosos i vinculats al deute de qui l'envia. El
     * pagament, si la meva part és zero i només hi ha un deute, també: no hi ha
     * res a dividir (una sola part seria el moviment sencer). Si no, el
     * divideix qui crida, amb partsOf.
     */
    private List<Owed> open(Transaction payment, String name, List<Share> shares) {
        requireShareable(payment);

        BigDecimal owedTotal = BigDecimal.ZERO;
        Set<Long> people = new HashSet<>();
        List<Share> resolved = new ArrayList<>();
        for (Share share : shares) {
            BigDecimal amount = validDebtorAmount(payment, share.amount());
            owedTotal = owedTotal.add(amount);
            Person person = share.person() == null ? null : personService.resolve(share.person());
            if (share.person() != null && person == null) throw rowError(payment, "shared.debtor-person-missing");
            if (person != null && !people.add(person.getId())) {
                throw new InvalidInputException(Message.of("shared.debtor-twice", "row", describedRow(payment), "name", person.getName()));
            }
            share.repayments().forEach(this::requireRepayable);
            BigDecimal repaid = share.repayments().stream().map(Transaction::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (repaid.compareTo(amount) > 0) {
                throw new InvalidInputException("shared.repaid-too-much", "repaid", repaid, "owed", amount);
            }
            resolved.add(new Share(person, amount, share.repayments()));
        }
        // La meva part és el que queda, i no pot ser negativa: entre tots no em
        // poden deure més del que vaig pagar.
        if (owedTotal.compareTo(payment.getAmount()) > 0) {
            throw new InvalidInputException(Message.of("shared.debtors-over-total", "row", describedRow(payment),
                    "owed", owedTotal, "total", payment.getAmount().setScale(2, RoundingMode.HALF_UP)));
        }
        BigDecimal myShare = payment.getAmount().subtract(owedTotal);

        String debtName = name != null && !name.isBlank() ? name.trim() : payment.getEmpresa();
        List<Owed> owed = new ArrayList<>();
        for (Share share : resolved) {
            Debt request = new Debt();
            request.setName(debtName);
            request.setDirection(Debt.OWED_TO_ME);
            request.setAmount(share.amount());
            request.setDate(payment.getDate());
            request.setRepaymentPlan(Debt.PLAN_FREE);
            if (share.person() != null) request.setPerson(referenceTo(share.person()));
            Debt debt = debtService.create(request);

            for (Transaction repayment : share.repayments()) {
                repayment.setExcludedFromBudget(true);
                repayment.setDebt(debt);
                repayment.setDebtReceipt(null);
            }
            owed.add(new Owed(debt, share.amount(), share.person()));
        }

        if (myShare.signum() == 0 && owed.size() == 1) {
            payment.setExcludedFromBudget(true);
            payment.setDebt(owed.get(0).debt());
            payment.setDebtReceipt(null);
        }
        return owed;
    }

    /**
     * Les parts del pagament: la meva, que compta a la seva categoria, i la de
     * cada persona, a la mateixa categoria però sense comptar i vinculada al seu
     * deute. Cap, si la meva part és zero i només hi ha un deute: el pagament
     * sencer ja hi va.
     */
    private List<TransactionPart> partsOf(Transaction payment, Category category, List<Owed> owed) {
        BigDecimal owedTotal = owed.stream().map(Owed::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal myShare = payment.getAmount().subtract(owedTotal);
        if (myShare.signum() == 0 && owed.size() == 1) return List.of();

        List<TransactionPart> parts = new ArrayList<>();
        if (myShare.signum() > 0) {
            TransactionPart mine = new TransactionPart();
            mine.setAmount(myShare);
            mine.setCategory(category);
            mine.setExcludedFromBudget(false);
            mine.setDescription(Messages.get("shared.part-mine"));
            parts.add(mine);
        }
        for (Owed entry : owed) {
            TransactionPart part = new TransactionPart();
            part.setAmount(entry.amount());
            part.setCategory(category);
            part.setExcludedFromBudget(true);
            part.setDebtId(entry.debt().getId());
            part.setDescription(entry.person() == null
                    ? Messages.get("shared.part-owed")
                    : Messages.get("shared.part-owed-by", "name", entry.person().getName()));
            parts.add(part);
        }
        return parts;
    }

    /** Un pagament: una despesa, sense deute ni traspàs. */
    private static void requireShareable(Transaction payment) {
        if (!"EXPENSE".equals(payment.getType())) throw rowError(payment, "shared.payment-not-expense");
        if (isTransfer(payment)) throw rowError(payment, "shared.payment-transfer");
        if (payment.getDebt() != null && payment.getDebt().getId() != null && payment.getDebt().getId() > 0) {
            throw rowError(payment, "shared.payment-has-debt");
        }
    }

    /** Un Bizum que torna una part: un ingrés, sense dividir, sense deute ni traspàs. */
    private void requireRepayable(Transaction repayment) {
        if (!"INCOME".equals(repayment.getType())) throw rowError(repayment, "shared.repayment-not-income");
        if (isTransfer(repayment)) throw rowError(repayment, "shared.repayment-transfer");
        boolean split = repayment.getId() != null
                ? partService.isSplit(repayment.getId())
                : repayment.getParts() != null && !repayment.getParts().isEmpty();
        if (split) throw rowError(repayment, "shared.repayment-split");
        if (repayment.getDebt() != null && repayment.getDebt().getId() != null && repayment.getDebt().getId() > 0) {
            throw rowError(repayment, "shared.repayment-has-debt");
        }
    }

    /** Un -1 a una fila importada vol dir «ja no és un traspàs», no un compte. */
    private static boolean isTransfer(Transaction row) {
        return row.getCounterpartAccount() != null && row.getCounterpartAccount().getId() != null
                && row.getCounterpartAccount().getId() > 0;
    }

    private List<Transaction> savedRepayments(List<Long> ids, Long paymentId) {
        List<Transaction> repayments = new ArrayList<>();
        // Un mateix id dues vegades és un clic de més, no dos Bizums.
        for (Long id : new LinkedHashSet<>(ids != null ? ids : List.<Long>of())) {
            if (Objects.equals(id, paymentId)) continue;
            Transaction repayment = transactionRepository.findById(id)
                    .orElseThrow(() -> new NotFoundException("not-found.transaction", id));
            requireRepayable(repayment);
            repayments.add(repayment);
        }
        return repayments;
    }

    /** Entre zero i l'import del pagament, sense arribar-hi: si fos tot meu, no hi hauria res a compartir. */
    private static BigDecimal validShare(Transaction payment, BigDecimal myShare) {
        BigDecimal total = payment.getAmount();
        if (myShare == null || myShare.signum() < 0 || myShare.compareTo(total) >= 0) {
            throw new InvalidInputException("shared.share-out-of-range", "total", total.setScale(2, RoundingMode.HALF_UP));
        }
        if (myShare.stripTrailingZeros().scale() > 2) throw new InvalidInputException("split.two-decimals");
        return myShare.setScale(2, RoundingMode.UNNECESSARY);
    }

    /** El que em deu una persona: més que zero i amb cèntims com a molt. */
    private static BigDecimal validDebtorAmount(Transaction payment, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) throw rowError(payment, "shared.debtor-amount-positive");
        if (amount.stripTrailingZeros().scale() > 2) throw new InvalidInputException("split.two-decimals");
        return amount.setScale(2, RoundingMode.UNNECESSARY);
    }

    /** El deute porta la persona ja resolta: n'hi ha prou amb l'identificador. */
    private static Person referenceTo(Person person) {
        Person reference = new Person();
        reference.setId(person.getId());
        return reference;
    }

    /**
     * La categoria d'una fila que encara no s'ha desat, com la resoldrà la
     * importació: pel nom, i «Altres» si no en porta. Ha de ser una fulla.
     */
    private Category categoryOfImportRow(Transaction row) {
        String name = row.getCategoryName() != null && !row.getCategoryName().isBlank() ? row.getCategoryName() : Category.UNCATEGORIZED;
        Category category = categoryRepository.findByName(name)
                .orElseThrow(() -> new InvalidInputException("common.category-gone"));
        if (hierarchyService.isGroup(category.getId())) {
            throw new InvalidInputException("common.category-is-group", "name", category.getName());
        }
        return category;
    }

    /** «Moviment del 2026-10-01, Bar Pepe, 40,00 €»: per dir quina fila falla. */
    private static Message describedRow(Transaction row) {
        return Message.of("upload.row", "date", row.getDate(), "company", row.getEmpresa(),
                "amount", row.getAmount() != null ? row.getAmount() : "?");
    }

    private static InvalidInputException rowError(Transaction row, String key) {
        return new InvalidInputException(Message.of(key, "row", describedRow(row)));
    }
}
