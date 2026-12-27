package com.budgetai.backend.service;

import com.budgetai.backend.model.Account;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.model.Debt;
import com.budgetai.backend.model.TransactionPart;
import com.budgetai.backend.repository.AccountRepository;
import com.budgetai.backend.repository.TransactionPartRepository;
import com.budgetai.backend.repository.TransactionRepository;
import com.budgetai.backend.repository.TransferRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InternalTransferServiceTest {

    @Mock private AccountRepository accountRepository;
    @Mock private TransactionRepository transactionRepository;
    @Mock private TransactionPartRepository partRepository;
    @Mock private TransferRepository transferRepository;
    @Mock private AccountService accountService;
    @InjectMocks private InternalTransferService service;

    private final Account principal = account(1L, "Compte Principal", "CORRIENTE");
    private final Account revolut = account(2L, "Revolut", "CORRIENTE");
    private final Account tradeRepublic = account(3L, "Trade Republic", "INVERSIONES");

    private static Account account(long id, String name, String type) {
        Account account = new Account();
        account.setId(id);
        account.setName(name);
        account.setType(type);
        return account;
    }

    private static Transaction movement(Account account, String type, String amount, LocalDate date) {
        Transaction transaction = new Transaction();
        transaction.setAccount(account);
        transaction.setType(type);
        transaction.setAmount(new BigDecimal(amount));
        transaction.setDate(date);
        return transaction;
    }

    @Test
    @DisplayName("Un traspàs entre comptes del dia a dia no compta; cap a l'estalvi, sí")
    void onlySavingsTransfersCount() {
        assertThat(InternalTransferService.movesSavings(principal, revolut)).isFalse();
        assertThat(InternalTransferService.movesSavings(principal, tradeRepublic)).isTrue();
        // El que torna de l'estalvi també: resta estalvi.
        assertThat(InternalTransferService.movesSavings(tradeRepublic, principal)).isTrue();
    }

    @Test
    @DisplayName("Lligar un traspàs del dia a dia el marca com a exclòs; un d'estalvi no el toca")
    void linkingMarksOnlyNeutralTransfers() {
        Transaction toRevolut = movement(principal, "EXPENSE", "100.00", LocalDate.of(2026, 10, 1));
        service.link(toRevolut, principal, revolut);
        assertThat(toRevolut.isExcludedFromBudget()).isTrue();

        Transaction toSavings = movement(principal, "EXPENSE", "300.00", LocalDate.of(2026, 10, 1));
        service.link(toSavings, principal, tradeRepublic);
        assertThat(toSavings.isExcludedFromBudget()).isFalse();
        assertThat(toSavings.getCounterpartAccount()).isSameAs(tradeRepublic);
    }

    @Test
    @DisplayName("Un traspàs al mateix compte es rebutja, i un id negatiu vol dir que ja no és traspàs")
    void resolveRejectsTheSameAccount() {
        when(accountRepository.findById(1L)).thenReturn(Optional.of(principal));

        assertThatThrownBy(() -> service.resolve(account(1L, null, null), principal))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Compte Principal");
        assertThat(service.resolve(account(-1L, null, null), principal)).isNull();
        assertThat(service.resolve(null, principal)).isNull();
    }

    @Test
    @DisplayName("Una despesa traspassada suma a l'altre compte, i desfer-la ho resta")
    void transfersMoveTheOtherBalance() {
        Transaction toSavings = movement(principal, "EXPENSE", "300.00", LocalDate.of(2026, 10, 1));
        toSavings.setCounterpartAccount(tradeRepublic);

        service.applyToCounterpart(toSavings);
        verify(accountService).updateAccountBalance(3L, new BigDecimal("300.00"), "ADD");

        service.revertFromCounterpart(toSavings);
        verify(accountService).updateAccountBalance(3L, new BigDecimal("300.00"), "SUBTRACT");
    }

    @Test
    @DisplayName("Un moviment que no és traspàs no toca cap altre compte")
    void plainMovementsTouchNothingElse() {
        service.applyToCounterpart(movement(principal, "EXPENSE", "12.00", LocalDate.of(2026, 10, 1)));
        verifyNoInteractions(accountService);
    }

    @Test
    @DisplayName("A l'extracte de Revolut, l'entrada d'un traspàs ja desat des de Principal es reconeix")
    void theOtherLegIsRecognised() {
        Transaction stored = movement(principal, "EXPENSE", "100.00", LocalDate.of(2026, 10, 1));
        stored.setId(40L);
        stored.setCounterpartAccount(revolut);
        stored.setExcludedFromBudget(true);
        when(transactionRepository.findTransfersWithCounterpart(2L)).thenReturn(List.of(stored));

        // Arriba l'endemà, i al mateix extracte n'hi ha una altra del mateix
        // import però d'un altre dia, que no és aquest traspàs.
        Transaction arrival = movement(null, "INCOME", "100.00", LocalDate.of(2026, 10, 2));
        Transaction unrelated = movement(null, "INCOME", "100.00", LocalDate.of(2026, 10, 20));
        Transaction payment = movement(null, "EXPENSE", "100.00", LocalDate.of(2026, 10, 1));

        service.prepareForReview(List.of(arrival, unrelated, payment), revolut);

        assertThat(arrival.getRegisteredTransferId()).isEqualTo(40L);
        assertThat(arrival.getCounterpartAccount()).isSameAs(principal);
        assertThat(unrelated.getRegisteredTransferId()).isNull();
        // Mateix import i dia, però en el mateix sentit: és un pagament, no l'arribada.
        assertThat(payment.getRegisteredTransferId()).isNull();
    }

    @Test
    @DisplayName("Dos traspassos iguals el mateix dia són dos: cadascun reconeix una sola línia")
    void eachStoredTransferMatchesOneLine() {
        Transaction first = movement(principal, "EXPENSE", "50.00", LocalDate.of(2026, 10, 1));
        first.setId(41L);
        first.setCounterpartAccount(revolut);
        when(transactionRepository.findTransfersWithCounterpart(2L)).thenReturn(List.of(first));

        Transaction arrival = movement(null, "INCOME", "50.00", LocalDate.of(2026, 10, 1));
        Transaction secondArrival = movement(null, "INCOME", "50.00", LocalDate.of(2026, 10, 1));
        service.prepareForReview(List.of(arrival, secondArrival), revolut);

        assertThat(arrival.getRegisteredTransferId()).isEqualTo(41L);
        assertThat(secondArrival.getRegisteredTransferId()).isNull();
    }

    @Test
    @DisplayName("Una regla que diu «traspàs a Revolut» no s'aplica a l'extracte del mateix Revolut")
    void aRuleToTheImportAccountIsDropped() {
        when(accountRepository.findById(2L)).thenReturn(Optional.of(revolut));
        when(transactionRepository.findTransfersWithCounterpart(2L)).thenReturn(List.of());

        Transaction payment = movement(null, "EXPENSE", "20.00", LocalDate.of(2026, 10, 3));
        payment.setCounterpartAccountId(2L);
        service.prepareForReview(List.of(payment), revolut);

        assertThat(payment.getCounterpartAccount()).isNull();
        assertThat(payment.isExcludedFromBudget()).isFalse();
    }

    // ============ LES DUES POTES SENSE MARCAR ============

    private static Transaction stored(long id, Account account, String type, String amount, LocalDate date) {
        Transaction transaction = movement(account, type, amount, date);
        transaction.setId(id);
        return transaction;
    }

    private static TransactionPart partOf(Transaction transaction) {
        TransactionPart part = new TransactionPart();
        part.setTransaction(transaction);
        part.setAmount(transaction.getAmount());
        return part;
    }

    @Test
    @DisplayName("Una despesa i un ingrés del mateix import en comptes diferents, a menys de tres dies, fan un parell")
    void unmarkedPairsAreFound() {
        Transaction toTradeRepublic = stored(1L, principal, "EXPENSE", "1276.00", LocalDate.of(2026, 10, 6));
        Transaction arrival = stored(2L, tradeRepublic, "INCOME", "1276.00", LocalDate.of(2026, 10, 7));
        // El mateix compte no és cap traspàs, i una setmana després és un altre moviment.
        Transaction sameAccount = stored(3L, principal, "INCOME", "50.00", LocalDate.of(2026, 10, 6));
        Transaction purchase = stored(4L, principal, "EXPENSE", "50.00", LocalDate.of(2026, 10, 6));
        Transaction tooLate = stored(5L, revolut, "INCOME", "80.00", LocalDate.of(2026, 10, 20));
        Transaction early = stored(6L, principal, "EXPENSE", "80.00", LocalDate.of(2026, 10, 10));
        when(transactionRepository.findAll())
                .thenReturn(List.of(toTradeRepublic, arrival, sameAccount, purchase, tooLate, early));
        when(partRepository.findAll()).thenReturn(List.of());

        List<InternalTransferService.Pair> pairs = service.unmarkedPairs();

        assertThat(pairs).hasSize(1);
        assertThat(pairs.get(0).outgoing()).isSameAs(toTradeRepublic);
        assertThat(pairs.get(0).incoming()).isSameAs(arrival);
    }

    @Test
    @DisplayName("Cada moviment va com a molt a un parell, el de la data més propera")
    void eachLegIsUsedOnceAndTheClosestWins() {
        Transaction first = stored(1L, principal, "EXPENSE", "100.00", LocalDate.of(2026, 10, 1));
        Transaction second = stored(2L, principal, "EXPENSE", "100.00", LocalDate.of(2026, 10, 3));
        Transaction arrivesOnThe3rd = stored(3L, revolut, "INCOME", "100.00", LocalDate.of(2026, 10, 3));
        Transaction arrivesOnThe1st = stored(4L, revolut, "INCOME", "100.00", LocalDate.of(2026, 10, 1));
        when(transactionRepository.findAll()).thenReturn(List.of(first, second, arrivesOnThe3rd, arrivesOnThe1st));
        when(partRepository.findAll()).thenReturn(List.of());

        List<InternalTransferService.Pair> pairs = service.unmarkedPairs();

        assertThat(pairs).extracting(pair -> pair.outgoing().getId() + "→" + pair.incoming().getId())
                .containsExactlyInAnyOrder("1→4", "2→3");
    }

    @Test
    @DisplayName("Ni els traspassos ja marcats, ni els dividits, ni els d'un deute no entren a cap parell")
    void markedSplitAndDebtLegsAreLeftOut() {
        Transaction marked = stored(1L, principal, "EXPENSE", "100.00", LocalDate.of(2026, 10, 1));
        marked.setCounterpartAccount(revolut);
        Transaction split = stored(2L, principal, "EXPENSE", "200.00", LocalDate.of(2026, 10, 1));
        Transaction debtPayment = stored(3L, principal, "EXPENSE", "300.00", LocalDate.of(2026, 10, 1));
        debtPayment.setDebt(new Debt());
        when(transactionRepository.findAll()).thenReturn(List.of(marked, split, debtPayment,
                stored(4L, revolut, "INCOME", "100.00", LocalDate.of(2026, 10, 1)),
                stored(5L, revolut, "INCOME", "200.00", LocalDate.of(2026, 10, 1)),
                stored(6L, revolut, "INCOME", "300.00", LocalDate.of(2026, 10, 1))));
        when(partRepository.findAll()).thenReturn(List.of(partOf(split)));

        assertThat(service.unmarkedPairs()).isEmpty();
    }

    @Test
    @DisplayName("L'altra pota d'un traspàs que es marca és la del compte de l'altre costat, en sentit contrari i la més propera")
    void otherLegOfANewTransfer() {
        Transaction transfer = stored(1L, principal, "EXPENSE", "100.00", LocalDate.of(2026, 10, 1));
        transfer.setCounterpartAccount(revolut);
        Transaction sameDirection = stored(2L, revolut, "EXPENSE", "100.00", LocalDate.of(2026, 10, 1));
        Transaction farther = stored(3L, revolut, "INCOME", "100.00", LocalDate.of(2026, 10, 3));
        Transaction closer = stored(4L, revolut, "INCOME", "100.00", LocalDate.of(2026, 10, 2));
        when(transactionRepository.findPossibleOtherLegs(eq(revolut.getId()), any(), any(), any()))
                .thenReturn(List.of(sameDirection, farther, closer));
        when(partRepository.findByTransactions(anyList())).thenReturn(List.of());

        assertThat(service.findUnmarkedOtherLeg(transfer)).containsSame(closer);
    }

    @Test
    @DisplayName("Un moviment que no és traspàs no té altra pota")
    void noCounterpartNoOtherLeg() {
        assertThat(service.findUnmarkedOtherLeg(movement(principal, "EXPENSE", "100.00", LocalDate.of(2026, 10, 1))))
                .isEmpty();
        verifyNoInteractions(transactionRepository);
    }

    @Test
    @DisplayName("Només s'ajunten una despesa i un ingrés del mateix import, de comptes diferents i sense marcar")
    void joiningRequiresAPlainPair() {
        when(partRepository.findByTransactions(anyList())).thenReturn(List.of());
        Transaction outgoing = stored(1L, principal, "EXPENSE", "100.00", LocalDate.of(2026, 10, 1));

        assertThatThrownBy(() -> service.requireJoinable(outgoing,
                stored(2L, revolut, "EXPENSE", "100.00", LocalDate.of(2026, 10, 1))))
                .hasMessageContaining("una despesa i un ingrés");
        assertThatThrownBy(() -> service.requireJoinable(outgoing,
                stored(3L, principal, "INCOME", "100.00", LocalDate.of(2026, 10, 1))))
                .hasMessageContaining("comptes diferents");
        assertThatThrownBy(() -> service.requireJoinable(outgoing,
                stored(4L, revolut, "INCOME", "99.00", LocalDate.of(2026, 10, 1))))
                .hasMessageContaining("mateix import");

        Transaction alreadyMarked = stored(5L, revolut, "INCOME", "100.00", LocalDate.of(2026, 10, 1));
        alreadyMarked.setCounterpartAccount(principal);
        assertThatThrownBy(() -> service.requireJoinable(outgoing, alreadyMarked))
                .hasMessageContaining("ja és un traspàs");

        // I un parell bo passa.
        service.requireJoinable(outgoing, stored(6L, revolut, "INCOME", "100.00", LocalDate.of(2026, 10, 2)));
    }

    // ============ EN QUIN SENTIT MOU ESTALVI ============

    @Test
    @DisplayName("Un traspàs cap a l'estalvi suma, el que en torna resta, i entre comptes del mateix tipus no compta")
    void savingsDirectionFollowsTheMoney() {
        Transaction toSavings = movement(principal, "EXPENSE", "300.00", LocalDate.of(2026, 10, 1));
        toSavings.setCounterpartAccount(tradeRepublic);
        // El mateix traspàs desat des de l'extracte de Trade Republic.
        Transaction arrivedAtSavings = movement(tradeRepublic, "INCOME", "300.00", LocalDate.of(2026, 10, 1));
        arrivedAtSavings.setCounterpartAccount(principal);
        Transaction backFromSavings = movement(principal, "INCOME", "100.00", LocalDate.of(2026, 10, 1));
        backFromSavings.setCounterpartAccount(tradeRepublic);
        Transaction leftSavings = movement(tradeRepublic, "EXPENSE", "100.00", LocalDate.of(2026, 10, 1));
        leftSavings.setCounterpartAccount(principal);
        Transaction dayToDay = movement(principal, "EXPENSE", "50.00", LocalDate.of(2026, 10, 1));
        dayToDay.setCounterpartAccount(revolut);

        assertThat(InternalTransferService.savingsDirection(toSavings)).isEqualTo(1);
        assertThat(InternalTransferService.savingsDirection(arrivedAtSavings)).isEqualTo(1);
        assertThat(InternalTransferService.savingsDirection(backFromSavings)).isEqualTo(-1);
        assertThat(InternalTransferService.savingsDirection(leftSavings)).isEqualTo(-1);
        assertThat(InternalTransferService.savingsDirection(dayToDay)).isZero();
        // Un pagament normal no és cap traspàs.
        assertThat(InternalTransferService.savingsDirection(
                movement(principal, "EXPENSE", "20.00", LocalDate.of(2026, 10, 1)))).isZero();
    }
}
