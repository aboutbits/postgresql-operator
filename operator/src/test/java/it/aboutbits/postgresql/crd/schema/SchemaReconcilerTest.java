package it.aboutbits.postgresql.crd.schema;

import static it.aboutbits.postgresql._support.LogCapture.mentions;
import static it.aboutbits.postgresql._support.testdata.base.TestUtil.breakClusterConnection;
import static it.aboutbits.postgresql._support.testdata.base.TestUtil.dropDatabase;
import static it.aboutbits.postgresql._support.testdata.base.TestUtil.restoreClusterConnection;
import static it.aboutbits.postgresql.core.ReclaimPolicy.DELETE;
import static it.aboutbits.postgresql.core.ReclaimPolicy.RETAIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.jooq.impl.DSL.currentCatalog;
import static org.jooq.impl.DSL.name;

import io.fabric8.kubernetes.client.KubernetesClient;
import io.quarkus.test.junit.QuarkusTest;
import it.aboutbits.postgresql._support.LogCapture;
import it.aboutbits.postgresql._support.testdata.base.TestUtil;
import it.aboutbits.postgresql._support.testdata.persisted.Given;
import it.aboutbits.postgresql.core.CRPhase;
import it.aboutbits.postgresql.core.CRStatus;
import it.aboutbits.postgresql.core.PostgreSQLContextFactory;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@QuarkusTest
@RequiredArgsConstructor
@NullMarked
class SchemaReconcilerTest {
    private final Given given;

    private final SchemaService schemaService;
    private final PostgreSQLContextFactory postgreSQLContextFactory;

    private final KubernetesClient kubernetesClient;

    @BeforeEach
    void resetEnvironment() {
        TestUtil.resetEnvironment(kubernetesClient);
    }

    @Test
    @DisplayName("When a Schema is created, it should be reconciled to READY")
    void createSchema_andStatusReady() {
        // given
        var clusterConnectionMain = given.one()
                .clusterConnection()
                .withName("test-connection-schema")
                .returnFirst();

        var database = given.one()
                .database()
                .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                .returnFirst();

        // Creating a second ClusterConnection CR is only required for the tests
        var clusterConnectionDb = given.one()
                .clusterConnection()
                .withName("test-connection-schema-db")
                .withDatabase(database.getSpec().getName())
                .returnFirst();

        var now = OffsetDateTime.now(ZoneOffset.UTC);
        var schemaName = "test-schema";

        // when
        var schema = given.one()
                .schema()
                .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                .withDatabase(database.getSpec().getName())
                .withName(schemaName)
                .withReclaimPolicy(DELETE)
                .returnFirst();

        // then
        var expectedStatus =
                new CRStatus().setName(schemaName).updatePhase(CRPhase.READY).setObservedGeneration(1L);

        assertThatSchemaHasExpectedStatus(schema, expectedStatus, now);

        var dsl = postgreSQLContextFactory.getDSLContext(clusterConnectionDb);

        assertThat(schemaService.schemaExists(dsl, schema.getSpec())).isTrue();
    }

    @Test
    @DisplayName("When the ClusterConnection of an up-to-date Schema is back, the Schema should be reconciled to READY")
    void upToDateSchema_afterPendingClusterConnection_setsReady() {
        // given: a reconciled Schema
        var clusterConnectionMain = given.one()
                .clusterConnection()
                .withName("test-connection-schema-pending-to-ready")
                .returnFirst();

        var database = given.one()
                .database()
                .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                .returnFirst();

        // Creating a second ClusterConnection CR is only required for the tests
        var clusterConnectionDb = given.one()
                .clusterConnection()
                .withName("test-connection-schema-pending-to-ready-db")
                .withDatabase(database.getSpec().getName())
                .returnFirst();

        var schema = given.one()
                .schema()
                .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                .withDatabase(database.getSpec().getName())
                .withReclaimPolicy(DELETE)
                .returnFirst();

        // and: the ClusterConnection is not available for a while, and a spec change starts a reconcile
        breakClusterConnection(kubernetesClient, clusterConnectionDb);
        schema.getSpec().setReclaimPolicy(RETAIN);

        var pendingSchema = applySchema(schema);

        assertThat(pendingSchema.getStatus().getPhase()).isEqualTo(CRPhase.PENDING);

        // when: the ClusterConnection is available again, and the spec is back to the reconciled one
        restoreClusterConnection(kubernetesClient, clusterConnectionDb);
        schema.getSpec().setReclaimPolicy(DELETE);

        var updatedSchema = applySchema(schema);

        // then
        assertThat(updatedSchema.getStatus().getPhase()).isEqualTo(CRPhase.READY);
        assertThat(updatedSchema.getStatus().getMessage()).isNull();
    }

    @Test
    @DisplayName("When a Schema without owner is reconciled again, it should keep its owner and stay READY")
    void schemaWithoutOwner_reconciledAgain_keepsOwner() {
        // given: a reconciled Schema without owner
        var clusterConnectionMain = given.one()
                .clusterConnection()
                .withName("test-connection-schema-without-owner")
                .returnFirst();

        var database = given.one()
                .database()
                .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                .returnFirst();

        // Creating a second ClusterConnection CR is only required for the tests
        var clusterConnectionDb = given.one()
                .clusterConnection()
                .withName("test-connection-schema-without-owner-db")
                .withDatabase(database.getSpec().getName())
                .returnFirst();

        var schema = given.one()
                .schema()
                .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                .withDatabase(database.getSpec().getName())
                .returnFirst();

        var dsl = postgreSQLContextFactory.getDSLContext(clusterConnectionDb);

        var initialOwner = schemaService.fetchSchemaOwner(dsl, schema.getSpec());

        // when: a spec change that needs no SQL statement triggers the next reconcile
        schema.getSpec().setReclaimPolicy(DELETE);

        var updatedSchema = applySchema(schema);

        // then
        assertThat(updatedSchema.getStatus().getPhase()).isEqualTo(CRPhase.READY);
        assertThat(updatedSchema.getStatus().getMessage()).isNull();
        assertThat(schemaService.fetchSchemaOwner(dsl, schema.getSpec())).isEqualTo(initialOwner);
    }

    @Test
    @DisplayName(
            "When the database does not exist, the Schema should be in ERROR, and be READY after the database is created")
    void createSchema_missingDatabase_setsErrorThenReady() {
        // given
        var clusterConnection = given.one().clusterConnection().returnFirst();

        var databaseName = "test-schema-missing-database";

        // when
        var schema = given.one()
                .schema()
                .withClusterConnectionName(clusterConnection.getMetadata().getName())
                .withDatabase(databaseName)
                .returnFirst();

        // then
        assertThat(schema.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
        assertThat(schema.getStatus().getMessage())
                .isEqualTo("The database does not exist [resource=%s/%s, spec.database=%s]"
                        .formatted(
                                schema.getMetadata().getNamespace(),
                                schema.getMetadata().getName(),
                                databaseName));

        // when: the database is created, and a spec change that needs no SQL statement triggers the next reconcile
        given.one()
                .database()
                .withClusterConnectionName(clusterConnection.getMetadata().getName())
                .withName(databaseName)
                .withReclaimPolicy(DELETE)
                .returnFirst();

        schema.getSpec().setReclaimPolicy(DELETE);

        var updatedSchema = applySchema(schema);

        // then
        assertThat(updatedSchema.getStatus().getPhase()).isEqualTo(CRPhase.READY);
        assertThat(updatedSchema.getStatus().getMessage()).isNull();
    }

    @Test
    @DisplayName("When the database of a Schema with reclaimPolicy Delete no longer exists, the delete should finish")
    void deleteSchema_databaseGone_finishes() {
        // given
        var clusterConnection = given.one().clusterConnection().returnFirst();

        var database = given.one()
                .database()
                .withClusterConnectionName(clusterConnection.getMetadata().getName())
                .withReclaimPolicy(DELETE)
                .returnFirst();

        var schema = given.one()
                .schema()
                .withClusterConnectionName(clusterConnection.getMetadata().getName())
                .withDatabase(database.getSpec().getName())
                .withReclaimPolicy(DELETE)
                .returnFirst();

        assertThat(schema.getStatus().getPhase()).isEqualTo(CRPhase.READY);

        dropDatabase(kubernetesClient, database);

        // when
        try (var logCapture = new LogCapture(SchemaReconciler.class)) {
            kubernetesClient
                    .resources(Schema.class)
                    .resource(schema)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThat(logCapture.records())
                    .anyMatch(r -> mentions(
                            r,
                            "Deleting Schema [resource=%s/%s, spec.name=%s, spec.reclaimPolicy=Delete, status.phase=READY]"
                                    .formatted(
                                            schema.getMetadata().getNamespace(),
                                            schema.getMetadata().getName(),
                                            schema.getSpec().getName())));
        }

        assertThat(kubernetesClient.resources(Schema.class).resource(schema).get())
                .isNull();
    }

    @Test
    @DisplayName("When the database name has URL characters, the Schema should be created in that database")
    void createSchema_databaseNameWithUrlCharacters_createsSchemaInThatDatabase() {
        // given
        var clusterConnection = given.one().clusterConnection().returnFirst();

        // pgJDBC URL-decodes the database name of the URL, and a `?` starts the parameters of the URL.
        var databaseName = "app/db?sslmode=disable 100%+";

        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection)) {
            dsl.createDatabase(name(databaseName)).execute();
        }

        try {
            // when
            var schema = given.one()
                    .schema()
                    .withClusterConnectionName(clusterConnection.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            // then
            assertThat(schema.getStatus().getPhase()).isEqualTo(CRPhase.READY);

            try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
                assertThat(dsl.select(currentCatalog()).fetchOne(0, String.class))
                        .isEqualTo(databaseName);
                assertThat(schemaService.schemaExists(dsl, schema.getSpec())).isTrue();
            }
        } finally {
            kubernetesClient
                    .resources(Schema.class)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection)) {
                dsl.query("drop database if exists {0} with (force)", name(databaseName))
                        .execute();
            }
        }
    }

    private Schema applySchema(Schema schema) {
        var namespace = kubernetesClient.getNamespace();

        schema.getMetadata().setManagedFields(null);
        schema.getMetadata().setResourceVersion(null);

        var applied = kubernetesClient
                .resources(Schema.class)
                .inNamespace(namespace)
                .resource(schema)
                .serverSideApply();

        var generation = applied.getMetadata().getGeneration();

        //noinspection ConstantConditions
        return kubernetesClient
                .resources(Schema.class)
                .inNamespace(namespace)
                .withName(applied.getMetadata().getName())
                .waitUntilCondition(
                        s -> s.getStatus() != null && s.getStatus().getObservedGeneration() >= generation,
                        5,
                        TimeUnit.SECONDS);
    }

    private static void assertThatSchemaHasExpectedStatus(Schema schema, CRStatus expectedStatus, OffsetDateTime now) {
        assertThat(schema)
                .isNotNull()
                .extracting(Schema::getStatus)
                .satisfies(status -> {
                    assertThat(status.getLastProbeTime()).isAfter(now);
                    assertThat(status.getLastPhaseTransitionTime()).isAfter(now);
                })
                .usingRecursiveComparison()
                .ignoringFields("lastProbeTime", "lastPhaseTransitionTime")
                .isEqualTo(expectedStatus);
    }
}
