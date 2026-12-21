package it.aboutbits.postgresql._support.testdata.base;

import static org.awaitility.Awaitility.await;

import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.Resource;
import io.fabric8.kubernetes.client.dsl.base.PatchContext;
import io.fabric8.kubernetes.client.dsl.base.PatchType;
import it.aboutbits.postgresql.crd.clusterconnection.ClusterConnection;
import it.aboutbits.postgresql.crd.database.Database;
import it.aboutbits.postgresql.crd.defaultprivilege.DefaultPrivilege;
import it.aboutbits.postgresql.crd.extension.Extension;
import it.aboutbits.postgresql.crd.grant.Grant;
import it.aboutbits.postgresql.crd.role.Role;
import it.aboutbits.postgresql.crd.schema.Schema;
import java.net.HttpURLConnection;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.NullMarked;

@NullMarked
public final class TestUtil {
    public static void resetEnvironment(KubernetesClient kubernetesClient) {
        // Reverse Dependency Deletion
        deleteResource(kubernetesClient, DefaultPrivilege.class);
        deleteResource(kubernetesClient, Grant.class);
        deleteResource(kubernetesClient, Extension.class);
        deleteResource(kubernetesClient, Schema.class);
        deleteResource(kubernetesClient, Role.class);
        deleteResource(kubernetesClient, Database.class);
        deleteResource(kubernetesClient, ClusterConnection.class);
    }

    /// Deletes the [Database] resource and waits until it is gone; drops the PostgreSQL database only when its
    /// `reclaimPolicy` is `Delete`.
    public static void dropDatabase(KubernetesClient kubernetesClient, Database database) {
        var databaseResource = kubernetesClient
                .resources(Database.class)
                .inNamespace(database.getMetadata().getNamespace())
                .withName(database.getMetadata().getName());

        databaseResource.delete();

        await().atMost(Duration.ofSeconds(10))
                .pollInterval(Duration.ofMillis(100))
                .until(() -> databaseResource.get() == null);
    }

    public static void deleteResource(KubernetesClient kubernetesClient, Class<? extends HasMetadata> resourceClass) {
        // Async call to the Kubernetes API Server that triggers the Operator Controllers
        kubernetesClient.resources(resourceClass).delete();

        // Wait for the Operator Controller to finish the CR cleanup
        await().atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(100))
                .until(() -> kubernetesClient
                        .resources(resourceClass)
                        .list()
                        .getItems()
                        .isEmpty());
    }

    /// Deletes the resource and removes its finalizers, for a resource whose delete never finishes, for example in the
    /// cleanup after a failed assertion.
    public static <T extends HasMetadata> void deleteWithoutFinalizer(Resource<T> resource) {
        resource.delete();
        try {
            // A merge patch without a resource version, as the operator patches the status at the same time
            resource.patch(PatchContext.of(PatchType.JSON_MERGE), "{\"metadata\":{\"finalizers\":null}}");
        } catch (KubernetesClientException e) {
            // The delete already finished; a throw would hide the failed assertion of the test and skip its SQL cleanup
            if (e.getCode() != HttpURLConnection.HTTP_NOT_FOUND) {
                throw e;
            }
        }
        resource.waitUntilCondition(Objects::isNull, 5, TimeUnit.SECONDS);
    }

    private TestUtil() {}
}
