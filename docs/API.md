# HTTP API

The server accepts read-only `GET` requests. JSON responses use UTF-8. Errors have this shape:

```json
{"error":{"status":400,"message":"Query parameter 'q' is required"}}
```

## Search

`GET /api/search?q={query}&page={1..50}&limit={1..20}&correct={true|false}`

- `q` is required, trimmed, and limited to 200 UTF-16 code units.
- `page` defaults to 1.
- `limit` defaults to 10.
- `correct` defaults to `true`; set it to `false` to execute the literal analyzed query.
- A page beyond the query's available result pages is rejected with HTTP 400 rather than returning an incoherent empty slice.
- `maximumAccessiblePage` is the query's actual last valid page after applying the 50-page safety ceiling (and is 1 for an empty result set).
- `totalHits` is the exact number of candidate documents containing at least one effective term.
- `tookMs` measures query analysis, optional correction, BM25 scoring, top-k selection, and snippet construction. It excludes response-map/JSON encoding and network transit.
- A correction is applied only to out-of-vocabulary tokens with a verified edit-distance candidate.

Example:

```json
{
  "requestedQuery": "acadmic calendar",
  "effectiveQuery": "academic calendar",
  "correction": {"type": "applied", "text": "academic calendar"},
  "totalHits": 4,
  "tookMs": 0.42,
  "page": 1,
  "pageSize": 10,
  "maximumAccessiblePage": 1,
  "results": [
    {
      "title": "Academic Calendars — Office of the Registrar",
      "url": "https://registrar.illinois.edu/academic-calendars/",
      "snippet": "The academic calendar publishes semester dates…",
      "score": 7.82,
      "indexedAt": "2026-09-05T20:10:00Z",
      "contentType": "text/html"
    }
  ]
}
```

`score` is useful for debugging within one query but is not calibrated across queries. The normal UI does not show it.

## Suggestions

`GET /api/suggest?q={prefix}&limit={1..8}`

```json
{
  "query": "acad",
  "tookMs": 0.03,
  "suggestions": [{"text":"academic"}, {"text":"academics"}]
}
```

Inputs shorter than two trimmed characters return an empty suggestion array.

## Statistics

`GET /api/stats`

Returns live snapshot counts and BM25 settings. When the configured benchmark JSON exists and parses, it is returned as `benchmark`; otherwise that field is `null`. The frontend never substitutes made-up benchmark values.

## Health

`GET /api/health`

```json
{"status":"ok"}
```

Health means the process has loaded an index and can answer requests. It does not fetch or probe any source website.
