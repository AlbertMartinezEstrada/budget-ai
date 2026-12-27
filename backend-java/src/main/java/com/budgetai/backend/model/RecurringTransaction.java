package com.budgetai.backend.model;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;

@Entity
@Table(name = "recurring_transactions")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class RecurringTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "nom", nullable = false)
    @JsonProperty("nom")
    private String name;

    @ManyToOne
    @JoinColumn(name = "category_id")
    private Category category;

    @ManyToOne
    @JoinColumn(name = "company_id")
    private Company company;

    @Column(name = "import", nullable = false, precision = 15, scale = 2)
    @JsonProperty("import")
    private BigDecimal amount;

    @Column(name = "tipus", nullable = false)
    @JsonProperty("tipus")
    private String type; // EXPENSE, INCOME

    @Column(name = "frequencia", nullable = false)
    @JsonProperty("frequencia")
    private String frequency; // DIARIA, SETMANAL, MENSUAL, TRIMESTRAL, ANUAL

    @Column(name = "proxima_data", nullable = false)
    @JsonFormat(pattern = "yyyy-MM-dd")
    @JsonProperty("proxima_data")
    private LocalDate nextDate;

    /**
     * El dia del mes en què toca, tal com es va triar.
     *
     * El 31 de gener passa al 28 de febrer, i sense recordar el 31 ja s'hi
     * quedava: 28 de març, 28 d'abril. Null als d'abans d'existir la columna:
     * val el dia de la pròxima data.
     */
    @Column(name = "dia_carrec")
    @JsonIgnore
    private Integer chargeDay;

    @ManyToOne
    @JoinColumn(name = "account_id")
    private Account account;

    @Column(name = "activa")
    @JsonProperty("activa")
    private Boolean active;

    @Column(name = "descripcio")
    @JsonProperty("descripcio")
    private String description;

    /**
     * Primer dia en què aquest import compta. Null vol dir "des de sempre".
     *
     * Un cost fix que canvia (el lloguer puja a l'octubre) no es modifica: es
     * tanca la versió vella el mes anterior i se'n crea una de nova. Si es
     * modifiqués, els mesos passats canviarien de xifra retroactivament.
     */
    @Column(name = "vigent_des_de")
    @JsonFormat(pattern = "yyyy-MM-dd")
    @JsonProperty("vigent_des_de")
    private LocalDate validFrom;

    /** Últim dia en què compta. Null vol dir que continua vigent. */
    @Column(name = "vigent_fins")
    @JsonFormat(pattern = "yyyy-MM-dd")
    @JsonProperty("vigent_fins")
    private LocalDate validUntil;

    @Column(name = "created_at", updatable = false)
    @JsonProperty("created_at")
    private LocalDateTime createdAt;

    @PrePersist
    void applyDefaults() {
        if (active == null) active = Boolean.TRUE;
        if (createdAt == null) createdAt = LocalDateTime.now();
    }

    /** Posa la pròxima data i en recorda el dia. */
    public void scheduleFrom(LocalDate date) {
        nextDate = date;
        chargeDay = date != null ? date.getDayOfMonth() : null;
    }

    /** Passa la pròxima data al càrrec següent, tornant al dia triat els mesos que el tenen. */
    public void advanceNextDate() {
        if (chargeDay == null) chargeDay = nextDate.getDayOfMonth();
        nextDate = switch (frequency) {
            case "DIARIA" -> nextDate.plusDays(1);
            case "SETMANAL" -> nextDate.plusWeeks(1);
            case "TRIMESTRAL" -> onChargeDay(nextDate.plusMonths(3));
            case "ANUAL" -> onChargeDay(nextDate.plusYears(1));
            default -> onChargeDay(nextDate.plusMonths(1));
        };
    }

    private LocalDate onChargeDay(LocalDate date) {
        return date.withDayOfMonth(Math.min(chargeDay, date.lengthOfMonth()));
    }

    /** Salta els càrrecs d'abans d'una data. */
    public void skipChargesBefore(LocalDate date) {
        while (nextDate.isBefore(date)) advanceNextDate();
    }

    /** Si ja comptava algun mes abans d'aquest. */
    public boolean hasCountedBefore(YearMonth month) {
        return validFrom == null || validFrom.isBefore(month.atDay(1));
    }

    /** Deixa de comptar a partir d'un mes; els d'abans no canvien. */
    public void closeBefore(YearMonth month) {
        LocalDate lastDay = month.minusMonths(1).atEndOfMonth();
        if (validUntil == null || validUntil.isAfter(lastDay)) validUntil = lastDay;
    }

    /**
     * Tanca aquesta versió el mes anterior i en torna una còpia que val des
     * d'aquest mes, a punt per canviar-la. Desar-les totes dues és feina de qui
     * la crida.
     *
     * El calendari de càrrecs continua on era, però cada versió només genera els
     * que cauen dins la seva vigència.
     */
    public RecurringTransaction newVersionFrom(YearMonth month) {
        RecurringTransaction next = new RecurringTransaction();
        next.setName(name);
        next.setCategory(category);
        next.setCompany(company);
        next.setAmount(amount);
        next.setType(type);
        next.setFrequency(frequency);
        next.setAccount(account);
        next.setActive(active);
        next.setDescription(description);
        next.setValidFrom(month.atDay(1));
        next.setValidUntil(validUntil);
        next.setNextDate(nextDate);
        next.setChargeDay(chargeDay);
        next.skipChargesBefore(month.atDay(1));
        closeBefore(month);
        return next;
    }

    /** Si compta en algun dia del rang, ambdós inclosos. */
    public boolean isValidDuring(LocalDate from, LocalDate to) {
        return (validFrom == null || !validFrom.isAfter(to))
                && (validUntil == null || !validUntil.isBefore(from));
    }

    /**
     * Import equivalent mensual, per a la vista de cost de vida.
     *
     * Una assegurança de 600 € l'any costa 50 € al mes encara que el càrrec
     * caigui de cop al març. Aquesta xifra és la que respon a "quant em costa
     * viure", i no depèn de quan es cobri.
     *
     * Criteri de conversió: es passa l'import a base anual i es divideix
     * entre dotze. Per a les freqüències curtes es fa servir l'any real
     * (365 dies, 52 setmanes) i no aproximacions com "30 dies al mes", que
     * deixarien fora cinc dies l'any.
     *
     * S'arrodoneix a dos decimals amb HALF_UP, el mateix criteri que la resta
     * d'imports de l'aplicació.
     */
    @Transient
    @JsonProperty("prorrateig_mensual")
    public BigDecimal getMonthlyAmount() {
        if (amount == null || frequency == null) return BigDecimal.ZERO;

        BigDecimal yearly = switch (frequency.toUpperCase()) {
            case "DIARIA" -> amount.multiply(BigDecimal.valueOf(365));
            case "SETMANAL" -> amount.multiply(BigDecimal.valueOf(52));
            case "MENSUAL" -> amount.multiply(BigDecimal.valueOf(12));
            case "TRIMESTRAL" -> amount.multiply(BigDecimal.valueOf(4));
            case "ANUAL" -> amount;
            // Una freqüència desconeguda no es pot prorratejar; comptar-la com
            // a mensual inventaria una xifra, així que es deixa a zero.
            default -> null;
        };

        if (yearly == null) return BigDecimal.ZERO;
        return yearly.divide(BigDecimal.valueOf(12), 2, RoundingMode.HALF_UP);
    }
}
