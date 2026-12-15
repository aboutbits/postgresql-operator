package it.aboutbits.postgresql.crd.grant;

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
import lombok.RequiredArgsConstructor;
import org.eclipse.microprofile.config.ConfigProvider;
import org.jooq.DSLContext;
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

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static it.aboutbits.postgresql.core.Privilege.CONNECT;
import static it.aboutbits.postgresql.core.Privilege.CREATE;
import static it.aboutbits.postgresql.core.Privilege.EXECUTE;
import static it.aboutbits.postgresql.core.Privilege.MAINTAIN;
import static it.aboutbits.postgresql.core.Privilege.SELECT;
import static it.aboutbits.postgresql.core.Privilege.USAGE;
import static it.aboutbits.postgresql.core.ReclaimPolicy.DELETE;
import static it.aboutbits.postgresql.crd.grant.GrantObjectType.DATABASE;
import static it.aboutbits.postgresql.crd.grant.GrantObjectType.ROUTINE;
import static it.aboutbits.postgresql.crd.grant.GrantObjectType.SCHEMA;
import static it.aboutbits.postgresql.crd.grant.GrantObjectType.SEQUENCE;
import static it.aboutbits.postgresql.crd.grant.GrantObjectType.TABLE;
import static it.aboutbits.postgresql.crd.grant.GrantObjectType.TYPE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.jooq.impl.DSL.quotedName;
import static org.jooq.impl.DSL.using;
import static org.jooq.impl.DSL.val;

@QuarkusTest
@RequiredArgsConstructor
@NullMarked
class GrantReconcilerTest {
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
            void failWhenDatabaseIsBlankOrEmptyString(
                    String blankOrEmptyString
            ) {
                // then
                assertThatExceptionOfType(KubernetesClientException.class).isThrownBy(() ->
                        // given / when
                        given.one()
                                .grant()
                                .withDatabase(blankOrEmptyString)
                                .withObjectType(SCHEMA)
                                .withPrivileges(USAGE)
                                .apply()
                ).withMessageContaining("The Grant database must not be empty.");
            }

            @ParameterizedTest
            @BlankSource
            @DisplayName("Should fail when the role is a blank or empty String (CEL rule)")
            void failWhenRoleIsBlankOrEmptyString(
                    String blankOrEmptyString
            ) {
                // then
                assertThatExceptionOfType(KubernetesClientException.class).isThrownBy(() ->
                        // given / when
                        given.one()
                                .grant()
                                .withRole(blankOrEmptyString)
                                .withObjectType(SCHEMA)
                                .withPrivileges(USAGE)
                                .apply()
                ).withMessageContaining("The Grant role must not be empty.");
            }

            @ParameterizedTest
            @BlankSource
            @DisplayName("Should fail when the schema is a blank or empty String (CEL rule)")
            void failWhenSchemaIsBlankOrEmptyString(
                    String blankOrEmptyString
            ) {
                // then
                assertThatExceptionOfType(KubernetesClientException.class).isThrownBy(() ->
                        // given / when
                        given.one()
                                .grant()
                                .withSchema(blankOrEmptyString)
                                .withObjectType(SCHEMA)
                                .withPrivileges(USAGE)
                                .apply()
                ).withMessageContaining("The Grant schema must not be empty.");
            }

            @Test
            @DisplayName("Should fail when the privileges are an empty List (CEL rule)")
            void failWhenPrivilegesAreAnEmptyList() {
                // then
                assertThatExceptionOfType(KubernetesClientException.class).isThrownBy(() ->
                        // given / when
                        given.one()
                                .grant()
                                .withObjectType(SCHEMA)
                                .withPrivileges(List.of())
                                .apply()
                ).withMessageContaining("The Grant privileges must not be empty.");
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
                assertThatExceptionOfType(KubernetesClientException.class).isThrownBy(() -> {
                    // when
                    item.getSpec().setDatabase("new-database");

                    kubernetesClient.resources(Grant.class)
                            .inNamespace(item.getMetadata().getNamespace())
                            .withName(item.getMetadata().getName())
                            .patch(item);
                }).withMessageContaining("The Grant database is immutable.");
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
                assertThatExceptionOfType(KubernetesClientException.class).isThrownBy(() -> {
                    // when
                    item.getSpec().setRole("new-role");

                    kubernetesClient.resources(Grant.class)
                            .inNamespace(item.getMetadata().getNamespace())
                            .withName(item.getMetadata().getName())
                            .patch(item);
                }).withMessageContaining("The Grant role is immutable.");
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
                assertThatExceptionOfType(KubernetesClientException.class).isThrownBy(() -> {
                    // when
                    item.getSpec().setSchema("new-schema");

                    kubernetesClient.resources(Grant.class)
                            .inNamespace(item.getMetadata().getNamespace())
                            .withName(item.getMetadata().getName())
                            .patch(item);
                }).withMessageContaining("The Grant schema is immutable.");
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
                assertThatExceptionOfType(KubernetesClientException.class).isThrownBy(() -> {
                    // when
                    item.getSpec().setObjectType(SEQUENCE);

                    kubernetesClient.resources(Grant.class)
                            .inNamespace(item.getMetadata().getNamespace())
                            .withName(item.getMetadata().getName())
                            .patch(item);
                }).withMessageContaining("The Grant objectType is immutable.");
            }
        }

        @Nested
        class RelatedFields {
            @Test
            @DisplayName("Should fail when objectType is DATABASE but schema is set (CEL rule)")
            void failWhenDatabaseHasSchema() {
                // then
                assertThatExceptionOfType(KubernetesClientException.class).isThrownBy(() ->
                        // given / when
                        given.one()
                                .grant()
                                .withSchema("some-schema")
                                .withObjectType(DATABASE)
                                .withPrivileges(CONNECT)
                                .returnFirst()
                ).withMessageContaining("The Grant schema must be not set if objectType is 'database'");
            }

            @Test
            @DisplayName("Should fail when objectType is DATABASE but objects has items (CEL rule)")
            void failWhenDatabaseHasObjects() {
                // then
                assertThatExceptionOfType(KubernetesClientException.class).isThrownBy(() ->
                        // given / when
                        given.one()
                                .grant()
                                .withObjectType(DATABASE)
                                .withObjects("some_object", "other_object")
                                .withPrivileges(CONNECT)
                                .returnFirst()
                ).withMessageContaining("The Grant objects must be not set if objectType is 'database' or 'schema', for all other objectType's a list is required.");
            }

            @Test
            @DisplayName("Should fail when objectType is SCHEMA but objects has items (CEL rule)")
            void failWhenSchemaHasObjects() {
                // then
                assertThatExceptionOfType(KubernetesClientException.class).isThrownBy(() ->
                        // given / when
                        given.one()
                                .grant()
                                .withObjectType(SCHEMA)
                                .withObjects("some_object", "other_object")
                                .withPrivileges(USAGE)
                                .returnFirst()
                ).withMessageContaining("The Grant objects must be not set if objectType is 'database' or 'schema', for all other objectType's a list is required.");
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
                assertThat(grant)
                        .isNotNull()
                        .extracting(Grant::getStatus)
                        .satisfies(status -> {
                            assertThat(status.getPhase()).isEqualTo(CRPhase.ERROR);
                            assertThat(status.getMessage())
                                    .startsWith("Grant contains invalid privileges for the specified objectType")
                                    .contains("[resource=%s/%s,".formatted(
                                            grant.getMetadata().getNamespace(),
                                            grant.getMetadata().getName()
                                    ));
                        });
            }

            @Test
            @EnabledIfConfig(
                    named = "test.postgresql-major-version",
                    matches = "15|16",
                    disabledReason = "PostgreSQL 15 and 16 do not support the MAINTAIN privilege"
            )
            @DisplayName(
                    "Should reconcile to ERROR when the PostgreSQL version does not support the MAINTAIN table privilege"
            )
            void errorWhenUnsupportedMaintainTablePrivilege() {
                // given
                var clusterConnectionMain = given.one()
                        .clusterConnection()
                        .returnFirst();

                var database = given.one()
                        .database()
                        .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
                        .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                        .returnFirst();

                var tableName = "test_table";
                createTable(
                        clusterConnectionDb,
                        database.getSpec().getName(),
                        schema.getSpec().getName(),
                        tableName
                );

                // when
                var grant = given.one()
                        .grant()
                        .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                        .withDatabase(database.getSpec().getName())
                        .withSchema(schema.getSpec().getName())
                        .withRole(role.getSpec().getName())
                        .withObjectType(TABLE)
                        .withObjects(tableName)
                        .withPrivileges(MAINTAIN)
                        .returnFirst();

                // then
                assertThat(grant)
                        .isNotNull()
                        .extracting(Grant::getStatus)
                        .satisfies(status -> {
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
                        tableName
                );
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

            var clusterConnection = given.one()
                    .clusterConnection()
                    .returnFirst();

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
            var expectedStatus = new CRStatus()
                    .setName("")
                    .updatePhase(CRPhase.READY)
                    .setObservedGeneration(1L);

            assertThatGrantHasStatus(
                    grant,
                    expectedStatus,
                    now
            );

            assertThatPrivileges(
                    clusterConnection,
                    grant,
                    grant.getSpec().getDatabase(),
                    Set.of(CONNECT)
            );

            // given: grant all privileges change
            var spec = grant.getSpec();
            var expectedPrivileges = DATABASE.privileges();
            var initialGeneration = grant.getStatus().getObservedGeneration();

            spec.setPrivileges(expectedPrivileges);

            // when
            applyGrant(
                    grant,
                    g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1
            );

            // then
            assertThatPrivileges(
                    clusterConnection,
                    grant,
                    grant.getSpec().getDatabase(),
                    Set.copyOf(expectedPrivileges)
            );

            // given: grant privileges change
            spec.setPrivileges(List.of(CONNECT));

            // when
            applyGrant(
                    grant,
                    g -> g.getStatus().getObservedGeneration() >= initialGeneration + 2
            );

            // then
            assertThatPrivileges(
                    clusterConnection,
                    grant,
                    grant.getSpec().getDatabase(),
                    Set.of(CONNECT)
            );

            // when: grant CR instance delete
            kubernetesClient.resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoPrivileges(
                    clusterConnection,
                    grant,
                    grant.getSpec().getDatabase()
            );
        }
    }

    @Nested
    class SchemaTests {
        @Test
        @DisplayName("Should grant and revoke privileges on schema")
        void grantOnSchema() {
            // given
            var now = OffsetDateTime.now(ZoneOffset.UTC);

            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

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

            var schema = given.one()
                    .schema()
                    .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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

            var expectedStatus = new CRStatus()
                    .setName("")
                    .updatePhase(CRPhase.READY)
                    .setObservedGeneration(1L);

            assertThatGrantHasStatus(
                    grant,
                    expectedStatus,
                    now
            );

            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    Objects.requireNonNull(grant.getSpec().getSchema()),
                    Set.of(USAGE)
            );

            // given: grant all privileges change
            var spec = grant.getSpec();
            var expectedPrivileges = SCHEMA.privileges();
            var initialGeneration = grant.getStatus().getObservedGeneration();

            spec.setPrivileges(expectedPrivileges);

            // when
            applyGrant(
                    grant,
                    g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1
            );

            // then
            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    schemaName,
                    Set.copyOf(expectedPrivileges)
            );

            // given: grant privileges change
            spec.setPrivileges(List.of(CREATE));

            // when
            applyGrant(
                    grant,
                    g -> g.getStatus().getObservedGeneration() >= initialGeneration + 2
            );

            // then
            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    schemaName,
                    Set.of(CREATE)
            );

            // when: grant CR instance delete
            kubernetesClient.resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoPrivileges(
                    clusterConnectionDb,
                    grant,
                    schemaName
            );
        }
    }

    @Nested
    class TableTests {
        @ParameterizedTest
        @MethodSource("provideAllSupportedPrivileges")
        @DisplayName("Should grant and revoke privileges on table")
        void grantOnTable(
                List<Privilege> allSupportedPrivileges
        ) {
            // given
            var now = OffsetDateTime.now(ZoneOffset.UTC);

            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var tableName = "test_table";
            createTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName
            );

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
            var expectedStatus = new CRStatus()
                    .setName("")
                    .updatePhase(CRPhase.READY)
                    .setObservedGeneration(1L);

            assertThatGrantHasStatus(
                    grant,
                    expectedStatus,
                    now
            );

            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    tableName,
                    Set.of(SELECT)
            );

            // given: grant all privileges change
            var spec = grant.getSpec();
            var expectedPrivileges = allSupportedPrivileges;
            var initialGeneration = grant.getStatus().getObservedGeneration();

            spec.setPrivileges(expectedPrivileges);

            // when
            applyGrant(
                    grant,
                    g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1
            );

            // then
            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    tableName,
                    Set.copyOf(expectedPrivileges)
            );

            // given: grant privileges change
            spec.setPrivileges(List.of(SELECT));

            // when
            applyGrant(
                    grant,
                    g -> g.getStatus().getObservedGeneration() >= initialGeneration + 2
            );

            // then
            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    tableName,
                    Set.of(SELECT)
            );

            // when: grant CR instance delete
            kubernetesClient.resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoPrivileges(
                    clusterConnectionDb,
                    grant,
                    tableName
            );

            // cleanup
            deleteTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName
            );
        }

        @ParameterizedTest
        @MethodSource("provideAllSupportedPrivileges")
        @DisplayName("Should grant and revoke privileges on all tables")
        void grantOnAllTables(
                List<Privilege> allSupportedPrivileges
        ) {
            // given
            var now = OffsetDateTime.now(ZoneOffset.UTC);

            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var tableName1 = "test_table_1";
            var tableName2 = "test_table_2";
            createTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName1
            );
            createTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName2
            );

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
            var expectedStatus = new CRStatus()
                    .setName("")
                    .updatePhase(CRPhase.READY)
                    .setObservedGeneration(1L);

            assertThatGrantHasStatus(
                    grant,
                    expectedStatus,
                    now
            );

            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    tableName1,
                    Set.of(SELECT)
            );
            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    tableName2,
                    Set.of(SELECT)
            );

            // given: grant all privileges change
            var spec = grant.getSpec();
            var expectedPrivileges = allSupportedPrivileges;
            var initialGeneration = grant.getStatus().getObservedGeneration();

            spec.setPrivileges(allSupportedPrivileges);

            // when
            applyGrant(
                    grant,
                    g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1
            );

            // then
            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    tableName1,
                    Set.copyOf(expectedPrivileges)
            );
            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    tableName2,
                    Set.copyOf(expectedPrivileges)
            );

            // given: grant privileges change
            spec.setPrivileges(List.of(SELECT));

            // when
            applyGrant(
                    grant,
                    g -> g.getStatus().getObservedGeneration() >= initialGeneration + 2
            );

            // then
            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    tableName1,
                    Set.of(SELECT)
            );
            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    tableName2,
                    Set.of(SELECT)
            );

            // when: grant CR instance delete
            kubernetesClient.resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoPrivileges(
                    clusterConnectionDb,
                    grant,
                    tableName1
            );
            assertThatNoPrivileges(
                    clusterConnectionDb,
                    grant,
                    tableName2
            );

            // cleanup
            deleteTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName1
            );
            deleteTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName2
            );
        }

        @Test
        @DisplayName("Should reconcile to ERROR and list the missing tables when a listed table does not exist")
        void errorWhenTableDoesNotExist() {
            // given
            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var tableName = "test_table";
            var missingTableName = "missing_table";
            createTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName
            );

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
            assertThat(grant)
                    .isNotNull()
                    .extracting(Grant::getStatus)
                    .satisfies(status -> {
                        assertThat(status.getPhase()).isEqualTo(CRPhase.ERROR);
                        assertThat(status.getMessage())
                                .startsWith("Did not grant or revoke any privileges")
                                .contains("[resource=%s/%s]".formatted(
                                        grant.getMetadata().getNamespace(),
                                        grant.getMetadata().getName()
                                ))
                                .endsWith("%n  • \"%s\".\"%s\"".formatted(
                                        schema.getSpec().getName(),
                                        missingTableName
                                ))
                                .doesNotContain("\"%s\"".formatted(tableName));
                    });

            assertThatNoPrivileges(
                    clusterConnectionDb,
                    grant,
                    tableName
            );

            // cleanup
            deleteTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName
            );
        }

        @Test
        @DisplayName("Should reconcile to READY and list the owned tables when the role is the owner of a listed table")
        void readyWhenRoleOwnsTable() {
            // given
            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var tableName = "test_table";
            createTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName
            );
            changeTableOwner(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName,
                    role.getSpec().getName()
            );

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
            assertThat(grant)
                    .isNotNull()
                    .extracting(Grant::getStatus)
                    .satisfies(status -> {
                        assertThat(status.getPhase()).isEqualTo(CRPhase.READY);
                        assertThat(status.getMessage())
                                .startsWith("The role is the owner of the listed")
                                .contains("[resource=%s/%s]".formatted(
                                        grant.getMetadata().getNamespace(),
                                        grant.getMetadata().getName()
                                ))
                                .endsWith("%n  • \"%s\".\"%s\"".formatted(
                                        schema.getSpec().getName(),
                                        tableName
                                ));
                    });

            // cleanup: the role cannot be dropped while it owns the table
            deleteTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName
            );
        }

        static Stream<List<Privilege>> provideAllSupportedPrivileges() {
            int version = ConfigProvider.getConfig().getValue("test.postgresql-major-version", Integer.class);

            return Stream.of(TABLE.privilegesSet().stream()
                    .filter(privilege -> privilege.minimumPostgresVersion() == null
                            || privilege.minimumPostgresVersion() <= version
                    )
                    .toList()
            );
        }
    }

    @Nested
    class SequenceTests {
        @Test
        @DisplayName("Should grant and revoke privileges on sequence")
        void grantOnSequence() {
            // given
            var now = OffsetDateTime.now(ZoneOffset.UTC);

            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var tableName = "test_sequence_table";
            createTableWithSerial(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName
            );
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
            var expectedStatus = new CRStatus()
                    .setName("")
                    .updatePhase(CRPhase.READY)
                    .setObservedGeneration(1L);

            assertThatGrantHasStatus(
                    grant,
                    expectedStatus,
                    now
            );

            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    sequenceName,
                    Set.of(USAGE)
            );

            // given: grant all privileges change
            var spec = grant.getSpec();
            var expectedPrivileges = SEQUENCE.privileges();
            var initialGeneration = grant.getStatus().getObservedGeneration();

            spec.setPrivileges(expectedPrivileges);

            // when
            applyGrant(
                    grant,
                    g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1
            );

            // then
            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    sequenceName,
                    Set.copyOf(expectedPrivileges)
            );

            // given: grant privileges change
            spec.setPrivileges(List.of(SELECT));

            // when
            applyGrant(
                    grant,
                    g -> g.getStatus().getObservedGeneration() >= initialGeneration + 2
            );

            // then
            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    sequenceName,
                    Set.of(SELECT)
            );

            // when: grant CR instance delete
            kubernetesClient.resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoPrivileges(
                    clusterConnectionDb,
                    grant,
                    sequenceName
            );

            // cleanup
            deleteTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName
            );
        }

        @Test
        @DisplayName("Should grant and revoke privileges on all sequences")
        void grantOnAllSequences() {
            // given
            var now = OffsetDateTime.now(ZoneOffset.UTC);

            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var tableName1 = "test_sequence_table_1";
            var tableName2 = "test_sequence_table_2";
            createTableWithSerial(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName1
            );
            createTableWithSerial(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName2
            );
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
            var expectedStatus = new CRStatus()
                    .setName("")
                    .updatePhase(CRPhase.READY)
                    .setObservedGeneration(1L);

            assertThatGrantHasStatus(
                    grant,
                    expectedStatus,
                    now
            );

            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    sequenceName1,
                    Set.of(USAGE)
            );
            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    sequenceName2,
                    Set.of(USAGE)
            );

            // given: grant all privileges change
            var spec = grant.getSpec();
            var expectedPrivileges = SEQUENCE.privileges();
            var initialGeneration = grant.getStatus().getObservedGeneration();

            spec.setPrivileges(expectedPrivileges);

            // when
            applyGrant(
                    grant,
                    g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1
            );

            // then
            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    sequenceName1,
                    Set.copyOf(expectedPrivileges)
            );
            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    sequenceName2,
                    Set.copyOf(expectedPrivileges)
            );

            // given: grant privileges change
            spec.setPrivileges(List.of(SELECT));

            // when
            applyGrant(
                    grant,
                    g -> g.getStatus().getObservedGeneration() >= initialGeneration + 2
            );

            // then
            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    sequenceName1,
                    Set.of(SELECT)
            );
            assertThatPrivileges(
                    clusterConnectionDb,
                    grant,
                    sequenceName2,
                    Set.of(SELECT)
            );

            // when: grant CR instance delete
            kubernetesClient.resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThatNoPrivileges(
                    clusterConnectionDb,
                    grant,
                    sequenceName1
            );
            assertThatNoPrivileges(
                    clusterConnectionDb,
                    grant,
                    sequenceName2
            );

            // cleanup
            deleteTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName1
            );
            deleteTable(
                    clusterConnectionDb,
                    database.getSpec().getName(),
                    schema.getSpec().getName(),
                    tableName2
            );
        }
    }

    @Nested
    class RoutineTests {
        @Test
        @DisplayName("Should grant and revoke privileges on routines identified by name and by argument types")
        void grantOnRoutine() {
            // given
            var now = OffsetDateTime.now(ZoneOffset.UTC);

            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            execute(clusterConnectionDb, databaseName, "create function {0}.single() returns integer language sql as 'select 1'", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "create function {0}.calc(integer) returns integer language sql as 'select 1'", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "create function {0}.calc(text) returns integer language sql as 'select 1'", schemaQuoted);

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
            var expectedStatus = new CRStatus()
                    .setName("")
                    .updatePhase(CRPhase.READY)
                    .setObservedGeneration(1L);

            assertThatGrantHasStatus(
                    grant,
                    expectedStatus,
                    now
            );

            assertThatPrivileges(clusterConnectionDb, grant, singleKey, Set.of(EXECUTE));
            assertThatPrivileges(clusterConnectionDb, grant, calcIntegerKey, Set.of(EXECUTE));
            assertThatNoPrivileges(clusterConnectionDb, grant, calcTextKey);

            // given: objects change, the routines that are no longer listed lose the privilege
            var spec = grant.getSpec();
            var initialGeneration = grant.getStatus().getObservedGeneration();

            spec.setObjects(List.of("calc(text)"));

            // when
            applyGrant(
                    grant,
                    g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1
            );

            // then
            assertThatNoPrivileges(clusterConnectionDb, grant, singleKey);
            assertThatNoPrivileges(clusterConnectionDb, grant, calcIntegerKey);
            assertThatPrivileges(clusterConnectionDb, grant, calcTextKey, Set.of(EXECUTE));

            // when: grant CR instance delete
            kubernetesClient.resources(Grant.class)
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
        @DisplayName("Should grant and revoke privileges on all routines: functions, procedures and aggregate functions")
        void grantOnAllRoutines() {
            // given
            var now = OffsetDateTime.now(ZoneOffset.UTC);

            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            execute(clusterConnectionDb, databaseName, "create function {0}.calc(integer) returns integer language sql as 'select 1'", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "create function {0}.calc(text) returns integer language sql as 'select 1'", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "create procedure {0}.do_nothing() language sql as 'select 1'", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "create aggregate {0}.total(integer) (sfunc = int4pl, stype = integer)", schemaQuoted);

            var routineKeys = List.of(
                    routineKey(schemaName, "calc(integer)"),
                    routineKey(schemaName, "calc(text)"),
                    routineKey(schemaName, "do_nothing()"),
                    routineKey(schemaName, "total(integer)")
            );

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
            var expectedStatus = new CRStatus()
                    .setName("")
                    .updatePhase(CRPhase.READY)
                    .setObservedGeneration(1L);

            assertThatGrantHasStatus(
                    grant,
                    expectedStatus,
                    now
            );

            for (var routineKey : routineKeys) {
                assertThatPrivileges(clusterConnectionDb, grant, routineKey, Set.of(EXECUTE));
            }

            // when: grant CR instance delete
            kubernetesClient.resources(Grant.class)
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
        @DisplayName("Should change only the routines of a mixed-case schema, not of the lower-case schema with the same name")
        void grantOnAllRoutinesOfMixedCaseSchema() {
            // given
            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var clusterConnectionDb = given.one()
                    .clusterConnection()
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var mixedCaseSchema = quotedName("Reporting");
            var lowerCaseSchema = quotedName("reporting");

            execute(clusterConnectionDb, databaseName, "create schema {0}", mixedCaseSchema);
            execute(clusterConnectionDb, databaseName, "create schema {0}", lowerCaseSchema);
            execute(clusterConnectionDb, databaseName, "create function {0}.calc() returns integer language sql as 'select 1'", mixedCaseSchema);
            execute(clusterConnectionDb, databaseName, "create function {0}.calc() returns integer language sql as 'select 1'", lowerCaseSchema);
            // Without the built-in EXECUTE of PUBLIC, has_function_privilege shows only the grants of the operator
            execute(clusterConnectionDb, databaseName, "revoke execute on function {0}.calc() from public", mixedCaseSchema);
            execute(clusterConnectionDb, databaseName, "revoke execute on function {0}.calc() from public", lowerCaseSchema);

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
            assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')", role.getSpec().getName(), "\"Reporting\".calc()")).isTrue();
            assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')", role.getSpec().getName(), "reporting.calc()")).isFalse();

            // cleanup
            kubernetesClient.resources(Grant.class)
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
            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            execute(clusterConnectionDb, databaseName, "create function {0}.calc(integer) returns integer language sql as 'select 1'", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "create function {0}.calc(text) returns integer language sql as 'select 1'", schemaQuoted);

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
            assertThat(grant)
                    .isNotNull()
                    .extracting(Grant::getStatus)
                    .satisfies(status -> {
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
            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            execute(clusterConnectionDb, databaseName, "create function {0}.calc(integer) returns integer language sql as 'select 1'", schemaQuoted);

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
            assertThat(grant)
                    .isNotNull()
                    .extracting(Grant::getStatus)
                    .satisfies(status -> {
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
        @DisplayName("Should reconcile to ERROR when a missing routine has the text of the key of a listed routine, in either order")
        void errorWhenMissingRoutineHasTextOfRoutineKey(boolean missingRoutineFirst) {
            // given
            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            execute(clusterConnectionDb, databaseName, "create function {0}.calc(integer) returns integer language sql as 'select 1'", schemaQuoted);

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
            assertThat(grant)
                    .isNotNull()
                    .extracting(Grant::getStatus)
                    .satisfies(status -> {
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
            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            // Without the argument modes, `p(integer)` in a grant or revoke statement matches both procedures
            execute(clusterConnectionDb, databaseName, "create procedure {0}.p(in x integer) language sql as 'select 1'", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "create procedure {0}.p(out x integer) language sql as 'select 1'", schemaQuoted);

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
            applyGrant(
                    grant,
                    g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1
            );

            // then
            assertThatNoPrivileges(clusterConnectionDb, grant, inKey);
            assertThatPrivileges(clusterConnectionDb, grant, outKey, Set.of(EXECUTE));

            // given: the listed procedure changes back
            grant.getSpec().setObjects(List.of("p(integer)"));

            applyGrant(
                    grant,
                    g -> g.getStatus().getObservedGeneration() >= initialGeneration + 2
            );

            assertThatPrivileges(clusterConnectionDb, grant, inKey, Set.of(EXECUTE));

            // when: grant CR instance delete
            kubernetesClient.resources(Grant.class)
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

            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            execute(clusterConnectionDb, databaseName, "create type {0}.mood as enum ('happy', 'sad')", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "create domain {0}.positive as integer check (value > 0)", schemaQuoted);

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
            var expectedStatus = new CRStatus()
                    .setName("")
                    .updatePhase(CRPhase.READY)
                    .setObservedGeneration(1L);

            assertThatGrantHasStatus(
                    grant,
                    expectedStatus,
                    now
            );

            assertThatPrivileges(clusterConnectionDb, grant, "mood", Set.of(USAGE));
            assertThatNoPrivileges(clusterConnectionDb, grant, "positive");

            // given: objects change, the type that is no longer listed loses the privilege
            var spec = grant.getSpec();
            var initialGeneration = grant.getStatus().getObservedGeneration();

            spec.setObjects(List.of("positive"));

            // when
            applyGrant(
                    grant,
                    g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1
            );

            // then
            assertThatNoPrivileges(clusterConnectionDb, grant, "mood");
            assertThatPrivileges(clusterConnectionDb, grant, "positive", Set.of(USAGE));

            // when: grant CR instance delete
            kubernetesClient.resources(Grant.class)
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

            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);

            execute(clusterConnectionDb, databaseName, "create type {0}.mood as enum ('happy', 'sad')", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "create domain {0}.positive as integer check (value > 0)", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "create type {0}.point_2d as (x integer, y integer)", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "create type {0}.int_range as range (subtype = integer)", schemaQuoted);
            // A user-defined base type needs its own input and output functions, here the ones of integer
            execute(clusterConnectionDb, databaseName, "create type {0}.my_base", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "create function {0}.my_base_in(cstring) returns {0}.my_base language internal immutable strict as 'int4in'", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "create function {0}.my_base_out({0}.my_base) returns cstring language internal immutable strict as 'int4out'", schemaQuoted);
            execute(clusterConnectionDb, databaseName, "create type {0}.my_base (input = {0}.my_base_in, output = {0}.my_base_out, like = integer)", schemaQuoted);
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
            var expectedStatus = new CRStatus()
                    .setName("")
                    .updatePhase(CRPhase.READY)
                    .setObservedGeneration(1L);

            assertThatGrantHasStatus(
                    grant,
                    expectedStatus,
                    now
            );

            for (var type : supportedTypes) {
                assertThatPrivileges(clusterConnectionDb, grant, type, Set.of(USAGE));
            }

            // PostgreSQL does not allow privileges on array and multirange types, and the operator does not manage the
            // row types of tables
            for (var type : List.of("test_table", "_mood", "int_multirange")) {
                assertThat(roleHasTypeAclEntry(clusterConnectionDb, databaseName, role.getSpec().getName(), schemaName, type)).isFalse();
            }

            // when: grant CR instance delete
            kubernetesClient.resources(Grant.class)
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
            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var clusterConnectionDb = given.one()
                    .clusterConnection()
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
            assertThat(roleHasTypeAclEntry(clusterConnectionDb, databaseName, roleName, "pg_catalog", "int4range")).isFalse();

            // given: the built-in range type is listed
            var initialGeneration = grant.getStatus().getObservedGeneration();

            grant.getSpec().setObjects(List.of("int4range"));

            // when
            var updatedGrant = applyGrant(
                    grant,
                    g -> g.getStatus().getObservedGeneration() >= initialGeneration + 1
            );

            // then
            assertThat(updatedGrant.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(updatedGrant.getStatus().getMessage())
                    .startsWith("Did not grant or revoke any privileges as the listed TYPE objects do not exist")
                    .endsWith("%n  • \"pg_catalog\".\"int4range\"".formatted());
            assertThat(roleHasTypeAclEntry(clusterConnectionDb, databaseName, roleName, "pg_catalog", "int4range")).isFalse();

            // cleanup
            kubernetesClient.resources(Grant.class)
                    .resource(updatedGrant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();
        }
    }

    @Nested
    class OwnerTests {
        @ParameterizedTest
        @EnumSource(value = GrantObjectType.class, names = {"TABLE", "SEQUENCE", "ROUTINE", "TYPE"})
        @DisplayName("Should keep the privileges of the role on an unlisted object that it owns")
        void keepPrivilegesOfOwnerOnUnlistedObject(GrantObjectType objectType) {
            // given
            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var schemaName = schema.getSpec().getName();
            var schemaQuoted = quotedName(schemaName);
            var roleName = role.getSpec().getName();

            var ownedObject = OwnedObject.of(objectType);
            var ownedObjectName = objectType == ROUTINE
                    ? routineKey(schemaName, "owned()")
                    : dsl().render(quotedName(schemaName, "owned"));

            execute(clusterConnectionDb, databaseName, ownedObject.createStatement(), schemaQuoted, quotedName("listed"));
            execute(clusterConnectionDb, databaseName, ownedObject.createStatement(), schemaQuoted, quotedName("owned"));
            execute(clusterConnectionDb, databaseName, "alter %s owner to {1}".formatted(ownedObject.reference()), schemaQuoted, quotedName(roleName));

            try {
                // The revoke gives the object an explicit ACL, which holds the entry of its owner
                execute(clusterConnectionDb, databaseName, "revoke all on %s from public".formatted(ownedObject.reference()), schemaQuoted);

                // when
                var grant = given.one()
                        .grant()
                        .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withSchema(schemaName)
                        .withRole(roleName)
                        .withObjectType(objectType)
                        .withObjects("listed")
                        .withPrivileges(ownedObject.privilege())
                        .returnFirst();

                // then
                assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);
                assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, ownedObject.privilegeCheck(), roleName, ownedObjectName)).isTrue();

                // when
                kubernetesClient.resources(Grant.class)
                        .resource(grant)
                        .withTimeout(5, TimeUnit.SECONDS)
                        .delete();

                // then
                assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, ownedObject.privilegeCheck(), roleName, ownedObjectName)).isTrue();
            } finally {
                // cleanup
                execute(clusterConnectionDb, databaseName, "drop %s".formatted(ownedObject.reference()), schemaQuoted);
                execute(clusterConnectionDb, databaseName, "drop %s".formatted(ownedObject.reference().replace("owned", "listed")), schemaQuoted);
            }
        }

        @Test
        @DisplayName("Should keep the privileges of the role on the schema that it owns when the Grant is deleted")
        void keepPrivilegesOfOwnerOnSchema() {
            // given
            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var clusterConnectionDb = given.one()
                    .clusterConnection()
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var roleName = role.getSpec().getName();

            execute(clusterConnectionDb, databaseName, "create schema {0}", quotedName("owned"));
            execute(clusterConnectionDb, databaseName, "alter schema {0} owner to {1}", quotedName("owned"), quotedName(roleName));

            try {
                // The revoke gives the schema an explicit ACL, which holds the entry of its owner
                execute(clusterConnectionDb, databaseName, "revoke all on schema {0} from public", quotedName("owned"));

                // when
                var grant = given.one()
                        .grant()
                        .withClusterConnectionName(clusterConnectionDb.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withSchema("owned")
                        .withRole(roleName)
                        .withObjectType(SCHEMA)
                        .withPrivileges(USAGE)
                        .returnFirst();

                // then
                assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);

                // when
                kubernetesClient.resources(Grant.class)
                        .resource(grant)
                        .withTimeout(5, TimeUnit.SECONDS)
                        .delete();

                // then
                assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, "has_schema_privilege({0}, {1}, 'USAGE')", roleName, "owned")).isTrue();
                assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, "has_schema_privilege({0}, {1}, 'CREATE')", roleName, "owned")).isTrue();
            } finally {
                // cleanup
                execute(clusterConnectionDb, databaseName, "drop schema {0}", quotedName("owned"));
            }
        }

        @Test
        @DisplayName("Should keep the privileges of the role on the database that it owns when the Grant is deleted")
        void keepPrivilegesOfOwnerOnDatabase() {
            // given
            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var mainDatabaseName = clusterConnectionMain.getSpec().getDatabase();
            var roleName = role.getSpec().getName();

            execute(clusterConnectionMain, mainDatabaseName, "alter database {0} owner to {1}", quotedName(databaseName), quotedName(roleName));

            try {
                // The revoke gives the database an explicit ACL, which holds the entry of its owner
                execute(clusterConnectionMain, mainDatabaseName, "revoke all on database {0} from public", quotedName(databaseName));

                // when
                var grant = given.one()
                        .grant()
                        .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                        .withDatabase(databaseName)
                        .withRole(roleName)
                        .withObjectType(DATABASE)
                        .withPrivileges(CONNECT)
                        .returnFirst();

                // then
                assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);

                // when
                kubernetesClient.resources(Grant.class)
                        .resource(grant)
                        .withTimeout(5, TimeUnit.SECONDS)
                        .delete();

                // then
                assertThat(roleHasPrivilege(clusterConnectionMain, mainDatabaseName, "has_database_privilege({0}, {1}, 'CONNECT')", roleName, databaseName)).isTrue();
                assertThat(roleHasPrivilege(clusterConnectionMain, mainDatabaseName, "has_database_privilege({0}, {1}, 'CREATE')", roleName, databaseName)).isTrue();
            } finally {
                // cleanup
                execute(clusterConnectionMain, mainDatabaseName, "alter database {0} owner to current_user", quotedName(databaseName));
            }
        }
    }

    @Nested
    class ExactNameTests {
        @Test
        @DisplayName("Should grant and revoke on the role with the exact name, also for upper-case letters")
        void grantToRoleWithExactName() {
            // given
            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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

            createRoleAndLowerCaseTwin(clusterConnectionMain, mainDatabaseName, EXACT_ROLE);
            createTable(clusterConnectionDb, databaseName, schemaName, "test_table");
            execute(clusterConnectionDb, databaseName, "grant select on {0} to {1}", quotedName(schemaName, "test_table"), quotedName(EXACT_ROLE_TWIN));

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
            assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, "has_table_privilege({0}, {1}, 'SELECT')", EXACT_ROLE, table)).isTrue();

            // when
            kubernetesClient.resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, "has_table_privilege({0}, {1}, 'SELECT')", EXACT_ROLE, table)).isFalse();

            // cleanup
            deleteTable(clusterConnectionDb, databaseName, schemaName, "test_table");
            dropRoleAndLowerCaseTwin(clusterConnectionMain, mainDatabaseName, EXACT_ROLE);
        }

        @ParameterizedTest
        @EnumSource(value = GrantObjectType.class, names = {"TABLE", "SEQUENCE"})
        @DisplayName("Should grant and revoke on all objects of a mixed-case schema, not of the lower-case schema with the same name")
        void grantOnAllObjectsOfMixedCaseSchema(GrantObjectType objectType) {
            // given
            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
            var privilegeCheck = isTable
                    ? "has_table_privilege({0}, {1}, 'SELECT')"
                    : "has_sequence_privilege({0}, {1}, 'USAGE')";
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
            assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, privilegeCheck, EXACT_ROLE, mixedCaseObject)).isTrue();
            assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, privilegeCheck, EXACT_ROLE, lowerCaseObject)).isFalse();

            // when
            kubernetesClient.resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, privilegeCheck, EXACT_ROLE, mixedCaseObject)).isFalse();

            // cleanup
            execute(clusterConnectionDb, databaseName, "drop schema {0} cascade", quotedName("Reporting"));
            execute(clusterConnectionDb, databaseName, "drop schema {0} cascade", quotedName("reporting"));
            dropRoleAndLowerCaseTwin(clusterConnectionMain, mainDatabaseName, EXACT_ROLE);
        }

        @Test
        @DisplayName("Should grant and revoke on the database for the role with the exact name, not for its lower-case twin")
        void grantOnDatabaseToRoleWithExactName() {
            // given
            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var mainDatabaseName = clusterConnectionMain.getSpec().getDatabase();

            createRoleAndLowerCaseTwin(clusterConnectionMain, mainDatabaseName, EXACT_ROLE);
            // A lookup that folds the name would find the twin as the owner, or read the privilege of the twin
            execute(clusterConnectionMain, mainDatabaseName, "alter database {0} owner to {1}", quotedName(databaseName), quotedName(EXACT_ROLE_TWIN));
            execute(clusterConnectionMain, mainDatabaseName, "grant create on database {0} to {1}", quotedName(databaseName), quotedName(EXACT_ROLE_TWIN));

            // when
            var grant = given.one()
                    .grant()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .withDatabase(databaseName)
                    .withRole(EXACT_ROLE)
                    .withObjectType(DATABASE)
                    .withPrivileges(CREATE)
                    .returnFirst();

            // then
            assertThat(grant.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(roleHasPrivilege(clusterConnectionMain, mainDatabaseName, "has_database_privilege({0}, {1}, 'CREATE')", EXACT_ROLE, databaseName)).isTrue();

            // when
            kubernetesClient.resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThat(roleHasPrivilege(clusterConnectionMain, mainDatabaseName, "has_database_privilege({0}, {1}, 'CREATE')", EXACT_ROLE, databaseName)).isFalse();
            assertThat(roleHasPrivilege(clusterConnectionMain, mainDatabaseName, "has_database_privilege({0}, {1}, 'CREATE')", EXACT_ROLE_TWIN, databaseName)).isTrue();

            // cleanup
            execute(clusterConnectionMain, mainDatabaseName, "alter database {0} owner to current_user", quotedName(databaseName));
            dropRoleAndLowerCaseTwin(clusterConnectionMain, mainDatabaseName, EXACT_ROLE);
        }

        @Test
        @DisplayName("Should grant and revoke on the mixed-case schema for the role with the exact name, not for the lower-case twins")
        void grantOnSchemaToRoleWithExactName() {
            // given
            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
            execute(clusterConnectionDb, databaseName, "alter schema {0} owner to {1}", quotedName("Reporting"), quotedName(EXACT_ROLE_TWIN));
            execute(clusterConnectionDb, databaseName, "grant usage on schema {0} to {1}", quotedName("Reporting"), quotedName(EXACT_ROLE_TWIN));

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
            assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, "has_schema_privilege({0}, {1}, 'USAGE')", EXACT_ROLE, "Reporting")).isTrue();
            assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, "has_schema_privilege({0}, {1}, 'USAGE')", EXACT_ROLE, "reporting")).isFalse();

            // when
            kubernetesClient.resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, "has_schema_privilege({0}, {1}, 'USAGE')", EXACT_ROLE, "Reporting")).isFalse();
            assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, "has_schema_privilege({0}, {1}, 'USAGE')", EXACT_ROLE_TWIN, "Reporting")).isTrue();

            // cleanup
            execute(clusterConnectionDb, databaseName, "alter schema {0} owner to current_user", quotedName("Reporting"));
            execute(clusterConnectionDb, databaseName, "drop schema {0} cascade", quotedName("Reporting"));
            execute(clusterConnectionDb, databaseName, "drop schema {0} cascade", quotedName("reporting"));
            dropRoleAndLowerCaseTwin(clusterConnectionMain, mainDatabaseName, EXACT_ROLE);
        }

        @ParameterizedTest
        @EnumSource(value = GrantObjectType.class, names = {"TABLE", "SEQUENCE"})
        @DisplayName("Should find that the role with the exact name owns the listed object of the mixed-case schema, not its lower-case twin")
        void readyWhenRoleWithExactNameOwnsObject(GrantObjectType objectType) {
            // given
            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
                    quotedName(EXACT_ROLE)
            );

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
            kubernetesClient.resources(Grant.class)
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
            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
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
            execute(clusterConnectionDb, databaseName, "grant select on {0} to {1}", quotedName(schemaName, "test_table"), quotedName(EXACT_ROLE_TWIN));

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
            kubernetesClient.resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThat(kubernetesClient.resources(Grant.class).resource(grant).get()).isNull();
            assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, "has_table_privilege({0}, {1}, 'SELECT')", EXACT_ROLE_TWIN, table)).isTrue();

            // cleanup
            deleteTable(clusterConnectionDb, databaseName, schemaName, "test_table");
            execute(clusterConnectionMain, mainDatabaseName, "drop role {0}", quotedName(EXACT_ROLE_TWIN));
        }

        @Test
        @DisplayName("Should reconcile to ERROR and still delete the Grant when its schema exists only in lower case")
        void deleteWhenSchemaExistsOnlyInLowerCase() {
            // given
            var clusterConnectionMain = given.one()
                    .clusterConnection()
                    .returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var clusterConnectionDb = given.one()
                    .clusterConnection()
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            var role = given.one()
                    .role()
                    .withClusterConnectionName(clusterConnectionMain.getMetadata().getName())
                    .returnFirst();

            var databaseName = database.getSpec().getName();
            var roleName = role.getSpec().getName();
            var lowerCaseTable = dsl().render(quotedName("reporting", "test_table"));

            execute(clusterConnectionDb, databaseName, "create schema {0}", quotedName("reporting"));
            createTable(clusterConnectionDb, databaseName, "reporting", "test_table");
            execute(clusterConnectionDb, databaseName, "grant select on {0} to {1}", quotedName("reporting", "test_table"), quotedName(roleName));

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
            kubernetesClient.resources(Grant.class)
                    .resource(grant)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // then
            assertThat(kubernetesClient.resources(Grant.class).resource(grant).get()).isNull();
            assertThat(roleHasPrivilege(clusterConnectionDb, databaseName, "has_table_privilege({0}, {1}, 'SELECT')", roleName, lowerCaseTable)).isTrue();

            // cleanup
            execute(clusterConnectionDb, databaseName, "drop schema {0} cascade", quotedName("reporting"));
        }
    }

    @Test
    @DisplayName("When the ClusterConnection of an up-to-date Grant is back, the Grant should be reconciled to READY")
    void upToDateGrant_afterPendingClusterConnection_setsReady() {
        // given: a reconciled Grant
        var clusterConnection = given.one()
                .clusterConnection()
                .returnFirst();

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

        var clusterRef = grant.getSpec().getClusterRef();

        // and: the ClusterConnection is not available for a while
        clusterRef.setName("non-existing-cc");

        var pendingGrant = applyGrant(
                grant,
                g -> g.getStatus().getObservedGeneration() >= 2L
        );

        assertThat(pendingGrant.getStatus().getPhase()).isEqualTo(CRPhase.PENDING);

        // when: the ClusterConnection is available again
        clusterRef.setName(clusterConnection.getMetadata().getName());

        var updatedGrant = applyGrant(
                grant,
                g -> g.getStatus().getObservedGeneration() >= 3L
        );

        // then
        assertThat(updatedGrant.getStatus().getPhase()).isEqualTo(CRPhase.READY);
        assertThat(updatedGrant.getStatus().getMessage()).isNull();
    }

    private Grant applyGrant(
            Grant grant,
            Predicate<Grant> condition
    ) {
        var namespace = kubernetesClient.getNamespace();

        grant.getMetadata().setManagedFields(null);
        grant.getMetadata().setResourceVersion(null);

        var applied = kubernetesClient.resources(Grant.class)
                .inNamespace(namespace)
                .resource(grant)
                .serverSideApply();

        return kubernetesClient.resources(Grant.class)
                .inNamespace(namespace)
                .withName(applied.getMetadata().getName())
                .waitUntilCondition(
                        condition,
                        5,
                        TimeUnit.SECONDS
                );
    }

    private static void assertThatGrantHasStatus(
            Grant grant,
            CRStatus expectedStatus,
            OffsetDateTime now
    ) {
        assertThat(grant)
                .isNotNull()
                .extracting(Grant::getStatus)
                .satisfies(status -> {
                    assertThat(status.getLastProbeTime()).isAfter(
                            now
                    );
                    assertThat(status.getLastPhaseTransitionTime()).isAfter(
                            now
                    );
                })
                .usingRecursiveComparison()
                .ignoringFields("message", "lastProbeTime", "lastPhaseTransitionTime")
                .isEqualTo(expectedStatus);
    }

    private void createTable(
            ClusterConnection clusterConnection,
            String databaseName,
            String schemaName,
            String tableName
    ) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            dsl.createTable(quotedName(schemaName, tableName))
                    .column("id", SQLDataType.INTEGER)
                    .execute();
        }
    }

    private void execute(
            ClusterConnection clusterConnection,
            String databaseName,
            String sql,
            QueryPart... parts
    ) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            dsl.execute(sql, parts);
        }
    }

    /// Creates the role with the exact name and a role with the same name in lower case, so that a lookup that folds the
    /// name finds the wrong role instead of failing.
    private void createRoleAndLowerCaseTwin(
            ClusterConnection clusterConnection,
            String databaseName,
            String roleName
    ) {
        for (var name : List.of(roleName, roleName.toLowerCase(Locale.ROOT))) {
            execute(clusterConnection, databaseName, "drop role if exists {0}", quotedName(name));
            execute(clusterConnection, databaseName, "create role {0}", quotedName(name));
        }
    }

    private void dropRoleAndLowerCaseTwin(
            ClusterConnection clusterConnection,
            String databaseName,
            String roleName
    ) {
        execute(clusterConnection, databaseName, "drop role {0}", quotedName(roleName));
        execute(clusterConnection, databaseName, "drop role {0}", quotedName(roleName.toLowerCase(Locale.ROOT)));
    }

    /// Whether the role holds the privilege, as PostgreSQL itself reports it with a `has_*_privilege` function,
    /// independent of the ACL reader of [GrantService]. The role name `{0}` and the object `{1}` are bind values.
    private boolean roleHasPrivilege(
            ClusterConnection clusterConnection,
            String databaseName,
            String privilegeCheck,
            String roleName,
            String object
    ) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            return Objects.equals(
                    dsl.fetchValue("select pg_catalog.%s".formatted(privilegeCheck), val(roleName), val(object)),
                    true
            );
        }
    }

    /// A [DSLContext] without a connection, to render names as SQL.
    private static DSLContext dsl() {
        return using(SQLDialect.POSTGRES);
    }

    /// The key of a routine in the map of [GrantService#determineCurrentObjectPrivileges].
    /// The test schema names contain a hyphen, so PostgreSQL always quotes them.
    private static String routineKey(
            String schemaName,
            String signature
    ) {
        return "\"%s\".%s".formatted(schemaName, signature);
    }

    /// Whether the ACL of the type has an entry for the role, read from `pg_type` independent of the type filter of
    /// [GrantService].
    private boolean roleHasTypeAclEntry(
            ClusterConnection clusterConnection,
            String databaseName,
            String roleName,
            String schemaName,
            String typeName
    ) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            return Objects.equals(
                    dsl.fetchValue(
                            """
                            select exists (
                                select 1
                                from pg_catalog.pg_type t
                                cross join pg_catalog.aclexplode(t.typacl) a
                                where t.oid = {0}::regtype
                                  and a.grantee = pg_catalog.quote_ident({1})::regrole
                            )
                            """,
                            val(dsl.render(quotedName(schemaName, typeName))),
                            val(roleName)
                    ),
                    true
            );
        }
    }

    /// The SQL for an object named `{1}` in the schema `{0}`, for [OwnerTests#keepPrivilegesOfOwnerOnUnlistedObject].
    /// Its reference names the object `owned`.
    private record OwnedObject(
            String createStatement,
            String reference,
            Privilege privilege,
            String privilegeCheck
    ) {
        static OwnedObject of(GrantObjectType objectType) {
            return switch (objectType) {
                case TABLE -> new OwnedObject(
                        "create table {0}.{1} (id integer)",
                        "table {0}.owned",
                        SELECT,
                        "has_table_privilege({0}, {1}, 'SELECT')"
                );
                case SEQUENCE -> new OwnedObject(
                        "create sequence {0}.{1}",
                        "sequence {0}.owned",
                        USAGE,
                        "has_sequence_privilege({0}, {1}, 'USAGE')"
                );
                case ROUTINE -> new OwnedObject(
                        "create function {0}.{1}() returns integer language sql as 'select 1'",
                        "function {0}.owned()",
                        EXECUTE,
                        "has_function_privilege({0}, {1}::regprocedure, 'EXECUTE')"
                );
                case TYPE -> new OwnedObject(
                        "create type {0}.{1} as enum ('a')",
                        "type {0}.owned",
                        USAGE,
                        "has_type_privilege({0}, {1}, 'USAGE')"
                );
                case DATABASE, SCHEMA -> throw new IllegalArgumentException(
                        "No owned object for the objectType [objectType=%s]".formatted(objectType)
                );
            };
        }
    }

    private void createTableWithSerial(
            ClusterConnection clusterConnection,
            String databaseName,
            String schemaName,
            String tableName
    ) {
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
            String owner
    ) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            dsl.execute(
                    "alter table {0} owner to {1}",
                    quotedName(schemaName, tableName),
                    quotedName(owner)
            );
        }
    }

    private void deleteTable(
            ClusterConnection clusterConnection,
            String databaseName,
            String schemaName,
            String tableName
    ) {
        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            dsl.dropTable(quotedName(schemaName, tableName)).execute();
        }
    }

    private void assertThatPrivileges(
            ClusterConnection clusterConnection,
            Grant grant,
            String objectName,
            Set<Privilege> expectedPrivileges
    ) {
        var databaseName = grant.getSpec().getDatabase();

        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            var privileges = grantService.determineCurrentObjectPrivileges(dsl, grant.getSpec());

            assertThat(privileges).containsEntry(
                    objectName,
                    expectedPrivileges
            );
        }
    }

    private void assertThatNoPrivileges(
            ClusterConnection clusterConnection,
            Grant grant,
            String objectName
    ) {
        var databaseName = grant.getSpec().getDatabase();

        try (var dsl = postgreSQLContextFactory.getDSLContext(clusterConnection, databaseName)) {
            var privileges = grantService.determineCurrentObjectPrivileges(dsl, grant.getSpec());

            assertThat(privileges).doesNotContainKey(objectName);
        }
    }
}
