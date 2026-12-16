package it.aboutbits.postgresql.crd.role;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import io.fabric8.generator.annotation.Required;
import io.fabric8.generator.annotation.ValidationRule;
import it.aboutbits.postgresql.core.ResourceRef;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
@NullMarked
public class RoleSpec {
    @Required
    private ResourceRef clusterRef = new ResourceRef();

    @Required
    @ValidationRule(
            value = "self == oldSelf",
            message = "The Role name is immutable. Allowing to rename the Role name using 'alter role <old_name> rename to <new_name>' would add unwanted side-effects to the Operator."
    )
    @ValidationRule(
            value = "self.trim().size() > 0",
            message = "The Role name must not be empty."
    )
    private String name = "";

    @io.fabric8.generator.annotation.Nullable
    private @Nullable String comment;

    @io.fabric8.generator.annotation.Nullable
    private @Nullable ResourceRef passwordSecretRef;

    /// How the operator sends the password to PostgreSQL. Defaults to an operator-side SCRAM-SHA-256 verifier.
    @io.fabric8.generator.annotation.Nullable
    private PasswordEncryption passwordEncryption = PasswordEncryption.SCRAM_SHA_256;

    @io.fabric8.generator.annotation.Nullable
    @JsonSetter(nulls = Nulls.SKIP)
    private Flags flags = new Flags();

    @Getter
    @Setter
    @EqualsAndHashCode
    public static class Flags {
        private boolean superuser = false;

        private boolean createdb = false;

        private boolean createrole = false;

        private boolean inherit = true;

        private boolean replication = false;

        private boolean bypassrls = false;

        private int connectionLimit = -1;

        @io.fabric8.generator.annotation.Nullable
        private @Nullable OffsetDateTime validUntil = null;

        @io.fabric8.generator.annotation.Nullable
        @JsonSetter(nulls = Nulls.SKIP)
        private List<String> inRole = new ArrayList<>();

        @io.fabric8.generator.annotation.Nullable
        @JsonSetter(nulls = Nulls.SKIP)
        private List<String> role = new ArrayList<>();
    }
}
