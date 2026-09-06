package edu.illinois.campusindex.search;

import edu.illinois.campusindex.model.Document;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/** Immutable inverted index with BM25 retrieval, typo correction, and autocomplete. */
public final class InvertedIndex {
    public static final double DEFAULT_K1 = 1.2;
    public static final double DEFAULT_B = 0.75;
    public static final int TITLE_TOKEN_WEIGHT = 3;

    private final List<Document> documents;
    private final int[] documentLengths;
    private final Map<String, List<Posting>> postings;
    private final Map<String, Long> collectionFrequencies;
    private final long totalTerms;
    private final double averageDocumentLength;
    private final double k1;
    private final double b;
    private final Tokenizer tokenizer;
    private final SpellCorrector spellCorrector;
    private final AutocompleteTrie autocompleteTrie;
    private final ThreadLocal<SearchScratch> scratch;

    private InvertedIndex(
            List<Document> documents,
            int[] documentLengths,
            Map<String, List<Posting>> postings,
            Map<String, Long> collectionFrequencies,
            long totalTerms,
            double k1,
            double b) {
        this.documents = List.copyOf(documents);
        this.documentLengths = documentLengths.clone();
        Map<String, List<Posting>> copiedPostings = new HashMap<>(postings.size());
        postings.forEach((term, list) -> copiedPostings.put(term, List.copyOf(list)));
        this.postings = Map.copyOf(copiedPostings);
        this.collectionFrequencies = Map.copyOf(collectionFrequencies);
        this.totalTerms = totalTerms;
        this.averageDocumentLength = documents.isEmpty() ? 0.0 : (double) totalTerms / documents.size();
        this.k1 = k1;
        this.b = b;
        this.tokenizer = new Tokenizer();
        validate();
        this.spellCorrector = new SpellCorrector(this.collectionFrequencies);
        this.autocompleteTrie = new AutocompleteTrie(this.collectionFrequencies);
        this.scratch = ThreadLocal.withInitial(() -> new SearchScratch(this.documents.size()));
    }

    public static InvertedIndex build(List<Document> documents) {
        return build(documents, DEFAULT_K1, DEFAULT_B);
    }

    public static InvertedIndex build(List<Document> documents, double k1, double b) {
        if (documents == null) {
            throw new IllegalArgumentException("documents cannot be null");
        }
        if (!(k1 > 0.0) || b < 0.0 || b > 1.0) {
            throw new IllegalArgumentException("BM25 requires k1 > 0 and 0 <= b <= 1");
        }

        Tokenizer tokenizer = new Tokenizer();
        List<Document> copiedDocuments = List.copyOf(documents);
        int[] lengths = new int[copiedDocuments.size()];
        Map<String, List<Posting>> postings = new HashMap<>();
        Map<String, Long> frequencies = new HashMap<>();
        long totalTerms = 0L;

        for (int documentId = 0; documentId < copiedDocuments.size(); documentId++) {
            Document document = copiedDocuments.get(documentId);
            Map<String, Integer> termFrequencies = new HashMap<>();
            List<String> bodyTokens = tokenizer.tokenize(document.text());
            List<String> titleTokens = tokenizer.tokenize(document.title());
            for (String term : bodyTokens) {
                termFrequencies.merge(term, 1, Integer::sum);
                frequencies.merge(term, 1L, Long::sum);
                lengths[documentId]++;
            }
            for (String term : titleTokens) {
                termFrequencies.merge(term, TITLE_TOKEN_WEIGHT, Integer::sum);
                frequencies.merge(term, (long) TITLE_TOKEN_WEIGHT, Long::sum);
                lengths[documentId] += TITLE_TOKEN_WEIGHT;
            }
            totalTerms += lengths[documentId];
            int currentDocumentId = documentId;
            termFrequencies.forEach((term, frequency) -> postings
                    .computeIfAbsent(term, ignored -> new ArrayList<>())
                    .add(new Posting(currentDocumentId, frequency)));
        }

        Map<String, List<Posting>> immutablePostings = new HashMap<>(postings.size());
        postings.forEach((term, list) -> immutablePostings.put(term, List.copyOf(list)));
        return new InvertedIndex(
                copiedDocuments, lengths, immutablePostings, frequencies, totalTerms, k1, b);
    }

    public SearchResponse search(String rawQuery, int limit) {
        return search(rawQuery, limit, true);
    }

    public SearchResponse search(String rawQuery, int limit, boolean correctTypos) {
        return searchPage(rawQuery, 0, limit, correctTypos);
    }

    public SearchResponse searchPage(String rawQuery, int offset, int limit, boolean correctTypos) {
        if (offset < 0 || limit < 1 || offset > 999 || limit > 1_000 - offset) {
            throw new IllegalArgumentException("offset and limit must select within the first 1,000 results");
        }
        int rankingLimit = offset + limit;
        List<String> originalTokens = tokenizer.tokenize(rawQuery);
        if (originalTokens.isEmpty() || documents.isEmpty()) {
            return new SearchResponse(rawQuery == null ? "" : rawQuery, null, 0, List.of());
        }

        List<String> correctedTokens = new ArrayList<>(originalTokens.size());
        boolean changed = false;
        for (String token : originalTokens) {
            String corrected = !correctTypos || postings.containsKey(token)
                    ? token : spellCorrector.correct(token);
            correctedTokens.add(corrected);
            changed |= !corrected.equals(token);
        }
        String correctedQuery = changed ? String.join(" ", correctedTokens) : null;

        Map<String, Integer> queryTermFrequencies = new LinkedHashMap<>();
        for (String token : correctedTokens) {
            if (postings.containsKey(token)) {
                queryTermFrequencies.merge(token, 1, Integer::sum);
            }
        }
        if (queryTermFrequencies.isEmpty()) {
            return new SearchResponse(rawQuery, correctedQuery, 0, List.of());
        }

        SearchScratch workspace = scratch.get();
        workspace.begin();
        int documentCount = documents.size();
        for (Map.Entry<String, Integer> queryTerm : queryTermFrequencies.entrySet()) {
            List<Posting> termPostings = postings.get(queryTerm.getKey());
            int documentFrequency = termPostings.size();
            double inverseDocumentFrequency = Math.log(
                    1.0 + (documentCount - documentFrequency + 0.5) / (documentFrequency + 0.5));
            int queryFrequency = queryTerm.getValue();
            for (Posting posting : termPostings) {
                int documentId = posting.documentId();
                workspace.touch(documentId);
                double lengthNormalization = k1 * (1.0 - b
                        + b * documentLengths[documentId] / averageDocumentLength);
                double termScore = inverseDocumentFrequency
                        * (posting.termFrequency() * (k1 + 1.0))
                        / (posting.termFrequency() + lengthNormalization);
                workspace.scores[documentId] += termScore * queryFrequency;
            }
        }

        Comparator<ScoredDocument> worstFirst = Comparator
                .comparingDouble(ScoredDocument::score)
                .thenComparing(Comparator.comparingInt(ScoredDocument::documentId).reversed());
        PriorityQueue<ScoredDocument> top = new PriorityQueue<>(rankingLimit, worstFirst);
        for (int i = 0; i < workspace.touchedCount; i++) {
            int documentId = workspace.touched[i];
            ScoredDocument candidate = new ScoredDocument(documentId, workspace.scores[documentId]);
            if (top.size() < rankingLimit) {
                top.add(candidate);
            } else if (isBetter(candidate, top.peek())) {
                top.poll();
                top.add(candidate);
            }
        }

        List<ScoredDocument> ordered = new ArrayList<>(top);
        ordered.sort(Comparator.comparingDouble(ScoredDocument::score).reversed()
                .thenComparingInt(ScoredDocument::documentId));
        Set<String> snippetTerms = new LinkedHashSet<>(correctedTokens);
        int resultStart = Math.min(offset, ordered.size());
        int resultEnd = Math.min(resultStart + limit, ordered.size());
        List<SearchHit> hits = ordered.subList(resultStart, resultEnd).stream()
                .map(item -> {
                    Document document = documents.get(item.documentId());
                    return new SearchHit(
                            item.documentId(),
                            item.score(),
                            document,
                            snippet(document.text(), snippetTerms));
                })
                .toList();
        return new SearchResponse(rawQuery, correctedQuery, workspace.touchedCount, hits);
    }

    public List<String> suggest(String rawQuery, int limit) {
        if (limit < 1 || limit > 20 || rawQuery == null) {
            return List.of();
        }
        String prefix = tokenizer.normalizePrefix(rawQuery);
        if (prefix.isEmpty()) {
            return List.of();
        }
        int tokenStart = rawQuery.length();
        int finalCodePoint = rawQuery.codePointBefore(tokenStart);
        if (!Character.isLetterOrDigit(finalCodePoint) && finalCodePoint != '\'' && finalCodePoint != '’') {
            return List.of();
        }
        while (tokenStart > 0) {
            int codePoint = rawQuery.codePointBefore(tokenStart);
            if (!Character.isLetterOrDigit(codePoint) && codePoint != '\'' && codePoint != '’') {
                break;
            }
            tokenStart -= Character.charCount(codePoint);
        }
        String leading = rawQuery.substring(0, tokenStart);
        return autocompleteTrie.suggest(prefix, limit).stream()
                .map(term -> leading + term)
                .toList();
    }

    public Stats stats() {
        return new Stats(
                documents.size(), postings.size(), totalTerms, averageDocumentLength, k1, b);
    }

    public List<Document> documents() {
        return documents;
    }

    public int[] documentLengths() {
        return documentLengths.clone();
    }

    public Map<String, List<Posting>> postings() {
        return postings;
    }

    public Map<String, Long> collectionFrequencies() {
        return collectionFrequencies;
    }

    public static InvertedIndex restore(
            List<Document> documents,
            int[] documentLengths,
            Map<String, List<Posting>> postings,
            Map<String, Long> collectionFrequencies,
            long totalTerms,
            double k1,
            double b) {
        return new InvertedIndex(
                documents, documentLengths, postings, collectionFrequencies, totalTerms, k1, b);
    }

    private static boolean isBetter(ScoredDocument candidate, ScoredDocument currentWorst) {
        return candidate.score() > currentWorst.score()
                || (Double.compare(candidate.score(), currentWorst.score()) == 0
                && candidate.documentId() < currentWorst.documentId());
    }

    private static String snippet(String text, Set<String> terms) {
        String compact = text.replaceAll("\\s+", " ").strip();
        if (compact.isEmpty()) {
            return "";
        }
        String lower = compact.toLowerCase(java.util.Locale.ROOT);
        int firstMatch = Integer.MAX_VALUE;
        for (String term : terms) {
            int found = lower.indexOf(term.toLowerCase(java.util.Locale.ROOT));
            if (found >= 0) {
                firstMatch = Math.min(firstMatch, found);
            }
        }
        int center = firstMatch == Integer.MAX_VALUE ? 0 : firstMatch;
        int start = Math.max(0, center - 80);
        int end = Math.min(compact.length(), start + 240);
        if (start > 0) {
            int boundary = compact.indexOf(' ', start);
            start = boundary >= 0 && boundary < end ? boundary + 1 : start;
        }
        if (end < compact.length()) {
            int boundary = compact.lastIndexOf(' ', end);
            end = boundary > start ? boundary : end;
        }
        return (start > 0 ? "…" : "") + compact.substring(start, end)
                + (end < compact.length() ? "…" : "");
    }

    private void validate() {
        if (!(k1 > 0.0) || !Double.isFinite(k1) || b < 0.0 || b > 1.0 || !Double.isFinite(b)) {
            throw new IllegalArgumentException("Stored BM25 parameters are invalid");
        }
        if (totalTerms < 0) {
            throw new IllegalArgumentException("Stored total term count is negative");
        }
        if (documentLengths.length != documents.size()) {
            throw new IllegalArgumentException("Document length table is inconsistent");
        }
        long sum = Arrays.stream(documentLengths).asLongStream().sum();
        if (sum != totalTerms) {
            throw new IllegalArgumentException("Stored total term count is inconsistent");
        }
        if (!postings.keySet().equals(collectionFrequencies.keySet())) {
            throw new IllegalArgumentException("Postings and collection-frequency vocabularies differ");
        }
        long[] termCountsByDocument = new long[documents.size()];
        long postingTermCount = 0L;
        for (Map.Entry<String, List<Posting>> entry : postings.entrySet()) {
            if (entry.getKey().isEmpty() || entry.getValue().isEmpty()) {
                throw new IllegalArgumentException("Empty index term");
            }
            int previous = -1;
            long collectionFrequency = 0L;
            for (Posting posting : entry.getValue()) {
                if (posting.documentId() <= previous || posting.documentId() >= documents.size()) {
                    throw new IllegalArgumentException("Unsorted or invalid postings list for " + entry.getKey());
                }
                previous = posting.documentId();
                collectionFrequency = Math.addExact(collectionFrequency, posting.termFrequency());
                postingTermCount = Math.addExact(postingTermCount, posting.termFrequency());
                termCountsByDocument[posting.documentId()] = Math.addExact(
                        termCountsByDocument[posting.documentId()], posting.termFrequency());
            }
            if (collectionFrequency != collectionFrequencies.get(entry.getKey())) {
                throw new IllegalArgumentException("Collection frequency is inconsistent for " + entry.getKey());
            }
        }
        if (postingTermCount != totalTerms) {
            throw new IllegalArgumentException("Posting frequencies do not equal the stored total term count");
        }
        for (int documentId = 0; documentId < documents.size(); documentId++) {
            if (documentLengths[documentId] < 0
                    || termCountsByDocument[documentId] != documentLengths[documentId]) {
                throw new IllegalArgumentException("Stored length is inconsistent for document " + documentId);
            }
        }
    }

    public record SearchHit(int documentId, double score, Document document, String snippet) {}
    public record SearchResponse(String query, String correctedQuery, int totalHits, List<SearchHit> hits) {}
    public record Stats(
            int documentCount,
            int vocabularySize,
            long totalTerms,
            double averageDocumentLength,
            double k1,
            double b) {}

    private record ScoredDocument(int documentId, double score) {}

    private static final class SearchScratch {
        private final double[] scores;
        private final int[] seenGeneration;
        private final int[] touched;
        private int generation = 1;
        private int touchedCount;

        private SearchScratch(int documentCount) {
            scores = new double[documentCount];
            seenGeneration = new int[documentCount];
            touched = new int[documentCount];
        }

        private void begin() {
            touchedCount = 0;
            generation++;
            if (generation == Integer.MAX_VALUE) {
                Arrays.fill(seenGeneration, 0);
                generation = 1;
            }
        }

        private void touch(int documentId) {
            if (seenGeneration[documentId] != generation) {
                seenGeneration[documentId] = generation;
                scores[documentId] = 0.0;
                touched[touchedCount++] = documentId;
            }
        }
    }
}
