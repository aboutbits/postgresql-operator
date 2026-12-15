package it.aboutbits.postgresql.crd.defaultprivilege;

import it.aboutbits.postgresql.core.Privilege;
import it.aboutbits.postgresql.core.SQLUtil;
import it.aboutbits.postgresql.core.infrastructure.persistence.Routines;
import jakarta.inject.Singleton;
import org.jooq.DSLContext;
import org.jspecify.annotations.NullMarked;

import java.util.Set;

import static it.aboutbits.postgresql.core.SQLUtil.aclOfGrantee;
import static it.aboutbits.postgresql.core.SQLUtil.isPublicRole;
import static it.aboutbits.postgresql.core.SQLUtil.namespaceExists;
import static it.aboutbits.postgresql.core.SQLUtil.namespaceOid;
import static it.aboutbits.postgresql.core.SQLUtil.roleExists;
import static it.aboutbits.postgresql.core.SQLUtil.roleName;
import static it.aboutbits.postgresql.core.SQLUtil.roleOid;
import static it.aboutbits.postgresql.core.infrastructure.persistence.Tables.ACLEXPLODE;
import static it.aboutbits.postgresql.core.infrastructure.persistence.Tables.PG_DEFAULT_ACL;
import static org.jooq.impl.DSL.field;
import static org.jooq.impl.DSL.noCondition;
import static org.jooq.impl.DSL.query;
import static org.jooq.impl.DSL.quotedName;
import static org.jooq.impl.DSL.role;
import static org.jooq.impl.DSL.select;
import static org.jooq.impl.DSL.selectOne;
import static org.jooq.impl.DSL.sql;

@Singleton
@NullMarked
public class DefaultPrivilegeService {
    /// Whether the `owner`, the `role` and, when set, the `schema` exist, found by their exact names.
    /// The role `public` always exists, the owner `public` never.
    public boolean ownerRoleAndSchemaExist(
            DSLContext tx,
            DefaultPrivilegeSpec spec
    ) {
        var owner = spec.getOwner();
        var role = spec.getRole();
        var schema = spec.getSchema();

        /*
         * select exists (
         *   select 1
         *   where to_regrole(quote_ident('<owner_name>')) is not null
         *     and to_regrole(quote_ident('<role_name>')) is not null -- Only if the role is not public, which is no real role
         *     and to_regnamespace(quote_ident('<schema_name>')) is not null -- Only if the schema is set
         * )
         */
        return tx.fetchExists(selectOne().where(
                roleExists(owner),
                isPublicRole(role) ? noCondition() : roleExists(role),
                schema == null ? noCondition() : namespaceExists(schema)
        ));
    }

    /// Determines all existing default privileges for the specified `role`, `schema`, and the given `objectType`.
    ///
    /// @param tx   The [DSLContext] for database operations.
    /// @param spec The [DefaultPrivilegeSpec] containing the specification details.
    /// @return A set of [Privilege] as values.
    public Set<Privilege> determineCurrentDefaultPrivileges(
            DSLContext tx,
            DefaultPrivilegeSpec spec
    ) {
        var owner = spec.getOwner();
        var role = spec.getRole();
        var schema = spec.getSchema();

        var objectType = spec.getObjectType();
        // The CRD refuses the owner `public`, which `roleOid` turns into 0, the OID of `PUBLIC`
        var ownerOid = roleOid(owner);

        /*
         * select a.privilege_type
         * from aclexplode(
         *   coalesce( -- only for public without a schema; else only the select below
         *     (
         *       select d.defaclacl
         *       from pg_catalog.pg_default_acl d
         *       where
         *         d.defaclrole = quote_ident('<owner_name>')::regrole
         *         and d.defaclobjtype = '<object_type_char>' -- n, r, S, f or T
         *         and d.defaclnamespace = quote_ident('<schema_name>')::regnamespace -- 0 if the schema is not set (global)
         *     ),
         *     acldefault('<acl_default_object_type_char>', quote_ident('<owner_name>')::regrole) -- n, r, s, f or T
         *   )
         * ) a
         * where a.grantee = quote_ident('<role_name>')::regrole -- 0 for public
         */
        var entryAcl = field(select(PG_DEFAULT_ACL.DEFACLACL)
                .from(PG_DEFAULT_ACL)
                .where(
                        PG_DEFAULT_ACL.DEFACLROLE.eq(ownerOid),
                        PG_DEFAULT_ACL.DEFACLOBJTYPE.eq(objectType.objectTypeChar()),
                        schema == null
                                ? PG_DEFAULT_ACL.DEFACLNAMESPACE.eq(0L)
                                : PG_DEFAULT_ACL.DEFACLNAMESPACE.eq(namespaceOid(schema))
                ));

        // Without a global entry, the built-in default privileges apply, and a global entry replaces them.
        // An entry of a schema only adds to the global default privileges, so it has no built-in fallback.
        var acl = schema == null
                ? aclOfGrantee(entryAcl, objectType.aclDefaultObjectTypeChar(), ownerOid, role)
                : entryAcl;

        var currentPrivileges = tx
                .select(ACLEXPLODE.PRIVILEGE_TYPE)
                .from(Routines.aclexplode(acl))
                .where(ACLEXPLODE.GRANTEE.eq(roleOid(role)))
                .fetch(r -> r.get(ACLEXPLODE.PRIVILEGE_TYPE, Privilege.class));

        return Set.copyOf(currentPrivileges);
    }

    public void grant(
            DSLContext tx,
            DefaultPrivilegeSpec spec,
            Set<Privilege> privilegesToGrant
    ) {
        var owner = role(spec.getOwner());
        var role = roleName(spec.getRole());
        var objectType = spec.getObjectType();
        var schema = spec.getSchema();

        var privileges = privilegesToGrant.stream()
                .map(Privilege::privilege)
                .toList();

        var statement = query(
                "alter default privileges for role {0}{1} grant {2} on {3}s to {4}",
                owner,
                schema == null ? sql("") : sql(" in schema {0}", quotedName(schema)),
                SQLUtil.concatenateQueryPartsWithComma(privileges),
                objectType.objectType(),
                role
        );

        tx.execute(statement);
    }

    public void revoke(
            DSLContext tx,
            DefaultPrivilegeSpec spec,
            Set<Privilege> privilegesToRevoke
    ) {
        var owner = role(spec.getOwner());
        var role = roleName(spec.getRole());
        var objectType = spec.getObjectType();
        var schema = spec.getSchema();

        var privileges = privilegesToRevoke.stream()
                .map(Privilege::privilege)
                .toList();

        var statement = query(
                "alter default privileges for role {0}{1} revoke {2} on {3}s from {4}",
                owner,
                schema == null ? sql("") : sql(" in schema {0}", quotedName(schema)),
                SQLUtil.concatenateQueryPartsWithComma(privileges),
                objectType.objectType(),
                role
        );

        tx.execute(statement);
    }
}
