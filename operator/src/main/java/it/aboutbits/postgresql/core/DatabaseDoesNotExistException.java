package it.aboutbits.postgresql.core;

import org.jooq.exception.DataAccessException;
import org.jspecify.annotations.NullMarked;

import java.io.Serial;

/// Thrown when opening a connection to a specific database fails with PostgreSQL SQLSTATE `3D000`.
@NullMarked
public final class DatabaseDoesNotExistException extends DataAccessException {
    @Serial
    private static final long serialVersionUID = 1L;

    public DatabaseDoesNotExistException(
            String database,
            DataAccessException cause
    ) {
        super("The database \"%s\" does not exist".formatted(database), cause);
    }
}
