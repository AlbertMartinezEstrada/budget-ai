package com.budgetai.backend.controller;

import com.budgetai.backend.bank.BankConnectionService;
import com.budgetai.backend.bank.BankSyncService;
import com.budgetai.backend.bank.EnableBankingKey;
import com.budgetai.backend.i18n.Messages;
import com.budgetai.backend.model.BankAccount;
import com.budgetai.backend.model.BankConnection;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.repository.BankAccountRepository;
import com.budgetai.backend.repository.BankConnectionRepository;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Els bancs connectats: donar-los permís, portar-ne els moviments i revisar els dubtosos. */
@RestController
@RequestMapping("/bank-connections")
public class BankConnectionController {

    public record BankView(@JsonProperty("nom") String name, @JsonProperty("proves") boolean beta) {
    }

    public record BankAccountView(@JsonProperty("id") Long id, @JsonProperty("nom") String name,
                                  @JsonProperty("iban_final") String ibanEnding, @JsonProperty("moneda") String currency,
                                  @JsonProperty("account_id") Long accountId, @JsonProperty("des_de") LocalDate syncFrom,
                                  @JsonProperty("actualitzat") Instant syncedAt, @JsonProperty("error") String error,
                                  @JsonProperty("per_revisar") long pending) {
    }

    public record ConnectionView(@JsonProperty("id") Long id, @JsonProperty("banc") String bankName,
                                 @JsonProperty("pais") String country, @JsonProperty("valid_fins") Instant validUntil,
                                 @JsonProperty("caducada") boolean expired,
                                 @JsonProperty("comptes") List<BankAccountView> accounts) {
    }

    public record Overview(@JsonProperty("configurat") boolean configured,
                           @JsonProperty("connexions") List<ConnectionView> connections) {
    }

    public record StartRequest(@JsonProperty("banc") String bankName, @JsonProperty("pais") String country) {
    }

    public record AuthorizationView(@JsonProperty("url") String url, @JsonProperty("web_del_banc") boolean signInAtBank) {
    }

    public record FinishRequest(@JsonProperty("code") String code, @JsonProperty("state") String state) {
    }

    public record AssignRequest(@JsonProperty("account_id") Long accountId, @JsonProperty("des_de") LocalDate syncFrom) {
    }

    public record ReviewView(@JsonProperty("account_id") Long accountId, @JsonProperty("data") List<Transaction> data,
                             @JsonProperty("fins_a") long lastLineId) {
    }

    public record CloseReviewRequest(@JsonProperty("fins_a") long lastLineId) {
    }

    private final EnableBankingKey key;
    private final BankConnectionService connectionService;
    private final BankSyncService syncService;
    private final BankConnectionRepository connections;
    private final BankAccountRepository bankAccounts;

    public BankConnectionController(EnableBankingKey key, BankConnectionService connectionService,
                                    BankSyncService syncService, BankConnectionRepository connections,
                                    BankAccountRepository bankAccounts) {
        this.key = key;
        this.connectionService = connectionService;
        this.syncService = syncService;
        this.connections = connections;
        this.bankAccounts = bankAccounts;
    }

    @GetMapping
    public Overview overview() {
        return new Overview(key.isPresent(),
                connections.findBySessionIdIsNotNullOrderByBankName().stream().map(this::view).toList());
    }

    @GetMapping("/banks")
    public List<BankView> banks(@RequestParam String country) {
        return connectionService.banks(country).stream().map(bank -> new BankView(bank.name(), bank.beta())).toList();
    }

    @PostMapping
    public AuthorizationView start(@RequestBody StartRequest request) {
        BankConnectionService.Authorization authorization = connectionService.start(request.bankName(), request.country());
        return new AuthorizationView(authorization.url(), authorization.signInAtBank());
    }

    @PostMapping("/finish")
    public ConnectionView finish(@RequestBody FinishRequest request) {
        return view(connectionService.finish(request.code(), request.state()));
    }

    @PutMapping("/accounts/{id}")
    public BankAccountView assign(@PathVariable Long id, @RequestBody AssignRequest request) {
        return view(connectionService.assign(id, request.accountId(), request.syncFrom()));
    }

    @PostMapping("/accounts/{id}/sync")
    public Map<String, Object> sync(@PathVariable Long id) {
        BankSyncService.SyncResult result = syncService.sync(id);
        if (result.error() != null) throw result.error();
        return Map.of("status", "success",
                "saved", result.saved(),
                "per_revisar", result.pending(),
                "message", Messages.get("banks.synced", "count", result.saved()));
    }

    @GetMapping("/accounts/{id}/review")
    public ReviewView review(@PathVariable Long id) {
        BankSyncService.Review review = syncService.review(id);
        return new ReviewView(review.account().getId(), review.transactions(), review.lastLineId());
    }

    @PostMapping("/accounts/{id}/reviewed")
    public ResponseEntity<Void> closeReview(@PathVariable Long id, @RequestBody CloseReviewRequest request) {
        syncService.closeReview(id, request.lastLineId());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        connectionService.delete(id);
        return ResponseEntity.noContent().build();
    }

    private ConnectionView view(BankConnection connection) {
        return new ConnectionView(connection.getId(), connection.getBankName(), connection.getCountry(),
                connection.getValidUntil(), !connection.isUsableAt(Instant.now()),
                bankAccounts.findByConnectionIdOrderById(connection.getId()).stream().map(this::view).toList());
    }

    private BankAccountView view(BankAccount bankAccount) {
        return new BankAccountView(bankAccount.getId(), bankAccount.getName(), bankAccount.getIbanEnding(),
                bankAccount.getCurrency(), bankAccount.getAccount() != null ? bankAccount.getAccount().getId() : null,
                bankAccount.getSyncFrom(), bankAccount.getSyncedAt(), bankAccount.getLastError(),
                syncService.pendingCount(bankAccount.getId()));
    }
}
