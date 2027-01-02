package at.optit.jrrender;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

import com.sun.net.httpserver.BasicAuthenticator;
import com.sun.net.httpserver.Filter;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * The HTTP side: {@code GET /jasperserver/rest_v2/reports/<unit>.<pdf|html>} behind
 * basic auth, and {@code GET /health} without it. Every request runs on its own
 * virtual thread; the renderer decides how many fill at once.
 */
final class HttpApi implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(HttpApi.class.getName());
    private static final Pattern REQUEST_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final String REQUEST_ID_HEADER = "X-Request-Id";
    // Handed from the handler to the access log of its request. Not an exchange
    // attribute: the JDK keeps those per context, shared by concurrent requests. The
    // filter and the handler of a request run on the same thread.
    private static final ThreadLocal<Renderer.Rendered> RENDERED = new ThreadLocal<>();
    // Both together stay below podman's default stop timeout of 10 seconds.
    private static final Duration STOP_GRACE = Duration.ofSeconds(8);
    private static final Duration TERMINATION_WAIT = Duration.ofSeconds(1);

    private final ReportStore store;
    private final Renderer renderer;
    private final HttpServer server;
    private final ExecutorService executor;
    private volatile boolean ready;

    HttpApi(Config config, ReportStore store, Renderer renderer) throws IOException {
        this.store = store;
        this.renderer = renderer;
        this.server = HttpServer.create(new InetSocketAddress(config.bindAddress(), config.port()), 0);
        this.executor = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(executor);
        server.createContext("/", this::notFound).getFilters().add(new Access(true));
        // The health check runs every few seconds: an id, but no log line.
        server.createContext("/health", this::health).getFilters().add(new Access(false));
        HttpContext reports = server.createContext(ReportPath.PREFIX, this::report);
        reports.getFilters().add(new Access(true));
        reports.setAuthenticator(new Credentials(config.authUser(), config.authPassword()));
    }

    void start() {
        server.start();
        LOG.info("listening on " + server.getAddress());
    }

    void markReady() {
        ready = true;
    }

    int port() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        ready = false;
        server.stop((int) STOP_GRACE.toSeconds());
        // A request stuck in a query or a fetch must not hold the shutdown, which still
        // has the connection pool to close.
        executor.shutdownNow();
        try {
            if (!executor.awaitTermination(TERMINATION_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
                LOG.warning("requests still running at shutdown are abandoned");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void notFound(HttpExchange exchange) throws IOException {
        try (exchange) {
            sendText(exchange, 404, "not found");
        }
    }

    private void health(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!"/health".equals(exchange.getRequestURI().getRawPath())) {
                sendText(exchange, 404, "not found");
            } else if (!"GET".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "GET");
                sendText(exchange, 405, "method not allowed");
            } else if (!ready) {
                send(exchange, 503, "application/json", "{\"status\":\"starting\"}\n".getBytes(StandardCharsets.UTF_8));
            } else {
                // Counts only: the names of the reports are none of an anonymous caller's business.
                String body = "{\"status\":\"ok\",\"reports\":" + store.unitCount() + ",\"failed\":"
                        + store.failedCount() + "}\n";
                send(exchange, 200, "application/json", body.getBytes(StandardCharsets.UTF_8));
            }
        }
    }

    private void report(HttpExchange exchange) throws IOException {
        String requestId = exchange.getResponseHeaders().getFirst(REQUEST_ID_HEADER);
        String path = exchange.getRequestURI().getRawPath();
        try (exchange) {
            try {
                Renderer.Rendered rendered = handle(exchange, path);
                RENDERED.set(rendered);
                exchange.getResponseHeaders().set("Content-Disposition",
                        "attachment; filename=\"" + fileName(path) + "\"");
                send(exchange, 200, rendered.contentType(), rendered.body());
            } catch (HttpError e) {
                if (e.status() >= 500 && e.getCause() != null) {
                    LOG.log(Level.WARNING, "[" + requestId + "] " + path + ": " + e.getMessage(), e.getCause());
                }
                if (e.status() == 405) {
                    exchange.getResponseHeaders().set("Allow", "GET");
                }
                sendText(exchange, e.status(), e.getMessage());
            } catch (RuntimeException e) {
                LOG.log(Level.SEVERE, "[" + requestId + "] " + path + ": unexpected failure", e);
                sendText(exchange, 500, "internal error");
            }
        }
    }

    private Renderer.Rendered handle(HttpExchange exchange, String path) {
        if (!"GET".equals(exchange.getRequestMethod())) {
            throw new HttpError(405, "method not allowed");
        }
        if (!ready) {
            throw new HttpError(503, "starting, try again later");
        }
        ReportPath report = ReportPath.parse(path).orElseThrow(() -> new HttpError(404, "not found"));
        ReportStore.Unit unit = store.unit(report.unit()).orElseThrow(() -> new HttpError(404, "not found"));
        Map<String, List<String>> query = query(exchange.getRequestURI().getRawQuery());
        return renderer.render(unit, report.format(), query);
    }

    static Map<String, List<String>> query(String rawQuery) {
        Map<String, List<String>> query = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return query;
        }
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String name = decode(eq < 0 ? pair : pair.substring(0, eq));
            String value = eq < 0 ? "" : decode(pair.substring(eq + 1));
            if (!name.isEmpty()) {
                query.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
            }
        }
        return query;
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new HttpError(400, "malformed query string");
        }
    }

    private static String requestId(HttpExchange exchange) {
        String given = exchange.getRequestHeaders().getFirst(REQUEST_ID_HEADER);
        if (given != null && REQUEST_ID.matcher(given).matches()) {
            return given;
        }
        return UUID.randomUUID().toString();
    }

    /** The last path segment; the path has been validated before this is reached. */
    private static String fileName(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private static void sendText(HttpExchange exchange, int status, String message) throws IOException {
        send(exchange, status, "text/plain; charset=UTF-8", (message + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange exchange, int status, String contentType, byte[] body)
            throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    /** One line per request. Parameter values stay out: they can carry personal data. */
    private static void log(String requestId, String method, String path, int status, Renderer.Rendered rendered,
            long start) {
        long total = (System.nanoTime() - start) / 1_000_000;
        String safePath = path.length() > 200 ? path.substring(0, 200) + "..." : path;
        String details = Optional.ofNullable(rendered)
                .map(r -> String.format(" pages=%d bytes=%d wait=%dms fill=%dms export=%dms", r.pages(),
                        r.body().length, r.waitMillis(), r.fillMillis(), r.exportMillis()))
                .orElse("");
        LOG.info(() -> String.format("[%s] %s %s %d%s total=%dms", requestId, method, safePath, status, details,
                total));
    }

    /**
     * Gives every request an id (the caller's, if it sends a plain one) and, unless
     * turned off, its access log line. It runs before authentication, so a refused
     * request gets both too.
     */
    private static final class Access extends Filter {

        private final boolean log;

        Access(boolean log) {
            this.log = log;
        }

        @Override
        public String description() {
            return "request id and access log";
        }

        @Override
        public void doFilter(HttpExchange exchange, Chain chain) throws IOException {
            long start = System.nanoTime();
            String requestId = requestId(exchange);
            exchange.getResponseHeaders().set(REQUEST_ID_HEADER, requestId);
            RENDERED.remove();
            try {
                chain.doFilter(exchange);
            } finally {
                Renderer.Rendered rendered = RENDERED.get();
                RENDERED.remove();
                if (log) {
                    HttpApi.log(requestId, exchange.getRequestMethod(), exchange.getRequestURI().getRawPath(),
                            exchange.getResponseCode(), rendered, start);
                }
            }
        }
    }

    /** One user and password per instance, compared in constant time. */
    private static final class Credentials extends BasicAuthenticator {

        private final byte[] user;
        private final byte[] password;

        Credentials(String user, String password) {
            super("jr-render-api", StandardCharsets.UTF_8);
            this.user = sha256(user);
            this.password = sha256(password);
        }

        @Override
        public boolean checkCredentials(String user, String password) {
            boolean userMatches = MessageDigest.isEqual(this.user, sha256(user));
            boolean passwordMatches = MessageDigest.isEqual(this.password, sha256(password));
            return userMatches & passwordMatches;
        }

        private static byte[] sha256(String value) {
            try {
                return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("SHA-256 is missing from this JVM", e);
            }
        }
    }
}
