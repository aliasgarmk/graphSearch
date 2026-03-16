package com.graphsearch.search;

import java.util.List;

/**
 * Wraps search results together with query suggestions derived from graph edge weights.
 *
 * <p>{@code suggestions} are the top co-occurring words for the matched graph node,
 * ranked by combined edge weight. Each suggestion is a representative original-form
 * word (shortest entry in {@code word_map} for that node).
 */
public record SearchResponse(List<SearchResult> results, List<String> suggestions) {}
