package it.aboutbits.postgresql.crd.role;

import static it.aboutbits.postgresql._support.LogCapture.formattedMessage;
import static it.aboutbits.postgresql._support.LogCapture.mentions;
import static it.aboutbits.postgresql.core.SQLUtil.SQL_STATE_DEPENDENT_OBJECTS_STILL_EXIST;
import static it.aboutbits.postgresql.core.SQLUtil.SQL_STATE_INSUFFICIENT_PRIVILEGE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import it.aboutbits.postgresql._support.LogCapture;
import it.aboutbits.postgresql.core.CRPhase;
import it.aboutbits.postgresql.core.CRStatus;
import it.aboutbits.postgresql.core.KubernetesService;
import it.aboutbits.postgresql.core.PasswordFingerprintService;
import it.aboutbits.postgresql.core.PostgreSQLAuthenticationService;
import it.aboutbits.postgresql.core.PostgreSQLContextFactory;
import it.aboutbits.postgresql.core.ResourceRef;
import it.aboutbits.postgresql.crd.clusterconnection.ClusterConnection;
import it.aboutbits.postgresql.crd.clusterconnection.ClusterConnectionSpec;
import java.sql.SQLException;
import java.time.Duration;
import java.util.logging.Level;
import org.jooq.CloseableDSLContext;
import org.jooq.exception.DataAccessException;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

@EnableKubernetesMockClient(crud = true)
@NullMarked
class RoleReconcilerErrorTest {
    private static final String NAMESPACE = "test-namespace";
    private static final String CONNECTION_NAME = "test-connection";
    private static final String RESOURCE_NAME = "test-role";
    private static final String ROLE_NAME = "app_role";
    private static final long GENERATION = 1L;
    private static final Duration RETRY_DELAY = Duration.ofSeconds(60);

    @SuppressWarnings("NullAway.Init")
    KubernetesClient client;

    private RoleService roleService;
    private PostgreSQLContextFactory contextFactory;
    private RoleReconciler reconciler;

    @BeforeEach
    void setUp() {
        client.resources(ClusterConnection.class).inAnyNamespace().delete();
        client.resources(Role.class).inAnyNamespace().delete();

        roleService = mock();
        contextFactory = mock();
        createReadyClusterConnection();

        reconciler = new RoleReconciler(
                roleService,
                mock(KubernetesService.class),
                mock(PostgreSQLAuthenticationService.class),
                mock(PasswordFingerprintService.class),
                client,
                contextFactory);
    }

    @Test
    @DisplayName(
            "When DROP ROLE fails with 2BP01, cleanup should warn without a stack trace and reschedule after 60 seconds")
    void cleanup_whenDropRoleFailsWithDependentObjects_warnsAndReschedulesAfter60Seconds() {
        // given
        var role = createDeletingRole();
        var context = mockCleanupContext();
        var dsl = mock(CloseableDSLContext.class);
        var errorMessage = "ERROR: role \"app_role\" cannot be dropped because some objects depend on it";
        var error = sqlException(errorMessage, SQL_STATE_DEPENDENT_OBJECTS_STILL_EXIST);

        when(contextFactory.getDSLContext(ArgumentMatchers.any(ClusterConnection.class)))
                .thenReturn(dsl);
        doThrow(error).when(roleService).dropRole(dsl, role.getSpec());

        // when / then
        try (var logCapture = new LogCapture(RoleReconciler.class)) {
            var deleteControl = reconciler.cleanup(role, context);
            var patchedStatus = storedRoleStatus();

            assertThat(deleteControl.isRemoveFinalizer()).isFalse();
            assertThat(deleteControl.getScheduleDelay()).contains(RETRY_DELAY.toMillis());
            assertThat(patchedStatus.getPhase()).isEqualTo(CRPhase.DELETING);
            assertThat(patchedStatus.getMessage())
                    .startsWith("Deletion failed: %s".formatted(errorMessage))
                    .contains("REASSIGN OWNED BY")
                    .contains("ALTER ... OWNER TO")
                    .contains("REVOKE")
                    .contains(
                            "only run DROP OWNED BY after reassigning, because it permanently drops all objects still owned by the role in the current database");
            assertWarningLogged(logCapture);
        }
    }

    @Test
    @DisplayName(
            "When DROP ROLE fails with 42501, cleanup should warn with CREATEROLE/ADMIN OPTION/superuser hint and reschedule after 60 seconds")
    void cleanup_whenDropRoleFailsWithInsufficientPrivilege_warnsAndReschedulesAfter60Seconds() {
        // given
        var role = createDeletingRole();
        var context = mockCleanupContext();
        var dsl = mock(CloseableDSLContext.class);
        var errorMessage = "ERROR: permission denied to drop role";
        var error = sqlException(errorMessage, SQL_STATE_INSUFFICIENT_PRIVILEGE);

        when(contextFactory.getDSLContext(ArgumentMatchers.any(ClusterConnection.class)))
                .thenReturn(dsl);
        doThrow(error).when(roleService).dropRole(dsl, role.getSpec());

        // when / then
        try (var logCapture = new LogCapture(RoleReconciler.class)) {
            var deleteControl = reconciler.cleanup(role, context);
            var patchedStatus = storedRoleStatus();

            assertThat(deleteControl.isRemoveFinalizer()).isFalse();
            assertThat(deleteControl.getScheduleDelay()).contains(RETRY_DELAY.toMillis());
            assertThat(patchedStatus.getPhase()).isEqualTo(CRPhase.DELETING);
            assertThat(patchedStatus.getMessage())
                    .startsWith("Deletion failed: %s".formatted(errorMessage))
                    .contains(
                            "A non-superuser needs CREATEROLE (and on PostgreSQL 16 and later, ADMIN OPTION on the role)")
                    .contains("only a superuser can drop a superuser role")
                    .doesNotContain("DROP OWNED BY");
            assertWarningLogged(logCapture);
        }
    }

    @Test
    @DisplayName(
            "When connecting to the maintenance database fails with 42501, cleanup should log an error without DROP ROLE hints and reschedule after 60 seconds")
    void cleanup_whenConnectionFailsWithInsufficientPrivilege_logsErrorWithoutHintAndReschedulesAfter60Seconds() {
        // given
        var role = createDeletingRole();
        var context = mockCleanupContext();
        var errorMessage = "FATAL: permission denied for database \"postgres\"";
        var error = sqlException(errorMessage, SQL_STATE_INSUFFICIENT_PRIVILEGE);

        when(contextFactory.getDSLContext(ArgumentMatchers.any(ClusterConnection.class)))
                .thenThrow(error);

        // when / then
        try (var logCapture = new LogCapture(RoleReconciler.class)) {
            var deleteControl = reconciler.cleanup(role, context);
            var patchedStatus = storedRoleStatus();

            assertThat(deleteControl.isRemoveFinalizer()).isFalse();
            assertThat(deleteControl.getScheduleDelay()).contains(RETRY_DELAY.toMillis());
            assertThat(patchedStatus.getPhase()).isEqualTo(CRPhase.DELETING);
            assertThat(patchedStatus.getMessage()).isEqualTo("Deletion failed: %s".formatted(errorMessage));
            assertErrorLogged(logCapture, error);
        }
    }

    @Test
    @DisplayName(
            "When DROP ROLE fails with another SQLSTATE, cleanup should log an error without DROP ROLE hints and reschedule after 60 seconds")
    void cleanup_whenDropRoleFailsWithOtherSqlState_logsErrorWithoutHintAndReschedulesAfter60Seconds() {
        // given
        var role = createDeletingRole();
        var context = mockCleanupContext();
        var dsl = mock(CloseableDSLContext.class);
        var errorMessage = "An I/O error occurred while sending to the backend.";
        var error = sqlException(errorMessage, "08006");

        when(contextFactory.getDSLContext(ArgumentMatchers.any(ClusterConnection.class)))
                .thenReturn(dsl);
        doThrow(error).when(roleService).dropRole(dsl, role.getSpec());

        // when / then
        try (var logCapture = new LogCapture(RoleReconciler.class)) {
            var deleteControl = reconciler.cleanup(role, context);
            var patchedStatus = storedRoleStatus();

            assertThat(deleteControl.isRemoveFinalizer()).isFalse();
            assertThat(deleteControl.getScheduleDelay()).contains(RETRY_DELAY.toMillis());
            assertThat(patchedStatus.getPhase()).isEqualTo(CRPhase.DELETING);
            assertThat(patchedStatus.getMessage()).isEqualTo("Deletion failed: %s".formatted(errorMessage));
            assertErrorLogged(logCapture, error);
        }
    }

    @Test
    @DisplayName(
            "When DROP ROLE succeeds and closing the connection fails with 42501, cleanup should log an error without DROP ROLE hints and reschedule after 60 seconds")
    void
            cleanup_whenDropRoleSucceedsAndCloseFailsWithInsufficientPrivilege_logsErrorWithoutHintAndReschedulesAfter60Seconds() {
        // given
        var role = createDeletingRole();
        var context = mockCleanupContext();
        var dsl = mock(CloseableDSLContext.class);
        var errorMessage = "Failed to close connection";
        var closeError = sqlException(errorMessage, SQL_STATE_INSUFFICIENT_PRIVILEGE);

        when(contextFactory.getDSLContext(ArgumentMatchers.any(ClusterConnection.class)))
                .thenReturn(dsl);
        doThrow(closeError).when(dsl).close();

        // when / then
        try (var logCapture = new LogCapture(RoleReconciler.class)) {
            var deleteControl = reconciler.cleanup(role, context);
            var patchedStatus = storedRoleStatus();

            assertThat(deleteControl.isRemoveFinalizer()).isFalse();
            assertThat(deleteControl.getScheduleDelay()).contains(RETRY_DELAY.toMillis());
            assertThat(patchedStatus.getPhase()).isEqualTo(CRPhase.DELETING);
            assertThat(patchedStatus.getMessage()).isEqualTo("Deletion failed: %s".formatted(errorMessage));
            verify(roleService).dropRole(dsl, role.getSpec());
            assertErrorLogged(logCapture, closeError);
        }
    }

    @Test
    @DisplayName(
            "When DROP ROLE fails with 2BP01 and closing the connection also fails, cleanup should keep the 2BP01 hint and attach the close error as suppressed")
    void cleanup_whenDropRoleFailsWithDependentObjectsAndCloseFails_warnsAndAttachesSuppressedCloseError() {
        // given
        var role = createDeletingRole();
        var context = mockCleanupContext();
        var dsl = mock(CloseableDSLContext.class);
        var errorMessage = "ERROR: role \"app_role\" cannot be dropped because some objects depend on it";
        var dropError = sqlException(errorMessage, SQL_STATE_DEPENDENT_OBJECTS_STILL_EXIST);
        var closeError = sqlException("Failed to close connection", "08006");

        when(contextFactory.getDSLContext(ArgumentMatchers.any(ClusterConnection.class)))
                .thenReturn(dsl);
        doThrow(dropError).when(roleService).dropRole(dsl, role.getSpec());
        doThrow(closeError).when(dsl).close();

        // when / then
        try (var logCapture = new LogCapture(RoleReconciler.class)) {
            var deleteControl = reconciler.cleanup(role, context);
            var patchedStatus = storedRoleStatus();

            assertThat(deleteControl.isRemoveFinalizer()).isFalse();
            assertThat(deleteControl.getScheduleDelay()).contains(RETRY_DELAY.toMillis());
            assertThat(patchedStatus.getPhase()).isEqualTo(CRPhase.DELETING);
            assertThat(patchedStatus.getMessage())
                    .startsWith("Deletion failed: %s".formatted(errorMessage))
                    .contains("REASSIGN OWNED BY");
            assertThat(dropError.getSuppressed()).containsExactly(closeError);
            assertWarningLogged(logCapture);
        }
    }

    private void createReadyClusterConnection() {
        var spec = new ClusterConnectionSpec();
        spec.setHost("db.internal");
        spec.setPort(5433);
        spec.setDatabase("postgres");

        var status = new CRStatus();
        status.updatePhase(CRPhase.READY);
        status.setObservedGeneration(GENERATION);

        var connection = new ClusterConnection();
        connection.setMetadata(new ObjectMetaBuilder()
                .withNamespace(NAMESPACE)
                .withName(CONNECTION_NAME)
                .build());
        connection.setSpec(spec);
        connection.setStatus(status);

        client.resource(connection).create();
    }

    private Role createDeletingRole() {
        var clusterRef = new ResourceRef();
        clusterRef.setName(CONNECTION_NAME);

        var spec = new RoleSpec();
        spec.setName(ROLE_NAME);
        spec.setClusterRef(clusterRef);

        var status = new RoleStatus();
        status.updatePhase(CRPhase.DELETING);

        var role = new Role();
        role.setMetadata(new ObjectMetaBuilder()
                .withNamespace(NAMESPACE)
                .withName(RESOURCE_NAME)
                .build());
        role.setSpec(spec);
        role.setStatus(status);

        return client.resource(role).create();
    }

    private RoleStatus storedRoleStatus() {
        var stored = client.resources(Role.class)
                .inNamespace(NAMESPACE)
                .withName(RESOURCE_NAME)
                .get();

        assertThat(stored).isNotNull();
        assertThat(stored.getStatus()).isNotNull();
        return stored.getStatus();
    }

    private Context<Role> mockCleanupContext() {
        Context<Role> context = mock();
        when(context.getClient()).thenReturn(client);
        return context;
    }

    private static DataAccessException sqlException(String message, String sqlState) {
        return new DataAccessException(message, new SQLException(message, sqlState));
    }

    private static void assertWarningLogged(LogCapture logCapture) {
        assertThat(logCapture.records())
                .filteredOn(logRecord -> mentions(logRecord, RESOURCE_NAME))
                .filteredOn(logRecord -> formattedMessage(logRecord).startsWith("Failed to delete Role"))
                .isNotEmpty()
                .allSatisfy(logRecord -> {
                    // Level.WARNING has the value of the WARN level of JBoss Logging
                    assertThat(logRecord.getLevel()).isEqualTo(Level.WARNING);
                    assertThat(logRecord.getThrown()).isNull();
                    assertThat(formattedMessage(logRecord)).contains("%s/%s".formatted(NAMESPACE, RESOURCE_NAME));
                });
    }

    private static void assertErrorLogged(LogCapture logCapture, Throwable expectedCause) {
        assertThat(logCapture.records())
                .filteredOn(logRecord -> mentions(logRecord, RESOURCE_NAME))
                .filteredOn(logRecord -> formattedMessage(logRecord).startsWith("Failed to delete Role"))
                .isNotEmpty()
                .allSatisfy(logRecord -> {
                    // Level.SEVERE has the value of the ERROR level of JBoss Logging
                    assertThat(logRecord.getLevel()).isEqualTo(Level.SEVERE);
                    assertThat(logRecord.getThrown()).isSameAs(expectedCause);
                    assertThat(formattedMessage(logRecord)).contains("%s/%s".formatted(NAMESPACE, RESOURCE_NAME));
                });
    }
}
