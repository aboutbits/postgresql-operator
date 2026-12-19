package it.aboutbits.postgresql.core;

import io.fabric8.kubernetes.client.KubernetesClient;
import it.aboutbits.postgresql.crd.clusterconnection.ClusterConnection;
import it.aboutbits.postgresql.crd.clusterconnection.ClusterConnectionSpec;
import org.jooq.CloseableDSLContext;
import org.jooq.exception.DataAccessException;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;

import static it.aboutbits.postgresql.core.SQLUtil.SQL_STATE_DATABASE_DOES_NOT_EXIST;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

@NullMarked
class PostgreSQLContextFactoryTest {
    private static final String MAINTENANCE_DATABASE = "postgres";
    private static final String TARGET_DATABASE = "app_db";
    private static final String SQL_STATE_INVALID_PASSWORD = "28P01";

    @Test
    @DisplayName("When connecting to a specific database fails with SQLSTATE 3D000, it should throw DatabaseDoesNotExistException")
    void getDSLContextForDatabase_whenSqlState3D000_throwsDatabaseDoesNotExistException() {
        // given
        var cause = new DataAccessException(
                "FATAL: database \"app_db\" does not exist",
                new SQLException("FATAL: database \"app_db\" does not exist", SQL_STATE_DATABASE_DOES_NOT_EXIST)
        );
        var factory = failingFactory(cause);
        var clusterConnection = clusterConnection();

        // when / then
        assertThatThrownBy(() -> factory.getDSLContext(clusterConnection, TARGET_DATABASE))
                .isInstanceOf(DatabaseDoesNotExistException.class)
                .hasCause(cause);
    }

    @Test
    @DisplayName("When connecting to a specific database fails with another SQLSTATE, it should rethrow the original exception")
    void getDSLContextForDatabase_whenOtherSqlState_rethrowsOriginalException() {
        // given
        var cause = new DataAccessException(
                "FATAL: password authentication failed",
                new SQLException("FATAL: password authentication failed", SQL_STATE_INVALID_PASSWORD)
        );
        var factory = failingFactory(cause);
        var clusterConnection = clusterConnection();

        // when / then
        assertThatThrownBy(() -> factory.getDSLContext(clusterConnection, TARGET_DATABASE))
                .isSameAs(cause);
    }

    @Test
    @DisplayName("When connecting to the maintenance database fails with SQLSTATE 3D000, it should rethrow the original exception")
    void getDSLContextForMaintenanceDatabase_whenSqlState3D000_rethrowsOriginalException() {
        // given
        var cause = new DataAccessException(
                "FATAL: database \"postgres\" does not exist",
                new SQLException("FATAL: database \"postgres\" does not exist", SQL_STATE_DATABASE_DOES_NOT_EXIST)
        );
        var factory = failingFactory(cause);
        var clusterConnection = clusterConnection();

        // when / then
        assertThatThrownBy(() -> factory.getDSLContext(clusterConnection))
                .isSameAs(cause);
    }

    private static PostgreSQLContextFactory failingFactory(DataAccessException exception) {
        return new PostgreSQLContextFactory(mock(KubernetesService.class), mock(KubernetesClient.class)) {
            @Override
            CloseableDSLContext openDSLContext(
                    ClusterConnection clusterConnection,
                    String database
            ) {
                throw exception;
            }
        };
    }

    private static ClusterConnection clusterConnection() {
        var spec = new ClusterConnectionSpec();
        spec.setHost("localhost");
        spec.setPort(5432);
        spec.setDatabase(MAINTENANCE_DATABASE);

        var clusterConnection = new ClusterConnection();
        clusterConnection.setSpec(spec);

        return clusterConnection;
    }
}
