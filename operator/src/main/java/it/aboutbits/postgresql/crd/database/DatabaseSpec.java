package it.aboutbits.postgresql.crd.database;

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
public class DatabaseSpec {
    @Required
    @ValidationRule(
            value = "self == oldSelf",
            message =
                    "The Database clusterRef is immutable. Another ClusterConnection would leave the object on the old server without an owner: delete the Database and create it again.")
    private ResourceRef clusterRef = new ResourceRef();

    @Required
    @ValidationRule(
            value = "self == oldSelf",
            message =
                    "The Database name is immutable. Allowing to rename the Database name using 'alter database <old_name> rename to <new_name>' would add unwanted side-effects to the Operator.")
    @ValidationRule(value = "self.trim().size() > 0", message = "The Database name must not be empty.")
    // optionalOldSelf runs the rule also on create, with an empty oldSelf, so a new name is always checked;
    // an unchanged name of an object from before this rule passes.
    @ValidationRule(
            value =
                    "(oldSelf.hasValue() && self == oldSelf.value()) || (!self.contains('\\r') && !self.contains('\\n'))",
            message = "The Database name must not contain a line break (CR or LF).",
            optionalOldSelf = true)
    private String name = "";

    /// Whether the database should be retained or deleted when the [Database] CR instance is deleted.
    @Default("Retain")
    private ReclaimPolicy reclaimPolicy = ReclaimPolicy.RETAIN;

    /// The owner of the database.
    /// If not specified, the database will be owned by the logged-in admin user specified in the
    /// clusterRef -> ClusterConnection#adminSecretRef CR instance.
    /// If removed later, the database keeps its current owner.
    @io.fabric8.generator.annotation.Nullable
    private @Nullable String owner = null;
}
