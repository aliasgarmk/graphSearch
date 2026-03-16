package com.graphsearch.db;

import com.graphsearch.graph.GraphEdge;
import com.graphsearch.graph.GraphNode;
import com.graphsearch.graph.WordGraph;
import com.graphsearch.processing.PrefixPostfixDetector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.sql.*;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Persists a fully-built {@link WordGraph}, its affix lists, and per-document
 * word occurrences to PostgreSQL using JDBC batch inserts.
 *
 * <p>Persistence order (respects FK constraints):
 * <ol>
 *   <li>Truncate all tables (cascade).</li>
 *   <li>Insert {@code graph_node} — collect DB-assigned IDs.</li>
 *   <li>Insert {@code graph_edge} via node-ID map.</li>
 *   <li>Insert {@code word_map} via node-ID map.</li>
 *   <li>Insert {@code affix}.</li>
 *   <li>Insert {@code document} — collect DB-assigned IDs.</li>
 *   <li>Insert {@code word_occurrence} — aggregate original-word counts to stem counts.</li>
 * </ol>
 *
 * <p>All steps run in a single transaction. Inserts are flushed every {@code batchSize} rows.
 */
public class GraphRepository {

    private static final Logger log = LoggerFactory.getLogger(GraphRepository.class);

    private final DataSource dataSource;
    private final int        batchSize;

    public GraphRepository(DataSource dataSource, int batchSize) {
        this.dataSource = dataSource;
        this.batchSize  = batchSize;
    }

    // =========================================================================
    // Public API
    // =========================================================================

    public void save(WordGraph graph,
                     PrefixPostfixDetector.DetectionResult affixes,
                     Map<Path, Map<String, Integer>> fileWordCounts,
                     Map<Path, Map<String, String>>  fileSnippets) throws SQLException {

        log.info("Persisting to DB — nodes={}, edges={}, wordMap={}, prefixes={}, postfixes={}, files={}",
                graph.nodeCount(), graph.edgeCount(), graph.wordMapSize(),
                affixes.prefixes().size(), affixes.postfixes().size(), fileWordCounts.size());

        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                truncateTables(conn);

                Map<String, Integer> nodeIdMap    = insertNodes(conn, graph.getNodes().values());
                insertEdges(conn, graph.getEdges().values(), nodeIdMap);
                insertWordMap(conn, graph.getWordMap(), nodeIdMap);
                insertAffixes(conn, affixes.prefixes(), affixes.postfixes());

                Map<Path, Integer>   documentIdMap = insertDocuments(conn, fileWordCounts.keySet());
                insertWordOccurrences(conn, fileWordCounts, fileSnippets, graph.getWordMap(), nodeIdMap, documentIdMap);

                conn.commit();
                log.info("Persistence complete.");
            } catch (SQLException e) {
                conn.rollback();
                log.error("Persistence failed — transaction rolled back.", e);
                throw e;
            }
        }
    }

    // =========================================================================
    // Private helpers
    // =========================================================================

    private void truncateTables(Connection conn) throws SQLException {
        // Truncating the root tables with CASCADE cascades to all dependants
        try (Statement stmt = conn.createStatement()) {
            stmt.execute(
                "TRUNCATE TABLE graph_node, document, affix RESTART IDENTITY CASCADE");
        }
        log.debug("Tables truncated.");
    }

    // ---- graph_node ----------------------------------------------------------

    private Map<String, Integer> insertNodes(Connection conn, Collection<GraphNode> nodes)
            throws SQLException {

        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO graph_node(word) VALUES(?) ON CONFLICT DO NOTHING")) {
            int count = 0;
            for (GraphNode node : nodes) {
                ps.setString(1, node.getWord());
                ps.addBatch();
                if (++count % batchSize == 0) ps.executeBatch();
            }
            ps.executeBatch();
        }
        log.debug("Inserted {} graph_node rows.", nodes.size());
        return fetchNodeIdMap(conn);
    }

    private Map<String, Integer> fetchNodeIdMap(Connection conn) throws SQLException {
        Map<String, Integer> map = new HashMap<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs   = stmt.executeQuery("SELECT id, word FROM graph_node")) {
            while (rs.next()) map.put(rs.getString("word"), rs.getInt("id"));
        }
        return map;
    }

    // ---- graph_edge ----------------------------------------------------------

    private void insertEdges(Connection conn, Collection<GraphEdge> edges,
                             Map<String, Integer> nodeIdMap) throws SQLException {

        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO graph_edge(from_node_id, to_node_id, weight) VALUES(?,?,?) " +
                "ON CONFLICT DO NOTHING")) {
            int count = 0;
            for (GraphEdge edge : edges) {
                Integer fromId = nodeIdMap.get(edge.getFrom().getWord());
                Integer toId   = nodeIdMap.get(edge.getTo().getWord());
                if (fromId == null || toId == null) {
                    log.warn("Skipping edge — missing node ID: {} -> {}",
                            edge.getFrom().getWord(), edge.getTo().getWord());
                    continue;
                }
                ps.setInt(1, fromId);
                ps.setInt(2, toId);
                ps.setInt(3, edge.getWeight());
                ps.addBatch();
                if (++count % batchSize == 0) ps.executeBatch();
            }
            ps.executeBatch();
        }
        log.debug("Inserted {} graph_edge rows.", edges.size());
    }

    // ---- word_map ------------------------------------------------------------

    private void insertWordMap(Connection conn, Map<String, GraphNode> wordMap,
                               Map<String, Integer> nodeIdMap) throws SQLException {

        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO word_map(original_word, node_id) VALUES(?,?) " +
                "ON CONFLICT DO NOTHING")) {
            int count = 0;
            for (Map.Entry<String, GraphNode> entry : wordMap.entrySet()) {
                Integer nodeId = nodeIdMap.get(entry.getValue().getWord());
                if (nodeId == null) continue;
                ps.setString(1, entry.getKey());
                ps.setInt(2, nodeId);
                ps.addBatch();
                if (++count % batchSize == 0) ps.executeBatch();
            }
            ps.executeBatch();
        }
        log.debug("Inserted {} word_map rows.", wordMap.size());
    }

    // ---- affix ---------------------------------------------------------------

    private void insertAffixes(Connection conn, Set<String> prefixes, Set<String> postfixes)
            throws SQLException {

        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO affix(value, type) VALUES(?,?) ON CONFLICT DO NOTHING")) {
            int count = 0;
            for (String p : prefixes) {
                ps.setString(1, p); ps.setString(2, "PREFIX");
                ps.addBatch();
                if (++count % batchSize == 0) ps.executeBatch();
            }
            for (String p : postfixes) {
                ps.setString(1, p); ps.setString(2, "POSTFIX");
                ps.addBatch();
                if (++count % batchSize == 0) ps.executeBatch();
            }
            ps.executeBatch();
        }
        log.debug("Inserted {} prefix + {} postfix rows.", prefixes.size(), postfixes.size());
    }

    // ---- document ------------------------------------------------------------

    private Map<Path, Integer> insertDocuments(Connection conn, Set<Path> files)
            throws SQLException {

        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO document(filename, filepath) VALUES(?,?) ON CONFLICT DO NOTHING")) {
            for (Path file : files) {
                ps.setString(1, file.getFileName().toString());
                ps.setString(2, file.toAbsolutePath().toString());
                ps.addBatch();
            }
            ps.executeBatch();
        }
        log.debug("Inserted {} document rows.", files.size());

        Map<Path, Integer> idMap = new HashMap<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs   = stmt.executeQuery("SELECT id, filepath FROM document")) {
            while (rs.next()) idMap.put(Path.of(rs.getString("filepath")), rs.getInt("id"));
        }
        return idMap;
    }

    // ---- word_occurrence -----------------------------------------------------

    /**
     * Aggregates original-word counts up to stem-node counts per document, then
     * batch-inserts one row per (node, document) pair including the pre-computed snippet.
     */
    private void insertWordOccurrences(Connection conn,
                                       Map<Path, Map<String, Integer>> fileWordCounts,
                                       Map<Path, Map<String, String>>  fileSnippets,
                                       Map<String, GraphNode>          wordMap,
                                       Map<String, Integer>            nodeIdMap,
                                       Map<Path, Integer>              documentIdMap)
            throws SQLException {

        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO word_occurrence(node_id, document_id, frequency, snippet) VALUES(?,?,?,?) " +
                "ON CONFLICT DO NOTHING")) {
            int count = 0;
            for (Map.Entry<Path, Map<String, Integer>> fileEntry : fileWordCounts.entrySet()) {
                Path    file  = fileEntry.getKey();
                Integer docId = documentIdMap.get(file);
                if (docId == null) {
                    log.warn("No document ID for file: {}", file);
                    continue;
                }

                Map<String, String> snippets = fileSnippets.getOrDefault(file, Map.of());

                // Aggregate: originalWord count → stem node count; pick first snippet per stem
                Map<Integer, Integer> stemCounts   = new HashMap<>();
                Map<Integer, String>  stemSnippets = new HashMap<>();
                for (Map.Entry<String, Integer> wc : fileEntry.getValue().entrySet()) {
                    GraphNode node   = wordMap.get(wc.getKey());
                    if (node == null) continue;
                    Integer   nodeId = nodeIdMap.get(node.getWord());
                    if (nodeId == null) continue;
                    stemCounts.merge(nodeId, wc.getValue(), Integer::sum);
                    stemSnippets.putIfAbsent(nodeId, snippets.getOrDefault(node.getWord(), ""));
                }

                for (Map.Entry<Integer, Integer> sc : stemCounts.entrySet()) {
                    ps.setInt(1, sc.getKey());
                    ps.setInt(2, docId);
                    ps.setInt(3, sc.getValue());
                    ps.setString(4, stemSnippets.getOrDefault(sc.getKey(), ""));
                    ps.addBatch();
                    if (++count % batchSize == 0) ps.executeBatch();
                }
            }
            ps.executeBatch();
            log.debug("Inserted word_occurrence rows.");
        }
    }
}
