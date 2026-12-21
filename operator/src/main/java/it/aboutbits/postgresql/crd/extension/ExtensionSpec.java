package it.aboutbits.postgresql.crd.extension;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.fabric8.generator.annotation.Default;
import io.fabric8.generator.annotation.Required;
import io.fabric8.generator.annotation.ValidationRule;
import it.aboutbits.postgresql.core.ReclaimPolicy;
import it.aboutbits.postgresql.core.ResourceRef;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@Getter
@Setter
@NullMarked
public class ExtensionSpec {
    @Required
    @ValidationRule(
            value = "self == oldSelf",
            message =
                    "The Extension clusterRef is immutable. Another ClusterConnection would leave the object on the old server without an owner: delete the Extension and create it again.")
    private ResourceRef clusterRef = new ResourceRef();

    /// The database in which the extension is installed. PostgreSQL installs an extension per database.
    @Required
    @ValidationRule(
            value = "self == oldSelf",
            message =
                    "The Extension database is immutable. Moving an extension to another database requires dropping it and creating it in the new database.")
    @ValidationRule(value = "self.trim().size() > 0", message = "The Extension database must not be empty.")
    private String database = "";

    /// The name of the extension, as `pg_available_extensions` lists it, for example `pgcrypto` or `hstore`.
    @Required
    @ValidationRule(
            value = "self == oldSelf",
            message =
                    "The Extension name is immutable. PostgreSQL cannot rename an extension, and a different name is a different extension.")
    @ValidationRule(value = "self.trim().size() > 0", message = "The Extension name must not be empty.")
    private String name = "";

    /// The schema that contains the objects of the extension. The schema must exist.
    /// If set, the Operator creates the extension in this schema, and moves it to this schema when it is in a
    /// different one.
    /// A move works only for an extension that is relocatable.
    /// If not set, PostgreSQL uses the schema of the extension's control file, or else the first schema in the
    /// search path, and the Operator does not change the schema later. If removed later, the extension keeps its
    /// current schema.
    @io.fabric8.generator.annotation.Nullable
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @ValidationRule(value = "self.trim().size() > 0", message = "The Extension schema must not be empty.")
    private @Nullable String schema = null;

    /// If set, the Operator creates the extension in this version, and updates it to this version when the installed
    /// version differs.
    /// If not set, PostgreSQL uses the default version of the server, and the Operator does not change the version
    /// later.
    /// If removed later, the extension keeps its installed version.
    @io.fabric8.generator.annotation.Nullable
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @ValidationRule(value = "self.trim().size() > 0", message = "The Extension version must not be empty.")
    private @Nullable String version = null;

    /// Whether the Operator also creates the extensions that this extension requires and that are not installed
    /// (`CREATE EXTENSION ... CASCADE`).
    /// Only used when the Operator creates the extension. The required extensions get the default version and the
    /// `schema` of this extension, unless their control file sets a fixed schema, and no resource manages them.
    @Default("false")
    private boolean createCascade = false;

    /// Whether the delete also drops the objects that depend on the extension (`DROP EXTENSION ... CASCADE`).
    /// Only used when `reclaimPolicy` is `Delete`.
    /// **Warning:** This drops, for example, every table column of a type of the extension.
    @Default("false")
    private boolean dropCascade = false;

    /// Whether the extension should be retained or dropped when the [Extension] CR instance is deleted.
    @Default("Retain")
    private ReclaimPolicy reclaimPolicy = ReclaimPolicy.RETAIN;
}
