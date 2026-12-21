package it.aboutbits.postgresql.crd.defaultprivilege;

import static it.aboutbits.postgresql._support.testdata.base.TestUtil.breakClusterConnection;
import static it.aboutbits.postgresql._support.testdata.base.TestUtil.dropDatabase;
import static it.aboutbits.postgresql._support.testdata.base.TestUtil.restoreClusterConnection;
import static it.aboutbits.postgresql.core.Privilege.CREATE;
import static it.aboutbits.postgresql.core.Privilege.EXECUTE;
import static it.aboutbits.postgresql.core.Privilege.MAINTAIN;
import static it.aboutbits.postgresql.core.Privilege.SELECT;
import static it.aboutbits.postgresql.core.Privilege.USAGE;
import static it.aboutbits.postgresql.core.ReclaimPolicy.DELETE;
import static it.aboutbits.postgresql.core.SQLUtil.PUBLIC_ROLE;
import static it.aboutbits.postgresql.crd.defaultprivilege.DefaultPrivilegeObjectType.ROUTINE;
import static it.aboutbits.postgresql.crd.defaultprivilege.DefaultPrivilegeObjectType.SCHEMA;
import static it.aboutbits.postgresql.crd.defaultprivilege.DefaultPrivilegeObjectType.SEQUENCE;
import static it.aboutbits.postgresql.crd.defaultprivilege.DefaultPrivilegeObjectType.TABLE;
import static it.aboutbits.postgresql.crd.defaultprivilege.DefaultPrivilegeObjectType.TYPE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.jooq.impl.DSL.quotedName;
import static org.jooq.impl.DSL.val;

import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.condition.EnabledIfConfig;
import it.aboutbits.postgresql._support.testdata.base.TestUtil;
import it.aboutbits.postgresql._support.testdata.persisted.Given;
import it.aboutbits.postgresql._support.valuesource.BlankSource;
import it.aboutbits.postgresql.core.CRPhase;
import it.aboutbits.postgresql.core.CRStatus;
import it.aboutbits.postgresql.core.PostgreSQLContextFactory;
import it.aboutbits.postgresql.core.Privilege;
import it.aboutbits.postgresql.crd.clusterconnection.ClusterConnection;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.eclipse.microprofile.config.ConfigProvider;
import org.jooq.Name;
import org.jooq.QueryPart;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

@QuarkusTest
@RequiredArgsConstructor
@NullMarked
class DefaultPrivilegeReconcilerTest {
    private final Given given;

    private final DefaultPrivilegeService defaultPrivilegeService;
    private final PostgreSQLContextFactory postgreSQLContextFactory;

    private final KubernetesClient kubernetesClient;

    @BeforeEach
    void resetEnvironment() {
        TestUtil.resetEnvironment(kubernetesClient);
    }

    @Nested
    class CRDValidation {
        @Nested
        class FieldSize {
            @ParameterizedTest
            @BlankSource
            @DisplayName("Should fail when the database is a blank or empty String (CEL rule)")
            void failWhenDatabaseIsBlankOrEmptyString(String blankOrEmptyString) {
                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() ->
                                // given / when
                                given.one()
                                        .defaultPrivilege()
                                        .withDatabase(blankOrEmptyString)
                                        .withObjectType(SCHEMA)
                                        .withPrivileges(USAGE)
                                        .apply())
                        .withMessageContaining("The DefaultPrivilege database must not be empty.");
            }

            @ParameterizedTest
            @BlankSource
            @DisplayName("Should fail when the role is a blank or empty String (CEL rule)")
            void failWhenRoleIsBlankOrEmptyString(String blankOrEmptyString) {
                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() ->
                                // given / when
                                given.one()
                                        .defaultPrivilege()
                                        .withRole(blankOrEmptyString)
                                        .withObjectType(SCHEMA)
                                        .withPrivileges(USAGE)
                                        .apply())
                        .withMessageContaining("The DefaultPrivilege role must not be empty.");
            }

            @ParameterizedTest
            @BlankSource
            @DisplayName("Should fail when the owner is a blank or empty String (CEL rule)")
            void failWhenOwnerIsBlankOrEmptyString(String blankOrEmptyString) {
                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() ->
                                // given / when
                                given.one()
                                        .defaultPrivilege()
                                        .withOwner(blankOrEmptyString)
                                        .withObjectType(SCHEMA)
                                        .withPrivileges(USAGE)
                                        .apply())
                        .withMessageContaining("The DefaultPrivilege owner must not be empty.");
            }

            @Test
            @DisplayName("Should fail when the owner is public, as PUBLIC cannot own default privileges (CEL rule)")
            void failWhenOwnerIsPublic() {
                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() ->
                                // given / when
                                given.one()
                                        .defaultPrivilege()
                                        .withOwner(PUBLIC_ROLE)
                                        .withObjectType(SCHEMA)
                                        .withPrivileges(USAGE)
                                        .apply())
                        .withMessageContaining(
                                "The DefaultPrivilege owner cannot be public, as PUBLIC cannot own default privileges.");
            }

            @Test
            @DisplayName("Should accept the owner PUBLIC, as only the lower-case name public means the pseudo-role")
            void acceptWhenOwnerIsUpperCasePublic() {
                // given / when
                var defaultPrivilege = given.one()
                        .defaultPrivilege()
                        .withOwner("PUBLIC")
                        .withObjectType(SCHEMA)
                        .withPrivileges(USAGE)
                        .returnFirst();

                // then
                assertThat(defaultPrivilege.getSpec().getOwner()).isEqualTo("PUBLIC");

                // cleanup
                kubernetesClient
                        .resources(DefaultPrivilege.class)
                        .resource(defaultPrivilege)
                        .withTimeout(5, TimeUnit.SECONDS)
                        .delete();
            }

            @ParameterizedTest
            @BlankSource
            @DisplayName("Should fail when the schema is a blank or empty String (CEL rule)")
            void failWhenSchemaIsBlankOrEmptyString(String blankOrEmptyString) {
                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() ->
                                // given / when
                                given.one()
                                        .defaultPrivilege()
                                        .withSchema(blankOrEmptyString)
                                        .withObjectType(SCHEMA)
                                        .withPrivileges(USAGE)
                                        .apply())
                        .withMessageContaining("The DefaultPrivilege schema must not be empty.");
            }

            @Test
            @DisplayName("Should accept an empty privileges list, which revokes all default privileges of the role")
            void acceptWhenPrivilegesAreAnEmptyList() {
                // then
                assertThatNoException()
                        .isThrownBy(() ->
                                // given / when
                                given.one()
                                        .defaultPrivilege()
                                        .withObjectType(SCHEMA)
                                        .withPrivileges(List.of())
                                        .apply());
            }
        }

        @Nested
        class ImmutableFields {
            @Test
            @DisplayName("Should fail when the database changes (CEL rule)")
            void failWhenDatabaseChanges() {
                // given
                var item = given.one()
                        .defaultPrivilege()
                        .withObjectType(SCHEMA)
                        .withPrivileges(USAGE)
                        .returnFirst();

                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() -> {
                            // when
                            item.getSpec().setDatabase("new-database");

                            kubernetesClient
                                    .resources(DefaultPrivilege.class)
                                    .inNamespace(item.getMetadata().getNamespace())
                                    .withName(item.getMetadata().getName())
                                    .patch(item);
                        })
                        .withMessageContaining("The DefaultPrivilege database is immutable.");
            }

            @Test
            @DisplayName("Should fail when the role changes (CEL rule)")
            void failWhenRoleChanges() {
                // given
                var item = given.one()
                        .defaultPrivilege()
                        .withObjectType(SCHEMA)
                        .withPrivileges(USAGE)
                        .returnFirst();

                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() -> {
                            // when
                            item.getSpec().setRole("new-role");

                            kubernetesClient
                                    .resources(DefaultPrivilege.class)
                                    .inNamespace(item.getMetadata().getNamespace())
                                    .withName(item.getMetadata().getName())
                                    .patch(item);
                        })
                        .withMessageContaining("The DefaultPrivilege role is immutable.");
            }

            @Test
            @DisplayName("Should fail when the owner changes (CEL rule)")
            void failWhenOwnerChanges() {
                // given
                var item = given.one()
                        .defaultPrivilege()
                        .withObjectType(SCHEMA)
                        .withPrivileges(USAGE)
                        .returnFirst();

                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() -> {
                            // when
                            item.getSpec().setOwner("new-owner");

                            kubernetesClient
                                    .resources(DefaultPrivilege.class)
                                    .inNamespace(item.getMetadata().getNamespace())
                                    .withName(item.getMetadata().getName())
                                    .patch(item);
                        })
                        .withMessageContaining("The DefaultPrivilege owner is immutable.");
            }

            @Test
            @DisplayName("Should fail when the schema changes (CEL rule)")
            void failWhenSchemaChanges() {
                // given
                var item = given.one()
                        .defaultPrivilege()
                        .withObjectType(TABLE)
                        .withPrivileges(USAGE)
                        .returnFirst();

                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() -> {
                            // when
                            item.getSpec().setSchema("new-schema");

                            kubernetesClient
                                    .resources(DefaultPrivilege.class)
                                    .inNamespace(item.getMetadata().getNamespace())
                                    .withName(item.getMetadata().getName())
                                    .patch(item);
                        })
                        .withMessageContaining("The DefaultPrivilege schema is immutable.");
            }

            @Test
            @DisplayName("Should fail when the schema is removed (CEL rule)")
            void failWhenSchemaIsRemoved() {
                // given
                var item = given.one()
                        .defaultPrivilege()
                        .withObjectType(TABLE)
                        .withPrivileges(SELECT)
                        .returnFirst();

                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() -> {
                            // when
                            item.getSpec().setSchema(null);

                            kubernetesClient
                                    .resources(DefaultPrivilege.class)
                                    .inNamespace(item.getMetadata().getNamespace())
                                    .withName(item.getMetadata().getName())
                                    .patch(item);
                        })
                        .withMessageContaining("It cannot be added or removed");
            }

            @Test
            @DisplayName("Should fail when a schema is added to a global DefaultPrivilege (CEL rule)")
            void failWhenSchemaIsAdded() {
                // given
                var item = given.one()
                        .defaultPrivilege()
                        .withObjectType(TABLE)
                        .withoutSchema()
                        .withPrivileges(SELECT)
                        .returnFirst();

                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() -> {
                            // when
                            item.getSpec().setSchema("new-schema");

                            kubernetesClient
                                    .resources(DefaultPrivilege.class)
                                    .inNamespace(item.getMetadata().getNamespace())
                                    .withName(item.getMetadata().getName())
                                    .patch(item);
                        })
                        .withMessageContaining("It cannot be added or removed");
            }

            @Test
            @DisplayName("Should fail when the objectType changes (CEL rule)")
            void failWhenObjectTypeChanges() {
                // given
                var item = given.one()
                        .defaultPrivilege()
                        .withObjectType(SCHEMA)
                        .withPrivileges(USAGE)
                        .returnFirst();

                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() -> {
                            // when
                            item.getSpec().setObjectType(SEQUENCE);

                            kubernetesClient
                                    .resources(DefaultPrivilege.class)
                                    .inNamespace(item.getMetadata().getNamespace())
                                    .withName(item.getMetadata().getName())
                                    .patch(item);
                        })
                        .withMessageContaining("The DefaultPrivilege objectType is immutable.");
            }
        }

        @Nested
        class RelatedFields {
            @Test
            @DisplayName("Should fail when objectType is SCHEMA but schema is set (CEL rule)")
            void failWhenDatabaseHasSchema() {
                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() ->
                                // given / when
                                given.one()
                                        .defaultPrivilege()
                                        .withSchema("some-schema")
                                        .withObjectType(SCHEMA)
                                        .withPrivileges(USAGE)
                                        .returnFirst())
                        .withMessageContaining("The DefaultPrivilege schema must be not set if objectType is 'schema'");
            }

            @Test
            @DisplayName("Should reconcile to ERROR when privileges are invalid for objectType")
            void errorWhenInvalidPrivileges() {
                // given / when
                var defaultPrivilege = given.one()
                        .defaultPrivilege()
                        .withObjectType(SCHEMA)
                        // SELECT is not allowed for SCHEMA
                        .withPrivileges(SELECT)
                        .returnFirst();

                // then
                assertThat(defaultPrivilege)
                        .isNotNull()
                        .extracting(DefaultPrivilege::getStatus)
                        .satisfies(status -> {
                            assertThat(status.getPhase()).isEqualTo(CRPhase.ERROR);
                            assertThat(status.getMessage())
                                    .startsWith(
                                            "DefaultPrivilege contains invalid privileges for the specified objectType")
                                    .contains("[resource=%s/%s,"
                                            .formatted(
                                                    defaultPrivilege
                                                            .getMetadata()
                                                            .getNamespace(),
                                                    defaultPrivilege
                                                            .getMetadata()
                                                            .getName()))
                                    .contains(", spec.objectType=")
                                    .contains(", invalidPrivileges=")
                                    .contains(", allowedPrivileges=");
                        });
            }

            @Test
            @EnabledIfConfig(
                    named = "test.postgresql-major-version",
                    matches = "15|16",
                    disabledReason = "PostgreSQL 15 and 16 do not support the MAINTAIN privilege")
            @DisplayName(
                    "Should reconcile to ERROR when the PostgreSQL version does not support the MAINTAIN table privilege")
            void errorWhenUnsupportedMaintainTablePrivilege() {
                // given
                var clusterConnectionMain = given.one().clusterConnection().returnFirst();

                var database = given.one()
                        .database()
                        .withClusterConnectionName(
                                clusterConnectionMain.getMetadata().getName())
                        .withReclaimPolicy(DELETE)
                        .returnFirst();

                var clusterConnectionDb = given.one()
                        .clusterConnection()
                        .withDatabase(database.getSpec().getName())
                        .returnFirst();

                var schema = given.one()
                        .schema()
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(database.getSpec().getName())
                        .withReclaimPolicy(DELETE)
                        .returnFirst();

                var role = given.one()
                        .role()
                        .withClusterConnectionName(
                                clusterConnectionMain.getMetadata().getName())
                        .returnFirst();

                // when
                var defaultPrivilege = given.one()
                        .defaultPrivilege()
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(database.getSpec().getName())
                        .withSchema(schema.getSpec().getName())
                        .withRole(role.getSpec().getName())
                        .withObjectType(TABLE)
                        .withPrivileges(MAINTAIN)
                        .returnFirst();

                // then
                assertThat(defaultPrivilege)
                        .isNotNull()
                        .extracting(DefaultPrivilege::getStatus)
                        .satisfies(status -> {
                            assertThat(status.getPhase()).isEqualTo(CRPhase.ERROR);
                            assertThat(status.getMessage())
                                    .startsWith("The following privileges require a newer PostgreSQL version (current:")
                                    .contains("{MAINTAIN=17}");
                        });
            }
        }
    }

    @Nested
    class SchemaTests {
        @Test
        @DisplayName("Should grant and revoke default privileges on schema")
        void defaultPrivilegeOnSchema() {
            // given
            var now = OffsetDateTime.now(ZoneOffset.UTC);

            var clusterConnectionMain = given.one().clusterConnection().returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            // To create a Schema in the new database, we need a ClusterConnection pointing to it
            var clusterConnectionDb = given.one()
                    .clusterConnection()
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            // when
            var defaultPrivilege = given.one()
                    .defaultPrivilege()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withRole(role.getSpec().getName())
                    .withObjectType(SCHEMA)
                    .withPrivileges(USAGE)
                    .returnFirst();

            // then
            var expectedStatus =
                    new CRStatus().setName("").updatePhase(CRPhase.READY).setObservedGeneration(1L);

            assertThatDefaultPrivilegeHasStatus(defaultPrivilege, expectedStatus, now);

            assertThatDefaultPrivileges(clusterConnectionDb, defaultPrivilege, Set.of(USAGE));

            // given: grant all default privileges change
            var spec = defaultPrivilege.getSpec();
            var expectedPrivileges = SCHEMA.privileges();
            var initialGeneration = defaultPrivilege.getStatus().getObservedGeneration();

            spec.setPrivileges(expectedPrivileges);

            // when
            applyDefaultPrivilege(
                    defaultPrivilege, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1);

            // then
            assertThatDefaultPrivileges(clusterConnectionDb, defaultPrivilege, Set.copyOf(expectedPrivileges));

            // given: DefaultPrivilege privileges change
            spec.setPrivileges(List.of(CREATE));

            // when
            applyDefaultPrivilege(
                    defaultPrivilege, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 2);

            // then
            assertThatDefaultPrivileges(clusterConnectionDb, defaultPrivilege, Set.of(CREATE));

            // when: DefaultPrivilege CR instance delete
            kubernetesClient
                    .resources(DefaultPrivilege.class)
                    .resource(defaultPrivilege)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoDefaultPrivileges(clusterConnectionDb, defaultPrivilege);
        }
    }

    @Nested
    class TableTests {
        @ParameterizedTest
        @MethodSource("provideAllSupportedPrivileges")
        @DisplayName("Should grant and revoke default privileges on table")
        void defaultPrivilegeOnTable(List<Privilege> allSupportedPrivileges) {
            // given
            var now = OffsetDateTime.now(ZoneOffset.UTC);

            var clusterConnectionMain = given.one().clusterConnection().returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var clusterConnectionDb = given.one()
                    .clusterConnection()
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            var schema = given.one()
                    .schema()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            // when
            var defaultPrivilege = given.one()
                    .defaultPrivilege()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withSchema(schema.getSpec().getName())
                    .withRole(role.getSpec().getName())
                    .withObjectType(TABLE)
                    .withPrivileges(SELECT)
                    .returnFirst();

            // then
            var expectedStatus =
                    new CRStatus().setName("").updatePhase(CRPhase.READY).setObservedGeneration(1L);

            assertThatDefaultPrivilegeHasStatus(defaultPrivilege, expectedStatus, now);

            assertThatDefaultPrivileges(clusterConnectionDb, defaultPrivilege, Set.of(SELECT));

            // given: grant all default privileges change
            var spec = defaultPrivilege.getSpec();
            var expectedPrivileges = allSupportedPrivileges;
            var initialGeneration = defaultPrivilege.getStatus().getObservedGeneration();

            spec.setPrivileges(expectedPrivileges);

            // when
            applyDefaultPrivilege(
                    defaultPrivilege, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1);

            // then
            assertThatDefaultPrivileges(clusterConnectionDb, defaultPrivilege, Set.copyOf(expectedPrivileges));

            // given: DefaultPrivilege privileges change
            spec.setPrivileges(List.of(SELECT));

            // when
            applyDefaultPrivilege(
                    defaultPrivilege, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 2);

            // then
            assertThatDefaultPrivileges(clusterConnectionDb, defaultPrivilege, Set.of(SELECT));

            // when: DefaultPrivilege CR instance delete
            kubernetesClient
                    .resources(DefaultPrivilege.class)
                    .resource(defaultPrivilege)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoDefaultPrivileges(clusterConnectionDb, defaultPrivilege);
        }

        static Stream<List<Privilege>> provideAllSupportedPrivileges() {
            int version = ConfigProvider.getConfig().getValue("test.postgresql-major-version", Integer.class);

            return Stream.of(TABLE.privilegesSet().stream()
                    .filter(privilege ->
                            privilege.minimumPostgresVersion() == null || privilege.minimumPostgresVersion() <= version)
                    .toList());
        }
    }

    @Nested
    class SequenceTests {
        @Test
        @DisplayName("Should grant and revoke default privileges on sequence")
        void defaultPrivilegeOnSequence() {
            // given
            var now = OffsetDateTime.now(ZoneOffset.UTC);

            var clusterConnectionMain = given.one().clusterConnection().returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var clusterConnectionDb = given.one()
                    .clusterConnection()
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            var schema = given.one()
                    .schema()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            // when
            var defaultPrivilege = given.one()
                    .defaultPrivilege()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withSchema(schema.getSpec().getName())
                    .withRole(role.getSpec().getName())
                    .withObjectType(SEQUENCE)
                    .withPrivileges(USAGE)
                    .returnFirst();

            // then
            var expectedStatus =
                    new CRStatus().setName("").updatePhase(CRPhase.READY).setObservedGeneration(1L);

            assertThatDefaultPrivilegeHasStatus(defaultPrivilege, expectedStatus, now);

            assertThatDefaultPrivileges(clusterConnectionDb, defaultPrivilege, Set.of(USAGE));

            // given: grant all default privileges change
            var spec = defaultPrivilege.getSpec();
            var expectedPrivileges = SEQUENCE.privileges();
            var initialGeneration = defaultPrivilege.getStatus().getObservedGeneration();

            spec.setPrivileges(expectedPrivileges);

            // when
            applyDefaultPrivilege(
                    defaultPrivilege, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1);

            // then
            assertThatDefaultPrivileges(clusterConnectionDb, defaultPrivilege, Set.copyOf(expectedPrivileges));

            // given: DefaultPrivilege privileges change
            spec.setPrivileges(List.of(SELECT));

            // when
            applyDefaultPrivilege(
                    defaultPrivilege, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 2);

            // then
            assertThatDefaultPrivileges(clusterConnectionDb, defaultPrivilege, Set.of(SELECT));

            // when: DefaultPrivilege CR instance delete
            kubernetesClient
                    .resources(DefaultPrivilege.class)
                    .resource(defaultPrivilege)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoDefaultPrivileges(clusterConnectionDb, defaultPrivilege);
        }
    }

    @Nested
    class RoutineAndTypeTests {
        @ParameterizedTest
        @MethodSource("provideObjectTypesAndPrivileges")
        @DisplayName("Should grant and revoke default privileges on routines and types")
        void defaultPrivilegeOnRoutineAndType(DefaultPrivilegeObjectType objectType, Privilege privilege) {
            // given
            var now = OffsetDateTime.now(ZoneOffset.UTC);

            var clusterConnectionMain = given.one().clusterConnection().returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var clusterConnectionDb = given.one()
                    .clusterConnection()
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            var schema = given.one()
                    .schema()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            // when
            var defaultPrivilege = given.one()
                    .defaultPrivilege()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withSchema(schema.getSpec().getName())
                    .withRole(role.getSpec().getName())
                    .withObjectType(objectType)
                    .withPrivileges(privilege)
                    .returnFirst();

            // then
            var expectedStatus =
                    new CRStatus().setName("").updatePhase(CRPhase.READY).setObservedGeneration(1L);

            assertThatDefaultPrivilegeHasStatus(defaultPrivilege, expectedStatus, now);

            assertThatDefaultPrivileges(clusterConnectionDb, defaultPrivilege, Set.of(privilege));

            // when: DefaultPrivilege CR instance delete
            kubernetesClient
                    .resources(DefaultPrivilege.class)
                    .resource(defaultPrivilege)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoDefaultPrivileges(clusterConnectionDb, defaultPrivilege);
        }

        static Stream<Arguments> provideObjectTypesAndPrivileges() {
            return Stream.of(Arguments.of(ROUTINE, EXECUTE), Arguments.of(TYPE, USAGE));
        }
    }

    @Nested
    class GlobalAndPublicTests {
        @Test
        @DisplayName(
                "Should revoke the built-in global default EXECUTE of public on new routines, and not grant it back on delete")
        void revokeGlobalDefaultPrivilegeFromPublicOnRoutines() {
            // given
            var clusterConnectionMain = given.one().clusterConnection().returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var clusterConnectionDb = given.one()
                    .clusterConnection()
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            var owner = given.one()
                    .role()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .returnFirst()
                    .getSpec()
                    .getName();

            var databaseName = database.getSpec().getName();
            var ownerSchema = quotedName("test_owner_schema");

            var defaultPrivilegeName = "test-default-privilege-public-revoked";
            var defaultPrivileges =
                    kubernetesClient.resources(DefaultPrivilege.class).withName(defaultPrivilegeName);

            // The global entry stays when an assertion fails, so the finally restores it
            try {
                // when
                var defaultPrivilege = given.one()
                        .defaultPrivilege()
                        .withName(defaultPrivilegeName)
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(database.getSpec().getName())
                        .withOwner(owner)
                        .withoutSchema()
                        .withRole(PUBLIC_ROLE)
                        .withObjectType(ROUTINE)
                        .withPrivileges(List.of())
                        .returnFirst();

                // then
                assertThat(defaultPrivilege.getStatus().getPhase()).isEqualTo(CRPhase.READY);

                assertThatNoDefaultPrivileges(clusterConnectionDb, defaultPrivilege);

                execute(
                        clusterConnectionDb,
                        databaseName,
                        "create schema {0} authorization {1}",
                        ownerSchema,
                        quotedName(owner));
                createRoutineAsOwner(clusterConnectionDb, databaseName, owner, ownerSchema, "created_after_reconcile");

                assertThat(publicHasExecute(
                                clusterConnectionDb, databaseName, "\"test_owner_schema\".created_after_reconcile()"))
                        .isFalse();

                // when: DefaultPrivilege CR instance delete
                kubernetesClient
                        .resources(DefaultPrivilege.class)
                        .resource(defaultPrivilege)
                        .withTimeout(5, TimeUnit.SECONDS)
                        .delete();

                // then: a delete never restores the built-in default privileges
                assertThatNoDefaultPrivileges(clusterConnectionDb, defaultPrivilege);

                createRoutineAsOwner(clusterConnectionDb, databaseName, owner, ownerSchema, "created_after_delete");

                assertThat(publicHasExecute(
                                clusterConnectionDb, databaseName, "\"test_owner_schema\".created_after_delete()"))
                        .isFalse();
            } finally {
                // cleanup: delete the DefaultPrivilege, drop the schema and restore the built-in default privilege,
                // else PostgreSQL cannot drop the owner role
                defaultPrivileges.withTimeout(5, TimeUnit.SECONDS).delete();
                execute(clusterConnectionDb, databaseName, "drop schema if exists {0} cascade", ownerSchema);
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "alter default privileges for role {0} grant execute on routines to public",
                        quotedName(owner));
            }
        }

        @Test
        @DisplayName(
                "Should read the built-in global default USAGE of public on new types, and keep it when the DefaultPrivilege is deleted")
        void readAndKeepBuiltInGlobalDefaultPrivilegeOfPublicOnTypes() {
            // given
            var clusterConnectionMain = given.one().clusterConnection().returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var clusterConnectionDb = given.one()
                    .clusterConnection()
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            var owner = given.one()
                    .role()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .returnFirst()
                    .getSpec()
                    .getName();

            var databaseName = database.getSpec().getName();
            var ownerSchema = quotedName("test_owner_schema");

            var defaultPrivilegeName = "test-default-privilege-public-types";
            var defaultPrivileges =
                    kubernetesClient.resources(DefaultPrivilege.class).withName(defaultPrivilegeName);

            // The global entry stays when an assertion fails, so the finally restores it
            try {
                // when
                var defaultPrivilege = given.one()
                        .defaultPrivilege()
                        .withName(defaultPrivilegeName)
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(database.getSpec().getName())
                        .withOwner(owner)
                        .withoutSchema()
                        .withRole(PUBLIC_ROLE)
                        .withObjectType(TYPE)
                        .withPrivileges(USAGE)
                        .returnFirst();

                // then: the built-in default privilege already matches, so nothing changes
                assertThat(defaultPrivilege.getStatus().getPhase()).isEqualTo(CRPhase.READY);

                assertThatDefaultPrivileges(clusterConnectionDb, defaultPrivilege, Set.of(USAGE));

                execute(
                        clusterConnectionDb,
                        databaseName,
                        "create schema {0} authorization {1}",
                        ownerSchema,
                        quotedName(owner));
                createTypeAsOwner(clusterConnectionDb, databaseName, owner, ownerSchema, "created_before_delete");

                assertThat(publicHasTypeUsage(
                                clusterConnectionDb, databaseName, "\"test_owner_schema\".created_before_delete"))
                        .isTrue();

                // when: DefaultPrivilege CR instance delete
                kubernetesClient
                        .resources(DefaultPrivilege.class)
                        .resource(defaultPrivilege)
                        .withTimeout(5, TimeUnit.SECONDS)
                        .delete();

                // then: the delete never revokes a built-in default privilege of public
                assertThatDefaultPrivileges(clusterConnectionDb, defaultPrivilege, Set.of(USAGE));

                createTypeAsOwner(clusterConnectionDb, databaseName, owner, ownerSchema, "created_after_delete");

                assertThat(publicHasTypeUsage(
                                clusterConnectionDb, databaseName, "\"test_owner_schema\".created_after_delete"))
                        .isTrue();
            } finally {
                // cleanup: delete the DefaultPrivilege, drop the schema and restore the built-in default privilege,
                // else PostgreSQL cannot drop the owner role
                defaultPrivileges.withTimeout(5, TimeUnit.SECONDS).delete();
                execute(clusterConnectionDb, databaseName, "drop schema if exists {0} cascade", ownerSchema);
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "alter default privileges for role {0} grant usage on types to public",
                        quotedName(owner));
            }
        }

        @Test
        @DisplayName("Should grant and revoke global default privileges of a role on tables")
        void globalDefaultPrivilegeOnTables() {
            // given
            var clusterConnectionMain = given.one().clusterConnection().returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var clusterConnectionDb = given.one()
                    .clusterConnection()
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            // when
            var defaultPrivilege = given.one()
                    .defaultPrivilege()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withoutSchema()
                    .withRole(role.getSpec().getName())
                    .withObjectType(TABLE)
                    .withPrivileges(SELECT)
                    .returnFirst();

            // then
            assertThat(defaultPrivilege.getStatus().getPhase()).isEqualTo(CRPhase.READY);

            assertThatDefaultPrivileges(clusterConnectionDb, defaultPrivilege, Set.of(SELECT));

            // when: DefaultPrivilege CR instance delete
            kubernetesClient
                    .resources(DefaultPrivilege.class)
                    .resource(defaultPrivilege)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoDefaultPrivileges(clusterConnectionDb, defaultPrivilege);
        }

        @Test
        @DisplayName(
                "Should revoke the global default SELECT of public on tables on delete, as tables have no built-in default privileges of public")
        void globalDefaultPrivilegeOfPublicOnTablesRevokedOnDelete() {
            // given
            var clusterConnectionMain = given.one().clusterConnection().returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var clusterConnectionDb = given.one()
                    .clusterConnection()
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            var defaultPrivilegeName = "test-default-privilege-public-tables";
            var defaultPrivileges =
                    kubernetesClient.resources(DefaultPrivilege.class).withName(defaultPrivilegeName);

            try {
                // when
                var defaultPrivilege = given.one()
                        .defaultPrivilege()
                        .withName(defaultPrivilegeName)
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(database.getSpec().getName())
                        .withoutSchema()
                        .withRole(PUBLIC_ROLE)
                        .withObjectType(TABLE)
                        .withPrivileges(SELECT)
                        .returnFirst();

                // then
                assertThat(defaultPrivilege.getStatus().getPhase()).isEqualTo(CRPhase.READY);

                assertThatDefaultPrivileges(clusterConnectionDb, defaultPrivilege, Set.of(SELECT));

                // when: DefaultPrivilege CR instance delete
                defaultPrivileges.withTimeout(5, TimeUnit.SECONDS).delete();

                // then
                assertThatNoDefaultPrivileges(clusterConnectionDb, defaultPrivilege);
            } finally {
                // cleanup
                defaultPrivileges.withTimeout(5, TimeUnit.SECONDS).delete();
            }
        }

        @Test
        @DisplayName(
                "Should grant the built-in global default EXECUTE back to public after a revoke, and keep it on delete")
        void grantGlobalDefaultPrivilegeBackToPublicOnRoutines() {
            // given
            var clusterConnectionMain = given.one().clusterConnection().returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var clusterConnectionDb = given.one()
                    .clusterConnection()
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            var owner = given.one()
                    .role()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .returnFirst()
                    .getSpec()
                    .getName();

            var databaseName = database.getSpec().getName();
            var ownerSchema = quotedName("test_owner_schema");

            var defaultPrivilegeName = "test-default-privilege-public-back";
            var defaultPrivileges =
                    kubernetesClient.resources(DefaultPrivilege.class).withName(defaultPrivilegeName);

            // The global entry stays when an assertion fails, so the finally restores it
            try {
                var defaultPrivilege = given.one()
                        .defaultPrivilege()
                        .withName(defaultPrivilegeName)
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(database.getSpec().getName())
                        .withOwner(owner)
                        .withoutSchema()
                        .withRole(PUBLIC_ROLE)
                        .withObjectType(ROUTINE)
                        .withPrivileges(List.of())
                        .returnFirst();

                execute(
                        clusterConnectionDb,
                        databaseName,
                        "create schema {0} authorization {1}",
                        ownerSchema,
                        quotedName(owner));
                createRoutineAsOwner(clusterConnectionDb, databaseName, owner, ownerSchema, "created_while_revoked");

                assertThat(publicHasExecute(
                                clusterConnectionDb, databaseName, "\"test_owner_schema\".created_while_revoked()"))
                        .isFalse();

                // when: the privileges change back to the built-in EXECUTE
                var initialGeneration = defaultPrivilege.getStatus().getObservedGeneration();

                defaultPrivilege.getSpec().setPrivileges(List.of(EXECUTE));

                var updatedDefaultPrivilege = applyDefaultPrivilege(
                        defaultPrivilege, dp -> dp.getStatus().getObservedGeneration() >= initialGeneration + 1);

                // then
                assertThat(updatedDefaultPrivilege.getStatus().getPhase()).isEqualTo(CRPhase.READY);

                createRoutineAsOwner(clusterConnectionDb, databaseName, owner, ownerSchema, "created_after_restore");

                assertThat(publicHasExecute(
                                clusterConnectionDb, databaseName, "\"test_owner_schema\".created_after_restore()"))
                        .isTrue();

                // when
                kubernetesClient
                        .resources(DefaultPrivilege.class)
                        .resource(updatedDefaultPrivilege)
                        .withTimeout(5, TimeUnit.SECONDS)
                        .delete();

                // then: the delete never revokes a built-in default privilege of public
                createRoutineAsOwner(clusterConnectionDb, databaseName, owner, ownerSchema, "created_after_delete");

                assertThat(publicHasExecute(
                                clusterConnectionDb, databaseName, "\"test_owner_schema\".created_after_delete()"))
                        .isTrue();
            } finally {
                // cleanup: delete the DefaultPrivilege, drop the schema and restore the built-in default privilege,
                // else PostgreSQL cannot drop the owner role
                defaultPrivileges.withTimeout(5, TimeUnit.SECONDS).delete();
                execute(clusterConnectionDb, databaseName, "drop schema if exists {0} cascade", ownerSchema);
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "alter default privileges for role {0} grant execute on routines to public",
                        quotedName(owner));
            }
        }

        @Test
        @DisplayName(
                "Should give public EXECUTE on the new routines of a schema with a schema DefaultPrivilege, while a global one revokes it, and revoke it on delete")
        void schemaDefaultPrivilegeForPublicNextToGlobalRevoke() {
            // given
            var clusterConnectionMain = given.one().clusterConnection().returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var clusterConnectionDb = given.one()
                    .clusterConnection()
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            var owner = given.one()
                    .role()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .returnFirst()
                    .getSpec()
                    .getName();

            var databaseName = database.getSpec().getName();
            var grantedSchema = quotedName("test_granted_schema");
            var otherSchema = quotedName("test_other_schema");

            var globalDefaultPrivilegeName = "test-default-privilege-public-global";
            var globalDefaultPrivileges =
                    kubernetesClient.resources(DefaultPrivilege.class).withName(globalDefaultPrivilegeName);

            // The global entry stays when an assertion fails, so the finally restores it
            try {
                var globalDefaultPrivilege = given.one()
                        .defaultPrivilege()
                        .withName(globalDefaultPrivilegeName)
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(database.getSpec().getName())
                        .withOwner(owner)
                        .withoutSchema()
                        .withRole(PUBLIC_ROLE)
                        .withObjectType(ROUTINE)
                        .withPrivileges(List.of())
                        .returnFirst();

                execute(
                        clusterConnectionDb,
                        databaseName,
                        "create schema {0} authorization {1}",
                        grantedSchema,
                        quotedName(owner));
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "create schema {0} authorization {1}",
                        otherSchema,
                        quotedName(owner));

                // when
                var schemaDefaultPrivilege = given.one()
                        .defaultPrivilege()
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withOwner(owner)
                        .withSchema("test_granted_schema")
                        .withRole(PUBLIC_ROLE)
                        .withObjectType(ROUTINE)
                        .withPrivileges(EXECUTE)
                        .returnFirst();

                // then: a schema entry has no built-in EXECUTE, so the operator must grant it
                assertThat(globalDefaultPrivilege.getStatus().getPhase()).isEqualTo(CRPhase.READY);
                assertThat(schemaDefaultPrivilege.getStatus().getPhase()).isEqualTo(CRPhase.READY);

                createRoutineAsOwner(clusterConnectionDb, databaseName, owner, grantedSchema, "calc");
                createRoutineAsOwner(clusterConnectionDb, databaseName, owner, otherSchema, "calc");

                assertThat(publicHasExecute(clusterConnectionDb, databaseName, "\"test_granted_schema\".calc()"))
                        .isTrue();
                assertThat(publicHasExecute(clusterConnectionDb, databaseName, "\"test_other_schema\".calc()"))
                        .isFalse();

                // when
                kubernetesClient
                        .resources(DefaultPrivilege.class)
                        .resource(schemaDefaultPrivilege)
                        .withTimeout(5, TimeUnit.SECONDS)
                        .delete();

                // then: an entry of a schema has no built-in default privileges, so its delete revokes EXECUTE
                assertThatNoDefaultPrivileges(clusterConnectionDb, schemaDefaultPrivilege);

                createRoutineAsOwner(clusterConnectionDb, databaseName, owner, grantedSchema, "created_after_delete");

                assertThat(publicHasExecute(
                                clusterConnectionDb, databaseName, "\"test_granted_schema\".created_after_delete()"))
                        .isFalse();
            } finally {
                // cleanup: delete the global DefaultPrivilege, drop the schemas and restore the built-in default
                // privilege, else PostgreSQL cannot drop the owner role
                globalDefaultPrivileges.withTimeout(5, TimeUnit.SECONDS).delete();
                execute(clusterConnectionDb, databaseName, "drop schema if exists {0} cascade", grantedSchema);
                execute(clusterConnectionDb, databaseName, "drop schema if exists {0} cascade", otherSchema);
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "alter default privileges for role {0} grant execute on routines to public",
                        quotedName(owner));
            }
        }
    }

    @Nested
    class OwnerAsRoleTests {
        @Test
        @DisplayName("Should not change the default privileges of an owner on its own new objects, also on delete")
        void keepDefaultPrivilegesOfOwner() {
            // given
            var clusterConnectionMain = given.one().clusterConnection().returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var clusterConnectionDb = given.one()
                    .clusterConnection()
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            var owner = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var reader = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var ownerName = owner.getSpec().getName();

            // The default privilege of another role makes PostgreSQL store the global row, with the owner's own entry
            var readerDefaultPrivilege = given.one()
                    .defaultPrivilege()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withOwner(ownerName)
                    .withRole(reader.getSpec().getName())
                    .withObjectType(SCHEMA)
                    .withPrivileges(USAGE)
                    .returnFirst();

            assertThat(readerDefaultPrivilege.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(ownerHasDefaultSchemaPrivilege(clusterConnectionDb, databaseName, ownerName, "CREATE"))
                    .isTrue();

            // when
            var ownerDefaultPrivilege = given.one()
                    .defaultPrivilege()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withOwner(ownerName)
                    .withRole(ownerName)
                    .withObjectType(SCHEMA)
                    .withPrivileges(USAGE)
                    .returnFirst();

            // then
            assertThat(ownerDefaultPrivilege.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(ownerDefaultPrivilege.getStatus().getMessage())
                    .startsWith("The role is the owner, so the Operator does not manage its default privileges");
            assertThat(ownerHasDefaultSchemaPrivilege(clusterConnectionDb, databaseName, ownerName, "CREATE"))
                    .isTrue();

            // when
            kubernetesClient
                    .resources(DefaultPrivilege.class)
                    .resource(ownerDefaultPrivilege)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThat(ownerHasDefaultSchemaPrivilege(clusterConnectionDb, databaseName, ownerName, "USAGE"))
                    .isTrue();
            assertThat(ownerHasDefaultSchemaPrivilege(clusterConnectionDb, databaseName, ownerName, "CREATE"))
                    .isTrue();

            // cleanup
            kubernetesClient
                    .resources(DefaultPrivilege.class)
                    .resource(readerDefaultPrivilege)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();
        }

        @Test
        @DisplayName("Should reconcile to READY and delete without a ClusterConnection when the role is the owner")
        void readyWithoutClusterConnectionWhenRoleIsOwner() {
            // when
            var defaultPrivilege = given.one()
                    .defaultPrivilege()
                    .withClusterConnectionName("does-not-exist")
                    .withDatabase("does_not_exist")
                    .withOwner("owner_role")
                    .withRole("owner_role")
                    .withObjectType(SCHEMA)
                    .withPrivileges(USAGE)
                    .returnFirst();

            // then
            assertThat(defaultPrivilege.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(defaultPrivilege.getStatus().getMessage())
                    .startsWith("The role is the owner, so the Operator does not manage its default privileges");

            // when
            kubernetesClient
                    .resources(DefaultPrivilege.class)
                    .resource(defaultPrivilege)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThat(kubernetesClient
                            .resources(DefaultPrivilege.class)
                            .resource(defaultPrivilege)
                            .get())
                    .isNull();
        }
    }

    @Nested
    class ExactNameTests {
        @Test
        @DisplayName(
                "Should grant and revoke default privileges for the owner, role and schema with the exact names, not for their lower-case twins")
        void defaultPrivilegeWithExactNames() {
            // given
            var clusterConnectionMain = given.one().clusterConnection().returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var clusterConnectionDb = given.one()
                    .clusterConnection()
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var mainDatabaseName = clusterConnectionMain.getSpec().getDatabase();

            for (var name : List.of("Exact_Owner", "exact_owner", "Exact_Grantee", "exact_grantee")) {
                execute(clusterConnectionMain, mainDatabaseName, "drop role if exists {0}", quotedName(name));
                execute(clusterConnectionMain, mainDatabaseName, "create role {0}", quotedName(name));
            }
            execute(clusterConnectionDb, databaseName, "create schema {0}", quotedName("Reporting"));
            execute(clusterConnectionDb, databaseName, "create schema {0}", quotedName("reporting"));

            // when
            var defaultPrivilege = given.one()
                    .defaultPrivilege()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withOwner("Exact_Owner")
                    .withRole("Exact_Grantee")
                    .withSchema("Reporting")
                    .withObjectType(TABLE)
                    .withPrivileges(SELECT)
                    .returnFirst();

            // then
            assertThat(defaultPrivilege.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(hasDefaultTableSelect(
                            clusterConnectionDb, databaseName, "Exact_Owner", "Reporting", "Exact_Grantee"))
                    .isTrue();
            assertThat(hasDefaultTableSelect(
                            clusterConnectionDb, databaseName, "exact_owner", "reporting", "exact_grantee"))
                    .isFalse();

            // when
            kubernetesClient
                    .resources(DefaultPrivilege.class)
                    .resource(defaultPrivilege)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThat(hasDefaultTableSelect(
                            clusterConnectionDb, databaseName, "Exact_Owner", "Reporting", "Exact_Grantee"))
                    .isFalse();

            // cleanup
            execute(clusterConnectionDb, databaseName, "drop schema {0} cascade", quotedName("Reporting"));
            execute(clusterConnectionDb, databaseName, "drop schema {0} cascade", quotedName("reporting"));
            for (var name : List.of("Exact_Owner", "exact_owner", "Exact_Grantee", "exact_grantee")) {
                execute(clusterConnectionMain, mainDatabaseName, "drop role {0}", quotedName(name));
            }
        }

        @Test
        @DisplayName(
                "Should reconcile to ERROR and still delete the DefaultPrivilege when its role exists only in lower case")
        void deleteWhenRoleExistsOnlyInLowerCase() {
            // given
            var clusterConnectionMain = given.one().clusterConnection().returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var clusterConnectionDb = given.one()
                    .clusterConnection()
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var mainDatabaseName = clusterConnectionMain.getSpec().getDatabase();

            for (var name : List.of("Exact_Grantee", "exact_owner", "exact_grantee")) {
                execute(clusterConnectionMain, mainDatabaseName, "drop role if exists {0}", quotedName(name));
            }
            for (var name : List.of("exact_owner", "exact_grantee")) {
                execute(clusterConnectionMain, mainDatabaseName, "create role {0}", quotedName(name));
            }
            execute(clusterConnectionDb, databaseName, "create schema {0}", quotedName("reporting"));
            // The entry of the twin makes this test fail when the delete does not check that the role exists
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "alter default privileges for role {0} in schema {1} grant select on tables to {2}",
                    quotedName("exact_owner"),
                    quotedName("reporting"),
                    quotedName("exact_grantee"));

            // when
            var defaultPrivilege = given.one()
                    .defaultPrivilege()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withOwner("exact_owner")
                    .withRole("Exact_Grantee")
                    .withSchema("reporting")
                    .withObjectType(TABLE)
                    .withPrivileges(SELECT)
                    .returnFirst();

            // then
            assertThat(defaultPrivilege.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);

            // when
            kubernetesClient
                    .resources(DefaultPrivilege.class)
                    .resource(defaultPrivilege)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThat(kubernetesClient
                            .resources(DefaultPrivilege.class)
                            .resource(defaultPrivilege)
                            .get())
                    .isNull();
            assertThat(hasDefaultTableSelect(
                            clusterConnectionDb, databaseName, "exact_owner", "reporting", "exact_grantee"))
                    .isTrue();

            // cleanup
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "alter default privileges for role {0} in schema {1} revoke select on tables from {2}",
                    quotedName("exact_owner"),
                    quotedName("reporting"),
                    quotedName("exact_grantee"));
            execute(clusterConnectionDb, databaseName, "drop schema {0} cascade", quotedName("reporting"));
            for (var name : List.of("exact_owner", "exact_grantee")) {
                execute(clusterConnectionMain, mainDatabaseName, "drop role {0}", quotedName(name));
            }
        }

        @Test
        @DisplayName(
                "Should reconcile to ERROR and still delete the DefaultPrivilege when its owner exists only in lower case")
        void deleteWhenOwnerExistsOnlyInLowerCase() {
            // given
            var clusterConnectionMain = given.one().clusterConnection().returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var clusterConnectionDb = given.one()
                    .clusterConnection()
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var mainDatabaseName = clusterConnectionMain.getSpec().getDatabase();

            for (var name : List.of("Exact_Owner", "exact_owner", "exact_grantee")) {
                execute(clusterConnectionMain, mainDatabaseName, "drop role if exists {0}", quotedName(name));
            }
            for (var name : List.of("exact_owner", "exact_grantee")) {
                execute(clusterConnectionMain, mainDatabaseName, "create role {0}", quotedName(name));
            }
            execute(clusterConnectionDb, databaseName, "create schema {0}", quotedName("reporting"));
            // The entry of the twin makes this test fail when the delete does not check that the owner exists
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "alter default privileges for role {0} in schema {1} grant select on tables to {2}",
                    quotedName("exact_owner"),
                    quotedName("reporting"),
                    quotedName("exact_grantee"));

            // when
            var defaultPrivilege = given.one()
                    .defaultPrivilege()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withOwner("Exact_Owner")
                    .withRole("exact_grantee")
                    .withSchema("reporting")
                    .withObjectType(TABLE)
                    .withPrivileges(SELECT)
                    .returnFirst();

            // then
            assertThat(defaultPrivilege.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);

            // when
            kubernetesClient
                    .resources(DefaultPrivilege.class)
                    .resource(defaultPrivilege)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThat(kubernetesClient
                            .resources(DefaultPrivilege.class)
                            .resource(defaultPrivilege)
                            .get())
                    .isNull();
            assertThat(hasDefaultTableSelect(
                            clusterConnectionDb, databaseName, "exact_owner", "reporting", "exact_grantee"))
                    .isTrue();

            // cleanup
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "alter default privileges for role {0} in schema {1} revoke select on tables from {2}",
                    quotedName("exact_owner"),
                    quotedName("reporting"),
                    quotedName("exact_grantee"));
            execute(clusterConnectionDb, databaseName, "drop schema {0} cascade", quotedName("reporting"));
            for (var name : List.of("exact_owner", "exact_grantee")) {
                execute(clusterConnectionMain, mainDatabaseName, "drop role {0}", quotedName(name));
            }
        }

        @Test
        @DisplayName(
                "Should reconcile to ERROR and still delete the DefaultPrivilege when its schema exists only in lower case")
        void deleteWhenSchemaExistsOnlyInLowerCase() {
            // given
            var clusterConnectionMain = given.one().clusterConnection().returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var clusterConnectionDb = given.one()
                    .clusterConnection()
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var mainDatabaseName = clusterConnectionMain.getSpec().getDatabase();

            for (var name : List.of("exact_owner", "exact_grantee")) {
                execute(clusterConnectionMain, mainDatabaseName, "drop role if exists {0}", quotedName(name));
                execute(clusterConnectionMain, mainDatabaseName, "create role {0}", quotedName(name));
            }
            execute(clusterConnectionDb, databaseName, "create schema {0}", quotedName("reporting"));
            // The entry of the twin makes this test fail when the delete does not check that the schema exists
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "alter default privileges for role {0} in schema {1} grant select on tables to {2}",
                    quotedName("exact_owner"),
                    quotedName("reporting"),
                    quotedName("exact_grantee"));

            // when
            var defaultPrivilege = given.one()
                    .defaultPrivilege()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withOwner("exact_owner")
                    .withRole("exact_grantee")
                    .withSchema("Reporting")
                    .withObjectType(TABLE)
                    .withPrivileges(SELECT)
                    .returnFirst();

            // then
            assertThat(defaultPrivilege.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);

            // when
            kubernetesClient
                    .resources(DefaultPrivilege.class)
                    .resource(defaultPrivilege)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThat(kubernetesClient
                            .resources(DefaultPrivilege.class)
                            .resource(defaultPrivilege)
                            .get())
                    .isNull();
            assertThat(hasDefaultTableSelect(
                            clusterConnectionDb, databaseName, "exact_owner", "reporting", "exact_grantee"))
                    .isTrue();

            // cleanup
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "alter default privileges for role {0} in schema {1} revoke select on tables from {2}",
                    quotedName("exact_owner"),
                    quotedName("reporting"),
                    quotedName("exact_grantee"));
            execute(clusterConnectionDb, databaseName, "drop schema {0} cascade", quotedName("reporting"));
            for (var name : List.of("exact_owner", "exact_grantee")) {
                execute(clusterConnectionMain, mainDatabaseName, "drop role {0}", quotedName(name));
            }
        }
    }

    @Test
    @DisplayName(
            "When the ClusterConnection of an up-to-date DefaultPrivilege is back, the DefaultPrivilege should be reconciled to READY")
    void upToDateDefaultPrivilege_afterPendingClusterConnection_setsReady() {
        // given: a reconciled DefaultPrivilege
        var clusterConnectionMain = given.one().clusterConnection().returnFirst();

        var database = given.one()
                .database()
                .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                .withReclaimPolicy(DELETE)
                .returnFirst();

        // To create a Schema in the new database, we need a ClusterConnection pointing to it
        var clusterConnectionDb = given.one()
                .clusterConnection()
                .withDatabase(database.getSpec().getName())
                .returnFirst();

        var role = given.one()
                .role()
                .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                .returnFirst();

        var defaultPrivilege = given.one()
                .defaultPrivilege()
                .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                .withDatabase(database.getSpec().getName())
                .withRole(role.getSpec().getName())
                .withObjectType(SCHEMA)
                .withPrivileges(USAGE)
                .returnFirst();

        // and: the ClusterConnection is not available for a while, and a spec change starts a reconcile
        breakClusterConnection(kubernetesClient, clusterConnectionDb);
        defaultPrivilege.getSpec().setPrivileges(List.of(USAGE, CREATE));

        var pendingDefaultPrivilege =
                applyDefaultPrivilege(defaultPrivilege, dp -> dp.getStatus().getObservedGeneration() >= 2L);

        assertThat(pendingDefaultPrivilege.getStatus().getPhase()).isEqualTo(CRPhase.PENDING);

        // when: the ClusterConnection is available again, and the spec is back to the reconciled one
        restoreClusterConnection(kubernetesClient, clusterConnectionDb);
        defaultPrivilege.getSpec().setPrivileges(List.of(USAGE));

        var updatedDefaultPrivilege =
                applyDefaultPrivilege(defaultPrivilege, dp -> dp.getStatus().getObservedGeneration() >= 3L);

        // then
        assertThat(updatedDefaultPrivilege.getStatus().getPhase()).isEqualTo(CRPhase.READY);
        assertThat(updatedDefaultPrivilege.getStatus().getMessage()).isNull();
    }

    @Test
    @DisplayName(
            "When the database does not exist, the DefaultPrivilege should be in ERROR, and be READY after the database is created")
    void createDefaultPrivilege_missingDatabase_setsErrorThenReady() {
        // given
        var clusterConnection = given.one().clusterConnection().returnFirst();

        var databaseName = "test-default-privilege-missing-database";

        // when
        var defaultPrivilege = given.one()
                .defaultPrivilege()
                .withClusterConnectionName(clusterConnection.getMetadata().getName())
                .withDatabase(databaseName)
                .withObjectType(SCHEMA)
                .withPrivileges(USAGE)
                .returnFirst();

        // then
        assertThat(defaultPrivilege.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
        assertThat(defaultPrivilege.getStatus().getMessage())
                .isEqualTo("The database does not exist [resource=%s/%s, spec.database=%s]"
                        .formatted(
                                defaultPrivilege.getMetadata().getNamespace(),
                                defaultPrivilege.getMetadata().getName(),
                                databaseName));

        // when: the database is created, and a spec change triggers the next reconcile
        given.one()
                .database()
                .withClusterConnectionName(clusterConnection.getMetadata().getName())
                .withName(databaseName)
                .withReclaimPolicy(DELETE)
                .returnFirst();

        var generation = defaultPrivilege.getStatus().getObservedGeneration();

        defaultPrivilege.getSpec().setPrivileges(List.of(USAGE, CREATE));

        var updatedDefaultPrivilege =
                applyDefaultPrivilege(defaultPrivilege, d -> d.getStatus().getObservedGeneration() > generation);

        // then
        assertThat(updatedDefaultPrivilege.getStatus().getPhase()).isEqualTo(CRPhase.READY);
        assertThat(updatedDefaultPrivilege.getStatus().getMessage()).isNull();
    }

    @Test
    @DisplayName("When the database of a DefaultPrivilege no longer exists, the delete should finish")
    void deleteDefaultPrivilege_databaseGone_finishes() {
        // given
        var clusterConnection = given.one().clusterConnection().returnFirst();

        var database = given.one()
                .database()
                .withClusterConnectionName(clusterConnection.getMetadata().getName())
                .withReclaimPolicy(DELETE)
                .returnFirst();

        var defaultPrivilege = given.one()
                .defaultPrivilege()
                .withClusterConnectionName(clusterConnection.getMetadata().getName())
                .withDatabase(database.getSpec().getName())
                .withObjectType(SCHEMA)
                .withPrivileges(USAGE)
                .returnFirst();

        assertThat(defaultPrivilege.getStatus().getPhase()).isEqualTo(CRPhase.READY);

        dropDatabase(kubernetesClient, database);

        // when
        kubernetesClient
                .resources(DefaultPrivilege.class)
                .resource(defaultPrivilege)
                .withTimeout(5, TimeUnit.SECONDS)
                .delete();

        // then
        assertThat(kubernetesClient
                        .resources(DefaultPrivilege.class)
                        .resource(defaultPrivilege)
                        .get())
                .isNull();
    }

    private DefaultPrivilege applyDefaultPrivilege(
            DefaultPrivilege defaultPrivilege, Predicate<DefaultPrivilege> condition) {
        var namespace = kubernetesClient.getNamespace();

        defaultPrivilege.getMetadata().setManagedFields(null);
        defaultPrivilege.getMetadata().setResourceVersion(null);

        var applied = kubernetesClient
                .resources(DefaultPrivilege.class)
                .inNamespace(namespace)
                .resource(defaultPrivilege)
                .serverSideApply();

        return kubernetesClient
                .resources(DefaultPrivilege.class)
                .inNamespace(namespace)
                .withName(applied.getMetadata().getName())
                .waitUntilCondition(condition, 5, TimeUnit.SECONDS);
    }

    private void execute(ClusterConnection clusterConnection, String databaseName, String sql, QueryPart... parts) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            dsl.execute(sql, parts);
        }
    }

    /// Creates an enum type with the owner role as the current role, so that the default privileges of the owner apply.
    private void createTypeAsOwner(
            ClusterConnection clusterConnection, String databaseName, String owner, Name schema, String typeName) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            dsl.transaction(configuration -> {
                var tx = configuration.dsl();

                tx.execute("set local role {0}", quotedName(owner));
                tx.execute("create type {0}.{1} as enum ('a')", schema, quotedName(typeName));
            });
        }
    }

    /// Whether `PUBLIC` can use the type, as PostgreSQL itself reports it, independent of the reader of
    /// [DefaultPrivilegeService].
    private boolean publicHasTypeUsage(ClusterConnection clusterConnection, String databaseName, String type) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            return Objects.equals(
                    dsl.fetchValue("select pg_catalog.has_type_privilege('public', {0}::regtype, 'USAGE')", val(type)),
                    true);
        }
    }

    /// Creates a routine with the owner role as the current role, so that the default privileges of the owner apply.
    private void createRoutineAsOwner(
            ClusterConnection clusterConnection, String databaseName, String owner, Name schema, String routineName) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            dsl.transaction(configuration -> {
                var tx = configuration.dsl();

                tx.execute("set local role {0}", quotedName(owner));
                tx.execute(
                        "create function {0}.{1}() returns integer language sql as 'select 1'",
                        schema, quotedName(routineName));
            });
        }
    }

    /// Whether `PUBLIC` can execute the routine, as PostgreSQL itself reports it, independent of the reader of
    /// [DefaultPrivilegeService].
    private boolean publicHasExecute(ClusterConnection clusterConnection, String databaseName, String routine) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            return Objects.equals(
                    dsl.fetchValue(
                            "select pg_catalog.has_function_privilege('public', {0}::regprocedure, 'EXECUTE')",
                            val(routine)),
                    true);
        }
    }

    /// Whether `pg_default_acl` gives `role` the default privilege `SELECT` on the new tables of `owner` in `schema`,
    /// read with SQL independent of [DefaultPrivilegeService].
    private boolean hasDefaultTableSelect(
            ClusterConnection clusterConnection, String databaseName, String owner, String schema, String role) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            return Objects.equals(dsl.fetchValue("""
                            select exists (
                                select 1
                                from pg_catalog.pg_default_acl d
                                cross join pg_catalog.aclexplode(d.defaclacl) a
                                where d.defaclrole = pg_catalog.quote_ident({0})::regrole
                                  and d.defaclnamespace = pg_catalog.quote_ident({1})::regnamespace
                                  and d.defaclobjtype = 'r'
                                  and a.grantee = pg_catalog.quote_ident({2})::regrole
                                  and a.privilege_type = 'SELECT'
                            )
                            """, val(owner), val(schema), val(role)), true);
        }
    }

    /// Whether the global default privileges of `owner` on new schemas give the owner itself the privilege, read from
    /// `pg_default_acl` independent of [DefaultPrivilegeService].
    private boolean ownerHasDefaultSchemaPrivilege(
            ClusterConnection clusterConnection, String databaseName, String owner, String privilege) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            return Objects.equals(dsl.fetchValue("""
                            select exists (
                                select 1
                                from pg_catalog.pg_default_acl d
                                cross join pg_catalog.aclexplode(d.defaclacl) a
                                where d.defaclrole = pg_catalog.quote_ident({0})::regrole
                                  and d.defaclnamespace = 0
                                  and d.defaclobjtype = 'n'
                                  and a.grantee = d.defaclrole
                                  and a.privilege_type = {1}
                            )
                            """, val(owner), val(privilege)), true);
        }
    }

    private static void assertThatDefaultPrivilegeHasStatus(
            DefaultPrivilege defaultPrivilege, CRStatus expectedStatus, OffsetDateTime now) {
        assertThat(defaultPrivilege)
                .isNotNull()
                .extracting(DefaultPrivilege::getStatus)
                .satisfies(status -> {
                    assertThat(status.getLastProbeTime()).isAfter(now);
                    assertThat(status.getLastPhaseTransitionTime()).isAfter(now);
                })
                .usingRecursiveComparison()
                .ignoringFields("message", "lastProbeTime", "lastPhaseTransitionTime")
                .isEqualTo(expectedStatus);
    }

    private void assertThatDefaultPrivileges(
            ClusterConnection clusterConnection, DefaultPrivilege defaultPrivilege, Set<Privilege> expectedPrivileges) {
        var databaseName = defaultPrivilege.getSpec().getDatabase();

        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            var privileges = defaultPrivilegeService.determineCurrentDefaultPrivileges(dsl, defaultPrivilege.getSpec());

            assertThat(privileges).containsAll(expectedPrivileges);
        }
    }

    private void assertThatNoDefaultPrivileges(ClusterConnection clusterConnection, DefaultPrivilege defaultPrivilege) {
        var databaseName = defaultPrivilege.getSpec().getDatabase();

        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            var privileges = defaultPrivilegeService.determineCurrentDefaultPrivileges(dsl, defaultPrivilege.getSpec());

            assertThat(privileges).isEmpty();
        }
    }
}
