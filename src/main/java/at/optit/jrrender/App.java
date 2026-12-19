package at.optit.jrrender;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Properties;
import java.util.logging.Logger;

import net.sf.jasperreports.engine.DefaultJasperReportsContext;
import net.sf.jasperreports.engine.JasperReportsContext;
import net.sf.jasperreports.engine.SimpleJasperReportsContext;
import net.sf.jasperreports.repo.FileRepositoryPersistenceServiceFactory;
import net.sf.jasperreports.repo.PersistenceServiceFactory;

/**
 * Wires the parts together. Start order: listen (the health check answers
 * "starting"), compile every report, warm up, then accept report requests.
 */
final class App implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(App.class.getName());

    private final Config config;
    private ReportStore store;
    private Database database;
    private HttpApi http;

    App(Config config) {
        this.config = config;
    }

    void start() throws IOException {
        LOG.info(() -> "starting with " + config);
        JasperReportsContext context = baseContext(config);
        store = new ReportStore(config.reportsDir(), context);
        database = config.hasDatabase() ? new Database(config) : null;
        Renderer renderer = new Renderer(config, store, database, context);
        http = new HttpApi(config, store, renderer);
        http.start();
        store.loadAll();
        if (config.warmup()) {
            renderer.warmUp();
        }
        if (!config.reloadInterval().isZero()) {
            store.startReloading(config.reloadInterval());
        }
        http.markReady();
        LOG.info("ready");
    }

    int port() {
        return http.port();
    }

    @Override
    public void close() {
        if (http != null) {
            http.close();
        }
        if (store != null) {
            store.close();
        }
        if (database != null) {
            database.close();
        }
    }

    /**
     * The JasperReports settings of this instance. The defaults make the same reports
     * come out as JasperReports Server 7.8 (library 6.14) renders them: a font that is
     * not installed falls back to the JVM's default instead of failing the report; the
     * HTML breaks text where the fill measured it, rather than wherever the browser
     * wraps; and text is measured as before library 6.20, which truncated a text's
     * height, so a stretching text is not up to a point taller and nothing below it
     * moves. {@code JR_JASPER_PROPERTIES} can override each of them.
     */
    static JasperReportsContext baseContext(Config config) {
        SimpleJasperReportsContext context = new SimpleJasperReportsContext(DefaultJasperReportsContext.getInstance());
        // How a file found by UnitRepositoryService is read (images, resource bundles,
        // .jasper files); the default registry only knows the classpath service's.
        context.setExtensions(PersistenceServiceFactory.class,
                List.of(FileRepositoryPersistenceServiceFactory.getInstance()));
        context.setProperty("net.sf.jasperreports.awt.ignore.missing.font", "true");
        context.setProperty("net.sf.jasperreports.text.save.line.breaks", "true");
        context.setProperty("net.sf.jasperreports.legacy.text.measuring", "true");
        context.setProperty("net.sf.jasperreports.jdbc.fetch.size", String.valueOf(config.fetchSize()));
        if (config.jasperPropertiesFile() != null) {
            Properties properties = new Properties();
            try (InputStream in = Files.newInputStream(config.jasperPropertiesFile())) {
                properties.load(in);
            } catch (IOException e) {
                throw new UncheckedIOException("cannot read JR_JASPER_PROPERTIES " + config.jasperPropertiesFile(), e);
            }
            properties.stringPropertyNames().forEach(name -> context.setProperty(name, properties.getProperty(name)));
        }
        return context;
    }
}
