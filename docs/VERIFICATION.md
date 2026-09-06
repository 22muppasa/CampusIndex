# Verification record

This record documents the final release checks performed on 2026-09-06. It is evidence for this build, not a claim that arbitrary future deployments or source changes are defect-free.

## Automated correctness

- Java 21 main and test sources compiled with `-Xlint:all -Werror`.
- All 14 dependency-free suites passed on Windows and in a Temurin Java 21 Linux container.
- The Linux build also passed with the project mounted at `/tmp/Campus Index`, exercising a checkout path containing a space.
- The JavaScript frontend passed Node's syntax checker.
- PowerShell and POSIX launchers returned a nonzero process status for an invalid command.
- The JAR contains `META-INF/LICENSE`; the runtime image contains `/app/LICENSE` and runs as numeric user `10001`.

The test suites cover tokenizer normalization, BM25 ordering and ties, top-k behavior, correction, autocomplete, JSON/JSONL, checksummed binary snapshots, deep restore validation, robots rules, URL boundaries, HTML directives, crawler policies, complete-body timeouts, API validation, static resources, and security headers.

## Live crawl smoke check

A deliberately small run used the six audited starter hosts, a one-second per-origin minimum delay, a 20-second complete-response deadline, a six-document cap, and a 30-request cap. The crawler fetched each origin's current `robots.txt` before its page.

| Outcome | Count |
|---|---:|
| Indexed | 6 |
| Fetched pages | 6 |
| Total requests, including robots and redirects | 13 |
| Robots blocked / unavailable | 0 / 0 |
| Noindex / duplicate / empty / oversized | 0 / 0 / 0 / 0 |
| Rejected / failed | 0 / 0 |
| URLs discovered before the document cap | 549 |

The six URLs were the Illinois home page, catalog, registrar academic calendars, undergraduate admissions, University Library, and Siebel School home page. Only URL, title, and extracted-text length were reviewed after the run. The temporary page corpus is intentionally excluded from this project and release archive.

## Performance

Five fresh Java processes ran the deterministic 50,000-document workload. The published report is the complete run whose loopback HTTP p95 was the median of the five trials. See [the result](../benchmarks/latest.md), [all five trials](../benchmarks/trials.md), and [the methodology](BENCHMARKING.md).

## Interface and runtime

The final container was exercised through its health, statistics, search, literal-search, correction, suggestion, validation, pagination-metadata, and unknown-route behavior. The interface was visually inspected at desktop and 390 × 844 mobile viewports. Keyboard autocomplete, no-results feedback, invalid-page URL normalization, source/benchmark disclosure, and console logs were checked; the final browser console contained no warnings or errors.

## Scope

The live smoke check proves the configured gates operated for those requests at that time; it does not grant permission for a large crawl. The performance corpus is synthetic and is not a relevance evaluation. Review [the crawling guide](CRAWLING.md), current source-site policies, and the intended use before any broader collection.
