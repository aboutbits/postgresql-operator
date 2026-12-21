package it.aboutbits.postgresql.crd.defaultprivilege;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.fabric8.generator.annotation.Required;
import io.fabric8.generator.annotation.ValidationRule;
import it.aboutbits.postgresql.core.Privilege;
import it.aboutbits.postgresql.core.ResourceRef;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@Getter
@Setter
@ValidationRule(
        value = "self.objectType != 'schema' || !has(self.schema)",
        message = "The DefaultPrivilege schema must be not set if objectType is 'schema'.")
@ValidationRule(
        value = "has(self.schema) == has(oldSelf.schema)",
        message =
                "The DefaultPrivilege schema is immutable. It cannot be added or removed, as this would change the default privileges from global to a schema or back.")
@NullMarked
public class DefaultPrivilegeSpec {
    @Required
    @ValidationRule(
            value = "self == oldSelf",
            message =
                    "The DefaultPrivilege clusterRef is immutable. Another ClusterConnection would leave the object on the old server without an owner: delete the DefaultPrivilege and create it again.")
    private ResourceRef clusterRef = new ResourceRef();

    /// The database to grant default privileges on for this role.
    @Required
    @ValidationRule(
            value = "self == oldSelf",
            message =
                    "The DefaultPrivilege database is immutable. Changing it would require revoking permissions from the old database before granting them in the new one.")
    @ValidationRule(value = "self.trim().size() > 0", message = "The DefaultPrivilege database must not be empty.")
    private String database = "";

    /// The name of the role to grant default privileges on.
    /// The value `public` (lower-case) means the PostgreSQL pseudo-role `PUBLIC`, which means all roles.
    @Required
    @ValidationRule(
            value = "self == oldSelf",
            message =
                    "The DefaultPrivilege role is immutable. Changing it would require revoking permissions from the old role before granting them to the new one.")
    @ValidationRule(value = "self.trim().size() > 0", message = "The DefaultPrivilege role must not be empty.")
    private String role = "";

    /// The name of the owner on which newly created objects default privileges are granted on to the role specified in
    /// this spec.
    @Required
    @ValidationRule(
            value = "self == oldSelf",
            message =
                    "The DefaultPrivilege owner is immutable. Changing it would require revoking permissions from the old role before granting them to the new one.")
    @ValidationRule(value = "self.trim().size() > 0", message = "The DefaultPrivilege owner must not be empty.")
    @ValidationRule(
            value = "self != 'public'",
            message = "The DefaultPrivilege owner cannot be public, as PUBLIC cannot own default privileges.")
    private String owner = "";

    /// The database schema to grant default privileges on for this role.
    /// If not set, the default privileges are global: they apply to the new objects of the owner in all schemas.
    /// A schema must not be set if objectType is `schema`.
    ///
    /// PostgreSQL adds the default privileges of a schema to the global default privileges.
    /// Thus only a global default privilege can revoke a built-in default privilege,
    /// for example `EXECUTE` on new routines or `USAGE` on new types for `public`.
    @io.fabric8.generator.annotation.Nullable
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @ValidationRule(
            value = "self == oldSelf",
            message =
                    "The DefaultPrivilege schema is immutable. Changing it would require revoking permissions from the old schema before granting them to objects in the new schema.")
    @ValidationRule(value = "self.trim().size() > 0", message = "The DefaultPrivilege schema must not be empty.")
    private @Nullable String schema = null;

    /// The PostgreSQL object type to grant default privileges on.
    ///
    /// Must be one of:
    /// - `schema`
    /// - `table`
    /// - `sequence`
    /// - `routine` (functions, procedures, aggregate functions and window functions)
    /// - `type` (all types and domains)
    @Required
    @JsonFormat(with = JsonFormat.Feature.ACCEPT_CASE_INSENSITIVE_VALUES)
    @ValidationRule(
            value = "self == oldSelf",
            message =
                    "The DefaultPrivilege objectType is immutable. Changing it would require revoking permissions and generating a completely different SQL statement.")
    private DefaultPrivilegeObjectType objectType = DefaultPrivilegeObjectType.SCHEMA;

    /// The privileges to grant default privileges on the PostgreSQL objects.
    /// The Operator also validates if the objectType supports the privileges.
    ///
    /// There are different kinds of privileges:
    /// - `select`
    /// - `insert`
    /// - `update`
    /// - `delete`
    /// - `truncate`
    /// - `references`
    /// - `trigger`
    /// - `create`
    /// - `execute`
    /// - `usage`
    /// - `maintain`
    ///
    /// An empty list means that the role has no default privileges in the scope of this DefaultPrivilege
    /// (its schema, or global without a schema), so the Operator revokes all of them there.
    /// With a schema, the global and built-in default privileges still apply.
    @Required
    @JsonFormat(with = JsonFormat.Feature.ACCEPT_CASE_INSENSITIVE_VALUES)
    private List<Privilege> privileges = new ArrayList<>();
}
