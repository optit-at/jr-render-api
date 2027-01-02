package at.optit.jrrender;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import net.sf.jasperreports.data.json.JsonDataAdapter;
import net.sf.jasperreports.data.json.JsonDataAdapterImpl;
import net.sf.jasperreports.engine.JasperReportsContext;
import net.sf.jasperreports.engine.design.JRDesignField;
import net.sf.jasperreports.jackson.util.JacksonUtil;
import net.sf.jasperreports.json.data.JsonDataSource;

import org.junit.jupiter.api.Test;

/** JasperReports works with the Jackson version the build sets, newer than the one it was built against. */
class JacksonTest {

    private final JasperReportsContext context = App.baseContext(Config.fromEnv(Map.of(
            "JR_AUTH_USER", "u", "JR_AUTH_PASSWORD", "p")));

    @Test
    void readsJsonData() throws Exception {
        byte[] json = "{\"lines\":[{\"text\":\"Widget\",\"price\":12.50}]}".getBytes(StandardCharsets.UTF_8);
        JsonDataSource lines = new JsonDataSource(new ByteArrayInputStream(json), "lines");
        assertTrue(lines.next());
        assertEquals("Widget", lines.getFieldValue(field("text", String.class)));
        assertEquals(12.5, lines.getFieldValue(field("price", Double.class)));
        assertFalse(lines.next());
    }

    @Test
    void readsDataAdapters() {
        JsonDataAdapter adapter = new JsonDataAdapterImpl();
        adapter.setName("synthetic");
        adapter.setSelectExpression("lines");
        JacksonUtil jackson = JacksonUtil.getInstance(context);
        JsonDataAdapter read = jackson.loadXml(jackson.getXmlString(adapter), JsonDataAdapterImpl.class);
        assertEquals("synthetic", read.getName());
        assertEquals("lines", read.getSelectExpression());
    }

    private static JRDesignField field(String name, Class<?> type) {
        JRDesignField field = new JRDesignField();
        field.setName(name);
        field.setDescription(name);
        field.setValueClass(type);
        return field;
    }
}
