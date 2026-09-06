package edu.illinois.campusindex.crawl;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** Immutable safety limits for one crawl. */
public record CrawlerConfig(
        List<URI> seeds,
        Set<String> allowedDomains,
        int maxDocuments,
        int maxRequests,
        Duration minimumDelay,
        Duration requestTimeout,
        int maximumResponseBytes,
        boolean includeQueryStrings,
        String userAgent) {

    public CrawlerConfig {
        seeds = List.copyOf(seeds);
        allowedDomains = allowedDomains.stream()
                .map(domain -> domain.toLowerCase(Locale.ROOT).strip())
                .filter(domain -> !domain.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
        userAgent = userAgent == null ? "" : userAgent.strip();
        if (seeds.isEmpty()) {
            throw new IllegalArgumentException("At least one seed URL is required");
        }
        if (allowedDomains.isEmpty()) {
            throw new IllegalArgumentException("At least one allowed domain is required");
        }
        if (maxDocuments < 1 || maxDocuments > 1_000_000) {
            throw new IllegalArgumentException("maxDocuments must be between 1 and 1,000,000");
        }
        if (maxRequests < maxDocuments || maxRequests > 10_000_000) {
            throw new IllegalArgumentException("maxRequests must be at least maxDocuments and at most 10,000,000");
        }
        if (minimumDelay == null || minimumDelay.isNegative() || minimumDelay.compareTo(Duration.ofMinutes(1)) > 0) {
            throw new IllegalArgumentException("minimumDelay must be between 0 and 60 seconds");
        }
        if (requestTimeout == null || requestTimeout.isZero() || requestTimeout.isNegative()
                || requestTimeout.compareTo(Duration.ofMinutes(2)) > 0) {
            throw new IllegalArgumentException("requestTimeout must be between 1 ms and 2 minutes");
        }
        if (maximumResponseBytes < 1_024 || maximumResponseBytes > 16 * 1024 * 1024) {
            throw new IllegalArgumentException("maximumResponseBytes must be between 1 KiB and 16 MiB");
        }
        if (!userAgent.matches("[A-Za-z][A-Za-z0-9._-]*(?:/[^\\s()]+)?(?:\\s.*)?")) {
            throw new IllegalArgumentException("A valid crawler user agent is required");
        }
        for (URI seed : seeds) {
            URI canonical = UrlNormalizer.canonicalize(seed, includeQueryStrings)
                    .orElseThrow(() -> new IllegalArgumentException("Invalid HTTP(S) seed: " + seed));
            if (!UrlNormalizer.hostAllowed(canonical, allowedDomains)) {
                throw new IllegalArgumentException("Seed is outside the allowed domains: " + seed);
            }
        }
    }

    public static CrawlerConfig respectfulDefaults(List<URI> seeds, Set<String> allowedDomains) {
        int maxDocuments = 100;
        return new CrawlerConfig(
                seeds,
                allowedDomains,
                maxDocuments,
                maxDocuments * 10,
                Duration.ofSeconds(1),
                Duration.ofSeconds(20),
                2 * 1024 * 1024,
                false,
                "CampusIndexEducationalBot/1.0");
    }
}
