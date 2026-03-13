# Graph Search — Low Level Design (LLD)

## 1. Overview

This document describes the internal design of each implemented component. It covers class responsibilities, method contracts, data models, and the PostgreSQL schema.

**Technology stack:**
- Java 21
- Maven 3.9 (maven-shade-plugin fat JAR)
- SLF4J 2.0.16 + Logback 1.5.12
- PostgreSQL 42.7.4 JDBC driver + HikariCP 5.1.0
- Javalin 6.3.0 (embedded Jetty) + Jackson 2.17.2

---

## 2. Component Breakdown

### 2.1 FileReader (interface)

Common contract for all file-reading backends. `GraphBuilder` depends on this interface, not any concrete implementation.

**Interface:** `com.graphsearch.filereader.FileReader`

```java
public interface FileReader {
    List<Path> getFiles(String sourceLocation) throws IOException;
    List<String> readWords(Path fileRef) throws IOException;
    List<String> readAllWords(String sourceLocation) throws IOException;
}
```

| Method | Description |
|---|---|
| `getFiles` | Returns all file references under the given location (recursive) |
| `readWords` | Reads one file and returns its words in document order, lowercased |
| `readAllWords` | Convenience: combines `getFiles` + `readWords` for a full directory scan |

**Implemented by:** `LocalFileReader` (v1). Additional backends (S3, GCS, Azure) can be added by implementing this interface and registering them in `App.createFileReader`.

---

### 2.2 LocalFileReader

Local filesystem implementation of `FileReader`.

**Class:** `com.graphsearch.filereader.LocalFileReader implements FileReader`

**Responsibilities:**
- Walk the directory tree recursively (`Files.walk`)
- For each file, extract alphabetic tokens via regex `[a-zA-Z]+`
- Lowercase all words before returning

---

### 2.3 PrefixPostfixDetector

Identifies common prefixes and postfixes in a word corpus by frequency.

**Class:** `com.graphsearch.processing.PrefixPostfixDetector`

**Constants:** `MIN_LENGTH = 2`, `MAX_LENGTH = 10`

**Algorithm:**
1. For each word, generate all leading substrings of length 2–10 → increment prefix counter
2. For each word, generate all trailing substrings of length 2–10 → increment postfix counter
3. Any substring with count ≥ `threshold` is added to the corresponding set

**Result type:**

```java
public record DetectionResult(Set<String> prefixes, Set<String> postfixes)
```

**Method:**

```java
public DetectionResult detect(List<String> words, int threshold)
```

---

### 2.4 WordCleaner

Strips the longest matching prefix and then the longest matching postfix from a word to produce a canonical stem.

**Class:** `com.graphsearch.processing.WordCleaner`

**Constructor:** Accepts `Set<String> prefixes, Set<String> postfixes`. Sorts both sets by length descending at construction time so the first match found is always the longest.

**Stemming rules:**
1. Find the longest prefix that the word starts with → strip it
2. On the remaining string, find the longest postfix it ends with → strip it
3. If stripping would produce an empty string, skip that affix (guard against over-stripping)

**Method:**

```java
public String clean(String word)
```

Returns the stemmed word. Input is assumed to be already lowercased.

---

### 2.4 Graph Data Model

**`GraphNode`** — `com.graphsearch.graph.GraphNode`

Immutable value object representing a stemmed word.

```java
public final class GraphNode {
    private final String word;   // stemmed, lowercased
    // equals/hashCode on word
}
```

**`GraphEdge`** — `com.graphsearch.graph.GraphEdge`

Directed edge between two nodes with a thread-safe co-occurrence weight.

```java
public final class GraphEdge {
    private final GraphNode from;
    private final GraphNode to;
    private final AtomicInteger weight;   // initialized to 1; incrementAndGet() for upserts
}
```

**`WordGraph`** — `com.graphsearch.graph.WordGraph`

Thread-safe in-memory graph backed by three `ConcurrentHashMap`s.

```java
public class WordGraph {
    // stem → GraphNode
    private final ConcurrentHashMap<String, GraphNode> nodes;

    // "fromWord|toWord" → GraphEdge
    private final ConcurrentHashMap<String, GraphEdge> edges;

    // originalWord → GraphNode  (many-to-one: multiple forms map to same node)
    private final ConcurrentHashMap<String, GraphNode> wordMap;

    public GraphNode getOrAddNode(String stem)
    public void registerOriginalWord(String originalWord, GraphNode node)
    public void addOrIncrementEdge(GraphNode from, GraphNode to)
    // uses ConcurrentHashMap.compute() for atomic edge upsert
}
```

---

### 2.5 GraphBuilder

Orchestrates the two-pass parallel graph construction pipeline.

**Class:** `com.graphsearch.graph.GraphBuilder`

**Constructor:** `GraphBuilder(FileReader fileReader, int threshold)`

**Result type:**

```java
public record BuildResult(
    WordGraph graph,
    PrefixPostfixDetector.DetectionResult detection,
    Map<Path, Map<String, Integer>> fileWordCounts  // stem → frequency per file
)
```

**Build flow (`build(String directoryPath)`):**

```
Pass 1 — parallel word collection
  For each .txt file (via ExecutorService, availableProcessors() threads):
    FileReader.readWords(file) → flat word list
  Merge all words → run PrefixPostfixDetector → DetectionResult
  Construct WordCleaner from DetectionResult

Pass 2 — parallel graph construction
  For each .txt file (same thread pool):
    processFile(file, graph, cleaner):
      For each consecutive word pair (w1, w2):
        stem1 = cleaner.clean(w1)
        stem2 = cleaner.clean(w2)
        graph.getOrAddNode(stem1), graph.getOrAddNode(stem2)
        graph.registerOriginalWord(w1, node1)
        graph.addOrIncrementEdge(node1, node2)
        wordCounts.merge(stem1, 1, Integer::sum)

Return BuildResult(graph, detection, fileWordCounts)
```

---

### 2.6 DatabaseConfig

Loads connection settings from `application.properties` on the classpath and initializes a HikariCP connection pool.

**Class:** `com.graphsearch.db.DatabaseConfig`

**Configuration properties read:**

| Property | Description |
|---|---|
| `db.url` | JDBC URL (e.g., `jdbc:postgresql://localhost:5433/graphsearch`) |
| `db.username` | Database username |
| `db.password` | Database password |
| `db.pool.size` | Maximum pool size (default 10) |
| `db.pool.connection.timeout.ms` | Connection timeout ms |
| `db.pool.idle.timeout.ms` | Idle connection timeout ms |
| `db.pool.max.lifetime.ms` | Max connection lifetime ms |
| `db.batch.size` | JDBC batch flush size for persistence |

**Methods:**

```java
public DataSource getDataSource()
public int getBatchSize()
public void close()   // shuts down the HikariCP pool
```

---

### 2.7 SchemaInitializer

Creates the PostgreSQL schema on startup if tables do not already exist.

**Class:** `com.graphsearch.db.SchemaInitializer`

Reads `schema.sql` from the classpath, splits on `;`, and executes each non-empty, non-comment statement.

**Method:**

```java
public void initialize() throws SQLException
```

---

### 2.8 PostgreSQL Schema

Six tables created by `schema.sql`:

```sql
-- Stemmed word nodes
CREATE TABLE IF NOT EXISTS graph_node (
    id    SERIAL PRIMARY KEY,
    word  VARCHAR(255) NOT NULL,
    CONSTRAINT uq_graph_node_word UNIQUE (word)
);

-- Directed bigram edges with co-occurrence weight
CREATE TABLE IF NOT EXISTS graph_edge (
    id           SERIAL PRIMARY KEY,
    from_node_id INTEGER NOT NULL REFERENCES graph_node(id) ON DELETE CASCADE,
    to_node_id   INTEGER NOT NULL REFERENCES graph_node(id) ON DELETE CASCADE,
    weight       INTEGER NOT NULL DEFAULT 1,
    CONSTRAINT uq_graph_edge UNIQUE (from_node_id, to_node_id)
);

-- Maps every original word form to its stem node
CREATE TABLE IF NOT EXISTS word_map (
    id            SERIAL PRIMARY KEY,
    original_word VARCHAR(255) NOT NULL,
    node_id       INTEGER NOT NULL REFERENCES graph_node(id) ON DELETE CASCADE,
    CONSTRAINT uq_word_map_original UNIQUE (original_word)
);

-- Detected prefixes and postfixes
CREATE TABLE IF NOT EXISTS affix (
    id    SERIAL PRIMARY KEY,
    value VARCHAR(50) NOT NULL,
    type  VARCHAR(10) NOT NULL CHECK (type IN ('PREFIX', 'POSTFIX')),
    CONSTRAINT uq_affix UNIQUE (value, type)
);

-- Indexed text files
CREATE TABLE IF NOT EXISTS document (
    id       SERIAL PRIMARY KEY,
    filename VARCHAR(500)  NOT NULL,
    filepath VARCHAR(1000) NOT NULL,
    CONSTRAINT uq_document_path UNIQUE (filepath)
);

-- Per-document frequency of each stemmed word
CREATE TABLE IF NOT EXISTS word_occurrence (
    id          SERIAL PRIMARY KEY,
    node_id     INTEGER NOT NULL REFERENCES graph_node(id)   ON DELETE CASCADE,
    document_id INTEGER NOT NULL REFERENCES document(id)     ON DELETE CASCADE,
    frequency   INTEGER NOT NULL DEFAULT 1,
    CONSTRAINT uq_word_doc UNIQUE (node_id, document_id)
);
```

---

### 2.9 GraphRepository

Truncates all tables and batch-inserts the full graph in a single JDBC transaction.

**Class:** `com.graphsearch.db.GraphRepository`

**Method:**

```java
public void save(WordGraph graph,
                 PrefixPostfixDetector.DetectionResult detection,
                 Map<Path, Map<String, Integer>> fileWordCounts)
        throws SQLException
```

**Insertion order (within one transaction):**
1. `TRUNCATE graph_node, document, affix RESTART IDENTITY CASCADE` (cascades to all dependent tables)
2. Insert `graph_node` rows → collect `word → id` map
3. Insert `graph_edge` rows (batch)
4. Insert `word_map` rows (batch)
5. Insert `affix` rows (batch)
6. Insert `document` rows → collect `filepath → id` map
7. Aggregate `fileWordCounts` from original-word counts to stem counts, then insert `word_occurrence` rows (batch)

Batch size is configurable via `db.batch.size` (default 500). On any exception the entire transaction is rolled back.

---

### 2.10 Search Data Model

```java
public record SearchResult(
    int    documentId,
    String filename,
    String filepath,
    int    frequency,
    String snippet
)
```

`SearchResult` is serialised to JSON by Jackson and returned to the browser.

---

### 2.11 SnippetExtractor

Extracts a short text excerpt from a file around the first occurrence of a query word.

**Class:** `com.graphsearch.search.SnippetExtractor`

**Constants:** `CONTEXT_BEFORE = 60`, `CONTEXT_AFTER = 140`

**Algorithm:**
1. Read the file line by line
2. Find the first line containing the query word (case-insensitive)
3. Extract up to 60 characters before the match and 140 after
4. Prepend `…` if the snippet is not at the start of the line
5. Append `…` if the snippet does not reach the end of the line

Returns empty string if the file cannot be read or no match is found.

**Method:**

```java
public String extract(String filepath, String queryWord)
```

---

### 2.12 SearchService

Core search logic for Phase 3. Rebuilds `WordCleaner` from the `affix` table at construction time to ensure query stemming is consistent with ingestion stemming.

**Class:** `com.graphsearch.search.SearchService`

**Constructor:** `SearchService(DataSource dataSource) throws SQLException`
Loads all rows from `affix` table → reconstructs `WordCleaner`.

**Search flow:**

```
query (raw string)
  │
  ▼
rawQuery = query.strip().toLowerCase()
stem     = wordCleaner.clean(rawQuery)
  │
  ▼
SQL:
  SELECT d.id, d.filename, d.filepath, wo.frequency
  FROM   word_occurrence wo
  JOIN   graph_node n  ON wo.node_id     = n.id
  JOIN   document   d  ON wo.document_id = d.id
  WHERE  n.word = ?          -- stem
  ORDER  BY wo.frequency DESC
  │
  ▼
For each row: snippetExtractor.extract(filepath, rawQuery)
  │
  ▼
List<SearchResult>
```

**Methods:**

```java
public List<SearchResult> search(String query) throws SQLException
public String getDocumentContent(int documentId) throws SQLException, IOException
```

`getDocumentContent` reads the full file from disk using the `filepath` stored in the `document` table.

---

### 2.13 WebServer

Embedded HTTP server using Javalin 6.3.0 (backed by Jetty).

**Class:** `com.graphsearch.web.WebServer`

**Static files:** Served from `/public` on the classpath (`Location.CLASSPATH`). Handles `GET /` → `index.html`.

**Routes:**

| Method | Path | Handler |
|---|---|---|
| `GET` | `/api/search?q={word}` | Returns `List<SearchResult>` as JSON, sorted by frequency |
| `GET` | `/api/document/{id}` | Returns raw file content as `text/plain; charset=utf-8` |

**Error handling:**
- Blank or missing `q` parameter → returns empty JSON array `[]`
- Non-integer `{id}` → HTTP 400 Bad Request
- Any unhandled exception → HTTP 500 Internal Server Error (logged at ERROR level)

---

### 2.14 App (Entry Point)

**Class:** `com.graphsearch.App`

Orchestrates all three phases in sequence:

```
Phase 1: GraphBuilder.build(dataDir)          → BuildResult
Phase 2: GraphRepository.save(...)            → PostgreSQL
Phase 3: new WebServer(searchService, port)   → keeps JVM alive via Jetty threads
```

**CLI arguments:**

| Position | Default | Description |
|---|---|---|
| `args[0]` | `D:\Text Data` | Directory containing `.txt` files |
| `args[1]` | `500` | Prefix/postfix detection threshold |
| `args[2]` | `local` | File reader type (`local`; others log an error and exit) |

**File reader selection (`createFileReader`):**

```java
private static FileReader createFileReader(String readerType) {
    return switch (readerType) {
        case "local" -> new LocalFileReader();
        default -> {
            log.error("File reader '{}' is not supported. Implementation is in progress.", readerType);
            yield null;   // main() returns immediately on null
        }
    };
}
```

Adding a new backend requires: (1) implementing `FileReader`, (2) adding a `case` here.

The `DatabaseConfig` (HikariCP pool) is intentionally not closed after Phase 2 — the pool is reused by `SearchService` throughout Phase 3.

---

## 3. Data Flow Summary

### Batch Ingestion (Phase 1 + 2)

```
.txt files
  └─▶ FileReader.readWords()  [LocalFileReader in v1]
        └─▶ PrefixPostfixDetector.detect()  → DetectionResult (prefixes + postfixes)
              └─▶ WordCleaner (built from DetectionResult)
                    └─▶ GraphBuilder.processFile() [parallel, per file]
                          └─▶ WordGraph (ConcurrentHashMap, in-memory)
                                └─▶ GraphRepository.save()  [single JDBC transaction]
                                      └─▶ PostgreSQL (6 tables)
```

### Search (Phase 3)

```
Browser: GET /api/search?q=word
  └─▶ WebServer
        └─▶ SearchService.search(query)
              ├─▶ WordCleaner.clean(query)  → stem
              ├─▶ SQL JOIN: word_occurrence + graph_node + document
              └─▶ SnippetExtractor.extract(filepath, rawQuery)  [per result]
                    └─▶ List<SearchResult> (JSON)
```

---

## 4. Error Handling

| Scenario | Handling |
|---|---|
| File read fails during ingestion | Exception propagates; build aborts |
| DB write fails | Full transaction rollback; exception re-thrown; `DatabaseConfig` closed |
| PostgreSQL unavailable at startup | `HikariCP` throws on first `getConnection()`; app exits with stack trace |
| Search query returns no results | Empty `List<SearchResult>` returned; browser shows "No documents found" |
| DB unavailable during search | `SearchService` throws `SQLException`; `WebServer` global handler returns HTTP 500 |
| File missing at snippet extraction | `SnippetExtractor` returns empty string; result card shows "No preview available" |
| Non-integer document ID | `WebServer` returns HTTP 400 |

---

## 5. Configuration Reference

All settings are in `src/main/resources/application.properties` (bundled into the fat JAR at build time).

| Property | Description | Default |
|---|---|---|
| `db.url` | JDBC connection URL | `jdbc:postgresql://localhost:5433/graphsearch` |
| `db.username` | Database username | `postgres` |
| `db.password` | Database password | _(set per environment)_ |
| `db.pool.size` | HikariCP max pool size | `10` |
| `db.pool.connection.timeout.ms` | Pool connection timeout | `30000` |
| `db.pool.idle.timeout.ms` | Idle connection eviction timeout | `600000` |
| `db.pool.max.lifetime.ms` | Max connection lifetime | `1800000` |
| `db.batch.size` | Rows per JDBC batch flush | `500` |
| `server.port` | HTTP server port | `7070` |

**Note:** After changing `application.properties`, run `mvn clean package` to rebuild the fat JAR so the updated file is bundled.

---

## 6. Open Items

| # | Item | Notes |
|---|---|---|
| 1 | Cloud storage adapters | GCS, S3, Azure not implemented; only local FS in v1 |
| 2 | Multi-word / phrase search | Current search handles one word at a time |
| 3 | Incremental re-indexing | Full truncate-and-rebuild on every run; no delta updates |
| 4 | Pagination | Search returns all matching documents; no limit/offset |
| 5 | Authentication on search API | Out of scope v1 |
| 6 | Graph traversal search | `graph_edge` is stored but not used by current SQL search; could enable BFS/Dijkstra ranking in future |
