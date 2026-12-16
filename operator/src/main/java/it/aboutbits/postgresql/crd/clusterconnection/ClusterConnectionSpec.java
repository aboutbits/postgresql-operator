package it.aboutbits.postgresql.crd.clusterconnection;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import io.fabric8.crdv2.generator.v1.SchemaCustomizer;
import io.fabric8.generator.annotation.Max;
import io.fabric8.generator.annotation.Min;
import io.fabric8.generator.annotation.Required;
import io.fabric8.generator.annotation.ValidationRule;
import it.aboutbits.postgresql.core.FileRef;
import it.aboutbits.postgresql.core.ResourceRef;
import it.aboutbits.postgresql.core.schema_customizer.HostCustomizer;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

@Getter
@Setter
@SchemaCustomizer(value = HostCustomizer.class, input = "host")
@ValidationRule(
        value = "has(self.adminSecretRef) != has(self.adminSecretFileRef)",
        message = "Exactly one of 'adminSecretRef' or 'adminSecretFileRef' must be provided"
)
@NullMarked
public class ClusterConnectionSpec {
    @Required
    @ValidationRule(
            value = "self.trim().size() > 0",
            message = "The ClusterConnection host must not be empty."
    )
    private String host = "";

    @Required
    @Min(1)
    @Max(65535)
    private int port = -1;

    @Required
    @ValidationRule(
            value = "self.trim().size() > 0",
            message = "The ClusterConnection database must not be empty."
    )
    private String database = "postgres";

    @io.fabric8.generator.annotation.Nullable
    private @Nullable ResourceRef adminSecretRef;

    @io.fabric8.generator.annotation.Nullable
    private @Nullable FileRef adminSecretFileRef;

    @io.fabric8.generator.annotation.Nullable
    @JsonSetter(nulls = Nulls.SKIP)
    private Map<String, String> parameters = new HashMap<>();
}
