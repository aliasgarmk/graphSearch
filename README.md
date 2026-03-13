# Graph Search

A Java-based document search engine that builds a directed word graph from a corpus of text files and provides a web UI to search documents by keyword, ranked by frequency.

## Overview

Graph Search processes text files in three sequential phases:

1. **Phase 1 — Graph Construction**: Reads all `.txt` files in a directory, detects common prefixes and postfixes, stems each word, and builds an in-memory directed weighted word graph.
2. **Phase 2 — Persistence**: Saves the graph, affixes, documents, and word occurrence frequencies to a PostgreSQL database.
3. **Phase 3 — Search Server**: Starts an embedded HTTP server exposing a REST API and a browser-based search UI.

---

## Architecture

```
Text Files (D:\Text Data)
        │
        ▼
┌──────────────────────────────────────┐
│  FileReader (interface)               │  ── reads files, extracts words
│  └── LocalFileReader (v1 impl)        │
└────────┬─────────────────────────────┘
         │
         ▼
┌──────────────────────────┐
│  PrefixPostfixDetector   │  ── finds strings appearing ≥500× at word
│                          │     start (prefix) or end (postfix)
└────────┬─────────────────┘
         │
         ▼
┌──────────────────┐
│   WordCleaner    │  ── strips longest matching prefix/postfix to produce stem
└────────┬─────────┘
         │
         ▼
┌──────────────────┐
│   WordGraph      │  ── nodes=stems, directed edges=bigrams, weight=co-occurrence count
│                  │     wordMap: originalWord → GraphNode
└────────┬─────────┘
         │
         ▼
┌──────────────────┐
│  GraphRepository  │  ── batch-inserts graph, affixes, documents, word_occurrence
└────────┬─────────┘
         │
         ▼
┌──────────────────┐
│   WebServer      │  ── Javalin/Jetty REST API + static search UI
└──────────────────┘
```

---

## Prerequisites

- **Java 21+**
- **Maven 3.9+**
- **PostgreSQL** (tested on 18.x, running on port 5433)

---

## Setup

### 1. Create the database

Connect to PostgreSQL and run:

```sql
CREATE DATABASE graphsearch;
```

The schema (6 tables) is created automatically on first run via `schema.sql`.

### 2. Configure the application

Edit [src/main/resources/application.properties](src/main/resources/application.properties):

```properties
# PostgreSQL connection
db.url=jdbc:postgresql://localhost:5433/graphsearch
db.username=postgres
db.password=your_password

# HikariCP connection pool
db.pool.size=10
db.pool.connection.timeout.ms=30000
db.pool.idle.timeout.ms=600000
db.pool.max.lifetime.ms=1800000

# Persistence batch size (rows per JDBC batch flush)
db.batch.size=500

# Web server
server.port=7070
```

### 3. Build

```bash
mvn clean package
```

This produces `target/graph-search-1.0-SNAPSHOT.jar` (fat JAR with all dependencies bundled).

### 4. Run

```bash
java -jar target/graph-search-1.0-SNAPSHOT.jar [dataDirectory] [threshold] [readerType]
```

| Argument        | Default          | Description                                           |
|-----------------|------------------|-------------------------------------------------------|
| `dataDirectory` | `D:\Text Data`   | Directory containing `.txt` files to index            |
| `threshold`     | `500`            | Minimum occurrences for prefix/postfix detection      |
| `readerType`    | `local`          | File reader backend (`local`; others exit with error) |

**Example:**
```bash
java -jar target/graph-search-1.0-SNAPSHOT.jar "D:\Text Data" 500 local
```

---

## Usage

Once the application is running, open your browser and navigate to:

```
http://localhost:7070
```

Type a word into the search box and press **Enter** or click **Search**. Results are displayed as cards showing:
- Document filename (click to open full document)
- Occurrence count badge
- A text snippet with the search term highlighted

---

## REST API

| Method | Endpoint                  | Description                                      |
|--------|---------------------------|--------------------------------------------------|
| GET    | `/api/search?q={word}`    | Returns JSON array of search results, sorted by frequency descending |
| GET    | `/api/document/{id}`      | Returns raw text content of a document           |

### Search response format

```json
[
  {
    "documentId": 42,
    "filename": "example.txt",
    "filepath": "D:\\Text Data\\example.txt",
    "frequency": 317,
    "snippet": "…context around the matched word…"
  }
]
```

---

## Database Schema

| Table             | Description                                                  |
|-------------------|--------------------------------------------------------------|
| `graph_node`      | One row per unique stemmed word                              |
| `graph_edge`      | Directed bigram edges with co-occurrence weight              |
| `word_map`        | Maps every original word form to its stem node              |
| `affix`           | Detected prefixes and postfixes                              |
| `document`        | Indexed text files (filename + filepath)                     |
| `word_occurrence` | Per-document frequency of each stemmed word                  |

---

## Project Structure

```
GraphSearch/
├── docs/
│   ├── HLD.md                          # High Level Design
│   └── LLD.md                          # Low Level Design
├── src/main/
│   ├── java/com/graphsearch/
│   │   ├── App.java                    # Entry point — orchestrates all 3 phases
│   │   ├── filereader/
│   │   │   ├── FileReader.java         # Interface — file reading contract
│   │   │   └── LocalFileReader.java    # Local filesystem implementation
│   │   ├── processing/
│   │   │   ├── PrefixPostfixDetector.java  # Detects common affixes
│   │   │   └── WordCleaner.java            # Strips affixes to produce stems
│   │   ├── graph/
│   │   │   ├── GraphNode.java          # Immutable node (stemmed word)
│   │   │   ├── GraphEdge.java          # Directed edge with AtomicInteger weight
│   │   │   ├── WordGraph.java          # Thread-safe graph (ConcurrentHashMap)
│   │   │   └── GraphBuilder.java       # Two-pass parallel graph construction
│   │   ├── db/
│   │   │   ├── DatabaseConfig.java     # HikariCP connection pool setup
│   │   │   ├── SchemaInitializer.java  # Runs schema.sql on startup
│   │   │   └── GraphRepository.java    # Batch-persists graph to PostgreSQL
│   │   ├── search/
│   │   │   ├── SearchResult.java       # Result record (id, filename, frequency, snippet)
│   │   │   ├── SnippetExtractor.java   # Extracts text context around a keyword
│   │   │   └── SearchService.java      # Query logic: stem → DB lookup → snippets
│   │   └── web/
│   │       └── WebServer.java          # Javalin HTTP server with routes
│   └── resources/
│       ├── application.properties      # DB, pool, batch, server configuration
│       ├── schema.sql                  # PostgreSQL DDL
│       ├── logback.xml                 # Logging configuration
│       └── public/
│           └── index.html              # Browser search UI
└── pom.xml                             # Maven build (Java 21, shade plugin)
```

---

## Key Design Decisions

| Decision | Choice | Rationale |
|----------|--------|-----------|
| Graph storage | In-memory `ConcurrentHashMap` during build | Fastest for batch ingestion; then persisted to DB |
| Thread safety | `ConcurrentHashMap.compute()` + `AtomicInteger` | Lock-free edge upserts under parallel file processing |
| Parallelism | `ExecutorService` with `availableProcessors()` threads | Saturates CPU for both Pass 1 (word collection) and Pass 2 (graph build) |
| Affix detection | Substring scan ≥ threshold occurrences at word boundary | Simple, corpus-driven — no hardcoded linguistic rules |
| Stemming | Strip longest prefix then longest postfix | Deterministic, reversible, tunable via threshold |
| Persistence | JDBC batch inserts, single transaction | Minimises round-trips; atomic commit or full rollback |
| Search ranking | `ORDER BY frequency DESC` in SQL | Word occurrence count is the relevance signal |
| Snippet extraction | Scan file lines, return ±200 chars around first match | Intuitive preview using original (un-stemmed) query word |

---

## Dependencies

| Library | Version | Purpose |
|---------|---------|---------|
| SLF4J API | 2.0.16 | Logging facade |
| Logback Classic | 1.5.12 | Logging implementation |
| PostgreSQL JDBC | 42.7.4 | Database connectivity |
| HikariCP | 5.1.0 | Connection pooling |
| Javalin | 6.3.0 | Embedded HTTP server (Jetty) |
| Jackson Databind | 2.17.2 | JSON serialisation |

---

## Logs

The application logs to the console with timestamps and thread names. Key log output includes:

- Build time and graph statistics (nodes, edges, word map size)
- Top 10 edges by co-occurrence weight
- Top 10 nodes by total outgoing weight
- Persistence time
- Server startup URL

Example:
```
10:23:45.123 [main] INFO  c.g.App - Build time: 4,217 ms
10:23:45.124 [main] INFO  c.g.App -   Nodes=82,341, Edges=1,204,876, WordMap=310,092
10:23:45.125 [main] INFO  c.g.App - Persistence time: 18,443 ms
10:23:45.891 [main] INFO  c.g.web.WebServer - Graph Search UI is running at http://localhost:7070
```
