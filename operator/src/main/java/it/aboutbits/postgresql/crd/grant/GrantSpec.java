package it.aboutbits.postgresql.crd.grant;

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
        value =
                "self.objectType == 'database' ? !has(self.schema) : (has(self.schema) && self.schema.trim().size() > 0)",
        message =
                "The Grant schema must be not set if objectType is 'database', for all other objectType's it is required.")
@ValidationRule(
        value = "self.objectType in ['database', 'schema'] ? !has(self.objects) : has(self.objects)",
        message =
                "The Grant objects must be not set if objectType is 'database' or 'schema', for all other objectType's a list is required.")
@NullMarked
public class GrantSpec {
    @Required
    @ValidationRule(
            value = "self == oldSelf",
            message =
                    "The Grant clusterRef is immutable. Another ClusterConnection would leave the object on the old server without an owner: delete the Grant and create it again.")
    private ResourceRef clusterRef = new ResourceRef();

    /// The database to grant privileges on for this role.
    @Required
    @ValidationRule(
            value = "self == oldSelf",
            message =
                    "The Grant database is immutable. Changing it would require revoking permissions from the old database before granting them in the new one.")
    @ValidationRule(value = "self.trim().size() > 0", message = "The Grant database must not be empty.")
    private String database = "";

    /// The name of the role to grant privileges on.
    /// The value `public` (lower-case) means the PostgreSQL pseudo-role `PUBLIC`, which means all roles.
    @Required
    @ValidationRule(
            value = "self == oldSelf",
            message =
                    "The Grant role is immutable. Changing it would require revoking permissions from the old role before granting them to the new one.")
    @ValidationRule(value = "self.trim().size() > 0", message = "The Grant role must not be empty.")
    private String role = "";

    /// The database schema to grant privileges on for this role (required except if objectType is "database")
    @io.fabric8.generator.annotation.Nullable
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @ValidationRule(
            value = "self == oldSelf",
            message =
                    "The Grant schema is immutable. Changing it would require revoking permissions from the old schema before granting them to objects in the new schema.")
    @ValidationRule(value = "self.trim().size() > 0", message = "The Grant schema must not be empty.")
    private @Nullable String schema = null;

    /// The PostgreSQL object type to grant the privileges on.
    ///
    /// Must be one of:
    /// - `database`
    /// - `schema`
    /// - `table`
    /// - `sequence`
    /// - `routine` (functions, procedures, aggregate functions and window functions)
    /// - `type` (user-defined enum, domain, standalone composite, range and base types)
    @Required
    @JsonFormat(with = JsonFormat.Feature.ACCEPT_CASE_INSENSITIVE_VALUES)
    @ValidationRule(
            value = "self == oldSelf",
            message =
                    "The Grant objectType is immutable. Changing it would require revoking permissions and generating a completely different SQL statement.")
    private GrantObjectType objectType = GrantObjectType.DATABASE;

    /// The PostgreSQL objects to grant privileges on.
    /// As these are quoted, case-sensitivity is very important.
    /// In PostgreSQL leave everything as lower-case except you have a special case.
    ///
    /// For the objectType `routine`, an object is a routine name with or without its argument types:
    /// - `calc(integer, text)` identifies one overload.
    ///   List only the input arguments (`IN`, `INOUT` and `VARIADIC`); a procedure `p(OUT x integer)` is `p()`.
    ///   PostgreSQL resolves the argument types, so `calc(int4, text)` is the same.
    ///   The argument types follow the rules of SQL: an unquoted type name is folded to lower case, so write
    ///   `calc("MyType")` for a mixed-case type.
    ///   An argument type without a schema is looked up in the search path of the ClusterConnection user:
    ///   by default `pg_catalog`, a schema with the name of that user, and `public`. Any other type needs its
    ///   schema, also a type in the schema of the Grant, for example `calc(my_schema.my_type)`. A type with its
    ///   schema, such as `calc(public.my_type)`, always identifies the intended type.
    /// - `calc` identifies the one routine with this name. If the name is overloaded, the Grant fails and lists the
    ///   overloads.
    @io.fabric8.generator.annotation.Nullable
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private @Nullable List<String> objects = null;

    /// The privileges to grant on the PostgreSQL objects.
    /// The Operator also validates if the objectType supports the privileges.
    /// An empty list means that the role has no privileges on the objects, so the Operator revokes all of them.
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
    /// - `connect`
    /// - `temporary`
    /// - `execute`
    /// - `usage`
    /// - `maintain`
    @Required
    @JsonFormat(with = JsonFormat.Feature.ACCEPT_CASE_INSENSITIVE_VALUES)
    private List<Privilege> privileges = new ArrayList<>();
}
