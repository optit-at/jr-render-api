package at.optit.jrrender;

import java.util.logging.Level;
import java.util.logging.Logger;

/** Entry point: configuration from the environment, logs to stdout. */
public final class Main {

    private static final Logger LOG = Logger.getLogger(Main.class.getName());

    private Main() {
    }

    public static void main(String[] args) {
        LogSetup.init();
        // The JDK HTTP server waits forever for a slow client's request by default.
        System.setProperty("sun.net.httpserver.maxReqTime",
                System.getProperty("sun.net.httpserver.maxReqTime", "30"));
        Config config;
        try {
            config = Config.fromEnv(System.getenv());
        } catch (IllegalArgumentException e) {
            LOG.severe("configuration: " + e.getMessage());
            System.exit(2);
            return;
        }
        App app = new App(config);
        Runtime.getRuntime().addShutdownHook(new Thread(app::close, "shutdown"));
        try {
            app.start();
        } catch (Exception e) {
            LOG.log(Level.SEVERE, "start failed", e);
            System.exit(1);
        }
    }
}
