# Benchmark methodology

## What the default run measures

The benchmark creates a deterministic synthetic campus-like corpus in memory, then measures:

1. Complete `InvertedIndex.build`, including tokenization, postings construction, typo-delete map, and autocomplete trie.
2. Warm in-process top-k ranking after 250 unmeasured queries.
3. Warm sequential top-k requests over the real loopback HTTP API, including request parsing, ranking, snippets, JSON encoding, socket transfer, and client body receipt.

The default workload has 50,000 documents, 80 generated body tokens per document, 1,000 measured two-term queries, top 10 results, and seed 42. Ten percent of queries contain a deterministic single-deletion typo. Percentiles use nearest-rank selection. A result checksum prevents benchmark work from becoming observationally irrelevant.

The generated titles and title weight produce 4,600,000 weighted indexed terms. Unique numeric title identifiers deliberately enlarge the vocabulary to roughly 52,000 entries.

## What it does not measure

- Crawl throughput or remote-server performance.
- Search quality, relevance judgments, precision, recall, or NDCG.
- Cold JVM startup, cold index loading, concurrent saturation, or tail latency under load.
- Disk snapshot write/load speed.
- Real UIUC page sizes, vocabulary, link graph, or query distribution.
- Internet latency. “Loopback HTTP” is local-machine transport only.

## Reproduce

```text
java --add-modules jdk.httpserver -Xms512m -Xmx2g \
  -jar build/campusindex.jar benchmark \
  --documents 50000 --tokens 80 --warmup 250 --queries 1000 \
  --top-k 10 --seed 42 --out benchmarks/latest.json
```

Run on an otherwise idle machine. Keep the workload, JDK, JVM flags, power profile, and hardware description when comparing commits. Run at least five fresh JVM processes and report a stated selection or aggregation rule for formal performance claims. The checked-in report is the complete run with the median loopback HTTP p95 from five fresh-JVM trials; [the five-trial table](../benchmarks/trials.md) preserves that selection context. It is still an engineering benchmark, not a statistically rigorous publication.

For a real deployment claim, additionally create a frozen, permitted real corpus; publish its document/token/vocabulary counts and hash; build a representative query set; benchmark concurrent HTTP traffic from another process; and report p50/p95/p99 plus error rate at a stated request rate.

## Reading `latest.json`

- `dataset.kind`: always `synthetic` for this built-in generator.
- `workload`: exact inputs and typo share.
- `corpus`: actual counts produced by analysis.
- `indexing`: duration, document/term throughput, and approximate used heap.
- `search`: warm in-process latency distribution.
- `loopbackHttp`: warm round-trip latency distribution and total response bytes received across both HTTP warm-up and measured requests.
- `environment`: JVM, OS, architecture, processors, and maximum heap.

The paired Markdown report is generated from the same in-memory result object, preventing manual transcription drift.
