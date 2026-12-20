package it.aboutbits.postgresql.crd.role;

import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.javaoperatorsdk.operator.api.config.informer.InformerEventSourceConfiguration;
import io.javaoperatorsdk.operator.api.reconciler.Cleaner;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.DeleteControl;
import io.javaoperatorsdk.operator.api.reconciler.EventSourceContext;
import io.javaoperatorsdk.operator.api.reconciler.Reconciler;
import io.javaoperatorsdk.operator.api.reconciler.UpdateControl;
import io.javaoperatorsdk.operator.processing.event.ResourceID;
import io.javaoperatorsdk.operator.processing.event.source.EventSource;
import io.javaoperatorsdk.operator.processing.event.source.SecondaryToPrimaryMapper;
import io.javaoperatorsdk.operator.processing.event.source.informer.InformerEventSource;
import io.quarkiverse.operatorsdk.annotations.AdditionalRBACRules;
import io.quarkiverse.operatorsdk.annotations.RBACRule;
import it.aboutbits.postgresql.core.BaseReconciler;
import it.aboutbits.postgresql.core.CRPhase;
import it.aboutbits.postgresql.core.KubernetesService;
import it.aboutbits.postgresql.core.PasswordFingerprintService;
import it.aboutbits.postgresql.core.PostgreSQLAuthenticationService;
import it.aboutbits.postgresql.core.PostgreSQLContextFactory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jooq.CloseableDSLContext;
import org.jooq.DSLContext;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import static it.aboutbits.postgresql.core.SQLUtil.SQL_STATE_DEPENDENT_OBJECTS_STILL_EXIST;
import static it.aboutbits.postgresql.core.SQLUtil.SQL_STATE_INSUFFICIENT_PRIVILEGE;
import static it.aboutbits.postgresql.core.SQLUtil.hasSqlState;

@Slf4j
@AdditionalRBACRules({
        @RBACRule(
                apiGroups = {""},
                resources = {"secrets"},
                // `create` for the password fingerprint key Secret is granted by a namespaced Role in the operator
                // namespace, see `quarkus.kubernetes.rbac` in application.yml. It does not belong in this ClusterRole.
                verbs = {"get", "list", "watch"}
        )
})
@RequiredArgsConstructor
@NullMarked
public class RoleReconciler
        extends BaseReconciler<Role, RoleStatus>
        implements Reconciler<Role>, Cleaner<Role> {
    private final RoleService roleService;
    private final KubernetesService kubernetesService;
    private final PostgreSQLAuthenticationService postgreSQLAuthenticationService;
    private final PasswordFingerprintService passwordFingerprintService;

    private final KubernetesClient kubernetesClient;
    private final PostgreSQLContextFactory contextFactory;

    @Override
    public UpdateControl<Role> reconcile(
            Role resource,
            Context<Role> context
    ) {
        var spec = resource.getSpec();
        var status = initializeStatus(resource);

        var namespace = resource.getMetadata().getNamespace();
        var name = resource.getMetadata().getName();

        log.info(
                "Reconciling Role [resource={}/{}, status.phase={}]",
                namespace,
                name,
                status.getPhase()
        );

        var clusterRef = spec.getClusterRef();
        var expectedFlags = spec.getFlags();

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

        var clusterConnection = clusterConnectionOptional.get();

        // We need to case-insensitive sort the roles, as PostgreSQL will lowercase anything without quotes
        expectedFlags.getRole().sort(String.CASE_INSENSITIVE_ORDER);
        expectedFlags.getInRole().sort(String.CASE_INSENSITIVE_ORDER);

        var passwordSecretRef = spec.getPasswordSecretRef();

        UpdateControl<Role> updateControl;

        try (var dsl = contextFactory.getDSLContext(clusterConnection)) {
            // Read the Secret inside the try block, so that a missing or invalid Secret sets the phase to ERROR
            var password = passwordSecretRef != null
                    ? kubernetesService.getSecretRefCredentials(
                    kubernetesClient,
                    passwordSecretRef,
                    namespace
            ).password()
                    : null;
            var passwordEncryption = spec.getPasswordEncryption();

            // The password hash in pg_authid is readable by superusers only.
            // Managed PostgreSQL services of cloud providers do not grant that,
            // so the operator tracks a keyed fingerprint of the applied password in the status.
            var expectedFingerprint = password != null
                    ? passwordFingerprintService.fingerprint(password, passwordEncryption)
                    : null;
            var serverPassword = password != null
                    ? postgreSQLAuthenticationService.toServerPassword(password, passwordEncryption)
                    : null;

            // Run everything in a single transaction
            updateControl = dsl.transactionResult(
                    cfg -> reconcileInTransaction(
                            cfg.dsl(),
                            resource,
                            status,
                            expectedFingerprint,
                            serverPassword
                    )
            );

            // Record the fingerprint only after the commit. A failed commit must not leave
            // the fingerprint of a password that PostgreSQL never stored.
            status.setPasswordFingerprint(expectedFingerprint);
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
            Role resource,
            Context<Role> context
    ) {
        var spec = resource.getSpec();
        var status = initializeStatus(resource);

        var namespace = resource.getMetadata().getNamespace();
        var name = resource.getMetadata().getName();

        log.info(
                "Deleting Role [resource={}/{}, spec.name={}, status.phase={}]",
                namespace,
                name,
                spec.getName(),
                status.getPhase()
        );

        if (status.getPhase() != CRPhase.DELETING) {
            status.updatePhase(CRPhase.DELETING)
                    .setMessage("Role deletion in progress");

            context.getClient().resource(resource).patchStatus();

            return DeleteControl.noFinalizerRemoval()
                    .rescheduleAfter(Duration.ofMillis(100));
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

        var clusterConnection = clusterConnectionOptional.get();

        CloseableDSLContext dsl;

        try {
            dsl = contextFactory.getDSLContext(clusterConnection);
        } catch (RuntimeException e) {
            // A refused connection is no refusal of DROP ROLE, also with SQLSTATE 42501, so it gets no hint
            return deletionFailed(resource, status, context, e);
        }

        RuntimeException dropError = null;

        try (dsl) {
            try {
                roleService.dropRole(dsl, spec);
            } catch (RuntimeException e) {
                // Kept for after the close, so that only an error of DROP ROLE gets a hint
                dropError = e;
            }
        } catch (RuntimeException e) {
            // An error of the close is the error only when DROP ROLE succeeded
            if (dropError == null) {
                return deletionFailed(resource, status, context, e);
            }

            dropError.addSuppressed(e);
        }

        if (dropError == null) {
            return DeleteControl.defaultDelete();
        }

        var dependentObjects = hasSqlState(dropError, SQL_STATE_DEPENDENT_OBJECTS_STILL_EXIST);

        if (!dependentObjects && !hasSqlState(dropError, SQL_STATE_INSUFFICIENT_PRIVILEGE)) {
            return deletionFailed(resource, status, context, dropError);
        }

        // An error that the user must fix, not a failure of the operator, so no stack trace
        log.warn(
                "Failed to delete Role [resource={}/{}, spec.name={}, status.phase={}, message={}]",
                namespace,
                name,
                spec.getName(),
                status.getPhase(),
                dropError.getMessage()
        );

        // For dependent objects, PostgreSQL's text lists them in the connected database, and only their number for each other database
        var fix = dependentObjects
                ? "The role still owns objects or holds privileges. In each database, reassign every object you want to keep (for example with REASSIGN OWNED BY or ALTER ... OWNER TO) and revoke its privileges with REVOKE; only run DROP OWNED BY after reassigning, because it permanently drops all objects still owned by the role in the current database. The delete finishes at a later retry, once nothing else blocks it."
                : "The ClusterConnection user may not drop the role. A non-superuser needs CREATEROLE (and on PostgreSQL 16 and later, ADMIN OPTION on the role); only a superuser can drop a superuser role.";

        status.setMessage("Deletion failed: %s%n%s".formatted(
                dropError.getMessage(),
                fix
        ));

        context.getClient().resource(resource).patchStatus();

        return DeleteControl.noFinalizerRemoval()
                .rescheduleAfter(Duration.ofSeconds(60));
    }

    /// Logs the failed delete with its stack trace, writes the error to the status, and keeps the finalizer, so that
    /// the delete is tried again after 60 seconds.
    private static DeleteControl deletionFailed(
            Role resource,
            RoleStatus status,
            Context<Role> context,
            RuntimeException e
    ) {
        log.error(
                "Failed to delete Role [resource=%s/%s, spec.name=%s, status.phase=%s]".formatted(
                        resource.getMetadata().getNamespace(),
                        resource.getMetadata().getName(),
                        resource.getSpec().getName(),
                        status.getPhase()
                ),
                e
        );

        status.setMessage("Deletion failed: %s".formatted(e.getMessage()));

        context.getClient().resource(resource).patchStatus();

        return DeleteControl.noFinalizerRemoval()
                .rescheduleAfter(Duration.ofSeconds(60));
    }

    /// Watches for [Secret] changes to trigger reconciliation for dependent [Role] resources.
    @Override
    public List<EventSource<?, Role>> prepareEventSources(EventSourceContext<Role> context) {
        // 1. Define the Mapper
        // We define how to find the Primary Resource (Role) when a Secret changes
        // Filter Roles that reference this specific Secret
        SecondaryToPrimaryMapper<Secret> secretToRoleMapper = (Secret secret) -> context.getPrimaryCache()
                .list()
                .filter(role -> isReferencedBy(role, secret))
                .map(ResourceID::fromResource)
                .collect(Collectors.toSet());

        // 2. Build the Event Source Configuration which binds the InformerConfig + Mapper
        var eventSourceConfig = InformerEventSourceConfiguration.from(Secret.class, Role.class)
                .withSecondaryToPrimaryMapper(secretToRoleMapper)
                // or .withWatchAllNamespaces() if we want to have the secret in another namespace than the Role CR instance
                .withNamespacesInheritedFromController()
                .build();

        // 3. Create the Event Source
        // This will watch for Secret changes and run the mapper
        var secretEventSource = new InformerEventSource<>(
                eventSourceConfig,
                context
        );

        return List.of(secretEventSource);
    }

    @Override
    protected RoleStatus newStatus() {
        return new RoleStatus();
    }

    /// @param expectedFingerprint the fingerprint of the Secret password, or `null` for a `NOLOGIN` role;
    ///                            compared against the fingerprint in the status, and never written here
    /// @param serverPassword      the password literal to send to PostgreSQL, or `null` for a `NOLOGIN` role
    private UpdateControl<Role> reconcileInTransaction(
            DSLContext tx,
            Role resource,
            RoleStatus status,
            @Nullable String expectedFingerprint,
            @Nullable String serverPassword
    ) {
        var namespace = resource.getMetadata().getNamespace();
        var name = resource.getMetadata().getName();

        var spec = resource.getSpec();
        var expectedFlags = spec.getFlags();

        var loginExpected = serverPassword != null;

        // Create and return the role if it doesn't exist yet
        if (!roleService.roleExists(tx, spec)) {
            log.info(
                    "Creating Role [resource={}/{}]",
                    namespace,
                    name
            );

            roleService.createRole(
                    tx,
                    spec,
                    serverPassword
            );

            status.updatePhase(CRPhase.READY)
                    .setMessage(null);

            return UpdateControl.patchStatus(resource);
        }

        var currentCanLogin = roleService.roleCanLogin(tx, spec);
        var roleLoginMatches = loginExpected == currentCanLogin;
        var currentFlags = roleService.fetchCurrentFlags(tx, spec);
        var flagsMatch = expectedFlags.equals(currentFlags);
        var commentMatches = roleService.roleCommentMatches(tx, spec);
        var passwordMatches = Objects.equals(expectedFingerprint, status.getPasswordFingerprint());

        if (roleLoginMatches && passwordMatches && flagsMatch && commentMatches) {
            log.info(
                    "Role up-to-date [resource={}/{}]",
                    namespace,
                    name
            );

            status.updatePhase(CRPhase.READY)
                    .setMessage(null);

            return UpdateControl.patchStatus(resource);
        }

        var changePassword = loginExpected && !passwordMatches;

        log.info(
                "Updating Role [resource={}/{}]",
                namespace,
                name
        );

        if (!roleLoginMatches || changePassword || !flagsMatch) {
            roleService.alterRole(
                    tx,
                    spec,
                    currentFlags,
                    currentCanLogin,
                    changePassword,
                    serverPassword
            );
        }

        if (!flagsMatch) {
            log.info(
                    "Updating Role membership [resource={}/{}]",
                    namespace,
                    name
            );

            roleService.reconcileRoleMembership(
                    tx,
                    spec,
                    expectedFlags,
                    currentFlags
            );
        }

        if (!commentMatches) {
            roleService.updateComment(
                    tx,
                    spec
            );
        }

        status.updatePhase(CRPhase.READY)
                .setMessage(null);

        return UpdateControl.patchStatus(resource);
    }

    /// Checks if the given [Role]'s [RoleSpec#getPasswordSecretRef()] points to the changed [Secret].
    private boolean isReferencedBy(
            Role role,
            Secret secret
    ) {
        var ref = role.getSpec().getPasswordSecretRef();

        if (ref == null) {
            return false;
        }

        var refName = ref.getName();
        var refNamespace = getResourceNamespaceOrOwn(role, ref.getNamespace());

        return refName.equals(secret.getMetadata().getName())
                && refNamespace.equals(secret.getMetadata().getNamespace());
    }
}
