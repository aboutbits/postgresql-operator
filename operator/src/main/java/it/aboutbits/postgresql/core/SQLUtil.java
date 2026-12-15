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
import static org.jooq.impl.DSL.inline;
import static org.jooq.impl.DSL.keyword;
import static org.jooq.impl.DSL.role;
import static org.jooq.impl.DSL.sql;
import static org.jooq.impl.DSL.val;

@NullMarked
public final class SQLUtil {
    /// The role name for the PostgreSQL pseudo-role `PUBLIC`, which means all roles.
    /// PostgreSQL does not allow a real role with this name.
    public static final String PUBLIC_ROLE = "public";

    public static boolean isPublicRole(String role) {
        return role.equals(PUBLIC_ROLE);
    }

    /// The OID of a role, to compare with the grantee of an ACL entry or with the owner of an object.
    /// `PUBLIC` has the OID `0` in an ACL, and it never owns an object.
    public static Field<Long> roleOid(String role) {
        if (isPublicRole(role)) {
            return inline(0L);
        }

        return namedRoleOid(role);
    }

    /// The OID of a real role, found by its exact name.
    /// Unlike [#roleOid], `public` is not `PUBLIC` here, so the lookup of `public` fails, as no real role has that name.
    public static Field<Long> namedRoleOid(String role) {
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

    /// The role for a grant or revoke statement: the keyword `public` or the quoted role name.
    public static QueryPart roleName(String role) {
        if (isPublicRole(role)) {
            return keyword(PUBLIC_ROLE);
        }

        return role(role);
    }

    /// The ACL of an object for the grantee `role`.
    ///
    /// An object without an explicit ACL (`NULL`) has the built-in default ACL of PostgreSQL.
    /// For `PUBLIC`, the built-in default ACL has privileges, for example `EXECUTE` on routines and `USAGE` on types.
    /// Thus for `PUBLIC` the ACL is `coalesce(acl, acldefault(objectTypeChar, owner))`.
    /// For all other roles the ACL stays as it is: an object without an explicit ACL gives no entries,
    /// so the built-in privileges of its owner stay invisible.
    ///
    /// @param objectTypeChar the object type for `acldefault`, see
    ///                       [PostgreSQL: Documentation: System Information Functions](https://www.postgresql.org/docs/current/functions-info.html#FUNCTIONS-ACLITEM-FN-TABLE)
    public static Field<String[]> aclOfGrantee(
            Field<String[]> acl,
            String objectTypeChar,
            Field<Long> owner,
            String role
    ) {
        if (!isPublicRole(role)) {
            return acl;
        }

        return field(
                // language=SQL
                "coalesce({0}, pg_catalog.acldefault({1}::\"char\", {2}::oid))",
                acl.getDataType(),
                acl,
                inline(objectTypeChar),
                owner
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
