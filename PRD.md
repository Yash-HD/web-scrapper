# PRD: Distributed Web Crawler & Search Engine

**Author:** Yash
**Status:** Draft v1
**Purpose:** Resume / portfolio project demonstrating distributed systems, concurrency, and backend architecture for SWE internship applications.

---

## 1. Overview

### 1.1 What this is

A backend-only system that crawls web pages starting from seed URLs, extracts and stores their content, and exposes a search API over the indexed content. The system simulates the core mechanics of how a search engine discovers and indexes pages — distributing crawl work across multiple worker processes via a message queue, with thread-safe deduplication so the same page is never processed twice.

### 1.2 What this is NOT

- Not a production search engine. No ranking sophistication beyond MongoDB's built-in text scoring.
- Not a frontend project. No UI is in scope (see Section 7, Future Work, for an optional minimal one).
- Not internet-scale. The system is deliberately bounded (depth limits, domain restriction, page caps) so it runs predictably on a laptop in minutes, not hours.
- Not using any paid service. Entire stack runs locally via Docker Compose at zero cost.

### 1.3 Why this project (the honest pitch)

This project exists to demonstrate, with working code you can defend under questioning:
- Correct use of concurrency primitives under real race conditions (not toy examples)
- Understanding of distributed vs. local thread-safety (a `ConcurrentHashMap` is NOT enough across multiple worker processes — this is a central, deliberate teaching point of the project, not an oversight)
- Producer-consumer architecture via a real message broker
- Defensive engineering: retries, rate limiting, idempotency, bounded resource usage

The goal is depth on a few hard things, not breadth across every buzzword. Scope has been deliberately cut from the original spec (see Section 8) to protect that depth.

---

## 2. Goals & Non-Goals

### 2.1 Goals

- G1: Crawl a bounded set of pages starting from one or more seed URLs, in parallel, across multiple worker instances.
- G2: Guarantee no page is processed twice, even with multiple concurrent workers (distributed dedup).
- G3: Store crawled page data (URL, title, text content, timestamp) in MongoDB.
- G4: Expose a REST search API returning ranked, relevant results from indexed content.
- G5: Demonstrate resilience: a crawl that hits a dead link, a timeout, or a worker crash should degrade gracefully, not corrupt state or hang.
- G6: Be fully runnable via `docker compose up` with zero manual setup beyond that.
- G7: Be explainable, end-to-end, by the author, including the failure modes and the tradeoffs behind every major decision.

### 2.2 Non-Goals (explicitly out of scope for v1)

- NG1: Full-text relevance ranking beyond MongoDB's native text index (no custom TF-IDF/BM25 implementation).
- NG2: JavaScript-rendered page crawling (no headless browser / Selenium / Playwright). Jsoup only parses static HTML.
- NG3: Distributed deployment across multiple physical machines. Multi-container on one host (via Docker Compose) is sufficient to demonstrate the architecture.
- NG4: Monitoring/observability stack (Prometheus, Grafana, Micrometer). Explicitly deferred — see Section 7.
- NG5: Authentication/authorization on the API.
- NG6: A frontend UI.
- NG7: Kafka. RabbitMQ is the chosen broker (see Section 8.1 for the reasoning — this is itself a talking point, not a gap).

---

## 3. System Architecture

### 3.1 Component diagram (textual)

```
                      ┌─────────────────┐
   POST /crawl/start  │   Seeder/API    │
   ──────────────────>│  (Spring Boot)  │
                      └────────┬────────┘
                               │ publishes seed message(s)
                               v
                      ┌─────────────────┐
                      │   RabbitMQ      │
                      │  "crawl-queue"  │<──────────────┐
                      └────────┬────────┘                │
                               │ competing consumers      │ new links
              ┌────────────────┼────────────────┐         │ published
              v                v                v         │ back
        ┌──────────┐    ┌──────────┐    ┌──────────┐      │
        │ Worker 1 │    │ Worker 2 │    │ Worker 3 │──────┘
        │(Spring   │    │(Spring   │    │(Spring   │
        │ Boot)    │    │ Boot)    │    │ Boot)    │
        └────┬─────┘    └────┬─────┘    └────┬─────┘
             │  each worker internally:
             │  ExecutorService thread pool → Jsoup fetch/parse
             │
             ├──> Redis: SETNX dedup check + cache
             ├──> MongoDB: save page document
             v
        ┌─────────────────┐
        │    MongoDB      │<───────────────┐
        │  "pages"        │                │
        │  collection     │                │
        └────────┬────────┘                │
                 │ queried by               │
                 v                          │
        ┌─────────────────┐                 │
        │  Search API     │─────────────────┘
        │ GET /search?q=  │
        └─────────────────┘
```

### 3.2 Components

| Component | Responsibility | Tech |
|---|---|---|
| Seeder / Control API | Accepts seed URL(s), publishes initial crawl message(s) | Spring Web, REST controller |
| Crawl Queue | Holds pending crawl jobs; distributes to workers (competing consumers) | RabbitMQ |
| Worker (×N instances) | Consumes jobs, dedups, fetches/parses pages, stores results, enqueues new links | Spring Boot, Jsoup, ExecutorService |
| Dedup/Cache store | Cross-worker URL dedup via atomic `SETNX`; caches parsed page results | Redis |
| Page store | Persists crawled page documents; provides text index for search | MongoDB, Spring Data MongoDB |
| Search API | Queries MongoDB text index, returns ranked JSON results | Spring Web, REST controller |
| Orchestration | Runs all of the above as containers with one command | Docker, Docker Compose |

### 3.3 Data flow (single URL lifecycle)

1. URL enters `crawl-queue` (either as a seed, or published by a worker after extracting it from a page).
2. One worker (among N) consumes the message — RabbitMQ guarantees only one consumer gets a given message under normal operation.
3. Worker calls Redis `SETNX seen:<url-hash> 1` (atomic). If the key already existed, the worker discards the message — already crawled or in-flight. If not, the worker proceeds, having "claimed" the URL.
4. Worker checks `depth` against `MAX_DEPTH` and checks the URL's domain against the allowed domain list. If either check fails, the worker drops the URL (does not fetch).
5. Worker fetches the page via Jsoup, with timeout + retry logic.
6. On success: extract title, text content, outbound links. Save a `Page` document to MongoDB. For each outbound link passing the domain filter, publish a new message to `crawl-queue` with `depth + 1`.
7. On failure (timeout, 404, parse error, etc.): apply retry policy (see Section 5.4). After retries exhausted, log and drop — do not crash the worker thread.
8. Independently, the Search API serves `GET /search?q=...` by querying MongoDB's text index over the `pages` collection at any time, returning whatever has been indexed so far.

---

## 4. Data Model

### 4.1 MongoDB — `pages` collection

```json
{
  "_id": "ObjectId",
  "url": "https://en.wikipedia.org/wiki/Albert_Einstein",
  "urlHash": "sha256 hex digest of normalized url",
  "title": "Albert Einstein - Wikipedia",
  "content": "full extracted visible text...",
  "domain": "en.wikipedia.org",
  "depth": 2,
  "crawledAt": "ISODate",
  "outboundLinkCount": 134
}
```

- `url` — unique index (in addition to Redis dedup; belt-and-suspenders against any dedup gap).
- `content` — covered by a MongoDB **text index** (`db.pages.createIndex({ title: "text", content: "text" }, { weights: { title: 3, content: 1 } })`) so title matches outrank body matches.
- `urlHash` — used as the Redis dedup key (avoids extremely long Redis keys for long URLs).

### 4.2 RabbitMQ message schema — `crawl-queue`

```json
{
  "url": "https://example.com/page",
  "depth": 1,
  "parentUrl": "https://example.com/",
  "enqueuedAt": "ISO-8601 timestamp"
}
```

`parentUrl` is optional but useful for debugging crawl traces ("why did we fetch this?").

### 4.3 Redis keys

| Key pattern | Purpose | TTL |
|---|---|---|
| `seen:<urlHash>` | Dedup marker, set via `SETNX` | 24h (allows recrawl after expiry — see Section 7) |
| `cache:page:<urlHash>` | Cached parsed page result | 1h |
| `count:totalPages` | Atomic counter (`INCR`), checked against page cap | none |
| `ratelimit:<domain>` | Per-domain request timestamp tracking | short, rolling |

---

## 5. Core Features & Implementation Detail

### 5.1 Seeding & crawl control

- `POST /crawl/start` — body: `{ "seedUrls": ["..."], "maxDepth": 3, "allowedDomains": ["en.wikipedia.org"], "maxPages": 1000 }`. Publishes one message per seed URL with `depth: 0`. Config values are stored (e.g., in a `CrawlSession` Mongo document or simple in-memory config bean) so workers can read the active limits.
- `GET /crawl/status` — returns current page count, queue depth (via RabbitMQ management API), whether the cap has been hit.

### 5.2 Distributed deduplication (the central design point of this project)

Two layers, intentionally:

1. **Local, in-JVM**: each worker also keeps an in-memory `ConcurrentHashMap<String, Boolean>` as a fast first-pass check before hitting Redis, reducing network round-trips for URLs seen very recently by that same worker. This is where `putIfAbsent`'s atomicity matters — it prevents two threads in the *same* worker's thread pool from both passing the check for the same URL.
2. **Distributed, cross-worker**: Redis `SETNX` (`SET key value NX`) is the source of truth. This is atomic at the Redis server level, so even if two different worker processes call it within microseconds of each other, only one gets `true`.

**This two-layer point is something to explicitly call out in interviews**: a single in-memory map is a common mistake people make when asked to "make this distributed" — it solves thread-safety but not distributed-safety. Building it this way, and being able to explain why a single `ConcurrentHashMap` is insufficient once you have more than one worker process, is one of the most valuable things this project teaches.

**Known limitation to state up front, not discover by accident:** RabbitMQ's default delivery guarantee is *at-least-once*, not *exactly-once*. A message can be redelivered (e.g., if a worker acknowledges late or crashes after processing but before ack). This means the dedup layer is not optional polish — it is the thing that makes redelivery safe. Without it, a redelivered message would cause duplicate crawling and duplicate Mongo writes. With it, a redelivered message is simply dropped at step 3 of the data flow, because the `SETNX` already succeeded the first time. This is the kind of thing to walk through explicitly when explaining the project.

### 5.3 Concurrency within a worker

- `ExecutorService` (fixed thread pool, e.g., size 10–20, tuned in testing) handles concurrent fetch/parse tasks within one worker.
- RabbitMQ consumer prefetch count is tuned to match pool capacity, so a worker doesn't pull far more messages than it can actively process (this avoids one worker hoarding work while sitting idle, and bounds memory use).
- `CompletableFuture` wraps each fetch task, allowing the consumer thread to hand off work and continue without blocking on a single page's network I/O.
- A `BlockingQueue` sits between "messages received" and "tasks dispatched to the pool" if a manual buffering layer is needed beyond what the RabbitMQ client + executor already provide (decision to be finalized during implementation — may be redundant given prefetch + thread pool already provide backpressure).

### 5.4 Resilience

- **Retries**: failed fetches (timeout, 5xx, connection reset) are retried up to 3 times with exponential backoff (e.g., 1s, 2s, 4s) before being dropped and logged.
- **Rate limiting**: per-domain limiter (simple sliding window or token bucket via Redis) caps requests per domain (e.g., max 5 req/sec to any single domain), so the crawler is a polite citizen and doesn't get IP-banned mid-demo.
- **Timeouts**: Jsoup connection/read timeout set explicitly (e.g., 5s) — an unbounded request can otherwise tie up a thread indefinitely.
- **Idempotent writes**: Mongo `url` unique index means even in the (mitigated but not theoretically impossible) case of a dedup race, a duplicate insert fails cleanly rather than creating duplicate documents.
- **Graceful worker shutdown**: in-flight tasks allowed to complete (or requeue) on shutdown signal, rather than abruptly dying mid-fetch.

### 5.5 Stopping conditions (bounding the crawl)

All four are implemented; all are configurable per crawl session via the `/crawl/start` payload.

1. **Depth limit** — `MAX_DEPTH`. Links found beyond this depth are not enqueued (the page they were found on may still be the depth-limit page itself, which is fetched/stored, just not expanded further).
2. **Page count cap** — atomic Redis counter checked before enqueueing new links; once hit, no further messages are published (in-flight messages still complete).
3. **Domain allowlist** — only links whose domain is in `allowedDomains` are followed.
4. **Dedup** — covered above; prevents redundant re-crawling of cyclic link structures.

Recommended defaults for demoing: `maxDepth: 2-3`, `maxPages: 500-1000`, single seed domain. This keeps a full demo run to single-digit minutes.

### 5.6 Search API

- `GET /search?q=<query>&limit=20` — runs a MongoDB `$text` search against the `pages` collection, sorted by `{ score: { $meta: "textScore" } }`.
- Response includes a generated snippet: locate the first match offset of a query term in `content`, return a ~200-character window around it.
- Empty results return `200 OK` with `"results": []`, not an error — no results is a valid, expected outcome.
- `GET /search?q=...` results are cached in Redis for a short TTL (e.g., 60s) keyed by the normalized query string, to demonstrate the caching layer with a real, defensible use case (rather than caching for caching's sake).

---

## 6. Tech Stack (final, v1)

| Layer | Choice | Notes |
|---|---|---|
| Language/runtime | Java 21 | |
| Framework | Spring Boot 3.x | Spring Web, Spring Data MongoDB |
| Message broker | RabbitMQ | See Section 8.1 for why over Kafka |
| Database | MongoDB | Document model fits page data well; native text index removes need for a separate search engine |
| Cache / dedup store | Redis | `SETNX` for dedup, also used for caching and rate-limit counters |
| HTML parsing | Jsoup | |
| Containerization | Docker, Docker Compose | Single-command bring-up of all services |
| Testing | JUnit 5, Mockito | Unit tests for dedup logic, retry logic, search ranking behavior at minimum |

All components above are open-source and run self-hosted in Docker at no cost (see cost breakdown discussed earlier — local Docker Compose has zero ongoing cost; only a public cloud deployment, which is out of scope, would incur cost).

---

## 7. Explicitly Deferred (Future Work — mention, don't build)

These are real, sensible extensions. Listing them shows awareness of the full problem space without inflating v1 scope:

- **Monitoring/observability**: Spring Boot Actuator, Micrometer, Prometheus, Grafana dashboards for queue depth, crawl throughput, error rates. Skipped for v1 to protect time for getting the harder concurrency/distributed-correctness pieces right.
- **Scheduled recrawling**: periodically re-crawl already-indexed pages to catch content updates (would tie into the Redis TTL on `seen:` keys — once a dedup key expires, the URL becomes eligible for recrawl naturally).
- **Kafka migration**: discussed and deliberately not chosen for v1 (Section 8.1); could be a "v2" rewrite specifically to demonstrate understanding of when streaming/replay semantics matter over simple task queuing.
- **JS-rendered page support**: headless browser integration (Playwright/Selenium) for SPA-heavy sites that Jsoup can't render.
- **Custom ranking**: TF-IDF or BM25 implemented from scratch instead of relying on MongoDB's built-in text score, if a deeper IR (information retrieval) story is wanted later.
- **Minimal frontend**: a single static HTML page hitting the search endpoint, purely for demo polish — not required to demonstrate any of the core backend concepts this project is built to show.
- **Multi-host deployment**: running workers across genuinely separate machines/cloud instances instead of co-located Docker containers on one host.

---

## 8. Key Design Decisions & Rationale

### 8.1 RabbitMQ over Kafka

Chosen because the workload is a classic task queue (each crawl job should be handled once, by one worker) rather than an event stream needing replay, multiple independent consumer groups, or very high sustained throughput. RabbitMQ's competing-consumers model maps directly onto "distribute crawl jobs across workers" with far less operational setup (no Zookeeper/KRaft, simpler config) than Kafka requires. Kafka remains a legitimate alternative and is noted as a considered-and-rejected option — the reasoning itself is a valid thing to discuss in an interview.

### 8.2 Why dedup needs two layers, not one

Documented in Section 5.2. The short version: in-memory structures are scoped to a single JVM/process; once you run multiple worker instances (the entire point of "distributed" in this project's name), you need a shared, atomic check that all workers see — hence Redis `SETNX` as the real dedup authority, with the in-memory map as a local fast-path optimization only.

### 8.3 Why MongoDB over a dedicated search engine (e.g., Elasticsearch)

MongoDB's native text index gives "good enough" relevance ranking (term frequency, field weighting) without adding an entire second stateful service to operate, configure, and explain. Elasticsearch would be the right call at real scale or with more sophisticated ranking needs, but would add operational surface area disproportionate to what this project needs to prove.

### 8.4 Why bounded crawling (depth/domain/page caps) is a feature, not a limitation

An unbounded crawler is both impractical to demo (could run for hours) and unkind to whatever sites it hits. Treating the bounding logic as a first-class feature (configurable per crawl session) rather than a hardcoded afterthought is itself a small but real piece of system design worth mentioning.

---

## 9. Success Criteria / Definition of Done

- [ ] `docker compose up` brings up all services (Spring Boot workers ×N, RabbitMQ, MongoDB, Redis) with no manual steps.
- [ ] `POST /crawl/start` with a real seed URL successfully crawls and indexes pages, observable growing in MongoDB.
- [ ] Running with 3 worker instances simultaneously demonstrably distributes work (verified via logs showing different worker IDs processing different URLs, and via RabbitMQ's management UI showing consumer distribution).
- [ ] Deliberately publishing the same URL message twice (simulating RabbitMQ redelivery) results in exactly one Mongo document, not two — proving dedup correctness, not just assuming it.
- [ ] Killing a worker mid-crawl does not corrupt state or stop the overall crawl (remaining workers continue; the killed worker's unacked message gets redelivered and reprocessed safely, per the point above).
- [ ] `GET /search?q=<term>` returns relevant, ranked results with working snippets for at least one fully-crawled domain.
- [ ] Core dedup, retry, and search ranking logic covered by JUnit/Mockito tests.
- [ ] Author can verbally walk through every component, every failure mode in this PRD, and every design decision in Section 8, without notes.

The last item is, honestly, the most important one for your actual goal. Everything above it is in service of being able to do that truthfully.
