package at.optit.jrrender;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;

class ConfigTest {

    @Test
    void readsDefaultsAndRequiresCredentials() {
        Config config = Config.fromEnv(Map.of("JR_AUTH_USER", "u", "JR_AUTH_PASSWORD", "p"));
        assertEquals(8080, config.port());
        assertEquals(Duration.ofSeconds(60), config.queueTimeout());
        assertFalse(config.hasDatabase());
        assertThrows(IllegalArgumentException.class, () -> Config.fromEnv(Map.of("JR_AUTH_USER", "u")));
        assertThrows(IllegalArgumentException.class, () -> Config.fromEnv(Map.of("JR_AUTH_USER", "u",
                "JR_AUTH_PASSWORD", "p", "JR_DB_URL", "jdbc:h2:mem:x")));
        assertThrows(IllegalArgumentException.class, () -> Config.fromEnv(Map.of("JR_AUTH_USER", "u",
                "JR_AUTH_PASSWORD", "p", "JR_PORT", "http")));
    }

    @Test
    void keepsSecretsOutOfItsText() {
        Config config = Config.fromEnv(Map.of("JR_AUTH_USER", "u", "JR_AUTH_PASSWORD", "auth-secret",
                "JR_DB_URL", "jdbc:oracle:thin:scott/db-secret@//db.invalid:1521/svc",
                "JR_DB_USER", "scott", "JR_DB_PASSWORD", "db-secret"));
        String text = config.toString();
        assertFalse(text.contains("auth-secret") || text.contains("db-secret"), text);
        assertEquals("jdbc:oracle:thin:***@//db.invalid:1521/svc",
                Config.redact("jdbc:oracle:thin:scott/db-secret@//db.invalid:1521/svc"));
        assertEquals("jdbc:oracle:thin:@//db.invalid:1521/svc", Config.redact("jdbc:oracle:thin:@//db.invalid:1521/svc"));
        assertEquals("jdbc:postgresql://db.invalid/x?user=a&password=***&ssl=true",
                Config.redact("jdbc:postgresql://db.invalid/x?user=a&password=s3cret&ssl=true"));
    }
}
