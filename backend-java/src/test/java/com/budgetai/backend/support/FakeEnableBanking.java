package com.budgetai.backend.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Un Enable Banking de mentida, amb bancs i moviments inventats: cap test no ha
 * de cridar el de debò. Escolta en un port lliure de la mateixa màquina.
 */
public class FakeEnableBanking {

    public static final String APP_ID = "aplicacio-de-prova";

    /** Què respon a cada «MÈTODE /camí», sense els paràmetres. */
    private final Map<String, String> answers = new ConcurrentHashMap<>();
    private final Map<String, Integer> failures = new ConcurrentHashMap<>();
    /** El que s'ha demanat: mètode, adreça sencera i cos. */
    public final List<String> requests = new ArrayList<>();
    public volatile String lastAuthorization;

    private final HttpServer server;
    public final Path keyDirectory;
    public final KeyPair keyPair;

    public FakeEnableBanking() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            keyPair = generator.generateKeyPair();
            keyDirectory = Files.createTempDirectory("claus-de-prova");
            Files.writeString(keyDirectory.resolve(APP_ID + ".pem"), "-----BEGIN PRIVATE KEY-----\n"
                    + Base64.getMimeEncoder().encodeToString(keyPair.getPrivate().getEncoded())
                    + "\n-----END PRIVATE KEY-----\n");
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", this::answer);
            server.start();
        } catch (IOException | GeneralSecurityException exception) {
            throw new IllegalStateException(exception);
        }
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public void reset() {
        answers.clear();
        failures.clear();
        requests.clear();
    }

    public void on(String request, String json) {
        failures.remove(request);
        answers.put(request, json);
    }

    public void fail(String request, int status, String json) {
        answers.put(request, json);
        failures.put(request, status);
    }

    private synchronized void answer(HttpExchange exchange) throws IOException {
        lastAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " " + body);
        String query = exchange.getRequestURI().getQuery();
        String request = exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath();
        // La segona pàgina té la seva resposta.
        if (query != null && query.contains("continuation_key=")) request += "#2";
        byte[] response = answers.getOrDefault(request, "{\"error\":\"NOT_FOUND\"}").getBytes(StandardCharsets.UTF_8);
        int status = !answers.containsKey(request) ? 404 : failures.getOrDefault(request, 200);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, response.length);
        exchange.getResponseBody().write(response);
        exchange.close();
    }
}
