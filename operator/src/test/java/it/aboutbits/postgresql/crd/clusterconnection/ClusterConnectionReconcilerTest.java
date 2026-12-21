package it.aboutbits.postgresql.crd.clusterconnection;

import static it.aboutbits.postgresql.core.ReclaimPolicy.DELETE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.base.PatchContext;
import io.fabric8.kubernetes.client.dsl.base.PatchType;
import io.quarkus.runtime.configuration.ConfigUtils;
import io.quarkus.test.junit.QuarkusTest;
import it.aboutbits.postgresql._support.testdata.base.TestUtil;
import it.aboutbits.postgresql._support.testdata.persisted.Given;
import it.aboutbits.postgresql._support.valuesource.BlankSource;
import it.aboutbits.postgresql.core.CRPhase;
import it.aboutbits.postgresql.core.CRStatus;
import it.aboutbits.postgresql.core.FileRef;
import it.aboutbits.postgresql.core.PostgreSQLContextFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import lombok.RequiredArgsConstructor;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jooq.DSLContext;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;

@QuarkusTest
@RequiredArgsConstructor
@NullMarked
class ClusterConnectionReconcilerTest {
    private final Given given;

    private final PostgreSQLContextFactory postgreSQLContextFactory;

    private final KubernetesClient kubernetesClient;

    @ConfigProperty(name = "quarkus.datasource.devservices.username")
    private final String dbUsername;

    @ConfigProperty(name = "quarkus.datasource.devservices.password")
    private final String dbPassword;

    @ConfigProperty(name = "test.postgresql-major-version")
    private final int expectedMajorVersion;

    @ConfigProperty(name = "quarkus.datasource.jdbc.port")
    private final Optional<Integer> composeDatabasePort;

    @BeforeEach
    void resetEnvironment() {
        TestUtil.resetEnvironment(kubernetesClient);
    }

    @Nested
    class CRDValidation {
        @Test
        @DisplayName("when both adminSecretRef and adminSecretFileRef set, should reject")
        void whenBothSet_shouldReject() {
            var fileRef = new FileRef();
            fileRef.setPath("/mnt/secrets/db-credentials.json");

            assertThatThrownBy(() -> given.one()
                            .clusterConnection()
                            .withAdminSecretFileRef(fileRef)
                            .returnFirst())
                    .isInstanceOf(KubernetesClientException.class)
                    .hasMessageContaining("Exactly one of");
        }

        @Test
        @DisplayName("when neither adminSecretRef nor adminSecretFileRef set, should reject")
        void whenNeitherSet_shouldReject() {
            assertThatThrownBy(() ->
                            given.one().clusterConnection().withoutAdminSecret().returnFirst())
                    .isInstanceOf(KubernetesClientException.class)
                    .hasMessageContaining("Exactly one of");
        }

        @ParameterizedTest
        @BlankSource
        @DisplayName("when adminSecretFileRef has blank path, should reject")
        void whenFileRefBlankPath_shouldReject(String blankOrEmptyString) {
            var fileRef = new FileRef();
            fileRef.setPath(blankOrEmptyString);

            assertThatThrownBy(() -> given.one()
                            .clusterConnection()
                            .withoutAdminSecret()
                            .withAdminSecretFileRef(fileRef)
                            .returnFirst())
                    .isInstanceOf(KubernetesClientException.class)
                    .hasMessageContaining("must not be empty");
        }
    }

    @Test
    @DisplayName("When spec.database has URL characters, status.name should show the encoded JDBC URL")
    void databaseWithUrlCharacters_statusNameIsEncoded() {
        // given / when
        // The database does not exist, so the ClusterConnection goes to the error status, but the reconcile writes
        // status.name before it connects.
        var clusterConnection =
                given.one().clusterConnection().withDatabase("my db?x").returnFirst();

        // then
        var spec = clusterConnection.getSpec();

        assertThat(clusterConnection.getStatus().getName())
                .startsWith("jdbc:postgresql://%s:%d/my%%20db%%3Fx".formatted(spec.getHost(), spec.getPort()));
    }

    @Test
    @DisplayName("When a ClusterConnection is created, the status should be ready")
    void createsCustomResource_andReconcilerStatusIsReady() {
        // given / when
        var customResource =
                given.one().clusterConnection().withName("test-connection").returnFirst();

        // then
        var dslAtomic = new AtomicReference<@Nullable DSLContext>();
        assertThatNoException().isThrownBy(() -> dslAtomic.set(postgreSQLContextFactory.getDSLContext(customResource)));

        var dsl = Objects.requireNonNull(dslAtomic.get());

        var version = dsl.fetchSingle("select version()").into(String.class);

        var expectedStatus = getInitialClusterConnectionStatus(customResource);
        expectedStatus.setMessage(version);

        assertThatClusterConnectionHasExpectedStatus(
                customResource, expectedStatus, OffsetDateTime.now(ZoneOffset.UTC));
    }

    @Test
    @DisplayName("When a ClusterConnection with adminSecretFileRef is created, the status should be ready")
    void createsCustomResourceWithFileRef_andReconcilerStatusIsReady() throws IOException {
        // given
        var credentialsFile = Files.createTempFile("db-credentials", ".json");
        try {
            Files.writeString(credentialsFile, """
                    {"username": "%s", "password": "%s"}
                    """.formatted(dbUsername, dbPassword));

            var fileRef = new FileRef();
            fileRef.setPath(credentialsFile.toAbsolutePath().toString());

            // when
            var customResource = given.one()
                    .clusterConnection()
                    .withName("test-connection-file-ref")
                    .withoutAdminSecret()
                    .withAdminSecretFileRef(fileRef)
                    .returnFirst();

            // then
            var dslAtomic = new AtomicReference<@Nullable DSLContext>();
            assertThatNoException()
                    .isThrownBy(() -> dslAtomic.set(postgreSQLContextFactory.getDSLContext(customResource)));

            var dsl = Objects.requireNonNull(dslAtomic.get());

            var version = dsl.fetchSingle("select version()").into(String.class);

            var expectedStatus = getInitialClusterConnectionStatus(customResource);
            expectedStatus.setMessage(version);

            assertThatClusterConnectionHasExpectedStatus(
                    customResource, expectedStatus, OffsetDateTime.now(ZoneOffset.UTC));
        } finally {
            Files.deleteIfExists(credentialsFile);
        }
    }

    @Test
    @DisplayName("When the server of a ClusterConnection is reachable again after an ERROR, the status should be ready")
    void reachableAgainAfterError_setsReady() {
        // given: a reconciled ClusterConnection
        var clusterConnection = given.one()
                .clusterConnection()
                .withName("test-connection-error-to-ready")
                .returnFirst();

        var spec = clusterConnection.getSpec();
        var port = spec.getPort();

        // and: the server is not reachable for a while
        spec.setPort(1);

        var erroredClusterConnection = applyClusterConnection(clusterConnection);

        assertThat(erroredClusterConnection.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);

        // when: the server is reachable again
        spec.setPort(port);

        var updatedClusterConnection = applyClusterConnection(clusterConnection);

        // then
        assertThat(updatedClusterConnection.getStatus().getPhase()).isEqualTo(CRPhase.READY);
        assertThat(updatedClusterConnection.getStatus().getMessage()).startsWith("PostgreSQL");
    }

    @Test
    @DisplayName("When the parameters of a ClusterConnection are null, the connection should work without parameters")
    void nullParameters_setsReady() {
        // given
        var clusterConnection = given.one()
                .clusterConnection()
                .withName("test-connection-null-parameters")
                .withApplicationName("null-parameters-test")
                .returnFirst();

        var namespace = clusterConnection.getMetadata().getNamespace();
        var name = clusterConnection.getMetadata().getName();

        // precondition: the parameters are not empty, so that the null patch changes the spec and starts a reconcile
        assertThat(clusterConnection.getSpec().getParameters()).isNotEmpty();

        // when: a JSON patch sets the null, as a manifest with an empty value does
        var patched = kubernetesClient
                .resources(ClusterConnection.class)
                .inNamespace(namespace)
                .withName(name)
                .patch(
                        PatchContext.of(PatchType.JSON),
                        "[{\"op\":\"add\",\"path\":\"/spec/parameters\",\"value\":null}]");

        var generation = patched.getMetadata().getGeneration();

        // precondition: the API server replaces the null with the CRD default, an empty map
        var stored = kubernetesClient
                .genericKubernetesResources(patched.getApiVersion(), patched.getKind())
                .inNamespace(namespace)
                .withName(name)
                .get();

        var storedSpec = (Map<?, ?>)
                Objects.requireNonNull(stored.getAdditionalProperties().get("spec"));
        assertThat(storedSpec.get("parameters")).isEqualTo(Map.of());

        // then
        //noinspection ConstantConditions
        var reconciled = kubernetesClient
                .resources(ClusterConnection.class)
                .inNamespace(namespace)
                .withName(name)
                .waitUntilCondition(
                        c -> c.getStatus() != null && c.getStatus().getObservedGeneration() >= generation,
                        5,
                        TimeUnit.SECONDS);

        assertThat(reconciled.getStatus().getPhase()).isEqualTo(CRPhase.READY);

        // and: a resource that uses the ClusterConnection reads it without its parameters
        var schema = given.one()
                .schema()
                .withClusterConnectionName(name)
                .withDatabase(reconciled.getSpec().getDatabase())
                .withReclaimPolicy(DELETE)
                .returnFirst();

        assertThat(schema.getStatus().getPhase()).isEqualTo(CRPhase.READY);
    }

    @Test
    @DisplayName("The test PostgreSQL server should match test.postgresql-major-version")
    void testDatabase_matchesConfiguredMajorVersion() {
        // given
        var clusterConnection = given.one().clusterConnection().returnFirst();

        // when / then
        assertThat(clusterConnection.getStatus().getPhase()).isEqualTo(CRPhase.READY);
        if (ConfigUtils.getProfiles().stream().anyMatch(profile -> profile.startsWith("test-pg"))) {
            assertThat(composeDatabasePort).contains(clusterConnection.getSpec().getPort());
        } else {
            assertThat(composeDatabasePort).isEmpty();
        }
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection)) {
            var actualMajorVersion =
                    dsl.connectionResult(connection -> connection.getMetaData().getDatabaseMajorVersion());

            assertThat(actualMajorVersion).isEqualTo(expectedMajorVersion);
        }
    }

    private ClusterConnection applyClusterConnection(ClusterConnection clusterConnection) {
        var namespace = kubernetesClient.getNamespace();

        clusterConnection.getMetadata().setManagedFields(null);
        clusterConnection.getMetadata().setResourceVersion(null);

        var applied = kubernetesClient
                .resources(ClusterConnection.class)
                .inNamespace(namespace)
                .resource(clusterConnection)
                .serverSideApply();

        var generation = applied.getMetadata().getGeneration();

        //noinspection ConstantConditions
        return kubernetesClient
                .resources(ClusterConnection.class)
                .inNamespace(namespace)
                .withName(applied.getMetadata().getName())
                .waitUntilCondition(
                        c -> c.getStatus() != null && c.getStatus().getObservedGeneration() >= generation,
                        5,
                        TimeUnit.SECONDS);
    }

    private static void assertThatClusterConnectionHasExpectedStatus(
            ClusterConnection clusterConnection, CRStatus expectedStatus, OffsetDateTime now) {
        assertThat(clusterConnection)
                .isNotNull()
                .extracting(ClusterConnection::getStatus)
                .satisfies(status -> {
                    assertThat(status.getLastProbeTime()).isCloseTo(now, within(5, ChronoUnit.SECONDS));
                    assertThat(status.getLastPhaseTransitionTime()).isCloseTo(now, within(5, ChronoUnit.SECONDS));
                })
                .usingRecursiveComparison()
                .ignoringFields("lastProbeTime", "lastPhaseTransitionTime")
                .isEqualTo(expectedStatus);
    }

    private static CRStatus getInitialClusterConnectionStatus(ClusterConnection clusterConnection) {
        return new CRStatus()
                .setName(clusterConnection.getName())
                .updatePhase(CRPhase.READY)
                .setObservedGeneration(1L);
    }
}
