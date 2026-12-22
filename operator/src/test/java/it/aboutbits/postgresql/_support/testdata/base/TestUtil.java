package it.aboutbits.postgresql._support.testdata.base;

import static org.awaitility.Awaitility.await;

import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.Resource;
import io.fabric8.kubernetes.client.dsl.base.PatchContext;
import io.fabric8.kubernetes.client.dsl.base.PatchType;
import it.aboutbits.postgresql.core.CRPhase;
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
import org.awaitility.core.ConditionFactory;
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

    /// Points the [ClusterConnection] to a closed port, so that it goes to [CRPhase#ERROR], and every resource that
    /// references it waits as [CRPhase#PENDING] at its next reconcile. The `clusterRef` of a resource is immutable,
    /// so this is how a test makes the connection unavailable.
    public static void breakClusterConnection(KubernetesClient kubernetesClient, ClusterConnection clusterConnection) {
        setPortAndWait(kubernetesClient, clusterConnection, 1, CRPhase.ERROR);
    }

    /// Restores the port of a [ClusterConnection] that [#breakClusterConnection] changed, and waits until it is READY.
    public static void restoreClusterConnection(
            KubernetesClient kubernetesClient, ClusterConnection clusterConnection) {
        setPortAndWait(
                kubernetesClient, clusterConnection, clusterConnection.getSpec().getPort(), CRPhase.READY);
    }

    private static void setPortAndWait(
            KubernetesClient kubernetesClient, ClusterConnection clusterConnection, int port, CRPhase phase) {
        var resource = kubernetesClient
                .resources(ClusterConnection.class)
                .inNamespace(clusterConnection.getMetadata().getNamespace())
                .withName(clusterConnection.getMetadata().getName());

        resource.edit(c -> {
            c.getSpec().setPort(port);
            return c;
        });

        resource.waitUntilCondition(
                c -> c != null
                        && c.getStatus() != null
                        && c.getStatus().getPhase() == phase
                        && c.getStatus().getObservedGeneration()
                                == c.getMetadata().getGeneration(),
                10,
                TimeUnit.SECONDS);
    }

    /// Deletes the [Database] resource and waits until it is gone; drops the PostgreSQL database only when its
    /// `reclaimPolicy` is `Delete`.
    public static void dropDatabase(KubernetesClient kubernetesClient, Database database) {
        var databaseResource = kubernetesClient
                .resources(Database.class)
                .inNamespace(database.getMetadata().getNamespace())
                .withName(database.getMetadata().getName());

        databaseResource.delete();

        awaitAtMost(Duration.ofSeconds(10)).until(() -> databaseResource.get() == null);
    }

    /// Starts a wait for a condition that a test expects soon. It checks at once and then every 10 ms. By default,
    /// Awaitility waits one poll interval before the first check, which adds up over all tests.
    ///
    /// The `timeout` costs time only when a test fails, so keep it high enough for a slow CI runner.
    public static ConditionFactory awaitAtMost(Duration timeout) {
        return await().atMost(timeout).pollDelay(Duration.ZERO).pollInterval(Duration.ofMillis(10));
    }

    public static void deleteResource(KubernetesClient kubernetesClient, Class<? extends HasMetadata> resourceClass) {
        // Async call to the Kubernetes API Server that triggers the Operator Controllers
        kubernetesClient.resources(resourceClass).delete();

        // Wait for the Operator Controller to finish the CR cleanup.
        awaitAtMost(Duration.ofSeconds(5))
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
