package at.optit.jrrender;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ReportPathTest {

    @Test
    void parsesUnitAndFormat() {
        assertEquals(Optional.of(new ReportPath("Demo/invoice", ReportPath.Format.PDF)),
                ReportPath.parse("/jasperserver/rest_v2/reports/Demo/invoice.pdf"));
        assertEquals(Optional.of(new ReportPath("A/b-c/d_1", ReportPath.Format.HTML)),
                ReportPath.parse("/jasperserver/rest_v2/reports/A/b-c/d_1.html"));
        assertEquals(Optional.of(new ReportPath("top", ReportPath.Format.PDF)),
                ReportPath.parse("/jasperserver/rest_v2/reports/top.pdf"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "/jasperserver/rest_v2/reports/Demo/invoice",
        "/jasperserver/rest_v2/reports/Demo/invoice.xls",
        "/jasperserver/rest_v2/reports/Demo/invoice.PDF",
        "/jasperserver/rest_v2/reports/.pdf",
        "/jasperserver/rest_v2/reports/Demo/../invoice.pdf",
        "/jasperserver/rest_v2/reports/Demo/%2e%2e/invoice.pdf",
        "/jasperserver/rest_v2/reports/Demo//invoice.pdf",
        "/jasperserver/rest_v2/reports//Demo/invoice.pdf",
        "/jasperserver/rest_v2/reports/Demo/invoice/.pdf",
        "/jasperserver/rest_v2/reports/De.mo/invoice.pdf",
        "/jasperserver/rest_v2/reports/Demo/in voice.pdf",
        "/jasperserver/rest_v2/reports/Demo\\invoice.pdf",
        "/jasperserver/rest_v2/reportsDemo/invoice.pdf",
        "/other/Demo/invoice.pdf",
        ""
    })
    void rejectsAnythingElse(String path) {
        assertTrue(ReportPath.parse(path).isEmpty(), path);
    }

    @Test
    void rejectsOverlongPaths() {
        String path = ReportPath.PREFIX + "a/".repeat(300) + "b.pdf";
        assertTrue(ReportPath.parse(path).isEmpty());
        assertTrue(ReportPath.parse(null).isEmpty());
    }
}
