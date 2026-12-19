package at.optit.jrrender;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

import net.sf.jasperreports.engine.DefaultJasperReportsContext;
import net.sf.jasperreports.engine.JRParameter;
import net.sf.jasperreports.engine.JasperCompileManager;
import net.sf.jasperreports.engine.JasperReport;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ParameterBinderTest {

    /**
     * Synthetic: number defaults that Groovy returns as Integers, one computed from a
     * random default and one from the connection, and one that already fits.
     */
    private static final String DEFAULTS = """
            <jasperReport xmlns="http://jasperreports.sourceforge.net/jasperreports" name="defaults"
                    language="groovy" whenNoDataType="AllSectionsNoDetail">
              <parameter name="seed" class="java.lang.String">
                <defaultValueExpression><![CDATA[java.util.UUID.randomUUID().toString()]]></defaultValueExpression>
              </parameter>
              <parameter name="hash" class="java.lang.Long">
                <defaultValueExpression><![CDATA[$P{seed}.hashCode()]]></defaultValueExpression>
              </parameter>
              <parameter name="connected" class="java.math.BigDecimal">
                <defaultValueExpression><![CDATA[$P{REPORT_CONNECTION} == null ? 0 : 1]]></defaultValueExpression>
              </parameter>
              <parameter name="ratio" class="java.math.BigDecimal">
                <defaultValueExpression><![CDATA[0.5]]></defaultValueExpression>
              </parameter>
            </jasperReport>
            """;

    private static JasperReport report;
    private static JasperReport defaults;

    @BeforeAll
    static void compile() throws Exception {
        report = JasperCompileManager.compileReport(Fixtures.source().resolve("Demo/params/main.jrxml").toString());
        defaults = JasperCompileManager.compileReport(
                new ByteArrayInputStream(DEFAULTS.getBytes(StandardCharsets.UTF_8)));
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
    void findsTheNumberDefaultsARequestLeftOut() throws Exception {
        JasperReport invoice = JasperCompileManager.compileReport(
                Fixtures.source().resolve("Demo/invoice/main.jrxml").toString());
        assertEquals(List.of("minTotal"),
                ParameterBinder.numberDefaults(invoice, Map.of()).stream().map(JRParameter::getName).toList());
        assertEquals(List.of(), ParameterBinder.numberDefaults(invoice, Map.of("minTotal", BigDecimal.TEN)));
        assertEquals(List.of(), ParameterBinder.numberDefaults(report, Map.of()), "no defaults");
    }

    @Test
    void fillsInEveryDefaultOnceWhenANumberNeedsConverting() throws Exception {
        Map<String, Object> values = ParameterBinder.withNumberDefaults(DefaultJasperReportsContext.getInstance(),
                defaults, Map.of(), null);
        String seed = (String) values.get("seed");
        assertEquals((long) seed.hashCode(), values.get("hash"), "computed from the seed the fill gets");
        assertEquals(BigDecimal.ZERO, values.get("connected"));
    }

    @Test
    void evaluatesTheDefaultsWithTheFillsConnection() throws Exception {
        try (Connection connection = DriverManager.getConnection(TestDatabase.create("binder"), TestDatabase.USER,
                TestDatabase.PASSWORD)) {
            Map<String, Object> values = ParameterBinder.withNumberDefaults(DefaultJasperReportsContext.getInstance(),
                    defaults, Map.of(), connection);
            assertEquals(BigDecimal.ONE, values.get("connected"));
            assertFalse(values.containsKey(JRParameter.REPORT_CONNECTION), "the fill sets it");
        }
    }

    @Test
    void passesTheEvaluatedDefaultsAlsoWhenTheNumbersFit() throws Exception {
        Map<String, Object> values = ParameterBinder.withNumberDefaults(DefaultJasperReportsContext.getInstance(),
                defaults, Map.of("hash", 5L, "connected", BigDecimal.TEN), null);
        assertEquals(new BigDecimal("0.5"), values.get("ratio"));
        assertEquals(5L, values.get("hash"), "as sent");
        assertTrue(values.get("seed") instanceof String, "the fill does not evaluate it again");
    }

    @Test
    void leavesTheDefaultsToTheFillWhenNoNumberDefaultIsLeftOut() throws Exception {
        Map<String, Object> sent = Map.of("hash", 5L, "connected", BigDecimal.TEN, "ratio", BigDecimal.ONE);
        assertSame(sent, ParameterBinder.withNumberDefaults(DefaultJasperReportsContext.getInstance(), defaults, sent,
                null));
        Map<String, Object> none = Map.of();
        assertSame(none, ParameterBinder.withNumberDefaults(DefaultJasperReportsContext.getInstance(), report, none,
                null));
    }

    @Test
    void convertsANumberToTheDeclaredClass() {
        assertEquals(new BigDecimal("0"), ParameterBinder.numberAs(BigDecimal.class, 0));
        assertEquals(new BigDecimal("2.5"), ParameterBinder.numberAs(BigDecimal.class, 2.5d));
        assertEquals(7L, ParameterBinder.numberAs(Long.class, 7));
        assertEquals(7, ParameterBinder.numberAs(Integer.class, new BigDecimal("7")));
        Object half = 1.5d;
        assertSame(half, ParameterBinder.numberAs(Integer.class, half), "does not fit");
        Object fits = BigDecimal.ONE;
        assertSame(fits, ParameterBinder.numberAs(BigDecimal.class, fits));
        Object text = "0";
        assertSame(text, ParameterBinder.numberAs(BigDecimal.class, text));
        assertSame(half, ParameterBinder.numberAs(String.class, half));
        assertNull(ParameterBinder.numberAs(BigDecimal.class, null));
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
