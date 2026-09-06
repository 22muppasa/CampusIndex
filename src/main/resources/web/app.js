"use strict";

const form = document.querySelector("#search-form");
const input = document.querySelector("#search-input");
const formError = document.querySelector("#form-error");
const suggestionBox = document.querySelector("#suggestions");
const suggestionStatus = document.querySelector("#suggestion-status");
const searchStatus = document.querySelector("#search-status");
const resultsSection = document.querySelector("#results-section");
const resultsHeading = document.querySelector("#results-heading");
const resultsSummary = document.querySelector("#results-summary");
const results = document.querySelector("#results");
const correction = document.querySelector("#correction");
const pagination = document.querySelector("#pagination");
const landingContent = document.querySelector("#landing-content");

const numberFormat = new Intl.NumberFormat();
const suggestionCache = new Map();
let suggestionTimer;
let suggestionController;
let suggestionSequence = 0;
let activeSuggestion = -1;
let searchController;
let searchSequence = 0;

form.addEventListener("submit", event => {
  event.preventDefault();
  const query = input.value.trim();
  if (!validateQuery(query)) return;
  navigate(query, 1, false);
});

input.addEventListener("input", () => {
  hideFormError();
  window.clearTimeout(suggestionTimer);
  suggestionController?.abort();
  suggestionSequence++;
  const query = input.value.trim();
  if (query.length < 2) {
    closeSuggestions();
    return;
  }
  showSuggestionMessage("Looking for suggestions…");
  suggestionTimer = window.setTimeout(() => loadSuggestions(query), 150);
});

input.addEventListener("keydown", event => {
  const options = [...suggestionBox.querySelectorAll("[role=option]")];
  if (suggestionBox.hidden || options.length === 0) return;
  if (event.key === "ArrowDown") {
    event.preventDefault();
    setActiveSuggestion(activeSuggestion >= options.length - 1 ? 0 : activeSuggestion + 1, options);
  } else if (event.key === "ArrowUp") {
    event.preventDefault();
    setActiveSuggestion(activeSuggestion <= 0 ? options.length - 1 : activeSuggestion - 1, options);
  } else if (event.key === "Enter" && activeSuggestion >= 0) {
    event.preventDefault();
    chooseSuggestion(options[activeSuggestion].dataset.value);
  } else if (event.key === "Escape") {
    event.preventDefault();
    closeSuggestions();
  } else if (event.key === "Tab") {
    closeSuggestions();
  }
});

document.addEventListener("pointerdown", event => {
  if (!form.contains(event.target)) closeSuggestions();
});

window.addEventListener("popstate", () => loadFromLocation(false));

document.querySelectorAll("#example-searches a").forEach(link => {
  link.addEventListener("click", event => {
    event.preventDefault();
    const url = new URL(link.href);
    navigate(url.searchParams.get("q") || "", 1, false);
  });
});

loadStats();
loadFromLocation(false);

function validateQuery(query) {
  if (!query) {
    showFormError("Enter a search term.");
    input.focus();
    return false;
  }
  if (query.length > 200) {
    showFormError("That search is too long. Use 200 characters or fewer.");
    input.focus();
    return false;
  }
  return true;
}

function navigate(query, page, focusHeading, correctTypos = true) {
  closeSuggestions();
  const url = new URL(window.location.href);
  url.search = "";
  url.searchParams.set("q", query);
  if (page > 1) url.searchParams.set("page", String(page));
  if (!correctTypos) url.searchParams.set("correct", "false");
  history.pushState({}, "", `${url.pathname}${url.search}`);
  input.value = query;
  runSearch(query, page, focusHeading, correctTypos);
}

function loadFromLocation(focusHeading) {
  const parameters = new URLSearchParams(window.location.search);
  const query = (parameters.get("q") || "").trim();
  const pageParameter = parameters.get("page");
  const parsedPage = pageParameter !== null && /^[1-9]\d*$/.test(pageParameter)
    ? Number(pageParameter)
    : 1;
  const page = Number.isSafeInteger(parsedPage) && parsedPage <= 50 ? parsedPage : 1;
  if (pageParameter !== null && (page === 1 || String(page) !== pageParameter)) {
    parameters.delete("page");
    const normalizedSearch = parameters.toString();
    history.replaceState({}, "", `${window.location.pathname}${normalizedSearch ? `?${normalizedSearch}` : ""}`);
  }
  const correctTypos = parameters.get("correct") !== "false";
  input.value = query;
  if (query) {
    runSearch(query, page, focusHeading, correctTypos);
  } else {
    searchController?.abort();
    searchSequence++;
    document.body.classList.remove("has-results");
    landingContent.hidden = false;
    resultsSection.hidden = true;
    document.title = "CampusIndex — Search public UIUC information";
  }
}

async function runSearch(query, page, focusHeading, correctTypos = true) {
  if (!validateQuery(query)) return;
  searchController?.abort();
  const controller = new AbortController();
  searchController = controller;
  const sequence = ++searchSequence;
  closeSuggestions();
  document.body.classList.add("has-results");
  landingContent.hidden = true;
  resultsSection.hidden = false;
  correction.hidden = true;
  pagination.hidden = true;
  resultsHeading.textContent = `Results for “${query}”`;
  resultsSummary.textContent = "Searching…";
  results.setAttribute("aria-busy", "true");
  showSkeletons();
  searchStatus.textContent = `Searching for “${query}”…`;

  try {
    const correctionParameter = correctTypos ? "" : "&correct=false";
    const response = await fetch(`/api/search?q=${encodeURIComponent(query)}&page=${page}&limit=10${correctionParameter}`, {
      signal: controller.signal,
      headers: { "Accept": "application/json" }
    });
    const body = await response.json().catch(() => ({}));
    if (controller.signal.aborted || sequence !== searchSequence) return;
    if (!response.ok) throw new HttpError(response.status, body?.error?.message);
    renderSearch(body, focusHeading);
  } catch (error) {
    if (error.name === "AbortError" || sequence !== searchSequence) return;
    renderSearchError(error);
  } finally {
    if (sequence === searchSequence) results.setAttribute("aria-busy", "false");
  }
}

function renderSearch(body, focusHeading) {
  const requestedQuery = stringValue(body.requestedQuery, input.value.trim());
  const effectiveQuery = stringValue(body.effectiveQuery, requestedQuery);
  const totalHits = nonnegativeInteger(body.totalHits);
  const tookMs = finiteNumber(body.tookMs);
  const page = positiveInteger(body.page, 1);
  const pageSize = positiveInteger(body.pageSize, 10);
  const items = Array.isArray(body.results) ? body.results : [];
  const maxPage = positiveInteger(body.maximumAccessiblePage, 50);

  resultsHeading.textContent = totalHits === 0
    ? `No results for “${effectiveQuery}”`
    : `Results for “${effectiveQuery}”`;
  const start = totalHits === 0 ? 0 : (page - 1) * pageSize + 1;
  const end = Math.min((page - 1) * pageSize + items.length, totalHits);
  resultsSummary.textContent = totalHits === 0
    ? `0 results · ${formatLatency(tookMs)}`
    : `Showing ${numberFormat.format(start)}–${numberFormat.format(end)} of ${numberFormat.format(totalHits)} ${plural(totalHits, "result")} · ${formatLatency(tookMs)}`;

  const correctionEnabled = body.correctionEnabled !== false;
  renderCorrection(body.correction, requestedQuery);
  results.replaceChildren();
  if (items.length === 0) {
    const empty = element("div", "empty-state");
    const heading = element("h3", "", `No results for “${effectiveQuery}”`);
    const copy = element("p", "", "Try a different spelling, use fewer words, or search for a broader topic.");
    empty.append(heading, copy);
    results.append(empty);
  } else {
    for (const item of items) results.append(renderResult(item, effectiveQuery));
  }
  renderPagination(requestedQuery, page, pageSize, totalHits, maxPage, correctionEnabled);
  searchStatus.textContent = totalHits === 0
    ? `No results for “${effectiveQuery}”.`
    : `${totalHits} ${plural(totalHits, "result")} for “${effectiveQuery}”. Search completed in ${formatLatencyWords(tookMs)}.`;
  document.title = `${effectiveQuery} — CampusIndex`;
  if (focusHeading) resultsHeading.focus();
}

function renderResult(item, query) {
  const article = element("article", "result");
  const rawUrl = stringValue(item?.url, "");
  const parsedUrl = safeHttpUrl(rawUrl);
  const displayUrl = element("p", "result-url", parsedUrl ? breadcrumb(parsedUrl) : rawUrl);
  displayUrl.title = rawUrl;
  const heading = element("h3");
  const title = stringValue(item?.title, "Untitled page") || "Untitled page";
  if (parsedUrl) {
    const link = element("a", "", title);
    link.href = parsedUrl.href;
    link.referrerPolicy = "no-referrer";
    heading.append(link);
  } else {
    heading.textContent = title;
  }
  const snippet = element("p", "result-snippet");
  appendHighlightedText(snippet, stringValue(item?.snippet, "No preview is available for this page."), query);
  article.append(displayUrl, heading, snippet);
  const indexedAt = validDate(item?.indexedAt);
  if (indexedAt) {
    const metadata = element("p", "result-meta");
    const time = element("time", "", `Indexed ${indexedAt.toLocaleDateString(undefined, { year: "numeric", month: "short", day: "numeric" })}`);
    time.dateTime = indexedAt.toISOString();
    metadata.append(time);
    article.append(metadata);
  }
  return article;
}

function renderCorrection(value, requestedQuery) {
  correction.replaceChildren();
  const text = value?.type === "applied" ? stringValue(value.text, "") : "";
  if (!text || text === requestedQuery) {
    correction.hidden = true;
    return;
  }
  correction.append(document.createTextNode(`Showing results for “${text}”. `));
  const link = element("a", "", `Search instead for “${requestedQuery}”.`);
  link.href = searchHref(requestedQuery, 1, false);
  link.addEventListener("click", event => {
    event.preventDefault();
    navigate(requestedQuery, 1, false, false);
  });
  correction.append(link);
  correction.hidden = false;
}

function renderPagination(query, current, pageSize, totalHits, maximum, correctTypos) {
  pagination.replaceChildren();
  const pageCount = Math.min(maximum, Math.max(1, Math.ceil(totalHits / pageSize)));
  if (pageCount <= 1) {
    pagination.hidden = true;
    return;
  }
  pagination.append(
    current > 1 ? pageLink("Previous", query, current - 1, correctTypos) : element("span", "page-disabled", "Previous"),
    element("span", "page-position", `Page ${current} of ${pageCount}`),
    current < pageCount ? pageLink("Next", query, current + 1, correctTypos) : element("span", "page-disabled", "Next")
  );
  pagination.hidden = false;
}

function pageLink(label, query, page, correctTypos) {
  const link = element("a", "page-link", label);
  link.href = searchHref(query, page, correctTypos);
  link.addEventListener("click", event => {
    event.preventDefault();
    navigate(query, page, true, correctTypos);
  });
  return link;
}

function searchHref(query, page, correctTypos = true) {
  const parameters = new URLSearchParams({ q: query });
  if (page > 1) parameters.set("page", String(page));
  if (!correctTypos) parameters.set("correct", "false");
  return `/?${parameters}`;
}

function renderSearchError(error) {
  results.replaceChildren();
  const panel = element("div", "error-state");
  const heading = element("h3", "", "Search is temporarily unavailable.");
  let message = "CampusIndex couldn’t complete your search. Try again in a moment.";
  if (!navigator.onLine || error instanceof TypeError) {
    message = "CampusIndex can’t reach the search service. Check your connection and try again.";
  } else if (error.status === 429) {
    message = "Too many searches at once. Wait a moment and try again.";
  } else if (error.status === 503) {
    message = "The index is not ready yet. Try again after indexing finishes.";
  } else if (error.status === 400) {
    message = "We couldn’t understand that search. Edit the query and try again.";
  }
  const copy = element("p", "", message);
  panel.append(heading, copy);
  results.append(panel);
  resultsSummary.textContent = "Search failed";
  searchStatus.textContent = message;
}

async function loadSuggestions(query) {
  const normalized = query.toLocaleLowerCase();
  const cached = suggestionCache.get(normalized);
  if (cached) {
    renderSuggestions(cached);
    return;
  }
  const controller = new AbortController();
  suggestionController = controller;
  const sequence = ++suggestionSequence;
  try {
    const response = await fetch(`/api/suggest?q=${encodeURIComponent(query)}&limit=8`, {
      signal: controller.signal,
      headers: { "Accept": "application/json" }
    });
    if (!response.ok) throw new Error("Suggestion request failed");
    const body = await response.json();
    if (controller.signal.aborted || sequence !== suggestionSequence || input.value.trim() !== query) return;
    const values = Array.isArray(body.suggestions)
      ? body.suggestions.map(item => stringValue(item?.text, "")).filter(Boolean)
      : [];
    suggestionCache.set(normalized, values);
    renderSuggestions(values);
  } catch (error) {
    if (error.name === "AbortError" || sequence !== suggestionSequence) return;
    showSuggestionMessage("Suggestions aren’t available. Press Enter to search.");
    suggestionStatus.textContent = "Suggestions are temporarily unavailable.";
  }
}

function renderSuggestions(values) {
  suggestionBox.replaceChildren();
  activeSuggestion = -1;
  if (values.length === 0) {
    showSuggestionMessage("No suggestions. Press Enter to search.");
    suggestionStatus.textContent = "No suggestions available.";
    return;
  }
  values.forEach((value, index) => {
    const option = element("button", "suggestion", value);
    option.type = "button";
    option.id = `suggestion-${index}`;
    option.setAttribute("role", "option");
    option.setAttribute("aria-selected", "false");
    option.dataset.value = value;
    option.addEventListener("pointerdown", event => event.preventDefault());
    option.addEventListener("click", () => chooseSuggestion(value));
    suggestionBox.append(option);
  });
  suggestionBox.hidden = false;
  input.setAttribute("aria-expanded", "true");
  suggestionStatus.textContent = `${values.length} suggestions available.`;
}

function showSuggestionMessage(message) {
  suggestionBox.replaceChildren(element("p", "suggestion-message", message));
  suggestionBox.hidden = false;
  input.setAttribute("aria-expanded", "true");
  input.removeAttribute("aria-activedescendant");
  activeSuggestion = -1;
}

function setActiveSuggestion(index, options) {
  activeSuggestion = index;
  options.forEach((option, optionIndex) => option.setAttribute("aria-selected", String(optionIndex === index)));
  const selected = options[index];
  input.setAttribute("aria-activedescendant", selected.id);
  selected.scrollIntoView({ block: "nearest" });
}

function chooseSuggestion(value) {
  input.value = value;
  closeSuggestions();
  navigate(value, 1, false);
}

function closeSuggestions() {
  window.clearTimeout(suggestionTimer);
  suggestionController?.abort();
  suggestionSequence++;
  suggestionBox.hidden = true;
  suggestionBox.replaceChildren();
  input.setAttribute("aria-expanded", "false");
  input.removeAttribute("aria-activedescendant");
  activeSuggestion = -1;
}

async function loadStats() {
  const metrics = document.querySelector("#metrics");
  const details = document.querySelector("#benchmark-details");
  try {
    const response = await fetch("/api/stats", { headers: { "Accept": "application/json" } });
    if (!response.ok) throw new Error("Stats request failed");
    const stats = await response.json();
    if (!isNonnegativeInteger(stats.documentsIndexed) || !isNonnegativeInteger(stats.uniqueTerms)) {
      throw new Error("Stats response is malformed");
    }
    const indexSource = stringValue(stats.indexSource, "current index");
    const documents = nonnegativeInteger(stats.documentsIndexed);
    const terms = nonnegativeInteger(stats.uniqueTerms);
    setText("#metric-documents", numberFormat.format(documents));
    setText("#metric-terms", numberFormat.format(terms));
    setText("#compact-documents", numberFormat.format(documents));
    setText("#compact-terms", numberFormat.format(terms));
    setText("#compact-source", indexSource);
    const benchmark = stats.benchmark;
    const disclosure = stringValue(benchmark?.dataset?.disclosure, "");
    const throughput = finiteNumber(benchmark?.indexing?.documentsPerSecond, null);
    const median = finiteNumber(benchmark?.search?.p50Ms, null);
    setText("#metric-throughput", throughput === null ? "Not run" : `${numberFormat.format(Math.round(throughput))} docs/s`);
    setText("#metric-latency", median === null ? "Not run" : formatLatency(median));
    if (benchmark?.workload && benchmark?.environment && median !== null) {
      const measured = nonnegativeInteger(benchmark.workload.measuredQueries);
      const warmup = nonnegativeInteger(benchmark.workload.warmupQueries);
      const topK = positiveInteger(benchmark.workload.topK, 10);
      const date = validDate(benchmark.generatedAt)?.toLocaleDateString() || "an unknown date";
      const environment = stringValue(benchmark.environment.description, "the recorded environment");
      const p95 = finiteNumber(benchmark.search?.p95Ms, null);
      details.textContent = `Current index: ${indexSource}. ${disclosure ? `Separate benchmark: ${disclosure} ` : ""}${numberFormat.format(measured)} measured queries after ${numberFormat.format(warmup)} warm-up queries; ${topK} results requested; run ${date} on ${environment}. Times are in-process and exclude network transfer.${p95 === null ? "" : ` p95 latency: ${formatLatency(p95)}.`}`;
    } else {
      details.textContent = `Current index: ${indexSource}. No separate benchmark is loaded; run the benchmark command to publish measured throughput and latency here.`;
    }
  } catch {
    details.textContent = "Index statistics are temporarily unavailable.";
  } finally {
    metrics.setAttribute("aria-busy", "false");
  }
}

function showSkeletons() {
  results.replaceChildren();
  for (let i = 0; i < 3; i++) {
    const row = element("div", "skeleton");
    row.setAttribute("aria-hidden", "true");
    row.append(element("span"), element("span"), element("span"));
    results.append(row);
  }
}

function appendHighlightedText(container, text, query) {
  const terms = [...new Set((query.match(/[\p{L}\p{N}]+/gu) || []).map(term => term.toLocaleLowerCase()))]
    .sort((a, b) => b.length - a.length);
  if (terms.length === 0) {
    container.textContent = text;
    return;
  }
  const expression = new RegExp(terms.map(escapeRegex).join("|"), "giu");
  let offset = 0;
  for (const match of text.matchAll(expression)) {
    container.append(document.createTextNode(text.slice(offset, match.index)));
    container.append(element("mark", "", match[0]));
    offset = match.index + match[0].length;
  }
  container.append(document.createTextNode(text.slice(offset)));
}

function breadcrumb(url) {
  const parts = url.pathname.split("/").filter(Boolean).map(decodePathPart).slice(0, 4);
  return [url.hostname, ...parts].join(" › ");
}

function decodePathPart(value) {
  try { return decodeURIComponent(value); } catch { return value; }
}

function safeHttpUrl(value) {
  try {
    const url = new URL(value);
    return url.protocol === "http:" || url.protocol === "https:" ? url : null;
  } catch { return null; }
}

function validDate(value) {
  if (typeof value !== "string" || !value) return null;
  const date = new Date(value);
  return Number.isNaN(date.valueOf()) ? null : date;
}

function element(tag, className = "", text = null) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== null) node.textContent = text;
  return node;
}

function setText(selector, value) { document.querySelector(selector).textContent = value; }
function stringValue(value, fallback) { return typeof value === "string" ? value : fallback; }
function finiteNumber(value, fallback = 0) { return typeof value === "number" && Number.isFinite(value) ? value : fallback; }
function isNonnegativeInteger(value) { return typeof value === "number" && Number.isInteger(value) && value >= 0; }
function nonnegativeInteger(value) { return typeof value === "number" && Number.isInteger(value) && value >= 0 ? value : 0; }
function positiveInteger(value, fallback) { return typeof value === "number" && Number.isInteger(value) && value > 0 ? value : fallback; }
function plural(count, noun) { return count === 1 ? noun : `${noun}s`; }
function formatLatency(value) { return value < 1 ? "<1 ms" : `${value.toFixed(1)} ms`; }
function formatLatencyWords(value) { return value < 1 ? "less than 1 millisecond" : `${value.toFixed(1)} milliseconds`; }
function escapeRegex(value) { return value.replace(/[.*+?^${}()|[\]\\]/g, "\\$&"); }
function showFormError(message) { formError.textContent = message; formError.hidden = false; }
function hideFormError() { formError.hidden = true; formError.textContent = ""; }

class HttpError extends Error {
  constructor(status, message) { super(message || `HTTP ${status}`); this.status = status; }
}
