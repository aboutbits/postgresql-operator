package it.aboutbits.postgresql._support.testdata.persisted.creator;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import it.aboutbits.postgresql._support.testdata.base.TestDataCreator;
import it.aboutbits.postgresql._support.testdata.persisted.Given;
import it.aboutbits.postgresql.core.ReclaimPolicy;
import it.aboutbits.postgresql.core.ResourceRef;
import it.aboutbits.postgresql.crd.extension.Extension;
import it.aboutbits.postgresql.crd.extension.ExtensionSpec;
import lombok.AccessLevel;
import lombok.Setter;
import lombok.experimental.Accessors;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.TimeUnit;

import static it.aboutbits.postgresql.core.ReclaimPolicy.DELETE;

@Setter
@Accessors(fluent = true, chain = true)
@NullMarked
public class ExtensionCreate extends TestDataCreator<Extension> {
    private final Given given;

    private final KubernetesClient kubernetesClient;

    private @Nullable String withNamespace;

    @Setter(AccessLevel.NONE)
    private boolean withoutNamespace = false;

    /// The name of the Extension resource.
    private @Nullable String withResourceName;

    /// The name of the extension.
    private String withName = "hstore";

    private @Nullable String withClusterConnectionName;

    private @Nullable String withClusterConnectionNamespace;

    private @Nullable String withDatabase;

    private @Nullable String withSchema;

    private @Nullable String withVersion;

    private boolean withCreateCascade = false;

    private boolean withDropCascade = false;

    private ReclaimPolicy withReclaimPolicy = ReclaimPolicy.RETAIN;

    public ExtensionCreate(
            int numberOfItems,
            Given given,
            KubernetesClient kubernetesClient
    ) {
        super(numberOfItems);
        this.given = given;
        this.kubernetesClient = kubernetesClient;
    }

    @SuppressWarnings("unused")
    public ExtensionCreate withoutNamespace() {
        withoutNamespace = true;
        return this;
    }

    @Override
    protected Extension create(int index) {
        var namespace = getNamespace();
        var resourceName = getResourceName();

        var item = new Extension();

        item.setMetadata(new ObjectMetaBuilder()
                .withName(resourceName)
                .withNamespace(namespace)
                .build()
        );

        var database = getDatabase();

        var clusterRef = new ResourceRef();
        clusterRef.setName(getClusterConnectionName());
        clusterRef.setNamespace(withClusterConnectionNamespace);

        var spec = new ExtensionSpec();

        spec.setClusterRef(clusterRef);
        spec.setDatabase(database);
        spec.setName(withName);
        spec.setSchema(withSchema);
        spec.setVersion(withVersion);
        spec.setCreateCascade(withCreateCascade);
        spec.setDropCascade(withDropCascade);
        spec.setReclaimPolicy(withReclaimPolicy);

        item.setSpec(spec);

        kubernetesClient.resources(Extension.class)
                .inNamespace(namespace)
                .resource(item)
                .serverSideApply();

        //noinspection ConstantConditions
        return kubernetesClient.resources(Extension.class)
                .inNamespace(namespace)
                .withName(resourceName)
                .waitUntilCondition(
                        extension -> extension != null && extension.getStatus() != null,
                        5,
                        TimeUnit.SECONDS
                );
    }

    private @Nullable String getNamespace() {
        if (withoutNamespace) {
            return null;
        }

        if (withNamespace != null) {
            return withNamespace;
        }

        withNamespace = kubernetesClient.getNamespace();

        return withNamespace;
    }

    private String getResourceName() {
        if (withResourceName != null) {
            return withResourceName;
        }

        withResourceName = randomKubernetesNameSuffix("test-extension");

        return withResourceName;
    }

    private String getClusterConnectionName() {
        if (withClusterConnectionName != null) {
            return withClusterConnectionName;
        }

        var clusterConnection = given.one()
                .clusterConnection()
                .withName("%s-conn".formatted(getResourceName()))
                .returnFirst();

        withClusterConnectionNamespace = clusterConnection.getMetadata().getNamespace();

        return clusterConnection.getMetadata().getName();
    }

    private String getDatabase() {
        if (withDatabase != null) {
            return withDatabase;
        }

        var item = given.one()
                .database()
                .withClusterConnectionName(getClusterConnectionName())
                .withClusterConnectionNamespace(withClusterConnectionNamespace)
                .withReclaimPolicy(DELETE)
                .returnFirst();

        withDatabase = item.getSpec().getName();

        return withDatabase;
    }
}
