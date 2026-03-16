package com.graphsearch.db;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * Reads {@code schema.sql} from the classpath and executes each DDL statement.
 * Safe to run on every startup — all statements use {@code IF NOT EXISTS}.
 */
public class SchemaInitializer {

    private static final Logger log = LoggerFactory.getLogger(SchemaInitializer.class);

    private final DataSource dataSource;

    public SchemaInitializer(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public void initialize() {
        String sql = loadSchema();
        log.info("Running schema initialisation...");
        try (Connection conn = dataSource.getConnection();
             Statement  stmt = conn.createStatement()) {

            // Split on statement boundaries (semicolons) and execute each one.
            // Strip comment lines from each chunk before the empty-check so that
            // a leading comment does not cause a real statement to be skipped.
            for (String statement : sql.split(";")) {
                String trimmed = Arrays.stream(statement.split("\n"))
                        .filter(line -> !line.stripLeading().startsWith("--"))
                        .collect(Collectors.joining("\n"))
                        .strip();
                if (!trimmed.isEmpty()) {
                    stmt.execute(trimmed);
                }
            }
            log.info("Schema initialisation complete.");
        } catch (SQLException e) {
            throw new RuntimeException("Schema initialisation failed", e);
        }
    }

    private String loadSchema() {
        try (InputStream is = getClass().getClassLoader().getResourceAsStream("schema.sql")) {
            if (is == null) {
                throw new IllegalStateException("schema.sql not found on classpath");
            }
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load schema.sql", e);
        }
    }
}
