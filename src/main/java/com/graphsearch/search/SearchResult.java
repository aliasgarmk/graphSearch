package com.graphsearch.search;

/**
 * A single search result returned by {@link SearchService}.
 *
 * @param documentId  DB primary key of the source document (used to build the view link)
 * @param filename    Human-readable file name shown in the UI
 * @param filepath    Absolute path on disk (used for snippet extraction)
 * @param frequency   How many times the searched stem appears in this document
 * @param snippet     Short excerpt from the document showing the word in context
 */
public record SearchResult(
        int    documentId,
        String filename,
        String filepath,
        int    frequency,
        String snippet) {}
