package com.graphsearch.graph;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Directed weighted graph where each node is a stemmed word.
 *
 * <p>All internal maps are backed by {@link ConcurrentHashMap} so multiple threads
 * can safely build the graph in parallel (e.g. one thread per file in Pass 2).
 *
 * <ul>
 *   <li>{@code nodes}   — stemmed word → GraphNode</li>
 *   <li>{@code edges}   — "from_stem|to_stem" → GraphEdge (weight via AtomicInteger)</li>
 *   <li>{@code wordMap} — original lowercased word → GraphNode (many-to-one)</li>
 * </ul>
 */
public class WordGraph {

    private static final String EDGE_KEY_SEP = "|";

    private final ConcurrentHashMap<String, GraphNode> nodes   = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, GraphEdge> edges   = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, GraphNode> wordMap = new ConcurrentHashMap<>();

    // -------------------------------------------------------------------------
    // Mutation API — all methods are safe to call from multiple threads
    // -------------------------------------------------------------------------

    /**
     * Returns the existing node for {@code stem}, or atomically creates and registers a new one.
     */
    public GraphNode getOrAddNode(String stem) {
        return nodes.computeIfAbsent(stem, GraphNode::new);
    }

    /**
     * Adds a directed edge from → to if it does not exist; otherwise increments its weight.
     * Uses {@link ConcurrentHashMap#compute} for an atomic check-then-act.
     */
    public void addOrIncrementEdge(GraphNode from, GraphNode to) {
        String key = from.getWord() + EDGE_KEY_SEP + to.getWord();
        edges.compute(key, (k, existing) -> {
            if (existing == null) return new GraphEdge(from, to);
            existing.incrementWeight();
            return existing;
        });
    }

    /**
     * Records that {@code originalWord} maps to {@code node}.
     * Multiple original words may map to the same node.
     */
    public void registerOriginalWord(String originalWord, GraphNode node) {
        wordMap.put(originalWord, node);
    }

    // -------------------------------------------------------------------------
    // Query API
    // -------------------------------------------------------------------------

    public Map<String, GraphNode> getNodes() {
        return Collections.unmodifiableMap(nodes);
    }

    public Map<String, GraphEdge> getEdges() {
        return Collections.unmodifiableMap(edges);
    }

    public Map<String, GraphNode> getWordMap() {
        return Collections.unmodifiableMap(wordMap);
    }

    public GraphNode lookupByOriginalWord(String originalWord) {
        return wordMap.get(originalWord.toLowerCase());
    }

    public Collection<GraphEdge> getOutgoingEdges(GraphNode node) {
        return edges.values().stream()
                .filter(e -> e.getFrom().equals(node))
                .toList();
    }

    public Collection<GraphEdge> getIncomingEdges(GraphNode node) {
        return edges.values().stream()
                .filter(e -> e.getTo().equals(node))
                .toList();
    }

    public int nodeCount()    { return nodes.size(); }
    public int edgeCount()    { return edges.size(); }
    public int wordMapSize()  { return wordMap.size(); }
}
