package it.aboutbits.postgresql.crd.role;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import io.fabric8.generator.annotation.Default;
import io.fabric8.generator.annotation.Required;
import io.fabric8.generator.annotation.ValidationRule;
import it.aboutbits.postgresql.core.ResourceRef;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@Getter
@Setter
@NullMarked
public class RoleSpec {
    @Required
    @ValidationRule(
            value = "self == oldSelf",
            message =
                    "The Role clusterRef is immutable. Another ClusterConnection would leave the object on the old server without an owner: delete the Role and create it again.")
    private ResourceRef clusterRef = new ResourceRef();

    @Required
    @ValidationRule(
            value = "self == oldSelf",
            message =
                    "The Role name is immutable. Allowing to rename the Role name using 'alter role <old_name> rename to <new_name>' would add unwanted side-effects to the Operator.")
    @ValidationRule(value = "self.trim().size() > 0", message = "The Role name must not be empty.")
    // optionalOldSelf runs the rule also on create, with an empty oldSelf, so a new name is always checked;
    // an unchanged name of an object from before this rule passes.
    @ValidationRule(
            value =
                    "(oldSelf.hasValue() && self == oldSelf.value()) || (!self.contains('\\r') && !self.contains('\\n'))",
            message = "The Role name must not contain a line break (CR or LF).",
            optionalOldSelf = true)
    private String name = "";

    @io.fabric8.generator.annotation.Nullable
    private @Nullable String comment;

    @io.fabric8.generator.annotation.Nullable
    private @Nullable ResourceRef passwordSecretRef;

    /// How the operator sends the password to PostgreSQL. Defaults to an operator-side SCRAM-SHA-256 verifier.
    @Default("scram-sha-256")
    private PasswordEncryption passwordEncryption = PasswordEncryption.SCRAM_SHA_256;

    @Default("{}")
    @JsonSetter(nulls = Nulls.SKIP)
    private Flags flags = new Flags();

    @Getter
    @Setter
    @EqualsAndHashCode
    public static class Flags {
        @Default("false")
        private boolean superuser = false;

        @Default("false")
        private boolean createdb = false;

        @Default("false")
        private boolean createrole = false;

        @Default("true")
        private boolean inherit = true;

        @Default("false")
        private boolean replication = false;

        @Default("false")
        private boolean bypassrls = false;

        @Default("-1")
        private int connectionLimit = -1;

        @io.fabric8.generator.annotation.Nullable
        private @Nullable OffsetDateTime validUntil = null;

        @Default("[]")
        @JsonSetter(nulls = Nulls.SKIP)
        private List<String> inRole = new ArrayList<>();

        @Default("[]")
        @JsonSetter(nulls = Nulls.SKIP)
        private List<String> role = new ArrayList<>();
    }
}
