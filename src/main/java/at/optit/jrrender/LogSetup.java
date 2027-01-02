package at.optit.jrrender;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.logging.Formatter;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.StreamHandler;

/**
 * One line per record on stdout, which the container runtime hands to the journal.
 * JasperReports (commons-logging) and HikariCP (SLF4J) both end up here through
 * java.util.logging.
 */
final class LogSetup {

    private LogSetup() {
    }

    static void init() {
        LogManager.getLogManager().reset();
        Logger root = Logger.getLogger("");
        Handler handler = new StreamHandler(System.out, new LineFormatter()) {
            @Override
            public synchronized void publish(LogRecord logRecord) {
                super.publish(logRecord);
                flush();
            }
        };
        handler.setLevel(Level.ALL);
        root.addHandler(handler);
        root.setLevel(Level.INFO);
    }

    static final class LineFormatter extends Formatter {
        @Override
        public String format(LogRecord logRecord) {
            StringBuilder line = new StringBuilder(160)
                    .append(Instant.ofEpochMilli(logRecord.getMillis()))
                    .append(' ')
                    .append(logRecord.getLevel().getName())
                    .append(' ')
                    .append(shortName(logRecord.getLoggerName()))
                    .append(' ')
                    .append(formatMessage(logRecord))
                    .append(System.lineSeparator());
            if (logRecord.getThrown() != null) {
                StringWriter trace = new StringWriter();
                logRecord.getThrown().printStackTrace(new PrintWriter(trace));
                line.append(trace);
            }
            return line.toString();
        }

        private static String shortName(String loggerName) {
            if (loggerName == null || loggerName.isEmpty()) {
                return "root";
            }
            int dot = loggerName.lastIndexOf('.');
            return dot < 0 ? loggerName : loggerName.substring(dot + 1);
        }
    }
}
