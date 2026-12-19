package at.optit.jrrender;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.Semaphore;

/** An in-memory H2 database in Oracle mode with the tables the fixtures query. */
public final class TestDatabase {

    static final String USER = "sa";
    static final String PASSWORD = "test";

    /** A permit for every SLEEP_MS call that has started. */
    static final Semaphore SLEEPING = new Semaphore(0);

    private TestDatabase() {
    }

    /** Creates the database and returns its JDBC URL; it lives until the JVM exits. */
    static String create(String name) throws SQLException {
        String url = "jdbc:h2:mem:" + name + ";MODE=Oracle;DB_CLOSE_DELAY=-1";
        try (Connection connection = DriverManager.getConnection(url, USER, PASSWORD);
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE invoice (id INTEGER PRIMARY KEY, customer VARCHAR(100), total DECIMAL(10,2))");
            statement.execute("CREATE TABLE invoice_line (invoice_id INTEGER, pos INTEGER, article VARCHAR(100), "
                    + "amount DECIMAL(10,2))");
            statement.execute("INSERT INTO invoice VALUES (1, 'acme corp', 30.00)");
            statement.execute("INSERT INTO invoice_line VALUES (1, 1, 'Widget', 10.00), (1, 2, 'Gadget', 20.00)");
            statement.execute("CREATE ALIAS SLEEP_MS FOR 'at.optit.jrrender.TestDatabase.sleep'");
        }
        return url;
    }

    /** Backs the SLEEP_MS alias. */
    public static int sleep(int millis) throws InterruptedException {
        SLEEPING.release();
        Thread.sleep(millis);
        return millis;
    }
}
