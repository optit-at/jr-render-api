package at.optit.jrrender;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IllformedLocaleException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

import net.sf.jasperreports.engine.JRException;
import net.sf.jasperreports.engine.JRParameter;
import net.sf.jasperreports.engine.JasperReport;
import net.sf.jasperreports.engine.JasperReportsContext;
import net.sf.jasperreports.engine.fill.JRParameterDefaultValuesEvaluator;

/**
 * Turns the query string of a report request into report parameters, the way the
 * JasperReports Server REST API does: each value is converted to the type the
 * report declares, names the report does not declare are ignored, and
 * {@code userLocale} / {@code userTimezone} set the report's locale and time zone.
 *
 * <p>Values arrive typed. A report that splices a String parameter into its SQL with
 * {@code $P!{}} still accepts whatever the caller sends; see SECURITY.md.
 */
final class ParameterBinder {

    static final String USER_LOCALE = "userLocale";
    static final String USER_TIMEZONE = "userTimezone";
    private static final Set<String> TIME_ZONE_IDS = Set.of(TimeZone.getAvailableIDs());

    private ParameterBinder() {
    }

    static Map<String, Object> bind(JasperReport report, Map<String, List<String>> query) {
        Map<String, Object> values = new HashMap<>();
        List<String> locale = query.get(USER_LOCALE);
        if (locale != null && !locale.isEmpty()) {
            try {
                values.put(JRParameter.REPORT_LOCALE, locale(locale.get(0)));
            } catch (IllegalArgumentException e) {
                throw new HttpError(400, "userLocale: cannot read '" + locale.get(0) + "'");
            }
        }
        List<String> zone = query.get(USER_TIMEZONE);
        if (zone != null && !zone.isEmpty()) {
            values.put(JRParameter.REPORT_TIME_ZONE, timeZone(zone.get(0)));
        }
        for (JRParameter parameter : report.getParameters()) {
            if (parameter.isSystemDefined()) {
                continue;
            }
            List<String> raw = query.get(parameter.getName());
            if (raw == null || raw.isEmpty()) {
                continue;
            }
            values.put(parameter.getName(), convert(parameter, raw));
        }
        return values;
    }

    /**
     * The values with the defaults JasperReports Server fills in. The server's input
     * controls evaluate the default of every parameter a request leaves out and convert
     * it to the parameter's class; JasperReports alone keeps whatever the expression
     * returns, and in Groovy the default {@code 0} of a BigDecimal parameter is an
     * Integer, which the report's query fails on.
     *
     * <p>So when a number default needs converting, every default is evaluated here, once,
     * with the fill's connection, and the fill gets them all: a default computed from
     * another one (a random or a time-based one, say) stays consistent with it. Otherwise
     * the values come back as they are, and the fill evaluates the defaults itself.
     */
    static Map<String, Object> withNumberDefaults(JasperReportsContext context, JasperReport report,
            Map<String, Object> values, Connection connection) throws JRException {
        List<JRParameter> numbers = numberDefaults(report, values);
        if (numbers.isEmpty()) {
            return values;
        }
        Map<String, Object> input = new HashMap<>(values);
        if (connection != null) {
            input.put(JRParameter.REPORT_CONNECTION, connection);
        }
        Map<String, Object> defaults = new HashMap<>(
                JRParameterDefaultValuesEvaluator.evaluateParameterDefaultValues(context, report, input));
        boolean converted = false;
        for (JRParameter parameter : numbers) {
            Object value = defaults.get(parameter.getName());
            Object number = numberAs(parameter.getValueClass(), value);
            if (number != value) {
                defaults.put(parameter.getName(), number);
                converted = true;
            }
        }
        if (!converted) {
            return values;
        }
        Map<String, Object> filled = new HashMap<>(values);
        filled.putAll(defaults);
        return filled;
    }

    /** The parameters a request left out that have a default and a declared number class. */
    static List<JRParameter> numberDefaults(JasperReport report, Map<String, Object> values) {
        List<JRParameter> found = new ArrayList<>();
        for (JRParameter parameter : report.getParameters()) {
            Class<?> type = parameter.getValueClass();
            if (!parameter.isSystemDefined() && parameter.getDefaultValueExpression() != null
                    && Number.class.isAssignableFrom(type) && type != Number.class
                    && !values.containsKey(parameter.getName())) {
                found.add(parameter);
            }
        }
        return found;
    }

    /**
     * A number of another class than {@code type}, converted through its text the way
     * a query string value is: the Groovy default {@code 0}, an Integer, for a
     * BigDecimal parameter, say. Anything else, and a number that does not fit
     * ({@code 1.5} for an Integer), comes back unchanged.
     */
    static Object numberAs(Class<?> type, Object value) {
        if (!(value instanceof Number) || type.isInstance(value) || !Number.class.isAssignableFrom(type)) {
            return value;
        }
        try {
            return single(type, value.toString());
        } catch (IllegalArgumentException e) {
            return value;
        }
    }

    private static Object convert(JRParameter parameter, List<String> raw) {
        Class<?> type = parameter.getValueClass();
        if (Collection.class.isAssignableFrom(type)) {
            Class<?> element = parameter.getNestedType() == null ? String.class : parameter.getNestedType();
            Collection<Object> converted = Set.class.isAssignableFrom(type) ? new HashSet<>() : new ArrayList<>();
            for (String value : raw) {
                converted.add(convert(parameter, element, value));
            }
            return converted;
        }
        return convert(parameter, type, raw.get(0));
    }

    /** One value; the error names the value that does not fit, also inside a collection. */
    private static Object convert(JRParameter parameter, Class<?> type, String value) {
        try {
            return single(type, value);
        } catch (IllegalArgumentException | DateTimeException e) {
            throw new HttpError(400, "parameter " + parameter.getName() + ": cannot read '" + value + "' as "
                    + type.getSimpleName());
        }
    }

    private static Object single(Class<?> type, String value) {
        String trimmed = value.trim();
        if (type == String.class || type == Object.class) {
            return value;
        }
        if (type == Integer.class) {
            return Integer.valueOf(trimmed);
        }
        if (type == Long.class) {
            return Long.valueOf(trimmed);
        }
        if (type == Short.class) {
            return Short.valueOf(trimmed);
        }
        if (type == Byte.class) {
            return Byte.valueOf(trimmed);
        }
        if (type == BigDecimal.class || type == Number.class) {
            return new BigDecimal(trimmed);
        }
        if (type == BigInteger.class) {
            return new BigInteger(trimmed);
        }
        if (type == Double.class) {
            return Double.valueOf(trimmed);
        }
        if (type == Float.class) {
            return Float.valueOf(trimmed);
        }
        if (type == Boolean.class) {
            return switch (trimmed.toLowerCase(Locale.ROOT)) {
                case "true" -> Boolean.TRUE;
                case "false" -> Boolean.FALSE;
                default -> throw new IllegalArgumentException("not a boolean");
            };
        }
        if (type == java.sql.Timestamp.class) {
            return java.sql.Timestamp.valueOf(dateTime(trimmed));
        }
        if (type == java.sql.Date.class) {
            return java.sql.Date.valueOf(LocalDate.parse(trimmed));
        }
        if (type == java.sql.Time.class) {
            return java.sql.Time.valueOf(LocalTime.parse(trimmed));
        }
        if (type == java.util.Date.class) {
            return java.util.Date.from(dateTime(trimmed).atZone(ZoneId.systemDefault()).toInstant());
        }
        if (type == LocalDate.class) {
            return LocalDate.parse(trimmed);
        }
        if (type == LocalDateTime.class) {
            return dateTime(trimmed);
        }
        if (type == Locale.class) {
            return locale(trimmed);
        }
        throw new IllegalArgumentException("unsupported type");
    }

    /** {@code 2026-12-19} or {@code 2026-12-19T14:30[:00[.000]]}, in the server's time zone. */
    private static LocalDateTime dateTime(String value) {
        return value.length() == 10 ? LocalDate.parse(value).atStartOfDay() : LocalDateTime.parse(value);
    }

    /**
     * {@code de}, {@code de_AT} or {@code de-AT}, read strictly: a tag that is not
     * well-formed is refused rather than cut short at its first bad part.
     */
    private static Locale locale(String value) {
        try {
            Locale locale = new Locale.Builder().setLanguageTag(value.trim().replace('_', '-')).build();
            if (!locale.getLanguage().isEmpty()) {
                return locale;
            }
        } catch (IllformedLocaleException e) {
            // Refused below.
        }
        throw new IllegalArgumentException("not a locale");
    }

    /**
     * Any id {@link TimeZone} knows, as the server takes it (legacy ones like
     * {@code EST} included), or an offset {@link ZoneId} reads ({@code +01:00}).
     */
    private static TimeZone timeZone(String value) {
        String id = value.trim();
        if (TIME_ZONE_IDS.contains(id)) {
            return TimeZone.getTimeZone(id);
        }
        try {
            return TimeZone.getTimeZone(ZoneId.of(id));
        } catch (DateTimeException e) {
            throw new HttpError(400, "userTimezone: unknown time zone '" + value + "'");
        }
    }
}
