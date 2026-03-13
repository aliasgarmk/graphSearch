package com.graphsearch.search;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Extracts a short text snippet from a file around the first occurrence of a search word.
 *
 * <p>Strategy: scan lines until one contains the search word (case-insensitive),
 * then return up to {@code CONTEXT_BEFORE} characters before and {@code CONTEXT_AFTER}
 * characters after the match within that line.
 */
public class SnippetExtractor {

    private static final Logger log = LoggerFactory.getLogger(SnippetExtractor.class);

    private static final int CONTEXT_BEFORE = 60;
    private static final int CONTEXT_AFTER  = 140;

    /**
     * Returns a context snippet from {@code filePath} around the first occurrence of
     * {@code searchWord}, or an empty string if not found or the file is unreadable.
     */
    public String extract(String filePath, String searchWord) {
        try {
            List<String> lines = Files.readAllLines(Path.of(filePath));
            String lower = searchWord.toLowerCase();

            for (String line : lines) {
                int idx = line.toLowerCase().indexOf(lower);
                if (idx < 0) continue;

                int start = Math.max(0, idx - CONTEXT_BEFORE);
                int end   = Math.min(line.length(), idx + searchWord.length() + CONTEXT_AFTER);

                String prefix  = start > 0 ? "…" : "";
                String suffix  = end < line.length() ? "…" : "";
                return prefix + line.substring(start, end).strip() + suffix;
            }
        } catch (IOException e) {
            log.warn("Could not read file for snippet: {}", filePath, e);
        }
        return "";
    }
}
