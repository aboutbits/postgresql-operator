package it.aboutbits.postgresql._support;

import org.jspecify.annotations.NullMarked;
import org.slf4j.helpers.MessageFormatter;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/// Collects the log records of the logger of one class while it is open.
@NullMarked
public final class LogCapture extends Handler implements AutoCloseable {
    private final Logger logger;
    private final List<LogRecord> records = new CopyOnWriteArrayList<>();

    public LogCapture(Class<?> loggerClass) {
        logger = Logger.getLogger(loggerClass.getName());
        logger.addHandler(this);
    }

    public List<LogRecord> records() {
        return records;
    }

    /// Formats a captured record because JUL leaves SLF4J placeholders unformatted until a formatter runs.
    public static String formattedMessage(LogRecord logRecord) {
        var message = Objects.requireNonNullElse(logRecord.getMessage(), "");
        var parameters = logRecord.getParameters();
        if (parameters == null || parameters.length == 0) {
            return message;
        }

        return Objects.requireNonNullElse(MessageFormatter.arrayFormat(message, parameters).getMessage(), "");
    }

    public static boolean mentions(
            LogRecord logRecord,
            String text
    ) {
        return formattedMessage(logRecord).contains(text);
    }

    @Override
    public void publish(LogRecord logRecord) {
        records.add(logRecord);
    }

    @Override
    public void flush() {
    }

    @Override
    public void close() {
        logger.removeHandler(this);
    }
}
