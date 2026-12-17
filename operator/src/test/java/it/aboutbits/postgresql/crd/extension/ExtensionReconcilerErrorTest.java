package it.aboutbits.postgresql.crd.extension;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import it.aboutbits.postgresql._support.DatabaseReconcilerErrorTestBase;
import it.aboutbits.postgresql.core.CRPhase;
import it.aboutbits.postgresql.core.PostgreSQLContextFactory;
import it.aboutbits.postgresql.core.ReclaimPolicy;
import it.aboutbits.postgresql.crd.clusterconnection.ClusterConnection;
import org.jooq.CloseableDSLContext;
import org.jooq.TransactionalCallable;
import org.jooq.exception.DataAccessException;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@NullMarked
class ExtensionReconcilerErrorTest extends DatabaseReconcilerErrorTestBase<
        Extension,
        ExtensionStatus,
        ExtensionReconciler
        > {
    private static final String RESOURCE_NAME = "test-extension";

    @SuppressWarnings("NullAway.Init")
    private ExtensionService extensionService;

    @Test
    @DisplayName("When the database does not exist on reconcile, it should clear the installed state")
    void reconcile_whenDatabaseDoesNotExist_clearsInstalledState() {
        // given
        var extension = newReadyExtensionWithInstalledState();
        Context<Extension> context = mock();

        when(contextFactory.getDSLContext(ArgumentMatchers.any(ClusterConnection.class), ArgumentMatchers.eq(DATABASE)))
                .thenThrow(databaseDoesNotExistException());

        // when
        reconciler.reconcile(extension, context);

        // then
        assertThat(extension.getStatus().getSchema()).isNull();
        assertThat(extension.getStatus().getInstalledVersion()).isNull();
        assertThat(extension.getStatus().getDefaultVersion()).isNull();
    }

    @Test
    @DisplayName("When another connection error occurs on reconcile, it should keep the installed state")
    void reconcile_whenOtherConnectionErrorOccurs_keepsInstalledState() {
        // given
        var extension = newReadyExtensionWithInstalledState();
        Context<Extension> context = mock();

        when(contextFactory.getDSLContext(ArgumentMatchers.any(ClusterConnection.class), ArgumentMatchers.eq(DATABASE)))
                .thenThrow(authFailedException());

        // when
        reconciler.reconcile(extension, context);

        // then
        assertThat(extension.getStatus().getSchema()).isEqualTo("public");
        assertThat(extension.getStatus().getInstalledVersion()).isEqualTo("1.3");
        assertThat(extension.getStatus().getDefaultVersion()).isEqualTo("1.3");
    }

    @Test
    @DisplayName("When a statement throws SQLSTATE 3D000 on reconcile, it should keep the installed state")
    void reconcile_whenStatementThrows3D000_keepsInstalledState() {
        // given
        var extension = newReadyExtensionWithInstalledState();
        Context<Extension> context = mock();
        var dsl = mock(CloseableDSLContext.class);

        when(contextFactory.getDSLContext(ArgumentMatchers.any(ClusterConnection.class), ArgumentMatchers.eq(DATABASE)))
                .thenReturn(dsl);
        when(dsl.transactionResult(ArgumentMatchers.<TransactionalCallable<?>>any()))
                .thenThrow(statement3D000Exception());

        // when
        reconciler.reconcile(extension, context);

        // then
        assertThat(extension.getStatus().getSchema()).isEqualTo("public");
        assertThat(extension.getStatus().getInstalledVersion()).isEqualTo("1.3");
        assertThat(extension.getStatus().getDefaultVersion()).isEqualTo("1.3");
    }

    @Override
    protected ExtensionReconciler createReconciler(
            KubernetesClient kubernetesClient,
            PostgreSQLContextFactory contextFactory
    ) {
        extensionService = mock(ExtensionService.class);

        return new ExtensionReconciler(extensionService, kubernetesClient, contextFactory);
    }

    @Override
    protected void stubCleanupStatementFailure(
            CloseableDSLContext dsl,
            DataAccessException exception
    ) {
        doThrow(exception).when(extensionService).dropExtension(ArgumentMatchers.eq(dsl), ArgumentMatchers.any(ExtensionSpec.class));
    }

    @Override
    protected Extension newResource(CRPhase phase) {
        var spec = new ExtensionSpec();
        spec.setClusterRef(clusterRef());
        spec.setDatabase(DATABASE);
        spec.setName("pgcrypto");
        spec.setReclaimPolicy(ReclaimPolicy.DELETE);

        var status = new ExtensionStatus();
        status.updatePhase(phase);

        var extension = new Extension();
        extension.setMetadata(new ObjectMetaBuilder()
                .withName(RESOURCE_NAME)
                .withNamespace(NAMESPACE)
                .withGeneration(GENERATION)
                .build()
        );
        extension.setSpec(spec);
        extension.setStatus(status);

        return extension;
    }

    @Override
    protected String resourceName() {
        return RESOURCE_NAME;
    }

    private Extension newReadyExtensionWithInstalledState() {
        var extension = newResource(CRPhase.READY);
        extension.getStatus()
                .setSchema("public")
                .setInstalledVersion("1.3")
                .setDefaultVersion("1.3");

        return extension;
    }
}
