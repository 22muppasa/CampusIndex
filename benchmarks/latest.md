# CampusIndex benchmark

Generated: 2026-09-06T17:48:10.448288300Z

> This is a deterministic **synthetic throughput benchmark**, not a UIUC crawl and not a relevance evaluation. Core timings are warm and in-process; loopback HTTP timings separately include local request parsing, JSON encoding, and socket transfer.

## Workload

| Metric | Value |
|---|---:|
| Documents | 50,000 |
| Tokens per document | 80 |
| Warm-up queries | 250 |
| Measured queries | 1,000 |
| Results requested | 10 |
| Typo-bearing measured queries | 100 (10.0%) |
| Random seed | 42 |

## Results

| Metric | Value |
|---|---:|
| Index build time | 1,261.75 ms |
| Indexing throughput | 39,628 documents/s |
| Indexed-term throughput | 3,645,742 terms/s |
| Search p50 | 0.185 ms |
| Search p95 | 0.483 ms |
| Search p99 | 0.773 ms |
| Search mean | 0.234 ms |
| Search maximum | 6.299 ms |
| Loopback HTTP p50 | 0.957 ms |
| Loopback HTTP p95 | 1.956 ms |
| Loopback HTTP p99 | 3.104 ms |
| Approx. used heap after build | 355.0 MiB |

## Environment

`21.0.12.1+1-LTS, 16 logical processors, Windows 11 10.0 (amd64)`

This is trial 1, selected because its loopback HTTP p95 is the median of five fresh-JVM trials. See [the trial summary](trials.md). Re-run before quoting these numbers in a résumé; results vary with hardware, JVM, heap size, corpus, and query distribution.
