package com.budgetai.backend.service;

import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.repository.TransactionRepository;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * El que l'usuari ja ha decidit per a cada comerç, perquè no ho hagi de tornar a
 * corregir a l'extracte següent.
 *
 * No hi ha cap taula de comerços: surt dels moviments desats, i una correcció a
 * Moviments compta des d'aquell moment. Només n'aprèn el que ha decidit l'usuari
 * (categoria_decidida), mai el que ha posat sola la IA.
 *
 * Mana sobre la IA i no sobre les regles d'importació, que són explícites.
 */
@Service
public class CategoryMemory {

    /** Les decisions que es miren: el que es feia fa molt ja no hi diu res. */
    private static final int RECENT = 6;
    /** Tantes de seguides iguals treuen el dubte d'abans. */
    private static final int SETTLED = 3;
    private static final int SHORTEST_NAME = 3;

    /** Paraules que els bancs posen a qualsevol moviment: no diuen de quin comerç és. */
    private static final Set<String> GENERIC = Set.of(
            "COMPRA", "COMPRAS", "PAGO", "PAGOS", "PAGAMENT", "PAGAMENTO", "PAYMENT", "PURCHASE", "CARD", "TARJETA",
            "TARJ", "TARGETA", "CARTAO", "CARTA", "RECIBO", "REBUT", "ADEUDO", "CARGO", "CARREC", "ABONO", "ABONAMENT",
            "TRANSFERENCIA", "TRANSFER", "TRANSF", "TRF", "BIZUM", "MBWAY", "PAYPAL", "TPV", "POS", "VISA", "MASTERCARD",
            "SEPA", "INGRESO", "INGRES", "DEPOSITO", "RECARGA", "RECARREGA", "TOP", "DESCONEGUT", "CONTACTLESS",
            "WWW", "COM", "HTTP", "HTTPS", "REF", "XXXX", "DE", "DEL", "LA", "EL", "EN", "EM", "DA", "DO", "A", "AL", "I", "Y", "SA", "SL");

    private final TransactionRepository transactions;

    public CategoryMemory(TransactionRepository transactions) {
        this.transactions = transactions;
    }

    private record Merchant(String type, String name) {
    }

    /** Posa a cada línia la categoria de les altres vegades. Si unes vegades n'hi va una i d'altres una altra, es pregunta. */
    public void apply(Collection<Transaction> lines) {
        if (lines.isEmpty()) return;
        Map<Merchant, List<Transaction>> byConcept = new HashMap<>();
        Map<Merchant, List<Transaction>> byCompany = new HashMap<>();
        for (Transaction decided : transactions.findDecidedCategories(Category.UNCATEGORIZED)) {
            remember(byConcept, decided, decided.getOriginalConcept());
            remember(byCompany, decided, decided.getEmpresa());
        }

        for (Transaction line : lines) {
            // Primer el text del banc; l'empresa, que la posa la IA, reconeix la mateixa cadena en una altra ciutat.
            List<Transaction> decisions = decisionsFor(byConcept, line, line.getOriginalConcept());
            boolean sameConcept = !decisions.isEmpty();
            if (!sameConcept) decisions = decisionsFor(byCompany, line, line.getEmpresa());
            if (decisions.isEmpty()) continue;

            Transaction latest = decisions.getFirst();
            if (!agree(decisions)) {
                line.setDoubtfulCategory(true);
                if (line.getCategoryName() == null) line.setCategoryName(latest.getCategory().getName());
                continue;
            }
            line.setCategoryName(latest.getCategory().getName());
            line.setDoubtfulCategory(false);
            if (sameConcept && merchantName(latest.getEmpresa()) != null) line.setCompanyName(latest.getEmpresa());
        }
    }

    /** Les decisions venen de la més nova a la més antiga. */
    private static boolean agree(List<Transaction> decisions) {
        List<Transaction> recent = decisions.subList(0, Math.min(RECENT, decisions.size()));
        if (recent.size() >= SETTLED && recent.stream().limit(SETTLED).map(CategoryMemory::categoryOf).distinct().count() == 1) {
            return true;
        }
        int changes = 0;
        for (int index = 1; index < recent.size(); index++) {
            Transaction newer = recent.get(index - 1);
            Transaction older = recent.get(index);
            if (Objects.equals(categoryOf(newer), categoryOf(older))) continue;
            // Un canvi és una correcció. Dues de diferents decidides alhora no: aquell comerç va a dos llocs.
            if (newer.getCategoryDecidedAt().equals(older.getCategoryDecidedAt())) return false;
            changes++;
        }
        return changes <= 1;
    }

    private static Long categoryOf(Transaction transaction) {
        return transaction.getCategory().getId();
    }

    private static void remember(Map<Merchant, List<Transaction>> memory, Transaction decided, String text) {
        String name = merchantName(text);
        if (name != null) memory.computeIfAbsent(new Merchant(decided.getType(), name), merchant -> new ArrayList<>()).add(decided);
    }

    private static List<Transaction> decisionsFor(Map<Merchant, List<Transaction>> memory, Transaction line, String text) {
        String name = merchantName(text);
        return name == null ? List.of() : memory.getOrDefault(new Merchant(line.getType(), name), List.of());
    }

    /**
     * El comerç que hi ha en un text del banc, sense el que canvia cada vegada
     * (dates, números d'operació i de targeta), o null si no en diu cap.
     */
    static String merchantName(String text) {
        if (text == null) return null;
        String plain = Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toUpperCase(Locale.ROOT);
        String name = Arrays.stream(plain.split("[^\\p{L}\\p{N}]+"))
                .filter(word -> !word.isEmpty() && !GENERIC.contains(word) && word.chars().noneMatch(Character::isDigit))
                .collect(Collectors.joining(" "));
        return name.length() < SHORTEST_NAME ? null : name;
    }

    /** Marca que la categoria l'ha decidit l'usuari, i no la IA. */
    public static void decidedByUser(Collection<Transaction> decided) {
        LocalDateTime now = LocalDateTime.now();
        decided.forEach(transaction -> transaction.setCategoryDecidedAt(now));
    }
}
