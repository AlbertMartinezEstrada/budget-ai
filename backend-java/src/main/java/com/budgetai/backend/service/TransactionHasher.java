package com.budgetai.backend.service;

import com.budgetai.backend.model.Transaction;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Identitat d'un moviment importat, per no desar-lo dues vegades.
 *
 * Es calcula a partir dels camps ja normalitzats de l'entitat —data, concepte
 * original, import i saldo— i no de les cadenes crues del CSV, com es feia
 * abans. El motiu és que el hash s'ha de poder tornar a calcular en confirmar
 * la importació, i allà les cadenes crues ja no existeixen: només hi ha la
 * llista de moviments que torna el navegador.
 *
 * Aquell era justament el problema. El hash porta @JsonIgnore, així que no
 * viatja al client ni torna, i a confirm-upload arribava sempre a null: la
 * comprovació de duplicats no descartava res i confirmar dues vegades el mateix
 * lot desava els moviments repetits. La columna és única, però PostgreSQL
 * permet tants nulls com vulguis, així que tampoc hi havia xarxa de seguretat.
 *
 * NO hi entra el tipus. És l'únic camp d'aquests que l'usuari pot corregir a
 * la pantalla de revisió —un abonament que el banc porta en negatiu—, i si hi
 * entrés, corregir-lo canviaria la identitat del moviment i tornar a importar
 * el mateix fitxer el duplicaria.
 *
 * Dos viatges de metro el mateix dia són dues línies idèntiques si l'extracte no
 * porta saldo. La segona i les següents hi afegeixen quina són
 * (numberRepeatedLines); la primera no, perquè el que ja s'havia importat
 * continuï tenint el mateix hash.
 */
@Service
public class TransactionHasher {

    public String hash(Transaction transaction) {
        String raw = String.join("|",
                text(transaction.getDate()),
                text(transaction.getOriginalConcept()),
                amount(transaction.getAmount()),
                amount(transaction.getBalance()));

        Integer occurrence = transaction.getFileOccurrence();
        return sha256(occurrence != null && occurrence > 1 ? raw + "|" + occurrence : raw);
    }

    /**
     * Numera les línies idèntiques d'un fitxer i en refà el hash.
     *
     * Amb saldo no cal: dues línies iguals també en el saldo són la mateixa,
     * repetida perquè algú ha enganxat dos extractes. Un saldo a zero és una
     * columna buida.
     */
    public void numberRepeatedLines(List<Transaction> fileLines) {
        Map<String, Integer> timesSeen = new HashMap<>();
        for (Transaction line : fileLines) {
            if (line.getBalance() != null && line.getBalance().signum() != 0) continue;
            int occurrence = timesSeen.merge(hash(line), 1, Integer::sum);
            if (occurrence == 1) continue;
            line.setFileOccurrence(occurrence);
            line.setVerificationHash(hash(line));
        }
    }

    private String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }

    /**
     * L'escala ha de ser sempre la mateixa: 45.3 i 45.30 són el mateix import
     * però donen hashos diferents, i el moviment es desaria dos cops.
     */
    private String amount(BigDecimal value) {
        return value == null ? "" : value.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    private String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return Base64.getEncoder().encodeToString(
                    digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            // SHA-256 sempre hi és; si mai faltés, val més una identitat
            // llegible que no pas cap.
            return input;
        }
    }
}
