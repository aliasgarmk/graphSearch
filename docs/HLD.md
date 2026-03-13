# Graph Search — High Level Design (HLD)

## 1. Purpose

Graph Search is a document indexing and search system that builds a directed word co-occurrence graph from a local corpus of text files and exposes a web-based search interface. Given a search term, it returns all documents containing that word ranked by frequency.

---

## 2. System Context

```
┌─────────────────────────────────────────────────────────────────────────┐
│                          GRAPH SEARCH SYSTEM                            │
│                                                                         │
│   ┌──────────────┐     ┌──────────────────────────┐                    │
│   │  Local .txt  │────▶│  Batch Ingestion Pipeline │                    │
│   │  Files       │     │  (Phase 1 + Phase 2)      │                    │
│   └──────────────┘     └────────────┬─────────────┘                    │
│                                      │                                  │
│                          ┌───────────▼──────────┐                      │
│                          │     PostgreSQL DB     │                      │
│                          │  (graph + documents)  │                      │
│                          └───────────┬──────────┘                      │
│                                      │                                  │
│   ┌──────────┐     ┌─────────────────▼──────────┐                      │
│   │   User   │────▶│     Search Pipeline          │                     │
│   │ (Browser)│◀────│     (Phase 3 — Javalin)      │                     │
│   └──────────┘     └────────────────────────────┘                      │
└─────────────────────────────────────────────────────────────────────────┘
```

---

## 3. Pipelines

### 3.1 Batch Ingestion Pipeline (Phase 1 + Phase 2)

Runs once on application startup to index the text corpus and persist the results to PostgreSQL.

**Flow:**

```
[Local File System — D:\Text Data]
        │
        ▼
   LocalFileReader
        │  (reads .txt files recursively; extracts lowercase words via regex [a-zA-Z]+)
        ▼
  PrefixPostfixDetector
        │  (counts substrings 2–10 chars at word start/end; marks those ≥ threshold as affixes)
        ▼
   WordCleaner
        │  (strips longest matching prefix then longest postfix from each word → stem)
        ▼
   GraphBuilder (parallel, two-pass)
        │  Pass 1: parallel word collection + affix detection across all files
        │  Pass 2: parallel per-file graph construction using stems
        │
        ├──── WordGraph (in-memory, ConcurrentHashMap)
        │       nodes  : stem → GraphNode
        │       edges  : "from|to" → GraphEdge (AtomicInteger weight)
        │       wordMap: originalWord → GraphNode
        │
        └──── fileWordCounts: Map<Path, Map<stem, frequency>>
                │
                ▼
         GraphRepository
                │  (JDBC batch inserts, single transaction)
                ▼
         PostgreSQL (graphsearch DB)
```

**Key components:**

| Component | Responsibility |
|---|---|
| `LocalFileReader` | Reads `.txt` files, extracts alphabetic words, lowercases them |
| `PrefixPostfixDetector` | Identifies common affixes by counting their occurrence at word boundaries |
| `WordCleaner` | Strips affixes from each word to produce a canonical stem |
| `GraphBuilder` | Two-pass parallel construction; thread-safe via `ConcurrentHashMap` + `AtomicInteger` |
| `WordGraph` | In-memory directed graph: nodes=stems, edges=bigrams, weights=co-occurrence counts |
| `SchemaInitializer` | Creates the 6 PostgreSQL tables on startup if not present |
| `GraphRepository` | Truncates and batch-inserts all graph data in a single transaction |

---

### 3.2 Search Pipeline (Phase 3)

Handles live user search queries at runtime via an embedded HTTP server.

**Flow:**

```
User types word in browser
        │
        ▼
  GET /api/search?q={word}
        │
        ▼
  SearchService
        │  1. Lowercase + strip → stem  (WordCleaner rebuilt from affix table)
        │  2. SQL: SELECT document, frequency FROM word_occurrence
        │          JOIN graph_node WHERE word = stem
        │          ORDER BY frequency DESC
        │  3. SnippetExtractor: scan file lines for first match, return ±200 chars
        ▼
  JSON response → browser renders result cards
```

**Key components:**

| Component | Responsibility |
|---|---|
| `WebServer` | Javalin/Jetty embedded server; serves static UI and REST routes |
| `SearchService` | Query pre-processing, DB lookup, snippet attachment |
| `SnippetExtractor` | Reads file from disk, finds first occurrence of query word, returns context |

---

## 4. Shared Component: PostgreSQL Database

Central data store. All ingestion writes and all search reads flow through here.

| Table | Written by | Read by |
|---|---|---|
| `graph_node` | `GraphRepository` | `SearchService` |
| `graph_edge` | `GraphRepository` | (available for future graph traversal) |
| `word_map` | `GraphRepository` | (available for fuzzy/variant lookup) |
| `affix` | `GraphRepository` | `SearchService` (WordCleaner rebuild) |
| `document` | `GraphRepository` | `SearchService` |
| `word_occurrence` | `GraphRepository` | `SearchService` (frequency + ranking) |

**Technology:** PostgreSQL 18, accessed via JDBC (HikariCP connection pool, configurable batch size).

---

## 5. Data Sources

| Source | Type | Status |
|---|---|---|
| Local File System | `.txt` files on disk | Implemented |
| Google Cloud Storage | GCS Bucket | Not implemented |
| AWS S3 | Object store | Not implemented |
| Azure Blob Storage | Blob store | Not implemented |

Only local file system ingestion is implemented in the current version. Cloud storage adapters were identified as future extensions in the original design but are out of scope for v1.

---

## 6. Key Design Decisions

| Decision | Choice | Rationale |
|---|---|---|
| In-memory graph during build | `ConcurrentHashMap` + `AtomicInteger` | Fastest for batch ingestion; avoids DB round-trips during construction |
| Parallel file processing | `ExecutorService` with `availableProcessors()` threads | Saturates CPU for both affix detection and graph build passes |
| Affix detection | Corpus-driven substring counting (≥ threshold) | No hardcoded linguistic rules; adapts to the actual corpus |
| Stemming | Strip longest prefix then longest postfix | Deterministic, reversible, tunable via threshold argument |
| Graph DB | PostgreSQL (relational) | Available, familiar; relational joins sufficient for frequency-ranked search |
| Search ranking | `ORDER BY frequency DESC` in SQL | Word occurrence count is the primary relevance signal |
| Search pre-processing | Same `WordCleaner` logic as ingestion (loaded from `affix` table) | Ensures query stem matches indexed stems |
| Snippet extraction | Scan original file on disk; return ±200 chars around first match | Simple, intuitive; uses original query word (not stem) for highlighting |
| Web server | Javalin 6.3.0 (embedded Jetty) | Zero-config embedded server; static file serving + REST API in one |

---

## 7. Non-Functional Characteristics (Actual)

| NFR | Observation |
|---|---|
| Build throughput | Parallel across all CPU cores; tested on 24-core machine |
| Persistence | Single JDBC transaction with batch inserts (default 500 rows/batch) |
| Search latency | Single SQL query + file read per request; sub-second on local disk |
| Concurrency (search) | HikariCP pool (default size 10) handles concurrent requests |
| Fault tolerance | Build failure rolls back entire DB transaction; search errors return HTTP 500 |

---

## 8. Out of Scope (v1)

- Authentication and authorization on the search API
- Cloud storage adapters (GCS, S3, Azure)
- Event-driven real-time graph updates
- Dead-letter queue / message broker integration
- Search result caching
- Graph traversal-based search (BFS/Dijkstra) — current search is SQL lookup by stem
- Pagination of search results
- Multi-word / phrase search

---

## 9. Resolved Design Questions

| Question | Resolution |
|---|---|
| Graph DB technology? | PostgreSQL (relational, 6-table schema) |
| Search algorithm strategy? | SQL frequency lookup: `WHERE node.word = stem ORDER BY frequency DESC` |
| Same Pre-Processor for ingestion and search? | Yes — `WordCleaner` is rebuilt from `affix` table at `SearchService` startup |
| Batch ingestion one-time or scheduled? | One-time on application startup; re-run by restarting the JAR |
| Source file format? | Plain text (`.txt`); words extracted via regex `[a-zA-Z]+` |
