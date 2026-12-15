package it.aboutbits.postgresql.core;

import org.jooq.Condition;
import org.jooq.Field;
import org.jooq.QueryPart;
import org.jooq.impl.SQLDataType;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.List;

import static org.jooq.impl.DSL.condition;
import static org.jooq.impl.DSL.field;
import static org.jooq.impl.DSL.sql;
import static org.jooq.impl.DSL.val;

@NullMarked
public final class SQLUtil {
    /// The OID of a role, found by its exact name.
    public static Field<Long> roleOid(String role) {
        return field(
                // language=SQL
                "pg_catalog.quote_ident({0})::regrole",
                SQLDataType.BIGINT,
                val(role)
        );
    }

    /// The OID of a schema, found by its exact name.
    public static Field<Long> namespaceOid(@Nullable String schema) {
        return field(
                // language=SQL
                "pg_catalog.quote_ident({0})::regnamespace",
                SQLDataType.BIGINT,
                val(schema)
        );
    }

    /// Whether a role with the exact name exists. Unlike [#roleOid(String)], it does not fail for a missing role.
    public static Condition roleExists(String role) {
        return condition(
                // language=SQL
                "pg_catalog.to_regrole(pg_catalog.quote_ident({0})) is not null",
                val(role)
        );
    }

    /// Whether a schema with the exact name exists. Unlike [#namespaceOid(String)], it does not fail for a missing
    /// schema.
    public static Condition namespaceExists(String schema) {
        return condition(
                // language=SQL
                "pg_catalog.to_regnamespace(pg_catalog.quote_ident({0})) is not null",
                val(schema)
        );
    }

    public static QueryPart concatenateQueryPartsWithSpaces(List<? extends QueryPart> parts) {
        return concatenateQueryParts(parts, " ");
    }

    public static QueryPart concatenateQueryPartsWithComma(List<? extends QueryPart> parts) {
        return concatenateQueryParts(parts, ", ");
    }

    /// Concatenate [QueryPart]s with the requested separator
    private static QueryPart concatenateQueryParts(
            List<? extends QueryPart> items,
            String separator
    ) {
        var size = items.size();

        if (items.isEmpty()) {
            return sql("");
        } else if (size == 1) {
            return items.getFirst();
        }

        var template = new StringBuilder();

        // Add the first item without a separator
        template.append('{').append(0).append('}');

        // Add the rest of the items with the leading separator
        for (int i = 1; i < size; i++) {
            template.append(separator).append('{').append(i).append('}');
        }

        return sql(
                template.toString(),
                items.toArray(QueryPart[]::new)
        );
    }

    private SQLUtil() {
    }
}
