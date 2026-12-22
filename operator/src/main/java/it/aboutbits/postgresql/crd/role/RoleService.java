package it.aboutbits.postgresql.crd.role;

import static it.aboutbits.postgresql.core.infrastructure.persistence.Tables.PG_AUTH_MEMBERS;
import static it.aboutbits.postgresql.core.infrastructure.persistence.Tables.PG_ROLES;
import static org.jooq.impl.DSL.currentUser;
import static org.jooq.impl.DSL.field;
import static org.jooq.impl.DSL.keyword;
import static org.jooq.impl.DSL.multiset;
import static org.jooq.impl.DSL.query;
import static org.jooq.impl.DSL.role;
import static org.jooq.impl.DSL.select;
import static org.jooq.impl.DSL.selectOne;
import static org.jooq.impl.DSL.sql;
import static org.jooq.impl.DSL.val;

import it.aboutbits.postgresql.core.SQLUtil;
import it.aboutbits.postgresql.core.infrastructure.persistence.Routines;
import jakarta.inject.Singleton;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jooq.DSLContext;
import org.jooq.Query;
import org.jooq.QueryPart;
import org.jooq.Record1;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;
import org.jooq.tools.LoggerListener;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// Reads and writes PostgreSQL roles.
///
/// All reads use the public view `pg_roles` and the public catalog `pg_auth_members` instead of
/// `pg_authid`. `pg_authid` is readable by superusers only, and managed PostgreSQL services of cloud
/// providers revoke it from every role, including the master user.
@Singleton
@NullMarked
public final class RoleService {
    /// Shared object comments of roles are keyed by the `pg_authid` catalog in `pg_shdescription`.
    /// This is only a name for `shobj_description`, no `SELECT` on `pg_authid` is issued.
    private static final String ROLE_COMMENT_CATALOG = "pg_authid";

    /// The logger that jOOQ uses for each other statement, so that one log category shows all of them.
    private static final Logger JOOQ_LOGGER = LoggerFactory.getLogger(LoggerListener.class);

    /// Replaces the password in each log and error message.
    private static final String HIDDEN_PASSWORD = "***";

    public boolean roleExists(DSLContext tx, RoleSpec spec) {
        return tx.fetchExists(selectOne().from(PG_ROLES).where(PG_ROLES.ROLNAME.eq(spec.getName())));
    }

    public void createRole(DSLContext tx, RoleSpec spec, @Nullable String password) {
        var roleName = spec.getName();
        var flags = spec.getFlags();
        var comment = spec.getComment();

        var createRole = buildCreateRole(roleName, flags, password);
        if (password == null) {
            tx.execute(createRole);
        } else {
            executeWithHiddenPassword(tx, createRole, buildCreateRole(roleName, flags, HIDDEN_PASSWORD), password);
        }

        // Optional comment
        if (comment != null && !comment.isBlank()) {
            tx.execute(buildCommentOnRole(roleName, comment));
        }
    }

    /// Alter the role so that it matches the spec.
    ///
    /// The statement names only the options that differ from the current state.
    /// PostgreSQL rejects `SUPERUSER`, `REPLICATION`, and `BYPASSRLS` (and their `NO` variants) from a
    /// non-superuser even when the value does not change, so a full statement would fail on managed services.
    ///
    /// @param currentFlags    the flags as read with [#fetchCurrentFlags]
    /// @param currentCanLogin whether the role currently has `LOGIN`
    /// @param changePassword  whether to set the given password
    /// @param password        the password literal to set, or `null` for a `NOLOGIN` role
    public void alterRole(
            DSLContext tx,
            RoleSpec spec,
            RoleSpec.Flags currentFlags,
            boolean currentCanLogin,
            boolean changePassword,
            @Nullable String password) {
        var roleName = spec.getName();
        var flags = spec.getFlags();

        var alterRole = buildAlterRole(roleName, flags, currentFlags, currentCanLogin, changePassword, password);
        if (alterRole.isEmpty()) {
            return;
        }

        if (!changePassword || password == null) {
            tx.execute(alterRole.get());
            return;
        }

        var hiddenAlterRole = buildAlterRole(roleName, flags, currentFlags, currentCanLogin, true, HIDDEN_PASSWORD)
                .orElseThrow();
        executeWithHiddenPassword(tx, alterRole.get(), hiddenAlterRole, password);
    }

    public void updateComment(DSLContext tx, RoleSpec spec) {
        var roleName = spec.getName();
        var expectedComment = normalizeComment(spec.getComment());

        var currentComment = normalizeComment(fetchCurrentRoleComment(tx, roleName));

        if (!Objects.equals(currentComment, expectedComment)) {
            tx.execute(buildCommentOnRole(roleName, expectedComment));
        }
    }

    public boolean roleCommentMatches(DSLContext tx, RoleSpec spec) {
        var expectedComment = spec.getComment();

        var currentComment = normalizeComment(fetchCurrentRoleComment(tx, spec.getName()));

        return Objects.equals(currentComment, expectedComment);
    }

    public @Nullable String fetchCurrentRoleComment(DSLContext tx, String roleName) {
        return tx.select(Routines.shobjDescription(PG_ROLES.OID, val(ROLE_COMMENT_CATALOG)))
                .from(PG_ROLES)
                .where(PG_ROLES.ROLNAME.eq(roleName))
                .fetchOneInto(String.class);
    }

    public boolean roleCanLogin(DSLContext tx, RoleSpec spec) {
        return tx.fetchExists(selectOne()
                .from(PG_ROLES)
                .where(PG_ROLES.ROLNAME.eq(spec.getName()))
                .and(PG_ROLES.ROLCANLOGIN.isTrue()));
    }

    public boolean roleLoginMatches(DSLContext tx, RoleSpec spec) {
        var loginExpected = spec.getPasswordSecretRef() != null;

        return loginExpected == roleCanLogin(tx, spec);
    }

    public RoleSpec.Flags fetchCurrentFlags(DSLContext tx, RoleSpec spec) {
        var member = PG_ROLES.as("member");
        var parent = PG_ROLES.as("parent");

        return tx.select(
                        PG_ROLES.ROLSUPER.as("superuser"),
                        PG_ROLES.ROLCREATEDB.as("createdb"),
                        PG_ROLES.ROLCREATEROLE.as("createrole"),
                        PG_ROLES.ROLINHERIT.as("inherit"),
                        PG_ROLES.ROLREPLICATION.as("replication"),
                        PG_ROLES.ROLBYPASSRLS.as("bypassrls"),
                        PG_ROLES.ROLCONNLIMIT.as("connectionLimit"),
                        field("nullif({0}, 'infinity')", PG_ROLES.ROLVALIDUNTIL.getDataType(), PG_ROLES.ROLVALIDUNTIL)
                                .as("validUntil"),
                        multiset(select(parent.ROLNAME)
                                        .from(PG_AUTH_MEMBERS)
                                        .join(member)
                                        .on(member.OID.eq(PG_AUTH_MEMBERS.MEMBER))
                                        .join(parent)
                                        .on(parent.OID.eq(PG_AUTH_MEMBERS.ROLEID))
                                        .where(member.OID.eq(PG_ROLES.OID))
                                        .orderBy(parent.ROLNAME))
                                .as("inRole")
                                .convertFrom(result -> result.map(Record1::value1)),
                        multiset(select(member.ROLNAME)
                                        .from(PG_AUTH_MEMBERS)
                                        .join(parent)
                                        .on(parent.OID.eq(PG_AUTH_MEMBERS.ROLEID))
                                        .join(member)
                                        .on(member.OID.eq(PG_AUTH_MEMBERS.MEMBER))
                                        .where(parent.OID.eq(PG_ROLES.OID))
                                        // Since PostgreSQL 16, a non-superuser with CREATEROLE is implicitly granted
                                        // membership in each role it creates (see `createrole_self_grant`).
                                        // The operator did not request this membership and cannot revoke it, so the
                                        // connecting admin is ignored unless the spec names it explicitly.
                                        .and(member.ROLNAME
                                                .ne(currentUser())
                                                .or(member.ROLNAME.in(
                                                        spec.getFlags().getRole())))
                                        .orderBy(member.ROLNAME))
                                .as("role")
                                .convertFrom(result -> result.map(Record1::value1)))
                .from(PG_ROLES)
                .where(PG_ROLES.ROLNAME.eq(spec.getName()))
                .fetchSingleInto(RoleSpec.Flags.class);
    }

    public void reconcileRoleMembership(
            DSLContext tx, RoleSpec spec, RoleSpec.Flags expectedFlags, RoleSpec.Flags currentFlags) {
        var roleName = spec.getName();

        // ROLE IN
        var expectedInRole = new HashSet<>(expectedFlags.getInRole());
        var currentInRole = new HashSet<>(currentFlags.getInRole());

        var queries = new ArrayList<Query>();

        var inRoleToGrant = new HashSet<>(expectedInRole);
        inRoleToGrant.removeAll(currentInRole);

        var inRoleToRevoke = new HashSet<>(currentInRole);
        inRoleToRevoke.removeAll(expectedInRole);

        for (var parentRole : inRoleToGrant) {
            // GRANT parentRole TO roleName
            queries.add(buildGrantRoleToMember(parentRole, roleName));
        }
        for (var parentRole : inRoleToRevoke) {
            // REVOKE parentRole FROM roleName
            queries.add(buildRevokeRoleFromMember(parentRole, roleName));
        }

        // ROLE
        var expectedRoleMembers = new HashSet<>(expectedFlags.getRole());
        var currentRoleMembers = new HashSet<>(currentFlags.getRole());

        var roleMembersToGrant = new HashSet<>(expectedRoleMembers);
        roleMembersToGrant.removeAll(currentRoleMembers);

        var roleMembersToRevoke = new HashSet<>(currentRoleMembers);
        roleMembersToRevoke.removeAll(expectedRoleMembers);

        for (var member : roleMembersToGrant) {
            // GRANT roleName TO member
            queries.add(buildGrantRoleToMember(roleName, member));
        }
        for (var member : roleMembersToRevoke) {
            // REVOKE roleName FROM member
            queries.add(buildRevokeRoleFromMember(roleName, member));
        }

        if (!queries.isEmpty()) {
            tx.batch(queries).execute();
        }
    }

    public void dropRole(DSLContext dsl, RoleSpec spec) {
        dsl.execute(query("drop role if exists {0}", role(spec.getName())));
    }

    /// Executes a statement that sets a password, and hides the password in the log and in the error message.
    ///
    /// jOOQ logs each statement at debug, and puts the whole statement into the message of its exception.
    /// Both contain the password or its verifier, because PostgreSQL accepts no bind values in these statements.
    /// The reconciler writes the message to the status and the log, where more people can read it than the Secret.
    /// So jOOQ does not log this statement, and this method logs it with the hidden password instead.
    ///
    /// @param hiddenStatement the same statement, built with [#HIDDEN_PASSWORD]
    /// @param password        the password literal in the statement
    private static void executeWithHiddenPassword(
            DSLContext tx, Query statement, Query hiddenStatement, String password) {
        var hiddenSql = tx.renderInlined(hiddenStatement);

        JOOQ_LOGGER.debug("Executing query: {}", hiddenSql);

        try {
            tx.configuration()
                    .deriveSettings(settings -> settings.withExecuteLogging(false))
                    .dsl()
                    .execute(statement);
        } catch (DataAccessException e) {
            throw withHiddenPassword(e, hiddenSql, password);
        }
    }

    /// The new exception keeps only the cause of the original exception, the error of PostgreSQL,
    /// because a stack trace also prints the message of each cause.
    ///
    /// A password check on the server can repeat the password in its own error. That error is then left out.
    /// To replace only the password in it is not safe: when the password is a normal word of the error,
    /// such as the role name, the gap would reveal the password.
    private static DataAccessException withHiddenPassword(
            DataAccessException exception, String hiddenSql, String password) {
        var cause = exception.getCause();
        var reason = Objects.requireNonNullElse(cause != null ? cause.getMessage() : null, "unknown error");

        if (containsPassword(reason, password)) {
            return new DataAccessException(
                    "SQL [%s]; the error of the server contains the password, so it is not shown [sqlState=%s]"
                            .formatted(hiddenSql, exception.sqlState()));
        }

        return new DataAccessException("SQL [%s]; %s".formatted(hiddenSql, reason), cause);
    }

    /// Finds the password itself, and the forms of `quote_literal`:
    /// each single quote doubled, and in an `E'...'` literal also each backslash.
    private static boolean containsPassword(String text, String password) {
        if (password.isEmpty()) {
            return false;
        }

        var literal = password.replace("'", "''");
        var escapeLiteral = literal.replace("\\", "\\\\");

        return text.contains(password) || text.contains(literal) || text.contains(escapeLiteral);
    }

    /// Build: `CREATE ROLE <name> [ [ WITH ] option [ ... ] ]`
    ///
    /// See [PostgreSQL: Documentation: CREATE ROLE](https://www.postgresql.org/docs/current/sql-createrole.html)
    private static Query buildCreateRole(String roleName, RoleSpec.Flags flags, @Nullable String password) {
        var options = new ArrayList<QueryPart>();

        // Only allow the user to log in if a password is specified.
        if (password != null) {
            options.add(keyword(RoleFlag.LOGIN.flag()));
            options.add(keyword(RoleFlag.PASSWORD.flag()));
            options.add(val(password));
        }

        if (flags.isSuperuser()) {
            options.add(keyword(RoleFlag.SUPERUSER.flag()));
        }
        if (flags.isCreatedb()) {
            options.add(keyword(RoleFlag.CREATEDB.flag()));
        }
        if (flags.isCreaterole()) {
            options.add(keyword(RoleFlag.CREATEROLE.flag()));
        }
        if (flags.isInherit()) {
            options.add(keyword(RoleFlag.INHERIT.flag()));
        }
        if (flags.isReplication()) {
            options.add(keyword(RoleFlag.REPLICATION.flag()));
        }
        if (flags.isBypassrls()) {
            options.add(keyword(RoleFlag.BYPASSRLS.flag()));
        }
        if (flags.getConnectionLimit() >= 0) {
            options.add(keyword(RoleFlag.CONNECTION_LIMIT.flag()));
            options.add(val(flags.getConnectionLimit()));
        }

        var validUntil = flags.getValidUntil();
        if (validUntil != null) {
            options.add(keyword(RoleFlag.VALID_UNTIL.flag()));
            options.add(val(validUntil.toString()));
        }

        if (!flags.getInRole().isEmpty()) {
            options.add(keyword(RoleFlag.IN_ROLE.flag()));
            options.add(SQLUtil.concatenateQueryPartsWithComma(
                    flags.getInRole().stream().map(DSL::role).toList()));
        }
        if (!flags.getRole().isEmpty()) {
            options.add(keyword(RoleFlag.ROLE.flag()));
            options.add(SQLUtil.concatenateQueryPartsWithComma(
                    flags.getRole().stream().map(DSL::role).toList()));
        }

        var optionsSql = options.isEmpty()
                ? sql("") // nothing
                : sql(" with {0}", SQLUtil.concatenateQueryPartsWithSpaces(options));

        return query("create role {0}{1}", role(roleName), optionsSql);
    }

    /// Build: `ALTER ROLE <name> [ [ WITH ] option [ ... ] ]`
    ///
    /// See [PostgreSQL: Documentation: ALTER ROLE](https://www.postgresql.org/docs/current/sql-alterrole.html)
    ///
    /// Only options that differ from the current state are added. Returns empty when nothing differs.
    private static Optional<Query> buildAlterRole(
            String roleName,
            RoleSpec.Flags flags,
            RoleSpec.Flags currentFlags,
            boolean currentCanLogin,
            boolean changePassword,
            @Nullable String password) {
        var options = new ArrayList<QueryPart>();
        var loginExpected = password != null;

        // LOGIN / NOLOGIN
        if (loginExpected != currentCanLogin) {
            options.add(keyword(loginExpected ? RoleFlag.LOGIN.flag() : RoleFlag.NO_LOGIN.flag()));
        }

        // Password handling
        // - if no login is expected, remove the password
        // - if LOGIN and the password changed, set the new password
        //
        // `PASSWORD NULL` is not conditional on the current state. `pg_roles` masks `rolpassword`
        // with a constant, so the operator cannot tell whether a `NOLOGIN` role still holds a
        // password. The reconciler calls this method only when the role differs from the spec,
        // so the statement does not run on every reconcile.
        if (!loginExpected) {
            options.add(keyword(RoleFlag.PASSWORD.flag()));
            options.add(keyword("NULL"));
        } else if (changePassword) {
            options.add(keyword(RoleFlag.PASSWORD.flag()));
            options.add(val(password));
        }

        addFlagIfChanged(
                options, flags.isSuperuser(), currentFlags.isSuperuser(), RoleFlag.SUPERUSER, RoleFlag.NO_SUPERUSER);
        addFlagIfChanged(
                options, flags.isCreatedb(), currentFlags.isCreatedb(), RoleFlag.CREATEDB, RoleFlag.NO_CREATEDB);
        addFlagIfChanged(
                options,
                flags.isCreaterole(),
                currentFlags.isCreaterole(),
                RoleFlag.CREATEROLE,
                RoleFlag.NO_CREATEROLE);
        addFlagIfChanged(options, flags.isInherit(), currentFlags.isInherit(), RoleFlag.INHERIT, RoleFlag.NO_INHERIT);
        addFlagIfChanged(
                options,
                flags.isReplication(),
                currentFlags.isReplication(),
                RoleFlag.REPLICATION,
                RoleFlag.NO_REPLICATION);
        addFlagIfChanged(
                options, flags.isBypassrls(), currentFlags.isBypassrls(), RoleFlag.BYPASSRLS, RoleFlag.NO_BYPASSRLS);

        if (flags.getConnectionLimit() != currentFlags.getConnectionLimit()) {
            options.add(keyword(RoleFlag.CONNECTION_LIMIT.flag()));
            options.add(val(flags.getConnectionLimit()));
        }

        var validUntil = flags.getValidUntil();
        if (!Objects.equals(validUntil, currentFlags.getValidUntil())) {
            options.add(keyword(RoleFlag.VALID_UNTIL.flag()));
            options.add(val(validUntil != null ? validUntil.toString() : "infinity"));
        }

        if (options.isEmpty()) {
            return Optional.empty();
        }

        return Optional.of(
                query("alter role {0} with {1}", role(roleName), SQLUtil.concatenateQueryPartsWithSpaces(options)));
    }

    private static void addFlagIfChanged(
            List<QueryPart> options, boolean expected, boolean current, RoleFlag enabled, RoleFlag disabled) {
        if (expected == current) {
            return;
        }

        options.add(keyword(expected ? enabled.flag() : disabled.flag()));
    }

    private static Query buildGrantRoleToMember(String role, String member) {
        return query("grant {0} to {1}", role(role), role(member));
    }

    private static Query buildRevokeRoleFromMember(String role, String member) {
        return query("revoke {0} from {1}", role(role), role(member));
    }

    /// Build: `COMMENT ON ROLE <name> IS <comment>`
    private static Query buildCommentOnRole(String roleName, @Nullable String comment) {
        return query("comment on role {0} is {1}", role(roleName), val(comment));
    }

    private static @Nullable String normalizeComment(@Nullable String comment) {
        if (comment == null || comment.isBlank()) {
            return null;
        }

        return comment;
    }
}
