package com.graphsearch.search;

/**
 * Extracts a short text snippet from a single line around the first occurrence of a search word.
 *
 * <p>Snippets are computed once at index time (inside {@link com.graphsearch.graph.GraphBuilder})
 * and stored in the {@code word_occurrence} table, so no file I/O is required at search time.
 */
public class SnippetExtractor {

    private static final int CONTEXT_BEFORE = 60;
    private static final int CONTEXT_AFTER  = 140;

    private SnippetExtractor() {}

    /**
     * Returns a context snippet from {@code line} around the first occurrence of
     * {@code word} (case-insensitive), or an empty string if the word is not found.
     */
    public static String extractFromLine(String line, String word) {
        String lowerLine = line.toLowerCase();
        String lowerWord = word.toLowerCase();
        int idx = lowerLine.indexOf(lowerWord);
        if (idx < 0) return "";

        int    start  = Math.max(0, idx - CONTEXT_BEFORE);
        int    end    = Math.min(line.length(), idx + word.length() + CONTEXT_AFTER);
        String prefix = start > 0 ? "…" : "";
        String suffix = end < line.length() ? "…" : "";
        return prefix + line.substring(start, end).strip() + suffix;
    }
}
