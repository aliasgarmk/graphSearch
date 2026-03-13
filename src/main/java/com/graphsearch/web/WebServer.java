package com.graphsearch.web;

import com.graphsearch.search.SearchService;
import io.javalin.Javalin;
import io.javalin.http.HttpStatus;
import io.javalin.http.staticfiles.Location;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Embedded HTTP server (Javalin / Jetty) for Phase 3.
 *
 * <p>Routes:
 * <ul>
 *   <li>{@code GET  /}                    — serves the search UI (index.html)</li>
 *   <li>{@code GET  /api/search?q=...}    — returns JSON list of {@code SearchResult}</li>
 *   <li>{@code GET  /api/document/{id}}   — returns raw text content of a document</li>
 * </ul>
 */
public class WebServer {

    private static final Logger log = LoggerFactory.getLogger(WebServer.class);

    private final Javalin app;

    public WebServer(SearchService searchService, int port) {
        app = Javalin.create(config -> {
            // Serve static files (index.html) from /public on the classpath
            config.staticFiles.add("/public", Location.CLASSPATH);
            // Suppress verbose Javalin startup banner
            config.showJavalinBanner = false;
        });

        // ---- Search endpoint ------------------------------------------------
        app.get("/api/search", ctx -> {
            String query = ctx.queryParam("q");
            if (query == null || query.isBlank()) {
                ctx.json(java.util.List.of());
                return;
            }
            ctx.json(searchService.search(query));
        });

        // ---- Document view endpoint -----------------------------------------
        app.get("/api/document/{id}", ctx -> {
            int id;
            try {
                id = Integer.parseInt(ctx.pathParam("id"));
            } catch (NumberFormatException e) {
                ctx.status(HttpStatus.BAD_REQUEST).result("Invalid document ID");
                return;
            }
            String content = searchService.getDocumentContent(id);
            ctx.contentType("text/plain; charset=utf-8").result(content);
        });

        // ---- Global error handler -------------------------------------------
        app.exception(Exception.class, (e, ctx) -> {
            log.error("Unhandled error on {} {}", ctx.method(), ctx.path(), e);
            ctx.status(HttpStatus.INTERNAL_SERVER_ERROR).result("Internal server error");
        });

        app.start(port);
        log.info("Graph Search UI is running at http://localhost:{}", port);
    }

    public void stop() {
        app.stop();
    }
}
