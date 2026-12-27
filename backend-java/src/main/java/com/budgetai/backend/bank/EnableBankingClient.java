package com.budgetai.backend.bank;

import com.budgetai.backend.bank.BankServiceException.Reason;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * L'API d'Enable Banking (https://enablebanking.com/docs/api), l'intermediari
 * autoritzat que parla amb cada banc. Només en llegeix comptes i moviments.
 */
@Component
public class EnableBankingClient {

    private static final Logger LOG = LoggerFactory.getLogger(EnableBankingClient.class);

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    /** Alguns bancs triguen molt a respondre. */
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(90);
    /** Un banc que tornés sempre una clau de continuació no ha de deixar-nos-hi per sempre. */
    private static final int MAX_PAGES = 100;

    /**
     * @param maximumConsent quant pot durar el permís, com a molt
     * @param signInAtBank   si consta que tot s'escriu a la web del banc; fals si no, o si no se sap
     */
    public record Bank(String name, String country, Duration maximumConsent, boolean beta, boolean signInAtBank) {
    }

    public record SessionAccount(String uid, String identifier, String name, String iban, String currency) {
    }

    public record Session(String id, Instant validUntil, List<SessionAccount> accounts) {
    }

    private final EnableBankingKey key;
    private final ObjectMapper mapper;
    private final String baseUrl;
    private final RestClient http;

    public EnableBankingClient(EnableBankingKey key, ObjectMapper mapper, @Value("${app.banks.url}") String baseUrl) {
        this.key = key;
        this.mapper = mapper;
        this.baseUrl = baseUrl;
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build());
        requestFactory.setReadTimeout(READ_TIMEOUT);
        this.http = RestClient.builder().requestFactory(requestFactory).build();
    }

    public List<Bank> banks(String country) {
        List<Bank> banks = new ArrayList<>();
        URI uri = uri("/aspsps").queryParam("country", country).queryParam("psu_type", "personal")
                .queryParam("service", "AIS").encode().build().toUri();
        for (JsonNode bank : call(HttpMethod.GET, uri, null).path("aspsps")) {
            banks.add(new Bank(text(bank, "name"), text(bank, "country"),
                    Duration.ofSeconds(bank.path("maximum_consent_validity").asLong(0)), bank.path("beta").asBoolean(false),
                    signsInAtBank(bank.path("auth_methods"))));
        }
        return banks;
    }

    /**
     * Amb DECOUPLED o EMBEDDED, o si el mètode demana dades abans, les recull una
     * pàgina d'Enable Banking i no la del banc. L'usuari ho ha de saber abans d'anar-hi.
     */
    private static boolean signsInAtBank(JsonNode methods) {
        boolean found = false;
        for (JsonNode method : methods) {
            if (method.path("hidden_method").asBoolean(false)) continue;
            if (!"personal".equals(method.path("psu_type").asString("personal"))) continue;
            if (!"REDIRECT".equals(method.path("approach").asString("")) || !method.path("credentials").isEmpty()) return false;
            found = true;
        }
        return found;
    }

    /** @return l'adreça on l'usuari ha d'autoritzar l'accés, amb el seu banc */
    public String startAuthorization(Bank bank, Instant validUntil, String redirectUrl, String state) {
        JsonNode response = call(HttpMethod.POST, uri("/auth").build().toUri(), Map.of(
                "access", Map.of("valid_until", validUntil.toString(), "balances", true, "transactions", true),
                "aspsp", Map.of("name", bank.name(), "country", bank.country()),
                "psu_type", "personal",
                "redirect_url", redirectUrl,
                "state", state));
        return text(response, "url");
    }

    public Session createSession(String code) {
        JsonNode response = call(HttpMethod.POST, uri("/sessions").build().toUri(), Map.of("code", code));
        List<SessionAccount> accounts = new ArrayList<>();
        for (JsonNode account : response.path("accounts")) {
            String uid = text(account, "uid");
            // Sense uid no se'n poden demanar els moviments.
            if (uid == null) continue;
            String identifier = text(account, "identification_hash");
            accounts.add(new SessionAccount(uid, identifier != null ? identifier : uid,
                    firstText(text(account, "details"), text(account, "product"), text(account, "name")),
                    text(account.path("account_id"), "iban"), text(account, "currency")));
        }
        String validUntil = text(response.path("access"), "valid_until");
        return new Session(text(response, "session_id"),
                validUntil != null ? java.time.OffsetDateTime.parse(validUntil).toInstant() : null, accounts);
    }

    public void deleteSession(String sessionId) {
        call(HttpMethod.DELETE, uri("/sessions/{id}").buildAndExpand(sessionId).encode().toUri(), null);
    }

    /** Totes les línies des d'un dia, tal com les envia el banc. */
    public List<JsonNode> transactions(String accountUid, LocalDate from) {
        List<JsonNode> transactions = new ArrayList<>();
        String continuationKey = null;
        for (int page = 0; page < MAX_PAGES; page++) {
            UriComponentsBuilder uri = uri("/accounts/{uid}/transactions").queryParam("date_from", from);
            // Com a variable: la clau pot portar +, = o &, que s'han d'escapar.
            if (continuationKey != null) uri.queryParam("continuation_key", "{key}");
            JsonNode response = call(HttpMethod.GET, uri.encode()
                    .buildAndExpand(continuationKey != null ? new Object[]{accountUid, continuationKey} : new Object[]{accountUid})
                    .toUri(), null);
            response.path("transactions").forEach(transactions::add);
            continuationKey = text(response, "continuation_key");
            if (continuationKey == null || continuationKey.isBlank()) return transactions;
        }
        // A mitges no: els que falten semblarien moviments que el banc ha tret.
        throw new BankServiceException(Reason.FAILED, "banks.service-failed", "detail", "TOO_MANY_PAGES");
    }

    private UriComponentsBuilder uri(String path) {
        return UriComponentsBuilder.fromUriString(baseUrl + path);
    }

    private JsonNode call(HttpMethod method, URI uri, Object body) {
        String token = key.token();
        try {
            RestClient.RequestBodySpec request = http.method(method).uri(uri)
                    .headers(headers -> headers.setBearerAuth(token)).accept(MediaType.APPLICATION_JSON);
            if (body != null) request.contentType(MediaType.APPLICATION_JSON).body(mapper.writeValueAsString(body));
            String response = request.retrieve().body(String.class);
            return response == null || response.isBlank() ? mapper.createObjectNode() : mapper.readTree(response);
        } catch (RestClientResponseException exception) {
            throw failure(exception);
        } catch (RestClientException | JacksonException exception) {
            LOG.warn("Enable Banking no respon: {}", exception.getClass().getSimpleName());
            throw new BankServiceException(Reason.FAILED, "banks.service-unreachable");
        }
    }

    /** Del cos de l'error només se'n fa servir el codi: el text pot portar dades del compte. */
    private BankServiceException failure(RestClientResponseException exception) {
        String code = null;
        try {
            code = text(mapper.readTree(exception.getResponseBodyAsString()), "error");
        } catch (JacksonException notJson) {
            LOG.debug("Enable Banking ha respost un error que no és JSON.");
        }
        int status = exception.getStatusCode().value();
        String detail = code != null ? code : "HTTP " + status;
        LOG.warn("Enable Banking ha respost {} ({}).", status, detail);
        if (status == 429) return new BankServiceException(Reason.LIMIT, "banks.service-limit");
        if (code != null && (code.contains("EXPIRED_SESSION") || code.contains("CLOSED_SESSION")
                || code.contains("REVOKED_SESSION"))) {
            return new BankServiceException(Reason.EXPIRED, "banks.service-expired");
        }
        return new BankServiceException(Reason.FAILED, "banks.service-failed", "detail", detail);
    }

    static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asString();
    }

    static String firstText(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) return candidate.strip();
        }
        return null;
    }
}
