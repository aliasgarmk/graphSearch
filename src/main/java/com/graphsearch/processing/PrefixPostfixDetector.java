package com.graphsearch.processing;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Analyses a corpus of words and identifies prefixes and postfixes.
 *
 * <p>A substring is considered a <b>prefix</b> if it appears at the START of words
 * at least {@code threshold} times across the entire corpus.
 * A substring is considered a <b>postfix</b> if it appears at the END of words
 * at least {@code threshold} times.
 *
 * <p>Only substrings of length [{@code MIN_LENGTH}, {@code MAX_LENGTH}] are considered,
 * and the substring must not consume the entire word (partial match only).
 */
public class PrefixPostfixDetector {

    private static final Logger log = LoggerFactory.getLogger(PrefixPostfixDetector.class);

    /** Minimum substring length to consider as a candidate prefix/postfix. */
    private static final int MIN_LENGTH = 2;

    /** Maximum substring length to consider — avoids very long spurious matches. */
    private static final int MAX_LENGTH = 10;

    private final int threshold;

    /**
     * @param threshold minimum occurrence count to qualify as a prefix or postfix.
     */
    public PrefixPostfixDetector(int threshold) {
        this.threshold = threshold;
    }

    public record DetectionResult(Set<String> prefixes, Set<String> postfixes) {}

    /**
     * Scans {@code words} and returns all qualifying prefixes and postfixes.
     *
     * <p>Algorithm (single pass over words):
     * <ol>
     *   <li>For each word, extract every leading substring of length [MIN, min(MAX, len-1)]
     *       and increment its prefix count.</li>
     *   <li>Do the same for trailing substrings into the postfix count.</li>
     *   <li>After scanning, return substrings whose count >= threshold.</li>
     * </ol>
     */
    public DetectionResult detect(List<String> words) {
        log.info("Scanning {} words for prefix/postfix candidates (threshold={})", words.size(), threshold);

        Map<String, Integer> prefixCounts  = new HashMap<>();
        Map<String, Integer> postfixCounts = new HashMap<>();

        for (String word : words) {
            int len = word.length();
            // upper bound: leave at least one character in the stem
            int maxLen = Math.min(MAX_LENGTH, len - 1);

            for (int i = MIN_LENGTH; i <= maxLen; i++) {
                // Leading substring (prefix candidate)
                String prefix = word.substring(0, i);
                prefixCounts.merge(prefix, 1, Integer::sum);

                // Trailing substring (postfix candidate)
                String postfix = word.substring(len - i);
                postfixCounts.merge(postfix, 1, Integer::sum);
            }
        }

        Set<String> prefixes  = filterByThreshold(prefixCounts);
        Set<String> postfixes = filterByThreshold(postfixCounts);

        log.info("Detection complete — {} prefixes, {} postfixes qualify", prefixes.size(), postfixes.size());
        return new DetectionResult(prefixes, postfixes);
    }

    private Set<String> filterByThreshold(Map<String, Integer> counts) {
        Set<String> result = new HashSet<>();
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            if (entry.getValue() >= threshold) {
                result.add(entry.getKey());
            }
        }
        return result;
    }
}
