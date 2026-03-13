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
import java.util.HashSet;
import java.util.List;
import java.util.Set;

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

    private final DataSource      dataSource;
    private final WordCleaner     wordCleaner;
    private final SnippetExtractor snippetExtractor;

    public SearchService(DataSource dataSource) throws SQLException {
        this.dataSource       = dataSource;
        this.wordCleaner      = buildWordCleaner(dataSource);
        this.snippetExtractor = new SnippetExtractor();
        log.info("SearchService initialised.");
    }

    // =========================================================================
    // Public API
    // =========================================================================

    /**
     * Searches for documents containing {@code query}, sorted by descending frequency.
     */
    public List<SearchResult> search(String query) throws SQLException {
        if (query == null || query.isBlank()) return List.of();

        String rawQuery = query.strip().toLowerCase();
        String stem     = wordCleaner.clean(rawQuery);
        log.info("Search: query='{}' stem='{}'", rawQuery, stem);

        List<SearchResult> results = queryDatabase(stem);
        log.info("Found {} result(s) for stem '{}'", results.size(), stem);

        // Attach snippets — use the original raw query to highlight in the file
        return results.stream()
                .map(r -> new SearchResult(
                        r.documentId(), r.filename(), r.filepath(), r.frequency(),
                        snippetExtractor.extract(r.filepath(), rawQuery)))
                .toList();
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

    private List<SearchResult> queryDatabase(String stem) throws SQLException {
        final String sql = """
                SELECT d.id       AS doc_id,
                       d.filename,
                       d.filepath,
                       wo.frequency
                FROM   word_occurrence wo
                JOIN   graph_node n  ON wo.node_id     = n.id
                JOIN   document   d  ON wo.document_id = d.id
                WHERE  n.word = ?
                ORDER  BY wo.frequency DESC
                """;

        List<SearchResult> results = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, stem);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    results.add(new SearchResult(
                            rs.getInt("doc_id"),
                            rs.getString("filename"),
                            rs.getString("filepath"),
                            rs.getInt("frequency"),
                            ""   // snippet filled in by caller
                    ));
                }
            }
        }
        return results;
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
