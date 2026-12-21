package it.aboutbits.postgresql.crd.grant;

import static it.aboutbits.postgresql._support.testdata.base.TestUtil.breakClusterConnection;
import static it.aboutbits.postgresql._support.testdata.base.TestUtil.deleteWithoutFinalizer;
import static it.aboutbits.postgresql._support.testdata.base.TestUtil.dropDatabase;
import static it.aboutbits.postgresql._support.testdata.base.TestUtil.restoreClusterConnection;
import static it.aboutbits.postgresql.core.Privilege.CONNECT;
import static it.aboutbits.postgresql.core.Privilege.CREATE;
import static it.aboutbits.postgresql.core.Privilege.EXECUTE;
import static it.aboutbits.postgresql.core.Privilege.INSERT;
import static it.aboutbits.postgresql.core.Privilege.MAINTAIN;
import static it.aboutbits.postgresql.core.Privilege.SELECT;
import static it.aboutbits.postgresql.core.Privilege.USAGE;
import static it.aboutbits.postgresql.core.ReclaimPolicy.DELETE;
import static it.aboutbits.postgresql.core.SQLUtil.PUBLIC_ROLE;
import static it.aboutbits.postgresql.crd.grant.GrantObjectType.DATABASE;
import static it.aboutbits.postgresql.crd.grant.GrantObjectType.ROUTINE;
import static it.aboutbits.postgresql.crd.grant.GrantObjectType.SCHEMA;
import static it.aboutbits.postgresql.crd.grant.GrantObjectType.SEQUENCE;
import static it.aboutbits.postgresql.crd.grant.GrantObjectType.TABLE;
import static it.aboutbits.postgresql.crd.grant.GrantObjectType.TYPE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.awaitility.Awaitility.await;
import static org.jooq.impl.DSL.quotedName;
import static org.jooq.impl.DSL.using;
import static org.jooq.impl.DSL.val;

import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.condition.EnabledIfConfig;
import it.aboutbits.postgresql._support.LogCapture;
import it.aboutbits.postgresql._support.testdata.base.TestUtil;
import it.aboutbits.postgresql._support.testdata.persisted.Given;
import it.aboutbits.postgresql._support.valuesource.BlankSource;
import it.aboutbits.postgresql.core.CRPhase;
import it.aboutbits.postgresql.core.CRStatus;
import it.aboutbits.postgresql.core.PostgreSQLContextFactory;
import it.aboutbits.postgresql.core.Privilege;
import it.aboutbits.postgresql.crd.clusterconnection.ClusterConnection;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.eclipse.microprofile.config.ConfigProvider;
import org.jooq.DSLContext;
import org.jooq.Name;
import org.jooq.QueryPart;
import org.jooq.SQLDialect;
import org.jooq.impl.SQLDataType;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

@QuarkusTest
@RequiredArgsConstructor
@NullMarked
class GrantReconcilerTest {
    private static final String NON_OWNER_ADMIN_ROLE = "test_grant_non_owner_admin";
    private static final String NON_OWNER_ADMIN_PASSWORD = "test-grant-non-owner-admin-password";
    private static final String GRANTOR_ROLE = "test_grant_grantor";
    private static final String SECOND_GRANTOR_ROLE = "test_grant_grantor_2";

    private static final String EXACT_ROLE = "Exact_Name_Role";
    private static final String EXACT_ROLE_TWIN = "exact_name_role";

    private final Given given;

    private final GrantService grantService;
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
                                        .grant()
                                        .withDatabase(blankOrEmptyString)
                                        .withObjectType(SCHEMA)
                                        .withPrivileges(USAGE)
                                        .apply())
                        .withMessageContaining("The Grant database must not be empty.");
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
                                        .grant()
                                        .withRole(blankOrEmptyString)
                                        .withObjectType(SCHEMA)
                                        .withPrivileges(USAGE)
                                        .apply())
                        .withMessageContaining("The Grant role must not be empty.");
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
                                        .grant()
                                        .withSchema(blankOrEmptyString)
                                        .withObjectType(SCHEMA)
                                        .withPrivileges(USAGE)
                                        .apply())
                        .withMessageContaining("The Grant schema must not be empty.");
            }

            @Test
            @DisplayName("Should accept an empty privileges list, which revokes all privileges of the role")
            void acceptWhenPrivilegesAreAnEmptyList() {
                // then
                assertThatNoException()
                        .isThrownBy(() ->
                                // given / when
                                given.one()
                                        .grant()
                                        .withObjectType(DATABASE)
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
                        .grant()
                        .withObjectType(SCHEMA)
                        .withPrivileges(USAGE)
                        .returnFirst();

                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() -> {
                            // when
                            item.getSpec().setDatabase("new-database");

                            kubernetesClient
                                    .resources(Grant.class)
                                    .inNamespace(item.getMetadata().getNamespace())
                                    .withName(item.getMetadata().getName())
                                    .patch(item);
                        })
                        .withMessageContaining("The Grant database is immutable.");
            }

            @Test
            @DisplayName("Should fail when the role changes (CEL rule)")
            void failWhenRoleChanges() {
                // given
                var item = given.one()
                        .grant()
                        .withObjectType(SCHEMA)
                        .withPrivileges(USAGE)
                        .returnFirst();

                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() -> {
                            // when
                            item.getSpec().setRole("new-role");

                            kubernetesClient
                                    .resources(Grant.class)
                                    .inNamespace(item.getMetadata().getNamespace())
                                    .withName(item.getMetadata().getName())
                                    .patch(item);
                        })
                        .withMessageContaining("The Grant role is immutable.");
            }

            @Test
            @DisplayName("Should fail when the schema changes (CEL rule)")
            void failWhenSchemaChanges() {
                // given
                var item = given.one()
                        .grant()
                        .withObjectType(SCHEMA)
                        .withPrivileges(USAGE)
                        .returnFirst();

                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() -> {
                            // when
                            item.getSpec().setSchema("new-schema");

                            kubernetesClient
                                    .resources(Grant.class)
                                    .inNamespace(item.getMetadata().getNamespace())
                                    .withName(item.getMetadata().getName())
                                    .patch(item);
                        })
                        .withMessageContaining("The Grant schema is immutable.");
            }

            @Test
            @DisplayName("Should fail when the objectType changes (CEL rule)")
            void failWhenObjectTypeChanges() {
                // given
                var item = given.one()
                        .grant()
                        .withObjectType(SCHEMA)
                        .withPrivileges(USAGE)
                        .returnFirst();

                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() -> {
                            // when
                            item.getSpec().setObjectType(SEQUENCE);

                            kubernetesClient
                                    .resources(Grant.class)
                                    .inNamespace(item.getMetadata().getNamespace())
                                    .withName(item.getMetadata().getName())
                                    .patch(item);
                        })
                        .withMessageContaining("The Grant objectType is immutable.");
            }
        }

        @Nested
        class RelatedFields {
            @Test
            @DisplayName("Should fail when objectType is DATABASE but schema is set (CEL rule)")
            void failWhenDatabaseHasSchema() {
                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() ->
                                // given / when
                                given.one()
                                        .grant()
                                        .withSchema("some-schema")
                                        .withObjectType(DATABASE)
                                        .withPrivileges(CONNECT)
                                        .returnFirst())
                        .withMessageContaining("The Grant schema must be not set if objectType is 'database'");
            }

            @Test
            @DisplayName("Should fail when objectType is DATABASE but objects has items (CEL rule)")
            void failWhenDatabaseHasObjects() {
                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() ->
                                // given / when
                                given.one()
                                        .grant()
                                        .withObjectType(DATABASE)
                                        .withObjects("some_object", "other_object")
                                        .withPrivileges(CONNECT)
                                        .returnFirst())
                        .withMessageContaining(
                                "The Grant objects must be not set if objectType is 'database' or 'schema', for all other objectType's a list is required.");
            }

            @Test
            @DisplayName("Should fail when objectType is SCHEMA but objects has items (CEL rule)")
            void failWhenSchemaHasObjects() {
                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() ->
                                // given / when
                                given.one()
                                        .grant()
                                        .withObjectType(SCHEMA)
                                        .withObjects("some_object", "other_object")
                                        .withPrivileges(USAGE)
                                        .returnFirst())
                        .withMessageContaining(
                                "The Grant objects must be not set if objectType is 'database' or 'schema', for all other objectType's a list is required.");
            }

            @Test
            @DisplayName("Should reconcile to ERROR when privileges are invalid for objectType")
            void errorWhenInvalidPrivileges() {
                // given / when
                var grant = given.one()
                        .grant()
                        .withObjectType(SCHEMA)
                        // SELECT is not allowed for SCHEMA
                        .withPrivileges(SELECT)
                        .returnFirst();

                // then
                assertThat(grant).isNotNull().extracting(Grant::getStatus).satisfies(status -> {
                    assertThat(status.getPhase()).isEqualTo(CRPhase.ERROR);
                    assertThat(status.getMessage())
                            .startsWith("Grant contains invalid privileges for the specified objectType")
                            .contains("[resource=%s/%s,"
                                    .formatted(
                                            grant.getMetadata().getNamespace(),
                                            grant.getMetadata().getName()))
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

                var tableName = "test_table";
                createTable(
                        clusterConnectionDb,
                        database.getSpec().getName(),
                        schema.getSpec().getName(),
                        tableName);

                // when
                var grant = given.one()
                        .grant()
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(database.getSpec().getName())
                        .withSchema(schema.getSpec().getName())
                        .withRole(role.getSpec().getName())
                        .withObjectType(TABLE)
                        .withObjects(tableName)
                        .withPrivileges(MAINTAIN)
                        .returnFirst();

                // then
                assertThat(grant).isNotNull().extracting(Grant::getStatus).satisfies(status -> {
                    assertThat(status.getPhase()).isEqualTo(CRPhase.ERROR);
                    assertThat(status.getMessage())
                            .startsWith("The following privileges require a newer PostgreSQL version (current:")
                            .contains("{MAINTAIN=17}");
                });

                // cleanup
                deleteTable(
                        clusterConnectionDb,
                        database.getSpec().getName(),
                        schema.getSpec().getName(),
                        tableName);
            }
        }
    }

    @Nested
    class DatabaseTests {
        @Test
        @DisplayName("Should grant and revoke privileges on database")
        void grantOnDatabase() {
            // given
            var now = OffsetDateTime.now(ZoneOffset.UTC);

            var clusterConnection = given.one().clusterConnection().returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(clusterConnection.getMetadata().getName())
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnection.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnection.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withRole(role.getSpec().getName())
                    .withObjectType(DATABASE)
                    .withPrivileges(CONNECT)
                    .returnFirst();

            // then
            var expectedStatus =
                    new CRStatus().setName("").updatePhase(CRPhase.READY).setObservedGeneration(1L);

            assertThatGrantHasStatus(grant, expectedStatus, now);

            assertThatPrivileges(clusterConnection, grant, grant.getSpec().getDatabase(), Set.of(CONNECT));

            // given: grant all privileges change
            var spec = grant.getSpec();
            var expectedPrivileges = DATABASE.privileges();
            var initialGeneration = grant.getStatus().getObservedGeneration();

            spec.setPrivileges(expectedPrivileges);

            // when
            applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1);

            // then
            assertThatPrivileges(
                    clusterConnection, grant, grant.getSpec().getDatabase(), Set.copyOf(expectedPrivileges));

            // given: grant privileges change
            spec.setPrivileges(List.of(CONNECT));

            // when
            applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 2);

            // then
            assertThatPrivileges(clusterConnection, grant, grant.getSpec().getDatabase(), Set.of(CONNECT));

            // when: grant CR instance delete
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoPrivileges(clusterConnection, grant, grant.getSpec().getDatabase());
        }
    }

    @Nested
    class SchemaTests {
        @Test
        @DisplayName("Should grant and revoke privileges on schema")
        void grantOnSchema() {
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
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withSchema(schema.getSpec().getName())
                    .withRole(role.getSpec().getName())
                    .withObjectType(SCHEMA)
                    .withPrivileges(USAGE)
                    .returnFirst();

            // then
            var schemaName = Objects.requireNonNull(grant.getSpec().getSchema());

            var expectedStatus =
                    new CRStatus().setName("").updatePhase(CRPhase.READY).setObservedGeneration(1L);

            assertThatGrantHasStatus(grant, expectedStatus, now);

            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    Objects.requireNonNull(grant.getSpec().getSchema()),
                    Set.of(USAGE));

            // given: grant all privileges change
            var spec = grant.getSpec();
            var expectedPrivileges = SCHEMA.privileges();
            var initialGeneration = grant.getStatus().getObservedGeneration();

            spec.setPrivileges(expectedPrivileges);

            // when
            applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1);

            // then
            assertThatPrivileges(clusterConnectionDb, grant, schemaName, Set.copyOf(expectedPrivileges));

            // given: grant privileges change
            spec.setPrivileges(List.of(CREATE));

            // when
            applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 2);

            // then
            assertThatPrivileges(clusterConnectionDb, grant, schemaName, Set.of(CREATE));

            // when: grant CR instance delete
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoPrivileges(clusterConnectionDb, grant, schemaName);
        }
    }

    @Nested
    class TableTests {
        @ParameterizedTest
        @MethodSource("provideAllSupportedPrivileges")
        @DisplayName("Should grant and revoke privileges on table")
        void grantOnTable(List<Privilege> allSupportedPrivileges) {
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

            var tableName = "test_table";
            createTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName);

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withSchema(schema.getSpec().getName())
                    .withRole(role.getSpec().getName())
                    .withObjectType(TABLE)
                    .withObjects(tableName)
                    .withPrivileges(SELECT)
                    .returnFirst();

            // then
            var expectedStatus =
                    new CRStatus().setName("").updatePhase(CRPhase.READY).setObservedGeneration(1L);

            assertThatGrantHasStatus(grant, expectedStatus, now);

            assertThatPrivileges(clusterConnectionDb, grant, tableName, Set.of(SELECT));

            // given: grant all privileges change
            var spec = grant.getSpec();
            var expectedPrivileges = allSupportedPrivileges;
            var initialGeneration = grant.getStatus().getObservedGeneration();

            spec.setPrivileges(expectedPrivileges);

            // when
            applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1);

            // then
            assertThatPrivileges(clusterConnectionDb, grant, tableName, Set.copyOf(expectedPrivileges));

            // given: grant privileges change
            spec.setPrivileges(List.of(SELECT));

            // when
            applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 2);

            // then
            assertThatPrivileges(clusterConnectionDb, grant, tableName, Set.of(SELECT));

            // when: grant CR instance delete
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoPrivileges(clusterConnectionDb, grant, tableName);

            // cleanup
            deleteTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName);
        }

        @ParameterizedTest
        @MethodSource("provideAllSupportedPrivileges")
        @DisplayName("Should grant and revoke privileges on all tables")
        void grantOnAllTables(List<Privilege> allSupportedPrivileges) {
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

            var tableName1 = "test_table_1";
            var tableName2 = "test_table_2";
            createTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName1);
            createTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName2);

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withSchema(schema.getSpec().getName())
                    .withRole(role.getSpec().getName())
                    .withObjectType(TABLE)
                    .withObjects(List.of())
                    .withPrivileges(SELECT)
                    .returnFirst();

            // then
            var expectedStatus =
                    new CRStatus().setName("").updatePhase(CRPhase.READY).setObservedGeneration(1L);

            assertThatGrantHasStatus(grant, expectedStatus, now);

            assertThatPrivileges(clusterConnectionDb, grant, tableName1, Set.of(SELECT));
            assertThatPrivileges(clusterConnectionDb, grant, tableName2, Set.of(SELECT));

            // given: grant all privileges change
            var spec = grant.getSpec();
            var expectedPrivileges = allSupportedPrivileges;
            var initialGeneration = grant.getStatus().getObservedGeneration();

            spec.setPrivileges(allSupportedPrivileges);

            // when
            applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1);

            // then
            assertThatPrivileges(clusterConnectionDb, grant, tableName1, Set.copyOf(expectedPrivileges));
            assertThatPrivileges(clusterConnectionDb, grant, tableName2, Set.copyOf(expectedPrivileges));

            // given: grant privileges change
            spec.setPrivileges(List.of(SELECT));

            // when
            applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 2);

            // then
            assertThatPrivileges(clusterConnectionDb, grant, tableName1, Set.of(SELECT));
            assertThatPrivileges(clusterConnectionDb, grant, tableName2, Set.of(SELECT));

            // when: grant CR instance delete
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoPrivileges(clusterConnectionDb, grant, tableName1);
            assertThatNoPrivileges(clusterConnectionDb, grant, tableName2);

            // cleanup
            deleteTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName1);
            deleteTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName2);
        }

        @Test
        @DisplayName("Should reconcile to ERROR and list the missing tables when a listed table does not exist")
        void errorWhenTableDoesNotExist() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var tableName = "test_table";
            var missingTableName = "missing_table";
            createTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName);

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withSchema(schema.getSpec().getName())
                    .withRole(role.getSpec().getName())
                    .withObjectType(TABLE)
                    .withObjects(tableName, missingTableName)
                    .withPrivileges(SELECT)
                    .returnFirst();

            // then
            assertThat(grant).isNotNull().extracting(Grant::getStatus).satisfies(status -> {
                assertThat(status.getPhase()).isEqualTo(CRPhase.ERROR);
                assertThat(status.getMessage())
                        .startsWith("Did not grant or revoke any privileges")
                        .contains("[resource=%s/%s]"
                                .formatted(
                                        grant.getMetadata().getNamespace(),
                                        grant.getMetadata().getName()))
                        .endsWith(
                                "%n  • \"%s\".\"%s\"".formatted(schema.getSpec().getName(), missingTableName))
                        .doesNotContain("\"%s\"".formatted(tableName));
            });

            assertThatNoPrivileges(clusterConnectionDb, grant, tableName);

            // cleanup
            deleteTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName);
        }

        @Test
        @DisplayName("Should reconcile to READY and list the owned tables when the role is the owner of a listed table")
        void readyWhenRoleOwnsTable() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var tableName = "test_table";
            createTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName);
            changeTableOwner(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName,
                    role.getSpec().getName());

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withSchema(schema.getSpec().getName())
                    .withRole(role.getSpec().getName())
                    .withObjectType(TABLE)
                    .withObjects(tableName)
                    .withPrivileges(SELECT)
                    .returnFirst();

            // then
            assertThat(grant).isNotNull().extracting(Grant::getStatus).satisfies(status -> {
                assertThat(status.getPhase()).isEqualTo(CRPhase.READY);
                assertThat(status.getMessage())
                        .startsWith("The role is the owner of the listed")
                        .contains("[resource=%s/%s]"
                                .formatted(
                                        grant.getMetadata().getNamespace(),
                                        grant.getMetadata().getName()))
                        .endsWith(
                                "%n  • \"%s\".\"%s\"".formatted(schema.getSpec().getName(), tableName));
            });

            // cleanup: the role cannot be dropped while it owns the table
            deleteTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName);
        }

        @Test
        @DisplayName(
                "Should list at most 100 owned tables in the status message when the role owns more tables of the schema")
        void readyWhenRoleOwnsManyTables_listsAtMostHundred() {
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
                            clusterConnectionMain.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var roleName = role.getSpec().getName();

            // One statement, so that a failure creates no table
            execute(clusterConnectionDb, databaseName, """
                    do $$
                    begin
                        for i in 1..101 loop
                            execute pg_catalog.format('create table %1$s.%%I (id integer)', 'test_table_' || pg_catalog.to_char(i, 'FM000'));
                            execute pg_catalog.format('alter table %1$s.%%I owner to %2$s', 'test_table_' || pg_catalog.to_char(i, 'FM000'));
                        end loop;
                    end
                    $$
                    """.formatted(
                            dsl().render(quotedName(schemaName)), dsl().render(quotedName(roleName))));

            try (var logCapture = new LogCapture(GrantReconciler.class)) {
                // when
                var grant = given.one()
                        .grant()
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withSchema(schemaName)
                        .withRole(roleName)
                        .withObjectType(TABLE)
                        .withObjects(List.of())
                        .withPrivileges(SELECT)
                        .returnFirst();

                // then
                assertThat(grant).isNotNull().extracting(Grant::getStatus).satisfies(status -> {
                    assertThat(status.getPhase()).isEqualTo(CRPhase.READY);
                    assertThat(status.getMessage())
                            .startsWith("The role is the owner of the listed")
                            .contains("%n  • \"%s\".\"test_table_100\"%n".formatted(schemaName))
                            .doesNotContain("test_table_101")
                            .endsWith("%n  and 1 more, see the log of the operator".formatted());
                    assertThat(Objects.requireNonNull(status.getMessage())
                                    .lines()
                                    .filter(line -> line.startsWith("  • ")))
                            .hasSize(100);
                });

                // and: the log of the operator keeps the full list
                assertThat(loggedList(logCapture, "The role of Grant is the owner of the listed"))
                        .hasSize(101)
                        .last()
                        .isEqualTo("\"%s\".\"test_table_101\"".formatted(schemaName));
            } finally {
                // cleanup: the role cannot be dropped while it owns the tables
                execute(clusterConnectionDb, databaseName, "drop owned by {0}", quotedName(roleName));
            }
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
        @DisplayName("Should grant and revoke privileges on sequence")
        void grantOnSequence() {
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

            var tableName = "test_sequence_table";
            createTableWithSerial(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName);
            var sequenceName = tableName + "_id_seq";

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withSchema(schema.getSpec().getName())
                    .withRole(role.getSpec().getName())
                    .withObjectType(SEQUENCE)
                    .withObjects(sequenceName)
                    .withPrivileges(USAGE)
                    .returnFirst();

            // then
            var expectedStatus =
                    new CRStatus().setName("").updatePhase(CRPhase.READY).setObservedGeneration(1L);

            assertThatGrantHasStatus(grant, expectedStatus, now);

            assertThatPrivileges(clusterConnectionDb, grant, sequenceName, Set.of(USAGE));

            // given: grant all privileges change
            var spec = grant.getSpec();
            var expectedPrivileges = SEQUENCE.privileges();
            var initialGeneration = grant.getStatus().getObservedGeneration();

            spec.setPrivileges(expectedPrivileges);

            // when
            applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1);

            // then
            assertThatPrivileges(clusterConnectionDb, grant, sequenceName, Set.copyOf(expectedPrivileges));

            // given: grant privileges change
            spec.setPrivileges(List.of(SELECT));

            // when
            applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 2);

            // then
            assertThatPrivileges(clusterConnectionDb, grant, sequenceName, Set.of(SELECT));

            // when: grant CR instance delete
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoPrivileges(clusterConnectionDb, grant, sequenceName);

            // cleanup
            deleteTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName);
        }

        @Test
        @DisplayName("Should grant and revoke privileges on all sequences")
        void grantOnAllSequences() {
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

            var tableName1 = "test_sequence_table_1";
            var tableName2 = "test_sequence_table_2";
            createTableWithSerial(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName1);
            createTableWithSerial(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName2);
            var sequenceName1 = tableName1 + "_id_seq";
            var sequenceName2 = tableName2 + "_id_seq";

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withSchema(schema.getSpec().getName())
                    .withRole(role.getSpec().getName())
                    .withObjectType(SEQUENCE)
                    .withObjects(List.of())
                    .withPrivileges(USAGE)
                    .returnFirst();

            // then
            var expectedStatus =
                    new CRStatus().setName("").updatePhase(CRPhase.READY).setObservedGeneration(1L);

            assertThatGrantHasStatus(grant, expectedStatus, now);

            assertThatPrivileges(clusterConnectionDb, grant, sequenceName1, Set.of(USAGE));
            assertThatPrivileges(clusterConnectionDb, grant, sequenceName2, Set.of(USAGE));

            // given: grant all privileges change
            var spec = grant.getSpec();
            var expectedPrivileges = SEQUENCE.privileges();
            var initialGeneration = grant.getStatus().getObservedGeneration();

            spec.setPrivileges(expectedPrivileges);

            // when
            applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1);

            // then
            assertThatPrivileges(clusterConnectionDb, grant, sequenceName1, Set.copyOf(expectedPrivileges));
            assertThatPrivileges(clusterConnectionDb, grant, sequenceName2, Set.copyOf(expectedPrivileges));

            // given: grant privileges change
            spec.setPrivileges(List.of(SELECT));

            // when
            applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 2);

            // then
            assertThatPrivileges(clusterConnectionDb, grant, sequenceName1, Set.of(SELECT));
            assertThatPrivileges(clusterConnectionDb, grant, sequenceName2, Set.of(SELECT));

            // when: grant CR instance delete
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoPrivileges(clusterConnectionDb, grant, sequenceName1);
            assertThatNoPrivileges(clusterConnectionDb, grant, sequenceName2);

            // cleanup
            deleteTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName1);
            deleteTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName2);
        }
    }

    @Nested
    class RoutineTests {
        @Test
        @DisplayName("Should grant and revoke privileges on routines identified by name and by argument types")
        void grantOnRoutine() {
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

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.single() returns integer language sql as 'select 1'",
                    schemaQuoted);
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.calc(integer) returns integer language sql as 'select 1'",
                    schemaQuoted);
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.calc(text) returns integer language sql as 'select 1'",
                    schemaQuoted);

            var singleKey = routineKey(schemaName, "single()");
            var calcIntegerKey = routineKey(schemaName, "calc(integer)");
            var calcTextKey = routineKey(schemaName, "calc(text)");

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema(schemaName)
                    .withRole(role.getSpec().getName())
                    .withObjectType(ROUTINE)
                    .withObjects("single", "calc(int4)")
                    .withPrivileges(EXECUTE)
                    .returnFirst();

            // then
            var expectedStatus =
                    new CRStatus().setName("").updatePhase(CRPhase.READY).setObservedGeneration(1L);

            assertThatGrantHasStatus(grant, expectedStatus, now);

            assertThatPrivileges(clusterConnectionDb, grant, singleKey, Set.of(EXECUTE));
            assertThatPrivileges(clusterConnectionDb, grant, calcIntegerKey, Set.of(EXECUTE));
            assertThatNoPrivileges(clusterConnectionDb, grant, calcTextKey);

            // given: objects change, the routines that are no longer listed lose the privilege
            var spec = grant.getSpec();
            var initialGeneration = grant.getStatus().getObservedGeneration();

            spec.setObjects(List.of("calc(text)"));

            // when
            applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1);

            // then
            assertThatNoPrivileges(clusterConnectionDb, grant, singleKey);
            assertThatNoPrivileges(clusterConnectionDb, grant, calcIntegerKey);
            assertThatPrivileges(clusterConnectionDb, grant, calcTextKey, Set.of(EXECUTE));

            // when: grant CR instance delete
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoPrivileges(clusterConnectionDb, grant, calcTextKey);

            // cleanup
            execute(clusterConnectionDb, databaseName, "drop function {0}.single()", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "drop function {0}.calc(integer)", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "drop function {0}.calc(text)", schemaQuoted);
        }

        @Test
        @DisplayName(
                "Should grant and revoke privileges on all routines: functions, procedures and aggregate functions")
        void grantOnAllRoutines() {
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

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.calc(integer) returns integer language sql as 'select 1'",
                    schemaQuoted);
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.calc(text) returns integer language sql as 'select 1'",
                    schemaQuoted);
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create procedure {0}.do_nothing() language sql as 'select 1'",
                    schemaQuoted);
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create aggregate {0}.total(integer) (sfunc = int4pl, stype = integer)",
                    schemaQuoted);

            var routineKeys = List.of(
                    routineKey(schemaName, "calc(integer)"),
                    routineKey(schemaName, "calc(text)"),
                    routineKey(schemaName, "do_nothing()"),
                    routineKey(schemaName, "total(integer)"));

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema(schemaName)
                    .withRole(role.getSpec().getName())
                    .withObjectType(ROUTINE)
                    .withObjects(List.of())
                    .withPrivileges(EXECUTE)
                    .returnFirst();

            // then
            var expectedStatus =
                    new CRStatus().setName("").updatePhase(CRPhase.READY).setObservedGeneration(1L);

            assertThatGrantHasStatus(grant, expectedStatus, now);

            for (var routineKey : routineKeys) {
                assertThatPrivileges(clusterConnectionDb, grant, routineKey, Set.of(EXECUTE));
            }

            // when: grant CR instance delete
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            for (var routineKey : routineKeys) {
                assertThatNoPrivileges(clusterConnectionDb, grant, routineKey);
            }

            // cleanup
            execute(clusterConnectionDb, databaseName, "drop function {0}.calc(integer)", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "drop function {0}.calc(text)", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "drop procedure {0}.do_nothing()", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "drop aggregate {0}.total(integer)", schemaQuoted);
        }

        @Test
        @DisplayName(
                "Should change only the routines of a mixed-case schema, not of the lower-case schema with the same name")
        void grantOnAllRoutinesOfMixedCaseSchema() {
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

            var databaseName = database.getSpec().getName();
            var mixedCaseSchema = quotedName("Reporting");
            var lowerCaseSchema = quotedName("reporting");

            execute(clusterConnectionDb, databaseName, "create schema {0}", mixedCaseSchema);
            execute(clusterConnectionDb, databaseName, "create schema {0}", lowerCaseSchema);
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.calc() returns integer language sql as 'select 1'",
                    mixedCaseSchema);
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.calc() returns integer language sql as 'select 1'",
                    lowerCaseSchema);
            // Without the built-in EXECUTE of PUBLIC, has_function_privilege shows only the grants of the operator
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "revoke execute on function {0}.calc() from public",
                    mixedCaseSchema);
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "revoke execute on function {0}.calc() from public",
                    lowerCaseSchema);

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema("Reporting")
                    .withRole(role.getSpec().getName())
                    .withObjectType(ROUTINE)
                    .withObjects(List.of())
                    .withPrivileges(EXECUTE)
                    .returnFirst();

            // then
            assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);

            assertThatPrivileges(clusterConnectionDb, grant, "\"Reporting\".calc()", Set.of(EXECUTE));
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                            role.getSpec().getName(),
                            "\"Reporting\".calc()"))
                    .isTrue();
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                            role.getSpec().getName(),
                            "reporting.calc()"))
                    .isFalse();

            // cleanup
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();
            execute(clusterConnectionDb, databaseName, "drop schema {0} cascade", mixedCaseSchema);
            execute(clusterConnectionDb, databaseName, "drop schema {0} cascade", lowerCaseSchema);
        }

        @Test
        @DisplayName("Should reconcile to ERROR and list the overloads when a listed routine name is overloaded")
        void errorWhenRoutineNameIsOverloaded() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.calc(integer) returns integer language sql as 'select 1'",
                    schemaQuoted);
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.calc(text) returns integer language sql as 'select 1'",
                    schemaQuoted);

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema(schemaName)
                    .withRole(role.getSpec().getName())
                    .withObjectType(ROUTINE)
                    .withObjects("calc")
                    .withPrivileges(EXECUTE)
                    .returnFirst();

            // then
            assertThat(grant).isNotNull().extracting(Grant::getStatus).satisfies(status -> {
                assertThat(status.getPhase()).isEqualTo(CRPhase.ERROR);
                assertThat(status.getMessage())
                        .startsWith("Did not grant or revoke any privileges as the listed routine names are overloaded")
                        .contains("calc matches ")
                        .contains(routineKey(schemaName, "calc(integer)"))
                        .contains(routineKey(schemaName, "calc(text)"));
            });

            assertThatNoPrivileges(clusterConnectionDb, grant, routineKey(schemaName, "calc(integer)"));
            assertThatNoPrivileges(clusterConnectionDb, grant, routineKey(schemaName, "calc(text)"));

            // cleanup
            execute(clusterConnectionDb, databaseName, "drop function {0}.calc(integer)", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "drop function {0}.calc(text)", schemaQuoted);
        }

        @Test
        @DisplayName("Should reconcile to ERROR and list the missing routines when a listed routine does not exist")
        void errorWhenRoutineDoesNotExist() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.calc(integer) returns integer language sql as 'select 1'",
                    schemaQuoted);

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema(schemaName)
                    .withRole(role.getSpec().getName())
                    .withObjectType(ROUTINE)
                    .withObjects("calc(integer)", "calc(text)")
                    .withPrivileges(EXECUTE)
                    .returnFirst();

            // then
            assertThat(grant).isNotNull().extracting(Grant::getStatus).satisfies(status -> {
                assertThat(status.getPhase()).isEqualTo(CRPhase.ERROR);
                assertThat(status.getMessage())
                        .startsWith("Did not grant or revoke any privileges as the listed ROUTINE objects do not exist")
                        .endsWith("%n  • calc(text)".formatted());
            });

            assertThatNoPrivileges(clusterConnectionDb, grant, routineKey(schemaName, "calc(integer)"));

            // cleanup
            execute(clusterConnectionDb, databaseName, "drop function {0}.calc(integer)", schemaQuoted);
        }

        @ParameterizedTest
        @ValueSource(booleans = {true, false})
        @DisplayName(
                "Should reconcile to ERROR when a missing routine has the text of the key of a listed routine, in either order")
        void errorWhenMissingRoutineHasTextOfRoutineKey(boolean missingRoutineFirst) {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.calc(integer) returns integer language sql as 'select 1'",
                    schemaQuoted);

            // The entry has the text of the key of `calc(integer)`, but it names no routine of the schema
            var missingRoutine = routineKey(schemaName, "calc(integer)");
            var objects = missingRoutineFirst
                    ? List.of(missingRoutine, "calc(integer)")
                    : List.of("calc(integer)", missingRoutine);

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema(schemaName)
                    .withRole(role.getSpec().getName())
                    .withObjectType(ROUTINE)
                    .withObjects(objects)
                    .withPrivileges(EXECUTE)
                    .returnFirst();

            // then
            assertThat(grant).isNotNull().extracting(Grant::getStatus).satisfies(status -> {
                assertThat(status.getPhase()).isEqualTo(CRPhase.ERROR);
                assertThat(status.getMessage())
                        .startsWith("Did not grant or revoke any privileges as the listed ROUTINE objects do not exist")
                        .endsWith("%n  • %s".formatted(missingRoutine));
            });

            assertThatNoPrivileges(clusterConnectionDb, grant, routineKey(schemaName, "calc(integer)"));

            // cleanup
            execute(clusterConnectionDb, databaseName, "drop function {0}.calc(integer)", schemaQuoted);
        }

        @Test
        @DisplayName("Should grant and revoke privileges on a procedure that has an overload with an OUT argument")
        void grantOnProcedureWithOutArgumentOverload() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            // Without the argument modes, `p(integer)` in a grant or revoke statement matches both procedures
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create procedure {0}.p(in x integer) language sql as 'select 1'",
                    schemaQuoted);
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create procedure {0}.p(out x integer) language sql as 'select 1'",
                    schemaQuoted);

            var inKey = routineKey(schemaName, "p(integer)");
            var outKey = routineKey(schemaName, "p()");

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema(schemaName)
                    .withRole(role.getSpec().getName())
                    .withObjectType(ROUTINE)
                    .withObjects("p(integer)")
                    .withPrivileges(EXECUTE)
                    .returnFirst();

            // then
            assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThatPrivileges(clusterConnectionDb, grant, inKey, Set.of(EXECUTE));
            assertThatNoPrivileges(clusterConnectionDb, grant, outKey);

            // given: objects change, the procedure that is no longer listed loses the privilege
            var initialGeneration = grant.getStatus().getObservedGeneration();

            grant.getSpec().setObjects(List.of("p()"));

            // when
            applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1);

            // then
            assertThatNoPrivileges(clusterConnectionDb, grant, inKey);
            assertThatPrivileges(clusterConnectionDb, grant, outKey, Set.of(EXECUTE));

            // given: the listed procedure changes back
            grant.getSpec().setObjects(List.of("p(integer)"));

            applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 2);

            assertThatPrivileges(clusterConnectionDb, grant, inKey, Set.of(EXECUTE));

            // when: grant CR instance delete
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoPrivileges(clusterConnectionDb, grant, inKey);

            // cleanup
            execute(clusterConnectionDb, databaseName, "drop procedure {0}.p(in integer)", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "drop procedure {0}.p(out integer)", schemaQuoted);
        }
    }

    @Nested
    class TypeTests {
        @Test
        @DisplayName("Should grant and revoke privileges on type")
        void grantOnType() {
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

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            execute(clusterConnectionDb, databaseName, "create type {0}.mood as enum ('happy', 'sad')", schemaQuoted);
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create domain {0}.positive as integer check (value > 0)",
                    schemaQuoted);

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema(schemaName)
                    .withRole(role.getSpec().getName())
                    .withObjectType(TYPE)
                    .withObjects("mood")
                    .withPrivileges(USAGE)
                    .returnFirst();

            // then
            var expectedStatus =
                    new CRStatus().setName("").updatePhase(CRPhase.READY).setObservedGeneration(1L);

            assertThatGrantHasStatus(grant, expectedStatus, now);

            assertThatPrivileges(clusterConnectionDb, grant, "mood", Set.of(USAGE));
            assertThatNoPrivileges(clusterConnectionDb, grant, "positive");

            // given: objects change, the type that is no longer listed loses the privilege
            var spec = grant.getSpec();
            var initialGeneration = grant.getStatus().getObservedGeneration();

            spec.setObjects(List.of("positive"));

            // when
            applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1);

            // then
            assertThatNoPrivileges(clusterConnectionDb, grant, "mood");
            assertThatPrivileges(clusterConnectionDb, grant, "positive", Set.of(USAGE));

            // when: grant CR instance delete
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoPrivileges(clusterConnectionDb, grant, "positive");

            // cleanup
            execute(clusterConnectionDb, databaseName, "drop type {0}.mood", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "drop domain {0}.positive", schemaQuoted);
        }

        @Test
        @DisplayName("Should grant privileges on all managed types, and skip array, multirange and table row types")
        void grantOnAllTypes() {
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

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            execute(clusterConnectionDb, databaseName, "create type {0}.mood as enum ('happy', 'sad')", schemaQuoted);
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create domain {0}.positive as integer check (value > 0)",
                    schemaQuoted);
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create type {0}.point_2d as (x integer, y integer)",
                    schemaQuoted);
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create type {0}.int_range as range (subtype = integer)",
                    schemaQuoted);
            // A user-defined base type needs its own input and output functions, here the ones of integer
            execute(clusterConnectionDb, databaseName, "create type {0}.my_base", schemaQuoted);
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.my_base_in(cstring) returns {0}.my_base language internal immutable strict as 'int4in'",
                    schemaQuoted);
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.my_base_out({0}.my_base) returns cstring language internal immutable strict as 'int4out'",
                    schemaQuoted);
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create type {0}.my_base (input = {0}.my_base_in, output = {0}.my_base_out, like = integer)",
                    schemaQuoted);
            createTable(clusterConnectionDb, databaseName, schemaName, "test_table");

            var supportedTypes = List.of("mood", "positive", "point_2d", "int_range", "my_base");

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema(schemaName)
                    .withRole(role.getSpec().getName())
                    .withObjectType(TYPE)
                    .withObjects(List.of())
                    .withPrivileges(USAGE)
                    .returnFirst();

            // then
            var expectedStatus =
                    new CRStatus().setName("").updatePhase(CRPhase.READY).setObservedGeneration(1L);

            assertThatGrantHasStatus(grant, expectedStatus, now);

            for (var type : supportedTypes) {
                assertThatPrivileges(clusterConnectionDb, grant, type, Set.of(USAGE));
            }

            // PostgreSQL does not allow privileges on array and multirange types, and the operator does not manage the
            // row types of tables
            for (var type : List.of("test_table", "_mood", "int_multirange")) {
                assertThat(roleHasTypeAclEntry(
                                clusterConnectionDb,
                                databaseName,
                                role.getSpec().getName(),
                                schemaName,
                                type))
                        .isFalse();
            }

            // when: grant CR instance delete
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            for (var type : supportedTypes) {
                assertThatNoPrivileges(clusterConnectionDb, grant, type);
            }

            // cleanup
            execute(clusterConnectionDb, databaseName, "drop type {0}.mood", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "drop domain {0}.positive", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "drop type {0}.point_2d", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "drop type {0}.int_range", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "drop type {0}.my_base cascade", schemaQuoted);
            deleteTable(clusterConnectionDb, databaseName, schemaName, "test_table");
        }

        @Test
        @DisplayName("Should skip the built-in types of PostgreSQL, and report a listed one as missing")
        void skipBuiltInTypes() {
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

            var databaseName = database.getSpec().getName();
            var roleName = role.getSpec().getName();

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema("pg_catalog")
                    .withRole(roleName)
                    .withObjectType(TYPE)
                    .withObjects(List.of())
                    .withPrivileges(USAGE)
                    .returnFirst();

            // then
            assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(roleHasTypeAclEntry(clusterConnectionDb, databaseName, roleName, "pg_catalog", "int4range"))
                    .isFalse();

            // given: the built-in range type is listed
            var initialGeneration = grant.getStatus().getObservedGeneration();

            grant.getSpec().setObjects(List.of("int4range"));

            // when
            var updatedGrant = applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1);

            // then
            assertThat(updatedGrant.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(updatedGrant.getStatus().getMessage())
                    .startsWith("Did not grant or revoke any privileges as the listed TYPE objects do not exist")
                    .endsWith("%n  • \"pg_catalog\".\"int4range\"".formatted());
            assertThat(roleHasTypeAclEntry(clusterConnectionDb, databaseName, roleName, "pg_catalog", "int4range"))
                    .isFalse();

            // cleanup
            kubernetesClient
                    .resources(Grant.class)
                    .resource(updatedGrant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();
        }
    }

    @Nested
    class OwnerTests {
        @ParameterizedTest
        @EnumSource(
                value = GrantObjectType.class,
                names = {"TABLE", "SEQUENCE", "ROUTINE", "TYPE"})
        @DisplayName("Should keep the privileges of the role on an unlisted object that it owns")
        void keepPrivilegesOfOwnerOnUnlistedObject(GrantObjectType objectType) {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);
            var roleName = role.getSpec().getName();

            var ownedObject = OwnedObject.of(objectType);
            var ownedObjectName = objectType == ROUTINE
                    ? routineKey(schemaName, "owned()")
                    : dsl().render(quotedName(schemaName, "owned"));

            execute(
                    clusterConnectionDb,
                    databaseName,
                    ownedObject.createStatement(),
                    schemaQuoted,
                    quotedName("listed"));
            execute(
                    clusterConnectionDb,
                    databaseName,
                    ownedObject.createStatement(),
                    schemaQuoted,
                    quotedName("owned"));
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "alter %s owner to {1}".formatted(ownedObject.reference()),
                    schemaQuoted,
                    quotedName(roleName));

            try {
                // The revoke gives the object an explicit ACL, which holds the entry of its owner
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "revoke all on %s from public".formatted(ownedObject.reference()),
                        schemaQuoted);

                // when
                var grant = given.one()
                        .grant()
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withSchema(schemaName)
                        .withRole(roleName)
                        .withObjectType(objectType)
                        .withObjects("listed")
                        .withPrivileges(ownedObject.privilege())
                        .returnFirst();

                // then
                assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                ownedObject.privilegeCheck(),
                                roleName,
                                ownedObjectName))
                        .isTrue();

                // when
                kubernetesClient
                        .resources(Grant.class)
                        .resource(grant)
                        .withTimeout(5, TimeUnit.SECONDS)
                        .delete();

                // then
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                ownedObject.privilegeCheck(),
                                roleName,
                                ownedObjectName))
                        .isTrue();
            } finally {
                // cleanup
                execute(clusterConnectionDb, databaseName, "drop %s".formatted(ownedObject.reference()), schemaQuoted);
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "drop %s".formatted(ownedObject.reference().replace("owned", "listed")),
                        schemaQuoted);
            }
        }

        @Test
        @DisplayName("Should keep the privileges of the role on the schema that it owns when the Grant is deleted")
        void keepPrivilegesOfOwnerOnSchema() {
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

            var databaseName = database.getSpec().getName();
            var roleName = role.getSpec().getName();

            execute(clusterConnectionDb, databaseName, "create schema {0}", quotedName("owned"));
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "alter schema {0} owner to {1}",
                    quotedName("owned"),
                    quotedName(roleName));

            try {
                // The revoke gives the schema an explicit ACL, which holds the entry of its owner
                execute(clusterConnectionDb, databaseName, "revoke all on schema {0} from public", quotedName("owned"));

                // when
                var grant = given.one()
                        .grant()
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withSchema("owned")
                        .withRole(roleName)
                        .withObjectType(SCHEMA)
                        .withPrivileges(USAGE)
                        .returnFirst();

                // then
                assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);

                // when
                kubernetesClient
                        .resources(Grant.class)
                        .resource(grant)
                        .withTimeout(5, TimeUnit.SECONDS)
                        .delete();

                // then
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_schema_privilege({0}, {1}, 'USAGE')",
                                roleName,
                                "owned"))
                        .isTrue();
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_schema_privilege({0}, {1}, 'CREATE')",
                                roleName,
                                "owned"))
                        .isTrue();
            } finally {
                // cleanup
                execute(clusterConnectionDb, databaseName, "drop schema {0}", quotedName("owned"));
            }
        }

        @Test
        @DisplayName("Should keep the privileges of the role on the database that it owns when the Grant is deleted")
        void keepPrivilegesOfOwnerOnDatabase() {
            // given
            var clusterConnectionMain = given.one().clusterConnection().returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var mainDatabaseName = clusterConnectionMain.getSpec().getDatabase();
            var roleName = role.getSpec().getName();

            execute(
                    clusterConnectionMain,
                    mainDatabaseName,
                    "alter database {0} owner to {1}",
                    quotedName(databaseName),
                    quotedName(roleName));

            try {
                // The revoke gives the database an explicit ACL, which holds the entry of its owner
                execute(
                        clusterConnectionMain,
                        mainDatabaseName,
                        "revoke all on database {0} from public",
                        quotedName(databaseName));

                // when
                var grant = given.one()
                        .grant()
                        .withClusterConnectionName(
                                clusterConnectionMain.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withRole(roleName)
                        .withObjectType(DATABASE)
                        .withPrivileges(CONNECT)
                        .returnFirst();

                // then
                assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);

                // when
                kubernetesClient
                        .resources(Grant.class)
                        .resource(grant)
                        .withTimeout(5, TimeUnit.SECONDS)
                        .delete();

                // then
                assertThat(roleHasPrivilege(
                                clusterConnectionMain,
                                mainDatabaseName,
                                "has_database_privilege({0}, {1}, 'CONNECT')",
                                roleName,
                                databaseName))
                        .isTrue();
                assertThat(roleHasPrivilege(
                                clusterConnectionMain,
                                mainDatabaseName,
                                "has_database_privilege({0}, {1}, 'CREATE')",
                                roleName,
                                databaseName))
                        .isTrue();
            } finally {
                // cleanup
                execute(
                        clusterConnectionMain,
                        mainDatabaseName,
                        "alter database {0} owner to current_user",
                        quotedName(databaseName));
            }
        }
    }

    @Nested
    class PublicAndEmptyPrivilegesTests {
        @Test
        @DisplayName(
                "Should revoke the built-in EXECUTE of public on all routines, grant it back, and keep it on delete")
        void revokeFromPublicOnAllRoutines() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            // Routines without an explicit ACL have the built-in EXECUTE privilege of public
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.calc(integer) returns integer language sql as 'select 1'",
                    schemaQuoted);
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create procedure {0}.do_nothing() language sql as 'select 1'",
                    schemaQuoted);

            var routineKeys = List.of(routineKey(schemaName, "calc(integer)"), routineKey(schemaName, "do_nothing()"));

            for (var routineKey : routineKeys) {
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                                PUBLIC_ROLE,
                                routineKey))
                        .isTrue();
            }

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema(schemaName)
                    .withRole(PUBLIC_ROLE)
                    .withObjectType(ROUTINE)
                    .withObjects(List.of())
                    .withPrivileges(List.of())
                    .returnFirst();

            // then
            assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);

            for (var routineKey : routineKeys) {
                assertThatNoPrivileges(clusterConnectionDb, grant, routineKey);
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                                PUBLIC_ROLE,
                                routineKey))
                        .isFalse();
            }

            // given: the privileges change, the bulk grant gives public EXECUTE on all routines again
            var initialGeneration = grant.getStatus().getObservedGeneration();

            grant.getSpec().setPrivileges(List.of(EXECUTE));

            // when
            applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1);

            // then
            for (var routineKey : routineKeys) {
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                                PUBLIC_ROLE,
                                routineKey))
                        .isTrue();
            }

            // when: grant CR instance delete
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then: the delete never revokes a built-in privilege of public
            for (var routineKey : routineKeys) {
                assertThatPrivileges(clusterConnectionDb, grant, routineKey, Set.of(EXECUTE));
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                                PUBLIC_ROLE,
                                routineKey))
                        .isTrue();
            }

            // cleanup
            execute(clusterConnectionDb, databaseName, "drop function {0}.calc(integer)", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "drop procedure {0}.do_nothing()", schemaQuoted);
        }

        @Test
        @DisplayName(
                "Should revoke the built-in EXECUTE of public only on the listed routine, keep it on the unlisted routines, and keep both on delete")
        void publicGrantKeepsBuiltInPrivilegesOnUnlistedRoutines() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.listed() returns integer language sql as 'select 1'",
                    schemaQuoted);
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.unlisted() returns integer language sql as 'select 1'",
                    schemaQuoted);

            var listedKey = routineKey(schemaName, "listed()");
            var unlistedKey = routineKey(schemaName, "unlisted()");

            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                            PUBLIC_ROLE,
                            unlistedKey))
                    .isTrue();

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema(schemaName)
                    .withRole(PUBLIC_ROLE)
                    .withObjectType(ROUTINE)
                    .withObjects("listed")
                    .withPrivileges(List.of())
                    .returnFirst();

            // then: the listed routine gets exactly the listed privileges, the unlisted one keeps the built-in EXECUTE
            assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);

            assertThatNoPrivileges(clusterConnectionDb, grant, listedKey);
            assertThatPrivileges(clusterConnectionDb, grant, unlistedKey, Set.of(EXECUTE));
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                            PUBLIC_ROLE,
                            listedKey))
                    .isFalse();
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                            PUBLIC_ROLE,
                            unlistedKey))
                    .isTrue();

            // when: grant CR instance delete
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then: the delete does not grant the revoked EXECUTE back, and does not revoke the built-in one
            assertThatNoPrivileges(clusterConnectionDb, grant, listedKey);
            assertThatPrivileges(clusterConnectionDb, grant, unlistedKey, Set.of(EXECUTE));
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                            PUBLIC_ROLE,
                            listedKey))
                    .isFalse();
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                            PUBLIC_ROLE,
                            unlistedKey))
                    .isTrue();

            // cleanup
            execute(clusterConnectionDb, databaseName, "drop function {0}.listed()", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "drop function {0}.unlisted()", schemaQuoted);
        }

        @Test
        @DisplayName(
                "Should reconcile to ERROR when the admin cannot revoke a built-in privilege of public, and delete without revoking it")
        void errorWhenAdminCannotRevokeFromPublic() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            // The routine is owned by the superuser, and the admin of the Grant does not inherit its privileges
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.calc() returns integer language sql as 'select 1'",
                    schemaQuoted);
            var routineKey = routineKey(schemaName, "calc()");

            var adminConnection = givenNonOwnerAdminConnection(
                    clusterConnectionMain, clusterConnectionDb, databaseName, schemaQuoted);

            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                            PUBLIC_ROLE,
                            routineKey))
                    .isTrue();

            var grantName = "test-grant-public-not-revoked";
            var grants = kubernetesClient.resources(Grant.class).withName(grantName);

            // The finally removes the finalizer when an assertion fails before the delete finishes
            try {
                // when
                var grant = given.one()
                        .grant()
                        .withName(grantName)
                        .withClusterConnectionName(adminConnection.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withSchema(schemaName)
                        .withRole(PUBLIC_ROLE)
                        .withObjectType(ROUTINE)
                        .withObjects(List.of())
                        .withPrivileges(List.of())
                        .returnFirst();

                // then
                assertThat(grant).isNotNull().extracting(Grant::getStatus).satisfies(status -> {
                    assertThat(status.getPhase()).isEqualTo(CRPhase.ERROR);
                    assertThat(status.getMessage())
                            .startsWith("Could not apply the listed privileges")
                            .contains("%s: not revoked EXECUTE (granted by ".formatted(routineKey));
                });

                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                                PUBLIC_ROLE,
                                routineKey))
                        .isTrue();

                // when: grant CR instance delete
                kubernetesClient
                        .resources(Grant.class)
                        .resource(grant)
                        .withTimeout(5, TimeUnit.SECONDS)
                        .delete();

                // then: the delete finishes, as it never revokes a built-in privilege of public
                assertThat(grants.get()).isNull();
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                                PUBLIC_ROLE,
                                routineKey))
                        .isTrue();
            } finally {
                // cleanup: remove the finalizer, in case an assertion failed before the delete finished
                deleteWithoutFinalizer(grants);

                execute(clusterConnectionDb, databaseName, "drop function {0}.calc()", schemaQuoted);
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "revoke usage on schema {0} from {1}",
                        schemaQuoted,
                        quotedName(NON_OWNER_ADMIN_ROLE));
                execute(
                        clusterConnectionMain,
                        clusterConnectionMain.getSpec().getDatabase(),
                        "drop role if exists {0}",
                        quotedName(NON_OWNER_ADMIN_ROLE));
            }
        }

        @Test
        @DisplayName("Should revoke the built-in USAGE of public on all types")
        void revokeFromPublicOnAllTypes() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);
            var typeName = dsl().render(quotedName(schemaName, "mood"));

            // A type without an explicit ACL has the built-in USAGE privilege of public
            execute(clusterConnectionDb, databaseName, "create type {0}.mood as enum ('happy', 'sad')", schemaQuoted);

            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_type_privilege({0}, {1}::regtype, 'USAGE')",
                            PUBLIC_ROLE,
                            typeName))
                    .isTrue();

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema(schemaName)
                    .withRole(PUBLIC_ROLE)
                    .withObjectType(TYPE)
                    .withObjects(List.of())
                    .withPrivileges(List.of())
                    .returnFirst();

            // then
            assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_type_privilege({0}, {1}::regtype, 'USAGE')",
                            PUBLIC_ROLE,
                            typeName))
                    .isFalse();

            // cleanup
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();
            execute(clusterConnectionDb, databaseName, "drop type {0}.mood", schemaQuoted);
        }

        @Test
        @DisplayName("Should revoke the built-in CONNECT and TEMPORARY of public on the database")
        void revokeFromPublicOnDatabase() {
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

            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_database_privilege({0}, {1}, 'CONNECT')",
                            PUBLIC_ROLE,
                            databaseName))
                    .isTrue();
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_database_privilege({0}, {1}, 'TEMPORARY')",
                            PUBLIC_ROLE,
                            databaseName))
                    .isTrue();

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withRole(PUBLIC_ROLE)
                    .withObjectType(DATABASE)
                    .withPrivileges(List.of())
                    .returnFirst();

            // then
            assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);

            assertThatNoPrivileges(clusterConnectionDb, grant, databaseName);
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_database_privilege({0}, {1}, 'CONNECT')",
                            PUBLIC_ROLE,
                            databaseName))
                    .isFalse();
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_database_privilege({0}, {1}, 'TEMPORARY')",
                            PUBLIC_ROLE,
                            databaseName))
                    .isFalse();
        }

        @Test
        @DisplayName(
                "Should set exactly CONNECT for public on the database, leave other databases untouched, and keep CONNECT on delete")
        void publicDatabaseGrantKeepsBuiltInPrivilegesOnDelete() {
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

            var grantName = "test-grant-public-database";
            var grants = kubernetesClient.resources(Grant.class).withName(grantName);

            try {
                // when
                var grant = given.one()
                        .grant()
                        .withName(grantName)
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withRole(PUBLIC_ROLE)
                        .withObjectType(DATABASE)
                        .withPrivileges(CONNECT)
                        .returnFirst();

                // then
                assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);

                assertThatPrivileges(clusterConnectionDb, grant, databaseName, Set.of(CONNECT));
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_database_privilege({0}, {1}, 'CONNECT')",
                                PUBLIC_ROLE,
                                databaseName))
                        .isTrue();
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_database_privilege({0}, {1}, 'TEMPORARY')",
                                PUBLIC_ROLE,
                                databaseName))
                        .isFalse();
                assertThat(roleHasPrivilege(
                                clusterConnectionMain,
                                mainDatabaseName,
                                "has_database_privilege({0}, {1}, 'CONNECT')",
                                PUBLIC_ROLE,
                                mainDatabaseName))
                        .isTrue();
                assertThat(roleHasPrivilege(
                                clusterConnectionMain,
                                mainDatabaseName,
                                "has_database_privilege({0}, {1}, 'TEMPORARY')",
                                PUBLIC_ROLE,
                                mainDatabaseName))
                        .isTrue();

                // when: grant CR instance delete
                grants.withTimeout(5, TimeUnit.SECONDS).delete();

                // then: the delete keeps the built-in CONNECT, and does not grant the revoked TEMPORARY back
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_database_privilege({0}, {1}, 'CONNECT')",
                                PUBLIC_ROLE,
                                databaseName))
                        .isTrue();
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_database_privilege({0}, {1}, 'TEMPORARY')",
                                PUBLIC_ROLE,
                                databaseName))
                        .isFalse();
                assertThat(roleHasPrivilege(
                                clusterConnectionMain,
                                mainDatabaseName,
                                "has_database_privilege({0}, {1}, 'CONNECT')",
                                PUBLIC_ROLE,
                                mainDatabaseName))
                        .isTrue();
                assertThat(roleHasPrivilege(
                                clusterConnectionMain,
                                mainDatabaseName,
                                "has_database_privilege({0}, {1}, 'TEMPORARY')",
                                PUBLIC_ROLE,
                                mainDatabaseName))
                        .isTrue();
            } finally {
                // cleanup
                grants.withTimeout(5, TimeUnit.SECONDS).delete();
            }
        }

        @Test
        @DisplayName("Should keep the initial USAGE of public on the schema public on delete")
        void publicSchemaGrantKeepsInitialPrivilegesOnDelete() {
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

            var grantName = "test-grant-public-schema-public";
            var grants = kubernetesClient.resources(Grant.class).withName(grantName);

            try {
                // when
                var grant = given.one()
                        .grant()
                        .withName(grantName)
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withSchema("public")
                        .withRole(PUBLIC_ROLE)
                        .withObjectType(SCHEMA)
                        .withPrivileges(USAGE)
                        .returnFirst();

                // then
                assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_schema_privilege({0}, {1}, 'USAGE')",
                                PUBLIC_ROLE,
                                "public"))
                        .isTrue();

                // when: grant CR instance delete
                grants.withTimeout(5, TimeUnit.SECONDS).delete();

                // then: initdb gives PUBLIC USAGE on the schema public, as pg_init_privs records it
                assertThat(grants.get()).isNull();
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_schema_privilege({0}, {1}, 'USAGE')",
                                PUBLIC_ROLE,
                                "public"))
                        .isTrue();
            } finally {
                // cleanup
                grants.withTimeout(5, TimeUnit.SECONDS).delete();
            }
        }

        @Test
        @DisplayName(
                "Should revoke the initial USAGE of public on the schema public for an empty privileges list, and not grant it back on delete")
        void publicSchemaGrantRevokesInitialPrivilegesForEmptyPrivileges() {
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

            var grantName = "test-grant-public-schema-public-empty";
            var grants = kubernetesClient.resources(Grant.class).withName(grantName);

            try {
                // when
                var grant = given.one()
                        .grant()
                        .withName(grantName)
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withSchema("public")
                        .withRole(PUBLIC_ROLE)
                        .withObjectType(SCHEMA)
                        .withPrivileges(List.of())
                        .returnFirst();

                // then: a listed object gets exactly the listed privileges, also when pg_init_privs records one of them
                assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_schema_privilege({0}, {1}, 'USAGE')",
                                PUBLIC_ROLE,
                                "public"))
                        .isFalse();

                // when: grant CR instance delete
                grants.withTimeout(5, TimeUnit.SECONDS).delete();

                // then: the delete does not grant the initial USAGE back
                assertThat(grants.get()).isNull();
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_schema_privilege({0}, {1}, 'USAGE')",
                                PUBLIC_ROLE,
                                "public"))
                        .isFalse();
            } finally {
                // cleanup
                grants.withTimeout(5, TimeUnit.SECONDS).delete();
                execute(clusterConnectionDb, databaseName, "grant usage on schema public to public");
            }
        }

        @Test
        @DisplayName(
                "Should keep the initial SELECT of public on the unlisted views of an extension, after the reconcile and on delete")
        void publicTableGrantKeepsInitialPrivilegesOnUnlistedViews() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var listedTable = dsl().render(quotedName(schemaName, "listed"));
            var extensionViews = List.of(
                    dsl().render(quotedName(schemaName, "pg_stat_statements")),
                    dsl().render(quotedName(schemaName, "pg_stat_statements_info")));

            var grantName = "test-grant-public-initial-table";
            var grants = kubernetesClient.resources(Grant.class).withName(grantName);

            createTable(clusterConnectionDb, databaseName, schemaName, "listed");

            try {
                // The script of pg_stat_statements grants SELECT on its views to PUBLIC, so pg_init_privs records it;
                // only a query of the views needs the library in shared_preload_libraries
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "create extension pg_stat_statements schema {0}",
                        quotedName(schemaName));

                for (var view : extensionViews) {
                    assertThat(roleHasPrivilege(
                                    clusterConnectionDb,
                                    databaseName,
                                    "has_table_privilege({0}, {1}, 'SELECT')",
                                    PUBLIC_ROLE,
                                    view))
                            .isTrue();
                }

                // when
                var grant = given.one()
                        .grant()
                        .withName(grantName)
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withSchema(schemaName)
                        .withRole(PUBLIC_ROLE)
                        .withObjectType(TABLE)
                        .withObjects("listed")
                        .withPrivileges(SELECT)
                        .returnFirst();

                // then: the initial SELECT of public on the unlisted views stays
                assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);

                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_table_privilege({0}, {1}, 'SELECT')",
                                PUBLIC_ROLE,
                                listedTable))
                        .isTrue();
                for (var view : extensionViews) {
                    assertThat(roleHasPrivilege(
                                    clusterConnectionDb,
                                    databaseName,
                                    "has_table_privilege({0}, {1}, 'SELECT')",
                                    PUBLIC_ROLE,
                                    view))
                            .isTrue();
                }

                // when: grant CR instance delete
                grants.withTimeout(5, TimeUnit.SECONDS).delete();

                // then
                assertThat(grants.get()).isNull();
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_table_privilege({0}, {1}, 'SELECT')",
                                PUBLIC_ROLE,
                                listedTable))
                        .isFalse();
                for (var view : extensionViews) {
                    assertThat(roleHasPrivilege(
                                    clusterConnectionDb,
                                    databaseName,
                                    "has_table_privilege({0}, {1}, 'SELECT')",
                                    PUBLIC_ROLE,
                                    view))
                            .isTrue();
                }
            } finally {
                // cleanup
                grants.withTimeout(5, TimeUnit.SECONDS).delete();
                execute(clusterConnectionDb, databaseName, "drop extension if exists pg_stat_statements");
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "drop table if exists {0}",
                        quotedName(schemaName, "listed"));
            }
        }

        @Test
        @DisplayName(
                "Should revoke SELECT from public on the listed table on delete, as tables have no built-in privileges of public")
        void publicTableGrantRevokesOnDelete() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var table = dsl().render(quotedName(schemaName, "test_table"));

            var grantName = "test-grant-public-table";
            var grants = kubernetesClient.resources(Grant.class).withName(grantName);

            createTable(clusterConnectionDb, databaseName, schemaName, "test_table");

            try {
                // when
                var grant = given.one()
                        .grant()
                        .withName(grantName)
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withSchema(schemaName)
                        .withRole(PUBLIC_ROLE)
                        .withObjectType(TABLE)
                        .withObjects("test_table")
                        .withPrivileges(SELECT)
                        .returnFirst();

                // then
                assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);

                assertThatPrivileges(clusterConnectionDb, grant, "test_table", Set.of(SELECT));
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_table_privilege({0}, {1}, 'SELECT')",
                                PUBLIC_ROLE,
                                table))
                        .isTrue();

                // when: grant CR instance delete
                grants.withTimeout(5, TimeUnit.SECONDS).delete();

                // then
                assertThatNoPrivileges(clusterConnectionDb, grant, "test_table");
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_table_privilege({0}, {1}, 'SELECT')",
                                PUBLIC_ROLE,
                                table))
                        .isFalse();
            } finally {
                // cleanup
                grants.withTimeout(5, TimeUnit.SECONDS).delete();
                deleteTable(clusterConnectionDb, databaseName, schemaName, "test_table");
            }
        }

        @Test
        @DisplayName(
                "Should revoke from public a privilege on an unlisted table, as tables have no built-in privileges of public")
        void publicGrantRevokesOnUnlistedTable() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var unlistedTable = dsl().render(quotedName(schemaName, "unlisted"));

            var grantName = "test-grant-public-unlisted-table";
            var grants = kubernetesClient.resources(Grant.class).withName(grantName);

            createTable(clusterConnectionDb, databaseName, schemaName, "listed");

            try {
                createTable(clusterConnectionDb, databaseName, schemaName, "unlisted");
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "grant select on {0} to public",
                        quotedName(schemaName, "unlisted"));

                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_table_privilege({0}, {1}, 'SELECT')",
                                PUBLIC_ROLE,
                                unlistedTable))
                        .isTrue();

                // when
                var grant = given.one()
                        .grant()
                        .withName(grantName)
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withSchema(schemaName)
                        .withRole(PUBLIC_ROLE)
                        .withObjectType(TABLE)
                        .withObjects("listed")
                        .withPrivileges(SELECT)
                        .returnFirst();

                // then: SELECT on the unlisted table is no built-in privilege of public, so the reconcile revokes it
                assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);

                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_table_privilege({0}, {1}, 'SELECT')",
                                PUBLIC_ROLE,
                                unlistedTable))
                        .isFalse();
            } finally {
                // cleanup
                grants.withTimeout(5, TimeUnit.SECONDS).delete();
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "drop table if exists {0}",
                        quotedName(schemaName, "listed"));
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "drop table if exists {0}",
                        quotedName(schemaName, "unlisted"));
            }
        }

        @Test
        @DisplayName("Should revoke all privileges of a role when the privileges list is empty")
        void revokeAllPrivilegesOfRole() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            createTable(clusterConnectionDb, databaseName, schemaName, "test_table");

            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema(schemaName)
                    .withRole(role.getSpec().getName())
                    .withObjectType(TABLE)
                    .withObjects("test_table")
                    .withPrivileges(SELECT)
                    .returnFirst();

            assertThatPrivileges(clusterConnectionDb, grant, "test_table", Set.of(SELECT));

            // when
            var initialGeneration = grant.getStatus().getObservedGeneration();

            grant.getSpec().setPrivileges(List.of());

            applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1);

            // then
            assertThatNoPrivileges(clusterConnectionDb, grant, "test_table");

            // cleanup
            deleteTable(clusterConnectionDb, databaseName, schemaName, "test_table");
        }

        @Test
        @DisplayName("Should leave a table that the role owns untouched, also without an explicit ACL")
        void leaveOwnedTableWithoutAclUntouched() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            createTable(clusterConnectionDb, databaseName, schemaName, "owned_table");
            createTable(clusterConnectionDb, databaseName, schemaName, "other_table");
            changeTableOwner(
                    clusterConnectionDb,
                    databaseName,
                    schemaName,
                    "owned_table",
                    role.getSpec().getName());

            try {
                // when
                var grant = given.one()
                        .grant()
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withSchema(schemaName)
                        .withRole(role.getSpec().getName())
                        .withObjectType(TABLE)
                        .withObjects("other_table")
                        .withPrivileges(SELECT)
                        .returnFirst();

                // then: the operator gives no ACL to the table that the role owns
                assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);

                assertThatPrivileges(clusterConnectionDb, grant, "other_table", Set.of(SELECT));
                assertThatTableHasNoAcl(clusterConnectionDb, databaseName, schemaName, "owned_table");
            } finally {
                // cleanup
                deleteTable(clusterConnectionDb, databaseName, schemaName, "owned_table");
                deleteTable(clusterConnectionDb, databaseName, schemaName, "other_table");
            }
        }

        @Test
        @DisplayName("Should grant the built-in EXECUTE back to public after a revoke, and keep it on delete")
        void grantBackToPublicOnRoutine() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);
            var routineKey = routineKey(schemaName, "calc()");

            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.calc() returns integer language sql as 'select 1'",
                    schemaQuoted);

            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema(schemaName)
                    .withRole(PUBLIC_ROLE)
                    .withObjectType(ROUTINE)
                    .withObjects("calc")
                    .withPrivileges(List.of())
                    .returnFirst();

            assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                            PUBLIC_ROLE,
                            routineKey))
                    .isFalse();

            // when: the privileges change back to the built-in EXECUTE
            var initialGeneration = grant.getStatus().getObservedGeneration();

            grant.getSpec().setPrivileges(List.of(EXECUTE));

            var updatedGrant = applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1);

            // then
            assertThat(updatedGrant.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                            PUBLIC_ROLE,
                            routineKey))
                    .isTrue();

            // when
            kubernetesClient
                    .resources(Grant.class)
                    .resource(updatedGrant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then: the delete never revokes a built-in privilege of public
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                            PUBLIC_ROLE,
                            routineKey))
                    .isTrue();

            // cleanup
            execute(clusterConnectionDb, databaseName, "drop function {0}.calc()", schemaQuoted);
        }
    }

    @Nested
    class AppliedPrivilegesTests {
        @Test
        @DisplayName(
                "Should reconcile to ERROR when the admin cannot grant on a routine of another owner to a named role")
        void errorWhenAdminCannotGrantToRole() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            var routineKey = routineKey(schemaName, "calc()");

            var adminConnection = givenNonOwnerAdminConnection(
                    clusterConnectionMain, clusterConnectionDb, databaseName, schemaQuoted);

            var grantName = "test-grant-not-granted-to-role";
            var grants = kubernetesClient.resources(Grant.class).withName(grantName);

            // The routine is owned by the superuser; the admin holds EXECUTE only through PUBLIC, without the grant
            // option
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.calc() returns integer language sql as 'select 1'",
                    schemaQuoted);

            try {
                // when
                var grant = given.one()
                        .grant()
                        .withName(grantName)
                        .withClusterConnectionName(adminConnection.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withSchema(schemaName)
                        .withRole(role.getSpec().getName())
                        .withObjectType(ROUTINE)
                        .withObjects("calc")
                        .withPrivileges(EXECUTE)
                        .returnFirst();

                // then
                assertThat(grant).isNotNull().extracting(Grant::getStatus).satisfies(status -> {
                    assertThat(status.getPhase()).isEqualTo(CRPhase.ERROR);
                    assertThat(status.getMessage())
                            .startsWith("Could not apply the listed privileges")
                            .contains("[resource=%s/%s]"
                                    .formatted(
                                            grant.getMetadata().getNamespace(),
                                            grant.getMetadata().getName()))
                            .contains("%s: not granted [EXECUTE]".formatted(routineKey));
                });

                assertThatNoPrivileges(clusterConnectionDb, grant, routineKey);
            } finally {
                // cleanup: delete the Grant while its admin can still read the schema
                grants.withTimeout(5, TimeUnit.SECONDS).delete();
                execute(clusterConnectionDb, databaseName, "drop function if exists {0}.calc()", schemaQuoted);
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "revoke usage on schema {0} from {1}",
                        schemaQuoted,
                        quotedName(NON_OWNER_ADMIN_ROLE));
                execute(
                        clusterConnectionMain,
                        clusterConnectionMain.getSpec().getDatabase(),
                        "drop role if exists {0}",
                        quotedName(NON_OWNER_ADMIN_ROLE));
            }
        }

        @Test
        @DisplayName(
                "Should reconcile to ERROR and roll back all statements when the admin cannot revoke a privilege that another role granted, and keep the finalizer on delete")
        void errorWhenAdminCannotRevokeGrantOfAnotherRole() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);
            var roleName = role.getSpec().getName();
            var ownRoutineKey = routineKey(schemaName, "own()");
            var otherRoutineKey = routineKey(schemaName, "other()");

            var adminConnection = givenNonOwnerAdminConnection(
                    clusterConnectionMain, clusterConnectionDb, databaseName, schemaQuoted);
            for (var grantorRole : List.of(GRANTOR_ROLE, SECOND_GRANTOR_ROLE)) {
                execute(
                        clusterConnectionMain,
                        clusterConnectionMain.getSpec().getDatabase(),
                        "drop role if exists {0}",
                        quotedName(grantorRole));
                execute(
                        clusterConnectionMain,
                        clusterConnectionMain.getSpec().getDatabase(),
                        "create role {0}",
                        quotedName(grantorRole));
            }

            var grantName = "test-grant-not-revoked";
            var grants = kubernetesClient.resources(Grant.class).withName(grantName);

            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.own() returns integer language sql as 'select 1'",
                    schemaQuoted);

            // The delete of this Grant never finishes, so the finally removes the finalizer, also when an assertion
            // fails
            try {
                // The admin owns own(), so PostgreSQL applies its grant; without the built-in EXECUTE of PUBLIC,
                // has_function_privilege shows only that grant
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "alter function {0}.own() owner to {1}",
                        schemaQuoted,
                        quotedName(NON_OWNER_ADMIN_ROLE));
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "revoke execute on function {0}.own() from public",
                        schemaQuoted);
                // The superuser owns other(); two roles other than the owner grant EXECUTE on it, so the message
                // must name both real grantors. The admin holds EXECUTE on other() only through PUBLIC.
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "create function {0}.other() returns integer language sql as 'select 1'",
                        schemaQuoted);
                for (var grantorRole : List.of(GRANTOR_ROLE, SECOND_GRANTOR_ROLE)) {
                    execute(
                            clusterConnectionDb,
                            databaseName,
                            "grant usage on schema {0} to {1}",
                            schemaQuoted,
                            quotedName(grantorRole));
                    execute(
                            clusterConnectionDb,
                            databaseName,
                            "grant execute on function {0}.other() to {1} with grant option",
                            schemaQuoted,
                            quotedName(grantorRole));
                    execute(
                            clusterConnectionDb,
                            databaseName,
                            "set role {0}; grant execute on function {1}.other() to {2}; reset role",
                            quotedName(grantorRole),
                            schemaQuoted,
                            quotedName(roleName));
                }

                var notRevokedBullet = "%n  • %s: not revoked EXECUTE (granted by %s, %s)"
                        .formatted(otherRoutineKey, GRANTOR_ROLE, SECOND_GRANTOR_ROLE);

                // when
                var grant = given.one()
                        .grant()
                        .withName(grantName)
                        .withClusterConnectionName(adminConnection.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withSchema(schemaName)
                        .withRole(roleName)
                        .withObjectType(ROUTINE)
                        .withObjects("own")
                        .withPrivileges(EXECUTE)
                        .returnFirst();

                // then: the orphan revoke on other() fails, and the applied grant on own() is rolled back
                assertThat(grant).isNotNull().extracting(Grant::getStatus).satisfies(status -> {
                    assertThat(status.getPhase()).isEqualTo(CRPhase.ERROR);
                    assertThat(status.getMessage())
                            .startsWith("Could not apply the listed privileges")
                            .contains("[resource=%s/%s]"
                                    .formatted(
                                            grant.getMetadata().getNamespace(),
                                            grant.getMetadata().getName()))
                            .contains(notRevokedBullet)
                            .doesNotContain(ownRoutineKey);
                });

                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                                roleName,
                                ownRoutineKey))
                        .isFalse();
                assertThatPrivileges(clusterConnectionDb, grant, otherRoutineKey, Set.of(EXECUTE));

                // given: a grant on own() that the cleanup can revoke, so that a commit of its revokes would show
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "grant execute on function {0}.own() to {1}",
                        schemaQuoted,
                        quotedName(roleName));

                // when: grant CR instance delete
                kubernetesClient.resources(Grant.class).resource(grant).delete();

                // then: the delete waits, because PostgreSQL did not revoke the grant of the grantor role
                await().atMost(Duration.ofSeconds(10))
                        .pollInterval(Duration.ofMillis(100))
                        .until(() -> {
                            var deletingGrant = grants.get();

                            return deletingGrant != null
                                    && deletingGrant.getStatus() != null
                                    && deletingGrant.getStatus().getMessage() != null
                                    && deletingGrant
                                            .getStatus()
                                            .getMessage()
                                            .startsWith("Deletion failed: Could not apply the listed privileges");
                        });

                assertThat(Objects.requireNonNull(grants.get()).getStatus().getMessage())
                        .contains("[resource=%s/%s]"
                                .formatted(
                                        grant.getMetadata().getNamespace(),
                                        grant.getMetadata().getName()))
                        .contains(notRevokedBullet)
                        .doesNotContain(ownRoutineKey);

                // and: the Grant keeps its finalizer
                await().during(Duration.ofSeconds(1))
                        .atMost(Duration.ofSeconds(2))
                        .until(() -> grants.get() != null);

                // and: the revoke on own() is rolled back with the failed delete
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                                roleName,
                                ownRoutineKey))
                        .isTrue();
                assertThatPrivileges(clusterConnectionDb, grant, otherRoutineKey, Set.of(EXECUTE));
            } finally {
                // cleanup: remove the finalizer, as the admin cannot finish the delete
                deleteWithoutFinalizer(grants);

                execute(clusterConnectionDb, databaseName, "drop function if exists {0}.own()", schemaQuoted);
                execute(clusterConnectionDb, databaseName, "drop function if exists {0}.other()", schemaQuoted);
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "revoke usage on schema {0} from {1}",
                        schemaQuoted,
                        quotedName(GRANTOR_ROLE));
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "revoke usage on schema {0} from {1}",
                        schemaQuoted,
                        quotedName(SECOND_GRANTOR_ROLE));
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "revoke usage on schema {0} from {1}",
                        schemaQuoted,
                        quotedName(NON_OWNER_ADMIN_ROLE));
                execute(
                        clusterConnectionMain,
                        clusterConnectionMain.getSpec().getDatabase(),
                        "drop role if exists {0}",
                        quotedName(GRANTOR_ROLE));
                execute(
                        clusterConnectionMain,
                        clusterConnectionMain.getSpec().getDatabase(),
                        "drop role if exists {0}",
                        quotedName(SECOND_GRANTOR_ROLE));
                execute(
                        clusterConnectionMain,
                        clusterConnectionMain.getSpec().getDatabase(),
                        "drop role if exists {0}",
                        quotedName(NON_OWNER_ADMIN_ROLE));
            }
        }

        @Test
        @DisplayName(
                "Should reconcile to ERROR when the admin cannot grant on all routines because one has another owner")
        void errorWhenAdminCannotGrantOnAllRoutines() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);
            var roleName = role.getSpec().getName();
            var routineKey = routineKey(schemaName, "calc()");
            var ownRoutineKey = routineKey(schemaName, "own()");

            var adminConnection = givenNonOwnerAdminConnection(
                    clusterConnectionMain, clusterConnectionDb, databaseName, schemaQuoted);

            var grantName = "test-grant-not-granted-on-all-routines";
            var grants = kubernetesClient.resources(Grant.class).withName(grantName);

            // The routine is owned by the superuser; the admin holds EXECUTE only through PUBLIC, without the grant
            // option
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "create function {0}.calc() returns integer language sql as 'select 1'",
                    schemaQuoted);

            try {
                // The admin owns own(), so PostgreSQL applies the bulk grant on it; without the built-in EXECUTE of
                // PUBLIC, has_function_privilege shows only that grant
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "create function {0}.own() returns integer language sql as 'select 1'",
                        schemaQuoted);
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "alter function {0}.own() owner to {1}",
                        schemaQuoted,
                        quotedName(NON_OWNER_ADMIN_ROLE));
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "revoke execute on function {0}.own() from public",
                        schemaQuoted);

                // when
                var grant = given.one()
                        .grant()
                        .withName(grantName)
                        .withClusterConnectionName(adminConnection.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withSchema(schemaName)
                        .withRole(roleName)
                        .withObjectType(ROUTINE)
                        .withObjects(List.of())
                        .withPrivileges(EXECUTE)
                        .returnFirst();

                // then: the bulk grant on own() is rolled back with the failed one on calc()
                assertThat(grant).isNotNull().extracting(Grant::getStatus).satisfies(status -> {
                    assertThat(status.getPhase()).isEqualTo(CRPhase.ERROR);
                    assertThat(status.getMessage())
                            .startsWith("Could not apply the listed privileges")
                            .contains("[resource=%s/%s]"
                                    .formatted(
                                            grant.getMetadata().getNamespace(),
                                            grant.getMetadata().getName()))
                            .contains("%n  • %s: not granted [EXECUTE]".formatted(routineKey))
                            .doesNotContain(ownRoutineKey);
                });

                assertThatNoPrivileges(clusterConnectionDb, grant, routineKey);
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')",
                                roleName,
                                ownRoutineKey))
                        .isFalse();
            } finally {
                // cleanup: delete the Grant while its admin can still read the schema
                grants.withTimeout(5, TimeUnit.SECONDS).delete();
                execute(clusterConnectionDb, databaseName, "drop function if exists {0}.calc()", schemaQuoted);
                execute(clusterConnectionDb, databaseName, "drop function if exists {0}.own()", schemaQuoted);
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "revoke usage on schema {0} from {1}",
                        schemaQuoted,
                        quotedName(NON_OWNER_ADMIN_ROLE));
                execute(
                        clusterConnectionMain,
                        clusterConnectionMain.getSpec().getDatabase(),
                        "drop role if exists {0}",
                        quotedName(NON_OWNER_ADMIN_ROLE));
            }
        }

        @Test
        @DisplayName("Should list at most 100 objects in the ERROR message, and count the others")
        void errorListsAtMostHundredObjects() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);
            var routineStatements = """
                    do $$
                    declare
                        i integer;
                    begin
                        for i in select pg_catalog.generate_series(1, 101) loop
                            execute pg_catalog.format('%s function %s.calc_%%s()%s', i);
                        end loop;
                    end
                    $$
                    """;

            var adminConnection = givenNonOwnerAdminConnection(
                    clusterConnectionMain, clusterConnectionDb, databaseName, schemaQuoted);

            var grantName = "test-grant-at-most-hundred-objects";
            var grants = kubernetesClient.resources(Grant.class).withName(grantName);

            // The routines are owned by the superuser; the admin holds EXECUTE only through PUBLIC, without the grant
            // option
            execute(
                    clusterConnectionDb,
                    databaseName,
                    routineStatements.formatted(
                            "create", dsl().render(schemaQuoted), " returns integer language sql as ''select 1''"));

            try (var logCapture = new LogCapture(GrantReconciler.class)) {
                // when
                var grant = given.one()
                        .grant()
                        .withName(grantName)
                        .withClusterConnectionName(adminConnection.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withSchema(schemaName)
                        .withRole(role.getSpec().getName())
                        .withObjectType(ROUTINE)
                        .withObjects(List.of())
                        .withPrivileges(EXECUTE)
                        .returnFirst();

                // then
                assertThat(grant).isNotNull().extracting(Grant::getStatus).satisfies(status -> {
                    assertThat(status.getPhase()).isEqualTo(CRPhase.ERROR);
                    assertThat(status.getMessage())
                            .startsWith("Could not apply the listed privileges")
                            .contains("[resource=%s/%s]"
                                    .formatted(
                                            grant.getMetadata().getNamespace(),
                                            grant.getMetadata().getName()))
                            .endsWith("%n  and 1 more, see the log of the operator".formatted());
                    assertThat(Objects.requireNonNull(status.getMessage())
                                    .lines()
                                    .filter(line -> line.startsWith("  • ")))
                            .hasSize(100);
                });

                // and: the log of the operator keeps the full list
                assertThat(loggedList(logCapture, "Could not apply the privileges of Grant"))
                        .hasSize(101);
            } finally {
                // cleanup: delete the Grant while its admin can still read the schema
                grants.withTimeout(5, TimeUnit.SECONDS).delete();
                execute(
                        clusterConnectionDb,
                        databaseName,
                        routineStatements.formatted("drop", dsl().render(schemaQuoted), ""));
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "revoke usage on schema {0} from {1}",
                        schemaQuoted,
                        quotedName(NON_OWNER_ADMIN_ROLE));
                execute(
                        clusterConnectionMain,
                        clusterConnectionMain.getSpec().getDatabase(),
                        "drop role if exists {0}",
                        quotedName(NON_OWNER_ADMIN_ROLE));
            }
        }

        @Test
        @DisplayName(
                "Should reconcile to ERROR with one line for a listed object whose grant and whose revoke both fail")
        void errorWhenAdminCannotGrantNorRevokeOnListedObject() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);
            var roleName = role.getSpec().getName();
            var table = dsl().render(quotedName(schemaName, "test_table"));

            var adminConnection = givenNonOwnerAdminConnection(
                    clusterConnectionMain, clusterConnectionDb, databaseName, schemaQuoted);
            execute(
                    clusterConnectionMain,
                    clusterConnectionMain.getSpec().getDatabase(),
                    "drop role if exists {0}",
                    quotedName(GRANTOR_ROLE));
            execute(
                    clusterConnectionMain,
                    clusterConnectionMain.getSpec().getDatabase(),
                    "create role {0}",
                    quotedName(GRANTOR_ROLE));

            var grantName = "test-grant-not-granted-nor-revoked";
            var grants = kubernetesClient.resources(Grant.class).withName(grantName);

            // The delete of this Grant never finishes, so the finally removes the finalizer, also when an assertion
            // fails
            try {
                // The superuser owns the table; the admin holds SELECT without the grant option, so PostgreSQL only
                // warns on its grant of INSERT and on its revoke of SELECT
                createTable(clusterConnectionDb, databaseName, schemaName, "test_table");
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "grant select on {0} to {1}",
                        quotedName(schemaName, "test_table"),
                        quotedName(NON_OWNER_ADMIN_ROLE));
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "grant usage on schema {0} to {1}",
                        schemaQuoted,
                        quotedName(GRANTOR_ROLE));
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "grant select on {0} to {1} with grant option",
                        quotedName(schemaName, "test_table"),
                        quotedName(GRANTOR_ROLE));
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "set role {0}; grant select on {1} to {2}; reset role",
                        quotedName(GRANTOR_ROLE),
                        quotedName(schemaName, "test_table"),
                        quotedName(roleName));

                // when: the spec lists the table without SELECT, so the reconcile revokes it, and asks for INSERT
                var grant = given.one()
                        .grant()
                        .withName(grantName)
                        .withClusterConnectionName(adminConnection.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withSchema(schemaName)
                        .withRole(roleName)
                        .withObjectType(TABLE)
                        .withObjects("test_table")
                        .withPrivileges(INSERT)
                        .returnFirst();

                // then
                assertThat(grant).isNotNull().extracting(Grant::getStatus).satisfies(status -> {
                    assertThat(status.getPhase()).isEqualTo(CRPhase.ERROR);
                    assertThat(status.getMessage())
                            .startsWith("Could not apply the listed privileges")
                            .contains("[resource=%s/%s]"
                                    .formatted(
                                            grant.getMetadata().getNamespace(),
                                            grant.getMetadata().getName()))
                            .endsWith("%n  • %s: not granted [INSERT], not revoked SELECT (granted by %s)"
                                    .formatted(table, GRANTOR_ROLE))
                            .containsOnlyOnce(table);
                });

                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_table_privilege({0}, {1}, 'INSERT')",
                                roleName,
                                table))
                        .isFalse();
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_table_privilege({0}, {1}, 'SELECT')",
                                roleName,
                                table))
                        .isTrue();
            } finally {
                // cleanup: remove the finalizer, as the admin cannot revoke the grant of the grantor role
                deleteWithoutFinalizer(grants);

                execute(
                        clusterConnectionDb,
                        databaseName,
                        "drop table if exists {0}",
                        quotedName(schemaName, "test_table"));
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "revoke usage on schema {0} from {1}",
                        schemaQuoted,
                        quotedName(GRANTOR_ROLE));
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "revoke usage on schema {0} from {1}",
                        schemaQuoted,
                        quotedName(NON_OWNER_ADMIN_ROLE));
                execute(
                        clusterConnectionMain,
                        clusterConnectionMain.getSpec().getDatabase(),
                        "drop role if exists {0}",
                        quotedName(GRANTOR_ROLE));
                execute(
                        clusterConnectionMain,
                        clusterConnectionMain.getSpec().getDatabase(),
                        "drop role if exists {0}",
                        quotedName(NON_OWNER_ADMIN_ROLE));
            }
        }

        @Test
        @DisplayName(
                "Should reconcile to ERROR and name only the grantor whose grant stays when the revoke of a superuser admin removes the grant of the owner")
        void errorNamesOnlyGrantorWhoseGrantStays() {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);
            var roleName = role.getSpec().getName();
            var table = dsl().render(quotedName(schemaName, "test_table"));

            execute(
                    clusterConnectionMain,
                    clusterConnectionMain.getSpec().getDatabase(),
                    "drop role if exists {0}",
                    quotedName(GRANTOR_ROLE));
            execute(
                    clusterConnectionMain,
                    clusterConnectionMain.getSpec().getDatabase(),
                    "create role {0}",
                    quotedName(GRANTOR_ROLE));

            var grantName = "test-grant-not-revoked-after-owner";
            var grants = kubernetesClient.resources(Grant.class).withName(grantName);

            // The delete of this Grant never finishes, so the finally removes the finalizer, also when an assertion
            // fails
            try {
                // The superuser owns the table and is the admin, so its revoke of SELECT removes only the grant of
                // the owner; the grant of the grantor role stays
                createTable(clusterConnectionDb, databaseName, schemaName, "test_table");
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "grant select on {0} to {1}",
                        quotedName(schemaName, "test_table"),
                        quotedName(roleName));
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "grant usage on schema {0} to {1}",
                        schemaQuoted,
                        quotedName(GRANTOR_ROLE));
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "grant select on {0} to {1} with grant option",
                        quotedName(schemaName, "test_table"),
                        quotedName(GRANTOR_ROLE));
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "set role {0}; grant select on {1} to {2}; reset role",
                        quotedName(GRANTOR_ROLE),
                        quotedName(schemaName, "test_table"),
                        quotedName(roleName));

                // when: the spec lists the table without SELECT, so the reconcile revokes it
                var grant = given.one()
                        .grant()
                        .withName(grantName)
                        .withClusterConnectionName(
                                clusterConnectionDb.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withSchema(schemaName)
                        .withRole(roleName)
                        .withObjectType(TABLE)
                        .withObjects("test_table")
                        .withPrivileges(INSERT)
                        .returnFirst();

                // then: the message names the grantor role, but not the owner, whose grant the revoke removed
                assertThat(grant).isNotNull().extracting(Grant::getStatus).satisfies(status -> {
                    assertThat(status.getPhase()).isEqualTo(CRPhase.ERROR);
                    assertThat(status.getMessage())
                            .startsWith("Could not apply the listed privileges")
                            .contains("[resource=%s/%s]"
                                    .formatted(
                                            grant.getMetadata().getNamespace(),
                                            grant.getMetadata().getName()))
                            .endsWith("%n  • %s: not revoked SELECT (granted by %s)".formatted(table, GRANTOR_ROLE))
                            .containsOnlyOnce(table);
                });

                // and: the revoke of the grant of the owner and the grant of INSERT are rolled back
                assertThat(roleHasTableAclEntryOfOwner(
                                clusterConnectionDb, databaseName, roleName, schemaName, "test_table"))
                        .isTrue();
                assertThat(roleHasPrivilege(
                                clusterConnectionDb,
                                databaseName,
                                "has_table_privilege({0}, {1}, 'INSERT')",
                                roleName,
                                table))
                        .isFalse();
            } finally {
                // cleanup: remove the finalizer, as the admin cannot revoke the grant of the grantor role
                deleteWithoutFinalizer(grants);

                execute(
                        clusterConnectionDb,
                        databaseName,
                        "drop table if exists {0}",
                        quotedName(schemaName, "test_table"));
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "revoke usage on schema {0} from {1}",
                        schemaQuoted,
                        quotedName(GRANTOR_ROLE));
                execute(
                        clusterConnectionMain,
                        clusterConnectionMain.getSpec().getDatabase(),
                        "drop role if exists {0}",
                        quotedName(GRANTOR_ROLE));
            }
        }
    }

    @Nested
    class ExactNameTests {
        @ParameterizedTest
        @ValueSource(strings = {EXACT_ROLE, "PUBLIC"})
        @DisplayName(
                "Should grant and revoke on the role with the exact name, also for upper-case letters and a role named PUBLIC")
        void grantToRoleWithExactName(String roleName) {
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
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var mainDatabaseName = clusterConnectionMain.getSpec().getDatabase();
            var table = dsl().render(quotedName(schemaName, "test_table"));

            // A role `public` cannot exist, so the role `PUBLIC` has no lower-case twin.
            var twinName = roleName.toLowerCase(Locale.ROOT);
            var hasTwin = !twinName.equals(PUBLIC_ROLE);

            if (hasTwin) {
                createRoleAndLowerCaseTwin(clusterConnectionMain, mainDatabaseName, roleName);
            } else {
                execute(clusterConnectionMain, mainDatabaseName, "drop role if exists {0}", quotedName(roleName));
                execute(clusterConnectionMain, mainDatabaseName, "create role {0}", quotedName(roleName));
            }
            createTable(clusterConnectionDb, databaseName, schemaName, "test_table");
            if (hasTwin) {
                execute(
                        clusterConnectionDb,
                        databaseName,
                        "grant select on {0} to {1}",
                        quotedName(schemaName, "test_table"),
                        quotedName(twinName));
            }

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema(schemaName)
                    .withRole(roleName)
                    .withObjectType(TABLE)
                    .withObjects("test_table")
                    .withPrivileges(SELECT)
                    .returnFirst();

            // then
            assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_table_privilege({0}, {1}, 'SELECT')",
                            roleName,
                            table))
                    .isTrue();
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_table_privilege({0}, {1}, 'SELECT')",
                            PUBLIC_ROLE,
                            table))
                    .isFalse();

            // when: privileges change to none
            var initialGeneration = grant.getStatus().getObservedGeneration();

            grant.getSpec().setPrivileges(List.of());

            applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1);

            // then
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_table_privilege({0}, {1}, 'SELECT')",
                            roleName,
                            table))
                    .isFalse();

            // cleanup
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();
            deleteTable(clusterConnectionDb, databaseName, schemaName, "test_table");
            if (hasTwin) {
                dropRoleAndLowerCaseTwin(clusterConnectionMain, mainDatabaseName, roleName);
            } else {
                execute(clusterConnectionMain, mainDatabaseName, "drop role {0}", quotedName(roleName));
            }
        }

        @ParameterizedTest
        @EnumSource(
                value = GrantObjectType.class,
                names = {"TABLE", "SEQUENCE"})
        @DisplayName(
                "Should grant and revoke on all objects of a mixed-case schema, not of the lower-case schema with the same name")
        void grantOnAllObjectsOfMixedCaseSchema(GrantObjectType objectType) {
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
            var isTable = objectType == TABLE;
            var objectName = isTable ? "test_table" : "test_sequence";
            var createStatement = isTable ? "create table {0} (id integer)" : "create sequence {0}";
            var privilegeCheck =
                    isTable ? "has_table_privilege({0}, {1}, 'SELECT')" : "has_sequence_privilege({0}, {1}, 'USAGE')";
            var mixedCaseObject = dsl().render(quotedName("Reporting", objectName));
            var lowerCaseObject = dsl().render(quotedName("reporting", objectName));

            createRoleAndLowerCaseTwin(clusterConnectionMain, mainDatabaseName, EXACT_ROLE);
            execute(clusterConnectionDb, databaseName, "create schema {0}", quotedName("Reporting"));
            execute(clusterConnectionDb, databaseName, "create schema {0}", quotedName("reporting"));
            execute(clusterConnectionDb, databaseName, createStatement, quotedName("Reporting", objectName));
            execute(clusterConnectionDb, databaseName, createStatement, quotedName("reporting", objectName));

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema("Reporting")
                    .withRole(EXACT_ROLE)
                    .withObjectType(objectType)
                    .withObjects(List.of())
                    .withPrivileges(isTable ? SELECT : USAGE)
                    .returnFirst();

            // then
            assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, privilegeCheck, EXACT_ROLE, mixedCaseObject))
                    .isTrue();
            assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, privilegeCheck, EXACT_ROLE, lowerCaseObject))
                    .isFalse();

            // when
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, privilegeCheck, EXACT_ROLE, mixedCaseObject))
                    .isFalse();

            // cleanup
            execute(clusterConnectionDb, databaseName, "drop schema {0} cascade", quotedName("Reporting"));
            execute(clusterConnectionDb, databaseName, "drop schema {0} cascade", quotedName("reporting"));
            dropRoleAndLowerCaseTwin(clusterConnectionMain, mainDatabaseName, EXACT_ROLE);
        }

        @Test
        @DisplayName(
                "Should grant and revoke on the database for the role with the exact name, not for its lower-case twin")
        void grantOnDatabaseToRoleWithExactName() {
            // given
            var clusterConnectionMain = given.one().clusterConnection().returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var mainDatabaseName = clusterConnectionMain.getSpec().getDatabase();

            createRoleAndLowerCaseTwin(clusterConnectionMain, mainDatabaseName, EXACT_ROLE);
            // A lookup that folds the name would find the twin as the owner, or read the privilege of the twin
            execute(
                    clusterConnectionMain,
                    mainDatabaseName,
                    "alter database {0} owner to {1}",
                    quotedName(databaseName),
                    quotedName(EXACT_ROLE_TWIN));
            execute(
                    clusterConnectionMain,
                    mainDatabaseName,
                    "grant create on database {0} to {1}",
                    quotedName(databaseName),
                    quotedName(EXACT_ROLE_TWIN));

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withRole(EXACT_ROLE)
                    .withObjectType(DATABASE)
                    .withPrivileges(CREATE)
                    .returnFirst();

            // then
            assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(roleHasPrivilege(
                            clusterConnectionMain,
                            mainDatabaseName,
                            "has_database_privilege({0}, {1}, 'CREATE')",
                            EXACT_ROLE,
                            databaseName))
                    .isTrue();

            // when
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThat(roleHasPrivilege(
                            clusterConnectionMain,
                            mainDatabaseName,
                            "has_database_privilege({0}, {1}, 'CREATE')",
                            EXACT_ROLE,
                            databaseName))
                    .isFalse();
            assertThat(roleHasPrivilege(
                            clusterConnectionMain,
                            mainDatabaseName,
                            "has_database_privilege({0}, {1}, 'CREATE')",
                            EXACT_ROLE_TWIN,
                            databaseName))
                    .isTrue();

            // cleanup
            execute(
                    clusterConnectionMain,
                    mainDatabaseName,
                    "alter database {0} owner to current_user",
                    quotedName(databaseName));
            dropRoleAndLowerCaseTwin(clusterConnectionMain, mainDatabaseName, EXACT_ROLE);
        }

        @Test
        @DisplayName(
                "Should grant and revoke on the mixed-case schema for the role with the exact name, not for the lower-case twins")
        void grantOnSchemaToRoleWithExactName() {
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

            createRoleAndLowerCaseTwin(clusterConnectionMain, mainDatabaseName, EXACT_ROLE);
            execute(clusterConnectionDb, databaseName, "create schema {0}", quotedName("Reporting"));
            execute(clusterConnectionDb, databaseName, "create schema {0}", quotedName("reporting"));
            // A lookup that folds the name would find the twin as the owner, or read the privilege of the twin
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "alter schema {0} owner to {1}",
                    quotedName("Reporting"),
                    quotedName(EXACT_ROLE_TWIN));
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "grant usage on schema {0} to {1}",
                    quotedName("Reporting"),
                    quotedName(EXACT_ROLE_TWIN));

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema("Reporting")
                    .withRole(EXACT_ROLE)
                    .withObjectType(SCHEMA)
                    .withPrivileges(USAGE)
                    .returnFirst();

            // then
            assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_schema_privilege({0}, {1}, 'USAGE')",
                            EXACT_ROLE,
                            "Reporting"))
                    .isTrue();
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_schema_privilege({0}, {1}, 'USAGE')",
                            EXACT_ROLE,
                            "reporting"))
                    .isFalse();

            // when
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_schema_privilege({0}, {1}, 'USAGE')",
                            EXACT_ROLE,
                            "Reporting"))
                    .isFalse();
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_schema_privilege({0}, {1}, 'USAGE')",
                            EXACT_ROLE_TWIN,
                            "Reporting"))
                    .isTrue();

            // cleanup
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "alter schema {0} owner to current_user",
                    quotedName("Reporting"));
            execute(clusterConnectionDb, databaseName, "drop schema {0} cascade", quotedName("Reporting"));
            execute(clusterConnectionDb, databaseName, "drop schema {0} cascade", quotedName("reporting"));
            dropRoleAndLowerCaseTwin(clusterConnectionMain, mainDatabaseName, EXACT_ROLE);
        }

        @ParameterizedTest
        @EnumSource(
                value = GrantObjectType.class,
                names = {"TABLE", "SEQUENCE"})
        @DisplayName(
                "Should find that the role with the exact name owns the listed object of the mixed-case schema, not its lower-case twin")
        void readyWhenRoleWithExactNameOwnsObject(GrantObjectType objectType) {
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
            var isTable = objectType == TABLE;
            var objectName = isTable ? "test_table" : "test_sequence";
            var createStatement = isTable ? "create table {0} (id integer)" : "create sequence {0}";

            createRoleAndLowerCaseTwin(clusterConnectionMain, mainDatabaseName, EXACT_ROLE);
            execute(clusterConnectionDb, databaseName, "create schema {0}", quotedName("Reporting"));
            execute(clusterConnectionDb, databaseName, "create schema {0}", quotedName("reporting"));
            execute(clusterConnectionDb, databaseName, createStatement, quotedName("Reporting", objectName));
            execute(clusterConnectionDb, databaseName, createStatement, quotedName("reporting", objectName));
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "alter %s {0} owner to {1}".formatted(isTable ? "table" : "sequence"),
                    quotedName("Reporting", objectName),
                    quotedName(EXACT_ROLE));

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema("Reporting")
                    .withRole(EXACT_ROLE)
                    .withObjectType(objectType)
                    .withObjects(objectName)
                    .withPrivileges(isTable ? SELECT : USAGE)
                    .returnFirst();

            // then
            assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(grant.getStatus().getMessage())
                    .startsWith("The role is the owner of the listed")
                    .endsWith("%n  • \"Reporting\".\"%s\"".formatted(objectName));

            // cleanup
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();
            execute(clusterConnectionDb, databaseName, "drop schema {0} cascade", quotedName("Reporting"));
            execute(clusterConnectionDb, databaseName, "drop schema {0} cascade", quotedName("reporting"));
            dropRoleAndLowerCaseTwin(clusterConnectionMain, mainDatabaseName, EXACT_ROLE);
        }

        @Test
        @DisplayName("Should reconcile to ERROR and still delete the Grant when its role exists only in lower case")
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

            var schema = given.one()
                    .schema()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var mainDatabaseName = clusterConnectionMain.getSpec().getDatabase();
            var table = dsl().render(quotedName(schemaName, "test_table"));

            execute(clusterConnectionMain, mainDatabaseName, "drop role if exists {0}", quotedName(EXACT_ROLE));
            execute(clusterConnectionMain, mainDatabaseName, "drop role if exists {0}", quotedName(EXACT_ROLE_TWIN));
            execute(clusterConnectionMain, mainDatabaseName, "create role {0}", quotedName(EXACT_ROLE_TWIN));
            createTable(clusterConnectionDb, databaseName, schemaName, "test_table");
            // The ACL entry of the twin makes this test fail when the delete does not check that the role exists
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "grant select on {0} to {1}",
                    quotedName(schemaName, "test_table"),
                    quotedName(EXACT_ROLE_TWIN));

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema(schemaName)
                    .withRole(EXACT_ROLE)
                    .withObjectType(TABLE)
                    .withObjects("test_table")
                    .withPrivileges(SELECT)
                    .returnFirst();

            // then
            assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);

            // when
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThat(kubernetesClient.resources(Grant.class).resource(grant).get())
                    .isNull();
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_table_privilege({0}, {1}, 'SELECT')",
                            EXACT_ROLE_TWIN,
                            table))
                    .isTrue();

            // cleanup
            deleteTable(clusterConnectionDb, databaseName, schemaName, "test_table");
            execute(clusterConnectionMain, mainDatabaseName, "drop role {0}", quotedName(EXACT_ROLE_TWIN));
        }

        @Test
        @DisplayName("Should reconcile to ERROR and still delete the Grant when its schema exists only in lower case")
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

            var role = given.one()
                    .role()
                    .withClusterConnectionName(
                            clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var roleName = role.getSpec().getName();
            var lowerCaseTable = dsl().render(quotedName("reporting", "test_table"));

            execute(clusterConnectionDb, databaseName, "create schema {0}", quotedName("reporting"));
            createTable(clusterConnectionDb, databaseName, "reporting", "test_table");
            execute(
                    clusterConnectionDb,
                    databaseName,
                    "grant select on {0} to {1}",
                    quotedName("reporting", "test_table"),
                    quotedName(roleName));

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withSchema("Reporting")
                    .withRole(roleName)
                    .withObjectType(TABLE)
                    .withObjects(List.of())
                    .withPrivileges(SELECT)
                    .returnFirst();

            // then
            assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);

            // when
            kubernetesClient
                    .resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThat(kubernetesClient.resources(Grant.class).resource(grant).get())
                    .isNull();
            assertThat(roleHasPrivilege(
                            clusterConnectionDb,
                            databaseName,
                            "has_table_privilege({0}, {1}, 'SELECT')",
                            roleName,
                            lowerCaseTable))
                    .isTrue();

            // cleanup
            execute(clusterConnectionDb, databaseName, "drop schema {0} cascade", quotedName("reporting"));
        }
    }

    @Test
    @DisplayName("When the ClusterConnection of an up-to-date Grant is back, the Grant should be reconciled to READY")
    void upToDateGrant_afterPendingClusterConnection_setsReady() {
        // given: a reconciled Grant
        var clusterConnection = given.one().clusterConnection().returnFirst();

        var role = given.one()
                .role()
                .withClusterConnectionName(clusterConnection.getMetadata().getName())
                .returnFirst();

        var database = given.one()
                .database()
                .withClusterConnectionName(clusterConnection.getMetadata().getName())
                .withReclaimPolicy(DELETE)
                .returnFirst();

        var grant = given.one()
                .grant()
                .withClusterConnectionName(clusterConnection.getMetadata().getName())
                .withDatabase(database.getSpec().getName())
                .withRole(role.getSpec().getName())
                .withObjectType(DATABASE)
                .withPrivileges(CONNECT)
                .returnFirst();

        // and: the ClusterConnection is not available for a while, and a spec change starts a reconcile
        breakClusterConnection(kubernetesClient, clusterConnection);
        grant.getSpec().setPrivileges(List.of(CONNECT, CREATE));

        var pendingGrant = applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= 2L);

        assertThat(pendingGrant.getStatus().getPhase()).isEqualTo(CRPhase.PENDING);

        // when: the ClusterConnection is available again, and the spec is back to the reconciled one
        restoreClusterConnection(kubernetesClient, clusterConnection);
        grant.getSpec().setPrivileges(List.of(CONNECT));

        var updatedGrant = applyGrant(grant, g -> g.getStatus().getObservedGeneration() >= 3L);

        // then
        assertThat(updatedGrant.getStatus().getPhase()).isEqualTo(CRPhase.READY);
        assertThat(updatedGrant.getStatus().getMessage()).isNull();
    }

    @Test
    @DisplayName(
            "When the database does not exist, the Grant should be in ERROR, and be READY after the database is created")
    void createGrant_missingDatabase_setsErrorThenReady() {
        // given
        var clusterConnection = given.one().clusterConnection().returnFirst();

        var databaseName = "test-grant-missing-database";

        // when
        var grant = given.one()
                .grant()
                .withClusterConnectionName(clusterConnection.getMetadata().getName())
                .withDatabase(databaseName)
                .withObjectType(DATABASE)
                .withPrivileges(CONNECT)
                .returnFirst();

        // then
        assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
        assertThat(grant.getStatus().getMessage())
                .isEqualTo("The database does not exist [resource=%s/%s, spec.database=%s]"
                        .formatted(
                                grant.getMetadata().getNamespace(),
                                grant.getMetadata().getName(),
                                databaseName));

        // when: the database is created, and a spec change triggers the next reconcile
        given.one()
                .database()
                .withClusterConnectionName(clusterConnection.getMetadata().getName())
                .withName(databaseName)
                .withReclaimPolicy(DELETE)
                .returnFirst();

        var generation = grant.getStatus().getObservedGeneration();

        grant.getSpec().setPrivileges(List.of(CONNECT, CREATE));

        var updatedGrant = applyGrant(grant, g -> g.getStatus().getObservedGeneration() > generation);

        // then
        assertThat(updatedGrant.getStatus().getPhase()).isEqualTo(CRPhase.READY);
        assertThat(updatedGrant.getStatus().getMessage()).isNull();
    }

    @Test
    @DisplayName("When the database of a Grant no longer exists, the delete should finish")
    void deleteGrant_databaseGone_finishes() {
        // given
        var clusterConnection = given.one().clusterConnection().returnFirst();

        var database = given.one()
                .database()
                .withClusterConnectionName(clusterConnection.getMetadata().getName())
                .withReclaimPolicy(DELETE)
                .returnFirst();

        var grant = given.one()
                .grant()
                .withClusterConnectionName(clusterConnection.getMetadata().getName())
                .withDatabase(database.getSpec().getName())
                .withObjectType(DATABASE)
                .withPrivileges(CONNECT)
                .returnFirst();

        assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);

        dropDatabase(kubernetesClient, database);

        // when
        kubernetesClient
                .resources(Grant.class)
                .resource(grant)
                .withTimeout(5, TimeUnit.SECONDS)
                .delete();

        // then
        assertThat(kubernetesClient.resources(Grant.class).resource(grant).get())
                .isNull();
    }

    private Grant applyGrant(Grant grant, Predicate<Grant> condition) {
        var namespace = kubernetesClient.getNamespace();

        grant.getMetadata().setManagedFields(null);
        grant.getMetadata().setResourceVersion(null);

        var applied = kubernetesClient
                .resources(Grant.class)
                .inNamespace(namespace)
                .resource(grant)
                .serverSideApply();

        return kubernetesClient
                .resources(Grant.class)
                .inNamespace(namespace)
                .withName(applied.getMetadata().getName())
                .waitUntilCondition(condition, 5, TimeUnit.SECONDS);
    }

    private static void assertThatGrantHasStatus(Grant grant, CRStatus expectedStatus, OffsetDateTime now) {
        assertThat(grant)
                .isNotNull()
                .extracting(Grant::getStatus)
                .satisfies(status -> {
                    assertThat(status.getLastProbeTime()).isAfter(now);
                    assertThat(status.getLastPhaseTransitionTime()).isAfter(now);
                })
                .usingRecursiveComparison()
                .ignoringFields("message", "lastProbeTime", "lastPhaseTransitionTime")
                .isEqualTo(expectedStatus);
    }

    private void createTable(
            ClusterConnection clusterConnection, String databaseName, String schemaName, String tableName) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            dsl.createTable(quotedName(schemaName, tableName))
                    .column("id", SQLDataType.INTEGER)
                    .execute();
        }
    }

    /// Creates a login role that owns nothing and does not inherit the owner's privileges, with usage on the schema,
    /// and a ClusterConnection that uses it as the admin.
    private ClusterConnection givenNonOwnerAdminConnection(
            ClusterConnection clusterConnectionMain,
            ClusterConnection clusterConnectionDb,
            String databaseName,
            Name schemaQuoted) {
        execute(clusterConnectionMain, clusterConnectionMain.getSpec().getDatabase(), """
                do $$
                begin
                    if not exists (select from pg_catalog.pg_roles where rolname = '%s') then
                        create role %s with login password '%s';
                    end if;
                end
                $$
                """.formatted(
                        NON_OWNER_ADMIN_ROLE, NON_OWNER_ADMIN_ROLE, NON_OWNER_ADMIN_PASSWORD));
        execute(
                clusterConnectionDb,
                databaseName,
                "grant usage on schema {0} to {1}",
                schemaQuoted,
                quotedName(NON_OWNER_ADMIN_ROLE));

        var adminSecretRef = given.one()
                .secretRef()
                .withUsername(NON_OWNER_ADMIN_ROLE)
                .withPassword(NON_OWNER_ADMIN_PASSWORD)
                .returnFirst();

        return given.one()
                .clusterConnection()
                .withDatabase(databaseName)
                .withAdminSecretRef(adminSecretRef)
                .returnFirst();
    }

    /// The entries of the list that a log record with the given message start holds as its last parameter.
    private static List<String> loggedList(LogCapture logCapture, String messageStart) {
        var logRecord = await().atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(100))
                .until(
                        () -> logCapture.records().stream()
                                .filter(r -> Objects.requireNonNullElse(r.getMessage(), "")
                                        .startsWith(messageStart))
                                .findFirst(),
                        Optional::isPresent)
                .orElseThrow();

        var parameters = Objects.requireNonNull(logRecord.getParameters());

        return List.of(String.valueOf(parameters[parameters.length - 1]).split("\n  • "));
    }

    private void execute(ClusterConnection clusterConnection, String databaseName, String sql, QueryPart... parts) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            dsl.execute(sql, parts);
        }
    }

    /// The key of a routine in the map of [GrantService#determineCurrentObjectPrivileges].
    /// The test schema names contain a hyphen, so PostgreSQL always quotes them.
    private static String routineKey(String schemaName, String signature) {
        return "\"%s\".%s".formatted(schemaName, signature);
    }

    /// A [DSLContext] without a connection, to render names as SQL.
    private static DSLContext dsl() {
        return using(SQLDialect.POSTGRES);
    }

    private void assertThatTableHasNoAcl(
            ClusterConnection clusterConnection, String databaseName, String schemaName, String tableName) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            var hasNoAcl = dsl.fetchValue(
                    "select relacl is null from pg_catalog.pg_class where oid = {0}::regclass",
                    val(dsl.render(quotedName(schemaName, tableName))));

            assertThat(hasNoAcl).isEqualTo(true);
        }
    }

    /// Creates the role with the exact name and a role with the same name in lower case, so that a lookup that folds
    /// the name finds the wrong role instead of failing.
    private void createRoleAndLowerCaseTwin(ClusterConnection clusterConnection, String databaseName, String roleName) {
        for (var name : List.of(roleName, roleName.toLowerCase(Locale.ROOT))) {
            execute(clusterConnection, databaseName, "drop role if exists {0}", quotedName(name));
            execute(clusterConnection, databaseName, "create role {0}", quotedName(name));
        }
    }

    private void dropRoleAndLowerCaseTwin(ClusterConnection clusterConnection, String databaseName, String roleName) {
        execute(clusterConnection, databaseName, "drop role {0}", quotedName(roleName));
        execute(clusterConnection, databaseName, "drop role {0}", quotedName(roleName.toLowerCase(Locale.ROOT)));
    }

    /// Whether the role holds the privilege, as PostgreSQL itself reports it with a `has_*_privilege` function,
    /// independent of the ACL reader of [GrantService]. The role name `{0}` and the object `{1}` are bind values.
    /// The role name `public` means `PUBLIC`, every other name is the exact role name.
    private boolean roleHasPrivilege(
            ClusterConnection clusterConnection,
            String databaseName,
            String privilegeCheck,
            String roleName,
            String object) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            return Objects.equals(
                    dsl.fetchValue("select pg_catalog.%s".formatted(privilegeCheck), val(roleName), val(object)), true);
        }
    }

    /// Whether the ACL of the type has an entry for the role, read from `pg_type` independent of the type filter of
    /// [GrantService].
    private boolean roleHasTypeAclEntry(
            ClusterConnection clusterConnection,
            String databaseName,
            String roleName,
            String schemaName,
            String typeName) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            return Objects.equals(
                    dsl.fetchValue("""
                            select exists (
                                select 1
                                from pg_catalog.pg_type t
                                cross join pg_catalog.aclexplode(t.typacl) a
                                where t.oid = {0}::regtype
                                  and a.grantee = pg_catalog.quote_ident({1})::regrole
                            )
                            """, val(dsl.render(quotedName(schemaName, typeName))), val(roleName)), true);
        }
    }

    /// Whether the ACL of the table has an entry of the owner that grants SELECT to the role, read from `pg_class`
    /// independent of the ACL reader of [GrantService].
    private boolean roleHasTableAclEntryOfOwner(
            ClusterConnection clusterConnection,
            String databaseName,
            String roleName,
            String schemaName,
            String tableName) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            return Objects.equals(
                    dsl.fetchValue("""
                            select exists (
                                select 1
                                from pg_catalog.pg_class c
                                cross join pg_catalog.aclexplode(c.relacl) a
                                where c.oid = {0}::regclass
                                  and a.grantee = pg_catalog.quote_ident({1})::regrole
                                  and a.grantor = c.relowner
                                  and a.privilege_type = 'SELECT'
                            )
                            """, val(dsl.render(quotedName(schemaName, tableName))), val(roleName)), true);
        }
    }

    /// The SQL for an object named `{1}` in the schema `{0}`, for [OwnerTests#keepPrivilegesOfOwnerOnUnlistedObject].
    /// Its reference names the object `owned`.
    private record OwnedObject(String createStatement, String reference, Privilege privilege, String privilegeCheck) {
        static OwnedObject of(GrantObjectType objectType) {
            return switch (objectType) {
                case TABLE ->
                    new OwnedObject(
                            "create table {0}.{1} (id integer)",
                            "table {0}.owned", SELECT, "has_table_privilege({0}, {1}, 'SELECT')");
                case SEQUENCE ->
                    new OwnedObject(
                            "create sequence {0}.{1}",
                            "sequence {0}.owned", USAGE, "has_sequence_privilege({0}, {1}, 'USAGE')");
                case ROUTINE ->
                    new OwnedObject(
                            "create function {0}.{1}() returns integer language sql as 'select 1'",
                            "function {0}.owned()",
                            EXECUTE,
                            "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')");
                case TYPE ->
                    new OwnedObject(
                            "create type {0}.{1} as enum ('a')",
                            "type {0}.owned", USAGE, "has_type_privilege({0}, {1}, 'USAGE')");
                case DATABASE, SCHEMA ->
                    throw new IllegalArgumentException(
                            "No owned object for the objectType [objectType=%s]".formatted(objectType));
            };
        }
    }

    private void createTableWithSerial(
            ClusterConnection clusterConnection, String databaseName, String schemaName, String tableName) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            dsl.createTable(quotedName(schemaName, tableName))
                    .column("id", SQLDataType.BIGINT.generatedByDefaultAsIdentity())
                    .execute();
        }
    }

    private void changeTableOwner(
            ClusterConnection clusterConnection,
            String databaseName,
            String schemaName,
            String tableName,
            String owner) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            dsl.execute("alter table {0} owner to {1}", quotedName(schemaName, tableName), quotedName(owner));
        }
    }

    private void deleteTable(
            ClusterConnection clusterConnection, String databaseName, String schemaName, String tableName) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            dsl.dropTable(quotedName(schemaName, tableName)).execute();
        }
    }

    private void assertThatPrivileges(
            ClusterConnection clusterConnection, Grant grant, String objectName, Set<Privilege> expectedPrivileges) {
        var databaseName = grant.getSpec().getDatabase();

        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            var privileges = grantService.determineCurrentObjectPrivileges(dsl, grant.getSpec());

            assertThat(privileges).containsEntry(objectName, expectedPrivileges);
        }
    }

    private void assertThatNoPrivileges(ClusterConnection clusterConnection, Grant grant, String objectName) {
        var databaseName = grant.getSpec().getDatabase();

        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            var privileges = grantService.determineCurrentObjectPrivileges(dsl, grant.getSpec());

            assertThat(privileges).doesNotContainKey(objectName);
        }
    }
}
