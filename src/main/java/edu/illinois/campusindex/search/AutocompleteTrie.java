package edu.illinois.campusindex.search;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Prefix trie that caches the most frequent terms below each node. */
final class AutocompleteTrie {
    private static final int CACHED_SUGGESTIONS = 20;
    private static final Comparator<Candidate> BEST_FIRST = Comparator
            .comparingLong(Candidate::frequency).reversed()
            .thenComparing(Candidate::term);

    private final Node root = new Node();

    AutocompleteTrie(Map<String, Long> termFrequencies) {
        termFrequencies.forEach(this::insert);
    }

    List<String> suggest(String prefix, int limit) {
        if (prefix == null || prefix.isEmpty() || limit <= 0) {
            return List.of();
        }
        Node node = root;
        for (int offset = 0; offset < prefix.length();) {
            int codePoint = prefix.codePointAt(offset);
            node = node.children.get(codePoint);
            if (node == null) {
                return List.of();
            }
            offset += Character.charCount(codePoint);
        }
        return node.best.stream().limit(limit).map(Candidate::term).toList();
    }

    private void insert(String term, long frequency) {
        if (term.isEmpty()) {
            return;
        }
        Candidate candidate = new Candidate(term, frequency);
        Node node = root;
        update(node, candidate);
        for (int offset = 0; offset < term.length();) {
            int codePoint = term.codePointAt(offset);
            node = node.children.computeIfAbsent(codePoint, ignored -> new Node());
            update(node, candidate);
            offset += Character.charCount(codePoint);
        }
    }

    private static void update(Node node, Candidate candidate) {
        node.best.add(candidate);
        node.best.sort(BEST_FIRST);
        if (node.best.size() > CACHED_SUGGESTIONS) {
            node.best.remove(node.best.size() - 1);
        }
    }

    private static final class Node {
        private final Map<Integer, Node> children = new HashMap<>();
        private final List<Candidate> best = new ArrayList<>(CACHED_SUGGESTIONS + 1);
    }

    private record Candidate(String term, long frequency) {}
}
