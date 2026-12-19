package at.optit.jrrender;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

import net.sf.jasperreports.engine.JRException;
import net.sf.jasperreports.engine.JRParameter;
import net.sf.jasperreports.engine.JasperFillManager;
import net.sf.jasperreports.engine.JasperPrint;
import net.sf.jasperreports.engine.JasperReport;
import net.sf.jasperreports.engine.JasperReportsContext;
import net.sf.jasperreports.engine.export.HtmlExporter;
import net.sf.jasperreports.engine.export.JRPdfExporter;
import net.sf.jasperreports.engine.fill.JRParameterDefaultValuesEvaluator;
import net.sf.jasperreports.export.SimpleExporterInput;
import net.sf.jasperreports.export.SimpleHtmlExporterOutput;
import net.sf.jasperreports.export.SimpleHtmlReportConfiguration;
import net.sf.jasperreports.export.SimpleOutputStreamExporterOutput;
import net.sf.jasperreports.export.SimplePdfExporterConfiguration;

/**
 * Fills and exports one report. At most {@code maxConcurrentFills} run at once;
 * further requests wait in arrival order up to the queue timeout and then get 503.
 * The document is exported into memory and only then answered, so every failure
 * becomes an error status before the first byte is sent.
 */
final class Renderer {

    private static final Logger LOG = Logger.getLogger(Renderer.class.getName());

    record Rendered(byte[] body, String contentType, int pages, long waitMillis, long fillMillis,
            long exportMillis) {
    }

    private final Config config;
    private final ReportStore store;
    private final Database database;
    private final JasperReportsContext baseContext;
    private final Semaphore gate;

    Renderer(Config config, ReportStore store, Database database, JasperReportsContext baseContext) {
        this.config = config;
        this.store = store;
        this.database = database;
        this.baseContext = baseContext;
        this.gate = new Semaphore(config.maxConcurrentFills(), true);
    }

    Rendered render(ReportStore.Unit unit, ReportPath.Format format, Map<String, List<String>> query) {
        JasperReport report = store.mainReport(unit);
        Map<String, Object> parameters = ParameterBinder.bind(report, query);
        long queued = System.nanoTime();
        acquire();
        try {
            long started = System.nanoTime();
            JasperReportsContext context = contextFor(unit);
            JasperPrint print = fill(unit, report, withNumberDefaults(unit, report, parameters, context), context);
            long filled = System.nanoTime();
            byte[] body = export(print, format, context);
            long exported = System.nanoTime();
            return new Rendered(body, format.contentType(), print.getPages().size(),
                    millis(queued, started), millis(started, filled), millis(filled, exported));
        } finally {
            gate.release();
        }
    }

    /**
     * Renders every unit once without a database, before the service reports ready, so
     * the first real request does not pay for loading fonts, the PDF library, the
     * expression runtimes and the JIT. Best effort: a report that needs data and fails
     * without it has still done its share of the warming.
     *
     * <p>Returns after the budget at the latest: a report that is still rendering then
     * (one that waits for an unreachable image URL, say) finishes in the background,
     * and the reports after it are skipped.
     */
    void warmUp() {
        Duration budget = config.warmupBudget();
        long deadline = System.nanoTime() + budget.toNanos();
        Thread worker = Thread.ofVirtual().name("warm-up").start(() -> warmUpUntil(deadline));
        try {
            if (!worker.join(budget)) {
                LOG.info("warm-up budget used up; the report in progress finishes in the background");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Takes no fill slot on purpose: once the budget is used up, the one report still
     * rendering would otherwise hold a slot for as long as it hangs (with a single slot,
     * the whole service). It runs without a database connection, so the pool is never
     * oversubscribed.
     */
    private void warmUpUntil(long deadline) {
        long start = System.nanoTime();
        int rendered = 0;
        for (ReportStore.Unit unit : store.units()) {
            if (System.nanoTime() > deadline) {
                LOG.info("warm-up budget used up; skipping the remaining reports");
                break;
            }
            try {
                JasperReportsContext context = contextFor(unit);
                JasperPrint print = JasperFillManager.getInstance(context)
                        .fill(store.mainReport(unit), new HashMap<>());
                export(print, ReportPath.Format.PDF, context);
                rendered++;
            } catch (JRException | RuntimeException e) {
                LOG.log(Level.FINE, "warm-up of " + unit.path() + " failed", e);
            }
        }
        int done = rendered;
        LOG.info(() -> String.format("warm-up rendered %d of %d reports in %d ms", done, store.unitCount(),
                (System.nanoTime() - start) / 1_000_000));
    }

    private void acquire() {
        try {
            if (!gate.tryAcquire(config.queueTimeout().toMillis(), TimeUnit.MILLISECONDS)) {
                throw new HttpError(503, "busy, try again later");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new HttpError(503, "shutting down");
        }
    }

    private JasperReportsContext contextFor(ReportStore.Unit unit) {
        return new UnitContext(baseContext, store, unit);
    }

    /**
     * JasperReports Server gives every parameter a request leaves out its default value,
     * converted to the parameter's class; JasperReports alone keeps whatever the
     * expression returns. In Groovy the default {@code 0} of a BigDecimal parameter is
     * an Integer, and the report's query fails on it. So number defaults are evaluated
     * here first and converted as the server converts them. If that evaluation fails,
     * the fill evaluates the defaults again and reports what is wrong.
     */
    private static Map<String, Object> withNumberDefaults(ReportStore.Unit unit, JasperReport report,
            Map<String, Object> parameters, JasperReportsContext context) {
        List<JRParameter> pending = ParameterBinder.numberDefaults(report, parameters);
        if (pending.isEmpty()) {
            return parameters;
        }
        Map<String, Object> defaults;
        try {
            defaults = JRParameterDefaultValuesEvaluator.evaluateParameterDefaultValues(context, report,
                    new HashMap<>(parameters));
        } catch (JRException | RuntimeException e) {
            LOG.log(Level.FINE, "the defaults of " + unit.path() + " are left to the fill", e);
            return parameters;
        }
        Map<String, Object> values = new HashMap<>(parameters);
        for (JRParameter parameter : pending) {
            Object value = defaults.get(parameter.getName());
            Object converted = ParameterBinder.numberAs(parameter.getValueClass(), value);
            if (converted != value) {
                values.put(parameter.getName(), converted);
            }
        }
        return values;
    }

    private JasperPrint fill(ReportStore.Unit unit, JasperReport report, Map<String, Object> parameters,
            JasperReportsContext context) {
        JasperFillManager filler = JasperFillManager.getInstance(context);
        if (database == null) {
            try {
                return filler.fill(report, parameters);
            } catch (JRException | RuntimeException e) {
                throw failure(unit, "fill", e);
            }
        }
        try (Connection connection = database.connection(unit.path())) {
            return filler.fill(report, parameters, connection);
        } catch (SQLException e) {
            throw new HttpError(503, "database unavailable", e);
        } catch (JRException | RuntimeException e) {
            throw failure(unit, "fill", e);
        }
    }

    private byte[] export(JasperPrint print, ReportPath.Format format, JasperReportsContext context) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
        try {
            switch (format) {
                case PDF -> exportPdf(print, context, out);
                case HTML -> exportHtml(print, context, out);
            }
        } catch (JRException | RuntimeException e) {
            throw new HttpError(500, "export failed", e);
        }
        return out.toByteArray();
    }

    private void exportPdf(JasperPrint print, JasperReportsContext context, OutputStream out) throws JRException {
        JRPdfExporter exporter = new JRPdfExporter(context);
        exporter.setExporterInput(new SimpleExporterInput(print));
        exporter.setExporterOutput(new SimpleOutputStreamExporterOutput(out));
        SimplePdfExporterConfiguration configuration = new SimplePdfExporterConfiguration();
        configuration.setCompressed(config.pdfCompressed());
        exporter.setConfiguration(configuration);
        exporter.exportReport();
    }

    private static void exportHtml(JasperPrint print, JasperReportsContext context, OutputStream out)
            throws JRException {
        HtmlExporter exporter = new HtmlExporter(context);
        exporter.setExporterInput(new SimpleExporterInput(print));
        exporter.setExporterOutput(new SimpleHtmlExporterOutput(out, "UTF-8"));
        // Images inline as data URIs: there is no image endpoint to link to.
        SimpleHtmlReportConfiguration configuration = new SimpleHtmlReportConfiguration();
        configuration.setEmbedImage(Boolean.TRUE);
        exporter.setConfiguration(configuration);
        exporter.exportReport();
    }

    /** A lost or refused database connection is worth a retry (503); anything else is not (500). */
    private static HttpError failure(ReportStore.Unit unit, String step, Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLRecoverableException || cause instanceof SQLTransientException
                    || cause instanceof SQLNonTransientConnectionException) {
                return new HttpError(503, "database unavailable", e);
            }
        }
        return new HttpError(500, step + " of " + unit.path() + " failed", e);
    }

    private static long millis(long from, long to) {
        return (to - from) / 1_000_000;
    }
}
