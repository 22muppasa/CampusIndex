package edu.illinois.campusindex;

import edu.illinois.campusindex.app.ApiServer;
import edu.illinois.campusindex.app.DemoCorpus;
import edu.illinois.campusindex.benchmark.SearchBenchmark;
import edu.illinois.campusindex.crawl.Crawler;
import edu.illinois.campusindex.crawl.CrawlerConfig;
import edu.illinois.campusindex.io.CorpusIO;
import edu.illinois.campusindex.io.IndexStore;
import edu.illinois.campusindex.io.Json;
import edu.illinois.campusindex.model.Document;
import edu.illinois.campusindex.search.InvertedIndex;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;

/** CampusIndex command-line entry point. */
public final class Main {
    private Main() {}

    public static void main(String[] arguments) {
        int exitCode;
        try {
            exitCode = run(arguments);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            System.err.println("Interrupted.");
            exitCode = 130;
        } catch (IllegalArgumentException | IOException exception) {
            System.err.println("Error: " + exception.getMessage());
            exitCode = 2;
        } catch (Exception exception) {
            exception.printStackTrace(System.err);
            exitCode = 1;
        }
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    static int run(String[] arguments) throws Exception {
        if (arguments.length == 0 || arguments[0].equals("help") || arguments[0].equals("--help")
                || arguments[0].equals("-h")) {
            System.out.println(help());
            return 0;
        }
        String command = arguments[0].toLowerCase(Locale.ROOT);
        Options options = Options.parse(Arrays.copyOfRange(arguments, 1, arguments.length));
        return switch (command) {
            case "crawl" -> crawl(options);
            case "index" -> index(options);
            case "demo-index" -> demoIndex(options);
            case "serve" -> serve(options);
            case "benchmark" -> benchmark(options);
            default -> throw new IllegalArgumentException(
                    "Unknown command '" + command + "'. Run with --help for usage.");
        };
    }

    private static int crawl(Options options) throws IOException, InterruptedException {
        options.requireOnly(Set.of(
                "seeds", "out", "allowed-domain", "max-docs", "max-requests", "delay-ms",
                "timeout-ms", "max-bytes", "include-query", "user-agent"));
        Path seedPath = Path.of(options.one("seeds", "config/seeds.txt"));
        List<URI> seeds = readSeeds(seedPath);
        Set<String> allowedDomains = new LinkedHashSet<>(options.many("allowed-domain"));
        if (allowedDomains.isEmpty()) {
            seeds.stream().map(URI::getHost).filter(java.util.Objects::nonNull).forEach(allowedDomains::add);
        }
        int maxDocuments = options.integer("max-docs", 100, 1, 1_000_000);
        int maxRequests = options.integer(
                "max-requests", Math.max(maxDocuments, Math.multiplyExact(maxDocuments, 10)),
                maxDocuments, 10_000_000);
        long delayMillis = options.longValue("delay-ms", 1_000L, 250L, 60_000L);
        long timeoutMillis = options.longValue("timeout-ms", 20_000L, 1_000L, 120_000L);
        int maximumBytes = options.integer("max-bytes", 2 * 1024 * 1024, 1_024, 16 * 1024 * 1024);
        boolean includeQuery = options.bool("include-query", false);
        String userAgent = options.one("user-agent", "CampusIndexEducationalBot/1.0");
        Path output = Path.of(options.one("out", "data/corpus.jsonl"));

        CrawlerConfig config = new CrawlerConfig(
                seeds,
                allowedDomains,
                maxDocuments,
                maxRequests,
                Duration.ofMillis(delayMillis),
                Duration.ofMillis(timeoutMillis),
                maximumBytes,
                includeQuery,
                userAgent);
        System.out.printf(Locale.ROOT,
                "Starting a sequential crawl: %,d-document cap, %,d-request cap, %,d ms minimum delay.%n",
                maxDocuments, maxRequests, delayMillis);
        Crawler.CrawlReport report = new Crawler(config).crawlTo(output);
        System.out.println(Json.stringify(crawlReportMap(report)));
        if (report.indexed() > 0) {
            System.out.println("Corpus written to " + output.toAbsolutePath());
        } else {
            System.out.println("No documents were indexed; any existing corpus was preserved.");
        }
        return report.indexed() > 0 ? 0 : 3;
    }

    private static int index(Options options) throws IOException {
        options.requireOnly(Set.of("corpus", "out", "k1", "b"));
        Path corpus = Path.of(options.required("corpus"));
        Path output = Path.of(options.one("out", "data/campus.cidx"));
        double k1 = options.decimal("k1", InvertedIndex.DEFAULT_K1, 0.01, 10.0);
        double b = options.decimal("b", InvertedIndex.DEFAULT_B, 0.0, 1.0);
        long started = System.nanoTime();
        List<Document> documents = CorpusIO.read(corpus);
        if (documents.isEmpty()) {
            throw new IllegalArgumentException("Corpus contains no documents: " + corpus.toAbsolutePath());
        }
        InvertedIndex searchIndex = InvertedIndex.build(documents, k1, b);
        long buildNanos = System.nanoTime() - started;
        IndexStore.save(searchIndex, output);
        double seconds = buildNanos / 1_000_000_000.0;
        System.out.printf(Locale.ROOT,
                "Indexed %,d documents and %,d terms in %,.3f s (%,.0f documents/s).%n",
                searchIndex.stats().documentCount(),
                searchIndex.stats().totalTerms(),
                seconds,
                documents.isEmpty() || seconds == 0.0 ? 0.0 : documents.size() / seconds);
        System.out.println("Index written to " + output.toAbsolutePath());
        return 0;
    }

    private static int demoIndex(Options options) throws IOException {
        options.requireOnly(Set.of("out"));
        Path output = Path.of(options.one("out", "data/demo.cidx"));
        InvertedIndex index = InvertedIndex.build(DemoCorpus.documents());
        IndexStore.save(index, output);
        System.out.printf(Locale.ROOT, "Wrote %,d-document demo index to %s%n",
                index.stats().documentCount(), output.toAbsolutePath());
        return 0;
    }

    private static int serve(Options options) throws Exception {
        options.requireOnly(Set.of("index", "bind", "port", "benchmark"));
        boolean explicitIndex = options.has("index");
        Path indexPath = Path.of(options.one("index", "data/campus.cidx"));
        InvertedIndex searchIndex;
        String source;
        if (Files.isRegularFile(indexPath)) {
            long started = System.nanoTime();
            searchIndex = IndexStore.load(indexPath);
            System.out.printf(Locale.ROOT, "Loaded %,d documents in %,.3f s.%n",
                    searchIndex.stats().documentCount(), (System.nanoTime() - started) / 1_000_000_000.0);
            source = "binary snapshot (" + indexPath.getFileName() + ")";
        } else if (explicitIndex) {
            throw new IOException("Index does not exist: " + indexPath.toAbsolutePath());
        } else {
            searchIndex = InvertedIndex.build(DemoCorpus.documents());
            source = "bundled offline demo corpus";
            System.out.println("No data/campus.cidx found; serving the bundled offline demo corpus.");
        }

        String bind = options.one("bind", "127.0.0.1");
        int port = options.integer("port", 8080, 0, 65_535);
        Path benchmarkPath = Path.of(options.one("benchmark", "benchmarks/latest.json"));
        ApiServer server = new ApiServer(
                searchIndex,
                source,
                benchmarkPath,
                new InetSocketAddress(InetAddress.getByName(bind), port));
        server.start();
        Runtime.getRuntime().addShutdownHook(new Thread(server::close, "campusindex-shutdown"));
        System.out.println("CampusIndex is running at http://" + bind + ":" + server.port());
        new CountDownLatch(1).await();
        return 0;
    }

    private static int benchmark(Options options) throws IOException, InterruptedException {
        options.requireOnly(Set.of("documents", "tokens", "warmup", "queries", "top-k", "seed", "out"));
        SearchBenchmark.Workload workload = new SearchBenchmark.Workload(
                options.integer("documents", 50_000, 1, 1_000_000),
                options.integer("tokens", 80, 8, 10_000),
                options.integer("warmup", 250, 0, 1_000_000),
                options.integer("queries", 1_000, 1, 1_000_000),
                options.integer("top-k", 10, 1, 20),
                options.longValue("seed", 42L, Long.MIN_VALUE, Long.MAX_VALUE));
        Path output = Path.of(options.one("out", "benchmarks/latest.json"));
        System.out.printf(Locale.ROOT, "Generating and indexing %,d deterministic synthetic documents…%n",
                workload.documents());
        SearchBenchmark.BenchmarkResult result = SearchBenchmark.run(workload);
        SearchBenchmark.write(result, output);
        System.out.printf(Locale.ROOT,
                "Indexing: %,.0f docs/s | core p50: %.3f ms | HTTP p50: %.3f ms | HTTP p95: %.3f ms%n",
                result.indexing().documentsPerSecond(),
                result.search().p50Ms(),
                result.loopbackHttp().p50Ms(),
                result.loopbackHttp().p95Ms());
        System.out.println("Benchmark written to " + output.toAbsolutePath());
        return 0;
    }

    private static List<URI> readSeeds(Path path) throws IOException {
        if (!Files.isRegularFile(path)) {
            throw new IOException("Seed file does not exist: " + path.toAbsolutePath());
        }
        List<URI> seeds = new ArrayList<>();
        int lineNumber = 0;
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            lineNumber++;
            String value = line.strip();
            if (value.isEmpty() || value.startsWith("#")) {
                continue;
            }
            try {
                seeds.add(URI.create(value));
            } catch (IllegalArgumentException exception) {
                throw new IOException("Invalid seed on line " + lineNumber + ": " + value, exception);
            }
        }
        if (seeds.isEmpty()) {
            throw new IOException("Seed file contains no URLs: " + path.toAbsolutePath());
        }
        return List.copyOf(seeds);
    }

    private static Map<String, Object> crawlReportMap(Crawler.CrawlReport report) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("indexed", report.indexed());
        map.put("fetched", report.fetched());
        map.put("requests", report.requests());
        map.put("robotsBlocked", report.robotsBlocked());
        map.put("robotsUnavailable", report.robotsUnavailable());
        map.put("noIndex", report.noIndex());
        map.put("duplicates", report.duplicates());
        map.put("empty", report.empty());
        map.put("oversized", report.oversized());
        map.put("rejected", report.rejected());
        map.put("failed", report.failed());
        map.put("discovered", report.discovered());
        return map;
    }

    private static String help() {
        return """
                CampusIndex — a dependency-free Java search engine for permitted public pages

                Usage:
                  java -jar build/campusindex.jar <command> [options]

                Commands:
                  crawl       Respect robots.txt and create a UTF-8 JSONL corpus
                  index       Build and checksum a binary inverted index from a corpus
                  demo-index  Persist the bundled offline demo corpus
                  serve       Start the JSON API and web interface
                  benchmark   Measure deterministic synthetic indexing and warm search speed

                Common examples:
                  java -jar build/campusindex.jar crawl --seeds config/seeds.txt --out data/corpus.jsonl --max-docs 100
                  java -jar build/campusindex.jar index --corpus data/corpus.jsonl --out data/campus.cidx
                  java -jar build/campusindex.jar serve --index data/campus.cidx --port 8080
                  java -jar build/campusindex.jar benchmark --documents 50000 --queries 1000

                Crawl safety defaults:
                  Sequential requests, 1,000 ms minimum per origin, robots.txt first,
                  query strings excluded, HTML only, 2 MiB response cap, fail closed when
                  robots.txt is unavailable or returns 401/403/429/5xx.

                Use --key value or --key=value. Repeat --allowed-domain to add crawl domains.
                See README.md and docs/CRAWLING.md before running a non-trivial crawl.
                """;
    }

    private static final class Options {
        private final Map<String, List<String>> values;

        private Options(Map<String, List<String>> values) {
            this.values = values;
        }

        private static Options parse(String[] arguments) {
            Map<String, List<String>> values = new LinkedHashMap<>();
            for (int i = 0; i < arguments.length; i++) {
                String argument = arguments[i];
                if (!argument.startsWith("--") || argument.length() == 2) {
                    throw new IllegalArgumentException("Expected an option beginning with --, got: " + argument);
                }
                String option;
                String value;
                int equals = argument.indexOf('=');
                if (equals >= 0) {
                    option = argument.substring(2, equals);
                    value = argument.substring(equals + 1);
                } else {
                    option = argument.substring(2);
                    if (i + 1 < arguments.length && !arguments[i + 1].startsWith("--")) {
                        value = arguments[++i];
                    } else {
                        value = "true";
                    }
                }
                if (option.isBlank() || value.isBlank()) {
                    throw new IllegalArgumentException("Option names and values cannot be empty");
                }
                values.computeIfAbsent(option, ignored -> new ArrayList<>()).add(value);
            }
            return new Options(values);
        }

        private void requireOnly(Set<String> allowed) {
            for (String key : values.keySet()) {
                if (!allowed.contains(key)) {
                    throw new IllegalArgumentException("Unknown option --" + key);
                }
            }
            for (Map.Entry<String, List<String>> entry : values.entrySet()) {
                if (!entry.getKey().equals("allowed-domain") && entry.getValue().size() > 1) {
                    throw new IllegalArgumentException("Option --" + entry.getKey() + " may only be supplied once");
                }
            }
        }

        private boolean has(String name) {
            return values.containsKey(name);
        }

        private String required(String name) {
            if (!has(name)) {
                throw new IllegalArgumentException("Missing required option --" + name);
            }
            return one(name, "");
        }

        private String one(String name, String fallback) {
            List<String> entries = values.get(name);
            return entries == null ? fallback : entries.get(entries.size() - 1);
        }

        private List<String> many(String name) {
            return List.copyOf(values.getOrDefault(name, List.of()));
        }

        private boolean bool(String name, boolean fallback) {
            String value = one(name, Boolean.toString(fallback)).toLowerCase(Locale.ROOT);
            if (!value.equals("true") && !value.equals("false")) {
                throw new IllegalArgumentException("Option --" + name + " must be true or false");
            }
            return Boolean.parseBoolean(value);
        }

        private int integer(String name, int fallback, int minimum, int maximum) {
            long value = longValue(name, fallback, minimum, maximum);
            return Math.toIntExact(value);
        }

        private long longValue(String name, long fallback, long minimum, long maximum) {
            String raw = one(name, Long.toString(fallback));
            try {
                long value = Long.parseLong(raw);
                if (value < minimum || value > maximum) {
                    throw new NumberFormatException();
                }
                return value;
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException("Option --" + name + " must be between "
                        + minimum + " and " + maximum);
            }
        }

        private double decimal(String name, double fallback, double minimum, double maximum) {
            String raw = one(name, Double.toString(fallback));
            try {
                double value = Double.parseDouble(raw);
                if (!Double.isFinite(value) || value < minimum || value > maximum) {
                    throw new NumberFormatException();
                }
                return value;
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException("Option --" + name + " must be between "
                        + minimum + " and " + maximum);
            }
        }
    }
}
