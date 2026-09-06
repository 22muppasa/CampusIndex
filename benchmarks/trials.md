# CampusIndex five-trial benchmark summary

Five fresh Java processes ran the same deterministic workload on 2026-09-06. Trial 1 is published as `latest` because its 1.956 ms loopback HTTP p95 is the median observed p95. Selecting one complete run keeps all published throughput, latency, heap, and environment fields internally consistent.

| Trial | Index build | Documents/s | Core p50 | Core p95 | Core p99 | HTTP p50 | HTTP p95 | HTTP p99 |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **1 (published)** | **1.262 s** | **39,628** | **0.185 ms** | **0.483 ms** | **0.773 ms** | **0.957 ms** | **1.956 ms** | **3.104 ms** |
| 2 | 1.305 s | 38,329 | 0.199 ms | 0.411 ms | 0.592 ms | 0.968 ms | 1.824 ms | 3.109 ms |
| 3 | 1.342 s | 37,257 | 0.186 ms | 0.417 ms | 0.625 ms | 0.950 ms | 1.794 ms | 3.105 ms |
| 4 | 1.362 s | 36,697 | 0.208 ms | 0.440 ms | 0.585 ms | 1.067 ms | 1.997 ms | 2.574 ms |
| 5 | 1.297 s | 38,555 | 0.178 ms | 0.413 ms | 0.622 ms | 1.059 ms | 1.991 ms | 2.640 ms |

Every trial used 50,000 synthetic documents, 80 body tokens per document, 250 warm-up queries, 1,000 measured queries (100 with a deterministic single-deletion typo), top 10 results, seed 42, Java `21.0.12.1+1-LTS`, and a 2 GiB maximum heap. All trials produced the same result checksum, `3452725900169626198`.

These trials measure reproducible synthetic throughput, not a real UIUC crawl or search relevance.
