package com.budgetai.backend.model;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * El moviment ja desat al qual s'assembla una línia d'un extracte: el que cal
 * per reconèixer-lo a la revisió sense anar-lo a buscar.
 *
 * @param manual apuntat a mà o d'un recurrent, i no importat
 */
public record PossibleRepeat(
        @JsonProperty("id") Long id,
        @JsonProperty("data") String date,
        @JsonProperty("descripcio") String description,
        @JsonProperty("manual") boolean manual) {

    public static PossibleRepeat of(Transaction stored) {
        return new PossibleRepeat(stored.getId(), String.valueOf(stored.getDate()), describe(stored),
                stored.getVerificationHash() == null);
    }

    /** «Ca la Maria · sopar»: l'empresa i el que en diu la descripció o, si no n'hi ha, el banc. */
    public static String describe(Transaction transaction) {
        String detail = Stream.of(transaction.getShortDescription(), transaction.getOriginalConcept())
                .filter(text -> text != null && !text.isBlank())
                .findFirst().orElse(null);
        String company = transaction.getEmpresa();
        // «Desconegut» no ajuda a reconèixer res si hi ha el text del banc.
        if (detail != null && Transaction.UNKNOWN_COMPANY.equals(company)) return detail;
        return Stream.of(company, detail)
                .filter(text -> text != null && !text.isBlank())
                .distinct()
                .collect(Collectors.joining(" · "));
    }
}
