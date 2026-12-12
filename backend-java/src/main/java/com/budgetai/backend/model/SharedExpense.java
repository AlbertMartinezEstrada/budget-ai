package com.budgetai.backend.model;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.util.List;

/**
 * Un pagament que era de diverses persones: el sopar de 50 € on Joan em deu
 * 15 € i la Marta 15 €.
 *
 * En importar un extracte, la fila del pagament el porta i les dels Bizums que
 * el tornen porten la mateixa clau a "cobrament_de" i, a "cobrament_deutor", de
 * quina persona és cada Bizum. Només viatja a la petició: el que en queda és un
 * deute per persona, el pagament dividit i els Bizums vinculats.
 *
 * @param key     lliga el pagament amb els seus cobraments dins del lot
 * @param name    el nom de la despesa (i dels deutes); buit, el de l'empresa
 * @param myShare sense deutors, la meva part, i la resta és un sol deute sense
 *                persona (com abans). Amb deutors no cal: és el que no els toca
 * @param debtors qui em deu què; la meva part és el que en queda
 */
public record SharedExpense(
        @JsonProperty("clau") String key,
        @JsonProperty("nom") String name,
        @JsonProperty("part_meva") BigDecimal myShare,
        @JsonProperty("deutors") List<Debtor> debtors) {

    /**
     * Una persona que em deu una part del pagament.
     *
     * @param person       qui: una que ja hi és ({"id": 3}) o una de nova ({"nom": "Joan"})
     * @param amount       el que li toca
     * @param repaymentIds els Bizums ja desats que me'n tornen la part; només
     *                     per a un pagament desat (a la importació es lliguen amb
     *                     "cobrament_deutor")
     */
    public record Debtor(
            @JsonProperty("persona") Person person,
            @JsonProperty("import") BigDecimal amount,
            @JsonProperty("cobraments") List<Long> repaymentIds) {}
}
