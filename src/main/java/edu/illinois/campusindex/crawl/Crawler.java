package edu.illinois.campusindex.crawl;

import edu.illinois.campusindex.io.CorpusIO;
import edu.illinois.campusindex.model.Document;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Single-threaded breadth-first crawler with strict host, robots, and rate-limit gates. */
public final class Crawler {
    private static final int MAX_REDIRECTS = 5;
    private static final int MAX_ROBOTS_BYTES = 512 * 1024;

    private final CrawlerConfig config;
    private final HttpClient client;
    private final Map<String, RobotsRules> robotsCache = new HashMap<>();
    private final Map<String, HostClock> hostClocks = new HashMap<>();
    private final MutableReport report = new MutableReport();
    private boolean started;

    public Crawler(CrawlerConfig config) {
        this.config = config;
        this.client = HttpClient.newBuilder()
                .connectTimeout(config.requestTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public CrawlReport crawlTo(Path output) throws IOException, InterruptedException {
        if (started) {
            throw new IllegalStateException("A Crawler instance can run only once");
        }
        started = true;
        ArrayDeque<URI> frontier = new ArrayDeque<>();
        Set<URI> discovered = new HashSet<>();
        Set<String> contentDigests = new HashSet<>();
        for (URI seed : config.seeds()) {
            UrlNormalizer.canonicalize(seed, config.includeQueryStrings()).ifPresent(uri -> {
                if (discovered.add(uri)) {
                    frontier.addLast(uri);
                }
            });
        }

        int maximumFrontier = Math.max(1_000, config.maxDocuments() * 20);
        Path absoluteOutput = output.toAbsolutePath();
        Path parent = absoluteOutput.getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, absoluteOutput.getFileName() + ".", ".tmp");
        try {
            try (CorpusIO.Writer writer = CorpusIO.openWriter(temporary)) {
                while (!frontier.isEmpty()
                        && report.indexed < config.maxDocuments()
                        && report.requests < config.maxRequests()) {
                    URI requested = frontier.removeFirst();
                    if (!isCrawlableTarget(requested)) {
                        report.rejected++;
                        continue;
                    }

                    Optional<PageResponse> response;
                    try {
                        response = fetchPage(requested);
                    } catch (IOException exception) {
                        report.failed++;
                        continue;
                    }
                    if (response.isEmpty()) {
                        continue;
                    }
                    PageResponse pageResponse = response.get();
                    report.fetched++;

                    HtmlPageParser.ParsedPage parsed;
                    try {
                        parsed = HtmlPageParser.parse(
                                pageResponse.html(), pageResponse.uri(), config.userAgent());
                    } catch (RuntimeException | IOException malformedHtml) {
                        report.failed++;
                        continue;
                    }
                    Directives headerDirectives = parseRobotDirectives(
                            pageResponse.xRobotsTags(), config.userAgent());
                    boolean noFollow = parsed.noFollow() || headerDirectives.noFollow();
                    boolean noIndex = parsed.noIndex() || headerDirectives.noIndex();

                    if (!noFollow && discovered.size() < maximumFrontier) {
                        for (URI link : parsed.links()) {
                            Optional<URI> normalized = UrlNormalizer.canonicalize(
                                    link, config.includeQueryStrings());
                            if (normalized.isPresent()
                                    && isCrawlableTarget(normalized.get())
                                    && discovered.add(normalized.get())) {
                                frontier.addLast(normalized.get());
                                if (discovered.size() >= maximumFrontier) {
                                    break;
                                }
                            }
                        }
                    }

                    if (noIndex) {
                        report.noIndex++;
                        continue;
                    }
                    if (parsed.text().isBlank()) {
                        report.empty++;
                        continue;
                    }
                    String digest = digest(parsed.title() + "\n" + parsed.text());
                    if (!contentDigests.add(digest)) {
                        report.duplicates++;
                        continue;
                    }
                    writer.write(new Document(
                            pageResponse.uri().toASCIIString(),
                            parsed.title().isBlank() ? pageResponse.uri().toASCIIString() : parsed.title(),
                            parsed.text(),
                            Instant.now().toEpochMilli()));
                    report.indexed++;
                    if (report.indexed == 1 || report.indexed % 100 == 0) {
                        System.out.printf(Locale.ROOT, "Indexed %,d / %,d documents%n",
                                report.indexed, config.maxDocuments());
                    }
                }
            }
            report.discovered = discovered.size();
            if (report.indexed > 0) {
                moveAtomically(temporary, absoluteOutput);
            }
            return report.freeze();
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private Optional<PageResponse> fetchPage(URI initial) throws IOException, InterruptedException {
        URI current = initial;
        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            if (report.requests >= config.maxRequests()) {
                return Optional.empty();
            }
            RobotsRules rules = robotsFor(current);
            if (!rules.isAllowed(current)) {
                report.robotsBlocked++;
                return Optional.empty();
            }
            if (report.requests >= config.maxRequests()) {
                return Optional.empty();
            }
            waitForOrigin(current, maximum(config.minimumDelay(), rules.crawlDelay()));
            HttpRequest request = HttpRequest.newBuilder(current)
                    .timeout(config.requestTimeout())
                    .header("User-Agent", config.userAgent())
                    .header("Accept", "text/html,application/xhtml+xml;q=0.9")
                    .header("Accept-Language", "en;q=0.8,*;q=0.1")
                    .header("Accept-Encoding", "identity")
                    .GET()
                    .build();
            report.requests++;
            HttpResponse<LimitedBody> response;
            try {
                response = sendLimited(request, config.maximumResponseBytes(), BodyKind.PAGE);
            } catch (IOException exception) {
                throw new IOException("Request failed for " + current, exception);
            }
            int status = response.statusCode();
            if (status >= 300 && status < 400) {
                String location = response.headers().firstValue("Location").orElse("");
                if (location.isBlank() || redirect == MAX_REDIRECTS) {
                    report.failed++;
                    return Optional.empty();
                }
                URI resolved;
                try {
                    resolved = current.resolve(location);
                } catch (IllegalArgumentException exception) {
                    report.failed++;
                    return Optional.empty();
                }
                Optional<URI> normalized = UrlNormalizer.canonicalize(
                        resolved, config.includeQueryStrings());
                if (normalized.isEmpty() || !isCrawlableTarget(normalized.get())) {
                    report.rejected++;
                    return Optional.empty();
                }
                current = normalized.get();
                continue;
            }
            if (status < 200 || status >= 300) {
                report.failed++;
                return Optional.empty();
            }

            String contentType = response.headers().firstValue("Content-Type").orElse("");
            String contentEncoding = response.headers().firstValue("Content-Encoding").orElse("identity");
            long declaredLength = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
            if (declaredLength > config.maximumResponseBytes()
                    || !contentEncoding.equalsIgnoreCase("identity")
                    || (!contentType.isBlank() && !isHtmlContentType(contentType))) {
                report.rejected++;
                return Optional.empty();
            }
            if (response.body().oversized()) {
                report.oversized++;
                return Optional.empty();
            }
            byte[] body = response.body().bytes();
            if (contentType.isBlank() && !looksLikeHtml(body)) {
                report.rejected++;
                return Optional.empty();
            }
            Charset charset = charset(contentType);
            List<String> xRobotsTags = response.headers().allValues("X-Robots-Tag");
            return Optional.of(new PageResponse(current, new String(body, charset), xRobotsTags));
        }
        return Optional.empty();
    }

    private RobotsRules robotsFor(URI page) throws IOException, InterruptedException {
        String origin = UrlNormalizer.origin(page);
        RobotsRules cached = robotsCache.get(origin);
        if (cached != null) {
            return cached;
        }
        URI robotsUri = URI.create(origin + "/robots.txt");
        RobotsRules fetched = fetchRobots(robotsUri);
        robotsCache.put(origin, fetched);
        return fetched;
    }

    private RobotsRules fetchRobots(URI initial) throws IOException, InterruptedException {
        URI current = initial;
        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            if (report.requests >= config.maxRequests()) {
                report.robotsUnavailable++;
                return RobotsRules.denyAll();
            }
            if (!isAllowedDomain(current)) {
                report.robotsUnavailable++;
                return RobotsRules.denyAll();
            }
            waitForOrigin(current, config.minimumDelay());
            HttpRequest request = HttpRequest.newBuilder(current)
                    .timeout(config.requestTimeout())
                    .header("User-Agent", config.userAgent())
                    .header("Accept", "text/plain,*/*;q=0.1")
                    .header("Accept-Encoding", "identity")
                    .GET()
                    .build();
            report.requests++;
            HttpResponse<LimitedBody> response;
            try {
                response = sendLimited(request, MAX_ROBOTS_BYTES, BodyKind.ROBOTS);
            } catch (IOException exception) {
                report.robotsUnavailable++;
                return RobotsRules.denyAll();
            }
            int status = response.statusCode();
            if (status >= 300 && status < 400) {
                String location = response.headers().firstValue("Location").orElse("");
                if (location.isBlank() || redirect == MAX_REDIRECTS) {
                    report.robotsUnavailable++;
                    return RobotsRules.denyAll();
                }
                Optional<URI> normalized;
                try {
                    normalized = UrlNormalizer.canonicalize(current.resolve(location), false);
                } catch (IllegalArgumentException exception) {
                    normalized = Optional.empty();
                }
                if (normalized.isEmpty() || !isAllowedDomain(normalized.get())) {
                    report.robotsUnavailable++;
                    return RobotsRules.denyAll();
                }
                current = normalized.get();
                continue;
            }
            if (status >= 200 && status < 300) {
                String contentType = response.headers().firstValue("Content-Type").orElse("");
                String contentEncoding = response.headers().firstValue("Content-Encoding").orElse("identity");
                long declaredLength = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
                if (declaredLength > MAX_ROBOTS_BYTES
                        || !contentEncoding.equalsIgnoreCase("identity")
                        || isHtmlContentType(contentType)) {
                    report.robotsUnavailable++;
                    return RobotsRules.denyAll();
                }
                if (response.body().oversized()) {
                    report.robotsUnavailable++;
                    return RobotsRules.denyAll();
                }
                byte[] body = response.body().bytes();
                if (looksLikeHtml(body)) {
                    report.robotsUnavailable++;
                    return RobotsRules.denyAll();
                }
                return RobotsRules.parse(new String(body, StandardCharsets.UTF_8), config.userAgent());
            }
            if (status == 401 || status == 403 || status == 429 || status >= 500) {
                report.robotsUnavailable++;
                return RobotsRules.denyAll();
            }
            // RFC 9309 defines other 4xx responses as "unavailable"; crawling is allowed.
            return RobotsRules.allowAll();
        }
        report.robotsUnavailable++;
        return RobotsRules.denyAll();
    }

    private boolean isCrawlableTarget(URI uri) {
        return isAllowedDomain(uri) && UrlNormalizer.hasSupportedHtmlPath(uri);
    }

    private boolean isAllowedDomain(URI uri) {
        return UrlNormalizer.hostAllowed(uri, config.allowedDomains());
    }

    private void waitForOrigin(URI uri, Duration delay) throws InterruptedException {
        hostClocks.computeIfAbsent(UrlNormalizer.origin(uri), ignored -> new HostClock()).await(delay);
    }

    private static Duration maximum(Duration first, Duration second) {
        return first.compareTo(second) >= 0 ? first : second;
    }

    private HttpResponse<LimitedBody> sendLimited(
            HttpRequest request, int maximumBytes, BodyKind bodyKind)
            throws IOException, InterruptedException {
        long startedAt = System.nanoTime();
        CompletableFuture<HttpResponse<LimitedBody>> pending = client.sendAsync(
                request, responseInfo -> shouldReadBody(responseInfo, maximumBytes, bodyKind)
                        ? new LimitedBodySubscriber(maximumBytes)
                        : new IgnoredBodySubscriber());
        long remainingNanos = config.requestTimeout().toNanos()
                - (System.nanoTime() - startedAt);
        try {
            if (remainingNanos <= 0) {
                throw new TimeoutException();
            }
            return pending.get(remainingNanos, TimeUnit.NANOSECONDS);
        } catch (TimeoutException exception) {
            pending.cancel(true);
            throw new HttpTimeoutException(
                    "Request timed out after " + config.requestTimeout().toMillis() + " ms");
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof IOException ioException) {
                throw ioException;
            }
            throw new IOException("Request failed for " + request.uri(), cause);
        } catch (CancellationException exception) {
            throw new IOException("Request cancelled for " + request.uri(), exception);
        } catch (InterruptedException exception) {
            pending.cancel(true);
            throw exception;
        }
    }

    private static boolean shouldReadBody(
            HttpResponse.ResponseInfo response, int maximumBytes, BodyKind bodyKind) {
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            return false;
        }
        String contentType = response.headers().firstValue("Content-Type").orElse("");
        String contentEncoding = response.headers().firstValue("Content-Encoding").orElse("identity");
        long declaredLength = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
        if (declaredLength > maximumBytes || !contentEncoding.equalsIgnoreCase("identity")) {
            return false;
        }
        return bodyKind == BodyKind.PAGE
                ? contentType.isBlank() || isHtmlContentType(contentType)
                : !isHtmlContentType(contentType);
    }

    private static boolean isHtmlContentType(String value) {
        String mime = value.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        return mime.equals("text/html") || mime.equals("application/xhtml+xml");
    }

    private static Charset charset(String contentType) {
        for (String parameter : contentType.split(";")) {
            String trimmed = parameter.strip();
            if (trimmed.toLowerCase(Locale.ROOT).startsWith("charset=")) {
                String name = trimmed.substring("charset=".length()).replace("\"", "").strip();
                try {
                    return Charset.forName(name);
                } catch (IllegalArgumentException ignored) {
                    return StandardCharsets.UTF_8;
                }
            }
        }
        return StandardCharsets.UTF_8;
    }

    private static boolean looksLikeHtml(byte[] body) {
        int length = Math.min(body.length, 512);
        String prefix = new String(body, 0, length, StandardCharsets.US_ASCII)
                .stripLeading().toLowerCase(Locale.ROOT);
        return prefix.startsWith("<!doctype html") || prefix.startsWith("<html")
                || prefix.startsWith("<!--") || prefix.startsWith("<?xml");
    }

    private static Directives parseRobotDirectives(List<String> values, String crawlerUserAgent) {
        boolean noIndex = false;
        boolean noFollow = false;
        String product = crawlerUserAgent.split("[\\s/(]", 2)[0].toLowerCase(Locale.ROOT);
        for (String value : values) {
            boolean applies = true;
            for (String part : value.toLowerCase(Locale.ROOT).split(",")) {
                String directiveText = part.strip();
                int colon = directiveText.indexOf(':');
                if (colon >= 0) {
                    String scopedAgent = directiveText.substring(0, colon).strip();
                    applies = !scopedAgent.isEmpty()
                            && (scopedAgent.equals("*") || product.equals(scopedAgent));
                    directiveText = directiveText.substring(colon + 1).strip();
                }
                if (!applies) {
                    continue;
                }
                for (String directive : directiveText.split("\\s+")) {
                    if (directive.equals("none")) {
                        noIndex = true;
                        noFollow = true;
                    } else if (directive.equals("noindex")) {
                        noIndex = true;
                    } else if (directive.equals("nofollow")) {
                        noFollow = true;
                    }
                }
            }
        }
        return new Directives(noIndex, noFollow);
    }

    private static String digest(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private record PageResponse(URI uri, String html, List<String> xRobotsTags) {}
    private record Directives(boolean noIndex, boolean noFollow) {}
    private record LimitedBody(byte[] bytes, boolean oversized) {}
    private enum BodyKind { PAGE, ROBOTS }

    private static final class IgnoredBodySubscriber
            implements HttpResponse.BodySubscriber<LimitedBody> {
        private final CompletableFuture<LimitedBody> result = new CompletableFuture<>();

        @Override
        public CompletionStage<LimitedBody> getBody() {
            return result;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            result.complete(new LimitedBody(new byte[0], false));
            subscription.cancel();
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {}

        @Override
        public void onError(Throwable throwable) {
            result.completeExceptionally(throwable);
        }

        @Override
        public void onComplete() {
            result.complete(new LimitedBody(new byte[0], false));
        }
    }

    private static final class LimitedBodySubscriber
            implements HttpResponse.BodySubscriber<LimitedBody> {
        private final int maximumBytes;
        private final ByteArrayOutputStream output;
        private final CompletableFuture<LimitedBody> result = new CompletableFuture<>();
        private Flow.Subscription subscription;
        private int received;
        private boolean done;

        private LimitedBodySubscriber(int maximumBytes) {
            this.maximumBytes = maximumBytes;
            this.output = new ByteArrayOutputStream(Math.min(maximumBytes, 64 * 1024));
        }

        @Override
        public CompletionStage<LimitedBody> getBody() {
            return result;
        }

        @Override
        public void onSubscribe(Flow.Subscription candidate) {
            if (subscription != null) {
                candidate.cancel();
                return;
            }
            subscription = candidate;
            candidate.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            if (done) {
                return;
            }
            for (ByteBuffer buffer : buffers) {
                int count = buffer.remaining();
                if (count > maximumBytes - received) {
                    done = true;
                    subscription.cancel();
                    result.complete(new LimitedBody(null, true));
                    return;
                }
                byte[] bytes = new byte[count];
                buffer.get(bytes);
                output.write(bytes, 0, count);
                received += count;
            }
            subscription.request(1);
        }

        @Override
        public void onError(Throwable throwable) {
            if (!done) {
                done = true;
                result.completeExceptionally(throwable);
            }
        }

        @Override
        public void onComplete() {
            if (!done) {
                done = true;
                result.complete(new LimitedBody(output.toByteArray(), false));
            }
        }
    }

    private static final class HostClock {
        private long previousStartNanos;

        private synchronized void await(Duration delay) throws InterruptedException {
            long delayNanos = delay.toNanos();
            long remaining = previousStartNanos + delayNanos - System.nanoTime();
            if (remaining > 0) {
                long millis = remaining / 1_000_000L;
                int nanos = (int) (remaining % 1_000_000L);
                Thread.sleep(millis, nanos);
            }
            previousStartNanos = System.nanoTime();
        }
    }

    private static final class MutableReport {
        private int indexed;
        private int fetched;
        private int requests;
        private int robotsBlocked;
        private int robotsUnavailable;
        private int noIndex;
        private int duplicates;
        private int empty;
        private int oversized;
        private int rejected;
        private int failed;
        private int discovered;

        private CrawlReport freeze() {
            return new CrawlReport(
                    indexed, fetched, requests, robotsBlocked, robotsUnavailable, noIndex,
                    duplicates, empty, oversized, rejected, failed, discovered);
        }
    }

    public record CrawlReport(
            int indexed,
            int fetched,
            int requests,
            int robotsBlocked,
            int robotsUnavailable,
            int noIndex,
            int duplicates,
            int empty,
            int oversized,
            int rejected,
            int failed,
            int discovered) {}
}
