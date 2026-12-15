package it.aboutbits.postgresql.crd.defaultprivilege;

import it.aboutbits.postgresql.core.Privilege;
import it.aboutbits.postgresql.core.SQLUtil;
import it.aboutbits.postgresql.core.infrastructure.persistence.Routines;
import jakarta.inject.Singleton;
import org.jooq.DSLContext;
import org.jspecify.annotations.NullMarked;

import java.util.Set;

import static it.aboutbits.postgresql.core.SQLUtil.namespaceExists;
import static it.aboutbits.postgresql.core.SQLUtil.namespaceOid;
import static it.aboutbits.postgresql.core.SQLUtil.roleExists;
import static it.aboutbits.postgresql.core.SQLUtil.roleOid;
import static it.aboutbits.postgresql.core.infrastructure.persistence.Tables.ACLEXPLODE;
import static it.aboutbits.postgresql.core.infrastructure.persistence.Tables.PG_DEFAULT_ACL;
import static it.aboutbits.postgresql.crd.defaultprivilege.DefaultPrivilegeObjectType.SCHEMA;
import static org.jooq.impl.DSL.noCondition;
import static org.jooq.impl.DSL.query;
import static org.jooq.impl.DSL.quotedName;
import static org.jooq.impl.DSL.role;
import static org.jooq.impl.DSL.selectOne;
import static org.jooq.impl.DSL.sql;

@Singleton
@NullMarked
public class DefaultPrivilegeService {
    /// Whether the `owner`, the `role` and, when set, the `schema` exist, found by their exact names.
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
         *     and to_regrole(quote_ident('<role_name>')) is not null
         *     and to_regnamespace(quote_ident('<schema_name>')) is not null -- Only if the schema is set
         * )
         */
        return tx.fetchExists(selectOne().where(
                roleExists(owner),
                roleExists(role),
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

        /*
         * select
         *   --d.defaclnamespace::regnamespace, -- Only for debugging
         *   a.privilege_type
         * from pg_catalog.pg_default_acl d
         * cross join aclexplode(d.defaclacl) a
         * where
         *   -- One of the following conditions
         *   --d.defaclobjtype = 'n' -- For schema
         *   --d.defaclobjtype = 'r' -- For table/view
         *   --d.defaclobjtype = 'S' -- For sequence
         *   --d.defaclobjtype = 'f' -- For routine
         *   --d.defaclobjtype = 'T' -- For type
         *   --and d.defaclnamespace = quote_ident('<schema_name>')::regnamespace -- Only if d.defaclobjtype is not 'n' (schema)
         *   and a.grantee = quote_ident('<role_name>')::regrole
         */
        var currentObjectPrivileges = tx
                .select(ACLEXPLODE.PRIVILEGE_TYPE)
                .from(PG_DEFAULT_ACL)
                .crossJoin(Routines.aclexplode(PG_DEFAULT_ACL.DEFACLACL))
                .where(
                        PG_DEFAULT_ACL.DEFACLROLE.eq(roleOid(owner)),
                        PG_DEFAULT_ACL.DEFACLOBJTYPE.eq(objectType.objectTypeChar()),
                        objectType == SCHEMA
                                ? noCondition()
                                : PG_DEFAULT_ACL.DEFACLNAMESPACE.eq(namespaceOid(schema)),
                        ACLEXPLODE.GRANTEE.eq(roleOid(role))
                )
                .fetch(r -> r.get(ACLEXPLODE.PRIVILEGE_TYPE, Privilege.class));

        return Set.copyOf(currentObjectPrivileges);
    }

    public void grant(
            DSLContext tx,
            DefaultPrivilegeSpec spec,
            Set<Privilege> privilegesToGrant
    ) {
        var owner = role(spec.getOwner());
        var role = role(spec.getRole());
        var objectType = spec.getObjectType();
        var schema = quotedName(spec.getSchema());

        var privileges = privilegesToGrant.stream()
                .map(Privilege::privilege)
                .toList();

        var statement = query(
                "alter default privileges for role {0}{1} grant {2} on {3}s to {4}",
                owner,
                sql(objectType == SCHEMA ? "" : " in schema {0}", schema),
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
        var role = role(spec.getRole());
        var objectType = spec.getObjectType();
        var schema = quotedName(spec.getSchema());

        var privileges = privilegesToRevoke.stream()
                .map(Privilege::privilege)
                .toList();

        var statement = query(
                "alter default privileges for role {0}{1} revoke {2} on {3}s from {4}",
                owner,
                sql(objectType == SCHEMA ? "" : " in schema {0}", schema),
                SQLUtil.concatenateQueryPartsWithComma(privileges),
                objectType.objectType(),
                role
        );

        tx.execute(statement);
    }
}
