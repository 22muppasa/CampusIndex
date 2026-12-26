# CampusIndex

A Java 21 search engine built without application dependencies. In the **18-page offline demo**, a misspelled query still finds the University Library.

![CampusIndex correcting libary to library in the bundled offline corpus](docs/libary.png)

[Exact query](docs/library.png) · [Prefix suggestions](docs/comp.png) · [Run locally](#quick-start) · [Benchmark data](benchmarks/latest.md)

**Search path** · Allowed hosts → tokenizer → inverted index + prefix trie → checksummed snapshot → BM25 search over HTTP.

**Measured separately** · 1.956 ms p95 for warm loopback HTTP queries on 50,000 synthetic documents. The selected JVM trial used 250 warm-ups and 1,000 measured queries. This measures local latency only. Relevance and campus crawl coverage require separate evaluations.

This is an independent student project. It is not affiliated with or endorsed by the University of Illinois Urbana-Champaign.

[Ranking evaluation](benchmarks/relevance.md) · Typo correction raised MRR@5 from 0.688 to 0.875 on 24 hand-written queries. All three remaining misses are listed alongside the successful cases.

## What is implemented

- Sequential breadth-first crawler with strict domain boundaries, manual redirect validation, per-origin pacing, HTML/size limits, content deduplication, and current `robots.txt`, `X-Robots-Tag`, `noindex`, and `nofollow` enforcement.
- Shared Unicode NFKC tokenizer used at index and query time.
- Immutable in-memory inverted index with sorted postings lists and weighted title terms.
- Robertson–Sparck Jones BM25 IDF and BM25 length normalization (`k1 = 1.2`, `b = 0.75` by default).
- SymSpell-style deletion index plus bounded Damerau–Levenshtein verification for typo correction.
- Prefix trie that caches high-frequency completions.
- Versioned binary snapshots written atomically with mandatory embedded SHA-256 validation on load.
- Read-only HTTP API and responsive frontend, built only with JDK APIs, HTML, CSS, and JavaScript.
- Deterministic 50,000-document synthetic benchmark covering index build, warm core search, and loopback HTTP latency.
- Fourteen dependency-free unit/integration suites covering algorithms, storage corruption, crawler policy behavior, stalled response bodies, and live API responses.

## Quick start

Prerequisite: a Java 21 JDK. No Maven, Gradle, Node, database, or third-party Java library is required.

### Windows PowerShell

```powershell
.\scripts\build.ps1
.\scripts\run.ps1
```

### macOS or Linux

```sh
chmod +x scripts/build.sh scripts/run.sh
./scripts/build.sh
./scripts/run.sh
```

Open [http://127.0.0.1:8080](http://127.0.0.1:8080). If `data/campus.cidx` does not exist, the app intentionally uses an 18-page hand-authored offline demo index. The UI identifies that source and never presents demo counts as crawl results.

## Build a live index

Read [the crawling guide](docs/CRAWLING.md) before doing this. Replace the example contact address with a real monitored address.

```powershell
.\scripts\run.ps1 crawl `
  --seeds config/seeds.txt `
  --out data/corpus.jsonl `
  --max-docs 100 `
  --delay-ms 1500 `
  --user-agent "CampusIndexBot/1.0 (+mailto:you@example.com)"

.\scripts\run.ps1 index `
  --corpus data/corpus.jsonl `
  --out data/campus.cidx

.\scripts\run.ps1 serve `
  --index data/campus.cidx `
  --port 8080
```

By default, each seed host is an exact allowlist entry. Cross-subdomain discovery is rejected. After reviewing every relevant host policy, `--allowed-domain illinois.edu` can deliberately widen that boundary; document that decision before using it.

## Commands

| Command | Purpose | Important defaults |
|---|---|---|
| `crawl` | Write a UTF-8 JSONL corpus | 100 documents, 1,000 requests, 1 s/origin, HTML only, no query strings |
| `index` | Build an embedded-checksum `.cidx` snapshot | BM25 `k1=1.2`, `b=0.75` |
| `demo-index` | Persist the bundled demo corpus | `data/demo.cidx` |
| `serve` | Serve the API and UI | `127.0.0.1:8080`; offline demo if no default index exists |
| `benchmark` | Run the reproducible synthetic workload | 50,000 docs, 250 warm-ups, 1,000 measured top-10 queries |

Run `java --add-modules jdk.httpserver -jar build/campusindex.jar --help` for examples and crawl-safety defaults.

## Verified benchmark

The checked-in [benchmark report](benchmarks/latest.md) was generated from this exact build on 2026-09-06. It is the complete run whose loopback HTTP p95 was the median of [five fresh-JVM trials](benchmarks/trials.md):

| Workload/result | Measurement |
|---|---:|
| Synthetic documents | 50,000 |
| Indexed weighted terms | 4,600,000 |
| Index build | 1.262 s |
| Index throughput | 39,628 docs/s |
| Core top-10 search p50 / p95 / p99 | 0.185 / 0.483 / 0.773 ms |
| Loopback HTTP top-10 p50 / p95 / p99 | 0.957 / 1.956 / 3.104 ms |

These are warm, single-client measurements on Java `21.0.12.1+1-LTS`, Windows 11, 16 logical processors, and a 2 GiB maximum heap. The corpus is deterministic and synthetic, not a 50,000-page UIUC crawl, and the benchmark is not a relevance evaluation. Re-run it on deployment hardware and on the real corpus before putting numbers on a résumé.

```powershell
.\scripts\run.ps1 benchmark `
  --documents 50000 `
  --tokens 80 `
  --warmup 250 `
  --queries 1000 `
  --top-k 10 `
  --seed 42 `
  --out benchmarks/latest.json
```

An accurate résumé bullet for the checked-in run would be:

> Built a dependency-free Java search engine with a custom inverted index, BM25 ranking, typo correction, and autocomplete; indexed a 50,000-document synthetic workload at 39.6K docs/s and served top-10 queries at 2.0 ms p95 over loopback HTTP.

Keep “synthetic” in the bullet until a crawl has actually produced 50,000 permitted documents.

## Architecture

```text
seed URLs
   │
   ▼
policy gate ── robots.txt + allowlist + pacing + response limits
   │
   ▼
HTML extractor ── title + visible text + links + meta directives
   │
   ▼
JSONL corpus ──► tokenizer ──► inverted index ──► checksummed snapshot
                                                │
                                      ┌─────────┴─────────┐
                                      ▼                   ▼
                                BM25 retrieval       trie / typo map
                                      │                   │
                                      └─────────┬─────────┘
                                                ▼
                                       JSON API + web UI
```

The crawler and index builder are offline commands. The server loads one immutable snapshot before binding its socket, so users never observe a partially built index. A bounded set of platform workers reuses per-thread primitive score buffers; query evaluation clears only document IDs touched by the query.

More detail:

- [Algorithms and complexity](docs/ALGORITHMS.md)
- [Architecture and trust boundaries](docs/ARCHITECTURE.md)
- [API contract](docs/API.md)
- [Crawling policy and live host audit](docs/CRAWLING.md)
- [Benchmark methodology](docs/BENCHMARKING.md)
- [Final verification record](docs/VERIFICATION.md)

## API examples

```text
GET /api/search?q=academic%20calendar&page=1&limit=10
GET /api/suggest?q=acad&limit=8
GET /api/stats
GET /api/health
```

All endpoints are read-only. Search accepts up to 200 characters, page sizes up to 20, and at most 50 result pages. Responses include restrictive content security, referrer, framing, MIME-sniffing, and browser-permission headers.

## Test and release checks

`scripts/build.ps1` and `scripts/build.sh` compile main and test sources with all Java lint warnings treated as errors, run all suites, copy static resources, and create `build/campusindex.jar`. Covered cases include:

- Unicode normalization and token boundaries.
- Ranking order, title weight, ties, top-k limits, spelling transpositions, and suggestions.
- JSON/JSONL escaping, binary round trips, mandatory checksum corruption detection, deep immutability, and cross-table validation.
- `robots.txt` group precedence, wildcard rules, percent-encoded-path equivalence, URL host boundaries, `noindex`, and `nofollow`.
- A real local HTTP crawl proving blocked paths are never requested, query variants deduplicate, cross-domain redirects are rejected, and the hard network-request budget is not exceeded.
- Deterministic servers that flush partial page and `robots.txt` bodies and then stall, proving the complete-body deadline stops both cases and that an unavailable robots policy fails closed.
- API search/correction, validation, static resources, and security headers.

## Deliberate limits

- HTML only. PDF, Office, JavaScript-rendered, and authenticated content are not fetched.
- One-machine, in-memory retrieval. The binary snapshot still stores document text for snippets.
- No stemming, phrases, fielded-query syntax, link analysis, learning-to-rank, or distributed sharding.
- The crawler is intentionally sequential. Safety and auditability take priority over crawl speed.
- `robots.txt` compliance is necessary but is not legal permission by itself. Site terms, copyright, privacy, and administrator instructions still govern a crawl.

## License

The source code is MIT licensed; see [LICENSE](LICENSE). That license does not apply to third-party pages or to any corpus you create. Crawled content remains subject to its source's terms and rights.
