package at.optit.jrrender;

import java.sql.Connection;
import java.sql.SQLException;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

/**
 * The JDBC pool. A fixed-size pool, one connection per concurrent fill, kept warm
 * so a request never waits for a logon. The pool starts even when the database is
 * down and keeps trying, so the service (and its health check) comes up anyway.
 */
final class Database implements AutoCloseable {

    static final String MODULE = "jr-render-api";

    private final HikariDataSource pool;
    private final boolean oracle;

    Database(Config config) {
        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName(MODULE);
        hikari.setJdbcUrl(config.dbUrl());
        hikari.setUsername(config.dbUser());
        hikari.setPassword(config.dbPassword());
        hikari.setMaximumPoolSize(config.maxConcurrentFills());
        hikari.setMinimumIdle(config.maxConcurrentFills());
        hikari.setConnectionTimeout(Math.max(250, config.queueTimeout().toMillis()));
        hikari.setInitializationFailTimeout(-1);
        this.oracle = config.dbUrl().startsWith("jdbc:oracle:");
        if (oracle) {
            // Oracle fetches 10 rows per round trip unless told otherwise, and parses
            // every statement anew without a cache: both cost most where a subreport
            // runs its query once per row of its master.
            hikari.addDataSourceProperty("defaultRowPrefetch", String.valueOf(config.fetchSize()));
            hikari.addDataSourceProperty("oracle.jdbc.implicitStatementCacheSize",
                    String.valueOf(config.statementCacheSize()));
            hikari.addDataSourceProperty("v$session.program", MODULE);
        }
        this.pool = new HikariDataSource(hikari);
    }

    /**
     * A connection tagged with the report it serves, so the database's session views
     * (module / action) show which report a query belongs to.
     */
    Connection connection(String report) throws SQLException {
        Connection connection = pool.getConnection();
        if (oracle) {
            try {
                connection.setClientInfo("OCSID.MODULE", MODULE);
                connection.setClientInfo("OCSID.ACTION", truncate(report, 32));
            } catch (SQLException e) {
                // Tagging is a diagnostic aid only.
            }
        }
        return connection;
    }

    @Override
    public void close() {
        pool.close();
    }

    private static String truncate(String value, int length) {
        return value.length() <= length ? value : value.substring(value.length() - length);
    }
}
