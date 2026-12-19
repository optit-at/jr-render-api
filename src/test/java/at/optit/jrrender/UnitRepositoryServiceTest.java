package at.optit.jrrender;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import net.sf.jasperreports.engine.DefaultJasperReportsContext;
import net.sf.jasperreports.engine.JRException;
import net.sf.jasperreports.repo.RepositoryUtil;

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
}
