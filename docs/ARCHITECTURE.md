# Architecture and trust boundaries

## Offline pipeline

`crawl` and `index` are separate on purpose. The JSONL boundary makes the retrieved input inspectable, lets an operator remove pages before indexing, and makes ranking experiments repeatable without re-requesting websites.

The crawler's trust boundary is the network. A URL must pass all applicable gates before an HTTP request:

1. Absolute HTTP or HTTPS URI with no user information.
2. Exact or dot-boundary subdomain match against the operator's allowlist.
3. Unsupported/binary extension rejection.
4. Current per-origin `robots.txt` policy.
5. Hard global request budget.
6. Per-origin minimum start-to-start delay.
7. Redirect target revalidation through the same gates.
8. Successful HTML response within the configured byte cap.

The parser then honors page/header `noindex` and `nofollow`. It extracts visible text with the JDK HTML parser and discards scripts and styles. SHA-256 content hashes suppress byte-equivalent extracted pages reached through different URLs.

## Online serving

The server loads and fully validates an immutable snapshot before accepting requests. It exposes no crawl, index, mutation, upload, or filesystem endpoint. Eight or fewer platform workers bound the number of retained per-thread score buffers. The HTTP listener defaults to loopback (`127.0.0.1`); use `--bind 0.0.0.0` only behind appropriate network controls.

Every API payload is produced by a JSON encoder rather than string concatenation. Frontend content received from the API is inserted with `textContent` or text nodes; snippets are highlighted by constructing text and `mark` nodes, never by injecting HTML. Result links accept only `http:` and `https:` URLs and use `referrerpolicy="no-referrer"`.

Response policy includes:

- Content Security Policy limited to same-origin scripts, styles, and connections.
- `X-Content-Type-Options: nosniff`.
- `X-Frame-Options: DENY` and CSP `frame-ancestors 'none'`.
- `Referrer-Policy: no-referrer`.
- Disabled camera, microphone, and geolocation permissions.
- No-store caching for API responses.

## Failure behavior

- Network error, timeout, oversized/malformed/HTML `robots.txt`, unsupported content encoding, 401, 403, 429, or 5xx robots response: that origin fails closed for the run. A `Crawl-delay` above 60 seconds also skips the origin rather than silently shortening the requested delay.
- Other robots 4xx: treated as unavailable/allow-all under RFC 9309's unavailable rule.
- Page timeout—including a body that stalls after its headers—non-2xx response, non-HTML type, oversized body, malformed redirect, or cross-boundary redirect: skip and count it. Response bodies are accumulated through a backpressured subscriber that cancels at the configured byte ceiling.
- Missing explicitly requested index: refuse to start. Missing default index with no explicit path: clearly serve the bundled demo.
- Corrupt snapshot/checksum: refuse to start.
- Bad API input: structured 4xx JSON; unexpected failure: structured 500 JSON.

## Scale path

The current implementation deliberately favors a compact portfolio-scale architecture. A production evolution would replace object postings with packed primitive blocks, separate stored fields from postings, memory-map immutable segments, perform incremental segment merges, use WAND/block-max pruning, cache hot queries, and shard by term or document. None of those future capabilities is claimed by this repository.
