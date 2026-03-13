package com.graphsearch.graph;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * A directed, weighted edge in the word graph.
 *
 * <p>An edge {@code from -> to} is created the first time word {@code to} follows
 * word {@code from} in the text. Its {@code weight} is incremented each subsequent
 * time the same adjacency is observed, representing co-occurrence frequency.
 *
 * <p>Weight is backed by an {@link AtomicInteger} so concurrent threads can safely
 * increment it without external synchronization.
 */
public class GraphEdge {

    private final GraphNode    from;
    private final GraphNode    to;
    private final AtomicInteger weight = new AtomicInteger(1);

    public GraphEdge(GraphNode from, GraphNode to) {
        this.from = from;
        this.to   = to;
    }

    public GraphNode getFrom()   { return from; }
    public GraphNode getTo()     { return to; }
    public int       getWeight() { return weight.get(); }

    /** Called each time this bigram is observed again. */
    public void incrementWeight() {
        weight.incrementAndGet();
    }

    @Override
    public String toString() {
        return from.getWord() + " -[" + weight.get() + "]-> " + to.getWord();
    }
}
