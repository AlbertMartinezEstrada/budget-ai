package com.budgetai.backend.integration;

import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.repository.TransactionRepository;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** El servidor MCP amb un client de debò, per HTTP: el que faria Claude Desktop. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class McpServerIntegrationTest extends AbstractIntegrationTest {

    /** Generat: un literal aquí semblaria un token de debò. */
    private static final String ACCESS = UUID.randomUUID().toString();

    private static final String INITIALIZE = """
            {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-06-18",
             "capabilities": {}, "clientInfo": {"name": "prova", "version": "1"}}}""";

    @DynamicPropertySource
    static void mcpToken(DynamicPropertyRegistry registry) {
        registry.add("app.mcp.token", () -> ACCESS);
    }

    @LocalServerPort private int port;
    @Autowired private TransactionRepository transactions;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        emptyDatabase(jdbc);
        Transaction dinner = new Transaction();
        dinner.setType("EXPENSE");
        dinner.setAmount(new BigDecimal("42.50"));
        dinner.setDate(LocalDate.of(2026, 9, 3));
        dinner.setCompanyName("Restaurant La Tasca");
        transactions.save(dinner);
    }

    private McpSyncClient connect() {
        McpSyncClient client = McpClient.sync(HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
                .httpRequestCustomizer((request, method, uri, body, context) ->
                        request.header("Authorization", "Bearer " + ACCESS))
                .build()).build();
        client.initialize();
        return client;
    }

    private static String textOf(CallToolResult result) {
        return result.content().stream().map(content -> ((TextContent) content).text()).collect(Collectors.joining());
    }

    private HttpResponse<String> initializeWith(String header, String value) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/mcp"))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(INITIALIZE));
        if (header != null) request.header(header, value);
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    @Test
    @DisplayName("Amb el token surten tres eines, i totes diuen que només llegeixen")
    void listsThreeReadOnlyTools() {
        try (McpSyncClient client = connect()) {
            assertThat(client.listTools().tools())
                    .allSatisfy(tool -> assertThat(tool.annotations().readOnlyHint()).isTrue())
                    .extracting(Tool::name)
                    .containsExactlyInAnyOrder("gasto_por_categoria", "ultimos_movimientos", "buscar_en_documentos");
        }
    }

    @Test
    @DisplayName("Una eina torna les dades desades")
    void callsATool() {
        try (McpSyncClient client = connect()) {
            CallToolResult result = client.callTool(CallToolRequest.builder("ultimos_movimientos")
                    .arguments(Map.of("count", 5)).build());

            assertThat(result.isError()).isNotEqualTo(true);
            assertThat(textOf(result)).contains("Restaurant La Tasca").contains("42.5");
        }
    }

    @Test
    @DisplayName("Un paràmetre dolent, o els documents sense clau, tornen un error que diu què passa")
    void toolErrorsExplainThemselves() {
        try (McpSyncClient client = connect()) {
            CallToolResult badMonth = client.callTool(CallToolRequest.builder("gasto_por_categoria")
                    .arguments(Map.of("month", "setembre")).build());
            assertThat(badMonth.isError()).isTrue();
            assertThat(textOf(badMonth)).contains("AAAA-MM");

            CallToolResult withoutKey = client.callTool(CallToolRequest.builder("buscar_en_documentos")
                    .arguments(Map.of("text", "baixa")).build());
            assertThat(withoutKey.isError()).isTrue();
            assertThat(textOf(withoutKey)).contains("GEMINI_API_KEY");
        }
    }

    @Test
    @DisplayName("Sense token, amb un altre o amb la sessió de l'aplicació, 401; i el token no val per a l'API")
    void needsItsOwnToken() throws Exception {
        assertThat(initializeWith(null, null).statusCode()).isEqualTo(401);
        assertThat(initializeWith("Authorization", "Bearer " + UUID.randomUUID()).statusCode()).isEqualTo(401);
        assertThat(initializeWith("Cookie", sessionCookie()).statusCode()).isEqualTo(401);
        assertThat(initializeWith("Authorization", "Bearer " + ACCESS).statusCode()).isEqualTo(200);

        try (HttpClient client = HttpClient.newHttpClient()) {
            assertThat(client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/gastos"))
                    .header("Authorization", "Bearer " + ACCESS).build(), HttpResponse.BodyHandlers.ofString())
                    .statusCode()).isEqualTo(401);
        }
    }

    /** Una sessió oberta de debò, que a la resta de l'API sí que serveix. */
    private String sessionCookie() throws IOException, InterruptedException {
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<String> login = client.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/auth/login"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"username\":\"test-user\",\"password\":\"test-password\"}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            String cookie = login.headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];
            assertThat(client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/gastos"))
                    .header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
            return cookie;
        }
    }
}
