package com.budgetai.backend.bank;

import com.budgetai.backend.model.Account;
import com.budgetai.backend.model.BankAccount;
import com.budgetai.backend.model.BankConnection;
import com.budgetai.backend.repository.AccountRepository;
import com.budgetai.backend.repository.BankAccountRepository;
import com.budgetai.backend.repository.BankConnectionRepository;
import com.budgetai.backend.service.ConflictException;
import com.budgetai.backend.service.InvalidInputException;
import com.budgetai.backend.service.NotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Donar permís a un banc, dir a quin compte va cada compte seu, i treure'l. */
@Service
public class BankConnectionService {

    private static final Logger LOG = LoggerFactory.getLogger(BankConnectionService.class);

    /** El màxim de la normativa. Cada banc pot demanar menys. */
    private static final Duration LONGEST_CONSENT = Duration.ofDays(180);
    private static final Duration UNFINISHED_LIFETIME = Duration.ofDays(1);

    private final EnableBankingClient client;
    private final BankConnectionRepository connections;
    private final BankAccountRepository bankAccounts;
    private final AccountRepository accounts;
    private final String redirectUrl;

    public BankConnectionService(EnableBankingClient client, BankConnectionRepository connections,
                                 BankAccountRepository bankAccounts, AccountRepository accounts,
                                 @Value("${app.banks.redirect-url}") String redirectUrl) {
        this.client = client;
        this.connections = connections;
        this.bankAccounts = bankAccounts;
        this.accounts = accounts;
        this.redirectUrl = redirectUrl;
    }

    public record Authorization(String url, boolean signInAtBank) {
    }

    public List<EnableBankingClient.Bank> banks(String country) {
        if (country == null || !country.matches("[A-Z]{2}")) throw new InvalidInputException("banks.country-invalid");
        return client.banks(country).stream()
                .sorted(Comparator.comparing(EnableBankingClient.Bank::name, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    /**
     * Comença a connectar un banc, o a renovar-ne el permís: és el mateix, i els
     * comptes que ja hi havia es reconeixen en acabar.
     *
     * @return l'adreça on l'usuari ha d'anar a autoritzar-ho, i si allà s'identifica només a la web del banc
     */
    @Transactional
    public Authorization start(String bankName, String country) {
        EnableBankingClient.Bank bank = banks(country).stream()
                .filter(candidate -> candidate.name().equals(bankName))
                .findFirst()
                .orElseThrow(() -> new InvalidInputException("banks.unknown-bank", "name", String.valueOf(bankName)));
        Instant now = Instant.now();
        connections.deleteBySessionIdIsNullAndCreatedAtBefore(now.minus(UNFINISHED_LIFETIME));

        Duration consent = bank.maximumConsent().isPositive() && bank.maximumConsent().compareTo(LONGEST_CONSENT) < 0
                ? bank.maximumConsent() : LONGEST_CONSENT;
        // Un minut menys: demanar-ne just el màxim es rebutja si els rellotges no van iguals.
        Instant validUntil = now.plus(consent).minusSeconds(60).truncatedTo(ChronoUnit.SECONDS);

        BankConnection connection = new BankConnection();
        connection.setBankName(bank.name());
        connection.setCountry(bank.country());
        connection.setPendingState(UUID.randomUUID().toString());
        connection.setValidUntil(validUntil);
        connections.save(connection);
        return new Authorization(client.startAuthorization(bank, validUntil, redirectUrl, connection.getPendingState()),
                bank.signInAtBank());
    }

    /**
     * Acaba la connexió amb el codi que torna el banc.
     *
     * Un compte que ja hi era conserva el seu compte de l'aplicació, el dia des
     * d'on es porta i el que se n'havia portat: només canvia de connexió.
     */
    @Transactional
    public BankConnection finish(String code, String state) {
        if (code == null || code.isBlank() || state == null || state.isBlank()) {
            throw new InvalidInputException("banks.return-incomplete");
        }
        BankConnection connection = connections.findByPendingState(state)
                .orElseThrow(() -> new InvalidInputException("banks.return-unknown"));
        EnableBankingClient.Session session = client.createSession(code);
        // En mode restringit, Enable Banking torna la llista buida si els
        // comptes no s'han enllaçat abans al seu tauler.
        if (session.accounts().isEmpty()) throw new ConflictException("banks.no-accounts");

        connection.setSessionId(session.id());
        connection.setPendingState(null);
        if (session.validUntil() != null) connection.setValidUntil(session.validUntil());

        for (EnableBankingClient.SessionAccount found : session.accounts()) {
            BankAccount bankAccount = bankAccounts.findByIdentifier(found.identifier()).orElseGet(BankAccount::new);
            BankConnection previous = bankAccount.getConnection();
            bankAccount.setConnection(connection);
            bankAccount.setIdentifier(found.identifier());
            bankAccount.setUid(found.uid());
            bankAccount.setName(found.name());
            bankAccount.setIbanEnding(ending(found.iban()));
            bankAccount.setCurrency(found.currency());
            bankAccount.setLastError(null);
            // Que la propera consulta no esperi les vuit hores.
            bankAccount.setLastAttemptAt(null);
            bankAccounts.saveAndFlush(bankAccount);
            if (previous != null && !previous.getId().equals(connection.getId())
                    && bankAccounts.countByConnectionId(previous.getId()) == 0) {
                connections.delete(previous);
            }
        }
        return connection;
    }

    /**
     * Diu a quin compte van els moviments, i des de quin dia es porten.
     *
     * @param accountId null o negatiu, a cap: es deixa de consultar
     * @param syncFrom  null, des d'avui
     */
    @Transactional
    public BankAccount assign(Long bankAccountId, Long accountId, LocalDate syncFrom) {
        BankAccount bankAccount = require(bankAccountId);
        if (accountId == null || accountId < 0) {
            bankAccount.setAccount(null);
            return bankAccount;
        }
        Account account = accounts.findById(accountId)
                .orElseThrow(() -> new NotFoundException("not-found.account", accountId));
        bankAccounts.findByAccountId(accountId)
                .filter(other -> !other.getId().equals(bankAccountId))
                .ifPresent(other -> {
                    throw new ConflictException("banks.account-taken", "account", account.getName());
                });
        if (syncFrom != null && syncFrom.isAfter(LocalDate.now())) throw new InvalidInputException("banks.start-in-future");
        bankAccount.setAccount(account);
        bankAccount.setSyncFrom(syncFrom != null ? syncFrom : LocalDate.now());
        // Amb un altre dia d'inici s'ha de tornar a mirar des d'allà.
        bankAccount.setSyncedAt(null);
        bankAccount.setLastAttemptAt(null);
        return bankAccount;
    }

    /** Treu la connexió. Els moviments ja desats es queden. */
    @Transactional
    public void delete(Long connectionId) {
        BankConnection connection = connections.findById(connectionId)
                .orElseThrow(() -> new NotFoundException("not-found.bank-connection", connectionId));
        try {
            if (connection.isUsableAt(Instant.now())) client.deleteSession(connection.getSessionId());
        } catch (ConflictException exception) {
            // Caducada, o Enable Banking no respon: aquí s'ha de poder treure igualment.
            LOG.warn("No s'ha pogut tancar el permís a Enable Banking: {}", exception.getMessage());
        }
        connections.delete(connection);
    }

    BankAccount require(Long bankAccountId) {
        return bankAccounts.findById(bankAccountId)
                .orElseThrow(() -> new NotFoundException("not-found.bank-account", bankAccountId));
    }

    private static String ending(String iban) {
        return iban == null || iban.length() < 4 ? null : iban.substring(iban.length() - 4);
    }
}
