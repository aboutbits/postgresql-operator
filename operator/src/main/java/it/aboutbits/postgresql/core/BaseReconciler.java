package it.aboutbits.postgresql.core;

import io.fabric8.kubernetes.client.CustomResource;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.javaoperatorsdk.operator.api.reconciler.UpdateControl;
import it.aboutbits.postgresql.crd.clusterconnection.ClusterConnection;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Optional;

@Slf4j
@NullMarked
public abstract class BaseReconciler<CR extends CustomResource<?, S> & Named, S extends CRStatus> {
    protected abstract S newStatus();

    public S initializeStatus(CR resource) {
        var status = resource.getStatus();

        //noinspection ConstantConditions
        if (status == null) {
            status = newStatus();
            resource.setStatus(status);
        }

        status.setName(resource.getName());
        status.setLastProbeTime(OffsetDateTime.now(ZoneOffset.UTC));
        status.setObservedGeneration(resource.getMetadata().getGeneration());

        return status;
    }

    public String getResourceNamespaceOrOwn(
            CR resource,
            @Nullable String resourceNamespace
    ) {
        if (resourceNamespace != null) {
            return resourceNamespace;
        }

        return resource.getMetadata().getNamespace();
    }

    /// Returns empty when the ClusterConnection does not exist, is not READY, or is READY for an older generation.
    /// Callers treat this as "not yet", not "broken", and try again after 60 seconds.
    public Optional<ClusterConnection> getReferencedClusterConnection(
            KubernetesClient kubernetesClient,
            CR resource,
            ResourceRef clusterRef
    ) {
        var connectionName = clusterRef.getName();
        var connectionNamespace = getResourceNamespaceOrOwn(resource, clusterRef.getNamespace());

        var clusterConnection = kubernetesClient.resources(ClusterConnection.class)
                .inNamespace(connectionNamespace)
                .withName(connectionName)
                .get();

        //noinspection ConstantConditions
        if (clusterConnection == null) {
            log.error(
                    "The specified ClusterConnection does not exist [resource={}/{}]",
                    connectionNamespace,
                    connectionName
            );

            return Optional.empty();
        }

        var status = clusterConnection.getStatus();

        // No status yet means the connection has not been probed yet.
        //noinspection ConstantConditions
        if (status == null) {
            log.warn(
                    "The specified ClusterConnection has not been probed yet [resource={}/{}]",
                    connectionNamespace,
                    connectionName
            );

            return Optional.empty();
        }

        var currentPhase = status.getPhase();
        var expectedPhase = CRPhase.READY;

        if (!Objects.equals(currentPhase, expectedPhase)) {
            log.warn(
                    "The specified ClusterConnection is not ready yet [resource={}/{}, status.phase={}]",
                    connectionNamespace,
                    connectionName,
                    currentPhase
            );

            return Optional.empty();
        }

        // READY of an older generation says nothing about the current spec.
        if (status.getObservedGeneration() != clusterConnection.getMetadata().getGeneration()) {
            log.warn(
                    "The specified ClusterConnection changed and has not been probed again yet [resource={}/{}, status.observedGeneration={}, metadata.generation={}]",
                    connectionNamespace,
                    connectionName,
                    status.getObservedGeneration(),
                    clusterConnection.getMetadata().getGeneration()
            );

            return Optional.empty();
        }

        return Optional.of(clusterConnection);
    }

    /// Sets the phase to [CRPhase#ERROR], and logs the message at warn without a stack trace, unlike [#handleError],
    /// for an error that the user must fix.
    public void setErrorPhase(
            CR resource,
            S status,
            String message
    ) {
        log.warn(
                "Failed to reconcile {} [resource={}/{}, message={}]",
                resource.getKind(),
                resource.getMetadata().getNamespace(),
                resource.getMetadata().getName(),
                message
        );

        status.updatePhase(CRPhase.ERROR)
                .setMessage(message);
    }

    public String databaseDoesNotExistMessage(
            CR resource,
            String database
    ) {
        return "The database does not exist [database=%s, resource=%s/%s]".formatted(
                database,
                resource.getMetadata().getNamespace(),
                resource.getMetadata().getName()
        );
    }

    /// A dropped database holds nothing, but a database that was renamed or moved to another server keeps what the
    /// skipped statement would remove, so the warning names the server of the [ClusterConnection].
    public void warnDatabaseDoesNotExistOnDelete(
            CR resource,
            ClusterConnection clusterConnection,
            String database,
            String skippedStatement
    ) {
        var clusterConnectionSpec = clusterConnection.getSpec();

        log.warn(
                "The database does not exist on the server of the ClusterConnection, so the delete of the {} finishes without the {} [resource={}/{}, spec.database={}, server={}:{}]",
                resource.getKind(),
                skippedStatement,
                resource.getMetadata().getNamespace(),
                resource.getMetadata().getName(),
                database,
                clusterConnectionSpec.getHost(),
                clusterConnectionSpec.getPort()
        );
    }

    public UpdateControl<CR> handleUserError(
            CR resource,
            S status,
            String message
    ) {
        setErrorPhase(resource, status, message);

        return UpdateControl.patchStatus(resource)
                .rescheduleAfter(Duration.ofSeconds(60));
    }

    public <E extends Exception> UpdateControl<CR> handleError(
            CR resource,
            S status,
            E exception
    ) {
        log.error(
                "Failed to reconcile {} [resource={}/{}]",
                resource.getKind(),
                resource.getMetadata().getNamespace(),
                resource.getMetadata().getName(),
                exception
        );

        status.updatePhase(CRPhase.ERROR)
                .setMessage(exception.getMessage());

        return UpdateControl.patchStatus(resource)
                .rescheduleAfter(Duration.ofSeconds(60));
    }
}
