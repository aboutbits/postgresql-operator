package it.aboutbits.postgresql.core;

import static it.aboutbits.postgresql.core.Constants.CRD_GROUP;
import static it.aboutbits.postgresql.core.ReclaimPolicy.DELETE;
import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.apiextensions.v1.CustomResourceDefinition;
import io.fabric8.kubernetes.api.model.apiextensions.v1.JSONSchemaProps;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.base.PatchContext;
import io.fabric8.kubernetes.client.dsl.base.PatchType;
import io.quarkus.test.junit.QuarkusTest;
import it.aboutbits.postgresql._support.testdata.base.TestUtil;
import it.aboutbits.postgresql._support.testdata.persisted.Given;
import it.aboutbits.postgresql.crd.clusterconnection.ClusterConnection;
import it.aboutbits.postgresql.crd.clusterconnection.ClusterConnectionSpec;
import it.aboutbits.postgresql.crd.database.Database;
import it.aboutbits.postgresql.crd.database.DatabaseSpec;
import it.aboutbits.postgresql.crd.role.Role;
import it.aboutbits.postgresql.crd.role.RoleSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The API server applies the CEL rules and the defaults of the CRDs, so these tests go through it.
@QuarkusTest
@RequiredArgsConstructor
@NullMarked
class CRDValidationTest {
    private final Given given;

    private final KubernetesClient kubernetesClient;

    @BeforeEach
    void resetEnvironment() {
        TestUtil.resetEnvironment(kubernetesClient);
    }

    @Test
    @DisplayName("Every CRD with a clusterRef should make it immutable")
    void clusterRef_isImmutableInEveryCrd() {
        // given
        var crds = kubernetesClient.apiextensions().v1().customResourceDefinitions().list().getItems().stream()
                .filter(crd -> crd.getSpec().getGroup().equals(CRD_GROUP))
                .toList();

        // when
        var clusterRefs = crds.stream()
                .filter(crd -> specProperties(crd).containsKey("clusterRef"))
                .toList();

        // then
        assertThat(clusterRefs)
                .extracting(crd -> crd.getSpec().getNames().getKind())
                .containsExactlyInAnyOrder("Database", "Schema", "Role", "Grant", "DefaultPrivilege", "Extension");
        assertThat(clusterRefs)
                .allSatisfy(crd -> assertThat(requireNonNull(specProperties(crd).get("clusterRef"))
                                .getXKubernetesValidations())
                        .anySatisfy(rule -> assertThat(rule.getRule()).isEqualTo("self == oldSelf")));
    }

    @Test
    @DisplayName("Every CRD should have its short name and the category postgresql-operator")
    void everyCrd_hasShortNameAndCategory() {
        // given
        var crds = kubernetesClient.apiextensions().v1().customResourceDefinitions().list().getItems().stream()
                .filter(crd -> crd.getSpec().getGroup().equals(CRD_GROUP))
                .toList();

        // when
        var shortNames = crds.stream()
                .collect(Collectors.toMap(
                        crd -> crd.getSpec().getNames().getKind(),
                        crd -> crd.getSpec().getNames().getShortNames()));

        // then
        assertThat(shortNames)
                .containsOnly(
                        Map.entry("ClusterConnection", List.of("pgconn")),
                        Map.entry("Database", List.of("pgdb")),
                        Map.entry("Schema", List.of("pgschema")),
                        Map.entry("Extension", List.of("pgext")),
                        Map.entry("Role", List.of("pgrole")),
                        Map.entry("Grant", List.of("pggrant")),
                        Map.entry("DefaultPrivilege", List.of("pgdp")));
        assertThat(crds).allSatisfy(crd -> {
            assertThat(crd.getSpec().getGroup()).isEqualTo("postgresql.aboutbits.it");
            assertThat(crd.getSpec().getNames().getCategories()).containsExactly("postgresql-operator");
        });
    }

    @Test
    @DisplayName("When the clusterRef of a Database changes, the API server should reject it")
    void changedClusterRef_isRejected() {
        // given
        var database = given.one().database().returnFirst();

        // when / then
        assertThatThrownBy(() -> kubernetesClient
                        .resources(Database.class)
                        .resource(database)
                        .edit(db -> {
                            db.getSpec().getClusterRef().setName("another-connection");
                            return db;
                        }))
                .isInstanceOf(KubernetesClientException.class)
                .hasMessageContaining("The Database clusterRef is immutable");
    }

    @ParameterizedTest
    @ValueSource(strings = {"example.com-tls", "1password", "a.b.c"})
    @DisplayName("A Secret name that is a DNS subdomain should be accepted in a reference")
    void referenceWithDnsSubdomainName_isAccepted(String secretName) {
        // given
        var connection = clusterConnectionWithAdminSecret(secretName, "1password");

        // when / then
        assertThat(kubernetesClient
                        .resources(ClusterConnection.class)
                        .resource(connection)
                        .dryRun()
                        .create())
                .isNotNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Example", "under_score", "-leading", "trailing-", "a..b"})
    @DisplayName("A name that is not a DNS subdomain should be rejected in a reference")
    void referenceWithInvalidName_isRejected(String secretName) {
        // given
        var connection = clusterConnectionWithAdminSecret(secretName, null);

        // when / then
        assertThatThrownBy(() -> kubernetesClient
                        .resources(ClusterConnection.class)
                        .resource(connection)
                        .dryRun()
                        .create())
                .isInstanceOf(KubernetesClientException.class)
                .hasMessageContaining("spec.adminSecretRef.name");
    }

    @Test
    @DisplayName("A name of 253 characters should be accepted in a reference, and a name of 254 characters rejected")
    void referenceName_isLimitedTo253Characters() {
        // given
        var longestName = "a".repeat(63) + "." + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(61);
        var tooLongName = longestName + "d";

        // when / then
        assertThat(kubernetesClient
                        .resources(ClusterConnection.class)
                        .resource(clusterConnectionWithAdminSecret(longestName, null))
                        .dryRun()
                        .create())
                .isNotNull();
        assertThatThrownBy(() -> kubernetesClient
                        .resources(ClusterConnection.class)
                        .resource(clusterConnectionWithAdminSecret(tooLongName, null))
                        .dryRun()
                        .create())
                .isInstanceOf(KubernetesClientException.class)
                .hasMessageContaining("spec.adminSecretRef.name");
    }

    @ParameterizedTest
    @ValueSource(strings = {"with.dot", "Upper", "a234567890123456789012345678901234567890123456789012345678901234"})
    @DisplayName("A namespace that is not a DNS label should be rejected in a reference")
    void referenceWithInvalidNamespace_isRejected(String namespace) {
        // given
        var connection = clusterConnectionWithAdminSecret("admin", namespace);

        // when / then
        assertThatThrownBy(() -> kubernetesClient
                        .resources(ClusterConnection.class)
                        .resource(connection)
                        .dryRun()
                        .create())
                .isInstanceOf(KubernetesClientException.class)
                .hasMessageContaining("spec.adminSecretRef.namespace");
    }

    @ParameterizedTest
    @ValueSource(strings = {"app\ndb", "app\rdb", "app\r\n"})
    @DisplayName("When a Database name has a line break, the API server should reject it")
    void databaseNameWithLineBreak_isRejected(String name) {
        // given
        var spec = new DatabaseSpec();
        spec.getClusterRef().setName("any-connection");
        spec.setName(name);

        var database = new Database();
        database.setMetadata(
                new ObjectMetaBuilder().withName("line-break-database").build());
        database.setSpec(spec);

        // when / then
        assertThatThrownBy(() -> kubernetesClient
                        .resources(Database.class)
                        .resource(database)
                        .create())
                .isInstanceOf(KubernetesClientException.class)
                .hasMessageContaining("The Database name must not contain a line break");
    }

    @ParameterizedTest
    @ValueSource(strings = {"app\nrole", "app\rrole"})
    @DisplayName("When a Role name has a line break, the API server should reject it")
    void roleNameWithLineBreak_isRejected(String name) {
        // given
        var spec = new RoleSpec();
        spec.getClusterRef().setName("any-connection");
        spec.setName(name);

        var role = new Role();
        role.setMetadata(new ObjectMetaBuilder().withName("line-break-role").build());
        role.setSpec(spec);

        // when / then
        assertThatThrownBy(() ->
                        kubernetesClient.resources(Role.class).resource(role).create())
                .isInstanceOf(KubernetesClientException.class)
                .hasMessageContaining("The Role name must not contain a line break");
    }

    @Test
    @DisplayName("The optional fields with a Java default should declare that value in the CRD and not be nullable")
    void optionalFieldsWithJavaDefault_declareItInTheCrd() {
        // given
        var expectedDefaults = Map.ofEntries(
                Map.entry("Database.reclaimPolicy", "\"Retain\""),
                Map.entry("Schema.reclaimPolicy", "\"Retain\""),
                Map.entry("Extension.reclaimPolicy", "\"Retain\""),
                Map.entry("Extension.createCascade", "false"),
                Map.entry("Extension.dropCascade", "false"),
                Map.entry("Role.passwordEncryption", "\"scram-sha-256\""),
                Map.entry("Role.flags.superuser", "false"),
                Map.entry("Role.flags.createdb", "false"),
                Map.entry("Role.flags.createrole", "false"),
                Map.entry("Role.flags.inherit", "true"),
                Map.entry("Role.flags.replication", "false"),
                Map.entry("Role.flags.bypassrls", "false"),
                Map.entry("Role.flags.connectionLimit", "-1"),
                Map.entry("Role.flags.inRole", "[]"),
                Map.entry("Role.flags.role", "[]"),
                Map.entry("ClusterConnection.parameters", "{}"));

        var crds = kubernetesClient.apiextensions().v1().customResourceDefinitions().list().getItems().stream()
                .filter(crd -> crd.getSpec().getGroup().equals(CRD_GROUP))
                .collect(Collectors.toMap(crd -> crd.getSpec().getNames().getKind(), crd -> crd));

        // when / then
        assertThat(expectedDefaults).allSatisfy((path, expectedDefault) -> {
            var segments = path.split("\\.");
            var property = specProperties(requireNonNull(crds.get(segments[0])));
            JSONSchemaProps schema = requireNonNull(property.get(segments[1]));
            for (var k = 2; k < segments.length; k++) {
                schema = requireNonNull(schema.getProperties().get(segments[k]));
            }

            assertThat(schema.getDefault()).as(path).isNotNull();
            assertThat(requireNonNull(schema.getDefault()).toString()).as(path).isEqualTo(expectedDefault);
            assertThat(schema.getNullable()).as(path).isNotEqualTo(true);
        });

        // The flags object has its own default, so that a Role without flags gets the default flags.
        var flags =
                requireNonNull(specProperties(requireNonNull(crds.get("Role"))).get("flags"));
        assertThat(flags.getDefault()).isNotNull();
        assertThat(requireNonNull(flags.getDefault()).get("inherit").asBoolean())
                .isTrue();
        assertThat(flags.getNullable()).isNotEqualTo(true);
    }

    @Test
    @DisplayName("Every optional spec property of every CRD should have a default or be nullable")
    void optionalSpecProperties_haveDefaultOrAreNullable() {
        // given
        var crds = kubernetesClient.apiextensions().v1().customResourceDefinitions().list().getItems().stream()
                .filter(crd -> crd.getSpec().getGroup().equals(CRD_GROUP))
                .toList();

        // when
        var withoutDefault = new ArrayList<String>();
        for (var crd : crds) {
            var spec = requireNonNull(crd.getSpec()
                    .getVersions()
                    .getFirst()
                    .getSchema()
                    .getOpenAPIV3Schema()
                    .getProperties()
                    .get("spec"));
            collectOptionalWithoutDefault(crd.getSpec().getNames().getKind() + ".spec", spec, withoutDefault);
        }

        // then: an optional property without either one would be null in Java, despite its Java default
        assertThat(withoutDefault).isEmpty();
    }

    @Test
    @DisplayName("When reclaimPolicy of a Database is set to null, the API server should store the default Retain")
    void nullReclaimPolicy_isStoredAsRetain() {
        // given
        var database = given.one().database().withReclaimPolicy(DELETE).returnFirst();

        // when
        // A JSON patch sets the field to null, as a manifest with an empty value does; a merge patch would remove it.
        kubernetesClient
                .resources(Database.class)
                .resource(database)
                .patch(
                        PatchContext.of(PatchType.JSON),
                        "[{\"op\":\"add\",\"path\":\"/spec/reclaimPolicy\",\"value\":null}]");

        // then: the stored object holds the default, not null
        var stored = kubernetesClient
                .genericKubernetesResources(database.getApiVersion(), database.getKind())
                .inNamespace(database.getMetadata().getNamespace())
                .withName(database.getMetadata().getName())
                .get();
        var storedSpec =
                (Map<?, ?>) requireNonNull(stored.getAdditionalProperties().get("spec"));

        assertThat(storedSpec.get("reclaimPolicy")).isEqualTo("Retain");
    }

    private static void collectOptionalWithoutDefault(
            String path, JSONSchemaProps schema, List<String> withoutDefault) {
        var required = schema.getRequired() == null ? List.<String>of() : schema.getRequired();

        schema.getProperties().forEach((name, property) -> {
            var propertyPath = path + "." + name;
            if (!required.contains(name)
                    && property.getDefault() == null
                    && !Objects.equals(property.getNullable(), true)) {
                withoutDefault.add(propertyPath);
            }
            collectOptionalWithoutDefault(propertyPath, property, withoutDefault);
        });

        var items = schema.getItems();
        if (items != null && items.getSchema() != null) {
            collectOptionalWithoutDefault(path + "[]", items.getSchema(), withoutDefault);
        }

        var additionalProperties = schema.getAdditionalProperties();
        if (additionalProperties != null && additionalProperties.getSchema() != null) {
            collectOptionalWithoutDefault(path + "{}", additionalProperties.getSchema(), withoutDefault);
        }
    }

    private static Map<String, JSONSchemaProps> specProperties(CustomResourceDefinition crd) {
        var schema = crd.getSpec().getVersions().getFirst().getSchema().getOpenAPIV3Schema();

        return requireNonNull(schema.getProperties().get("spec")).getProperties();
    }

    private static ClusterConnection clusterConnectionWithAdminSecret(String secretName, @Nullable String namespace) {
        var secretRef = new ResourceRef();
        secretRef.setName(secretName);
        secretRef.setNamespace(namespace);

        var spec = new ClusterConnectionSpec();
        spec.setHost("localhost");
        spec.setPort(5432);
        spec.setAdminSecretRef(secretRef);

        var connection = new ClusterConnection();
        connection.setMetadata(
                new ObjectMetaBuilder().withName("reference-name-check").build());
        connection.setSpec(spec);

        return connection;
    }
}
