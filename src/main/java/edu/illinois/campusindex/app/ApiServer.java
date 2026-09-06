package edu.illinois.campusindex.app;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import edu.illinois.campusindex.io.Json;
import edu.illinois.campusindex.search.InvertedIndex;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Dependency-free JSON API and static web server. */
public final class ApiServer implements AutoCloseable {
    private static final int MAX_QUERY_CHARACTERS = 200;
    private static final int MAX_RAW_QUERY_BYTES = 4_096;
    private static final int MAX_PAGE = 50;
    private static final int MAX_PAGE_SIZE = 20;
    private static final String CSP = "default-src 'self'; connect-src 'self'; img-src 'self' data:; "
            + "style-src 'self'; script-src 'self'; object-src 'none'; base-uri 'none'; "
            + "frame-ancestors 'none'; form-action 'self'";

    private final InvertedIndex index;
    private final String indexSource;
    private final Path benchmarkSnapshot;
    private final HttpServer server;
    private final ExecutorService executor;
    private final Instant startedAt = Instant.now();

    public ApiServer(
            InvertedIndex index,
            String indexSource,
            Path benchmarkSnapshot,
            InetSocketAddress address) throws IOException {
        this.index = index;
        this.indexSource = indexSource;
        this.benchmarkSnapshot = benchmarkSnapshot;
        this.server = HttpServer.create(address, 64);
        int workerCount = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors()));
        this.executor = Executors.newFixedThreadPool(
                workerCount, Thread.ofPlatform().name("campusindex-http-", 0).factory());
        server.setExecutor(executor);
        server.createContext("/api/health", safely(this::health));
        server.createContext("/api/search", safely(this::search));
        server.createContext("/api/suggest", safely(this::suggest));
        server.createContext("/api/stats", safely(this::stats));
        server.createContext("/", safely(this::staticAsset));
    }

    public void start() {
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(1);
        executor.close();
    }

    private HttpHandler safely(ThrowingHandler handler) {
        return exchange -> {
            addSecurityHeaders(exchange.getResponseHeaders());
            try {
                handler.handle(exchange);
            } catch (BadRequest exception) {
                sendError(exchange, exception.status, exception.getMessage());
            } catch (Exception exception) {
                exception.printStackTrace(System.err);
                if (exchange.getResponseCode() == -1) {
                    sendError(exchange, 500, "Internal server error");
                } else {
                    exchange.close();
                }
            }
        };
    }

    private void health(HttpExchange exchange) throws IOException {
        requireExactPath(exchange, "/api/health");
        requireGet(exchange);
        sendJson(exchange, 200, Map.of("status", "ok"));
    }

    private void search(HttpExchange exchange) throws IOException {
        requireExactPath(exchange, "/api/search");
        requireGet(exchange);
        Map<String, String> parameters = queryParameters(exchange.getRequestURI());
        String query = parameters.getOrDefault("q", "").strip();
        if (query.isEmpty()) {
            throw new BadRequest(400, "Query parameter 'q' is required");
        }
        if (query.length() > MAX_QUERY_CHARACTERS) {
            throw new BadRequest(400, "Query must be 200 characters or fewer");
        }
        int page = integerParameter(parameters, "page", 1, 1, MAX_PAGE);
        int pageSize = integerParameter(parameters, "limit", 10, 1, MAX_PAGE_SIZE);
        boolean correctTypos = booleanParameter(parameters, "correct", true);
        int resultOffset = Math.multiplyExact(page - 1, pageSize);

        long started = System.nanoTime();
        InvertedIndex.SearchResponse response = index.searchPage(
                query, resultOffset, pageSize, correctTypos);
        double elapsedMillis = (System.nanoTime() - started) / 1_000_000.0;
        int availablePages = Math.max(1, Math.min(
                MAX_PAGE, (response.totalHits() + pageSize - 1) / pageSize));
        if (page > availablePages) {
            throw new BadRequest(400, "Requested page exceeds the available result pages");
        }
        List<Object> results = new ArrayList<>(response.hits().size());
        for (InvertedIndex.SearchHit hit : response.hits()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("title", hit.document().title());
            item.put("url", hit.document().url());
            item.put("snippet", hit.snippet());
            item.put("score", hit.score());
            item.put("indexedAt", hit.document().fetchedAtEpochMillis() > 0
                    ? DateTimeFormatter.ISO_INSTANT.format(
                            Instant.ofEpochMilli(hit.document().fetchedAtEpochMillis()))
                    : null);
            item.put("contentType", "text/html");
            results.add(item);
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("requestedQuery", response.query());
        body.put("effectiveQuery", response.correctedQuery() == null
                ? response.query() : response.correctedQuery());
        body.put("correction", response.correctedQuery() == null ? null
                : Map.of("type", "applied", "text", response.correctedQuery()));
        body.put("totalHits", response.totalHits());
        body.put("tookMs", elapsedMillis);
        body.put("page", page);
        body.put("pageSize", pageSize);
        body.put("maximumAccessiblePage", availablePages);
        body.put("correctionEnabled", correctTypos);
        body.put("results", results);
        sendJson(exchange, 200, body);
    }

    private void suggest(HttpExchange exchange) throws IOException {
        requireExactPath(exchange, "/api/suggest");
        requireGet(exchange);
        Map<String, String> parameters = queryParameters(exchange.getRequestURI());
        String query = parameters.getOrDefault("q", "").strip();
        if (query.length() > MAX_QUERY_CHARACTERS) {
            throw new BadRequest(400, "Query must be 200 characters or fewer");
        }
        int limit = integerParameter(parameters, "limit", 8, 1, 8);
        long started = System.nanoTime();
        List<String> suggestions = query.length() < 2 ? List.of() : index.suggest(query, limit);
        double elapsedMillis = (System.nanoTime() - started) / 1_000_000.0;
        List<Object> encoded = suggestions.stream()
                .map(text -> (Object) Map.of("text", text))
                .toList();
        sendJson(exchange, 200, Map.of(
                "query", query,
                "tookMs", elapsedMillis,
                "suggestions", encoded));
    }

    private void stats(HttpExchange exchange) throws IOException {
        requireExactPath(exchange, "/api/stats");
        requireGet(exchange);
        InvertedIndex.Stats stats = index.stats();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("snapshotAt", DateTimeFormatter.ISO_INSTANT.format(startedAt));
        body.put("indexSource", indexSource);
        body.put("documentsIndexed", stats.documentCount());
        body.put("uniqueTerms", stats.vocabularySize());
        body.put("totalTerms", stats.totalTerms());
        body.put("averageDocumentLength", stats.averageDocumentLength());
        body.put("ranking", Map.of("algorithm", "BM25", "k1", stats.k1(), "b", stats.b()));
        body.put("benchmark", readBenchmark());
        sendJson(exchange, 200, body);
    }

    private Object readBenchmark() {
        if (benchmarkSnapshot == null || !Files.isRegularFile(benchmarkSnapshot)) {
            return null;
        }
        try {
            return Json.parse(Files.readString(benchmarkSnapshot, StandardCharsets.UTF_8));
        } catch (IOException | IllegalArgumentException exception) {
            System.err.println("Ignoring unreadable benchmark snapshot: " + exception.getMessage());
            return null;
        }
    }

    private void staticAsset(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        if (!method.equals("GET") && !method.equals("HEAD")) {
            exchange.getResponseHeaders().set("Allow", "GET, HEAD");
            sendError(exchange, 405, "Method not allowed");
            return;
        }
        String path = exchange.getRequestURI().getPath();
        if (path.equals("/")) {
            path = "/index.html";
        }
        Map<String, String> assets = Map.of(
                "/index.html", "web/index.html",
                "/styles.css", "web/styles.css",
                "/app.js", "web/app.js",
                "/favicon.svg", "web/favicon.svg");
        String resource = assets.get(path);
        if (resource == null) {
            sendError(exchange, 404, "Not found");
            return;
        }
        byte[] content;
        try (InputStream input = ApiServer.class.getClassLoader().getResourceAsStream(resource)) {
            if (input == null) {
                sendError(exchange, 404, "Not found");
                return;
            }
            content = input.readAllBytes();
        }
        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", contentType(path));
        headers.set("Cache-Control", path.equals("/index.html")
                ? "no-cache" : "public, max-age=3600");
        if (method.equals("HEAD")) {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        } else {
            exchange.sendResponseHeaders(200, content.length);
            exchange.getResponseBody().write(content);
            exchange.close();
        }
    }

    private static void requireGet(HttpExchange exchange) {
        if (!exchange.getRequestMethod().equals("GET")) {
            exchange.getResponseHeaders().set("Allow", "GET");
            throw new BadRequest(405, "Method not allowed");
        }
    }

    private static void requireExactPath(HttpExchange exchange, String expected) {
        if (!exchange.getRequestURI().getPath().equals(expected)) {
            throw new BadRequest(404, "Not found");
        }
    }

    private static Map<String, String> queryParameters(URI uri) {
        String rawQuery = uri.getRawQuery();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return Map.of();
        }
        if (rawQuery.getBytes(StandardCharsets.UTF_8).length > MAX_RAW_QUERY_BYTES) {
            throw new BadRequest(414, "Query string is too long");
        }
        Map<String, String> result = new LinkedHashMap<>();
        try {
            for (String pair : rawQuery.split("&")) {
                int equals = pair.indexOf('=');
                String key = decode(equals < 0 ? pair : pair.substring(0, equals));
                String value = decode(equals < 0 ? "" : pair.substring(equals + 1));
                result.putIfAbsent(key, value);
            }
        } catch (IllegalArgumentException exception) {
            throw new BadRequest(400, "Malformed URL encoding");
        }
        return result;
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static int integerParameter(
            Map<String, String> parameters,
            String name,
            int fallback,
            int minimum,
            int maximum) {
        String raw = parameters.get(name);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            int value = Integer.parseInt(raw);
            if (value < minimum || value > maximum) {
                throw new NumberFormatException();
            }
            return value;
        } catch (NumberFormatException exception) {
            throw new BadRequest(400, "Parameter '" + name + "' must be between "
                    + minimum + " and " + maximum);
        }
    }

    private static boolean booleanParameter(Map<String, String> parameters, String name, boolean fallback) {
        String raw = parameters.get(name);
        if (raw == null) {
            return fallback;
        }
        if (raw.equalsIgnoreCase("true")) {
            return true;
        }
        if (raw.equalsIgnoreCase("false")) {
            return false;
        }
        throw new BadRequest(400, "Parameter '" + name + "' must be true or false");
    }

    private static void sendJson(HttpExchange exchange, int status, Object value) throws IOException {
        byte[] content = Json.stringify(value).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, content.length);
        exchange.getResponseBody().write(content);
        exchange.close();
    }

    private static void sendError(HttpExchange exchange, int status, String message) throws IOException {
        sendJson(exchange, status, Map.of("error", Map.of("status", status, "message", message)));
    }

    private static void addSecurityHeaders(Headers headers) {
        headers.set("Content-Security-Policy", CSP);
        headers.set("Referrer-Policy", "no-referrer");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("X-Frame-Options", "DENY");
        headers.set("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
    }

    private static String contentType(String path) {
        if (path.endsWith(".html")) {
            return "text/html; charset=utf-8";
        }
        if (path.endsWith(".css")) {
            return "text/css; charset=utf-8";
        }
        if (path.endsWith(".js")) {
            return "text/javascript; charset=utf-8";
        }
        if (path.endsWith(".svg")) {
            return "image/svg+xml; charset=utf-8";
        }
        return "application/octet-stream";
    }

    @FunctionalInterface
    private interface ThrowingHandler {
        void handle(HttpExchange exchange) throws Exception;
    }

    private static final class BadRequest extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final int status;

        private BadRequest(int status, String message) {
            super(message);
            this.status = status;
        }
    }
}
