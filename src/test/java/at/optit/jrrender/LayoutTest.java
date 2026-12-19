package at.optit.jrrender;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import net.sf.jasperreports.engine.JRPrintText;
import net.sf.jasperreports.engine.JasperCompileManager;
import net.sf.jasperreports.engine.JasperFillManager;
import net.sf.jasperreports.engine.JasperPrint;
import net.sf.jasperreports.engine.JasperReport;
import net.sf.jasperreports.engine.JasperReportsContext;
import net.sf.jasperreports.engine.xml.JRXmlLoader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Text comes out where JasperReports Server 7.8 puts it, unless the operator says otherwise. */
class LayoutTest {

    /** Synthetic: a stretching text that takes two lines of a font every instance has. */
    private static final String REPORT = """
            <jasperReport xmlns="http://jasperreports.sourceforge.net/jasperreports" name="layout"
                    pageWidth="200" pageHeight="200" columnWidth="200" leftMargin="0" rightMargin="0"
                    topMargin="0" bottomMargin="0" whenNoDataType="AllSectionsNoDetail">
              <title>
                <band height="20">
                  <textField textAdjust="StretchHeight">
                    <reportElement x="0" y="0" width="60" height="10"/>
                    <textElement><font fontName="DejaVu Sans" size="9"/></textElement>
                    <textFieldExpression><![CDATA["Alpha Beta Gamma"]]></textFieldExpression>
                  </textField>
                </band>
              </title>
            </jasperReport>
            """;

    @TempDir
    Path folder;

    @Test
    void measuresAndBreaksTextAsTheServerDoes() throws Exception {
        JRPrintText text = fill(App.baseContext(config(null)));
        assertEquals(20, text.getHeight(), "two lines of 10.48 points, truncated as library 6.14 does");
        assertArrayEquals(new short[] {11}, text.getLineBreakOffsets(), "kept for the HTML export");
    }

    @Test
    void takesTheOperatorsSettingsOverItsOwn() throws Exception {
        Path properties = folder.resolve("jasperreports.properties");
        Files.writeString(properties, """
                net.sf.jasperreports.legacy.text.measuring=false
                net.sf.jasperreports.text.save.line.breaks=false
                """);
        JRPrintText text = fill(App.baseContext(config(properties)));
        assertEquals(21, text.getHeight(), "the library's own measuring");
        assertNull(text.getLineBreakOffsets());
    }

    private static Config config(Path properties) {
        Map<String, String> env = new HashMap<>(Map.of("JR_AUTH_USER", "u", "JR_AUTH_PASSWORD", "p"));
        if (properties != null) {
            env.put("JR_JASPER_PROPERTIES", properties.toString());
        }
        return Config.fromEnv(env);
    }

    private static JRPrintText fill(JasperReportsContext context) throws Exception {
        JasperReport report = JasperCompileManager.getInstance(context).compile(
                JRXmlLoader.load(context, new ByteArrayInputStream(REPORT.getBytes(StandardCharsets.UTF_8))));
        JasperPrint print = JasperFillManager.getInstance(context).fill(report, new HashMap<>());
        return (JRPrintText) print.getPages().get(0).getElements().get(0);
    }
}
