package com.budgetai.backend.service;

import com.budgetai.backend.model.Account;
import com.budgetai.backend.model.PossibleRepeat;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.repository.TransactionRepository;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Moviments que podrien estar desats dues vegades.
 *
 * La importació ja descarta una línia que torna a sortir igual en un altre
 * extracte (el hash). Això és el que el hash no pot veure:
 *
 *   APUNTAT A MÀ I IMPORTAT   el sopar que s'apunta el mateix dia, o el
 *                             recurrent que s'ha processat, i que després
 *                             arriba amb l'extracte.
 *   DOS FORMATS DEL MATEIX    el mateix extracte baixat en un altre idioma:
 *                             canvia el text i, amb ell, el hash.
 *   APUNTAT DUES VEGADES      a mà, el mateix dia, a la mateixa empresa.
 *
 * Sempre és una proposta: dos cafès del mateix preu poden ser dos cafès. No
 * s'esborra ni es descarta res sense que ho digui l'usuari.
 */
@Service
public class RepeatedTransactionService {

    /**
     * Dies de marge entre el que s'apunta a mà i el que diu el banc, que sovint
     * posa la data en què cobra i no la de la compra.
     */
    private static final long MATCHING_DAYS = 3;

    /**
     * Les línies d'un mateix extracte es desen de cop. Dues d'iguals al mateix
     * fitxer són dos moviments de debò: el banc no repeteix línies.
     */
    private static final Duration SAME_IMPORT = Duration.ofMinutes(1);

    private final TransactionRepository transactionRepository;

    public RepeatedTransactionService(TransactionRepository transactionRepository) {
        this.transactionRepository = transactionRepository;
    }

    /** Dos moviments desats que semblen el mateix. */
    public record Pair(Transaction first, Transaction second) {
    }

    /**
     * Marca les línies d'un extracte que s'assemblen a un moviment que el
     * compte ja té, perquè la revisió les ensenyi desmarcades i digui per què.
     *
     * @param hashesInFile els de totes les línies del fitxer, també les que ja
     *                     s'havien importat: el moviment desat que en surt ja té
     *                     la seva línia i no pot ser la repetició d'una altra
     * @param fromConnection les de la connexió amb el banc s'assemblen a una d'importada encara
     *                     que canviï el text i ballin uns dies: el mateix pagament ve escrit
     *                     diferent al CSV, i ActivoBank envia primer l'autorització de la
     *                     targeta i dies després el càrrec, amb un altre text
     */
    public void prepareForReview(List<Transaction> incoming, Account importAccount, Collection<String> hashesInFile,
                                 boolean fromConnection) {
        if (importAccount == null || importAccount.getId() == null) return;
        List<LocalDate> dates = incoming.stream().map(Transaction::getDate).filter(Objects::nonNull).sorted().toList();
        if (dates.isEmpty()) return;

        List<Transaction> unmatched = new ArrayList<>(transactionRepository.findByAccountBetween(
                importAccount.getId(), dates.getFirst().minusDays(MATCHING_DAYS), dates.getLast().plusDays(MATCHING_DAYS)));
        List<Transaction> alsoInStatement = unmatched.stream()
                .filter(stored -> !isManual(stored) && hashesInFile.contains(stored.getVerificationHash())).toList();
        unmatched.removeAll(alsoInStatement);

        for (Transaction line : incoming) {
            // L'altra pota d'un traspàs ja té la seva explicació.
            if (line.getRegisteredTransferId() != null) continue;
            Optional<Transaction> stored = closest(line, unmatched);
            if (stored.isEmpty() && fromConnection) {
                // No se sap si el banc deixa d'enviar l'autorització quan arriba el càrrec:
                // encara que hi siguin totes dues, amb un altre text s'ha de preguntar.
                stored = Stream.concat(unmatched.stream().filter(candidate -> sameAmountNearby(line, candidate)),
                                alsoInStatement.stream().filter(candidate -> maybeSamePayment(line, candidate)))
                        .min(Comparator.comparingLong((Transaction candidate) -> daysBetween(line, candidate))
                                .thenComparing(Transaction::getId));
            }
            if (stored.isEmpty()) continue;
            unmatched.remove(stored.get());
            line.setPossibleRepeat(PossibleRepeat.of(stored.get()));
        }
    }

    /**
     * Els parells de moviments desats que semblen el mateix, els més recents
     * primer. Cada moviment surt com a molt en un parell.
     */
    public List<Pair> pairs() {
        Map<List<Object>, List<Transaction>> comparable = new LinkedHashMap<>();
        transactionRepository.findAll().stream()
                .filter(RepeatedTransactionService::isComparable)
                .filter(transaction -> transaction.getAccount() != null && transaction.getId() != null)
                .sorted(Comparator.comparing(Transaction::getDate).thenComparing(Transaction::getId))
                .forEach(transaction -> comparable.computeIfAbsent(List.of(transaction.getAccount().getId(),
                        transaction.getType(), amountKey(transaction)), missingKey -> new ArrayList<>()).add(transaction));

        List<Pair> pairs = new ArrayList<>();
        for (List<Transaction> sameAmount : comparable.values()) {
            Set<Long> used = new HashSet<>();
            for (Transaction transaction : sameAmount) {
                if (used.contains(transaction.getId())) continue;
                List<Transaction> others = sameAmount.stream()
                        .filter(other -> !used.contains(other.getId()) && !other.getId().equals(transaction.getId()))
                        .toList();
                closest(transaction, others).ifPresent(other -> {
                    used.add(transaction.getId());
                    used.add(other.getId());
                    pairs.add(new Pair(transaction, other));
                });
            }
        }
        pairs.sort(Comparator.comparing((Pair pair) -> pair.first().getDate()).reversed());
        return pairs;
    }

    /** Un moviment que no ve de cap extracte: apuntat a mà o d'un recurrent. */
    public static boolean isManual(Transaction transaction) {
        return transaction.getVerificationHash() == null;
    }

    private static Optional<Transaction> closest(Transaction transaction, List<Transaction> candidates) {
        return candidates.stream()
                .filter(candidate -> looksTheSame(transaction, candidate))
                .min(Comparator.comparingLong((Transaction candidate) -> daysBetween(transaction, candidate))
                        .thenComparing(Transaction::getId));
    }

    /** El compte no es mira aquí: qui crida ja només compara els d'un mateix compte. */
    private static boolean looksTheSame(Transaction first, Transaction second) {
        if (!sameTypeAndAmount(first, second)) return false;

        // Un a mà i l'altre del banc: el text no s'assembla mai («Sopar» i
        // «TPV 0231 CA LA MARIA»), i la data pot ballar uns dies.
        if (isManual(first) != isManual(second)) return daysBetween(first, second) <= MATCHING_DAYS;

        if (daysBetween(first, second) != 0) return false;
        boolean sameCompany = equalText(first.getEmpresa(), second.getEmpresa());
        if (isManual(first)) return sameCompany;

        // Dos del banc sense empresa reconeguda no s'assemblen per això.
        boolean knownCompany = !Transaction.UNKNOWN_COMPANY.equals(first.getEmpresa());
        return !sameImport(first, second)
                && ((sameCompany && knownCompany) || equalText(first.getOriginalConcept(), second.getOriginalConcept()));
    }

    private static boolean sameTypeAndAmount(Transaction first, Transaction second) {
        return isComparable(first) && isComparable(second)
                && first.getType().equals(second.getType()) && first.getAmount().compareTo(second.getAmount()) == 0;
    }

    private static boolean sameAmountNearby(Transaction first, Transaction second) {
        return sameTypeAndAmount(first, second) && daysBetween(first, second) <= MATCHING_DAYS;
    }

    /** L'autorització d'una targeta i el seu càrrec: el mateix import, dies propers i un altre text. */
    public static boolean maybeSamePayment(Transaction first, Transaction second) {
        return sameAmountNearby(first, second)
                && !equalText(first.getOriginalConcept(), second.getOriginalConcept());
    }

    private static boolean isComparable(Transaction transaction) {
        return transaction.getDate() != null && transaction.getType() != null
                && transaction.getAmount() != null && transaction.getAmount().signum() > 0;
    }

    private static boolean equalText(String first, String second) {
        return first != null && second != null && !first.isBlank() && first.strip().equalsIgnoreCase(second.strip());
    }

    private static boolean sameImport(Transaction first, Transaction second) {
        return first.getCreatedAt() != null && second.getCreatedAt() != null
                && Duration.between(first.getCreatedAt(), second.getCreatedAt()).abs().compareTo(SAME_IMPORT) < 0;
    }

    private static BigDecimal amountKey(Transaction transaction) {
        return transaction.getAmount().setScale(2, RoundingMode.HALF_UP);
    }

    private static long daysBetween(Transaction first, Transaction second) {
        return Math.abs(ChronoUnit.DAYS.between(first.getDate(), second.getDate()));
    }
}
