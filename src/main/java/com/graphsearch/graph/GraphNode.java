package com.graphsearch.graph;

/**
 * A node in the word graph, representing a unique stemmed word.
 *
 * <p>Multiple original words (e.g. "running", "runner") may reduce to the same
 * stem and therefore share a single {@code GraphNode}.
 */
public class GraphNode {

    /** The stemmed (prefix/postfix-stripped, lowercased) word this node represents. */
    private final String word;

    public GraphNode(String word) {
        this.word = word;
    }

    public String getWord() {
        return word;
    }

    @Override
    public String toString() {
        return "GraphNode{" + word + "}";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof GraphNode other)) return false;
        return word.equals(other.word);
    }

    @Override
    public int hashCode() {
        return word.hashCode();
    }
}
