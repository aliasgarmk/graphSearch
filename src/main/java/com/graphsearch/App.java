package com.graphsearch;

import com.graphsearch.db.DatabaseConfig;
import com.graphsearch.db.GraphRepository;
import com.graphsearch.db.SchemaInitializer;
import com.graphsearch.filereader.FileReader;
import com.graphsearch.filereader.LocalFileReader;
import com.graphsearch.graph.GraphBuilder;
import com.graphsearch.graph.GraphEdge;
import com.graphsearch.graph.WordGraph;
import com.graphsearch.search.SearchService;
import com.graphsearch.web.WebServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Comparator;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Entry point — runs all three phases in sequence:
 * <ol>
 *   <li>Build the word graph in memory (parallel file ingestion).</li>
 *   <li>Persist graph, affixes, documents, and word occurrences to PostgreSQL.</li>
 *   <li>Start the Javalin web server and keep the JVM alive for search requests.</li>
 * </ol>
 *
 * <p>Usage: java -jar graph-search.jar [dataDirectory] [threshold] [readerType]
 *
 * <p>Supported readerType values: {@code local} (default). Other values are reserved for
 * future implementations and will cause the application to exit with an error.
 */
public class App {

    private static final Logger log = LoggerFactory.getLogger(App.class);

    private static final String DEFAULT_DATA_DIR  = "D:\\Text Data";
    private static final int    DEFAULT_THRESHOLD = 500;

    public static void main(String[] args) throws Exception {
        String dataDir    = args.length > 0 ? args[0] : DEFAULT_DATA_DIR;
        int    threshold  = args.length > 1 ? Integer.parseInt(args[1]) : DEFAULT_THRESHOLD;
        String readerType = args.length > 2 ? args[2].toLowerCase() : "local";

        log.info("=================================================");
        log.info("  Graph Search - Phase 1+2+3");
        log.info("=================================================");
        log.info("Data directory : {}", dataDir);
        log.info("P/P threshold  : {}", threshold);
        log.info("File reader    : {}", readerType);

        FileReader fileReader = createFileReader(readerType);
        if (fileReader == null) {
            return;
        }

        // ---- Phase 1: Build graph in memory ------------------------------------
        long buildStart = System.currentTimeMillis();
        GraphBuilder    builder    = new GraphBuilder(fileReader, threshold);
        GraphBuilder.BuildResult result = builder.build(dataDir);

        WordGraph graph = result.graph();
        log.info("Build time: {} ms", System.currentTimeMillis() - buildStart);
        log.info("  Nodes={}, Edges={}, WordMap={}",
                String.format("%,d", graph.nodeCount()),
                String.format("%,d", graph.edgeCount()),
                String.format("%,d", graph.wordMapSize()));

        logTopEdges(graph);
        logTopNodes(graph);

        // ---- Phase 2: Persist to PostgreSQL ------------------------------------
        DatabaseConfig dbConfig = new DatabaseConfig();
        try {
            new SchemaInitializer(dbConfig.getDataSource()).initialize();

            long persistStart = System.currentTimeMillis();
            new GraphRepository(dbConfig.getDataSource(), dbConfig.getBatchSize())
                    .save(graph, result.detection(), result.fileWordCounts(), result.fileSnippets());
            log.info("Persistence time: {} ms", System.currentTimeMillis() - persistStart);

            // ---- Phase 3: Start web server (keeps JVM alive via Jetty threads) ----
            int port = Integer.parseInt(loadServerPort(dbConfig));
            SearchService searchService = new SearchService(dbConfig.getDataSource());
            new WebServer(searchService, port);
            // dbConfig intentionally NOT closed here — search service reuses the pool

        } catch (Exception e) {
            dbConfig.close();
            throw e;
        }
    }

    // -------------------------------------------------------------------------

    private static FileReader createFileReader(String readerType) {
        return switch (readerType) {
            case "local" -> new LocalFileReader();
            default -> {
                log.error("File reader '{}' is not supported. Implementation is in progress.", readerType);
                log.error("Supported values: local");
                yield null;
            }
        };
    }

    private static String loadServerPort(DatabaseConfig dbConfig) {
        // Re-use the same properties the DatabaseConfig already loaded
        // Fall back to 7070 if not set
        try {
            var is = App.class.getClassLoader().getResourceAsStream("application.properties");
            if (is != null) {
                var props = new java.util.Properties();
                props.load(is);
                return props.getProperty("server.port", "7070");
            }
        } catch (Exception ignored) {}
        return "7070";
    }

    private static void logTopEdges(WordGraph graph) {
        log.info("--- Top 10 edges by weight ---");
        graph.getEdges().values().stream()
                .sorted(Comparator.comparingInt(GraphEdge::getWeight).reversed())
                .limit(10)
                .forEach(e -> log.info("  {} -> {}  weight={}",
                        String.format("%-20s", e.getFrom().getWord()),
                        String.format("%-20s", e.getTo().getWord()),
                        String.format("%,d", e.getWeight())));
    }

    private static void logTopNodes(WordGraph graph) {
        log.info("--- Top 10 nodes by outgoing weight sum ---");
        graph.getEdges().values().stream()
                .collect(Collectors.groupingBy(
                        e -> e.getFrom().getWord(),
                        Collectors.summingInt(GraphEdge::getWeight)))
                .entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(10)
                .forEach(entry -> log.info("  {}  outgoing weight sum={}",
                        String.format("%-20s", entry.getKey()),
                        String.format("%,d", entry.getValue())));
    }
}
