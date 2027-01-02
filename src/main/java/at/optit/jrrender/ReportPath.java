package at.optit.jrrender;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The report part of a request URL: {@code <folder>/.../<unit>.<format>} after the
 * JasperReports Server prefix. Every segment is a plain name, so a request can
 * never name anything outside the reports folder.
 */
record ReportPath(String unit, Format format) {

    static final String PREFIX = "/jasperserver/rest_v2/reports/";

    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_-]+");
    private static final int MAX_LENGTH = 512;

    enum Format {
        PDF("application/pdf"),
        HTML("text/html; charset=UTF-8");

        private final String contentType;

        Format(String contentType) {
            this.contentType = contentType;
        }

        String contentType() {
            return contentType;
        }

        String extension() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /**
     * Parses the decoded request path. Empty when it is not a valid report path,
     * which the caller answers with 404.
     */
    static Optional<ReportPath> parse(String requestPath) {
        if (requestPath == null || !requestPath.startsWith(PREFIX) || requestPath.length() > MAX_LENGTH) {
            return Optional.empty();
        }
        String rest = requestPath.substring(PREFIX.length());
        int dot = rest.lastIndexOf('.');
        if (dot <= 0) {
            return Optional.empty();
        }
        Format format = switch (rest.substring(dot + 1)) {
            case "pdf" -> Format.PDF;
            case "html" -> Format.HTML;
            default -> null;
        };
        if (format == null) {
            return Optional.empty();
        }
        String unit = rest.substring(0, dot);
        for (String segment : unit.split("/", -1)) {
            if (!SEGMENT.matcher(segment).matches()) {
                return Optional.empty();
            }
        }
        return Optional.of(new ReportPath(unit, format));
    }

    static boolean isValidSegment(String name) {
        return SEGMENT.matcher(name).matches();
    }
}
