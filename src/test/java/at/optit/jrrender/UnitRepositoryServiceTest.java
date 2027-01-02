package at.optit.jrrender;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpServer;

import net.sf.jasperreports.dataadapters.repo.DataAdapterResource;
import net.sf.jasperreports.engine.DefaultJasperReportsContext;
import net.sf.jasperreports.engine.JRException;
import net.sf.jasperreports.engine.JRRuntimeException;
import net.sf.jasperreports.engine.util.JRSaver;
import net.sf.jasperreports.repo.RepositoryUtil;
import net.sf.jasperreports.repo.ResourceBundleResource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The repository a fill sees, through JasperReports' own lookup. */
class UnitRepositoryServiceTest {

    @TempDir
    Path temp;

    private Path root;
    private RepositoryUtil repository;

    @BeforeEach
    void setUp() throws IOException {
        root = temp.resolve("reports");
        Fixtures.copyTo(root);
        Files.writeString(temp.resolve("secret.txt"), "secret");
        ReportStore store = new ReportStore(root, DefaultJasperReportsContext.getInstance());
        store.loadAll();
        ReportStore.Unit unit = store.unit("Demo/invoice").orElseThrow();
        repository = RepositoryUtil.getInstance(new UnitContext(App.baseContext(Config.fromEnv(java.util.Map.of(
                "JR_AUTH_USER", "u", "JR_AUTH_PASSWORD", "p"))), store, unit));
    }

    @Test
    void readsTheUnitsFilesAndTheClasspath() throws Exception {
        assertArrayEquals(Files.readAllBytes(root.resolve("Demo/invoice/logo")), repository.getBytesFromLocation("repo:logo"));
        assertNotNull(repository.getReport(null, "repo:/Demo/shared/footer.jrxml"));
        assertNotNull(repository.getBytesFromLocation("jasperreports_extension.properties"), "a classpath name");
    }

    @Test
    void readsNoOtherFile() throws IOException {
        Path secret = temp.resolve("secret.txt");
        for (String location : new String[] {
            secret.toString(),
            "file:" + secret,
            secret.toUri().toString(),
            "jar:" + secret.toUri() + "!/x",
            "repo:../../../secret.txt",
            "repo:" + secret,
            // A path relative to the working directory: the build file, when the tests run.
            "build.gradle.kts",
            Path.of("build.gradle.kts").toAbsolutePath().toString()
        }) {
            assertThrows(JRException.class, () -> repository.getBytesFromLocation(location), location);
        }
    }

    /** A caller can choose a location that a report builds from a parameter; code must not come from there. */
    @Test
    void fetchesDataButNoCodeFromTheWeb() throws Exception {
        ByteArrayOutputStream report = new ByteArrayOutputStream();
        JRSaver.saveObject(repository.getReport(null, "repo:/Demo/shared/footer.jrxml"), report);
        Map<String, byte[]> web = Map.of(
                "/logo", Files.readAllBytes(root.resolve("Demo/invoice/logo")),
                "/texts.properties", "title=Hello".getBytes(StandardCharsets.UTF_8),
                "/report.jasper", report.toByteArray(),
                "/adapter.jrdax", "<emptyDataAdapter/>".getBytes(StandardCharsets.UTF_8));
        List<String> fetched = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            fetched.add(exchange.getRequestURI().getPath());
            byte[] body = web.get(exchange.getRequestURI().getPath());
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            String host = "127.0.0.1:" + server.getAddress().getPort();
            assertArrayEquals(web.get("/logo"), repository.getBytesFromLocation("http://" + host + "/logo"));
            assertEquals("Hello", repository.getResourceFromLocation("http://" + host + "/texts.properties",
                    ResourceBundleResource.class).getResourceBundle().getString("title"));
            for (String scheme : new String[] {"http://", "HTTP://"}) {
                assertThrows(JRRuntimeException.class,
                        () -> repository.getReport(null, scheme + host + "/report.jasper"), scheme);
                assertThrows(JRRuntimeException.class, () -> repository.getResourceFromLocation(
                        scheme + host + "/adapter.jrdax", DataAdapterResource.class), scheme);
            }
            assertEquals(List.of("/logo", "/texts.properties"), fetched, "code is not even requested");
        } finally {
            server.stop(0);
        }
    }
}
