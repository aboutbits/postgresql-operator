package it.aboutbits.postgresql._support;

import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.client.CustomResource;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.dsl.NamespaceableResource;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.javaoperatorsdk.operator.api.reconciler.Cleaner;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.Reconciler;
import it.aboutbits.postgresql.core.BaseReconciler;
import it.aboutbits.postgresql.core.CRPhase;
import it.aboutbits.postgresql.core.CRStatus;
import it.aboutbits.postgresql.core.DatabaseDoesNotExistException;
import it.aboutbits.postgresql.core.Named;
import it.aboutbits.postgresql.core.PostgreSQLContextFactory;
import it.aboutbits.postgresql.core.ResourceRef;
import it.aboutbits.postgresql.crd.clusterconnection.ClusterConnection;
import it.aboutbits.postgresql.crd.clusterconnection.ClusterConnectionSpec;
import org.jooq.CloseableDSLContext;
import org.jooq.TransactionalCallable;
import org.jooq.exception.DataAccessException;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

import java.sql.SQLException;
import java.time.Duration;
import java.util.logging.Level;

import static it.aboutbits.postgresql.core.SQLUtil.SQL_STATE_DATABASE_DOES_NOT_EXIST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@EnableKubernetesMockClient(crud = true)
@NullMarked
public abstract class DatabaseReconcilerErrorTestBase<
        CR extends CustomResource<?, S> & Named,
        S extends CRStatus,
        R extends BaseReconciler<CR, S> & Reconciler<CR> & Cleaner<CR>
        > {
    protected static final String NAMESPACE = "test-namespace";
    protected static final String CONNECTION_NAME = "test-connection";
    protected static final String HOST = "db.internal";
    protected static final int PORT = 5433;
    protected static final String DATABASE = "app_db";
    protected static final long GENERATION = 1L;
    private static final Duration RETRY_DELAY = Duration.ofSeconds(60);
    private static final String SQL_STATE_INVALID_PASSWORD = "28P01";
    private static final String AUTH_FAILED_MESSAGE = "FATAL: password authentication failed for user \"admin\"";
    private static final String STATEMENT_3D000_MESSAGE = "ERROR: database \"other_db\" does not exist";

    @SuppressWarnings("NullAway.Init")
    KubernetesClient client;

    protected PostgreSQLContextFactory contextFactory;
    protected R reconciler;

    protected abstract R createReconciler(
            KubernetesClient kubernetesClient,
            PostgreSQLContextFactory contextFactory
    );

    protected abstract CR newResource(CRPhase phase);

    protected abstract String resourceName();

    protected abstract void stubCleanupStatementFailure(
            CloseableDSLContext dsl,
            DataAccessException exception
    );

    @BeforeEach
    void setUpBase() {
        client.resources(ClusterConnection.class).inAnyNamespace().delete();
        createReadyClusterConnection();

        contextFactory = mock(PostgreSQLContextFactory.class);
        reconciler = createReconciler(client, contextFactory);
    }

    @Test
    @DisplayName("When the database does not exist on reconcile, it should set ERROR, log a warning without stack trace, and reschedule after 60 seconds")
    void reconcile_whenDatabaseDoesNotExist_setsErrorLogsWarningAndReschedulesAfter60Seconds() throws Exception {
        // given
        var resource = newResource(CRPhase.PENDING);
        Context<CR> context = mock();

        when(contextFactory.getDSLContext(ArgumentMatchers.any(ClusterConnection.class), ArgumentMatchers.eq(DATABASE)))
                .thenThrow(databaseDoesNotExistException());

        // when / then
        try (var logs = new LogCapture(BaseReconciler.class)) {
            var updateControl = reconciler.reconcile(resource, context);

            assertThat(updateControl.isPatchStatus()).isTrue();
            assertThat(updateControl.getScheduleDelay()).contains(RETRY_DELAY.toMillis());
            assertThat(resource.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(resource.getStatus().getMessage()).isEqualTo(
                    "The database does not exist [database=%s, resource=%s/%s]".formatted(
                            DATABASE,
                            NAMESPACE,
                            resourceName()
                    )
            );
            assertWarningLogged(logs);
        }
    }

    @Test
    @DisplayName("When the database does not exist on delete, it should finish and log a warning naming the server")
    void cleanup_whenDatabaseDoesNotExist_finishesAndLogsWarningWithServer() throws Exception {
        // given
        var resource = newResource(CRPhase.DELETING);
        NamespaceableResource<CR> resourceClient = mock();
        var context = mockCleanupContext(resource, resourceClient);

        when(contextFactory.getDSLContext(ArgumentMatchers.any(ClusterConnection.class), ArgumentMatchers.eq(DATABASE)))
                .thenThrow(databaseDoesNotExistException());

        // when / then
        try (var logs = new LogCapture(BaseReconciler.class)) {
            var deleteControl = reconciler.cleanup(resource, context);

            assertThat(deleteControl.isRemoveFinalizer()).isTrue();
            assertWarningLogged(logs, "server=%s:%s".formatted(HOST, PORT));
        }
    }

    @Test
    @DisplayName("When another connection error occurs on reconcile, it should use the normal error path")
    void reconcile_whenOtherConnectionErrorOccurs_usesNormalErrorPath() throws Exception {
        // given
        var resource = newResource(CRPhase.PENDING);
        Context<CR> context = mock();

        when(contextFactory.getDSLContext(ArgumentMatchers.any(ClusterConnection.class), ArgumentMatchers.eq(DATABASE)))
                .thenThrow(authFailedException());

        // when / then
        try (var logs = new LogCapture(BaseReconciler.class)) {
            var updateControl = reconciler.reconcile(resource, context);

            assertThat(updateControl.isPatchStatus()).isTrue();
            assertThat(updateControl.getScheduleDelay()).contains(RETRY_DELAY.toMillis());
            assertThat(resource.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(resource.getStatus().getMessage()).isEqualTo(AUTH_FAILED_MESSAGE);
            assertErrorLogged(logs);
        }
    }

    @Test
    @DisplayName("When another connection error occurs on delete, it should keep the finalizer and report the error")
    void cleanup_whenOtherConnectionErrorOccurs_keepsFinalizerWithFailureMessage() throws Exception {
        // given
        var resource = newResource(CRPhase.DELETING);
        NamespaceableResource<CR> resourceClient = mock();
        var context = mockCleanupContext(resource, resourceClient);

        when(contextFactory.getDSLContext(ArgumentMatchers.any(ClusterConnection.class), ArgumentMatchers.eq(DATABASE)))
                .thenThrow(authFailedException());

        // when
        var deleteControl = reconciler.cleanup(resource, context);

        // then
        assertThat(deleteControl.isRemoveFinalizer()).isFalse();
        assertThat(deleteControl.getScheduleDelay()).contains(RETRY_DELAY.toMillis());
        assertThat(resource.getStatus().getPhase()).isEqualTo(CRPhase.DELETING);
        assertThat(resource.getStatus().getMessage()).isEqualTo("Deletion failed: %s".formatted(AUTH_FAILED_MESSAGE));
        verify(resourceClient).patchStatus();
    }

    @Test
    @DisplayName("When a statement throws SQLSTATE 3D000 on reconcile, it should use the normal error path")
    void reconcile_whenStatementThrows3D000_usesNormalErrorPath() throws Exception {
        // given
        var resource = newResource(CRPhase.PENDING);
        Context<CR> context = mock();
        var dsl = mock(CloseableDSLContext.class);

        when(contextFactory.getDSLContext(ArgumentMatchers.any(ClusterConnection.class), ArgumentMatchers.eq(DATABASE)))
                .thenReturn(dsl);
        when(dsl.transactionResult(ArgumentMatchers.<TransactionalCallable<?>>any()))
                .thenThrow(statement3D000Exception());

        // when / then
        try (var logs = new LogCapture(BaseReconciler.class)) {
            var updateControl = reconciler.reconcile(resource, context);

            assertThat(updateControl.isPatchStatus()).isTrue();
            assertThat(updateControl.getScheduleDelay()).contains(RETRY_DELAY.toMillis());
            assertThat(resource.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(resource.getStatus().getMessage()).isEqualTo(STATEMENT_3D000_MESSAGE);
            assertErrorLogged(logs);
        }
    }

    @Test
    @DisplayName("When a statement throws SQLSTATE 3D000 on delete, it should keep the finalizer and report the error")
    void cleanup_whenStatementThrows3D000_keepsFinalizerWithFailureMessage() throws Exception {
        // given
        var resource = newResource(CRPhase.DELETING);
        NamespaceableResource<CR> resourceClient = mock();
        var context = mockCleanupContext(resource, resourceClient);
        var dsl = mock(CloseableDSLContext.class);

        when(contextFactory.getDSLContext(ArgumentMatchers.any(ClusterConnection.class), ArgumentMatchers.eq(DATABASE)))
                .thenReturn(dsl);
        stubCleanupStatementFailure(dsl, statement3D000Exception());

        // when
        var deleteControl = reconciler.cleanup(resource, context);

        // then
        assertThat(deleteControl.isRemoveFinalizer()).isFalse();
        assertThat(deleteControl.getScheduleDelay()).contains(RETRY_DELAY.toMillis());
        assertThat(resource.getStatus().getPhase()).isEqualTo(CRPhase.DELETING);
        assertThat(resource.getStatus().getMessage()).isEqualTo("Deletion failed: %s".formatted(STATEMENT_3D000_MESSAGE));
        verify(resourceClient).patchStatus();
    }

    protected static ResourceRef clusterRef() {
        var clusterRef = new ResourceRef();
        clusterRef.setName(CONNECTION_NAME);

        return clusterRef;
    }

    protected static DatabaseDoesNotExistException databaseDoesNotExistException() {
        var message = "FATAL: database \"%s\" does not exist".formatted(DATABASE);
        var cause = new DataAccessException(message, new SQLException(message, SQL_STATE_DATABASE_DOES_NOT_EXIST));

        return new DatabaseDoesNotExistException(DATABASE, cause);
    }

    protected static DataAccessException authFailedException() {
        return new DataAccessException(
                AUTH_FAILED_MESSAGE,
                new SQLException(AUTH_FAILED_MESSAGE, SQL_STATE_INVALID_PASSWORD)
        );
    }

    protected static DataAccessException statement3D000Exception() {
        return new DataAccessException(
                STATEMENT_3D000_MESSAGE,
                new SQLException(STATEMENT_3D000_MESSAGE, SQL_STATE_DATABASE_DOES_NOT_EXIST)
        );
    }

    private void assertWarningLogged(
            LogCapture logs,
            String... extraMentions
    ) {
        assertThat(logs.records())
                .filteredOn(logRecord -> LogCapture.mentions(logRecord, resourceName()))
                .isNotEmpty()
                .allSatisfy(logRecord -> {
                    // Level.WARNING has the value of the WARN level of JBoss Logging
                    assertThat(logRecord.getLevel()).isEqualTo(Level.WARNING);
                    assertThat(logRecord.getThrown()).isNull();
                    for (var text : extraMentions) {
                        assertThat(LogCapture.formattedMessage(logRecord)).contains(text);
                    }
                });
    }

    private void assertErrorLogged(LogCapture logs) {
        assertThat(logs.records())
                .filteredOn(logRecord -> LogCapture.mentions(logRecord, resourceName()))
                .isNotEmpty()
                .allSatisfy(logRecord -> {
                    // Level.SEVERE has the value of the ERROR level of JBoss Logging
                    assertThat(logRecord.getLevel()).isEqualTo(Level.SEVERE);
                    assertThat(logRecord.getThrown()).isNotNull();
                });
    }

    private void createReadyClusterConnection() {
        var spec = new ClusterConnectionSpec();
        spec.setHost(HOST);
        spec.setPort(PORT);
        spec.setDatabase("postgres");

        var clusterConnection = new ClusterConnection();
        clusterConnection.setMetadata(new ObjectMetaBuilder()
                .withName(CONNECTION_NAME)
                .withNamespace(NAMESPACE)
                .build()
        );
        clusterConnection.setSpec(spec);
        clusterConnection.setStatus(
                new CRStatus()
                        .updatePhase(CRPhase.READY)
                        .setObservedGeneration(GENERATION)
        );

        client.resource(clusterConnection).create();
    }

    private static <T extends HasMetadata> Context<T> mockCleanupContext(
            T resource,
            NamespaceableResource<T> resourceClient
    ) {
        Context<T> context = mock();
        var statusClient = mock(KubernetesClient.class);

        when(context.getClient()).thenReturn(statusClient);
        when(statusClient.resource(resource)).thenReturn(resourceClient);

        return context;
    }
}
