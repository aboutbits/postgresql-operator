package it.aboutbits.postgresql.crd.grant;

import it.aboutbits.postgresql.core.Privilege;
import it.aboutbits.postgresql.core.SQLUtil;
import it.aboutbits.postgresql.core.infrastructure.persistence.Routines;
import jakarta.inject.Singleton;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.DataType;
import org.jooq.Field;
import org.jooq.QueryPart;
import org.jooq.Table;
import org.jooq.impl.SQLDataType;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static it.aboutbits.postgresql.core.SQLUtil.PUBLIC_ROLE;
import static it.aboutbits.postgresql.core.SQLUtil.aclOfGrantee;
import static it.aboutbits.postgresql.core.SQLUtil.isPublicRole;
import static it.aboutbits.postgresql.core.SQLUtil.namespaceExists;
import static it.aboutbits.postgresql.core.SQLUtil.namespaceOid;
import static it.aboutbits.postgresql.core.SQLUtil.roleExists;
import static it.aboutbits.postgresql.core.SQLUtil.roleName;
import static it.aboutbits.postgresql.core.SQLUtil.roleOid;
import static it.aboutbits.postgresql.core.infrastructure.persistence.Tables.ACLEXPLODE;
import static it.aboutbits.postgresql.core.infrastructure.persistence.Tables.PG_CLASS;
import static it.aboutbits.postgresql.core.infrastructure.persistence.Tables.PG_DATABASE;
import static it.aboutbits.postgresql.core.infrastructure.persistence.Tables.PG_INIT_PRIVS;
import static it.aboutbits.postgresql.core.infrastructure.persistence.Tables.PG_NAMESPACE;
import static it.aboutbits.postgresql.core.infrastructure.persistence.Tables.PG_PROC;
import static it.aboutbits.postgresql.core.infrastructure.persistence.Tables.PG_TYPE;
import static it.aboutbits.postgresql.crd.grant.GrantObjectType.ROUTINE;
import static org.jooq.impl.DSL.field;
import static org.jooq.impl.DSL.inline;
import static org.jooq.impl.DSL.noCondition;
import static org.jooq.impl.DSL.notExists;
import static org.jooq.impl.DSL.one;
import static org.jooq.impl.DSL.or;
import static org.jooq.impl.DSL.query;
import static org.jooq.impl.DSL.quotedName;
import static org.jooq.impl.DSL.select;
import static org.jooq.impl.DSL.selectOne;
import static org.jooq.impl.DSL.table;
import static org.jooq.impl.DSL.unquotedName;
import static org.jooq.impl.DSL.val;

@Singleton
@NullMarked
public class GrantService {
    private static final DataType<Long> OID_DATA_TYPE = SQLDataType.BIGINT;

    /// The first OID of the objects that a user creates. The built-in objects of PostgreSQL have lower OIDs.
    private static final long FIRST_NORMAL_OBJECT_ID = 16384L;

    /// The key of a routine: its schema-qualified name and its argument types, for example
    /// `my_schema.calc(integer, text)`.
    /// PostgreSQL quotes the names and the types as necessary, so the key is also valid SQL to identify the
    /// routine.
    /// Two overloads of a routine always have two different keys.
    private static final Field<String> ROUTINE_KEY = field(
            // language=SQL
            "{0}::regnamespace::text || '.' || pg_catalog.quote_ident({1}) || '(' || pg_catalog.oidvectortypes({2}) || ')'",
            SQLDataType.VARCHAR,
            PG_PROC.PRONAMESPACE,
            PG_PROC.PRONAME,
            PG_PROC.PROARGTYPES
    );

    /// The routine of a [#ROUTINE_KEY] as the target of a grant or revoke statement: the key with `IN` before each
    /// argument type, for example `my_schema.calc(IN integer, IN text)`.
    /// Without argument modes, PostgreSQL also matches the argument types against all arguments of a routine, `OUT`
    /// arguments included, so a statement for `p(integer)` fails as not unique when `p(IN integer)` and
    /// `p(OUT integer)` both exist.
    private static final Field<String> ROUTINE_STATEMENT_TARGET = field(
            // language=SQL
            """
                    {0}::regnamespace::text || '.' || pg_catalog.quote_ident({1}) || '(' || coalesce(
                      (
                        select pg_catalog.string_agg('IN ' || pg_catalog.format_type(a.arg_type, null), ', ' order by a.arg_position)
                        from pg_catalog.unnest({2}::oid[]) with ordinality a(arg_type, arg_position)
                      ),
                      ''
                    ) || ')'""",
            SQLDataType.VARCHAR,
            PG_PROC.PRONAMESPACE,
            PG_PROC.PRONAME,
            PG_PROC.PROARGTYPES
    );

    /// The name of the role that granted a privilege, quoted as necessary, so that it is valid SQL in `SET ROLE`.
    private static final Field<String> GRANTOR_NAME = field(
            // language=SQL
            "pg_catalog.quote_ident({0})",
            SQLDataType.VARCHAR,
            Routines.pgGetUserbyid(ACLEXPLODE.GRANTOR)
    );

    /// One ACL entry of the `role`: the object key, the privilege, and the name of the role that granted it.
    private record CurrentPrivilege(String object, Privilege privilege, String grantor) {
    }

    /// Whether the `role` and, when set, the `schema` exist, found by their exact names. The role `public` always exists.
    public boolean roleAndSchemaExist(
            DSLContext tx,
            GrantSpec spec
    ) {
        var role = spec.getRole();
        var schema = spec.getSchema();

        /*
         * select exists (
         *   select 1
         *   where true
         *     and to_regrole(quote_ident('<role_name>')) is not null -- Only if the role is not public, which is no real role
         *     and to_regnamespace(quote_ident('<schema_name>')) is not null -- Only if the schema is set
         * )
         */
        return tx.fetchExists(selectOne().where(
                isPublicRole(role) ? noCondition() : roleExists(role),
                schema == null ? noCondition() : namespaceExists(schema)
        ));
    }

    /// Determines all existing privileges for the specified `role`, when applicable `schema`, and the given
    /// `objectType`. The privileges of the role on the objects that it owns are left out, as a Grant does not
    /// manage them.
    ///
    /// @param tx   The [DSLContext] for database operations.
    /// @param spec The [GrantSpec] containing the specification details.
    /// @return A map with object names as keys and lists of [Privilege] as values.
    /// For a routine, the key is the qualified signature of [#ROUTINE_KEY], not the routine name.
    public Map<String, Set<Privilege>> determineCurrentObjectPrivileges(
            DSLContext tx,
            GrantSpec spec
    ) {
        return fetchCurrentPrivileges(tx, spec)
                .stream()
                .collect(Collectors.groupingBy(
                        CurrentPrivilege::object,
                        Collectors.mapping(CurrentPrivilege::privilege, Collectors.toUnmodifiableSet())
                ));
    }

    /// The roles that granted the current privileges of the `role`, per object and privilege.
    /// PostgreSQL revokes a privilege only as the role that granted it.
    ///
    /// @return a map with the same keys as [#determineCurrentObjectPrivileges], and per privilege the names of its
    ///         grantors
    public Map<String, Map<Privilege, Set<String>>> determineCurrentObjectPrivilegeGrantors(
            DSLContext tx,
            GrantSpec spec
    ) {
        return fetchCurrentPrivileges(tx, spec)
                .stream()
                .collect(Collectors.groupingBy(
                        CurrentPrivilege::object,
                        Collectors.groupingBy(
                                CurrentPrivilege::privilege,
                                Collectors.mapping(CurrentPrivilege::grantor, Collectors.toUnmodifiableSet())
                        )
                ));
    }

    /// The initial privileges of `PUBLIC` on the objects of the `objectType` in the scope of the spec, as
    /// `pg_init_privs` records them, for example `USAGE` on the schema `public`. Databases have no initial
    /// privileges.
    ///
    /// @return a map with the same keys as [#determineCurrentObjectPrivileges]
    public Map<String, Set<Privilege>> determineInitialPublicPrivileges(
            DSLContext tx,
            GrantSpec spec
    ) {
        var schema = spec.getSchema();

        return switch (spec.getObjectType()) {
            case DATABASE -> Map.of();
            case SCHEMA -> fetchInitialPublicPrivileges(
                    tx,
                    PG_NAMESPACE,
                    PG_NAMESPACE.OID,
                    PG_NAMESPACE.NSPNAME,
                    PG_NAMESPACE.NSPNAME.eq(schema)
            );
            case TABLE, SEQUENCE -> fetchInitialPublicPrivileges(
                    tx,
                    PG_CLASS,
                    PG_CLASS.OID,
                    PG_CLASS.RELNAME,
                    PG_CLASS.RELNAMESPACE.eq(namespaceOid(schema))
            );
            case ROUTINE -> fetchInitialPublicPrivileges(
                    tx,
                    PG_PROC,
                    PG_PROC.OID,
                    ROUTINE_KEY,
                    PG_PROC.PRONAMESPACE.eq(namespaceOid(schema))
            );
            case TYPE -> fetchInitialPublicPrivileges(
                    tx,
                    PG_TYPE,
                    PG_TYPE.OID,
                    PG_TYPE.TYPNAME,
                    PG_TYPE.TYPNAMESPACE.eq(namespaceOid(schema))
            );
        };
    }

    private static Map<String, Set<Privilege>> fetchInitialPublicPrivileges(
            DSLContext tx,
            Table<?> catalog,
            Field<Long> objectOid,
            Field<String> objectKey,
            Condition scope
    ) {
        /*
         * select
         *   n.nspname, -- the key of the object, as in fetchCurrentPrivileges
         *   a.privilege_type
         * from pg_catalog.pg_namespace n -- the catalog of the objectType
         * join pg_catalog.pg_init_privs i
         *   on i.objoid = n.oid
         *   and i.classoid = 'pg_catalog.pg_namespace'::regclass
         *   and i.objsubid = 0
         * cross join aclexplode(i.initprivs) a
         * where
         *   n.nspname = '<schema_name>' -- the scope of the objectType
         *   and a.grantee = 0 -- public
         */
        return tx
                .select(
                        objectKey,
                        ACLEXPLODE.PRIVILEGE_TYPE
                )
                .from(catalog)
                .join(PG_INIT_PRIVS).on(
                        PG_INIT_PRIVS.OBJOID.eq(objectOid),
                        PG_INIT_PRIVS.CLASSOID.eq(field(
                                // language=SQL
                                "{0}::regclass",
                                OID_DATA_TYPE,
                                inline(catalog.getQualifiedName().unquotedName().toString())
                        )),
                        PG_INIT_PRIVS.OBJSUBID.eq(0)
                )
                .crossJoin(Routines.aclexplode(PG_INIT_PRIVS.INITPRIVS))
                .where(
                        scope,
                        ACLEXPLODE.GRANTEE.eq(roleOid(PUBLIC_ROLE))
                )
                .collect(Collectors.groupingBy(
                        r -> r.get(objectKey),
                        Collectors.mapping(
                                r -> r.get(ACLEXPLODE.PRIVILEGE_TYPE, Privilege.class),
                                Collectors.toUnmodifiableSet()
                        )
                ));
    }

    private static List<CurrentPrivilege> fetchCurrentPrivileges(
            DSLContext tx,
            GrantSpec spec
    ) {
        var database = spec.getDatabase();
        var role = spec.getRole();
        var schema = spec.getSchema();

        var objectType = spec.getObjectType();

        return switch (objectType) {
            /*
             * select
             *   d.datname,
             *   a.privilege_type,
             *   quote_ident(pg_get_userbyid(a.grantor))
             * from pg_catalog.pg_database d
             * cross join aclexplode(d.datacl) a -- for public: aclexplode(coalesce(d.datacl, acldefault('d', d.datdba)))
             * where
             *   d.datname = '<database_name>'
             *   and a.grantee = quote_ident('<role_name>')::regrole -- 0 for public
             *   and a.grantee <> d.datdba
             */
            case DATABASE -> tx
                    .select(
                            PG_DATABASE.DATNAME,
                            ACLEXPLODE.PRIVILEGE_TYPE,
                            GRANTOR_NAME
                    )
                    .from(PG_DATABASE)
                    .crossJoin(Routines.aclexplode(aclOfGrantee(PG_DATABASE.DATACL, "d", PG_DATABASE.DATDBA, role)))
                    .where(
                            PG_DATABASE.DATNAME.eq(database),
                            ACLEXPLODE.GRANTEE.eq(roleOid(role)),
                            // The privileges of the owner on its own object are not managed by a Grant
                            ACLEXPLODE.GRANTEE.ne(PG_DATABASE.DATDBA)
                    )
                    .fetch(r -> new CurrentPrivilege(
                            r.get(PG_DATABASE.DATNAME),
                            r.get(ACLEXPLODE.PRIVILEGE_TYPE, Privilege.class),
                            r.get(GRANTOR_NAME)
                    ));
            /*
             * select
             *   s.nspname,
             *   a.privilege_type,
             *   quote_ident(pg_get_userbyid(a.grantor))
             * from pg_catalog.pg_namespace s
             * cross join aclexplode(s.nspacl) a -- for public: aclexplode(coalesce(s.nspacl, acldefault('n', s.nspowner)))
             * where
             *   s.nspname = '<schema_name>'
             *   and a.grantee = quote_ident('<role_name>')::regrole -- 0 for public
             *   and a.grantee <> s.nspowner
             */
            case SCHEMA -> tx
                    .select(
                            PG_NAMESPACE.NSPNAME,
                            ACLEXPLODE.PRIVILEGE_TYPE,
                            GRANTOR_NAME
                    )
                    .from(PG_NAMESPACE)
                    .crossJoin(Routines.aclexplode(aclOfGrantee(PG_NAMESPACE.NSPACL, "n", PG_NAMESPACE.NSPOWNER, role)))
                    .where(
                            PG_NAMESPACE.NSPNAME.eq(schema),
                            ACLEXPLODE.GRANTEE.eq(roleOid(role)),
                            // The privileges of the owner on its own object are not managed by a Grant
                            ACLEXPLODE.GRANTEE.ne(PG_NAMESPACE.NSPOWNER)
                    )
                    .fetch(r -> new CurrentPrivilege(
                            r.get(PG_NAMESPACE.NSPNAME),
                            r.get(ACLEXPLODE.PRIVILEGE_TYPE, Privilege.class),
                            r.get(GRANTOR_NAME)
                    ));

            /*
             * select
             *   c.relname,
             *   a.privilege_type,
             *   quote_ident(pg_get_userbyid(a.grantor))
             * from pg_catalog.pg_class c
             * cross join aclexplode(c.relacl) a -- for public: aclexplode(coalesce(c.relacl, acldefault('r', c.relowner)))
             * where
             *   c.relnamespace = quote_ident('<schema_name>')::regnamespace
             *   and c.relkind in ('r', 'p', 'v', 'm', 'f')
             *   and a.grantee = quote_ident('<role_name>')::regrole -- 0 for public
             *   and a.grantee <> c.relowner
             */
            case TABLE -> tx
                    .select(
                            PG_CLASS.RELNAME,
                            ACLEXPLODE.PRIVILEGE_TYPE,
                            GRANTOR_NAME
                    )
                    .from(PG_CLASS)
                    .crossJoin(Routines.aclexplode(aclOfGrantee(PG_CLASS.RELACL, "r", PG_CLASS.RELOWNER, role)))
                    .where(
                            PG_CLASS.RELNAMESPACE.eq(namespaceOid(schema)),
                            // See https://www.postgresql.org/docs/current/catalog-pg-class.html#CATALOG-PG-CLASS
                            PG_CLASS.RELKIND.in(
                                    "r", // Ordinary Table
                                    "p", // Partitioned Table
                                    "v", // View
                                    "m", // Materialized View
                                    "f" // Foreign Table
                            ),
                            ACLEXPLODE.GRANTEE.eq(roleOid(role)),
                            // The privileges of the owner on its own object are not managed by a Grant
                            ACLEXPLODE.GRANTEE.ne(PG_CLASS.RELOWNER)
                    )
                    .fetch(r -> new CurrentPrivilege(
                            r.get(PG_CLASS.RELNAME),
                            r.get(ACLEXPLODE.PRIVILEGE_TYPE, Privilege.class),
                            r.get(GRANTOR_NAME)
                    ));
            /*
             * select
             *   c.relname,
             *   a.privilege_type,
             *   quote_ident(pg_get_userbyid(a.grantor))
             * from pg_catalog.pg_class c
             * cross join aclexplode(c.relacl) a -- for public: aclexplode(coalesce(c.relacl, acldefault('s', c.relowner)))
             * where
             *   c.relnamespace = quote_ident('<schema_name>')::regnamespace
             *   and c.relkind = 'S'
             *   and a.grantee = quote_ident('<role_name>')::regrole -- 0 for public
             *   and a.grantee <> c.relowner
             */
            case SEQUENCE -> tx
                    .select(
                            PG_CLASS.RELNAME,
                            ACLEXPLODE.PRIVILEGE_TYPE,
                            GRANTOR_NAME
                    )
                    .from(PG_CLASS)
                    .crossJoin(Routines.aclexplode(aclOfGrantee(PG_CLASS.RELACL, "s", PG_CLASS.RELOWNER, role)))
                    .where(
                            PG_CLASS.RELNAMESPACE.eq(namespaceOid(schema)),
                            // See https://www.postgresql.org/docs/current/catalog-pg-class.html#CATALOG-PG-CLASS
                            PG_CLASS.RELKIND.eq(
                                    "S" // Sequence
                            ),
                            ACLEXPLODE.GRANTEE.eq(roleOid(role)),
                            // The privileges of the owner on its own object are not managed by a Grant
                            ACLEXPLODE.GRANTEE.ne(PG_CLASS.RELOWNER)
                    )
                    .fetch(r -> new CurrentPrivilege(
                            r.get(PG_CLASS.RELNAME),
                            r.get(ACLEXPLODE.PRIVILEGE_TYPE, Privilege.class),
                            r.get(GRANTOR_NAME)
                    ));
            /*
             * select
             *   p.pronamespace::regnamespace::text || '.' || quote_ident(p.proname) || '(' || oidvectortypes(p.proargtypes) || ')',
             *   a.privilege_type,
             *   quote_ident(pg_get_userbyid(a.grantor))
             * from pg_catalog.pg_proc p
             * cross join aclexplode(p.proacl) a -- for public: aclexplode(coalesce(p.proacl, acldefault('f', p.proowner)))
             * where
             *   p.pronamespace = quote_ident('<schema_name>')::regnamespace
             *   and a.grantee = quote_ident('<role_name>')::regrole -- 0 for public
             *   and a.grantee <> p.proowner
             */
            case ROUTINE -> tx
                    .select(
                            ROUTINE_KEY,
                            ACLEXPLODE.PRIVILEGE_TYPE,
                            GRANTOR_NAME
                    )
                    .from(PG_PROC)
                    .crossJoin(Routines.aclexplode(aclOfGrantee(PG_PROC.PROACL, "f", PG_PROC.PROOWNER, role)))
                    .where(
                            PG_PROC.PRONAMESPACE.eq(namespaceOid(schema)),
                            ACLEXPLODE.GRANTEE.eq(roleOid(role)),
                            // The privileges of the owner on its own object are not managed by a Grant
                            ACLEXPLODE.GRANTEE.ne(PG_PROC.PROOWNER)
                    )
                    .fetch(r -> new CurrentPrivilege(
                            r.get(ROUTINE_KEY),
                            r.get(ACLEXPLODE.PRIVILEGE_TYPE, Privilege.class),
                            r.get(GRANTOR_NAME)
                    ));
            /*
             * select
             *   t.typname,
             *   a.privilege_type,
             *   quote_ident(pg_get_userbyid(a.grantor))
             * from pg_catalog.pg_type t
             * cross join aclexplode(t.typacl) a -- for public: aclexplode(coalesce(t.typacl, acldefault('T', t.typowner)))
             * where
             *   t.typnamespace = quote_ident('<schema_name>')::regnamespace
             *   and t.typtype in ('b', 'c', 'd', 'e', 'r')
             *   and t.oid >= 16384
             *   and (t.typtype <> 'c' or t.typrelid in (select c.oid from pg_catalog.pg_class c where c.relkind = 'c'))
             *   and not exists (
             *     select 1
             *     from pg_catalog.pg_type e
             *     where e.typarray = t.oid
             *   )
             *   and a.grantee = quote_ident('<role_name>')::regrole -- 0 for public
             *   and a.grantee <> t.typowner
             */
            case TYPE -> tx
                    .select(
                            PG_TYPE.TYPNAME,
                            ACLEXPLODE.PRIVILEGE_TYPE,
                            GRANTOR_NAME
                    )
                    .from(PG_TYPE)
                    .crossJoin(Routines.aclexplode(aclOfGrantee(PG_TYPE.TYPACL, "T", PG_TYPE.TYPOWNER, role)))
                    .where(
                            PG_TYPE.TYPNAMESPACE.eq(namespaceOid(schema)),
                            isManagedType(),
                            ACLEXPLODE.GRANTEE.eq(roleOid(role)),
                            // The privileges of the owner on its own object are not managed by a Grant
                            ACLEXPLODE.GRANTEE.ne(PG_TYPE.TYPOWNER)
                    )
                    .fetch(r -> new CurrentPrivilege(
                            r.get(PG_TYPE.TYPNAME),
                            r.get(ACLEXPLODE.PRIVILEGE_TYPE, Privilege.class),
                            r.get(GRANTOR_NAME)
                    ));
        };
    }

    /// Determines the database `objects` existence, and if it exists, the ownership
    /// based on the given resource specification and transaction context.
    ///
    /// If the `objects` List is empty, no condition is applied for object filtering,
    /// and thus all objects from this `namespace`/`schema` are returned.
    ///
    /// @param tx               the [DSLContext] used to execute database operations
    /// @param spec             the [GrantSpec] object containing specifications about the target database objects
    ///                         and privileges
    /// @param resolvedRoutines the routine entries of the `objects`, as [#resolveRoutines] resolved them
    /// @return a map where the keys represent object names and the values indicate ownership status,
    /// or `null` if the object does not exist.
    /// For a routine, the key is the qualified signature of [#ROUTINE_KEY], and for a missing routine the entry as
    /// written in the spec.
    @SuppressWarnings("java:S3776")
    public Map<String, @Nullable Boolean> determineObjectExistenceAndOwnership(
            DSLContext tx,
            GrantSpec spec,
            Map<String, Map<String, Boolean>> resolvedRoutines
    ) {
        var database = spec.getDatabase();
        var role = spec.getRole();
        var schema = spec.getSchema();

        var objectType = spec.getObjectType();
        var objects = Objects.requireNonNullElse(
                spec.getObjects(),
                Collections.<String>emptySet()
        );

        var objectExistenceAndOwnershipMap = HashMap.<String, @Nullable Boolean>newHashMap(
                objects.isEmpty() ? 1 : objects.size()
        );

        var isAllMode = objects.isEmpty();

        switch (objectType) {
            case DATABASE -> {
                /*
                 * select (d.datdba = quote_ident('<role_name>')::regrole) is_owner -- 0 for public
                 * from pg_catalog.pg_database d
                 * where
                 *   d.datname = '<database_name>'
                 */
                var isOwner = tx
                        .select(
                                field(PG_DATABASE.DATDBA.eq(roleOid(role)))
                        )
                        .from(PG_DATABASE)
                        .where(PG_DATABASE.DATNAME.eq(database))
                        .fetchOneInto(Boolean.class);

                objectExistenceAndOwnershipMap.put(database, isOwner);
            }
            case SCHEMA -> {
                /*
                 * select (s.nspowner = quote_ident('<role_name>')::regrole) is_owner -- 0 for public
                 * from pg_catalog.pg_namespace s
                 * where
                 *   s.nspname = '<schema_name>'
                 */
                var isOwner = tx
                        .select(
                                field(PG_NAMESPACE.NSPOWNER.eq(roleOid(role)))
                        )
                        .from(PG_NAMESPACE)
                        .where(PG_NAMESPACE.NSPNAME.eq(schema))
                        .fetchOneInto(Boolean.class);

                objectExistenceAndOwnershipMap.put(schema, isOwner);
            }
            case TABLE -> {
                /*
                 * Get all tables and if the role is the owner or not:
                 *
                 * select
                 *   c.relname,
                 *   (c.relowner = quote_ident('<role_name>')::regrole) is_owner -- 0 for public
                 * from pg_catalog.pg_class c
                 * where
                 *   c.relnamespace = quote_ident('<schema_name>')::regnamespace
                 *   and c.relname in (<table_1>, <table_2>, ..., <table_n>) -- only if we specified objects in the CRD
                 *   and c.relkind in ('r', 'p', 'v', 'm', 'f')
                 */
                var isOwnerCondition = PG_CLASS.RELOWNER.eq(roleOid(role));

                var existingObjectsOwner = tx
                        .select(
                                PG_CLASS.RELNAME,
                                isOwnerCondition
                        )
                        .from(PG_CLASS)
                        .where(
                                PG_CLASS.RELNAMESPACE.eq(namespaceOid(schema)),
                                isAllMode ? noCondition() : PG_CLASS.RELNAME.in(objects),
                                // See https://www.postgresql.org/docs/current/catalog-pg-class.html#CATALOG-PG-CLASS
                                PG_CLASS.RELKIND.in(
                                        "r", // Ordinary Table
                                        "p", // Partitioned Table
                                        "v", // View
                                        "m", // Materialized View
                                        "f" // Foreign Table
                                )
                        )
                        .fetchMap(PG_CLASS.RELNAME, isOwnerCondition);

                if (isAllMode) {
                    objectExistenceAndOwnershipMap.putAll(existingObjectsOwner);
                } else {
                    for (var object : objects) {
                        objectExistenceAndOwnershipMap.put(
                                object,
                                existingObjectsOwner.get(object)
                        );
                    }
                }
            }
            case SEQUENCE -> {
                /*
                 * Get all sequences and if the role is the owner or not:
                 *
                 * select
                 *   c.relname,
                 *   (c.relowner = quote_ident('<role_name>')::regrole) is_owner -- 0 for public
                 * from pg_catalog.pg_class c
                 * where
                 *   c.relnamespace = quote_ident('<schema_name>')::regnamespace
                 *   and c.relname in (<sequence_1>, <sequence_2>, ..., <sequence_n>) -- only if we specified objects in the CRD
                 *   and c.relkind = 'S'
                 */
                var isOwnerCondition = PG_CLASS.RELOWNER.eq(roleOid(role));

                var existingObjectsOwner = tx
                        .select(
                                PG_CLASS.RELNAME,
                                isOwnerCondition
                        )
                        .from(PG_CLASS)
                        .where(
                                PG_CLASS.RELNAMESPACE.eq(namespaceOid(schema)),
                                isAllMode ? noCondition() : PG_CLASS.RELNAME.in(objects),
                                // See https://www.postgresql.org/docs/current/catalog-pg-class.html#CATALOG-PG-CLASS
                                PG_CLASS.RELKIND.eq(
                                        "S" // Sequence
                                )
                        )
                        .fetchMap(PG_CLASS.RELNAME, isOwnerCondition);

                if (isAllMode) {
                    objectExistenceAndOwnershipMap.putAll(existingObjectsOwner);
                } else {
                    for (var object : objects) {
                        objectExistenceAndOwnershipMap.put(
                                object,
                                existingObjectsOwner.get(object)
                        );
                    }
                }
            }
            case ROUTINE -> {
                if (isAllMode) {
                    /*
                     * Get all routines and if the role is the owner or not:
                     *
                     * select
                     *   p.pronamespace::regnamespace::text || '.' || quote_ident(p.proname) || '(' || oidvectortypes(p.proargtypes) || ')',
                     *   (p.proowner = quote_ident('<role_name>')::regrole) is_owner -- 0 for public
                     * from pg_catalog.pg_proc p
                     * where
                     *   p.pronamespace = quote_ident('<schema_name>')::regnamespace
                     */
                    objectExistenceAndOwnershipMap.putAll(determineRoutineOwnership(tx, spec));
                } else {
                    // The keys of the routines are not the entries of the spec, see `resolveRoutines`
                    for (var object : objects) {
                        objectExistenceAndOwnershipMap.putAll(resolvedRoutines.getOrDefault(object, Map.of()));
                    }

                    // A missing entry can have the text of a routine key, for example `my_schema.calc(integer)`,
                    // so the missing entries go in last: a routine key must not hide one
                    for (var object : objects) {
                        if (resolvedRoutines.getOrDefault(object, Map.of()).isEmpty()) {
                            objectExistenceAndOwnershipMap.put(object, null);
                        }
                    }
                }
            }
            case TYPE -> {
                /*
                 * Get all types and if the role is the owner or not:
                 *
                 * select
                 *   t.typname,
                 *   (t.typowner = quote_ident('<role_name>')::regrole) is_owner -- 0 for public
                 * from pg_catalog.pg_type t
                 * where
                 *   t.typnamespace = quote_ident('<schema_name>')::regnamespace
                 *   and t.typname in (<type_1>, <type_2>, ..., <type_n>) -- only if we specified objects in the CRD
                 *   and t.typtype in ('b', 'c', 'd', 'e', 'r')
                 *   and t.oid >= 16384
                 *   and (t.typtype <> 'c' or t.typrelid in (select c.oid from pg_catalog.pg_class c where c.relkind = 'c'))
                 *   and not exists (
                 *     select 1
                 *     from pg_catalog.pg_type e
                 *     where e.typarray = t.oid
                 *   )
                 */
                var isOwnerCondition = PG_TYPE.TYPOWNER.eq(roleOid(role));

                var existingObjectsOwner = tx
                        .select(
                                PG_TYPE.TYPNAME,
                                isOwnerCondition
                        )
                        .from(PG_TYPE)
                        .where(
                                PG_TYPE.TYPNAMESPACE.eq(namespaceOid(schema)),
                                isAllMode ? noCondition() : PG_TYPE.TYPNAME.in(objects),
                                isManagedType()
                        )
                        .fetchMap(PG_TYPE.TYPNAME, isOwnerCondition);

                if (isAllMode) {
                    objectExistenceAndOwnershipMap.putAll(existingObjectsOwner);
                } else {
                    for (var object : objects) {
                        objectExistenceAndOwnershipMap.put(
                                object,
                                existingObjectsOwner.get(object)
                        );
                    }
                }
            }
        }

        return objectExistenceAndOwnershipMap;
    }

    /// Resolves each routine entry of the `objects` in the schema of the spec.
    ///
    /// - An entry with an argument list, for example `calc(integer, text)`, is resolved with `to_regprocedure`.
    ///   PostgreSQL resolves the argument types, so `calc(int4)` and `calc(integer)` identify the same routine.
    ///   The entry text is a bind value, never a part of the SQL statement.
    /// - An entry without an argument list, for example `calc`, matches all routines with that name.
    ///   If the name is overloaded, the entry matches more than one routine, and the entry must have an argument
    ///   list, for example `calc(integer)`.
    ///
    /// @param tx   the [DSLContext] used to execute database operations
    /// @param spec the [GrantSpec]
    /// @return a map with the entries as keys, and as values a map with the keys of the matching routines
    /// (see [#ROUTINE_KEY]) as keys and the ownership of the role as values, empty if no routine matches;
    /// empty if the objectType is not [GrantObjectType#ROUTINE] or the `objects` are empty
    public Map<String, Map<String, Boolean>> resolveRoutines(
            DSLContext tx,
            GrantSpec spec
    ) {
        var objects = Objects.requireNonNullElse(
                spec.getObjects(),
                Collections.<String>emptyList()
        );

        if (spec.getObjectType() != ROUTINE || objects.isEmpty()) {
            return Map.of();
        }

        var schema = spec.getSchema();

        var entryField = field(unquotedName("entry"), SQLDataType.VARCHAR);
        var lookupField = field(unquotedName("lookup"), SQLDataType.VARCHAR);

        var entryRows = tx.newResult(entryField, lookupField);

        for (var object : objects) {
            var argumentListStart = object.indexOf('(');

            // An entry with an argument list is looked up with `to_regprocedure`, by its quoted schema and name
            // with the argument list; an entry without an argument list has no lookup and is matched by its name
            var lookup = argumentListStart < 0
                    ? null
                    : "%s%s".formatted(
                            tx.render(quotedName(schema, object.substring(0, argumentListStart))),
                            object.substring(argumentListStart)
                    );

            entryRows.add(tx.newRecord(entryField, lookupField).values(object, lookup));
        }

        var entries = table(entryRows).as("e", "entry", "lookup");

        var entry = Objects.requireNonNull(entries.field(entryField));
        var lookup = Objects.requireNonNull(entries.field(lookupField));

        var isOwnerCondition = PG_PROC.PROOWNER.eq(roleOid(spec.getRole()));

        /*
         * select
         *   e.entry,
         *   p.pronamespace::regnamespace::text || '.' || quote_ident(p.proname) || '(' || oidvectortypes(p.proargtypes) || ')',
         *   (p.proowner = quote_ident('<role_name>')::regrole) is_owner -- 0 for public
         * from (
         *   values
         *     ('<routine_name>', null), -- For an entry without an argument list
         *     ('<routine_name>(<argument_types>)', '"<schema_name>"."<routine_name>"(<argument_types>)') -- For an entry with an argument list
         * ) e(entry, lookup)
         * join pg_catalog.pg_proc p on
         *   p.pronamespace = quote_ident('<schema_name>')::regnamespace
         *   and (
         *     (e.lookup is null and p.proname = e.entry)
         *     or (e.lookup is not null and p.oid = to_regprocedure(e.lookup)::oid)
         *   )
         */
        var routines = tx
                .select(
                        entry,
                        ROUTINE_KEY,
                        isOwnerCondition
                )
                .from(entries)
                .join(PG_PROC).on(
                        PG_PROC.PRONAMESPACE.eq(namespaceOid(schema)),
                        or(
                                lookup.isNull().and(PG_PROC.PRONAME.eq(entry)),
                                lookup.isNotNull().and(PG_PROC.OID.eq(field(
                                        // language=SQL
                                        "pg_catalog.to_regprocedure({0})::oid",
                                        OID_DATA_TYPE,
                                        lookup
                                )))
                        )
                )
                .fetch();

        // An entry without a row matches no routine
        var resolvedRoutines = LinkedHashMap.<String, Map<String, Boolean>>newLinkedHashMap(objects.size());

        for (var object : objects) {
            resolvedRoutines.put(object, new LinkedHashMap<>());
        }

        for (var routine : routines) {
            Objects.requireNonNull(resolvedRoutines.get(routine.value1()))
                    .put(routine.value2(), routine.value3());
        }

        return resolvedRoutines;
    }

    /// All routines in the schema of the spec, with the ownership of the role.
    ///
    /// @return a map with the keys of the routines (see [#ROUTINE_KEY]) as keys and the ownership of the role as
    ///         values
    private static Map<String, Boolean> determineRoutineOwnership(
            DSLContext tx,
            GrantSpec spec
    ) {
        var isOwnerCondition = PG_PROC.PROOWNER.eq(roleOid(spec.getRole()));

        /*
         * select
         *   p.pronamespace::regnamespace::text || '.' || quote_ident(p.proname) || '(' || oidvectortypes(p.proargtypes) || ')',
         *   (p.proowner = quote_ident('<role_name>')::regrole) is_owner -- 0 for public
         * from pg_catalog.pg_proc p
         * where
         *   p.pronamespace = quote_ident('<schema_name>')::regnamespace
         */
        return tx
                .select(
                        ROUTINE_KEY,
                        isOwnerCondition
                )
                .from(PG_PROC)
                .where(PG_PROC.PRONAMESPACE.eq(namespaceOid(spec.getSchema())))
                .fetchMap(ROUTINE_KEY, isOwnerCondition);
    }

    /// The condition for the types in `pg_type` that a Grant manages.
    ///
    /// - Included: user-defined base, composite, domain, enum and range types.
    /// - Excluded: the built-in types of PostgreSQL, such as `int4` and `int4range`, which have an OID below
    ///   `FirstNormalObjectId`.
    /// - Excluded: pseudo-types and multirange types (`typtype` `p` and `m`),
    ///   because PostgreSQL does not allow privileges on multirange types.
    /// - Excluded: the row types of tables, views and other relations,
    ///   because they are not standalone composite types (`relkind` `c`).
    /// - Excluded: array types, because PostgreSQL does not allow privileges on array types.
    private static Condition isManagedType() {
        var elementType = PG_TYPE.as("element_type");

        return PG_TYPE.TYPTYPE.in(
                        "b", // Base Type
                        "c", // Composite Type
                        "d", // Domain
                        "e", // Enum Type
                        "r" // Range Type
                )
                .and(PG_TYPE.OID.ge(FIRST_NORMAL_OBJECT_ID))
                .and(PG_TYPE.TYPTYPE.ne("c").or(PG_TYPE.TYPRELID.in(
                        select(PG_CLASS.OID)
                                .from(PG_CLASS)
                                .where(PG_CLASS.RELKIND.eq("c")) // Composite Type
                )))
                .and(notExists(
                        select(one())
                                .from(elementType)
                                .where(elementType.TYPARRAY.eq(PG_TYPE.OID))
                ));
    }

    public void grant(
            DSLContext tx,
            GrantSpec spec,
            String object,
            Set<Privilege> privilegesToGrant
    ) {
        var schema = spec.getSchema();
        var role = roleName(spec.getRole());
        var objectType = spec.getObjectType();

        var qualifiedObject = statementObject(tx, objectType, schema, object);

        var privileges = privilegesToGrant.stream()
                .map(Privilege::privilege)
                .toList();

        var statement = query(
                "grant {0} on {1} {2} to {3}",
                SQLUtil.concatenateQueryPartsWithComma(privileges),
                objectType.objectType(),
                qualifiedObject,
                role
        );

        tx.execute(statement);
    }

    /// Grants the privileges on all objects of the objectType in the schema.
    /// For an objectType without [GrantObjectType#supportsGrantOnAll], nothing is executed.
    ///
    /// @return `true` if the statement was executed
    public boolean grantOnAll(
            DSLContext tx,
            GrantSpec spec,
            Set<Privilege> privilegesToGrant
    ) {
        var schema = quotedName(spec.getSchema());
        var role = roleName(spec.getRole());
        var objectType = spec.getObjectType();

        // grant <privileges> on all <objectType>s in schema <schema> to <role>;
        // is only supported by TABLE, SEQUENCE, FUNCTION, PROCEDURE and ROUTINE
        if (!objectType.supportsGrantOnAll()) {
            return false;
        }

        var privileges = privilegesToGrant.stream()
                .map(Privilege::privilege)
                .toList();

        var statement = query(
                "grant {0} on all {1}s in schema {2} to {3}",
                SQLUtil.concatenateQueryPartsWithComma(privileges),
                objectType.objectType(),
                schema,
                role
        );

        tx.execute(statement);

        return true;
    }

    public void revoke(
            DSLContext tx,
            GrantSpec spec,
            String object,
            Set<Privilege> privilegesToRevoke
    ) {
        var schema = spec.getSchema();
        var role = roleName(spec.getRole());
        var objectType = spec.getObjectType();

        var qualifiedObject = statementObject(tx, objectType, schema, object);

        var privileges = privilegesToRevoke.stream()
                .map(Privilege::privilege)
                .toList();

        var statement = query(
                "revoke {0} on {1} {2} from {3}",
                SQLUtil.concatenateQueryPartsWithComma(privileges),
                objectType.objectType(),
                qualifiedObject,
                role
        );

        tx.execute(statement);
    }

    /// The object name of a key of [#determineObjectExistenceAndOwnership], as SQL.
    public String displayName(
            DSLContext tx,
            GrantSpec spec,
            String object
    ) {
        return tx.render(qualifiedObject(spec.getObjectType(), spec.getSchema(), object));
    }

    /// The object name for a grant or revoke statement.
    /// For a routine, this is the routine of the key with its argument modes, see [#ROUTINE_STATEMENT_TARGET].
    private static QueryPart statementObject(
            DSLContext tx,
            GrantObjectType objectType,
            @Nullable String schema,
            String object
    ) {
        if (objectType != ROUTINE) {
            return qualifiedObject(objectType, schema, object);
        }

        /*
         * select
         *   p.pronamespace::regnamespace::text || '.' || quote_ident(p.proname) || '(' || coalesce(
         *     (
         *       select string_agg('IN ' || format_type(a.arg_type, null), ', ' order by a.arg_position)
         *       from unnest(p.proargtypes::oid[]) with ordinality a(arg_type, arg_position)
         *     ),
         *     ''
         *   ) || ')'
         * from pg_catalog.pg_proc p
         * where
         *   p.oid = '<routine_key>'::regprocedure
         */
        var statementTarget = tx
                .select(ROUTINE_STATEMENT_TARGET)
                .from(PG_PROC)
                .where(PG_PROC.OID.eq(field(
                        // language=SQL
                        "{0}::regprocedure::oid",
                        OID_DATA_TYPE,
                        val(object)
                )))
                .fetchSingle(ROUTINE_STATEMENT_TARGET);

        return unquotedName(statementTarget);
    }

    /// The object name of a key of [#determineObjectExistenceAndOwnership], as SQL.
    /// The key of an existing routine is already qualified and quoted by PostgreSQL, see [#ROUTINE_KEY].
    /// The key of a missing routine is the entry as written in the spec, so it is rendered as written.
    private static QueryPart qualifiedObject(
            GrantObjectType objectType,
            @Nullable String schema,
            String object
    ) {
        return switch (objectType) {
            case DATABASE, SCHEMA -> quotedName(object);
            case TABLE, SEQUENCE, TYPE -> quotedName(schema, object);
            case ROUTINE -> unquotedName(object);
        };
    }
}
