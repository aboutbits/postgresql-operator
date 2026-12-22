package it.aboutbits.postgresql._support;

import java.text.MessageFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.jboss.logmanager.ExtLogRecord;
import org.jspecify.annotations.NullMarked;

/// Collects the log records of one logger while it is open.
@NullMarked
public final class LogCapture extends Handler implements AutoCloseable {
    private final Logger logger;
    private final List<LogRecord> records = new CopyOnWriteArrayList<>();

    public LogCapture(Class<?> loggerClass) {
        this(loggerClass.getName());
    }

    /// The name of a package also collects the records of each logger below it.
    public LogCapture(String loggerName) {
        logger = Logger.getLogger(loggerName);
        logger.addHandler(this);
    }

    public List<LogRecord> records() {
        return records;
    }

    /// Formats a captured record according to its JBoss LogManager format style. SLF4J records arrive already
    /// formatted with `FormatStyle.NO_FORMAT` while still carrying their raw parameters.
    public static String formattedMessage(LogRecord logRecord) {
        var message = Objects.requireNonNullElse(logRecord.getMessage(), "");
        var parameters = logRecord.getParameters();
        if (parameters == null || parameters.length == 0) {
            return message;
        }

        if (logRecord instanceof ExtLogRecord extLogRecord) {
            return switch (extLogRecord.getFormatStyle()) {
                case NO_FORMAT -> message;
                case PRINTF -> String.format(Locale.ROOT, message, parameters);
                case MESSAGE_FORMAT -> message.indexOf('{') >= 0 ? MessageFormat.format(message, parameters) : message;
            };
        }

        return message.indexOf('{') >= 0 ? MessageFormat.format(message, parameters) : message;
    }

    public static boolean mentions(LogRecord logRecord, String text) {
        return formattedMessage(logRecord).contains(text);
    }

    @Override
    public void publish(LogRecord logRecord) {
        records.add(logRecord);
    }

    @Override
    public void flush() {}

    @Override
    public void close() {
        logger.removeHandler(this);
    }
}
