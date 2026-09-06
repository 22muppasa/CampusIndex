package edu.illinois.campusindex.search;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** SymSpell-style deletion dictionary with bounded Damerau-Levenshtein verification. */
final class SpellCorrector {
    private static final int MAX_DISTANCE = 2;
    private static final int MAX_INDEXED_CODE_POINTS = 32;

    private final Map<String, List<String>> deleteIndex = new HashMap<>();
    private final Map<String, Long> frequencies;

    SpellCorrector(Map<String, Long> frequencies) {
        this.frequencies = Map.copyOf(frequencies);
        for (String term : frequencies.keySet()) {
            int length = term.codePointCount(0, term.length());
            if (length >= 4 && length <= MAX_INDEXED_CODE_POINTS && isAlphabeticTerm(term)) {
                int indexedDistance = length <= 5 ? 1 : MAX_DISTANCE;
                for (String deletion : deletions(term, indexedDistance)) {
                    deleteIndex.computeIfAbsent(deletion, ignored -> new ArrayList<>()).add(term);
                }
            }
        }
    }

    String correct(String token) {
        if (token == null || token.isEmpty() || frequencies.containsKey(token)
                || token.codePointCount(0, token.length()) > MAX_INDEXED_CODE_POINTS) {
            return token;
        }
        int tokenLength = token.codePointCount(0, token.length());
        if (tokenLength < 4 || !isAlphabeticTerm(token)) {
            return token;
        }
        int acceptedDistance = tokenLength <= 5 ? 1 : MAX_DISTANCE;

        Set<String> candidates = new HashSet<>();
        for (String deletion : deletions(token, MAX_DISTANCE)) {
            List<String> matches = deleteIndex.get(deletion);
            if (matches != null) {
                candidates.addAll(matches);
            }
        }

        return candidates.stream()
                .map(candidate -> new ScoredCandidate(
                        candidate,
                        boundedDamerauLevenshtein(token, candidate, MAX_DISTANCE),
                        frequencies.getOrDefault(candidate, 0L)))
                .filter(candidate -> candidate.distance() <= acceptedDistance)
                .min(Comparator.comparingInt(ScoredCandidate::distance)
                        .thenComparing(Comparator.comparingLong(ScoredCandidate::frequency).reversed())
                        .thenComparing(ScoredCandidate::term))
                .map(ScoredCandidate::term)
                .orElse(token);
    }

    static int boundedDamerauLevenshtein(String left, String right, int maximum) {
        int[] a = left.codePoints().toArray();
        int[] b = right.codePoints().toArray();
        if (Math.abs(a.length - b.length) > maximum) {
            return maximum + 1;
        }

        int[] previousPrevious = null;
        int[] previous = new int[b.length + 1];
        int[] current = new int[b.length + 1];
        for (int j = 0; j <= b.length; j++) {
            previous[j] = j;
        }

        for (int i = 1; i <= a.length; i++) {
            current[0] = i;
            int rowMinimum = current[0];
            for (int j = 1; j <= b.length; j++) {
                int substitutionCost = a[i - 1] == b[j - 1] ? 0 : 1;
                int value = Math.min(
                        Math.min(current[j - 1] + 1, previous[j] + 1),
                        previous[j - 1] + substitutionCost);
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    value = Math.min(value, previousPrevious[j - 2] + 1);
                }
                current[j] = value;
                rowMinimum = Math.min(rowMinimum, value);
            }
            if (rowMinimum > maximum) {
                return maximum + 1;
            }
            int[] swap = previousPrevious;
            previousPrevious = previous;
            previous = current;
            current = swap == null ? new int[b.length + 1] : swap;
        }
        return previous[b.length];
    }

    private static Set<String> deletions(String term, int maximumDistance) {
        Set<String> result = new HashSet<>();
        result.add(term);
        ArrayDeque<Deletion> queue = new ArrayDeque<>();
        queue.add(new Deletion(term, 0));
        while (!queue.isEmpty()) {
            Deletion current = queue.removeFirst();
            if (current.distance() == maximumDistance) {
                continue;
            }
            int[] points = current.value().codePoints().toArray();
            for (int i = 0; i < points.length; i++) {
                String deletion = without(points, i);
                if (result.add(deletion)) {
                    queue.addLast(new Deletion(deletion, current.distance() + 1));
                }
            }
        }
        return result;
    }

    private static String without(int[] points, int skipped) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < points.length; i++) {
            if (i != skipped) {
                builder.appendCodePoint(points[i]);
            }
        }
        return builder.toString();
    }

    private static boolean isAlphabeticTerm(String term) {
        return term.codePoints().allMatch(codePoint -> Character.isLetter(codePoint) || codePoint == '\'');
    }

    private record Deletion(String value, int distance) {}
    private record ScoredCandidate(String term, int distance, long frequency) {}
}
