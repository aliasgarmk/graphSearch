package com.graphsearch.graph;

import com.graphsearch.filereader.FileReader;
import com.graphsearch.processing.PrefixPostfixDetector;
import com.graphsearch.processing.WordCleaner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Orchestrates the two-pass graph construction pipeline using a thread pool.
 *
 * <h3>Pass 1 — Parallel word collection + prefix/postfix detection</h3>
 * Each file is read in a separate thread. Word lists are merged and fed into
 * {@link PrefixPostfixDetector}.
 *
 * <h3>Pass 2 — Parallel graph construction</h3>
 * Each file is processed by a separate thread. Within a file, words are consumed
 * sequentially (preserving bigram order). The shared {@link WordGraph} is safe for
 * concurrent writes. Each thread also tallies per-file word frequencies, which are
 * returned in {@link BuildResult} for downstream document-occurrence persistence.
 */
public class GraphBuilder {

    private static final Logger log = LoggerFactory.getLogger(GraphBuilder.class);

    private final FileReader            fileReader;
    private final PrefixPostfixDetector detector;
    private final int                   threshold;
    private final int                   threadCount;

    public GraphBuilder(FileReader fileReader, int prefixPostfixThreshold) {
        this.fileReader  = fileReader;
        this.detector    = new PrefixPostfixDetector(prefixPostfixThreshold);
        this.threshold   = prefixPostfixThreshold;
        this.threadCount = Runtime.getRuntime().availableProcessors();
    }

    // -------------------------------------------------------------------------

    /**
     * Carries:
     * <ul>
     *   <li>{@code graph}          — the fully-built word graph</li>
     *   <li>{@code detection}      — detected prefix/postfix sets</li>
     *   <li>{@code fileWordCounts} — per-file map of original word → occurrence count,
     *       used to populate {@code word_occurrence} and {@code document} tables</li>
     * </ul>
     */
    public record BuildResult(
            WordGraph graph,
            PrefixPostfixDetector.DetectionResult detection,
            Map<Path, Map<String, Integer>> fileWordCounts) {}

    /** Per-file result returned by {@link #processFile}. */
    private record FileOccurrences(Path file, Map<String, Integer> wordCounts) {}

    // -------------------------------------------------------------------------

    public BuildResult build(String directoryPath)
            throws IOException, InterruptedException, ExecutionException {

        List<Path> files = fileReader.getFiles(directoryPath);
        log.info("Using {} thread(s) for parallel processing", threadCount);

        // Pass 1 — parallel word collection + detection
        log.info("[Pass 1] Reading {} file(s) in parallel...", files.size());
        List<String> allWords = collectWordsInParallel(files);
        log.info("[Pass 1] Total words collected: {}", String.format("%,d", allWords.size()));

        PrefixPostfixDetector.DetectionResult detection = detector.detect(allWords);
        WordCleaner cleaner = new WordCleaner(detection.prefixes(), detection.postfixes());

        // Pass 2 — parallel graph construction + per-file word counts
        log.info("[Pass 2] Building graph from {} file(s) in parallel...", files.size());
        WordGraph graph = new WordGraph();
        Map<Path, Map<String, Integer>> fileWordCounts = buildGraphInParallel(files, graph, cleaner);

        log.info("[Pass 2] Graph built — nodes={}, edges={}, wordMapEntries={}",
                String.format("%,d", graph.nodeCount()),
                String.format("%,d", graph.edgeCount()),
                String.format("%,d", graph.wordMapSize()));

        return new BuildResult(graph, detection, fileWordCounts);
    }

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    private List<String> collectWordsInParallel(List<Path> files)
            throws InterruptedException, ExecutionException {

        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        List<Future<List<String>>> futures = new ArrayList<>(files.size());

        for (Path file : files) {
            futures.add(executor.submit(() -> fileReader.readWords(file)));
        }

        List<String> allWords = new ArrayList<>();
        for (Future<List<String>> future : futures) {
            allWords.addAll(future.get());
        }

        executor.shutdown();
        return allWords;
    }

    /**
     * Processes each file on its own thread, mutating the shared graph and returning
     * per-file word frequency maps.
     *
     * @return Map of file path → (original word → count in that file)
     */
    private Map<Path, Map<String, Integer>> buildGraphInParallel(
            List<Path> files, WordGraph graph, WordCleaner cleaner)
            throws InterruptedException, ExecutionException {

        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        List<Future<FileOccurrences>> futures = new ArrayList<>(files.size());

        for (Path file : files) {
            futures.add(executor.submit(() -> processFile(file, graph, cleaner)));
        }

        // LinkedHashMap preserves file order
        Map<Path, Map<String, Integer>> fileWordCounts = new LinkedHashMap<>();
        for (Future<FileOccurrences> future : futures) {
            FileOccurrences fo = future.get();
            fileWordCounts.put(fo.file(), fo.wordCounts());
        }

        executor.shutdown();
        return fileWordCounts;
    }

    /**
     * Processes one file sequentially (preserves bigram order within the file),
     * mutates the shared graph, and returns per-word occurrence counts for this file.
     */
    private FileOccurrences processFile(Path file, WordGraph graph, WordCleaner cleaner) {
        try {
            List<String> words = fileReader.readWords(file);
            Map<String, Integer> wordCounts = new HashMap<>();
            GraphNode prevNode = null;

            for (String word : words) {
                String    stem = cleaner.clean(word);
                GraphNode node = graph.getOrAddNode(stem);

                graph.registerOriginalWord(word, node);

                if (prevNode != null) {
                    graph.addOrIncrementEdge(prevNode, node);
                }
                prevNode = node;

                wordCounts.merge(word, 1, Integer::sum);
            }

            log.debug("Processed {} — {} total words, {} unique",
                    file.getFileName(), words.size(), wordCounts.size());
            return new FileOccurrences(file, wordCounts);
        } catch (IOException e) {
            log.error("Failed to process file {}", file.getFileName(), e);
            throw new RuntimeException(e);
        }
    }
}
