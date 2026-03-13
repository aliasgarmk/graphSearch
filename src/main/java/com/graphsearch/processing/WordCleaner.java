package com.graphsearch.processing;

import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Strips the longest matching prefix and/or postfix from a word to produce its stem.
 *
 * <p>Stripping order:
 * <ol>
 *   <li>Find the longest qualifying prefix that matches the start of the word,
 *       while ensuring at least one character remains after stripping.</li>
 *   <li>Find the longest qualifying postfix that matches the end of the remaining stem,
 *       while ensuring at least one character remains.</li>
 * </ol>
 *
 * <p>If stripping would produce an empty stem, the original (lowercased) word is returned.
 */
public class WordCleaner {

    private final List<String> sortedPrefixes;   // longest first
    private final List<String> sortedPostfixes;  // longest first

    public WordCleaner(Set<String> prefixes, Set<String> postfixes) {
        // Sort once at construction — avoids re-sorting on every clean() call
        this.sortedPrefixes  = prefixes.stream()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .toList();
        this.sortedPostfixes = postfixes.stream()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .toList();
    }

    /**
     * Returns the stem of {@code word} after stripping its detected prefix and postfix.
     * The input is expected to be already lowercased (as produced by LocalFileReader).
     */
    public String clean(String word) {
        String stem = stripPrefix(word);
        stem = stripPostfix(stem);
        // Guard: never return an empty stem
        return stem.isEmpty() ? word : stem;
    }

    // -------------------------------------------------------------------------

    private String stripPrefix(String word) {
        for (String prefix : sortedPrefixes) {
            // The prefix must match the start and leave at least one char behind
            if (word.startsWith(prefix) && word.length() > prefix.length()) {
                return word.substring(prefix.length());
            }
        }
        return word;
    }

    private String stripPostfix(String stem) {
        for (String postfix : sortedPostfixes) {
            // The postfix must match the end and leave at least one char behind
            if (stem.endsWith(postfix) && stem.length() > postfix.length()) {
                return stem.substring(0, stem.length() - postfix.length());
            }
        }
        return stem;
    }
}
