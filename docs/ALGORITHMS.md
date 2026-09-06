# Algorithms and complexity

## Analysis

The same `Tokenizer` analyzes titles, bodies, and queries:

1. Unicode NFKC normalization combines equivalent compatibility forms.
2. `Locale.ROOT` lowercasing avoids locale-specific behavior.
3. A Unicode letter/number expression extracts tokens and retains internal apostrophes.
4. Tokens longer than 64 Unicode code points are rejected as a defensive bound.

No stop-word removal or stemming is hidden from the user. A query term therefore has exactly the same representation as a document term.

## Inverted index

Index construction assigns each document a dense integer ID. A temporary hash map counts term frequency within that document, then appends one `(documentId, termFrequency)` posting per distinct term. Processing documents in ID order makes every postings list sorted without a later sort.

Title occurrences have weight 3. Body occurrences have weight 1. The weighted values contribute to both `tf` and document length, so title boosting stays inside the documented BM25 model instead of becoming an unexplained post-ranking bonus.

For `T` analyzed tokens and `P` distinct document-term pairs:

- Build time: expected `O(T)` hash-map work.
- Posting storage: `O(P)`.
- Document metadata and lengths: `O(N)`.

The persisted format delta-encodes sorted document IDs logically (each delta and frequency is a 32-bit integer). The current in-memory representation favors readable Java code; an obvious next optimization is packing each postings list into primitive arrays.

## BM25 ranking

For term `t` and document `d`, CampusIndex computes:

```text
idf(t) = ln(1 + (N - df(t) + 0.5) / (df(t) + 0.5))

score(t,d) = idf(t) ×
             tf(t,d) × (k1 + 1)
             ─────────────────────────────────────────────
             tf(t,d) + k1 × (1 - b + b × dl(d) / avgdl)
```

The default parameters are `k1 = 1.2` and `b = 0.75`. Repeated query terms multiply that term's contribution. Documents match with OR semantics: any known analyzed term can create a candidate.

Search walks only the postings lists for query terms. Each worker owns primitive score, generation, and touched-ID arrays. A generation marker avoids clearing the entire `N`-document score vector after every query. A size-`k` min-heap retains the best documents, so query work is:

```text
O(sum of visited postings + M log k)
```

where `M` is the number of distinct documents touched. Final ties use ascending document ID, making results reproducible.

## Typo correction

At snapshot construction, every vocabulary term of at most 32 code points contributes all strings obtainable by deleting zero, one, or two code points. An unknown query token generates the same delete set and retrieves a small candidate pool. Candidates are verified with bounded optimal-string-alignment Damerau–Levenshtein distance, which treats an adjacent transposition as one edit.

Candidates sort by:

1. Smallest edit distance.
2. Highest weighted collection frequency.
3. Lexicographically smallest term.

Known terms are never changed. Unknown terms with no candidate within distance 2 are left untouched. The response explicitly returns an applied correction; the UI also links back to the literal original query.

## Autocomplete

Every vocabulary code point is inserted into a trie. Each node caches its 16 most frequent descendant terms, ordered by frequency and then lexicographically. Prefix lookup costs `O(L + k)`, where `L` is prefix length; API responses cap `k` at 8. For multiword input, only the final token is completed and the preceding text is preserved.

## Snapshot integrity

The binary file starts with the `CIDX` magic value and format version, followed by BM25 parameters, document data, weighted lengths, lexicographically ordered terms, collection frequencies, and delta-encoded postings. Load-time validation rejects:

- Unknown versions or magic values.
- Negative or excessive counts and string sizes.
- Invalid UTF-8-length framing or truncation.
- Unsorted terms or postings and out-of-range IDs.
- Inconsistent total document length.
- Trailing data.
- A missing or mismatched mandatory embedded SHA-256 digest.

The full payload and its digest form one file. Each save uses a uniquely named sibling temporary file and atomically replaces the target where the filesystem supports atomic moves, so readers see either the prior complete generation or the new complete generation.
