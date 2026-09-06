package edu.illinois.campusindex.benchmark;

import edu.illinois.campusindex.app.ApiServer;
import edu.illinois.campusindex.io.Json;
import edu.illinois.campusindex.model.Document;
import edu.illinois.campusindex.search.InvertedIndex;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/** Reproducible in-process benchmark for index construction and warm top-k search. */
public final class SearchBenchmark {
    private static final String[][] TOPICS = {
            {"academic", "calendar", "semester", "deadline", "registration", "classes", "exams", "holiday"},
            {"computer", "science", "software", "algorithm", "systems", "database", "network", "programming"},
            {"library", "books", "journals", "research", "archives", "catalog", "borrowing", "study"},
            {"financial", "aid", "scholarship", "grant", "loan", "tuition", "fafsa", "budget"},
            {"housing", "residence", "dining", "apartment", "meal", "room", "resident", "movein"},
            {"engineering", "mechanical", "electrical", "civil", "chemical", "laboratory", "design", "innovation"},
            {"admissions", "applicant", "transfer", "firstyear", "requirements", "application", "visit", "major"},
            {"health", "wellness", "clinic", "appointment", "pharmacy", "immunization", "counseling", "medical"},
            {"career", "resume", "interview", "internship", "employment", "employer", "fair", "workshop"},
            {"recreation", "fitness", "intramural", "aquatics", "sports", "membership", "facility", "wellness"},
            {"research", "faculty", "laboratory", "discovery", "project", "institute", "graduate", "funding"},
            {"student", "affairs", "organization", "involvement", "support", "community", "leadership", "services"},
            {"business", "accounting", "finance", "marketing", "management", "analytics", "entrepreneurship", "degree"},
            {"arts", "humanities", "history", "literature", "language", "culture", "museum", "performance"},
            {"agriculture", "environment", "crop", "animal", "nutrition", "food", "sustainability", "extension"},
            {"education", "teaching", "learning", "school", "curriculum", "policy", "classroom", "degree"},
            {"registrar", "records", "transcript", "graduation", "diploma", "enrollment", "schedule", "forms"},
            {"safety", "police", "emergency", "alert", "prevention", "report", "security", "campus"},
            {"international", "global", "student", "visa", "study", "abroad", "exchange", "immigration"},
            {"accessibility", "disability", "accommodation", "inclusive", "access", "assistive", "services", "support"},
            {"physics", "quantum", "matter", "energy", "experiment", "theory", "astronomy", "laboratory"},
            {"chemistry", "molecule", "reaction", "material", "organic", "inorganic", "analysis", "laboratory"},
            {"mathematics", "algebra", "geometry", "statistics", "calculus", "proof", "modeling", "analysis"},
            {"biology", "genetics", "cell", "ecology", "evolution", "organism", "molecular", "research"},
            {"media", "journalism", "advertising", "communication", "film", "broadcast", "digital", "storytelling"},
            {"law", "legal", "clinic", "justice", "advocacy", "policy", "jurisprudence", "degree"},
            {"social", "work", "community", "policy", "practice", "welfare", "advocacy", "services"},
            {"information", "science", "library", "data", "curation", "privacy", "technology", "design"},
            {"veterinary", "medicine", "animal", "clinic", "health", "diagnostic", "research", "care"},
            {"transportation", "parking", "bus", "bicycle", "permit", "transit", "route", "mobility"},
            {"technology", "helpdesk", "account", "network", "security", "email", "software", "support"},
            {"events", "lecture", "workshop", "performance", "calendar", "speaker", "campus", "community"}
    };
    private static final int FILLER_VOCABULARY_SIZE = 2_048;

    private SearchBenchmark() {}

    public static BenchmarkResult run(Workload workload) throws IOException, InterruptedException {
        validate(workload);
        List<String> fillerVocabulary = fillerVocabulary();
        List<Document> documents = generateDocuments(workload, fillerVocabulary);

        System.gc();
        long indexStarted = System.nanoTime();
        InvertedIndex index = InvertedIndex.build(documents);
        long indexNanos = System.nanoTime() - indexStarted;
        long usedMemoryBytes = usedHeapBytes();

        List<String> queries = new ArrayList<>(workload.warmupQueries() + workload.measuredQueries());
        queries.addAll(generateQueries(workload.warmupQueries(), workload.seed() ^ 0x51A7E11L));
        queries.addAll(generateQueries(workload.measuredQueries(), workload.seed() ^ 0x5EEDBEEFL));
        int measuredTypoQueries = (workload.measuredQueries() + 9) / 10;
        long checksum = 0L;
        for (int i = 0; i < workload.warmupQueries(); i++) {
            checksum += consume(index.search(queries.get(i), workload.topK()));
        }

        long[] samples = new long[workload.measuredQueries()];
        for (int i = 0; i < workload.measuredQueries(); i++) {
            String query = queries.get(i + workload.warmupQueries());
            long started = System.nanoTime();
            InvertedIndex.SearchResponse response = index.search(query, workload.topK());
            samples[i] = System.nanoTime() - started;
            checksum += consume(response);
        }
        Arrays.sort(samples);
        double meanNanos = Arrays.stream(samples).average().orElse(0.0);
        HttpStats http = benchmarkHttp(index, queries, workload);
        double indexingSeconds = indexNanos / 1_000_000_000.0;
        InvertedIndex.Stats stats = index.stats();
        Environment environment = Environment.current();
        return new BenchmarkResult(
                1,
                Instant.now().toString(),
                workload,
                measuredTypoQueries,
                new CorpusStats(stats.documentCount(), stats.vocabularySize(), stats.totalTerms()),
                new IndexingStats(
                        indexNanos / 1_000_000.0,
                        stats.documentCount() / indexingSeconds,
                        stats.totalTerms() / indexingSeconds,
                        usedMemoryBytes),
                new SearchStats(
                        nanosToMillis(percentile(samples, 0.50)),
                        nanosToMillis(percentile(samples, 0.95)),
                        nanosToMillis(percentile(samples, 0.99)),
                        nanosToMillis(samples[0]),
                        nanosToMillis(samples[samples.length - 1]),
                        nanosToMillis(meanNanos),
                        checksum),
                http,
                environment);
    }

    public static void write(BenchmarkResult result, Path jsonPath) throws IOException {
        Path absolute = jsonPath.toAbsolutePath();
        Path parent = absolute.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(
                absolute,
                Json.stringify(result.toMap()) + System.lineSeparator(),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
        Path markdown = replaceExtension(absolute, ".md");
        Files.writeString(
                markdown,
                result.toMarkdown(),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
    }

    private static List<Document> generateDocuments(Workload workload, List<String> fillerVocabulary) {
        Random random = new Random(workload.seed());
        List<Document> documents = new ArrayList<>(workload.documents());
        for (int id = 0; id < workload.documents(); id++) {
            int topicIndex = random.nextInt(TOPICS.length);
            String[] topic = TOPICS[topicIndex];
            String title = capitalize(topic[0]) + " " + capitalize(topic[1]) + " resource " + id;
            StringBuilder body = new StringBuilder(workload.tokensPerDocument() * 9);
            for (int token = 0; token < workload.tokensPerDocument(); token++) {
                String value = random.nextDouble() < 0.72
                        ? topic[random.nextInt(topic.length)]
                        : fillerVocabulary.get(random.nextInt(fillerVocabulary.size()));
                if (token > 0) {
                    body.append(' ');
                }
                body.append(value);
            }
            documents.add(new Document(
                    "https://benchmark.invalid/document/" + id,
                    title,
                    body.toString(),
                    0L));
        }
        return documents;
    }

    private static List<String> generateQueries(int count, long seed) {
        Random random = new Random(seed);
        List<String> queries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String[] topic = TOPICS[random.nextInt(TOPICS.length)];
            String first = topic[random.nextInt(topic.length)];
            String second = topic[random.nextInt(topic.length)];
            // Include a deterministic 10% typo-correction workload.
            if (i % 10 == 0) {
                while (first.length() <= 4) {
                    first = topic[random.nextInt(topic.length)];
                }
                int middle = first.length() / 2;
                first = first.substring(0, middle) + first.substring(middle + 1);
            }
            queries.add(first + " " + second);
        }
        return queries;
    }

    private static List<String> fillerVocabulary() {
        List<String> result = new ArrayList<>(FILLER_VOCABULARY_SIZE);
        for (int i = 0; i < FILLER_VOCABULARY_SIZE; i++) {
            result.add("term" + Integer.toString(i, 36));
        }
        return List.copyOf(result);
    }

    private static long consume(InvertedIndex.SearchResponse response) {
        long checksum = response.totalHits();
        for (InvertedIndex.SearchHit hit : response.hits()) {
            checksum = checksum * 31L + hit.documentId();
        }
        return checksum;
    }

    private static HttpStats benchmarkHttp(
            InvertedIndex index,
            List<String> queries,
            Workload workload) throws IOException, InterruptedException {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        long[] samples = new long[workload.measuredQueries()];
        long responseBytes = 0L;
        try (ApiServer server = new ApiServer(
                index, "synthetic benchmark", null, new InetSocketAddress("127.0.0.1", 0))) {
            server.start();
            String base = "http://127.0.0.1:" + server.port() + "/api/search?q=";
            for (int i = 0; i < workload.warmupQueries(); i++) {
                HttpResponse<byte[]> response = request(client, base, queries.get(i), workload.topK());
                requireSuccess(response);
                responseBytes += response.body().length;
            }
            for (int i = 0; i < workload.measuredQueries(); i++) {
                String query = queries.get(i + workload.warmupQueries());
                long started = System.nanoTime();
                HttpResponse<byte[]> response = request(client, base, query, workload.topK());
                samples[i] = System.nanoTime() - started;
                requireSuccess(response);
                responseBytes += response.body().length;
            }
        }
        Arrays.sort(samples);
        return new HttpStats(
                nanosToMillis(percentile(samples, 0.50)),
                nanosToMillis(percentile(samples, 0.95)),
                nanosToMillis(percentile(samples, 0.99)),
                nanosToMillis(samples[0]),
                nanosToMillis(samples[samples.length - 1]),
                nanosToMillis(Arrays.stream(samples).average().orElse(0.0)),
                responseBytes);
    }

    private static HttpResponse<byte[]> request(
            HttpClient client, String base, String query, int topK) throws IOException, InterruptedException {
        URI uri = URI.create(base + URLEncoder.encode(query, StandardCharsets.UTF_8)
                + "&limit=" + Math.min(topK, 20));
        return client.send(
                HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofSeconds(10))
                        .header("Accept", "application/json")
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private static void requireSuccess(HttpResponse<byte[]> response) throws IOException {
        if (response.statusCode() != 200) {
            throw new IOException("Benchmark HTTP request returned status " + response.statusCode());
        }
    }

    private static long percentile(long[] sorted, double percentile) {
        int index = Math.max(0, (int) Math.ceil(percentile * sorted.length) - 1);
        return sorted[Math.min(index, sorted.length - 1)];
    }

    private static double nanosToMillis(double nanos) {
        return nanos / 1_000_000.0;
    }

    private static long usedHeapBytes() {
        Runtime runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }

    private static String capitalize(String value) {
        return Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }

    private static Path replaceExtension(Path path, String extension) {
        String filename = path.getFileName().toString();
        int dot = filename.lastIndexOf('.');
        String base = dot > 0 ? filename.substring(0, dot) : filename;
        return path.resolveSibling(base + extension);
    }

    private static void validate(Workload workload) {
        if (workload.documents() < 1 || workload.documents() > 1_000_000) {
            throw new IllegalArgumentException("documents must be between 1 and 1,000,000");
        }
        if (workload.tokensPerDocument() < 8 || workload.tokensPerDocument() > 10_000) {
            throw new IllegalArgumentException("tokensPerDocument must be between 8 and 10,000");
        }
        if (workload.warmupQueries() < 0 || workload.warmupQueries() > 1_000_000) {
            throw new IllegalArgumentException("warmupQueries must be between 0 and 1,000,000");
        }
        if (workload.measuredQueries() < 1 || workload.measuredQueries() > 1_000_000) {
            throw new IllegalArgumentException("measuredQueries must be between 1 and 1,000,000");
        }
        if (workload.topK() < 1 || workload.topK() > 20) {
            throw new IllegalArgumentException("topK must be between 1 and 20");
        }
    }

    public record Workload(
            int documents,
            int tokensPerDocument,
            int warmupQueries,
            int measuredQueries,
            int topK,
            long seed) {}

    public record CorpusStats(int documents, int uniqueTerms, long indexedTerms) {
        private Map<String, Object> toMap() {
            return Map.of(
                    "documents", documents,
                    "uniqueTerms", uniqueTerms,
                    "indexedTerms", indexedTerms);
        }
    }

    public record IndexingStats(
            double durationMs,
            double documentsPerSecond,
            double termsPerSecond,
            long usedHeapBytes) {
        private Map<String, Object> toMap() {
            return Map.of(
                    "durationMs", durationMs,
                    "documentsPerSecond", documentsPerSecond,
                    "termsPerSecond", termsPerSecond,
                    "usedHeapBytes", usedHeapBytes);
        }
    }

    public record SearchStats(
            double p50Ms,
            double p95Ms,
            double p99Ms,
            double minimumMs,
            double maximumMs,
            double meanMs,
            long resultChecksum) {
        private Map<String, Object> toMap() {
            return Map.of(
                    "p50Ms", p50Ms,
                    "p95Ms", p95Ms,
                    "p99Ms", p99Ms,
                    "minimumMs", minimumMs,
                    "maximumMs", maximumMs,
                    "meanMs", meanMs,
                    "resultChecksum", resultChecksum);
        }
    }

    public record HttpStats(
            double p50Ms,
            double p95Ms,
            double p99Ms,
            double minimumMs,
            double maximumMs,
            double meanMs,
            long transferredResponseBytes) {
        private Map<String, Object> toMap() {
            return Map.of(
                    "p50Ms", p50Ms,
                    "p95Ms", p95Ms,
                    "p99Ms", p99Ms,
                    "minimumMs", minimumMs,
                    "maximumMs", maximumMs,
                    "meanMs", meanMs,
                    "transferredResponseBytes", transferredResponseBytes);
        }
    }

    public record Environment(
            String description,
            String javaVersion,
            String vmName,
            String os,
            String architecture,
            int logicalProcessors,
            long maximumHeapBytes) {
        private static Environment current() {
            int processors = Runtime.getRuntime().availableProcessors();
            String java = System.getProperty("java.runtime.version");
            String os = System.getProperty("os.name") + " " + System.getProperty("os.version");
            String arch = System.getProperty("os.arch");
            return new Environment(
                    java + ", " + processors + " logical processors, " + os + " (" + arch + ")",
                    java,
                    System.getProperty("java.vm.name"),
                    os,
                    arch,
                    processors,
                    Runtime.getRuntime().maxMemory());
        }

        private Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("description", description);
            map.put("javaVersion", javaVersion);
            map.put("vmName", vmName);
            map.put("os", os);
            map.put("architecture", architecture);
            map.put("logicalProcessors", logicalProcessors);
            map.put("maximumHeapBytes", maximumHeapBytes);
            return map;
        }
    }

    public record BenchmarkResult(
            int schemaVersion,
            String generatedAt,
            Workload workload,
            int measuredTypoQueries,
            CorpusStats corpus,
            IndexingStats indexing,
            SearchStats search,
            HttpStats loopbackHttp,
            Environment environment) {

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("schemaVersion", schemaVersion);
            map.put("generatedAt", generatedAt);
            map.put("dataset", Map.of(
                    "kind", "synthetic",
                    "disclosure", "Deterministically generated; not a UIUC crawl and not a relevance evaluation."));
            map.put("workload", Map.of(
                    "documents", workload.documents(),
                    "tokensPerDocument", workload.tokensPerDocument(),
                    "warmupQueries", workload.warmupQueries(),
                    "measuredQueries", workload.measuredQueries(),
                    "topK", workload.topK(),
                    "seed", workload.seed(),
                    "typoQueries", measuredTypoQueries,
                    "typoQueryShare", (double) measuredTypoQueries / workload.measuredQueries()));
            map.put("corpus", corpus.toMap());
            map.put("indexing", indexing.toMap());
            map.put("search", search.toMap());
            map.put("loopbackHttp", loopbackHttp.toMap());
            map.put("environment", environment.toMap());
            return map;
        }

        public String toMarkdown() {
            return String.format(Locale.ROOT, """
                    # CampusIndex benchmark

                    Generated: %s

                    > This is a deterministic **synthetic throughput benchmark**, not a UIUC crawl and not a relevance evaluation. Core timings are warm and in-process; loopback HTTP timings separately include local request parsing, JSON encoding, and socket transfer.

                    ## Workload

                    | Metric | Value |
                    |---|---:|
                    | Documents | %,d |
                    | Tokens per document | %,d |
                    | Warm-up queries | %,d |
                    | Measured queries | %,d |
                    | Results requested | %d |
                    | Typo-bearing measured queries | %,d (%.1f%%) |
                    | Random seed | %d |

                    ## Results

                    | Metric | Value |
                    |---|---:|
                    | Index build time | %,.2f ms |
                    | Indexing throughput | %,.0f documents/s |
                    | Indexed-term throughput | %,.0f terms/s |
                    | Search p50 | %.3f ms |
                    | Search p95 | %.3f ms |
                    | Search p99 | %.3f ms |
                    | Search mean | %.3f ms |
                    | Search maximum | %.3f ms |
                    | Loopback HTTP p50 | %.3f ms |
                    | Loopback HTTP p95 | %.3f ms |
                    | Loopback HTTP p99 | %.3f ms |
                    | Approx. used heap after build | %,.1f MiB |

                    ## Environment

                    `%s`

                    Re-run before quoting these numbers in a résumé; results vary with hardware, JVM, heap size, corpus, and query distribution.
                    """,
                    DateTimeFormatter.ISO_INSTANT.format(Instant.parse(generatedAt)),
                    workload.documents(),
                    workload.tokensPerDocument(),
                    workload.warmupQueries(),
                    workload.measuredQueries(),
                    workload.topK(),
                    measuredTypoQueries,
                    100.0 * measuredTypoQueries / workload.measuredQueries(),
                    workload.seed(),
                    indexing.durationMs(),
                    indexing.documentsPerSecond(),
                    indexing.termsPerSecond(),
                    search.p50Ms(),
                    search.p95Ms(),
                    search.p99Ms(),
                    search.meanMs(),
                    search.maximumMs(),
                    loopbackHttp.p50Ms(),
                    loopbackHttp.p95Ms(),
                    loopbackHttp.p99Ms(),
                    indexing.usedHeapBytes() / 1_048_576.0,
                    environment.description());
        }
    }
}
