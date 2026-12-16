package it.aboutbits.postgresql.crd.extension;

import io.fabric8.kubernetes.client.KubernetesClient;
import io.javaoperatorsdk.operator.api.reconciler.Cleaner;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.DeleteControl;
import io.javaoperatorsdk.operator.api.reconciler.Reconciler;
import io.javaoperatorsdk.operator.api.reconciler.UpdateControl;
import it.aboutbits.postgresql.core.BaseReconciler;
import it.aboutbits.postgresql.core.CRPhase;
import it.aboutbits.postgresql.core.PostgreSQLContextFactory;
import it.aboutbits.postgresql.core.ReclaimPolicy;
import it.aboutbits.postgresql.crd.extension.ExtensionService.InstalledExtension;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jooq.DSLContext;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.io.Serial;
import java.time.Duration;
import java.util.Objects;

import static it.aboutbits.postgresql.core.SQLUtil.SQL_STATE_DATABASE_DOES_NOT_EXIST;
import static it.aboutbits.postgresql.core.SQLUtil.SQL_STATE_DEPENDENT_OBJECTS_STILL_EXIST;
import static it.aboutbits.postgresql.core.SQLUtil.SQL_STATE_DUPLICATE_FUNCTION;
import static it.aboutbits.postgresql.core.SQLUtil.SQL_STATE_DUPLICATE_OBJECT;
import static it.aboutbits.postgresql.core.SQLUtil.SQL_STATE_FEATURE_NOT_SUPPORTED;
import static it.aboutbits.postgresql.core.SQLUtil.SQL_STATE_INSUFFICIENT_PRIVILEGE;
import static it.aboutbits.postgresql.core.SQLUtil.SQL_STATE_INVALID_SCHEMA_NAME;
import static it.aboutbits.postgresql.core.SQLUtil.hasSqlState;

@Slf4j
@RequiredArgsConstructor
@NullMarked
public class ExtensionReconciler
        extends BaseReconciler<Extension, ExtensionStatus>
        implements Reconciler<Extension>, Cleaner<Extension> {
    private final ExtensionService extensionService;

    private final KubernetesClient kubernetesClient;
    private final PostgreSQLContextFactory contextFactory;

    @Override
    public UpdateControl<Extension> reconcile(
            Extension resource,
            Context<Extension> context
    ) {
        var spec = resource.getSpec();
        var status = initializeStatus(resource);

        var namespace = resource.getMetadata().getNamespace();
        var name = resource.getMetadata().getName();

        log.info(
                "Reconciling Extension [resource={}/{}, status.phase={}]",
                namespace,
                name,
                status.getPhase()
        );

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

        InstalledExtension reconciledExtension;

        try (var dsl = contextFactory.getDSLContext(clusterConnection, database)) {
            reconciledExtension = dsl.transactionResult(
                    cfg -> reconcileInTransaction(
                            cfg.dsl(),
                            resource,
                            status
                    )
            );
        } catch (ExtensionNotReconcilableException e) {
            return userError(resource, status, e.getMessage());
        } catch (RuntimeException e) {
            if (hasSqlState(e, SQL_STATE_DATABASE_DOES_NOT_EXIST)) {
                // Without the database, no extension is installed
                setInstalledState(status, null, null);

                // Often only a matter of order, but also a typo: the next retry shows which one
                return userError(resource, status, "The database does not exist [database=%s, resource=%s/%s]".formatted(
                        database,
                        namespace,
                        name
                ));
            }

            if (isUserError(e)) {
                // PostgreSQL's text names the cause, for example a missing privilege or an object with the same name
                return userError(resource, status, "%s [resource=%s/%s]".formatted(
                        e.getMessage(),
                        namespace,
                        name
                ));
            }

            return handleError(
                    resource,
                    status,
                    e
            );
        }

        var installedVersion = reconciledExtension.version();
        // The first read of the transaction wrote the default version of the server
        var defaultVersion = status.getDefaultVersion();

        setInstalledState(status, reconciledExtension, defaultVersion);

        String message = null;

        // Without a version in the spec, the extension keeps its installed version, so only show the other one
        if (spec.getVersion() == null && defaultVersion != null && !defaultVersion.equals(installedVersion)) {
            message = "The default version differs from the installed version. Set spec.version, or update the extension by hand if it needs a new session for the update [defaultVersion=%s, installedVersion=%s, resource=%s/%s]".formatted(
                    defaultVersion,
                    installedVersion,
                    namespace,
                    name
            );
        }

        status.updatePhase(CRPhase.READY)
                .setMessage(message);

        return UpdateControl.patchStatus(resource);
    }

    @Override
    public DeleteControl cleanup(
            Extension resource,
            Context<Extension> context
    ) {
        var spec = resource.getSpec();
        var status = initializeStatus(resource);

        var namespace = resource.getMetadata().getNamespace();
        var name = resource.getMetadata().getName();

        log.info(
                "{}ing Extension [resource={}/{}, spec.name={}, status.phase={}]",
                spec.getReclaimPolicy().toValue(),
                namespace,
                name,
                spec.getName(),
                status.getPhase()
        );

        if (status.getPhase() != CRPhase.DELETING) {
            status.updatePhase(CRPhase.DELETING);

            if (spec.getReclaimPolicy() == ReclaimPolicy.DELETE) {
                status.setMessage("Extension deletion in progress");
            }

            context.getClient().resource(resource).patchStatus();

            return DeleteControl.noFinalizerRemoval()
                    .rescheduleAfter(Duration.ofMillis(100));
        }

        if (spec.getReclaimPolicy() == ReclaimPolicy.RETAIN) {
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
            extensionService.dropExtension(dsl, spec);

            return DeleteControl.defaultDelete();
        } catch (RuntimeException e) {
            if (hasSqlState(e, SQL_STATE_DATABASE_DOES_NOT_EXIST)) {
                // The extension was dropped together with its database, so there is nothing left to drop
                log.info(
                        "The database of the Extension no longer exists, so there is nothing to drop [resource={}/{}, spec.database={}]",
                        namespace,
                        name,
                        database
                );

                return DeleteControl.defaultDelete();
            }

            var dependentObjects = hasSqlState(e, SQL_STATE_DEPENDENT_OBJECTS_STILL_EXIST);

            if (dependentObjects || hasSqlState(e, SQL_STATE_INSUFFICIENT_PRIVILEGE)) {
                // An error that the user must fix, not a failure of the operator, so no stack trace
                log.warn(
                        "Failed to delete Extension [resource={}/{}, spec.name={}, status.phase={}, message={}]",
                        namespace,
                        name,
                        spec.getName(),
                        status.getPhase(),
                        e.getMessage()
                );

                var fix = dependentObjects
                        ? "Set spec.dropCascade to true to also drop the dependent objects"
                        : "Give the ClusterConnection user the privilege, for example the ownership of the extension";

                status.setMessage("Deletion failed: %s%n%s, or set spec.reclaimPolicy to Retain to delete only the Extension resource and keep the extension.".formatted(
                        e.getMessage(),
                        fix
                ));
            } else {
                log.error(
                        "Failed to delete Extension [resource=%s/%s, spec.name=%s, status.phase=%s]".formatted(
                                namespace,
                                name,
                                spec.getName(),
                                status.getPhase()
                        ),
                        e
                );

                status.setMessage("Deletion failed: %s".formatted(e.getMessage()));
            }

            context.getClient().resource(resource).patchStatus();

            return DeleteControl.noFinalizerRemoval()
                    .rescheduleAfter(Duration.ofSeconds(60));
        }
    }

    /// An error that the user must fix, not a failure of the operator, so a warning without a stack trace, and a retry.
    private UpdateControl<Extension> userError(
            Extension resource,
            ExtensionStatus status,
            String message
    ) {
        setErrorPhase(resource, status, message);

        return UpdateControl.patchStatus(resource)
                .rescheduleAfter(Duration.ofSeconds(60));
    }

    private static void setInstalledState(
            ExtensionStatus status,
            @Nullable InstalledExtension extension,
            @Nullable String defaultVersion
    ) {
        status.setSchema(extension == null ? null : extension.schema())
                .setInstalledVersion(extension == null ? null : extension.version())
                .setDefaultVersion(defaultVersion);
    }

    /// Whether PostgreSQL refused the statement for a cause that the user must fix: a missing privilege, a statement
    /// that the extension does not support here (such as an update that TimescaleDB allows only as the first statement
    /// of a session), no schema to create in, or an object of the same name in the target schema.
    private static boolean isUserError(RuntimeException e) {
        return hasSqlState(e, SQL_STATE_INSUFFICIENT_PRIVILEGE)
                || hasSqlState(e, SQL_STATE_FEATURE_NOT_SUPPORTED)
                || hasSqlState(e, SQL_STATE_INVALID_SCHEMA_NAME)
                || hasSqlState(e, SQL_STATE_DUPLICATE_OBJECT)
                || hasSqlState(e, SQL_STATE_DUPLICATE_FUNCTION);
    }

    @Override
    protected ExtensionStatus newStatus() {
        return new ExtensionStatus();
    }

    /// Creates or changes the extension, and returns it as it is at the end of the transaction. Before any DDL, the
    /// status gets the state that the first reads found, so that an error does not show the state of an earlier pass.
    private InstalledExtension reconcileInTransaction(
            DSLContext tx,
            Extension resource,
            ExtensionStatus status
    ) {
        var namespace = resource.getMetadata().getNamespace();
        var name = resource.getMetadata().getName();

        var spec = resource.getSpec();
        var extensionName = spec.getName();

        var availableExtension = extensionService.fetchAvailableExtension(tx, extensionName);
        var installedExtension = extensionService.fetchInstalledExtension(tx, extensionName);
        var defaultVersion = availableExtension
                .map(ExtensionService.AvailableExtension::defaultVersion)
                .orElse(null);

        if (installedExtension.isPresent() && status.getInstalledVersion() == null) {
            log.info(
                    "Adopting Extension [resource={}/{}, schema={}, version={}]",
                    namespace,
                    name,
                    installedExtension.get().schema(),
                    installedExtension.get().version()
            );
        }

        setInstalledState(status, installedExtension.orElse(null), defaultVersion);

        // An installed extension can stay installed after the server lost its package, so only a create needs it
        if (installedExtension.isEmpty()) {
            if (availableExtension.isEmpty()) {
                throw new ExtensionNotReconcilableException("The extension is not available on the server. Install its package on the PostgreSQL server [extension=%s, resource=%s/%s]".formatted(
                        extensionName,
                        namespace,
                        name
                ));
            }

            createExtension(
                    tx,
                    resource,
                    availableExtension.get().defaultVersion()
            );
        } else {
            updateExtension(
                    tx,
                    resource,
                    installedExtension.get()
            );
        }

        // The same transaction created or read the extension
        var reconciledExtension = extensionService.fetchInstalledExtension(tx, extensionName)
                .orElseThrow();
        var expectedSchema = spec.getSchema();

        // With CASCADE, PostgreSQL ignores the schema for an extension whose control file fixes one, without an error
        if (expectedSchema != null && !expectedSchema.equals(reconciledExtension.schema())) {
            throw new ExtensionNotReconcilableException("The control file of the extension fixes its schema. Remove spec.schema or set it to the fixed schema [extension=%s, schema=%s, fixedSchema=%s, resource=%s/%s]".formatted(
                    extensionName,
                    expectedSchema,
                    reconciledExtension.schema(),
                    namespace,
                    name
            ));
        }

        return reconciledExtension;
    }

    private void createExtension(
            DSLContext tx,
            Extension resource,
            @Nullable String defaultVersion
    ) {
        var namespace = resource.getMetadata().getNamespace();
        var name = resource.getMetadata().getName();

        var spec = resource.getSpec();
        var specVersion = spec.getVersion();
        var version = specVersion != null ? specVersion : defaultVersion;

        // Without a version, PostgreSQL itself reports that the control file has no default version
        if (version != null) {
            var availableVersion = assertVersionAvailable(tx, resource, version);

            if (!spec.isCreateCascade()) {
                assertRequiredExtensionsInstalled(
                        tx,
                        resource,
                        availableVersion,
                        "Create an Extension resource for each of them, or set spec.createCascade to true"
                );
            }
        }

        log.info(
                "Creating Extension [resource={}/{}]",
                namespace,
                name
        );

        extensionService.createExtension(tx, spec);
    }

    /// Moves the extension before it updates the version, as the installed version decides whether the extension can
    /// move. A new version can make an extension not relocatable, for example PostGIS 2.3 and TimescaleDB 0.5 did.
    private void updateExtension(
            DSLContext tx,
            Extension resource,
            InstalledExtension installedExtension
    ) {
        var spec = resource.getSpec();
        var expectedSchema = spec.getSchema();

        // Without a schema in the spec, the extension keeps its current schema
        if (expectedSchema != null && !expectedSchema.equals(installedExtension.schema())) {
            changeSchema(tx, resource, installedExtension, expectedSchema);
        }

        // The move does not change the version, which is all that the update reads
        updateVersion(tx, resource, installedExtension);
    }

    /// Updates the extension to the version of the spec.
    private void updateVersion(
            DSLContext tx,
            Extension resource,
            InstalledExtension installedExtension
    ) {
        var namespace = resource.getMetadata().getNamespace();
        var name = resource.getMetadata().getName();

        var spec = resource.getSpec();
        var extensionName = spec.getName();
        var expectedVersion = spec.getVersion();

        // Without a version in the spec, the extension keeps its installed version
        if (expectedVersion == null || expectedVersion.equals(installedExtension.version())) {
            return;
        }

        var availableVersion = assertVersionAvailable(tx, resource, expectedVersion);

        if (!extensionService.hasUpdatePath(tx, extensionName, installedExtension.version(), expectedVersion)) {
            throw new ExtensionNotReconcilableException("The extension has no update path between the versions on the server. PostgreSQL can update an extension only along the update scripts of its package [extension=%s, installedVersion=%s, version=%s, resource=%s/%s]".formatted(
                    extensionName,
                    installedExtension.version(),
                    expectedVersion,
                    namespace,
                    name
            ));
        }

        // ALTER EXTENSION ... UPDATE has no CASCADE, so a new required extension must be installed first
        assertRequiredExtensionsInstalled(
                tx,
                resource,
                availableVersion,
                "Create an Extension resource for each of them before the update"
        );

        log.info(
                "Updating Extension version [resource={}/{}, previousVersion={}, newVersion={}]",
                namespace,
                name,
                installedExtension.version(),
                expectedVersion
        );

        extensionService.updateExtension(tx, spec, expectedVersion);
    }

    private void changeSchema(
            DSLContext tx,
            Extension resource,
            InstalledExtension currentExtension,
            String expectedSchema
    ) {
        var namespace = resource.getMetadata().getNamespace();
        var name = resource.getMetadata().getName();

        var spec = resource.getSpec();
        var extensionName = spec.getName();

        if (!currentExtension.relocatable()) {
            throw new ExtensionNotReconcilableException("The extension cannot move to the new schema, as its control file does not allow a move. Remove spec.schema or set it to the current schema. A drop and a new create can move it only when its control file does not fix the schema [extension=%s, schema=%s, newSchema=%s, resource=%s/%s]".formatted(
                    extensionName,
                    currentExtension.schema(),
                    expectedSchema,
                    namespace,
                    name
            ));
        }

        log.info(
                "Changing Extension schema [resource={}/{}, previousSchema={}, newSchema={}]",
                namespace,
                name,
                currentExtension.schema(),
                expectedSchema
        );

        extensionService.changeExtensionSchema(tx, spec, expectedSchema);
    }

    private void assertRequiredExtensionsInstalled(
            DSLContext tx,
            Extension resource,
            ExtensionService.AvailableVersion availableVersion,
            String fix
    ) {
        var notInstalledExtensions = extensionService.findNotInstalledExtensions(
                tx,
                availableVersion.requires()
        );

        if (notInstalledExtensions.isEmpty()) {
            return;
        }

        throw new ExtensionNotReconcilableException("The extension requires the listed extensions, which are not installed. %s [extension=%s, resource=%s/%s]%n  • %s".formatted(
                fix,
                resource.getSpec().getName(),
                resource.getMetadata().getNamespace(),
                resource.getMetadata().getName(),
                String.join("\n  • ", notInstalledExtensions)
        ));
    }

    private ExtensionService.AvailableVersion assertVersionAvailable(
            DSLContext tx,
            Extension resource,
            String version
    ) {
        var extensionName = resource.getSpec().getName();

        return extensionService.fetchAvailableVersion(tx, extensionName, version)
                .orElseThrow(() -> new ExtensionNotReconcilableException("The version is not available on the server [extension=%s, version=%s, availableVersions=%s, resource=%s/%s]".formatted(
                        extensionName,
                        version,
                        String.join(", ", extensionService.fetchAvailableVersions(tx, extensionName)),
                        resource.getMetadata().getNamespace(),
                        resource.getMetadata().getName()
                )));
    }

    /// An error that the user must fix, so that the transaction rolls back all statements of this pass, and the
    /// resource goes to the error status.
    private static final class ExtensionNotReconcilableException extends IllegalStateException {
        @Serial
        private static final long serialVersionUID = 1L;

        private ExtensionNotReconcilableException(String message) {
            super(message);
        }

        /// The message of the constructor, never `null`.
        @Override
        public String getMessage() {
            return Objects.requireNonNull(super.getMessage());
        }
    }
}
