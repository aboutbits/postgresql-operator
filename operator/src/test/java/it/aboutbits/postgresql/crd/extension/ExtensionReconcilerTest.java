package it.aboutbits.postgresql.crd.extension;

import static it.aboutbits.postgresql._support.LogCapture.mentions;
import static it.aboutbits.postgresql._support.testdata.base.TestUtil.awaitAtMost;
import static it.aboutbits.postgresql._support.testdata.base.TestUtil.dropDatabase;
import static it.aboutbits.postgresql.core.ReclaimPolicy.DELETE;
import static it.aboutbits.postgresql.core.ReclaimPolicy.RETAIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.awaitility.Awaitility.await;
import static org.jooq.impl.DSL.query;
import static org.jooq.impl.DSL.quotedName;

import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.Resource;
import io.quarkus.test.junit.QuarkusTest;
import it.aboutbits.postgresql._support.LogCapture;
import it.aboutbits.postgresql._support.testdata.base.TestUtil;
import it.aboutbits.postgresql._support.testdata.persisted.Given;
import it.aboutbits.postgresql._support.valuesource.BlankSource;
import it.aboutbits.postgresql.core.BaseReconciler;
import it.aboutbits.postgresql.core.CRPhase;
import it.aboutbits.postgresql.core.PostgreSQLContextFactory;
import it.aboutbits.postgresql.crd.clusterconnection.ClusterConnection;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Level;
import lombok.RequiredArgsConstructor;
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
class ExtensionReconcilerTest {
    private final Given given;

    private final ExtensionService extensionService;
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
                                        .extension()
                                        .withDatabase(blankOrEmptyString)
                                        .apply())
                        .withMessageContaining("The Extension database must not be empty.");
            }

            @ParameterizedTest
            @BlankSource
            @DisplayName("Should fail when the name is a blank or empty String (CEL rule)")
            void failWhenNameIsBlankOrEmptyString(String blankOrEmptyString) {
                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() ->
                                // given / when
                                given.one()
                                        .extension()
                                        .withName(blankOrEmptyString)
                                        .apply())
                        .withMessageContaining("The Extension name must not be empty.");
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
                                        .extension()
                                        .withSchema(blankOrEmptyString)
                                        .apply())
                        .withMessageContaining("The Extension schema must not be empty.");
            }

            @ParameterizedTest
            @BlankSource
            @DisplayName("Should fail when the version is a blank or empty String (CEL rule)")
            void failWhenVersionIsBlankOrEmptyString(String blankOrEmptyString) {
                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() ->
                                // given / when
                                given.one()
                                        .extension()
                                        .withVersion(blankOrEmptyString)
                                        .apply())
                        .withMessageContaining("The Extension version must not be empty.");
            }
        }

        @Nested
        class ImmutableFields {
            @Test
            @DisplayName("Should fail when the database changes (CEL rule)")
            void failWhenDatabaseChanges() {
                // given
                var item = given.one().extension().returnFirst();

                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() -> {
                            // when
                            item.getSpec().setDatabase("new-database");

                            kubernetesClient
                                    .resources(Extension.class)
                                    .inNamespace(item.getMetadata().getNamespace())
                                    .withName(item.getMetadata().getName())
                                    .patch(item);
                        })
                        .withMessageContaining("The Extension database is immutable.");
            }

            @Test
            @DisplayName("Should fail when the name changes (CEL rule)")
            void failWhenNameChanges() {
                // given
                var item = given.one().extension().returnFirst();

                // then
                assertThatExceptionOfType(KubernetesClientException.class)
                        .isThrownBy(() -> {
                            // when
                            item.getSpec().setName("pgcrypto");

                            kubernetesClient
                                    .resources(Extension.class)
                                    .inNamespace(item.getMetadata().getNamespace())
                                    .withName(item.getMetadata().getName())
                                    .patch(item);
                        })
                        .withMessageContaining("The Extension name is immutable.");
            }
        }
    }

    @Nested
    class Create {
        @Test
        @DisplayName(
                "When an Extension without version and schema is created, it should be created in the default version and be READY")
        void createExtension_withDefaults_setsReady() {
            // given
            var testDatabase = givenTestDatabase();

            // when
            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .returnFirst();

            // then
            var status = extension.getStatus();

            assertThat(status.getPhase()).isEqualTo(CRPhase.READY);
            assertThat(status.getMessage()).isNull();
            assertThat(status.getName()).isEqualTo("hstore");
            assertThat(status.getSchema()).isEqualTo("public");
            assertThat(status.getInstalledVersion()).isEqualTo("1.8");
            assertThat(status.getDefaultVersion()).isEqualTo("1.8");

            assertThat(fetchInstalledExtension(testDatabase, "hstore"))
                    .map(ExtensionService.InstalledExtension::version)
                    .contains("1.8");
        }

        @Test
        @DisplayName(
                "When an Extension requires a missing extension without createCascade, it should be in ERROR and name both fixes")
        void createExtension_withMissingRequiredExtension_setsError() {
            // given
            var testDatabase = givenTestDatabase();

            // when
            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withName("earthdistance")
                    .returnFirst();

            // then
            assertThat(extension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(extension.getStatus().getMessage())
                    .contains("The extension requires the listed extensions, which are not installed.")
                    .contains(", spec.name=earthdistance]")
                    .contains("Create an Extension resource for each of them, or set spec.createCascade to true")
                    .contains("• cube");

            assertThat(fetchInstalledExtension(testDatabase, "earthdistance")).isEmpty();
        }

        @Test
        @DisplayName("When an Extension with createCascade is created, it should also create the required extensions")
        void createExtension_withCreateCascade_createsRequiredExtensions() {
            // given
            var testDatabase = givenTestDatabase();

            // when
            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withName("earthdistance")
                    .withCreateCascade(true)
                    .returnFirst();

            // then
            assertThat(extension.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(fetchInstalledExtension(testDatabase, "earthdistance")).isPresent();
            assertThat(fetchInstalledExtension(testDatabase, "cube")).isPresent();
        }

        @Test
        @DisplayName("When the extension is not available on the server, the Extension should be in ERROR")
        void createExtension_notAvailable_setsError() {
            // given
            var testDatabase = givenTestDatabase();

            // when
            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withName("does_not_exist")
                    .returnFirst();

            // then
            assertThat(extension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(extension.getStatus().getMessage())
                    .startsWith("The extension is not available on the server.")
                    .contains(", spec.name=does_not_exist]");
        }

        @Test
        @DisplayName(
                "When the version is not available on the server, the Extension should be in ERROR and list the available versions")
        void createExtension_versionNotAvailable_setsError() {
            // given
            var testDatabase = givenTestDatabase();

            // when
            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withVersion("9.9")
                    .returnFirst();

            // then
            assertThat(extension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(extension.getStatus().getMessage())
                    .startsWith("The version is not available on the server [resource=")
                    .contains(", spec.name=hstore, requestedVersion=9.9, availableVersions=1.4, 1.5, 1.6, 1.7, 1.8");

            assertThat(fetchInstalledExtension(testDatabase, "hstore")).isEmpty();
        }

        @Test
        @DisplayName(
                "When the schema does not exist, the Extension should be in ERROR, and be READY after the schema is created")
        void createExtension_missingSchema_setsErrorThenReady() {
            // given
            var testDatabase = givenTestDatabase();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withSchema("extensions")
                    .returnFirst();

            assertThat(extension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(extension.getStatus().getMessage())
                    .contains("schema \"extensions\" does not exist")
                    .endsWith("[resource=%s/%s]"
                            .formatted(
                                    extension.getMetadata().getNamespace(),
                                    extension.getMetadata().getName()));

            // when
            executeInDatabase(testDatabase, dsl -> dsl.execute("create schema extensions"));

            var updatedExtension = touchAndApply(extension);

            // then
            assertThat(updatedExtension.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(updatedExtension.getStatus().getSchema()).isEqualTo("extensions");
        }

        @Test
        @DisplayName(
                "When the database does not exist, the Extension should be in ERROR, and be READY after the database is created")
        void createExtension_missingDatabase_setsErrorThenReady() {
            // given
            var clusterConnection = given.one().clusterConnection().returnFirst();

            var databaseName = "test-extension-missing-database";

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(clusterConnection.getMetadata().getName())
                    .withDatabase(databaseName)
                    .returnFirst();

            assertThat(extension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(extension.getStatus().getMessage())
                    .startsWith("The database does not exist [resource=")
                    .endsWith(", spec.database=%s]".formatted(databaseName));

            // when
            given.one()
                    .database()
                    .withClusterConnectionName(clusterConnection.getMetadata().getName())
                    .withName(databaseName)
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var updatedExtension = touchAndApply(extension);

            // then
            assertThat(updatedExtension.getStatus().getPhase()).isEqualTo(CRPhase.READY);
        }

        @Test
        @DisplayName("When the extension already exists, the Extension should adopt it without changing its version")
        void createExtension_alreadyExists_adoptsIt() {
            // given
            var testDatabase = givenTestDatabase();

            executeInDatabase(testDatabase, dsl -> dsl.execute("create extension hstore version '1.4'"));

            // when
            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .returnFirst();

            // then
            var status = extension.getStatus();

            assertThat(status.getPhase()).isEqualTo(CRPhase.READY);
            assertThat(status.getInstalledVersion()).isEqualTo("1.4");
            assertThat(status.getDefaultVersion()).isEqualTo("1.8");
            assertThat(status.getMessage())
                    .startsWith(
                            "The default version differs from the installed version. Set spec.version, or update the extension by hand if it needs a new session for the update [resource=")
                    .endsWith(", installedVersion=1.4, defaultVersion=1.8]");
        }

        @Test
        @DisplayName(
                "When the ClusterConnection is missing, the Extension should be PENDING, and READY when it is back")
        void createExtension_missingClusterConnection_setsPendingThenReady() {
            // given
            var testDatabase = givenTestDatabase();

            // The clusterRef is immutable, so the Extension points to a ClusterConnection that comes later.
            var extensionConnectionName = "late-cluster-connection";

            // when: the ClusterConnection is not available yet
            var pendingExtension = given.one()
                    .extension()
                    .withClusterConnectionName(extensionConnectionName)
                    .withDatabase(testDatabase.database())
                    .returnFirst();

            // then
            assertThat(pendingExtension.getStatus().getPhase()).isEqualTo(CRPhase.PENDING);

            // when: the ClusterConnection is available
            given.one().clusterConnection().withName(extensionConnectionName).returnFirst();

            // The operator retries a PENDING resource after 60 seconds; a spec change starts the reconcile now.
            var readyExtension = touchAndApply(pendingExtension);

            // then
            assertThat(readyExtension.getStatus().getPhase()).isEqualTo(CRPhase.READY);
        }

        @Test
        @DisplayName(
                "When no schema of the search path exists, the Extension should be in ERROR with the PostgreSQL message")
        void createExtension_noSchemaToCreateIn_setsError() {
            // given: a database without the schema public
            var testDatabase = givenTestDatabase();

            executeInDatabase(testDatabase, dsl -> dsl.execute("drop schema public"));

            // when
            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .returnFirst();

            // then
            assertThat(extension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(extension.getStatus().getMessage())
                    .contains("no schema has been selected to create in")
                    .endsWith("[resource=%s/%s]"
                            .formatted(
                                    extension.getMetadata().getNamespace(),
                                    extension.getMetadata().getName()));
        }

        @Test
        @DisplayName(
                "When the database of a READY Extension is dropped, the status should not show the extension that is gone")
        void databaseDropped_clearsInstalledState() {
            // given
            var clusterConnection = given.one().clusterConnection().returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnection.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(clusterConnection.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .returnFirst();

            assertThat(extension.getStatus().getInstalledVersion()).isEqualTo("1.8");

            // when: the Database resource drops the database
            dropDatabase(kubernetesClient, database);

            var updatedExtension = touchAndApply(extension);

            // then
            assertThat(updatedExtension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(updatedExtension.getStatus().getMessage())
                    .startsWith("The database does not exist [resource=")
                    .endsWith(", spec.database=%s]".formatted(database.getSpec().getName()));
            assertThat(updatedExtension.getStatus().getSchema()).isNull();
            assertThat(updatedExtension.getStatus().getInstalledVersion()).isNull();
            assertThat(updatedExtension.getStatus().getDefaultVersion()).isNull();
        }

        @Test
        @DisplayName(
                "When all required extensions are installed, the Extension should be created without createCascade")
        void createExtension_requiredExtensionsInstalled_setsReady() {
            // given
            var testDatabase = givenTestDatabase();

            executeInDatabase(testDatabase, dsl -> dsl.execute("create extension cube"));

            // when
            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withName("earthdistance")
                    .returnFirst();

            // then
            assertThat(extension.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(fetchInstalledExtension(testDatabase, "earthdistance")).isPresent();
        }

        @Test
        @DisplayName("When the user must fix the error, the Operator should log a warning without a stack trace")
        void userError_logsWarningWithoutStackTrace() {
            // given: the log records of `BaseReconciler`, which writes the message of a failed reconcile
            try (var logCapture = new LogCapture(BaseReconciler.class)) {
                var records = logCapture.records();
                var testDatabase = givenTestDatabase();

                // when
                var extension = given.one()
                        .extension()
                        .withClusterConnectionName(testDatabase.clusterConnectionName())
                        .withDatabase(testDatabase.database())
                        .withName("does_not_exist")
                        .returnFirst();

                // then
                assertThat(extension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);

                var resourceName = extension.getMetadata().getName();

                // Not `awaitAtMost`: the assertion below covers every record, so the delay gives a second one time to
                // arrive
                await().atMost(Duration.ofSeconds(5))
                        .pollInterval(Duration.ofMillis(100))
                        .until(() -> records.stream().anyMatch(r -> mentions(r, resourceName)));

                assertThat(records)
                        .filteredOn(r -> mentions(r, resourceName))
                        .isNotEmpty()
                        .allSatisfy(r -> {
                            // Level.WARNING has the value of the WARN level of JBoss Logging
                            assertThat(r.getLevel()).isEqualTo(Level.WARNING);
                            assertThat(r.getThrown()).isNull();
                        });
            }
        }

        @Test
        @DisplayName(
                "When createCascade is set and the control file fixes the schema, the Extension should be in ERROR and not install it")
        void createExtension_cascadeWithFixedSchema_setsError() {
            // given: plpgsql, whose control file fixes the schema pg_catalog, is not installed
            var testDatabase = givenTestDatabase();

            executeInDatabase(testDatabase, dsl -> dsl.execute("drop extension plpgsql"));

            // when
            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withName("plpgsql")
                    .withSchema("public")
                    .withCreateCascade(true)
                    .returnFirst();

            // then
            assertThat(extension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(extension.getStatus().getMessage())
                    .startsWith("The control file of the extension fixes its schema.")
                    .contains(", spec.name=plpgsql, spec.schema=public, fixedSchema=pg_catalog]");
            assertThat(fetchInstalledExtension(testDatabase, "plpgsql")).isEmpty();
        }

        @Test
        @DisplayName(
                "When the schema differs from the schema that the control file fixes, the Extension should be in ERROR with the PostgreSQL message")
        void createExtension_fixedSchemaWithoutCascade_setsError() {
            // given: plpgsql, whose control file fixes the schema pg_catalog, is not installed
            var testDatabase = givenTestDatabase();

            executeInDatabase(testDatabase, dsl -> dsl.execute("drop extension plpgsql"));

            // when
            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withName("plpgsql")
                    .withSchema("public")
                    .returnFirst();

            // then
            assertThat(extension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(extension.getStatus().getMessage())
                    .contains("extension \"plpgsql\" must be installed in schema \"pg_catalog\"")
                    .endsWith("[resource=%s/%s]"
                            .formatted(
                                    extension.getMetadata().getNamespace(),
                                    extension.getMetadata().getName()));
            assertThat(fetchInstalledExtension(testDatabase, "plpgsql")).isEmpty();
        }

        @Test
        @DisplayName(
                "When the schema has a function with the same name and argument types, the Extension should be in ERROR")
        void createExtension_functionClash_setsError() {
            // given
            var testDatabase = givenTestDatabase();

            executeInDatabase(
                    testDatabase,
                    dsl -> dsl.execute(
                            "create function public.digest(text, text) returns bytea language sql as 'select null::bytea'"));

            // when
            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withName("pgcrypto")
                    .returnFirst();

            // then
            assertThat(extension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(extension.getStatus().getMessage())
                    .contains("already exists with same argument types")
                    .endsWith("[resource=%s/%s]"
                            .formatted(
                                    extension.getMetadata().getNamespace(),
                                    extension.getMetadata().getName()));
            assertThat(fetchInstalledExtension(testDatabase, "pgcrypto")).isEmpty();
        }
    }

    @Nested
    class Version {
        @Test
        @DisplayName("When the version changes, the Extension should update the extension to the new version")
        void changeVersion_updatesExtension() {
            // given
            var testDatabase = givenTestDatabase();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withVersion("1.4")
                    .returnFirst();

            assertThat(extension.getStatus().getInstalledVersion()).isEqualTo("1.4");
            assertThat(extension.getStatus().getMessage()).isNull();

            // when
            extension.getSpec().setVersion("1.8");

            var updatedExtension = applyExtension(extension);

            // then
            assertThat(updatedExtension.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(updatedExtension.getStatus().getInstalledVersion()).isEqualTo("1.8");
            assertThat(fetchInstalledExtension(testDatabase, "hstore"))
                    .map(ExtensionService.InstalledExtension::version)
                    .contains("1.8");
        }

        @Test
        @DisplayName(
                "When the version is changed outside the Operator, the Extension should update it back to the spec version")
        void versionChangedOutsideOperator_updatesBack() {
            // given
            var testDatabase = givenTestDatabase();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withVersion("1.8")
                    .returnFirst();

            // hstore has no downgrade scripts, so only a new create gives an older version
            executeInDatabase(testDatabase, dsl -> {
                dsl.execute("drop extension hstore");
                dsl.execute("create extension hstore version '1.4'");
            });

            // when
            var updatedExtension = touchAndApply(extension);

            // then
            assertThat(updatedExtension.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(updatedExtension.getStatus().getInstalledVersion()).isEqualTo("1.8");
            assertThat(fetchInstalledExtension(testDatabase, "hstore"))
                    .map(ExtensionService.InstalledExtension::version)
                    .contains("1.8");
        }

        @Test
        @DisplayName(
                "When the version is removed from the spec, the Extension should keep the installed version and show the default version")
        void removeVersion_keepsInstalledVersion() {
            // given
            var testDatabase = givenTestDatabase();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withVersion("1.4")
                    .returnFirst();

            // when
            extension.getSpec().setVersion(null);

            var updatedExtension = applyExtension(extension);

            // then
            var status = updatedExtension.getStatus();

            assertThat(status.getPhase()).isEqualTo(CRPhase.READY);
            assertThat(status.getInstalledVersion()).isEqualTo("1.4");
            assertThat(status.getDefaultVersion()).isEqualTo("1.8");
            assertThat(status.getMessage())
                    .startsWith(
                            "The default version differs from the installed version. Set spec.version, or update the extension by hand if it needs a new session for the update [resource=")
                    .endsWith(", installedVersion=1.4, defaultVersion=1.8]");
        }

        @Test
        @DisplayName(
                "When no update path to the spec version exists, the Extension should be in ERROR with a message that names both versions")
        void downgradeWithoutPath_setsError() {
            // given
            var testDatabase = givenTestDatabase();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withVersion("1.8")
                    .returnFirst();

            // when
            extension.getSpec().setVersion("1.4");

            var updatedExtension = applyExtension(extension);

            // then
            assertThat(updatedExtension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(updatedExtension.getStatus().getMessage())
                    .startsWith("The extension has no update path between the versions on the server.")
                    .contains(", spec.name=hstore, installedVersion=1.8, spec.version=1.4]");
            assertThat(fetchInstalledExtension(testDatabase, "hstore"))
                    .map(ExtensionService.InstalledExtension::version)
                    .contains("1.8");
        }

        @Test
        @DisplayName(
                "When the spec version equals the installed version, the Extension should stay READY on the next reconcile")
        void sameVersion_reconciledAgain_staysReady() {
            // given
            var testDatabase = givenTestDatabase();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withVersion("1.8")
                    .returnFirst();

            // when
            var updatedExtension = touchAndApply(extension);

            // then
            assertThat(updatedExtension.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(updatedExtension.getStatus().getInstalledVersion()).isEqualTo("1.8");
        }

        @Test
        @DisplayName(
                "When the version changes to one the server does not have, the Extension should be in ERROR and keep its version")
        void changeVersion_notAvailable_setsError() {
            // given
            var testDatabase = givenTestDatabase();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .returnFirst();

            // when
            extension.getSpec().setVersion("9.9");

            var updatedExtension = applyExtension(extension);

            // then
            assertThat(updatedExtension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(updatedExtension.getStatus().getMessage())
                    .startsWith("The version is not available on the server [resource=")
                    .contains(", spec.name=hstore, requestedVersion=9.9, ");
            assertThat(fetchInstalledExtension(testDatabase, "hstore"))
                    .map(ExtensionService.InstalledExtension::version)
                    .contains("1.8");
        }
    }

    @Nested
    class Schema {
        @Test
        @DisplayName("When the schema changes, the Extension should move the extension to the new schema")
        void changeSchema_movesExtension() {
            // given
            var testDatabase = givenTestDatabase();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .returnFirst();

            executeInDatabase(testDatabase, dsl -> dsl.execute("create schema extensions"));

            // when
            extension.getSpec().setSchema("extensions");

            var updatedExtension = applyExtension(extension);

            // then
            assertThat(updatedExtension.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(updatedExtension.getStatus().getSchema()).isEqualTo("extensions");
            assertThat(fetchInstalledExtension(testDatabase, "hstore"))
                    .map(ExtensionService.InstalledExtension::schema)
                    .contains("extensions");
        }

        @Test
        @DisplayName(
                "When the schema of an extension that is relocatable only at create changes, the Extension should be in ERROR")
        void changeSchema_relocatableOnlyAtCreate_setsError() {
            // given
            var testDatabase = givenTestDatabase();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withName("xml2")
                    .returnFirst();

            assertThat(extension.getStatus().getPhase()).isEqualTo(CRPhase.READY);

            executeInDatabase(testDatabase, dsl -> dsl.execute("create schema extensions"));

            // when
            extension.getSpec().setSchema("extensions");

            var updatedExtension = applyExtension(extension);

            // then
            assertThat(updatedExtension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(updatedExtension.getStatus().getMessage())
                    .startsWith(
                            "The extension cannot move to the new schema, as its control file does not allow a move.")
                    .contains(", spec.name=xml2, installedSchema=public, spec.schema=extensions]");
            assertThat(fetchInstalledExtension(testDatabase, "xml2"))
                    .map(ExtensionService.InstalledExtension::schema)
                    .contains("public");
        }

        @Test
        @DisplayName(
                "When the schema differs from the fixed schema of an adopted extension, the Extension should be in ERROR")
        void schemaConflictsWithFixedSchema_setsError() {
            // given
            var testDatabase = givenTestDatabase();

            // when: plpgsql exists in every database, so the Extension adopts it
            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withName("plpgsql")
                    .withSchema("public")
                    .returnFirst();

            // then
            assertThat(extension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(extension.getStatus().getMessage())
                    .startsWith(
                            "The extension cannot move to the new schema, as its control file does not allow a move.")
                    .contains(", spec.name=plpgsql, installedSchema=pg_catalog, spec.schema=public]");
        }

        @Test
        @DisplayName(
                "When the new schema does not exist, the Extension should be in ERROR and keep the extension in its schema")
        void changeSchema_missingSchema_setsError() {
            // given
            var testDatabase = givenTestDatabase();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .returnFirst();

            // when
            extension.getSpec().setSchema("does_not_exist");

            var updatedExtension = applyExtension(extension);

            // then
            assertThat(updatedExtension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(updatedExtension.getStatus().getMessage())
                    .contains("schema \"does_not_exist\" does not exist")
                    .endsWith("[resource=%s/%s]"
                            .formatted(
                                    extension.getMetadata().getNamespace(),
                                    extension.getMetadata().getName()));
            assertThat(fetchInstalledExtension(testDatabase, "hstore"))
                    .map(ExtensionService.InstalledExtension::schema)
                    .contains("public");
        }

        @Test
        @DisplayName(
                "When the new schema has an object of the same name, the Extension should be in ERROR and keep its schema")
        void changeSchema_nameClash_setsError() {
            // given
            var testDatabase = givenTestDatabase();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .returnFirst();

            executeInDatabase(testDatabase, dsl -> {
                dsl.execute("create schema extensions");
                dsl.execute("create domain extensions.hstore as text");
            });

            // when
            extension.getSpec().setSchema("extensions");

            var updatedExtension = applyExtension(extension);

            // then
            assertThat(updatedExtension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(updatedExtension.getStatus().getMessage())
                    .contains("type \"hstore\" already exists in schema \"extensions\"")
                    .endsWith("[resource=%s/%s]"
                            .formatted(
                                    extension.getMetadata().getNamespace(),
                                    extension.getMetadata().getName()));
            assertThat(fetchInstalledExtension(testDatabase, "hstore"))
                    .map(ExtensionService.InstalledExtension::schema)
                    .contains("public");
        }

        @Test
        @DisplayName(
                "When the spec schema equals the schema of an extension that cannot move, the Extension should stay READY")
        void sameSchema_notRelocatable_staysReady() {
            // given
            var testDatabase = givenTestDatabase();

            executeInDatabase(testDatabase, dsl -> dsl.execute("create schema extensions"));

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withName("xml2")
                    .withSchema("extensions")
                    .returnFirst();

            assertThat(extension.getStatus().getPhase()).isEqualTo(CRPhase.READY);

            // when
            var updatedExtension = touchAndApply(extension);

            // then
            assertThat(updatedExtension.getStatus().getPhase()).isEqualTo(CRPhase.READY);
            assertThat(updatedExtension.getStatus().getSchema()).isEqualTo("extensions");
        }

        @Test
        @DisplayName(
                "When the schema is dropped outside the Operator, the status should not show the extension that is gone")
        void schemaDroppedOutsideOperator_clearsInstalledState() {
            // given
            var testDatabase = givenTestDatabase();

            executeInDatabase(testDatabase, dsl -> dsl.execute("create schema extensions"));

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withSchema("extensions")
                    .returnFirst();

            assertThat(extension.getStatus().getInstalledVersion()).isEqualTo("1.8");

            // when: the drop of the schema also drops the extension
            executeInDatabase(testDatabase, dsl -> dsl.execute("drop schema extensions cascade"));

            var updatedExtension = touchAndApply(extension);

            // then
            assertThat(updatedExtension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(updatedExtension.getStatus().getMessage()).contains("schema \"extensions\" does not exist");
            assertThat(updatedExtension.getStatus().getSchema()).isNull();
            assertThat(updatedExtension.getStatus().getInstalledVersion()).isNull();
            assertThat(updatedExtension.getStatus().getDefaultVersion()).isEqualTo("1.8");
        }

        @Test
        @DisplayName(
                "When the schema and the version change together, the Extension should move the extension and update it")
        void changeSchemaAndVersion_movesAndUpdatesExtension() {
            // given
            var testDatabase = givenTestDatabase();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withVersion("1.4")
                    .returnFirst();

            executeInDatabase(testDatabase, dsl -> dsl.execute("create schema extensions"));

            try (var logCapture = new LogCapture(ExtensionReconciler.class)) {
                // when
                extension.getSpec().setSchema("extensions");
                extension.getSpec().setVersion("1.8");

                var updatedExtension = applyExtension(extension);

                // then
                assertThat(updatedExtension.getStatus().getPhase()).isEqualTo(CRPhase.READY);
                assertThat(updatedExtension.getStatus().getSchema()).isEqualTo("extensions");
                assertThat(updatedExtension.getStatus().getInstalledVersion()).isEqualTo("1.8");
                assertThat(fetchInstalledExtension(testDatabase, "hstore"))
                        .contains(new ExtensionService.InstalledExtension("extensions", "1.8", true));

                // and: the move runs before the update, as a new version can make the extension not relocatable
                var messages = logCapture.records().stream()
                        .filter(r -> mentions(r, extension.getMetadata().getName()))
                        .map(r -> Objects.requireNonNullElse(r.getMessage(), ""))
                        .toList();

                assertThat(messages)
                        .filteredOn(m ->
                                m.startsWith("Changing Extension schema") || m.startsWith("Updating Extension version"))
                        .extracting(m -> m.startsWith("Changing Extension schema") ? "move" : "update")
                        .containsExactly("move", "update");
            }
        }

        @Test
        @DisplayName("When the update after a move fails, the Extension should be in ERROR and roll back the move")
        void changeSchemaAndVersion_updateFails_rollsBackMove() {
            // given
            var testDatabase = givenTestDatabase();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .returnFirst();

            executeInDatabase(testDatabase, dsl -> dsl.execute("create schema extensions"));

            // when
            extension.getSpec().setSchema("extensions");
            extension.getSpec().setVersion("9.9");

            var updatedExtension = applyExtension(extension);

            // then
            assertThat(updatedExtension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(fetchInstalledExtension(testDatabase, "hstore"))
                    .contains(new ExtensionService.InstalledExtension("public", "1.8", true));
        }
    }

    /// Runs with a ClusterConnection user that is not a superuser, like the admin of a managed PostgreSQL service.
    @Nested
    class Privileges {
        private static final String ADMIN_ROLE = "test_extension_non_superuser";
        private static final String ADMIN_PASSWORD = "test-extension-non-superuser-password";

        @Test
        @DisplayName(
                "When the user may not create an untrusted extension, the Extension should be in ERROR with the PostgreSQL message")
        void createUntrustedExtension_withoutSuperuser_setsError() {
            // given
            var testDatabase = givenTestDatabase();
            var adminConnection = givenNonSuperuserClusterConnection(testDatabase);

            // when
            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(adminConnection.getMetadata().getName())
                    .withDatabase(testDatabase.database())
                    .withName("xml2")
                    .returnFirst();

            // then
            assertThat(extension.getStatus().getPhase()).isEqualTo(CRPhase.ERROR);
            assertThat(extension.getStatus().getMessage())
                    .contains("permission denied to create extension \"xml2\"")
                    // The resource suffix shows that the privilege error is handled as an error that the user must fix
                    .endsWith("[resource=%s/%s]"
                            .formatted(
                                    extension.getMetadata().getNamespace(),
                                    extension.getMetadata().getName()));
            assertThat(fetchInstalledExtension(testDatabase, "xml2")).isEmpty();
        }

        @Test
        @DisplayName(
                "When the user does not own the extension, the delete should wait with both fixes, and Retain should finish it")
        void deleteExtension_notOwner_waitsUntilRetain() {
            // given: an extension that a superuser created, adopted through a non-superuser connection
            var testDatabase = givenTestDatabase();
            var adminConnection = givenNonSuperuserClusterConnection(testDatabase);

            executeInDatabase(testDatabase, dsl -> dsl.execute("create extension cube"));

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(adminConnection.getMetadata().getName())
                    .withDatabase(testDatabase.database())
                    .withName("cube")
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            assertThat(extension.getStatus().getPhase()).isEqualTo(CRPhase.READY);

            // when
            extensionResource(extension).delete();

            // then: the drop fails, and the message names the cause and both fixes
            var deletingExtension = awaitMessage(extension, "Deletion failed:");

            assertThat(deletingExtension.getStatus().getPhase()).isEqualTo(CRPhase.DELETING);
            assertThat(deletingExtension.getStatus().getMessage())
                    .contains("must be owner of extension cube")
                    .contains(
                            "Give the ClusterConnection user the privilege, for example the ownership of the extension, or set spec.reclaimPolicy to Retain");

            // when: the reclaimPolicy is set to Retain
            editSpec(extension, spec -> spec.setReclaimPolicy(RETAIN));

            // then: the delete finishes and keeps the extension
            waitUntilGone(extension);

            assertThat(fetchInstalledExtension(testDatabase, "cube")).isPresent();
        }

        /// Creates the login role without superuser rights (if missing), gives it `CREATE` on the test database, and
        /// returns a ready ClusterConnection that uses it.
        private ClusterConnection givenNonSuperuserClusterConnection(TestDatabase testDatabase) {
            executeInDatabase(testDatabase, dsl -> {
                dsl.execute("""
                        do $$
                        begin
                            if not exists (select from pg_catalog.pg_roles where rolname = '%s') then
                                create role %s with login nosuperuser password '%s';
                            end if;
                        end
                        $$
                        """.formatted(ADMIN_ROLE, ADMIN_ROLE, ADMIN_PASSWORD));
                dsl.execute(query(
                        "grant create on database {0} to {1}",
                        quotedName(testDatabase.database()), quotedName(ADMIN_ROLE)));
            });

            var adminSecretRef = given.one()
                    .secretRef()
                    .withUsername(ADMIN_ROLE)
                    .withPassword(ADMIN_PASSWORD)
                    .returnFirst();

            var clusterConnection = given.one()
                    .clusterConnection()
                    .withAdminSecretRef(adminSecretRef)
                    .returnFirst();

            return kubernetesClient
                    .resources(ClusterConnection.class)
                    .inNamespace(clusterConnection.getMetadata().getNamespace())
                    .withName(clusterConnection.getMetadata().getName())
                    .waitUntilCondition(
                            c -> c.getStatus() != null && c.getStatus().getPhase() == CRPhase.READY,
                            5,
                            TimeUnit.SECONDS);
        }
    }

    @Nested
    class Delete {
        @Test
        @DisplayName("When an Extension with reclaimPolicy Retain is deleted, the extension should stay")
        void deleteExtension_retain_keepsExtension() {
            // given
            var testDatabase = givenTestDatabase();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .returnFirst();

            // when
            try (var logCapture = new LogCapture(ExtensionReconciler.class)) {
                deleteAndWaitUntilGone(extension);

                // then
                assertThat(logCapture.records())
                        .anyMatch(r -> mentions(
                                r,
                                "Deleting Extension [resource=%s/%s, spec.name=hstore, spec.reclaimPolicy=Retain, status.phase=READY]"
                                        .formatted(
                                                extension.getMetadata().getNamespace(),
                                                extension.getMetadata().getName())));
            }

            assertThat(fetchInstalledExtension(testDatabase, "hstore")).isPresent();
        }

        @Test
        @DisplayName("When an Extension with reclaimPolicy Delete is deleted, the extension should be dropped")
        void deleteExtension_delete_dropsExtension() {
            // given
            var testDatabase = givenTestDatabase();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            // when
            try (var logCapture = new LogCapture(ExtensionReconciler.class)) {
                deleteAndWaitUntilGone(extension);

                // then
                assertThat(logCapture.records())
                        .anyMatch(r -> mentions(
                                r,
                                "Deleting Extension [resource=%s/%s, spec.name=hstore, spec.reclaimPolicy=Delete, status.phase=READY]"
                                        .formatted(
                                                extension.getMetadata().getNamespace(),
                                                extension.getMetadata().getName())));
            }

            assertThat(fetchInstalledExtension(testDatabase, "hstore")).isEmpty();
        }

        @Test
        @DisplayName(
                "When the ClusterConnection is missing at delete, the delete should wait, and finish when it is back")
        void deleteExtension_missingClusterConnection_waitsUntilBack() {
            // given
            var testDatabase = givenTestDatabase();

            // A second ClusterConnection to the same server, which the test deletes and creates again.
            // The clusterRef of the Extension is immutable, so the test cannot point it elsewhere.
            var extensionConnection = given.one().clusterConnection().returnFirst();
            var extensionConnectionName = extensionConnection.getMetadata().getName();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(extensionConnectionName)
                    .withDatabase(testDatabase.database())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            kubernetesClient
                    .resources(ClusterConnection.class)
                    .resource(extensionConnection)
                    .withTimeout(5, TimeUnit.SECONDS)
                    .delete();

            // when
            extensionResource(extension).delete();

            // then: the delete waits, and the extension stays
            var deletingExtension = awaitMessage(extension, "The specified ClusterConnection no longer exists");

            assertThat(deletingExtension.getStatus().getPhase()).isEqualTo(CRPhase.DELETING);
            assertThat(fetchInstalledExtension(testDatabase, "hstore")).isPresent();

            // when: the ClusterConnection is available again
            given.one().clusterConnection().withName(extensionConnectionName).returnFirst();

            // The operator retries a waiting delete after 60 seconds; a spec change starts the cleanup now.
            editSpec(extension, spec -> spec.setDropCascade(true));

            // then: the delete finishes and drops the extension
            waitUntilGone(extension);

            assertThat(fetchInstalledExtension(testDatabase, "hstore")).isEmpty();
        }

        @Test
        @DisplayName("When the extension was already dropped, the delete with reclaimPolicy Delete should finish")
        void deleteExtension_alreadyDropped_finishes() {
            // given
            var testDatabase = givenTestDatabase();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            executeInDatabase(testDatabase, dsl -> dsl.execute("drop extension hstore"));

            // when / then
            deleteAndWaitUntilGone(extension);
        }

        @Test
        @DisplayName(
                "When objects depend on the extension, the delete should wait with both fixes in the message, and dropCascade should finish it")
        void deleteExtension_dependentObjects_waitsUntilDropCascade() {
            // given
            var testDatabase = givenTestDatabase();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(testDatabase.clusterConnectionName())
                    .withDatabase(testDatabase.database())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            executeInDatabase(testDatabase, dsl -> dsl.execute("create table uses_hstore (attributes hstore)"));

            // when
            extensionResource(extension).delete();

            // then: the drop fails, and the message names the dependent column and both fixes
            var deletingExtension = awaitMessage(extension, "Deletion failed:");

            assertThat(deletingExtension.getStatus().getPhase()).isEqualTo(CRPhase.DELETING);
            assertThat(deletingExtension.getStatus().getMessage())
                    .contains("column attributes of table uses_hstore depends on type hstore")
                    .contains(
                            "Set spec.dropCascade to true to also drop the dependent objects, or set spec.reclaimPolicy to Retain");
            assertThat(fetchInstalledExtension(testDatabase, "hstore")).isPresent();

            // when: dropCascade is set
            editSpec(extension, spec -> spec.setDropCascade(true));

            // then: the delete finishes and drops the dependent column
            waitUntilGone(extension);

            assertThat(fetchInstalledExtension(testDatabase, "hstore")).isEmpty();
            var columnExists = inDatabase(
                    testDatabase,
                    dsl -> dsl.fetchExists(dsl.selectOne()
                            .from("information_schema.columns")
                            .where("table_name = 'uses_hstore' and column_name = 'attributes'")));

            assertThat(columnExists).isFalse();
        }

        @Test
        @DisplayName(
                "When the database of an Extension with reclaimPolicy Delete no longer exists, the delete should finish")
        void deleteExtension_databaseGone_finishes() {
            // given
            var clusterConnection = given.one().clusterConnection().returnFirst();

            var database = given.one()
                    .database()
                    .withClusterConnectionName(clusterConnection.getMetadata().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            var extension = given.one()
                    .extension()
                    .withClusterConnectionName(clusterConnection.getMetadata().getName())
                    .withDatabase(database.getSpec().getName())
                    .withReclaimPolicy(DELETE)
                    .returnFirst();

            assertThat(extension.getStatus().getPhase()).isEqualTo(CRPhase.READY);

            dropDatabase(kubernetesClient, database);

            // when / then
            deleteAndWaitUntilGone(extension);
        }
    }

    /// A database that a Database resource created, and a ClusterConnection to the server.
    private TestDatabase givenTestDatabase() {
        var clusterConnection = given.one().clusterConnection().returnFirst();

        var database = given.one()
                .database()
                .withClusterConnectionName(clusterConnection.getMetadata().getName())
                .withReclaimPolicy(DELETE)
                .returnFirst();

        return new TestDatabase(clusterConnection, database.getSpec().getName());
    }

    private <T> T inDatabase(TestDatabase testDatabase, Function<DSLContext, T> function) {
        try (var dsl =
                postgreSQLContextFactory.getDSLContext(testDatabase.clusterConnection(), testDatabase.database())) {
            return function.apply(dsl);
        }
    }

    private void executeInDatabase(TestDatabase testDatabase, Consumer<DSLContext> consumer) {
        try (var dsl =
                postgreSQLContextFactory.getDSLContext(testDatabase.clusterConnection(), testDatabase.database())) {
            consumer.accept(dsl);
        }
    }

    private Optional<ExtensionService.InstalledExtension> fetchInstalledExtension(
            TestDatabase testDatabase, String name) {
        return inDatabase(testDatabase, dsl -> extensionService.fetchInstalledExtension(dsl, name));
    }

    /// Changes `dropCascade`, which needs no SQL statement while the Extension exists, to trigger the next reconcile at
    /// once.
    private Extension touchAndApply(Extension extension) {
        extension.getSpec().setDropCascade(!extension.getSpec().isDropCascade());

        return applyExtension(extension);
    }

    private Extension applyExtension(Extension extension) {
        var namespace = kubernetesClient.getNamespace();

        extension.getMetadata().setManagedFields(null);
        extension.getMetadata().setResourceVersion(null);

        var applied = kubernetesClient
                .resources(Extension.class)
                .inNamespace(namespace)
                .resource(extension)
                .serverSideApply();

        var generation = applied.getMetadata().getGeneration();

        //noinspection ConstantConditions
        return kubernetesClient
                .resources(Extension.class)
                .inNamespace(namespace)
                .withName(applied.getMetadata().getName())
                .waitUntilCondition(
                        e -> e.getStatus() != null && e.getStatus().getObservedGeneration() >= generation,
                        5,
                        TimeUnit.SECONDS);
    }

    private void deleteAndWaitUntilGone(Extension extension) {
        extensionResource(extension).delete();

        waitUntilGone(extension);
    }

    private Resource<Extension> extensionResource(Extension extension) {
        return kubernetesClient
                .resources(Extension.class)
                .inNamespace(extension.getMetadata().getNamespace())
                .withName(extension.getMetadata().getName());
    }

    /// Waits until the status message of the Extension starts with the prefix, and returns the Extension.
    private Extension awaitMessage(Extension extension, String prefix) {
        return extensionResource(extension)
                .waitUntilCondition(
                        e -> e != null
                                && e.getStatus() != null
                                && e.getStatus().getMessage() != null
                                && e.getStatus().getMessage().startsWith(prefix),
                        5,
                        TimeUnit.SECONDS);
    }

    /// Changes the spec in place, also while the Extension waits for its delete.
    private void editSpec(Extension extension, Consumer<ExtensionSpec> change) {
        extensionResource(extension).edit(e -> {
            change.accept(e.getSpec());
            return e;
        });
    }

    private void waitUntilGone(Extension extension) {
        awaitAtMost(Duration.ofSeconds(10)).until(() -> getExtension(extension) == null);
    }

    private @Nullable Extension getExtension(Extension extension) {
        return extensionResource(extension).get();
    }

    private record TestDatabase(ClusterConnection clusterConnection, String database) {
        String clusterConnectionName() {
            return clusterConnection.getMetadata().getName();
        }
    }
}
