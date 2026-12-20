package it.aboutbits.postgresql.crd.grant;

import com.fasterxml.jackson.annotation.JsonValue;
import it.aboutbits.postgresql.core.Privilege;
import lombok.Getter;
import lombok.experimental.Accessors;
import org.jooq.Keyword;
import org.jspecify.annotations.NullMarked;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import static it.aboutbits.postgresql.core.Privilege.CONNECT;
import static it.aboutbits.postgresql.core.Privilege.CREATE;
import static it.aboutbits.postgresql.core.Privilege.DELETE;
import static it.aboutbits.postgresql.core.Privilege.EXECUTE;
import static it.aboutbits.postgresql.core.Privilege.INSERT;
import static it.aboutbits.postgresql.core.Privilege.MAINTAIN;
import static it.aboutbits.postgresql.core.Privilege.REFERENCES;
import static it.aboutbits.postgresql.core.Privilege.SELECT;
import static it.aboutbits.postgresql.core.Privilege.TEMPORARY;
import static it.aboutbits.postgresql.core.Privilege.TRIGGER;
import static it.aboutbits.postgresql.core.Privilege.TRUNCATE;
import static it.aboutbits.postgresql.core.Privilege.UPDATE;
import static it.aboutbits.postgresql.core.Privilege.USAGE;
import static org.jooq.impl.DSL.keyword;

/// [PostgreSQL: Documentation: GRANT](https://www.postgresql.org/docs/current/sql-grant.html)
@Getter
@Accessors(fluent = true)
@NullMarked
public enum GrantObjectType {
    DATABASE(
            List.of(
                    CREATE,
                    CONNECT,
                    TEMPORARY
            )
    ),
    SCHEMA(
            List.of(
                    USAGE,
                    CREATE
            )
    ),
    TABLE(
            List.of(
                    SELECT,
                    INSERT,
                    UPDATE,
                    DELETE,
                    TRUNCATE,
                    REFERENCES,
                    TRIGGER,
                    MAINTAIN
            )
    ),
    SEQUENCE(
            List.of(
                    USAGE,
                    SELECT,
                    UPDATE
            )
    ),
    /// Functions, procedures, aggregate functions and window functions.
    ROUTINE(
            List.of(
                    EXECUTE
            )
    ),
    /// User-defined enum, domain, standalone composite, range and base types.
    /// PostgreSQL does not allow privileges on array and multirange types, and the operator does not manage the row
    /// types of tables, views and other relations.
    TYPE(
            List.of(
                    USAGE
            )
    );

    @SuppressWarnings("ImmutableEnumChecker")
    private final List<Privilege> privileges;

    @SuppressWarnings("ImmutableEnumChecker")
    private final Set<Privilege> privilegesSet;

    GrantObjectType(
            List<Privilege> privileges
    ) {
        this.privileges = privileges;
        this.privilegesSet = Set.copyOf(privileges);
    }

    @JsonValue
    public String toValue() {
        return name().toLowerCase(Locale.ROOT);
    }

    public Keyword objectType() {
        return keyword(
                name().toLowerCase(Locale.ROOT)
        );
    }

    /// The privileges that PostgreSQL gives `PUBLIC` on an object of this objectType without an explicit ACL, as
    /// `acldefault` gives them.
    ///
    /// [PostgreSQL: Documentation: Summary of Access
    /// Privileges](https://www.postgresql.org/docs/18/ddl-priv.html#PRIVILEGES-SUMMARY-TABLE)
    public Set<Privilege> builtInPublicPrivileges() {
        return switch (this) {
            case DATABASE -> Set.of(CONNECT, TEMPORARY);
            case ROUTINE -> Set.of(EXECUTE);
            case TYPE -> Set.of(USAGE);
            case SCHEMA, TABLE, SEQUENCE -> Set.of();
        };
    }

    /// Whether PostgreSQL supports `grant <privileges> on all <objectType>s in schema <schema>` for this objectType.
    public boolean supportsGrantOnAll() {
        return this == TABLE || this == SEQUENCE || this == ROUTINE;
    }
}
