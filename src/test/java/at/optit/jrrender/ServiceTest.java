package at.optit.jrrender;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The service end to end: HTTP, auth, parameters, H2 data, PDF and HTML. */
class ServiceTest {

    private static final String USER = "reports";
    private static final String PASSWORD = "only-for-tests";
    private static final String REPORTS = "/jasperserver/rest_v2/reports/";

    @TempDir
    static Path reports;

    private static App app;
    private static HttpClient client;
    private static String base;

    @BeforeAll
    static void start() throws Exception {
        Fixtures.copyTo(reports);
        Map<String, String> env = new HashMap<>();
        env.put("JR_REPORTS_DIR", reports.toString());
        env.put("JR_BIND_ADDRESS", "127.0.0.1");
        env.put("JR_PORT", "0");
        env.put("JR_AUTH_USER", USER);
        env.put("JR_AUTH_PASSWORD", PASSWORD);
        env.put("JR_DB_URL", TestDatabase.create("service"));
        env.put("JR_DB_USER", TestDatabase.USER);
        env.put("JR_DB_PASSWORD", TestDatabase.PASSWORD);
        // One fill at a time and no queue, so the busy answer can be provoked.
        env.put("JR_MAX_CONCURRENT_FILLS", "1");
        env.put("JR_QUEUE_TIMEOUT_SECONDS", "0");
        env.put("JR_RELOAD_INTERVAL_SECONDS", "0");
        app = new App(Config.fromEnv(env));
        app.start();
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        base = "http://127.0.0.1:" + app.port();
    }

    @AfterAll
    static void stop() {
        if (app != null) {
            app.close();
        }
    }

    @Test
    void healthShowsCountsOnly() throws Exception {
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create(base + "/health")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        assertEquals("{\"status\":\"ok\",\"reports\":5,\"failed\":1}\n", response.body());
        assertTrue(response.headers().firstValue("X-Request-Id").isPresent());
        assertEquals(404, client.send(HttpRequest.newBuilder(URI.create(base + "/healthz")).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode());
    }

    @Test
    void rendersAPdfWithDataSubreportsImagesAndBarcodes() throws Exception {
        HttpResponse<byte[]> response = get("Demo/invoice.pdf?invoiceId=1", USER, PASSWORD);
        assertEquals(200, response.statusCode());
        assertEquals("application/pdf", response.headers().firstValue("Content-Type").orElseThrow());
        assertEquals("attachment; filename=\"invoice.pdf\"",
                response.headers().firstValue("Content-Disposition").orElseThrow());
        assertEquals(response.body().length,
                Integer.parseInt(response.headers().firstValue("Content-Length").orElseThrow()));
        try (PDDocument pdf = Loader.loadPDF(response.body())) {
            String text = new PDFTextStripper().getText(pdf);
            assertTrue(text.contains("Invoice 1 for ACME CORP"), "Groovy expression: " + text);
            assertTrue(text.contains("1. Widget") && text.contains("2. Gadget"), "local subreport: " + text);
            assertTrue(text.contains("Shared footer"), "shared subreport: " + text);
            PDPage page = pdf.getPage(0);
            assertTrue(hasImage(page.getResources()), "the unit's logo, loaded by the shared subreport");
            Iterator<PDStream> contents = page.getContentStreams();
            assertTrue(contents.hasNext());
            assertTrue(contents.next().getFilters().contains(COSName.FLATE_DECODE), "compressed by default");
        }
    }

    @Test
    void rendersHtmlWithEmbeddedImages() throws Exception {
        HttpResponse<byte[]> response = get("Demo/invoice.html?invoiceId=1", USER, PASSWORD);
        assertEquals(200, response.statusCode());
        assertEquals("text/html; charset=UTF-8", response.headers().firstValue("Content-Type").orElseThrow());
        String html = new String(response.body(), StandardCharsets.UTF_8);
        assertTrue(html.contains("ACME CORP"), html);
        assertTrue(html.contains("data:image/png;base64,"), "images inline");
    }

    @Test
    void passesTypedParameters() throws Exception {
        HttpResponse<byte[]> response = get("Demo/params.html?count=7&amount=12.50&day=2026-12-19&flag=true"
                + "&ids=1&ids=2&name=Zoe%20M+Smith&userLocale=de_AT&ignored=1", USER, PASSWORD);
        assertEquals(200, response.statusCode());
        String html = new String(response.body(), StandardCharsets.UTF_8);
        for (String expected : new String[] {"count=7", "amount=12.50", "day=2026-12-19", "flag=true",
            "ids=[1, 2]", "name=Zoe M Smith", "locale=de_AT"}) {
            assertTrue(html.contains(expected), expected + " in " + html);
        }
    }

    @Test
    void convertsANumberDefaultToTheDeclaredClassAsTheServerDoes() throws Exception {
        // minTotal is a BigDecimal whose Groovy default, 0, is an Integer; the query binds it.
        assertTrue(html("Demo/invoice.html?invoiceId=1").contains("ACME CORP"), "the default");
        assertTrue(html("Demo/invoice.html?invoiceId=1&minTotal=30").contains("ACME CORP"), "a value sent");
        assertFalse(html("Demo/invoice.html?invoiceId=1&minTotal=30.01").contains("ACME CORP"), "a value sent");
    }

    @Test
    void refusesWrongOrMissingCredentials() throws Exception {
        HttpResponse<byte[]> missing = client.send(
                HttpRequest.newBuilder(URI.create(base + REPORTS + "Demo/plain.pdf")).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(401, missing.statusCode());
        assertTrue(missing.headers().firstValue("WWW-Authenticate").orElseThrow().startsWith("Basic"));
        assertTrue(missing.headers().firstValue("X-Request-Id").isPresent(), "an id also for a refused request");
        assertEquals(401, get("Demo/plain.pdf", USER, "wrong").statusCode());
        assertEquals(401, get("Demo/plain.pdf", "other", PASSWORD).statusCode());
    }

    @Test
    void answersErrorsWithStatusAndShortMessage() throws Exception {
        assertError(404, "not found", get("Demo/nothing.pdf", USER, PASSWORD));
        assertError(404, "not found", get("Demo/plain.xls", USER, PASSWORD));
        assertError(404, "not found", get("Demo/%2e%2e/plain.pdf", USER, PASSWORD));
        assertError(404, "not found", get("Demo/shared.pdf", USER, PASSWORD));
        assertError(400, "parameter count: cannot read 'abc' as Integer",
                get("Demo/params.pdf?count=abc", USER, PASSWORD));
        assertError(500, "report Demo/broken does not compile", get("Demo/broken.pdf", USER, PASSWORD));
        HttpResponse<byte[]> post = client.send(HttpRequest.newBuilder(URI.create(base + REPORTS + "Demo/plain.pdf"))
                .header("Authorization", basic(USER, PASSWORD))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofByteArray());
        assertError(405, "method not allowed", post);
        assertEquals("GET", post.headers().firstValue("Allow").orElseThrow());
        assertEquals(404, client.send(HttpRequest.newBuilder(URI.create(base + "/jasperserver/")).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode());
    }

    @Test
    void logsEachRequestWithItsOwnDetailsAndNoParameterValues() throws Exception {
        List<String> lines = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.logging.Logger logger = java.util.logging.Logger.getLogger(HttpApi.class.getName());
        java.util.logging.Handler capture = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord logRecord) {
                lines.add(new java.util.logging.SimpleFormatter().formatMessage(logRecord));
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        logger.addHandler(capture);
        try {
            assertEquals(200, get("Demo/params.pdf?name=private-value", USER, PASSWORD).statusCode());
            assertEquals(404, get("Demo/nothing.pdf", USER, PASSWORD).statusCode());
            assertEquals(401, get("Demo/plain.pdf", USER, "wrong").statusCode());
            // A request is logged after it is answered, so a line can still be on its way.
            List<String> reportNames = List.of("params.pdf", "nothing.pdf", "plain.pdf");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!reportNames.stream().allMatch(name -> lines.stream().anyMatch(l -> l.contains(name)))
                    && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
        } finally {
            logger.removeHandler(capture);
        }
        String rendered = lines.stream().filter(l -> l.contains("params.pdf")).findFirst().orElseThrow();
        String missing = lines.stream().filter(l -> l.contains("nothing.pdf")).findFirst().orElseThrow();
        String refused = lines.stream().filter(l -> l.contains("plain.pdf")).findFirst().orElseThrow();
        assertTrue(rendered.contains(" 200 pages=1 "), rendered);
        assertTrue(missing.contains(" 404 total="), "no details of another request: " + missing);
        assertTrue(refused.contains(" 401 total="), refused);
        assertTrue(lines.stream().noneMatch(l -> l.contains("private-value")), String.join("\n", lines));
    }

    @Test
    void parsesQueryStringsLikeAFormPost() {
        assertEquals(Map.of("a", List.of("1", "x y"), "b", List.of(""), "c", List.of("=")),
                HttpApi.query("a=1&&a=x+y&b&c=%3D&=dropped"));
        assertEquals(Map.of(), HttpApi.query(null));
        HttpError error = assertThrows(HttpError.class, () -> HttpApi.query("name=%ZZ"));
        assertEquals(400, error.status());
        assertEquals("malformed query string", error.getMessage());
    }

    @Test
    void echoesASafeRequestId() throws Exception {
        HttpResponse<byte[]> given = client.send(request("Demo/plain.pdf").header("X-Request-Id", "abc-123").build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals("abc-123", given.headers().firstValue("X-Request-Id").orElseThrow());
        HttpResponse<byte[]> unsafe = client.send(request("Demo/plain.pdf").header("X-Request-Id", "a b<c>").build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertTrue(unsafe.headers().firstValue("X-Request-Id").orElseThrow()
                .matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"));
    }

    @Test
    void answersBusyWhenEveryFillSlotIsTaken() throws Exception {
        TestDatabase.SLEEPING.drainPermits();
        CompletableFuture<HttpResponse<byte[]>> slow = client.sendAsync(request("Demo/slow.pdf?ms=2000").build(),
                HttpResponse.BodyHandlers.ofByteArray());
        // Its query runs, so it holds the only fill slot.
        assertTrue(TestDatabase.SLEEPING.tryAcquire(10, TimeUnit.SECONDS), "the slow fill did not start");
        assertError(503, "busy, try again later", get("Demo/slow.pdf?ms=0", USER, PASSWORD));
        assertEquals(200, slow.get().statusCode());
    }

    private static boolean hasImage(PDResources resources) throws IOException {
        for (COSName name : resources.getXObjectNames()) {
            if (resources.getXObject(name) instanceof PDImageXObject) {
                return true;
            }
        }
        return false;
    }

    private static void assertError(int status, String message, HttpResponse<byte[]> response) {
        assertEquals(status, response.statusCode());
        assertEquals(message + "\n", new String(response.body(), StandardCharsets.UTF_8));
        assertEquals("text/plain; charset=UTF-8", response.headers().firstValue("Content-Type").orElseThrow());
    }

    private static String html(String report) throws IOException, InterruptedException {
        HttpResponse<byte[]> response = get(report, USER, PASSWORD);
        assertEquals(200, response.statusCode(), report);
        return new String(response.body(), StandardCharsets.UTF_8);
    }

    private static HttpResponse<byte[]> get(String report, String user, String password)
            throws IOException, InterruptedException {
        return client.send(HttpRequest.newBuilder(URI.create(base + REPORTS + report))
                .header("Authorization", basic(user, password)).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static HttpRequest.Builder request(String report) {
        return HttpRequest.newBuilder(URI.create(base + REPORTS + report)).header("Authorization", basic(USER, PASSWORD));
    }

    private static String basic(String user, String password) {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
    }
}
