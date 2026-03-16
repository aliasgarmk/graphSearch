package com.graphsearch.search;

import com.graphsearch.processing.WordCleaner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Core search logic for Phase 3.
 *
 * <p>At construction time the affix lists are loaded from the {@code affix} table so
 * queries are pre-processed with the same {@link WordCleaner} that was used during
 * ingestion — ensuring consistent stemming.
 *
 * <p>Search flow:
 * <ol>
 *   <li>Lowercase and clean (stem) the user's query word.</li>
 *   <li>Look up the stem in {@code graph_node}.</li>
 *   <li>JOIN {@code word_occurrence} → {@code document} to get all files that contain
 *       the stem, plus their frequency counts.</li>
 *   <li>Sort by frequency descending.</li>
 *   <li>For each result, extract a text snippet from the file using the original
 *       (un-stemmed) query word so the highlighted excerpt is intuitive.</li>
 * </ol>
 */
public class SearchService {

    private static final Logger log = LoggerFactory.getLogger(SearchService.class);

    private final DataSource  dataSource;
    private final WordCleaner wordCleaner;

    public SearchService(DataSource dataSource) throws SQLException {
        this.dataSource  = dataSource;
        this.wordCleaner = buildWordCleaner(dataSource);
        log.info("SearchService initialised.");
    }

    // =========================================================================
    // Public API
    // =========================================================================

    /**
     * Searches for documents containing {@code query}, sorted by descending frequency.
     * Also returns suggested related queries derived from the highest-weight graph edges
     * connected to the matched node.
     */
    public SearchResponse search(String query) throws SQLException {
        if (query == null || query.isBlank()) return new SearchResponse(List.of(), List.of());

        // Split into individual words and stem each one
        List<String> words = Arrays.stream(query.strip().toLowerCase().split("\\s+"))
                .distinct().toList();
        List<String> stems = words.stream()
                .map(wordCleaner::clean).distinct().toList();

        words.forEach(w -> {
            String s = wordCleaner.clean(w);
            if (!s.equals(w)) log.warn("'{}' was stemmed to '{}'", w, s);
        });
        log.info("Search: words={} stems={}", words, stems);

        try (Connection conn = dataSource.getConnection()) {
            List<SearchResult> results = queryDatabase(conn, stems).stream()
                    .map(r -> ensureSnippetContains(r, words))
                    .toList();
            log.info("Found {} result(s)", results.size());

            // Suggestions are based on the last word — the most recently appended term
            String lastStem = stems.get(stems.size() - 1);
            Integer nodeId  = findNodeId(conn, lastStem);
            List<String> suggestions = nodeId != null ? getSuggestions(conn, nodeId) : List.of();
            log.info("Suggestions for last term '{}': {}", lastStem, suggestions);

            return new SearchResponse(results, suggestions);
        }
    }

    /**
     * Returns the full text content of the document with {@code documentId}.
     */
    public String getDocumentContent(int documentId) throws SQLException, IOException {
        String filepath = fetchFilepath(documentId);
        if (filepath == null) return "Document not found.";
        return Files.readString(Path.of(filepath));
    }

    // =========================================================================
    // Private helpers
    // =========================================================================

    private Integer findNodeId(Connection conn, String stem) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id FROM graph_node WHERE word = ?")) {
            ps.setString(1, stem);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt("id") : null;
            }
        }
    }

    /**
     * Single-word path: exact stem match.
     * Multi-word path: AND-search — only documents containing ALL stems are returned,
     * frequencies summed across all matched nodes, sorted by total descending.
     */
    private List<SearchResult> queryDatabase(Connection conn, List<String> stems) throws SQLException {
        final String sql;
        if (stems.size() == 1) {
            sql = """
                    SELECT d.id AS doc_id, d.filename, d.filepath,
                           wo.frequency,
                           wo.snippet
                    FROM   word_occurrence wo
                    JOIN   graph_node n ON wo.node_id     = n.id
                    JOIN   document   d ON wo.document_id = d.id
                    WHERE  n.word = ?
                    ORDER  BY wo.frequency DESC
                    """;
        } else {
            String placeholders = stems.stream().map(s -> "?").collect(Collectors.joining(", "));
            sql = """
                    SELECT d.id AS doc_id, d.filename, d.filepath,
                           SUM(wo.frequency) AS frequency,
                           MAX(wo.snippet)   AS snippet
                    FROM   word_occurrence wo
                    JOIN   graph_node n ON wo.node_id     = n.id
                    JOIN   document   d ON wo.document_id = d.id
                    WHERE  n.word IN (%s)
                    GROUP  BY d.id, d.filename, d.filepath
                    HAVING COUNT(DISTINCT n.id) = %d
                    ORDER  BY frequency DESC
                    """.formatted(placeholders, stems.size());
        }

        List<SearchResult> results = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < stems.size(); i++) ps.setString(i + 1, stems.get(i));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    results.add(new SearchResult(
                            rs.getInt("doc_id"),
                            rs.getString("filename"),
                            rs.getString("filepath"),
                            rs.getInt("frequency"),
                            rs.getString("snippet")
                    ));
                }
            }
        }
        return results;
    }

    /**
     * Returns up to 5 suggested search terms based on graph edge weights.
     * Finds the top co-occurring neighbor nodes (both inbound and outbound edges),
     * then picks the shortest original word from {@code word_map} for each — shortest
     * is used as a proxy for the cleanest surface form.
     */
    private List<String> getSuggestions(Connection conn, int nodeId) throws SQLException {
        // Step 1: top 5 neighbor nodes by combined edge weight (both directions)
        final String neighborSql = """
                SELECT nid, SUM(weight) AS total_weight
                FROM (
                    SELECT to_node_id   AS nid, weight FROM graph_edge WHERE from_node_id = ?
                    UNION ALL
                    SELECT from_node_id AS nid, weight FROM graph_edge WHERE to_node_id   = ?
                ) e
                GROUP BY nid
                ORDER BY total_weight DESC
                LIMIT 5
                """;

        List<Integer> neighborIds = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(neighborSql)) {
            ps.setInt(1, nodeId);
            ps.setInt(2, nodeId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) neighborIds.add(rs.getInt("nid"));
            }
        }

        if (neighborIds.isEmpty()) return List.of();

        // Step 2: for each neighbor, pick the shortest original word as the suggestion
        List<String> suggestions = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT original_word FROM word_map WHERE node_id = ? ORDER BY LENGTH(original_word) LIMIT 1")) {
            for (int nid : neighborIds) {
                ps.setInt(1, nid);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) suggestions.add(rs.getString("original_word"));
                }
            }
        }
        return suggestions;
    }

    /**
     * Returns the result unchanged if its snippet already contains any of the query words.
     * Otherwise scans the file lazily for the first matching word and builds a fresh snippet.
     */
    private SearchResult ensureSnippetContains(SearchResult result, List<String> queryWords) {
        String snippet      = result.snippet();
        String lowerSnippet = snippet != null ? snippet.toLowerCase() : "";
        if (queryWords.stream().anyMatch(lowerSnippet::contains)) {
            return result;
        }
        // Fallback: scan the file lazily for the first query word that has a match
        for (String word : queryWords) {
            String fresh = extractFromFile(result.filepath(), word);
            if (!fresh.isEmpty()) {
                return new SearchResult(result.documentId(), result.filename(),
                        result.filepath(), result.frequency(), fresh);
            }
        }
        return result;
    }

    private String extractFromFile(String filepath, String query) {
        try (Stream<String> lines = Files.lines(Path.of(filepath))) {
            return lines
                    .filter(line -> line.toLowerCase().contains(query))
                    .findFirst()
                    .map(line -> SnippetExtractor.extractFromLine(line, query))
                    .orElse("");
        } catch (IOException e) {
            log.warn("Could not read file for fallback snippet: {}", filepath, e);
            return "";
        }
    }

    private String fetchFilepath(int documentId) throws SQLException {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT filepath FROM document WHERE id = ?")) {
            ps.setInt(1, documentId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString("filepath") : null;
            }
        }
    }

    /** Loads prefix and postfix sets from the DB to reconstruct the {@link WordCleaner}. */
    private static WordCleaner buildWordCleaner(DataSource dataSource) throws SQLException {
        Set<String> prefixes  = new HashSet<>();
        Set<String> postfixes = new HashSet<>();
        try (Connection conn = dataSource.getConnection();
             Statement  stmt = conn.createStatement();
             ResultSet  rs   = stmt.executeQuery("SELECT value, type FROM affix")) {
            while (rs.next()) {
                if ("PREFIX".equals(rs.getString("type")))  prefixes.add(rs.getString("value"));
                else                                         postfixes.add(rs.getString("value"));
            }
        }
        log.info("Loaded {} prefixes and {} postfixes from DB", prefixes.size(), postfixes.size());
        return new WordCleaner(prefixes, postfixes);
    }
}
