package edu.illinois.campusindex.crawl;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/** Conservative robots.txt group selection and Allow/Disallow matching. */
public final class RobotsRules {
    private final List<Rule> rules;
    private final Duration crawlDelay;
    private final boolean denyEverything;

    private RobotsRules(List<Rule> rules, Duration crawlDelay, boolean denyEverything) {
        this.rules = List.copyOf(rules);
        this.crawlDelay = crawlDelay;
        this.denyEverything = denyEverything;
    }

    public static RobotsRules allowAll() {
        return new RobotsRules(List.of(), Duration.ZERO, false);
    }

    public static RobotsRules denyAll() {
        return new RobotsRules(List.of(), Duration.ZERO, true);
    }

    public static RobotsRules parse(String content, String crawlerUserAgent) {
        if (content == null || content.isBlank()) {
            return allowAll();
        }
        String productToken = crawlerUserAgent == null ? "" : crawlerUserAgent
                .split("[\\s/(]", 2)[0].toLowerCase(Locale.ROOT);
        List<Group> groups = parseGroups(content);
        int bestLength = -1;
        List<Group> selected = new ArrayList<>();
        for (Group group : groups) {
            int groupMatch = group.agents.stream()
                    .map(agent -> agent.toLowerCase(Locale.ROOT))
                    .filter(agent -> agent.equals("*") || productToken.equals(agent))
                    .mapToInt(agent -> agent.equals("*") ? 0 : agent.length())
                    .max()
                    .orElse(-1);
            if (groupMatch > bestLength) {
                bestLength = groupMatch;
                selected.clear();
                if (groupMatch >= 0) {
                    selected.add(group);
                }
            } else if (groupMatch >= 0 && groupMatch == bestLength) {
                selected.add(group);
            }
        }
        if (bestLength < 0) {
            return allowAll();
        }

        List<Rule> rules = selected.stream().flatMap(group -> group.rules.stream()).toList();
        Duration delay = selected.stream()
                .map(Group::crawlDelay)
                .filter(java.util.Objects::nonNull)
                .max(Comparator.naturalOrder())
                .orElse(Duration.ZERO);
        boolean excessiveDelay = selected.stream().anyMatch(group -> group.excessiveCrawlDelay);
        return new RobotsRules(rules, delay, excessiveDelay);
    }

    public boolean isAllowed(URI uri) {
        if (denyEverything) {
            return false;
        }
        String target = uri.getRawPath();
        if (target == null || target.isEmpty()) {
            target = "/";
        }
        if (uri.getRawQuery() != null) {
            target += "?" + uri.getRawQuery();
        }
        target = UrlNormalizer.normalizePercentEncoding(target);

        Rule best = null;
        for (Rule rule : rules) {
            if (rule.pattern.matcher(target).find()
                    && (best == null || rule.specificity > best.specificity
                    || (rule.specificity == best.specificity && rule.allow && !best.allow))) {
                best = rule;
            }
        }
        return best == null || best.allow;
    }

    public Duration crawlDelay() {
        return crawlDelay;
    }

    private static List<Group> parseGroups(String content) {
        List<Group> groups = new ArrayList<>();
        Group current = null;
        boolean sawRule = false;
        for (String originalLine : content.replace("\uFEFF", "").split("\\R")) {
            String line = stripComment(originalLine).strip();
            if (line.isEmpty()) {
                continue;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String field = line.substring(0, colon).strip().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).strip();
            if (field.equals("user-agent")) {
                if (current == null || sawRule) {
                    current = new Group();
                    groups.add(current);
                    sawRule = false;
                }
                if (!value.isEmpty()) {
                    current.agents.add(value);
                }
            } else if (current != null && !current.agents.isEmpty()) {
                switch (field) {
                    case "allow" -> {
                        if (!value.isEmpty()) {
                            current.rules.add(Rule.create(value, true));
                        }
                        sawRule = true;
                    }
                    case "disallow" -> {
                        if (!value.isEmpty()) {
                            current.rules.add(Rule.create(value, false));
                        }
                        sawRule = true;
                    }
                    case "crawl-delay" -> {
                        Optional<ParsedDelay> parsedDelay = parseDelay(value);
                        if (parsedDelay.isPresent()) {
                            current.crawlDelay = parsedDelay.get().duration();
                            current.excessiveCrawlDelay |= parsedDelay.get().excessive();
                        }
                        sawRule = true;
                    }
                    default -> {
                        // Sitemap and unknown extension fields do not affect matching.
                    }
                }
            }
        }
        return groups;
    }

    private static Optional<ParsedDelay> parseDelay(String value) {
        try {
            double seconds = Double.parseDouble(value);
            if (!Double.isFinite(seconds) || seconds < 0.0) {
                return Optional.empty();
            }
            if (seconds > 60.0) {
                // Never under-honor a large server-requested delay; skip this origin instead.
                return Optional.of(new ParsedDelay(Duration.ZERO, true));
            }
            return Optional.of(new ParsedDelay(Duration.ofMillis((long) (seconds * 1_000.0)), false));
        } catch (NumberFormatException exception) {
            return Optional.empty();
        }
    }

    private static String stripComment(String line) {
        int comment = line.indexOf('#');
        return comment >= 0 ? line.substring(0, comment) : line;
    }

    private static final class Group {
        private final List<String> agents = new ArrayList<>();
        private final List<Rule> rules = new ArrayList<>();
        private Duration crawlDelay;
        private boolean excessiveCrawlDelay;

        private Duration crawlDelay() {
            return crawlDelay;
        }
    }

    private record ParsedDelay(Duration duration, boolean excessive) {}

    private static final class Rule {
        private final boolean allow;
        private final int specificity;
        private final Pattern pattern;

        private Rule(boolean allow, int specificity, Pattern pattern) {
            this.allow = allow;
            this.specificity = specificity;
            this.pattern = pattern;
        }

        private static Rule create(String source, boolean allow) {
            source = UrlNormalizer.normalizePercentEncoding(source);
            boolean anchoredAtEnd = source.endsWith("$");
            String expression = anchoredAtEnd ? source.substring(0, source.length() - 1) : source;
            StringBuilder regex = new StringBuilder("^");
            int start = 0;
            for (int i = 0; i < expression.length(); i++) {
                if (expression.charAt(i) == '*') {
                    regex.append(Pattern.quote(expression.substring(start, i))).append(".*");
                    start = i + 1;
                }
            }
            regex.append(Pattern.quote(expression.substring(start)));
            if (anchoredAtEnd) {
                regex.append('$');
            }
            int specificity = expression.replace("*", "").getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            return new Rule(allow, specificity, Pattern.compile(regex.toString()));
        }
    }
}
