package at.optit.jrrender;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WarmupTest {

    /** A report whose title takes five seconds to fill, with or without data. */
    private static final String SLOW_TITLE = """
            <?xml version="1.0" encoding="UTF-8"?>
            <jasperReport xmlns="http://jasperreports.sourceforge.net/jasperreports" \
            xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" \
            xsi:schemaLocation="http://jasperreports.sourceforge.net/jasperreports \
            http://jasperreports.sourceforge.net/xsd/jasperreport.xsd" name="stuck" pageWidth="595" \
            pageHeight="842" columnWidth="555" leftMargin="20" rightMargin="20" topMargin="20" bottomMargin="20" \
            whenNoDataType="AllSectionsNoDetail">
            	<title>
            		<band height="20">
            			<textField>
            				<reportElement x="0" y="0" width="555" height="20"/>
            				<textFieldExpression><![CDATA[String.valueOf(at.optit.jrrender.TestDatabase.sleep(5000))]]></textFieldExpression>
            			</textField>
            		</band>
            	</title>
            </jasperReport>
            """;

    @TempDir
    Path reports;

    @Test
    void goesReadyOnceTheBudgetIsUsedUp() throws Exception {
        Files.createDirectories(reports.resolve("Slow/stuck"));
        Files.writeString(reports.resolve("Slow/stuck/main.jrxml"), SLOW_TITLE);
        App app = new App(Config.fromEnv(Map.of(
                "JR_REPORTS_DIR", reports.toString(),
                "JR_BIND_ADDRESS", "127.0.0.1",
                "JR_PORT", "0",
                "JR_AUTH_USER", "u",
                "JR_AUTH_PASSWORD", "p",
                "JR_RELOAD_INTERVAL_SECONDS", "0",
                "JR_WARMUP_BUDGET_SECONDS", "1")));
        try {
            long start = System.nanoTime();
            app.start();
            Duration took = Duration.ofNanos(System.nanoTime() - start);
            assertTrue(took.compareTo(Duration.ofSeconds(4)) < 0, "start took " + took);
            HttpResponse<String> health = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + "/health")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, health.statusCode());
        } finally {
            app.close();
        }
    }
}
