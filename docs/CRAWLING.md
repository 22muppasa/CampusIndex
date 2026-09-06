# Responsible crawling guide

## Policy position

Public reachability is not, by itself, blanket authorization to copy or republish a site. `robots.txt` is an automated-access signal, not a substitute for reviewing site terms, copyright, privacy, applicable law, and direct instructions from administrators. Obtain explicit permission before a large or sustained crawl when the policy is unclear.

CampusIndex is engineered to make a small, inspectable, respectful crawl the default:

- Exact seed hosts form the allowlist unless the operator explicitly widens it.
- `robots.txt` is fetched before the first page on every origin and cached only for that run.
- Page requests are sequential, with a 1-second default minimum between request starts per origin; a larger `Crawl-delay` wins.
- The hard request limit counts robots and redirects as real network requests.
- Redirects are manual and every destination is rechecked before it is fetched.
- Query strings are removed by default to avoid calendars, search pages, session IDs, and faceted-navigation traps.
- Only HTML/XHTML responses up to 2 MiB are accepted.
- One absolute request deadline covers connection setup, headers, and the complete response body; byte ceilings are enforced incrementally while data arrives.
- `noindex`, `nofollow`, `none`, and `X-Robots-Tag` equivalents are honored.
- Robots network failure, timeout, oversized file, 401, 403, 429, or 5xx response fails closed.
- There is no authentication, cookie jar, form submission, JavaScript execution, or access-control bypass.

## Live starter-host audit

The following first-party files were fetched manually on **2026-09-05**. They are research notes, not frozen permissions; the crawler retrieves the live file again at run time.

| Host | Live policy reviewed | Observed restrictions relevant to the starter crawl |
|---|---|---|
| `illinois.edu` | <https://illinois.edu/robots.txt> | `/wp-admin/` disallowed; admin AJAX explicitly allowed |
| `catalog.illinois.edu` | <https://catalog.illinois.edu/robots.txt> | Administrative, archive, search, migration, asset, and other internal paths disallowed |
| `registrar.illinois.edu` | <https://registrar.illinois.edu/robots.txt> | `/wp-admin/` disallowed; admin AJAX explicitly allowed |
| `www.admissions.illinois.edu` | <https://www.admissions.illinois.edu/robots.txt> | `/wp-admin/` disallowed; admin AJAX explicitly allowed |
| `www.library.illinois.edu` | <https://www.library.illinois.edu/robots.txt> | Proxy, reserves, search, staff, mail-form, and several application paths disallowed |
| `siebelschool.illinois.edu` | <https://siebelschool.illinois.edu/robots.txt> | `/admissions/admitted` disallowed |

`https://cs.illinois.edu/robots.txt` redirected to the Siebel School host during the audit; the starter file uses that final host directly. The University of Illinois System also publishes a [privacy statement](https://vpaa.uillinois.edu/resources/web_privacy) and [legal notice and terms of use](https://vpaa.uillinois.edu/resources/terms_of_use). Review the terms applicable to each unit/site and your intended use before crawling.

## Operator checklist

Before a crawl:

1. Define the research/product purpose and retention period.
2. Review the current site terms and `robots.txt` for every seed and likely redirect host.
3. Ask the relevant web administrator when authorization is ambiguous or the crawl is large.
4. Remove people directories, profiles with personal data, search endpoints, authentication paths, and dynamic calendars unless explicitly needed and permitted.
5. Use a descriptive user agent with a monitored contact address.
6. Start with 10–100 documents and inspect the JSONL output and crawl report.
7. Keep the exact seed list, command, date, source revision, and policy notes with the dataset.

During a crawl, stop immediately on administrator contact, unexpected load, repeated failures, policy changes, or sensitive data. Do not rotate addresses, spoof browser identities, evade blocks, or increase concurrency to work around controls.

After a crawl, remove unintended or sensitive records, protect the corpus, respect deletion requests, and do not redistribute source content merely because it was indexable. Consider retaining only the fields needed for search and recrawling on a documented schedule rather than accumulating stale copies.

## Safer first run

```text
java --add-modules jdk.httpserver -jar build/campusindex.jar crawl \
  --seeds config/seeds.txt \
  --out data/corpus.jsonl \
  --max-docs 25 \
  --max-requests 150 \
  --delay-ms 2000 \
  --user-agent "CampusIndexBot/1.0 (+mailto:monitored-address@example.com)"
```

The default seed file spans several hosts, so each has its own delay clock and live robots cache. The implementation is still globally sequential.

## Important format behavior

Each JSONL line has `url`, `title`, `text`, and `fetchedAtEpochMillis`. A crawl writes to a unique same-directory temporary file and atomically replaces the target only after a normal run that indexed at least one document. An interruption, fatal write failure, or zero-document run preserves any prior corpus. The indexer reads the entire corpus into memory; budget heap accordingly for large crawls.
