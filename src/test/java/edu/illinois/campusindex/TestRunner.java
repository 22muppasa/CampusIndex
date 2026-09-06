package edu.illinois.campusindex;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import edu.illinois.campusindex.app.ApiServer;
import edu.illinois.campusindex.app.DemoCorpus;
import edu.illinois.campusindex.crawl.Crawler;
import edu.illinois.campusindex.crawl.CrawlerConfig;
import edu.illinois.campusindex.crawl.HtmlPageParser;
import edu.illinois.campusindex.crawl.RobotsRules;
import edu.illinois.campusindex.crawl.UrlNormalizer;
import edu.illinois.campusindex.io.CorpusIO;
import edu.illinois.campusindex.io.IndexStore;
import edu.illinois.campusindex.io.Json;
import edu.illinois.campusindex.model.Document;
import edu.illinois.campusindex.search.InvertedIndex;
import edu.illinois.campusindex.search.Posting;
import edu.illinois.campusindex.search.Tokenizer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/** Dependency-free unit and integration test harness. */
public final class TestRunner {
    private static int passed;
    private static final List<String> failures = new ArrayList<>();

    private TestRunner() {}

    public static void main(String[] arguments) throws Exception {
        run("Unicode tokenizer", TestRunner::tokenizer);
        run("BM25 ranking and deterministic top-k", TestRunner::bm25);
        run("Typo correction", TestRunner::typoCorrection);
        run("Autocomplete", TestRunner::autocomplete);
        run("JSON codec", TestRunner::json);
        run("Corpus JSONL round trip", TestRunner::corpusRoundTrip);
        run("Binary index round trip and checksum", TestRunner::indexRoundTrip);
        run("robots.txt precedence", TestRunner::robots);
        run("URL canonicalization and host boundary", TestRunner::urls);
        run("HTML extraction and directives", TestRunner::html);
        run("Crawler policy integration", TestRunner::crawlerIntegration);
        run("Crawler page-body timeout", TestRunner::crawlerPageBodyTimeout);
        run("Crawler robots-body timeout", TestRunner::crawlerRobotsBodyTimeout);
        run("HTTP API and static UI", TestRunner::apiIntegration);

        if (!failures.isEmpty()) {
            System.err.printf("%n%d test(s) passed; %d failed:%n", passed, failures.size());
            failures.forEach(failure -> System.err.println("  - " + failure));
            System.exit(1);
        }
        System.out.printf("%nAll %d tests passed.%n", passed);
    }

    private static void tokenizer() {
        Tokenizer tokenizer = new Tokenizer();
        assertEquals(
                List.of("café", "café", "ff", "student's", "2026"),
                tokenizer.tokenize("CAFÉ cafe\u0301 \uFB00 Student’s 2026"));
        assertEquals(List.of(), tokenizer.tokenize("  --  "));
        assertEquals(List.of("東京大学"), tokenizer.tokenize("東京大学"));
    }

    private static void bm25() {
        List<Document> documents = List.of(
                doc("https://example.test/0", "Rare engineering", "engineering systems"),
                doc("https://example.test/1", "Campus news", "engineering engineering engineering systems"),
                doc("https://example.test/2", "Campus news", "arts and culture"));
        InvertedIndex index = InvertedIndex.build(documents);
        InvertedIndex.SearchResponse response = index.search("engineering", 2);
        assertEquals(2, response.totalHits());
        assertEquals(2, response.hits().size());
        assertEquals(0, response.hits().get(0).documentId());
        assertTrue(response.hits().get(0).score() > response.hits().get(1).score(),
                "title-weighted document should rank first");

        InvertedIndex tied = InvertedIndex.build(List.of(
                doc("https://example.test/a", "Same", "identical words"),
                doc("https://example.test/b", "Same", "identical words")));
        assertEquals(0, tied.search("identical", 1).hits().get(0).documentId());
        assertThrows(IllegalArgumentException.class, () -> tied.search("x", 0));
    }

    private static void typoCorrection() {
        InvertedIndex index = InvertedIndex.build(List.of(
                doc("https://example.test/engineering", "Engineering", "computer science engineering"),
                doc("https://example.test/library", "Library", "books archives")));
        InvertedIndex.SearchResponse deletion = index.search("enginering", 10);
        assertEquals("engineering", deletion.correctedQuery());
        assertEquals(1, deletion.totalHits());
        InvertedIndex.SearchResponse transposition = index.search("sceince", 10);
        assertEquals("science", transposition.correctedQuery());
        assertEquals(1, transposition.totalHits());
        assertEquals(null, index.search("engineering", 10).correctedQuery());
    }

    private static void autocomplete() {
        List<Document> documents = new ArrayList<>(List.of(
                doc("https://example.test/1", "Academic calendar", "academic academic advising"),
                doc("https://example.test/2", "Academics", "academics programs")));
        for (int i = 0; i < 25; i++) {
            documents.add(doc("https://example.test/completion/" + i, "Completion", "completionword" + i));
        }
        InvertedIndex index = InvertedIndex.build(documents);
        assertEquals("academic", index.suggest("acad", 5).get(0));
        assertTrue(index.suggest("school aca", 5).get(0).startsWith("school acad"),
                "multi-token suggestion should preserve leading query text");
        assertEquals(List.of(), index.suggest("acad!", 5));
        assertEquals(List.of(), index.suggest("school aca,", 5));
        assertEquals(List.of(), index.suggest("zzz", 5));
        assertEquals(20, index.suggest("completionword", 20).size());
    }

    private static void json() {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("text", "quote \" slash \\ newline\n emoji 😀");
        value.put("number", 42L);
        value.put("array", List.of(true, false, 2.5));
        value.put("nothing", null);
        String encoded = Json.stringify(value);
        Map<String, Object> decoded = Json.parseObject(encoded);
        assertEquals(value.get("text"), decoded.get("text"));
        assertEquals(42L, decoded.get("number"));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("{\"a\":1,}"));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("01"));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("{\"a\":null,\"a\":2}"));
    }

    private static void corpusRoundTrip() throws Exception {
        Path path = Files.createTempFile("campusindex-corpus-", ".jsonl");
        try {
            List<Document> expected = List.of(
                    new Document("https://example.test/a", "A \"title\"", "Line one\nLine two 😀", 123L),
                    new Document("https://example.test/b", "B", "Text", 456L));
            try (CorpusIO.Writer writer = CorpusIO.openWriter(path)) {
                for (Document document : expected) writer.write(document);
            }
            assertEquals(expected, CorpusIO.read(path));
        } finally {
            Files.deleteIfExists(path);
        }
    }

    private static void indexRoundTrip() throws Exception {
        Path directory = Files.createTempDirectory("campusindex-store-");
        Path path = directory.resolve("test.cidx");
        try {
            InvertedIndex original = InvertedIndex.build(DemoCorpus.documents());
            IndexStore.save(original, path);
            assertTrue(Files.size(path) > 0, "stored index should not be empty");
            InvertedIndex loaded = IndexStore.load(path);
            assertEquals(original.stats(), loaded.stats());
            InvertedIndex.SearchResponse expected = original.search("academic calendar", 10);
            InvertedIndex.SearchResponse actual = loaded.search("academic calendar", 10);
            assertEquals(expected.totalHits(), actual.totalHits());
            assertEquals(expected.hits().get(0).document().url(), actual.hits().get(0).document().url());
            assertApproximately(expected.hits().get(0).score(), actual.hits().get(0).score(), 1e-12);

            byte[] bytes = Files.readAllBytes(path);
            bytes[bytes.length / 2] ^= 0x01;
            Files.write(path, bytes);
            assertThrows(IOException.class, () -> IndexStore.load(path));

            List<Posting> callerOwned = new ArrayList<>(List.of(new Posting(0, 1)));
            InvertedIndex restored = InvertedIndex.restore(
                    List.of(doc("https://example.test/immutable", "Immutable", "term")),
                    new int[]{1}, Map.of("term", callerOwned), Map.of("term", 1L),
                    1L, InvertedIndex.DEFAULT_K1, InvertedIndex.DEFAULT_B);
            callerOwned.clear();
            assertEquals(1, restored.search("term", 10).totalHits());
            assertThrows(IllegalArgumentException.class, () -> InvertedIndex.restore(
                    List.of(doc("https://example.test/invalid", "Invalid", "term")),
                    new int[]{0}, Map.of("term", List.of(new Posting(0, 1))),
                    Map.of("term", 1L), 0L, InvertedIndex.DEFAULT_K1, InvertedIndex.DEFAULT_B));
        } finally {
            Files.deleteIfExists(path);
            Files.deleteIfExists(directory);
        }
    }

    private static void robots() {
        String content = """
                User-agent: *
                Disallow: /private
                Allow: /private/public$
                Disallow: /tmp/*
                Crawl-delay: 1.5

                User-agent: CampusIndexEducationalBot
                Disallow: /bot-only
                Allow: /bot-only/open
                """;
        RobotsRules rules = RobotsRules.parse(content, "CampusIndexEducationalBot/1.0");
        assertFalse(rules.isAllowed(URI.create("https://example.test/bot-only/file")), "specific group applies");
        assertTrue(rules.isAllowed(URI.create("https://example.test/bot-only/open")), "longer allow wins");
        // A specific user-agent group replaces the wildcard group under RFC group selection.
        assertTrue(rules.isAllowed(URI.create("https://example.test/private/file")), "wildcard group is not merged");

        RobotsRules wildcard = RobotsRules.parse(content, "OtherBot/1.0");
        assertFalse(wildcard.isAllowed(URI.create("https://example.test/private/file")), "disallow matches prefix");
        assertTrue(wildcard.isAllowed(URI.create("https://example.test/private/public")), "anchored allow wins");
        assertFalse(wildcard.isAllowed(URI.create("https://example.test/tmp/a")), "wildcard rule matches");
        assertEquals(Duration.ofMillis(1_500), wildcard.crawlDelay());
        assertTrue(RobotsRules.parse("User-agent: *\nDisallow:\n", "Bot").isAllowed(
                URI.create("https://example.test/anything")), "empty disallow means allow");
        assertFalse(RobotsRules.denyAll().isAllowed(URI.create("https://example.test/")), "deny-all sentinel");
        RobotsRules distinctToken = RobotsRules.parse("""
                User-agent: *
                Disallow: /
                User-agent: Campus
                Allow: /
                """, "CampusIndexEducationalBot/1.0");
        assertFalse(distinctToken.isAllowed(URI.create("https://example.test/")),
                "a shorter, distinct crawler product token must not match");
        RobotsRules excessiveDelay = RobotsRules.parse(
                "User-agent: *\nCrawl-delay: 61\n", "CampusIndexEducationalBot/1.0");
        assertFalse(excessiveDelay.isAllowed(URI.create("https://example.test/")),
                "an excessive crawl delay must fail closed, not be silently shortened");
    }

    private static void urls() {
        URI input = URI.create("HTTPS://Example.COM:443/a/../b?x=1#fragment");
        assertEquals(
                URI.create("https://example.com/b"),
                UrlNormalizer.canonicalize(input, false).orElseThrow());
        assertEquals(
                URI.create("https://example.com/b?x=1"),
                UrlNormalizer.canonicalize(input, true).orElseThrow());
        assertEquals(
                URI.create("https://example.com/a%20b/~user"),
                UrlNormalizer.canonicalize(URI.create("https://example.com/a%20b/%7euser#x"), false).orElseThrow());
        assertTrue(UrlNormalizer.hostAllowed(URI.create("https://cs.illinois.edu/"), Set.of("illinois.edu")),
                "subdomain should be allowed");
        assertFalse(UrlNormalizer.hostAllowed(URI.create("https://evilillinois.edu/"), Set.of("illinois.edu")),
                "suffix without a dot boundary must be rejected");
        assertFalse(UrlNormalizer.hasSupportedHtmlPath(URI.create("https://example.test/file.PDF")),
                "unsupported extension must be rejected case-insensitively");
        assertEquals(java.util.Optional.empty(), UrlNormalizer.canonicalize(URI.create("mailto:test@example.test"), false));
        RobotsRules encodedRules = RobotsRules.parse("User-agent: *\nDisallow: /private\n", "Bot");
        assertFalse(encodedRules.isAllowed(URI.create("https://example.test/pri%76ate/data")),
                "unreserved percent encoding must not bypass robots rules");
    }

    private static void html() throws Exception {
        String html = """
                <!doctype html><html><head><title> Example   title </title>
                <meta name="robots" content="noindex, nofollow"><style>.hidden{}</style></head>
                <body><h1>Hello</h1><script>secret()</script><p>Visible text</p>
                <a href="/next">Next</a></body></html>
                """;
        HtmlPageParser.ParsedPage page = HtmlPageParser.parse(html, URI.create("https://example.test/start"));
        assertEquals("Example title", page.title());
        assertTrue(page.text().contains("Hello Visible text Next"), "visible text should be compacted");
        assertFalse(page.text().contains("secret"), "script text must be excluded");
        assertEquals(List.of(URI.create("https://example.test/next")), page.links());
        assertTrue(page.noIndex(), "noindex should be captured");
        assertTrue(page.noFollow(), "nofollow should be captured");

        HtmlPageParser.ParsedPage based = HtmlPageParser.parse(
                "<html><head><base href='/other/'><meta name='googlebot' content='noindex'>"
                        + "<meta name='CampusIndexBot' content='nofollow'></head>"
                        + "<body><a href='child'>Child</a></body></html>",
                URI.create("https://example.test/original/page"), "CampusIndexBot/1.0");
        assertEquals(List.of(URI.create("https://example.test/other/child")), based.links());
        assertFalse(based.noIndex(), "another crawler's scoped meta directive must not apply");
        assertTrue(based.noFollow(), "matching crawler meta directive must apply");
    }

    private static void crawlerIntegration() throws Exception {
        AtomicInteger blockedRequests = new AtomicInteger();
        AtomicInteger noFollowChildRequests = new AtomicInteger();
        HttpServer fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        fixture.createContext("/robots.txt", exchange -> htmlResponse(exchange, 200,
                "text/plain; charset=utf-8", "User-agent: *\nDisallow: /blocked\nCrawl-delay: 0\n"));
        fixture.createContext("/", exchange -> htmlResponse(exchange, 200, "text/html; charset=utf-8", """
                <html><head><title>Root</title></head><body>Root page
                <a href="/allowed">Allowed</a><a href="/allowed?duplicate=1">Query duplicate</a>
                <a href="/blocked">Blocked</a><a href="/noindex">No index</a>
                <a href="/nofollow">No follow</a><a href="/header-other">Other bot header</a>
                <a href="/header-self">Our bot header</a><a href="/redirect">Redirect</a></body></html>
                """));
        fixture.createContext("/allowed", exchange -> htmlResponse(exchange, 200,
                "text/html", "<html><title>Allowed</title><body>Allowed content</body></html>"));
        fixture.createContext("/blocked", exchange -> {
            blockedRequests.incrementAndGet();
            htmlResponse(exchange, 200, "text/html", "blocked");
        });
        fixture.createContext("/noindex", exchange -> htmlResponse(exchange, 200,
                "text/html", "<html><head><meta name=robots content=noindex></head><body>Hidden</body></html>"));
        fixture.createContext("/nofollow", exchange -> htmlResponse(exchange, 200,
                "text/html", "<html><head><meta name=robots content=nofollow></head><body>No follow <a href=/child>child</a></body></html>"));
        fixture.createContext("/child", exchange -> {
            noFollowChildRequests.incrementAndGet();
            htmlResponse(exchange, 200, "text/html", "child");
        });
        fixture.createContext("/header-other", exchange -> {
            exchange.getResponseHeaders().set("X-Robots-Tag", "OtherBot: noindex, nofollow");
            htmlResponse(exchange, 200, "text/html", "<html><body>Other bot scoped header</body></html>");
        });
        fixture.createContext("/header-self", exchange -> {
            exchange.getResponseHeaders().set("X-Robots-Tag", "CampusIndexTestBot: noindex");
            htmlResponse(exchange, 200, "text/html", "<html><body>Matching bot scoped header</body></html>");
        });
        fixture.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().set("Location", "https://example.com/outside");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        fixture.start();
        Path corpus = Files.createTempFile("campusindex-crawl-", ".jsonl");
        Path budgetCorpus = Files.createTempFile("campusindex-budget-", ".jsonl");
        try {
            URI seed = URI.create("http://localhost:" + fixture.getAddress().getPort() + "/");
            CrawlerConfig config = new CrawlerConfig(
                    List.of(seed), Set.of("localhost"), 10, 50, Duration.ZERO,
                    Duration.ofSeconds(5), 128 * 1024, false, "CampusIndexTestBot/1.0");
            Crawler.CrawlReport report = new Crawler(config).crawlTo(corpus);
            List<Document> documents = CorpusIO.read(corpus);
            assertEquals(4, documents.size()); // root, allowed, nofollow, other-bot header
            assertEquals(4, report.indexed());
            assertEquals(2, report.noIndex());
            assertEquals(1, report.robotsBlocked());
            assertEquals(0, blockedRequests.get());
            assertEquals(0, noFollowChildRequests.get());
            assertTrue(report.rejected() >= 1, "cross-domain redirect must be rejected");

            CrawlerConfig oneRequest = new CrawlerConfig(
                    List.of(seed), Set.of("localhost"), 1, 1, Duration.ZERO,
                    Duration.ofSeconds(5), 128 * 1024, false, "CampusIndexBudgetTestBot/1.0");
            Files.writeString(budgetCorpus, "preserve-me", StandardCharsets.UTF_8);
            Crawler.CrawlReport budgetReport = new Crawler(oneRequest).crawlTo(budgetCorpus);
            assertEquals(1, budgetReport.requests());
            assertEquals(0, budgetReport.indexed());
            assertEquals("preserve-me", Files.readString(budgetCorpus, StandardCharsets.UTF_8));
        } finally {
            fixture.stop(0);
            Files.deleteIfExists(corpus);
            Files.deleteIfExists(budgetCorpus);
        }
    }

    private static void crawlerPageBodyTimeout() throws Exception {
        CountDownLatch bodyStarted = new CountDownLatch(1);
        CountDownLatch releaseBody = new CountDownLatch(1);
        HttpServer fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4);
        fixture.createContext("/robots.txt", exchange -> htmlResponse(
                exchange, 200, "text/plain", "User-agent: *\nDisallow:\n"));
        fixture.createContext("/", exchange -> stalledResponse(
                exchange, "text/html", "<html><body>partial", bodyStarted, releaseBody));
        fixture.start();
        Path corpus = Files.createTempFile("campusindex-page-timeout-", ".jsonl");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<Crawler.CrawlReport> crawl = null;
        try {
            URI seed = URI.create("http://localhost:" + fixture.getAddress().getPort() + "/");
            CrawlerConfig config = new CrawlerConfig(
                    List.of(seed), Set.of("localhost"), 1, 2, Duration.ZERO,
                    Duration.ofMillis(400), 128 * 1024, false, "CampusIndexTimeoutTestBot/1.0");
            Files.writeString(corpus, "preserve-page-timeout", StandardCharsets.UTF_8);
            crawl = executor.submit(() -> new Crawler(config).crawlTo(corpus));
            assertTrue(bodyStarted.await(2, TimeUnit.SECONDS),
                    "page fixture must flush headers and a body prefix");
            Crawler.CrawlReport report = completedCrawl(crawl, "stalled page body");
            assertEquals(2, report.requests());
            assertEquals(0, report.fetched());
            assertEquals(0, report.indexed());
            assertEquals(1, report.failed());
            assertEquals("preserve-page-timeout", Files.readString(corpus, StandardCharsets.UTF_8));
        } finally {
            releaseBody.countDown();
            if (crawl != null) {
                crawl.cancel(true);
            }
            fixture.stop(0);
            executor.shutdownNow();
            executor.awaitTermination(2, TimeUnit.SECONDS);
            Files.deleteIfExists(corpus);
        }
    }

    private static void crawlerRobotsBodyTimeout() throws Exception {
        CountDownLatch bodyStarted = new CountDownLatch(1);
        CountDownLatch releaseBody = new CountDownLatch(1);
        AtomicInteger pageRequests = new AtomicInteger();
        HttpServer fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4);
        fixture.createContext("/robots.txt", exchange -> stalledResponse(
                exchange, "text/plain", "User-agent: *\n", bodyStarted, releaseBody));
        fixture.createContext("/", exchange -> {
            pageRequests.incrementAndGet();
            htmlResponse(exchange, 200, "text/html", "<html><body>unexpected</body></html>");
        });
        fixture.start();
        Path corpus = Files.createTempFile("campusindex-robots-timeout-", ".jsonl");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<Crawler.CrawlReport> crawl = null;
        try {
            URI seed = URI.create("http://localhost:" + fixture.getAddress().getPort() + "/");
            CrawlerConfig config = new CrawlerConfig(
                    List.of(seed), Set.of("localhost"), 1, 1, Duration.ZERO,
                    Duration.ofMillis(400), 128 * 1024, false, "CampusIndexTimeoutTestBot/1.0");
            Files.writeString(corpus, "preserve-robots-timeout", StandardCharsets.UTF_8);
            crawl = executor.submit(() -> new Crawler(config).crawlTo(corpus));
            assertTrue(bodyStarted.await(2, TimeUnit.SECONDS),
                    "robots fixture must flush headers and a body prefix");
            Crawler.CrawlReport report = completedCrawl(crawl, "stalled robots.txt body");
            assertEquals(1, report.requests());
            assertEquals(1, report.robotsUnavailable());
            assertEquals(1, report.robotsBlocked());
            assertEquals(0, report.indexed());
            assertEquals(0, pageRequests.get());
            assertEquals("preserve-robots-timeout", Files.readString(corpus, StandardCharsets.UTF_8));
        } finally {
            releaseBody.countDown();
            if (crawl != null) {
                crawl.cancel(true);
            }
            fixture.stop(0);
            executor.shutdownNow();
            executor.awaitTermination(2, TimeUnit.SECONDS);
            Files.deleteIfExists(corpus);
        }
    }

    private static Crawler.CrawlReport completedCrawl(
            Future<Crawler.CrawlReport> crawl, String stalledResource) throws Exception {
        try {
            return crawl.get(3, TimeUnit.SECONDS);
        } catch (TimeoutException exception) {
            throw new AssertionError(stalledResource + " exceeded the configured request timeout", exception);
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof Exception checked) {
                throw checked;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new AssertionError("Crawler failed", cause);
        }
    }

    private static void apiIntegration() throws Exception {
        InvertedIndex index = InvertedIndex.build(DemoCorpus.documents());
        try (ApiServer api = new ApiServer(
                index, "test fixture", null, new InetSocketAddress("127.0.0.1", 0))) {
            api.start();
            String base = "http://127.0.0.1:" + api.port();
            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> health = get(client, base + "/api/health");
            assertEquals(200, health.statusCode());
            assertEquals("ok", Json.parseObject(health.body()).get("status"));
            assertEquals("nosniff", health.headers().firstValue("X-Content-Type-Options").orElse(""));

            HttpResponse<String> search = get(client, base + "/api/search?q=acadmic%20calendar");
            assertEquals(200, search.statusCode());
            Map<String, Object> searchBody = Json.parseObject(search.body());
            assertEquals("academic calendar", searchBody.get("effectiveQuery"));
            assertTrue(((Number) searchBody.get("totalHits")).longValue() > 0, "corrected query should find results");
            assertEquals(1L, ((Number) searchBody.get("maximumAccessiblePage")).longValue());
            HttpResponse<String> literal = get(client, base + "/api/search?q=acadmic%20calendar&correct=false");
            assertEquals("acadmic calendar", Json.parseObject(literal.body()).get("effectiveQuery"));
            HttpResponse<String> shortQuery = get(client, base + "/api/search?q=CS%20225");
            Map<String, Object> shortBody = Json.parseObject(shortQuery.body());
            assertEquals("CS 225", shortBody.get("effectiveQuery"));
            assertTrue(((Number) shortBody.get("totalHits")).longValue() > 0,
                    "short course-code terms must not be miscorrected");

            HttpResponse<String> missing = get(client, base + "/api/search");
            assertEquals(400, missing.statusCode());
            assertEquals(400, get(client, base + "/api/search?q=academic&page=50").statusCode());
            assertEquals(404, get(client, base + "/api/searchXYZ?q=academic").statusCode());
            assertEquals(404, get(client, base + "/api/health/extra").statusCode());
            HttpResponse<String> root = get(client, base + "/");
            assertEquals(200, root.statusCode());
            assertTrue(root.body().contains("Search public UIUC information"), "static UI should be served");
            assertTrue(root.headers().firstValue("Content-Security-Policy").orElse("").contains("default-src 'self'"),
                    "CSP should be present");
        }
    }

    private static HttpResponse<String> get(HttpClient client, String uri) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(uri)).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static void htmlResponse(HttpExchange exchange, int status, String contentType, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static void stalledResponse(
            HttpExchange exchange,
            String contentType,
            String prefix,
            CountDownLatch bodyStarted,
            CountDownLatch releaseBody) throws IOException {
        byte[] bytes = prefix.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(200, bytes.length + 1_024L);
        try {
            exchange.getResponseBody().write(bytes);
            exchange.getResponseBody().flush();
            bodyStarted.countDown();
            try {
                releaseBody.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        } finally {
            exchange.close();
        }
    }

    private static Document doc(String url, String title, String text) {
        return new Document(url, title, text, 0L);
    }

    private static void run(String name, ThrowingRunnable test) {
        try {
            test.run();
            passed++;
            System.out.println("PASS  " + name);
        } catch (Throwable failure) {
            failures.add(name + ": " + failure);
            failure.printStackTrace(System.err);
        }
    }

    private static void assertTrue(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void assertFalse(boolean condition, String message) {
        assertTrue(!condition, message);
    }

    private static void assertEquals(Object expected, Object actual) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError("Expected <" + expected + "> but was <" + actual + ">");
        }
    }

    private static void assertApproximately(double expected, double actual, double tolerance) {
        if (Math.abs(expected - actual) > tolerance) {
            throw new AssertionError("Expected " + expected + " ± " + tolerance + " but was " + actual);
        }
    }

    private static <T extends Throwable> void assertThrows(Class<T> type, ThrowingRunnable action) {
        try {
            action.run();
        } catch (Throwable thrown) {
            if (type.isInstance(thrown)) return;
            throw new AssertionError("Expected " + type.getSimpleName() + " but got " + thrown, thrown);
        }
        throw new AssertionError("Expected " + type.getSimpleName() + " but nothing was thrown");
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
