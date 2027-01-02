package at.optit.jrrender;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The service's settings, read from environment variables (see README, Configuration).
 */
record Config(
        Path reportsDir,
        String bindAddress,
        int port,
        String authUser,
        String authPassword,
        String dbUrl,
        String dbUser,
        String dbPassword,
        int fetchSize,
        int statementCacheSize,
        int maxConcurrentFills,
        Duration queueTimeout,
        boolean pdfCompressed,
        Duration reloadInterval,
        boolean warmup,
        Duration warmupBudget,
        Path jasperPropertiesFile) {

    static Config fromEnv(Map<String, String> env) {
        Config config = new Config(
                Path.of(value(env, "JR_REPORTS_DIR", "/reports")).toAbsolutePath().normalize(),
                value(env, "JR_BIND_ADDRESS", "0.0.0.0"),
                integer(env, "JR_PORT", 8080, 0, 65535),
                required(env, "JR_AUTH_USER"),
                required(env, "JR_AUTH_PASSWORD"),
                optional(env, "JR_DB_URL"),
                optional(env, "JR_DB_USER"),
                optional(env, "JR_DB_PASSWORD"),
                integer(env, "JR_DB_FETCH_SIZE", 200, 1, 100_000),
                integer(env, "JR_DB_STATEMENT_CACHE_SIZE", 50, 0, 10_000),
                integer(env, "JR_MAX_CONCURRENT_FILLS", 4, 1, 256),
                Duration.ofSeconds(integer(env, "JR_QUEUE_TIMEOUT_SECONDS", 60, 0, 3600)),
                bool(env, "JR_PDF_COMPRESSED", true),
                Duration.ofSeconds(integer(env, "JR_RELOAD_INTERVAL_SECONDS", 5, 0, 3600)),
                bool(env, "JR_WARMUP", true),
                Duration.ofSeconds(integer(env, "JR_WARMUP_BUDGET_SECONDS", 120, 0, 3600)),
                pathOrNull(optional(env, "JR_JASPER_PROPERTIES")));
        if (config.dbUrl() != null && (config.dbUser() == null || config.dbPassword() == null)) {
            throw new IllegalArgumentException("JR_DB_URL is set, so JR_DB_USER and JR_DB_PASSWORD are required");
        }
        return config;
    }

    boolean hasDatabase() {
        return dbUrl != null;
    }

    @Override
    public String toString() {
        // Never print the secrets.
        return "Config[reportsDir=" + reportsDir + ", bind=" + bindAddress + ":" + port
                + ", authUser=" + authUser + ", db=" + (dbUrl == null ? "none" : redact(dbUrl) + " as " + dbUser)
                + ", fetchSize=" + fetchSize + ", statementCacheSize=" + statementCacheSize
                + ", maxConcurrentFills=" + maxConcurrentFills + ", queueTimeout=" + queueTimeout
                + ", pdfCompressed=" + pdfCompressed + ", reloadInterval=" + reloadInterval
                + ", warmup=" + warmup + ", warmupBudget=" + warmupBudget
                + ", jasperProperties=" + jasperPropertiesFile + "]";
    }

    /**
     * A JDBC URL without the secrets it may carry: Oracle's {@code thin:user/password@}
     * and {@code password=} properties.
     */
    static String redact(String url) {
        String redacted = PASSWORD_PROPERTY.matcher(url).replaceAll("$1=***");
        return ORACLE_CREDENTIALS.matcher(redacted).replaceFirst("$1***@");
    }

    private static final Pattern PASSWORD_PROPERTY = Pattern.compile("(?i)(password|pwd)=[^;&)]*");
    private static final Pattern ORACLE_CREDENTIALS = Pattern.compile("^(jdbc:oracle:[a-z0-9]+:)[^@]+@");

    private static String optional(Map<String, String> env, String name) {
        String value = env.get(name);
        return value == null || value.isBlank() ? null : value;
    }

    private static String value(Map<String, String> env, String name, String fallback) {
        String value = optional(env, name);
        return value == null ? fallback : value;
    }

    private static String required(Map<String, String> env, String name) {
        String value = optional(env, name);
        if (value == null) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }

    private static int integer(Map<String, String> env, String name, int fallback, int min, int max) {
        String value = optional(env, name);
        if (value == null) {
            return fallback;
        }
        int parsed;
        try {
            parsed = Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be a whole number, got '" + value + "'", e);
        }
        if (parsed < min || parsed > max) {
            throw new IllegalArgumentException(name + " must be between " + min + " and " + max + ", got " + parsed);
        }
        return parsed;
    }

    private static boolean bool(Map<String, String> env, String name, boolean fallback) {
        String value = optional(env, name);
        if (value == null) {
            return fallback;
        }
        return switch (value.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "true", "1", "yes" -> true;
            case "false", "0", "no" -> false;
            default -> throw new IllegalArgumentException(name + " must be true or false, got '" + value + "'");
        };
    }

    private static Path pathOrNull(String value) {
        return value == null ? null : Path.of(value);
    }
}
