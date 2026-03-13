package com.graphsearch.db;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * Loads DB connection settings from {@code application.properties} on the classpath
 * and creates a singleton {@link HikariDataSource}.
 */
public class DatabaseConfig {

    private static final Logger log = LoggerFactory.getLogger(DatabaseConfig.class);

    private final HikariDataSource dataSource;
    private final int              batchSize;

    public DatabaseConfig() {
        Properties props = loadProperties();

        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(props.getProperty("db.url"));
        config.setUsername(props.getProperty("db.username"));
        config.setPassword(props.getProperty("db.password"));
        config.setMaximumPoolSize(Integer.parseInt(props.getProperty("db.pool.size", "10")));
        config.setConnectionTimeout(Long.parseLong(props.getProperty("db.pool.connection.timeout.ms", "30000")));
        config.setIdleTimeout(Long.parseLong(props.getProperty("db.pool.idle.timeout.ms", "600000")));
        config.setMaxLifetime(Long.parseLong(props.getProperty("db.pool.max.lifetime.ms", "1800000")));
        config.setPoolName("GraphSearchPool");

        this.dataSource = new HikariDataSource(config);
        this.batchSize  = Integer.parseInt(props.getProperty("db.batch.size", "500"));

        log.info("HikariCP pool initialised — url={}, poolSize={}",
                props.getProperty("db.url"), props.getProperty("db.pool.size"));
    }

    public HikariDataSource getDataSource() {
        return dataSource;
    }

    public int getBatchSize() {
        return batchSize;
    }

    public void close() {
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
            log.info("HikariCP pool closed.");
        }
    }

    // -------------------------------------------------------------------------

    private Properties loadProperties() {
        Properties props = new Properties();
        try (InputStream is = getClass().getClassLoader().getResourceAsStream("application.properties")) {
            if (is == null) {
                throw new IllegalStateException("application.properties not found on classpath");
            }
            props.load(is);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load application.properties", e);
        }
        return props;
    }
}
