package at.optit.jrrender;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;

import net.sf.jasperreports.engine.DefaultJasperReportsContext;
import net.sf.jasperreports.engine.JRRuntimeException;
import net.sf.jasperreports.engine.JasperReport;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReportStoreTest {

    @TempDir
    Path temp;

    private Path root;
    private ReportStore store;

    @BeforeEach
    void load() {
        root = temp.resolve("reports");
        Fixtures.copyTo(root);
        store = new ReportStore(root, DefaultJasperReportsContext.getInstance());
    }

    @Test
    void compilesEveryUnitAndCountsFailures() {
        store.loadAll();
        assertEquals(5, store.unitCount());
        assertEquals(1, store.failedCount());
        assertTrue(store.unit("Demo/invoice").isPresent());
        assertTrue(store.unit("Demo/shared").isEmpty(), "a folder without main.jrxml is no unit");
        HttpError error = assertThrows(HttpError.class, () -> store.mainReport(store.unit("Demo/broken").orElseThrow()));
        assertEquals(500, error.status());
    }

    @Test
    void resolvesLocationsLikeTheServer() {
        store.loadAll();
        ReportStore.Unit invoice = store.unit("Demo/invoice").orElseThrow();
        Path unitDir = root.resolve("Demo/invoice");
        assertEquals(unitDir.resolve("logo"), store.resolve(invoice, "repo:logo"));
        assertEquals(unitDir.resolve("logo"), store.resolve(invoice, "logo"));
        assertEquals(root.resolve("Demo/shared/footer.jrxml"), store.resolve(invoice, "repo:/Demo/shared/footer.jrxml"));
        assertEquals(unitDir.resolve("lines.jrxml"), store.resolve(invoice, "repo:lines.jasper"),
                "a .jasper reference takes the jrxml beside it");
        assertNull(store.resolve(invoice, "repo:missing.png"));
        assertNull(store.resolve(invoice, ""));
        assertNull(store.resolve(invoice, null));
    }

    @Test
    void neverResolvesOutsideTheRoot() throws IOException {
        // A sibling whose name starts with the root's name must not pass a prefix check either.
        Files.createDirectories(temp.resolve("reports2"));
        Files.writeString(temp.resolve("reports2/secret"), "secret");
        Files.writeString(temp.resolve("secret"), "secret");
        store.loadAll();
        ReportStore.Unit invoice = store.unit("Demo/invoice").orElseThrow();
        assertNull(store.resolve(invoice, "repo:../../../secret"));
        assertNull(store.resolve(invoice, "../../../secret"));
        assertNull(store.resolve(invoice, "repo:/../secret"));
        assertNull(store.resolve(invoice, "repo:/../reports2/secret"));
        assertNull(store.resolve(invoice, "file:" + temp.resolve("secret")));
        assertNull(store.resolve(invoice, "C:\\secret"));
        assertNull(store.resolve(invoice, "http://example.invalid/logo"));
    }

    @Test
    void neverResolvesHiddenFiles() throws IOException {
        Files.createDirectories(root.resolve(".git"));
        Files.writeString(root.resolve(".git/config"), "secret");
        Files.createDirectories(root.resolve("Demo/invoice/.cache"));
        Files.copy(root.resolve("Demo/invoice/logo"), root.resolve("Demo/invoice/.cache/logo"));
        Files.copy(root.resolve("Demo/invoice/lines.jrxml"), root.resolve("Demo/invoice/.lines.jrxml.Ab12Cd"));
        store.loadAll();
        ReportStore.Unit invoice = store.unit("Demo/invoice").orElseThrow();
        assertNull(store.resolve(invoice, "repo:/.git/config"));
        assertNull(store.resolve(invoice, "repo:.cache/logo"));
        assertNull(store.resolve(invoice, "repo:.lines.jrxml.Ab12Cd"));
    }

    @Test
    void keepsItsReportsWhileTheFolderIsGone() throws IOException {
        store.loadAll();
        Path away = temp.resolve("away");
        Files.move(root, away);
        store.reload();
        store.reload();
        assertEquals(5, store.unitCount(), "a folder that went away is not an empty one");
        Files.move(away, root);
        store.reload();
        assertEquals(5, store.unitCount());
    }

    @Test
    void recompilesAFileOnceItStaysUnchangedForOnePoll() throws IOException {
        store.loadAll();
        ReportStore.Unit plain = store.unit("Demo/plain").orElseThrow();
        JasperReport before = store.mainReport(plain);
        rewrite(root.resolve("Demo/plain/main.jrxml"), "Plain report", "Plain report, second version");
        store.reload();
        assertSame(before, store.mainReport(plain), "a file that just changed may still be being written");
        store.reload();
        assertNotSame(before, store.mainReport(plain));
    }

    @Test
    void keepsTheLastGoodVersionWhenAFileStopsCompiling() throws IOException {
        store.loadAll();
        ReportStore.Unit plain = store.unit("Demo/plain").orElseThrow();
        JasperReport before = store.mainReport(plain);
        rewrite(root.resolve("Demo/plain/main.jrxml"), "</jasperReport>", "");
        store.reload();
        store.reload();
        assertSame(before, store.mainReport(plain));
        assertEquals(2, store.failedCount());
    }

    @Test
    void dropsDeletedUnitsAndAddsNewOnesAfterTheirFirstCompile() throws IOException {
        store.loadAll();
        Files.delete(root.resolve("Demo/plain/main.jrxml"));
        Files.createDirectories(root.resolve("Demo/fresh"));
        Files.copy(root.resolve("Demo/params/main.jrxml"), root.resolve("Demo/fresh/main.jrxml"));
        store.reload();
        assertTrue(store.unit("Demo/plain").isEmpty());
        assertTrue(store.unit("Demo/fresh").isEmpty(), "not compiled yet");
        store.reload();
        assertNotNull(store.mainReport(store.unit("Demo/fresh").orElseThrow()));
    }

    @Test
    void skipsHiddenFiles() throws IOException {
        Files.createDirectories(root.resolve("Demo/.hidden"));
        Files.copy(root.resolve("Demo/plain/main.jrxml"), root.resolve("Demo/.hidden/main.jrxml"));
        Files.copy(root.resolve("Demo/plain/main.jrxml"), root.resolve("Demo/plain/.main.jrxml.Xy12ab"));
        store.loadAll();
        assertEquals(5, store.unitCount());
        assertTrue(store.unit("Demo/.hidden").isEmpty());
    }

    @Test
    void loadsSubreportsAndReportsTheirCompileErrors() throws IOException {
        store.loadAll();
        assertNotNull(store.report(root.resolve("Demo/invoice/lines.jrxml")));
        Path added = root.resolve("Demo/invoice/added.jrxml");
        Files.copy(root.resolve("Demo/broken/main.jrxml"), added);
        assertThrows(JRRuntimeException.class, () -> store.report(added), "compiled on demand, and it fails");
        Files.copy(root.resolve("Demo/plain/main.jrxml"), added, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        assertNotNull(store.report(added), "a failed compile on demand is not kept, even without a poll");
        assertEquals(1, store.failedCount());
    }

    @Test
    void saysThatAFileIsInTheOldFormat() throws IOException {
        store.loadAll();
        Path old = root.resolve("Demo/invoice/old.jrxml");
        Files.writeString(old, """
                <?xml version="1.0" encoding="UTF-8"?>
                <jasperReport xmlns="http://jasperreports.sourceforge.net/jasperreports" name="old">
                  <title><band height="20"/></title>
                </jasperReport>
                """);
        JRRuntimeException error = assertThrows(JRRuntimeException.class, () -> store.report(old));
        assertTrue(error.getMessage().contains("format of JasperReports 6 or older"), error.getMessage());
    }

    /** Replaces text and moves the modification time on, so the change is seen whatever the clock's resolution. */
    private static void rewrite(Path file, String from, String to) throws IOException {
        Files.writeString(file, Files.readString(file).replace(from, to));
        Files.setLastModifiedTime(file, FileTime.from(Instant.now().plusSeconds(10)));
    }
}
