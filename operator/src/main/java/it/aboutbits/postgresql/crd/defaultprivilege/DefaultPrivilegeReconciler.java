package it.aboutbits.postgresql.crd.defaultprivilege;

import io.fabric8.kubernetes.client.KubernetesClient;
import io.javaoperatorsdk.operator.api.reconciler.Cleaner;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.DeleteControl;
import io.javaoperatorsdk.operator.api.reconciler.Reconciler;
import io.javaoperatorsdk.operator.api.reconciler.UpdateControl;
import it.aboutbits.postgresql.core.BaseReconciler;
import it.aboutbits.postgresql.core.CRPhase;
import it.aboutbits.postgresql.core.CRStatus;
import it.aboutbits.postgresql.core.DatabaseDoesNotExistException;
import it.aboutbits.postgresql.core.PostgreSQLContextFactory;
import it.aboutbits.postgresql.core.Privilege;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jooq.DSLContext;
import org.jspecify.annotations.NullMarked;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static it.aboutbits.postgresql.core.SQLUtil.isPublicRole;

@Slf4j
@RequiredArgsConstructor
@NullMarked
public class DefaultPrivilegeReconciler
        extends BaseReconciler<DefaultPrivilege, CRStatus>
        implements Reconciler<DefaultPrivilege>, Cleaner<DefaultPrivilege> {
    private final DefaultPrivilegeService defaultPrivilegeService;

    private final KubernetesClient kubernetesClient;
    private final PostgreSQLContextFactory contextFactory;

    @Override
    public UpdateControl<DefaultPrivilege> reconcile(
            DefaultPrivilege resource,
            Context<DefaultPrivilege> context
    ) {
        var spec = resource.getSpec();
        var status = initializeStatus(resource);

        var namespace = resource.getMetadata().getNamespace();
        var name = resource.getMetadata().getName();

        log.info(
                "Reconciling DefaultPrivilege [resource={}/{}, status.phase={}]",
                namespace,
                name,
                status.getPhase()
        );

        var objectType = spec.getObjectType();
        var grantPrivileges = Set.copyOf(spec.getPrivileges());
        var allowedPrivilegesForObjectType = objectType.privilegesSet();

        if (!allowedPrivilegesForObjectType.containsAll(grantPrivileges)) {
            var invalid = new HashSet<>(grantPrivileges);

            invalid.removeAll(allowedPrivilegesForObjectType);

            setErrorPhase(
                    resource,
                    status,
                    "DefaultPrivilege contains invalid privileges for the specified objectType. [resource=%s/%s, objectType=%s, invalidPrivileges=%s, allowedPrivilegesForObjectType=%s]".formatted(
                            namespace,
                            name,
                            objectType,
                            invalid,
                            objectType.privileges()
                    )
            );

            return UpdateControl.patchStatus(resource);
        }

        // The default privileges of an owner on its own new objects are not managed by a DefaultPrivilege.
        // PostgreSQL stores them in the same row as the default privileges of the other roles.
        if (isOwnerItself(spec)) {
            status.updatePhase(CRPhase.READY)
                    .setMessage("The role is the owner, so the Operator does not manage its default privileges on its own new objects [resource=%s/%s]".formatted(
                            namespace,
                            name
                    ));

            return UpdateControl.patchStatus(resource);
        }

        var clusterRef = spec.getClusterRef();

        var clusterConnectionOptional = getReferencedClusterConnection(
                kubernetesClient,
                resource,
                clusterRef
        );

        if (clusterConnectionOptional.isEmpty()) {
            status.updatePhase(CRPhase.PENDING)
                    .setMessage("The specified ClusterConnection does not exist or is not ready yet [resource=%s/%s]".formatted(
                            getResourceNamespaceOrOwn(resource, clusterRef.getNamespace()),
                            clusterRef.getName()
                    ));

            return UpdateControl.patchStatus(resource)
                    .rescheduleAfter(Duration.ofSeconds(60));
        }

        var database = spec.getDatabase();
        var clusterConnection = clusterConnectionOptional.get();

        UpdateControl<DefaultPrivilege> updateControl;

        try (var dsl = contextFactory.getDSLContext(clusterConnection, database)) {
            // Run everything in a single transaction
            updateControl = dsl.transactionResult(
                    cfg -> reconcileInTransaction(
                            cfg.dsl(),
                            resource,
                            status
                    )
            );
        } catch (DatabaseDoesNotExistException _) {
            return handleUserError(
                    resource,
                    status,
                    databaseDoesNotExistMessage(resource, database)
            );
        } catch (RuntimeException e) {
            return handleError(
                    resource,
                    status,
                    e
            );
        }

        return updateControl;
    }

    @Override
    public DeleteControl cleanup(
            DefaultPrivilege resource,
            Context<DefaultPrivilege> context
    ) {
        var spec = resource.getSpec();
        var status = initializeStatus(resource);

        var namespace = resource.getMetadata().getNamespace();
        var name = resource.getMetadata().getName();

        log.info(
                "Deleting DefaultPrivilege [resource={}/{}, status.phase={}]",
                namespace,
                name,
                status.getPhase()
        );

        if (status.getPhase() != CRPhase.DELETING) {
            status.updatePhase(CRPhase.DELETING)
                    .setMessage("DefaultPrivilege deletion in progress");

            context.getClient().resource(resource).patchStatus();

            return DeleteControl.noFinalizerRemoval()
                    .rescheduleAfter(Duration.ofMillis(100));
        }

        // The owner's default privileges on its own new objects are not managed by a DefaultPrivilege, so the delete revokes none
        if (isOwnerItself(spec)) {
            return DeleteControl.defaultDelete();
        }

        var clusterRef = spec.getClusterRef();

        var clusterConnectionOptional = getReferencedClusterConnection(
                kubernetesClient,
                resource,
                clusterRef
        );

        if (clusterConnectionOptional.isEmpty()) {
            status.setMessage("The specified ClusterConnection no longer exists or is not ready yet [resource=%s/%s]".formatted(
                    getResourceNamespaceOrOwn(resource, clusterRef.getNamespace()),
                    clusterRef.getName()
            ));

            context.getClient().resource(resource).patchStatus();

            return DeleteControl.noFinalizerRemoval()
                    .rescheduleAfter(Duration.ofSeconds(60));
        }

        var database = spec.getDatabase();
        var clusterConnection = clusterConnectionOptional.get();

        try (var dsl = contextFactory.getDSLContext(clusterConnection, database)) {
            dsl.transaction(cfg -> {
                var tx = cfg.dsl();

                // A owner, role or schema that does not exist holds no privileges, so there is nothing to revoke
                if (!defaultPrivilegeService.ownerRoleAndSchemaExist(tx, spec)) {
                    return;
                }

                var privilegesToRevoke = revocableDefaultPrivileges(
                        spec,
                        defaultPrivilegeService.determineCurrentDefaultPrivileges(tx, spec)
                );

                if (!privilegesToRevoke.isEmpty()) {
                    defaultPrivilegeService.revoke(
                            tx,
                            spec,
                            privilegesToRevoke
                    );
                }
            });

            return DeleteControl.defaultDelete();
        } catch (DatabaseDoesNotExistException _) {
            warnDatabaseDoesNotExistOnDelete(resource, clusterConnection, database, "revoke of the default privileges");

            return DeleteControl.defaultDelete();
        } catch (RuntimeException e) {
            log.error(
                    "Failed to delete DefaultPrivilege [resource={}/{}, status.phase={}]",
                    namespace,
                    name,
                    status.getPhase(),
                    e
            );

            status.setMessage("Deletion failed: %s".formatted(e.getMessage()));

            context.getClient().resource(resource).patchStatus();

            return DeleteControl.noFinalizerRemoval()
                    .rescheduleAfter(Duration.ofSeconds(60));
        }
    }

    @Override
    protected CRStatus newStatus() {
        return new CRStatus();
    }

    @SuppressWarnings("java:S3776")
    private UpdateControl<DefaultPrivilege> reconcileInTransaction(
            DSLContext tx,
            DefaultPrivilege resource,
            CRStatus status
    ) {
        var spec = resource.getSpec();

        var namespace = resource.getMetadata().getNamespace();
        var name = resource.getMetadata().getName();

        var expectedPrivileges = Set.copyOf(spec.getPrivileges());

        int databaseMajorVersion = tx.connectionResult(connection ->
                connection.getMetaData().getDatabaseMajorVersion()
        );

        var unsupportedPrivileges = expectedPrivileges.stream()
                .filter(privilege -> privilege.minimumPostgresVersion() != null
                        && databaseMajorVersion < privilege.minimumPostgresVersion()
                )
                .collect(Collectors.toMap(
                        Function.identity(),
                        Privilege::minimumPostgresVersion
                ));

        if (!unsupportedPrivileges.isEmpty()) {
            setErrorPhase(
                    resource,
                    status,
                    "The following privileges require a newer PostgreSQL version (current: %d): %s [resource=%s/%s]".formatted(
                            databaseMajorVersion,
                            unsupportedPrivileges,
                            namespace,
                            name
                    )
            );

            return UpdateControl.patchStatus(resource);
        }

        var currentDefaultPrivileges = defaultPrivilegeService.determineCurrentDefaultPrivileges(tx, spec);

        // Calculate Revokes: Current - Expected
        var privilegesToRevoke = new HashSet<>(currentDefaultPrivileges);
        privilegesToRevoke.removeAll(expectedPrivileges);

        if (!privilegesToRevoke.isEmpty()) {
            defaultPrivilegeService.revoke(
                    tx,
                    spec,
                    privilegesToRevoke
            );
        }

        // Calculate Grants: Expected - Current
        var privilegesToGrant = new HashSet<>(expectedPrivileges);
        privilegesToGrant.removeAll(currentDefaultPrivileges);

        if (!privilegesToGrant.isEmpty()) {
            defaultPrivilegeService.grant(
                    tx,
                    spec,
                    privilegesToGrant
            );
        }

        if (privilegesToRevoke.isEmpty() && privilegesToGrant.isEmpty()) {
            log.info(
                    "DefaultPrivilege up-to-date [resource={}/{}]",
                    namespace,
                    name
            );
        } else {
            log.info(
                    "Updating DefaultPrivilege [resource={}/{}]",
                    namespace,
                    name
            );
        }

        status.updatePhase(CRPhase.READY)
                .setMessage(null);

        return UpdateControl.patchStatus(resource);
    }

    /// The default privileges that the delete revokes. For a global [DefaultPrivilege] for `public`, these are the
    /// current default privileges without the built-in ones of `PUBLIC`, which the delete never revokes. An entry of a
    /// schema has no built-in default privileges, so its delete revokes all of them.
    private static Set<Privilege> revocableDefaultPrivileges(
            DefaultPrivilegeSpec spec,
            Set<Privilege> currentPrivileges
    ) {
        if (spec.getSchema() != null || !isPublicRole(spec.getRole())) {
            return currentPrivileges;
        }

        var builtInPrivileges = spec.getObjectType().builtInPublicPrivileges();

        return currentPrivileges.stream()
                .filter(privilege -> !builtInPrivileges.contains(privilege))
                .collect(Collectors.toUnmodifiableSet());
    }

    private static boolean isOwnerItself(DefaultPrivilegeSpec spec) {
        return spec.getRole().equals(spec.getOwner());
    }
}
