package it.aboutbits.postgresql.crd.defaultprivilege;

import com.fasterxml.jackson.annotation.JsonValue;
import it.aboutbits.postgresql.core.Privilege;
import lombok.Getter;
import lombok.experimental.Accessors;
import org.jooq.Keyword;
import org.jspecify.annotations.NullMarked;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import static it.aboutbits.postgresql.core.Privilege.CREATE;
import static it.aboutbits.postgresql.core.Privilege.DELETE;
import static it.aboutbits.postgresql.core.Privilege.EXECUTE;
import static it.aboutbits.postgresql.core.Privilege.INSERT;
import static it.aboutbits.postgresql.core.Privilege.MAINTAIN;
import static it.aboutbits.postgresql.core.Privilege.REFERENCES;
import static it.aboutbits.postgresql.core.Privilege.SELECT;
import static it.aboutbits.postgresql.core.Privilege.TRIGGER;
import static it.aboutbits.postgresql.core.Privilege.TRUNCATE;
import static it.aboutbits.postgresql.core.Privilege.UPDATE;
import static it.aboutbits.postgresql.core.Privilege.USAGE;
import static org.jooq.impl.DSL.keyword;

/// [PostgreSQL: Documentation: ALTER DEFAULT PRIVILEGES](https://www.postgresql.org/docs/current/sql-alterdefaultprivileges.html)
@Getter
@Accessors(fluent = true)
@NullMarked
public enum DefaultPrivilegeObjectType {
    SCHEMA(
            "n",
            List.of(
                    USAGE,
                    CREATE
            )
    ),
    TABLE(
            "r",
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
            "S",
            List.of(
                    USAGE,
                    SELECT,
                    UPDATE
            )
    ),
    /// Functions, procedures, aggregate functions and window functions.
    ROUTINE(
            "f",
            List.of(
                    EXECUTE
            )
    ),
    /// All types and domains.
    TYPE(
            "T",
            List.of(
                    USAGE
            )
    );

    private final String objectTypeChar;

    @SuppressWarnings("ImmutableEnumChecker")
    private final List<Privilege> privileges;

    @SuppressWarnings("ImmutableEnumChecker")
    private final Set<Privilege> privilegesSet;

    DefaultPrivilegeObjectType(
            String objectTypeChar,
            List<Privilege> privileges
    ) {
        this.objectTypeChar = objectTypeChar;

        this.privileges = privileges;
        this.privilegesSet = Set.copyOf(privileges);
    }

    @JsonValue
    public String toValue() {
        return name().toLowerCase(Locale.ROOT);
    }

    /// The object type for `acldefault`. For a sequence it is `s`: `pg_default_acl` and [#objectTypeChar] use `S`, but
    /// `acldefault` reads `S` as a foreign server.
    public String aclDefaultObjectTypeChar() {
        return this == SEQUENCE ? "s" : objectTypeChar;
    }

    /// The global default privileges that PostgreSQL gives `PUBLIC` on new objects of this objectType without a global
    /// entry, as `acldefault` gives them.
    ///
    /// [PostgreSQL: Documentation: Summary of Access
    /// Privileges](https://www.postgresql.org/docs/18/ddl-priv.html#PRIVILEGES-SUMMARY-TABLE)
    public Set<Privilege> builtInPublicPrivileges() {
        return switch (this) {
            case ROUTINE -> Set.of(EXECUTE);
            case TYPE -> Set.of(USAGE);
            case SCHEMA, TABLE, SEQUENCE -> Set.of();
        };
    }

    public Keyword objectType() {
        return keyword(
                name().toLowerCase(Locale.ROOT)
        );
    }
}
