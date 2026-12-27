package com.budgetai.backend.service;

import com.budgetai.backend.model.Account;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.repository.TransactionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Què s'assembla prou per preguntar si és el mateix moviment desat dues
 * vegades, i què no: dos cafès iguals de debò no han de fer soroll.
 */
@ExtendWith(MockitoExtension.class)
class RepeatedTransactionServiceTest {

    private static final LocalDate FRIDAY = LocalDate.of(2026, 10, 2);
    private static final LocalDateTime FIRST_IMPORT = LocalDateTime.of(2026, 10, 10, 9, 0);

    @Mock private TransactionRepository transactionRepository;
    @InjectMocks private RepeatedTransactionService service;

    private final Account principal = account(1L);
    private final Account revolut = account(2L);
    private long nextId;

    @BeforeEach
    void resetIds() {
        nextId = 1;
    }

    private static Account account(long id) {
        Account account = new Account();
        account.setId(id);
        account.setName("Compte " + id);
        return account;
    }

    private Transaction manual(String amount, LocalDate date, String company) {
        Transaction transaction = new Transaction();
        transaction.setId(nextId++);
        transaction.setAccount(principal);
        transaction.setType("EXPENSE");
        transaction.setAmount(new BigDecimal(amount));
        transaction.setDate(date);
        transaction.setCompanyName(company);
        return transaction;
    }

    private Transaction imported(String amount, LocalDate date, String company, String concept, LocalDateTime savedAt) {
        Transaction transaction = manual(amount, date, company);
        transaction.setOriginalConcept(concept);
        transaction.setVerificationHash("hash-" + transaction.getId());
        transaction.setCreatedAt(savedAt);
        return transaction;
    }

    /** Una línia que encara no està desada: ni id ni compte. */
    private Transaction line(String amount, LocalDate date, String concept) {
        Transaction transaction = imported(amount, date, "Desconegut", concept, null);
        transaction.setId(null);
        transaction.setAccount(null);
        return transaction;
    }

    private void stored(Transaction... transactions) {
        when(transactionRepository.findByAccountBetween(eq(1L), any(), any())).thenReturn(List.of(transactions));
    }

    @Test
    @DisplayName("El sopar apuntat a mà es reconeix quan el banc el cobra dos dies després")
    void aManualMovementIsRecognisedInTheStatement() {
        Transaction dinner = manual("32.50", FRIDAY, "Ca la Maria");
        stored(dinner);
        Transaction charge = line("32.50", FRIDAY.plusDays(2), "TPV 0231 RESTAURACIO");
        Transaction later = line("32.50", FRIDAY.plusDays(9), "TPV 0231 RESTAURACIO");

        service.prepareForReview(List.of(charge, later), principal, Set.of(), false);

        assertThat(charge.getPossibleRepeat().id()).isEqualTo(dinner.getId());
        assertThat(charge.getPossibleRepeat().description()).isEqualTo("Ca la Maria");
        assertThat(charge.getPossibleRepeat().manual()).isTrue();
        assertThat(later.getPossibleRepeat()).isNull();
    }

    @Test
    @DisplayName("Un moviment desat només explica una línia, i ha de ser del mateix import i sentit")
    void eachStoredMovementExplainsOneLine() {
        stored(manual("1.50", FRIDAY, "Forn"));
        Transaction first = line("1.50", FRIDAY, "FORN");
        Transaction second = line("1.50", FRIDAY, "FORN");
        Transaction refund = line("1.50", FRIDAY, "FORN");
        refund.setType("INCOME");
        Transaction other = line("1.60", FRIDAY, "FORN");

        service.prepareForReview(List.of(refund, other, first, second), principal, Set.of(), false);

        assertThat(first.getPossibleRepeat()).isNotNull();
        assertThat(List.of(second, refund, other)).allMatch(line -> line.getPossibleRepeat() == null);
    }

    @Test
    @DisplayName("El mateix extracte en un altre format es reconeix; un bitllet nou el mateix dia, no")
    void anotherFormatIsRecognisedButNotANewTicket() {
        Transaction ticket = imported("2.55", FRIDAY, "Metro", "TMB METRO", FIRST_IMPORT);
        stored(ticket);
        Transaction sameLineElsewhere = line("2.55", FRIDAY, "tmb metro");
        service.prepareForReview(List.of(sameLineElsewhere), principal, Set.of("un-altre-hash"), false);
        assertThat(sameLineElsewhere.getPossibleRepeat().id()).isEqualTo(ticket.getId());
        assertThat(sameLineElsewhere.getPossibleRepeat().manual()).isFalse();

        // El fitxer ja porta la línia del bitllet desat: aquesta n'és un altre.
        Transaction newTicket = line("2.55", FRIDAY, "TMB METRO");
        service.prepareForReview(List.of(newTicket), principal, Set.of(ticket.getVerificationHash()), false);
        assertThat(newTicket.getPossibleRepeat()).isNull();
    }

    @Test
    @DisplayName("L'altra pota d'un traspàs ja té explicació, i sense compte no es busca res")
    void recognisedTransfersAreLeftAlone() {
        stored(manual("100.00", FRIDAY, "Revolut"));
        Transaction arrival = line("100.00", FRIDAY, "TRANSFERENCIA");
        arrival.setRegisteredTransferId(9L);
        service.prepareForReview(List.of(arrival), principal, Set.of(), false);
        assertThat(arrival.getPossibleRepeat()).isNull();
    }

    @Test
    @DisplayName("Sense compte no es compara amb res")
    void nothingIsComparedWithoutAnAccount() {
        service.prepareForReview(List.of(line("1.00", FRIDAY, "FORN")), null, Set.of(), false);
        verifyNoInteractions(transactionRepository);
    }

    @Test
    @DisplayName("Dels desats: a mà i importat, dos a mà iguals, i el mateix en dues importacions")
    void savedPairs() {
        Transaction dinner = manual("32.50", FRIDAY, "Ca la Maria");
        Transaction charge = imported("32.50", FRIDAY.plusDays(1), "Desconegut", "TPV 0231", FIRST_IMPORT);
        Transaction typed = manual("5.00", FRIDAY.minusDays(20), "Forn");
        Transaction typedAgain = manual("5.00", FRIDAY.minusDays(20), "forn ");
        Transaction spanish = imported("9.99", FRIDAY.minusDays(40), "Spotify", "Pago con tarjeta", FIRST_IMPORT);
        Transaction english = imported("9.99", FRIDAY.minusDays(40), "Spotify", "Card payment", FIRST_IMPORT.plusDays(3));
        when(transactionRepository.findAll())
                .thenReturn(List.of(spanish, charge, typed, english, dinner, typedAgain));

        assertThat(service.pairs()).containsExactly(
                new RepeatedTransactionService.Pair(dinner, charge),
                new RepeatedTransactionService.Pair(typed, typedAgain),
                new RepeatedTransactionService.Pair(spanish, english));
    }

    @Test
    @DisplayName("No fan soroll: dues línies del mateix fitxer, un altre compte, un altre dia o dos desconeguts")
    void realRepetitionsAreNotReported() {
        Transaction coffee = imported("1.50", FRIDAY, "Forn", "FORN", FIRST_IMPORT);
        Transaction secondCoffee = imported("1.50", FRIDAY, "Forn", "FORN", FIRST_IMPORT.plusSeconds(2));
        Transaction nextDay = imported("1.50", FRIDAY.plusDays(1), "Forn", "FORN", FIRST_IMPORT.plusDays(5));
        Transaction elsewhere = manual("1.50", FRIDAY, "Forn");
        elsewhere.setAccount(revolut);
        Transaction unknown = imported("7.00", FRIDAY, "Desconegut", "TPV 1", FIRST_IMPORT);
        Transaction anotherUnknown = imported("7.00", FRIDAY, "Desconegut", "TPV 2", FIRST_IMPORT.plusDays(5));
        when(transactionRepository.findAll())
                .thenReturn(List.of(coffee, secondCoffee, nextDay, elsewhere, unknown, anotherUnknown));

        assertThat(service.pairs()).isEmpty();
    }
}
