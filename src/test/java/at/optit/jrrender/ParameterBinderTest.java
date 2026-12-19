package at.optit.jrrender;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

import net.sf.jasperreports.engine.JRParameter;
import net.sf.jasperreports.engine.JasperCompileManager;
import net.sf.jasperreports.engine.JasperReport;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ParameterBinderTest {

    private static JasperReport report;

    @BeforeAll
    static void compile() throws Exception {
        report = JasperCompileManager.compileReport(Fixtures.source().resolve("Demo/params/main.jrxml").toString());
    }

    @Test
    void convertsToTheDeclaredTypes() {
        Map<String, Object> values = ParameterBinder.bind(report, Map.of(
                "count", List.of(" 7 "),
                "amount", List.of("12.50"),
                "day", List.of("2026-12-19"),
                "flag", List.of("TRUE"),
                "ids", List.of("1", "2"),
                "name", List.of(" kept as sent ")));
        assertEquals(7, values.get("count"));
        assertEquals(new BigDecimal("12.50"), values.get("amount"));
        assertEquals(Date.from(LocalDate.of(2026, 12, 19).atStartOfDay(ZoneId.systemDefault()).toInstant()),
                values.get("day"));
        assertEquals(Boolean.TRUE, values.get("flag"));
        assertEquals(List.of(1, 2), values.get("ids"));
        assertEquals(" kept as sent ", values.get("name"));
    }

    @Test
    void readsLocaleAndTimeZone() {
        assertEquals(Locale.of("de", "AT"),
                ParameterBinder.bind(report, Map.of("userLocale", List.of("de_AT"))).get(JRParameter.REPORT_LOCALE));
        assertEquals(Locale.of("es", "ES"),
                ParameterBinder.bind(report, Map.of("userLocale", List.of("es-ES"))).get(JRParameter.REPORT_LOCALE));
        assertEquals(TimeZone.getTimeZone("Europe/Vienna"),
                ParameterBinder.bind(report, Map.of("userTimezone", List.of("Europe/Vienna")))
                        .get(JRParameter.REPORT_TIME_ZONE));
        assertEquals(TimeZone.getTimeZone("EST"),
                ParameterBinder.bind(report, Map.of("userTimezone", List.of("EST"))).get(JRParameter.REPORT_TIME_ZONE));
        assertEquals(TimeZone.getTimeZone("GMT+01:00"),
                ParameterBinder.bind(report, Map.of("userTimezone", List.of("+01:00"))).get(JRParameter.REPORT_TIME_ZONE));
    }

    @Test
    void ignoresUnknownAndSystemParameters() {
        Map<String, Object> values = ParameterBinder.bind(report, Map.of(
                "unknown", List.of("x"),
                JRParameter.REPORT_CONNECTION, List.of("x"),
                JRParameter.REPORT_LOCALE, List.of("de")));
        assertFalse(values.containsKey("unknown"));
        assertFalse(values.containsKey(JRParameter.REPORT_CONNECTION));
        assertFalse(values.containsKey(JRParameter.REPORT_LOCALE));
    }

    @Test
    void rejectsValuesThatDoNotFit() {
        assertBadRequest("count", "abc", "parameter count: cannot read 'abc' as Integer");
        assertBadRequest("flag", "yes", "parameter flag: cannot read 'yes' as Boolean");
        assertBadRequest("day", "19.12.2026", "parameter day: cannot read '19.12.2026' as Date");
        assertBadRequest("ids", "x", "parameter ids: cannot read 'x' as Integer");
        assertBadRequest("userLocale", "!!", "userLocale: cannot read '!!'");
        assertBadRequest("userLocale", "de_!!", "userLocale: cannot read 'de_!!'");
        assertBadRequest("userTimezone", "Mars/Base", "userTimezone: unknown time zone 'Mars/Base'");
    }

    @Test
    void namesTheValueThatDoesNotFitInsideACollection() {
        HttpError error = assertThrows(HttpError.class,
                () -> ParameterBinder.bind(report, Map.of("ids", List.of("1", "bad", "3"))));
        assertEquals("parameter ids: cannot read 'bad' as Integer", error.getMessage());
    }

    private static void assertBadRequest(String name, String value, String message) {
        HttpError error = assertThrows(HttpError.class,
                () -> ParameterBinder.bind(report, Map.of(name, List.of(value))));
        assertEquals(400, error.status());
        assertEquals(message, error.getMessage());
    }
}
