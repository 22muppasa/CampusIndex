package edu.illinois.campusindex.crawl;

import java.net.IDN;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** Canonicalizes crawl URLs and rejects non-web or trap-prone targets. */
public final class UrlNormalizer {
    private static final Set<String> BINARY_EXTENSIONS = Set.of(
            ".7z", ".avi", ".bin", ".css", ".csv", ".doc", ".docx", ".dmg",
            ".exe", ".gif", ".gz", ".ico", ".iso", ".jar", ".jpeg", ".jpg",
            ".js", ".json", ".m4a", ".mov", ".mp3", ".mp4", ".mpeg", ".ods",
            ".odt", ".pdf", ".png", ".ppt", ".pptx", ".rar", ".rss", ".svg",
            ".tar", ".tif", ".tiff", ".tsv", ".wav", ".webm", ".webp", ".xls",
            ".xlsx", ".xml", ".zip");

    private UrlNormalizer() {}

    public static Optional<URI> canonicalize(URI input, boolean includeQuery) {
        if (input == null || !input.isAbsolute() || input.isOpaque() || input.getUserInfo() != null) {
            return Optional.empty();
        }
        String scheme = input.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            return Optional.empty();
        }
        String host = input.getHost();
        if (host == null || host.isBlank()) {
            return Optional.empty();
        }
        try {
            host = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException invalidHost) {
            return Optional.empty();
        }
        int port = input.getPort();
        if ((scheme.equals("https") && port == 443) || (scheme.equals("http") && port == 80)) {
            port = -1;
        }
        URI asciiInput;
        try {
            asciiInput = new URI(input.toASCIIString());
        } catch (URISyntaxException exception) {
            return Optional.empty();
        }
        String path = asciiInput.getRawPath();
        if (path == null || path.isEmpty()) {
            path = "/";
        }
        path = normalizePercentEncoding(path);
        String query = includeQuery && asciiInput.getRawQuery() != null
                ? normalizePercentEncoding(asciiInput.getRawQuery()) : null;
        try {
            String authorityHost = host.indexOf(':') >= 0 ? "[" + host + "]" : host;
            StringBuilder serialized = new StringBuilder(scheme).append("://").append(authorityHost);
            if (port != -1) {
                serialized.append(':').append(port);
            }
            serialized.append(path);
            if (query != null) {
                serialized.append('?').append(query);
            }
            URI normalized = new URI(serialized.toString()).normalize();
            if (normalized.getRawPath().startsWith("/../") || normalized.getRawPath().equals("/..")) {
                return Optional.empty();
            }
            return Optional.of(normalized);
        } catch (URISyntaxException exception) {
            return Optional.empty();
        }
    }

    public static boolean hasSupportedHtmlPath(URI uri) {
        String path = uri.getPath().toLowerCase(Locale.ROOT);
        return BINARY_EXTENSIONS.stream().noneMatch(path::endsWith);
    }

    public static boolean hostAllowed(URI uri, Set<String> allowedDomains) {
        String host = uri.getHost();
        if (host == null) {
            return false;
        }
        String normalizedHost = host.toLowerCase(Locale.ROOT);
        for (String allowed : allowedDomains) {
            String domain = allowed.toLowerCase(Locale.ROOT).strip();
            if (!domain.isEmpty()
                    && (normalizedHost.equals(domain) || normalizedHost.endsWith("." + domain))) {
                return true;
            }
        }
        return false;
    }

    public static String origin(URI uri) {
        int port = uri.getPort();
        return uri.getScheme().toLowerCase(Locale.ROOT) + "://"
                + uri.getHost().toLowerCase(Locale.ROOT) + (port == -1 ? "" : ":" + port);
    }

    /** RFC 3986 normalization used before robots.txt matching and URL deduplication. */
    static String normalizePercentEncoding(String value) {
        StringBuilder normalized = new StringBuilder(value.length());
        for (int offset = 0; offset < value.length();) {
            char character = value.charAt(offset);
            if (character == '%' && offset + 2 < value.length()) {
                int high = Character.digit(value.charAt(offset + 1), 16);
                int low = Character.digit(value.charAt(offset + 2), 16);
                if (high >= 0 && low >= 0) {
                    int octet = high * 16 + low;
                    if (isUnreserved(octet)) {
                        normalized.append((char) octet);
                    } else {
                        normalized.append('%')
                                .append(Character.toUpperCase(value.charAt(offset + 1)))
                                .append(Character.toUpperCase(value.charAt(offset + 2)));
                    }
                    offset += 3;
                    continue;
                }
            }
            int codePoint = value.codePointAt(offset);
            if (codePoint <= 0x7F) {
                normalized.appendCodePoint(codePoint);
            } else {
                byte[] bytes = new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8);
                for (byte item : bytes) {
                    int unsigned = item & 0xFF;
                    normalized.append('%')
                            .append(Character.toUpperCase(Character.forDigit(unsigned >>> 4, 16)))
                            .append(Character.toUpperCase(Character.forDigit(unsigned & 0x0F, 16)));
                }
            }
            offset += Character.charCount(codePoint);
        }
        return normalized.toString();
    }

    private static boolean isUnreserved(int octet) {
        return (octet >= 'a' && octet <= 'z') || (octet >= 'A' && octet <= 'Z')
                || (octet >= '0' && octet <= '9') || octet == '-' || octet == '.'
                || octet == '_' || octet == '~';
    }
}
