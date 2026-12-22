package it.aboutbits.postgresql.helm;

import static it.aboutbits.postgresql._support.testdata.base.TestUtil.awaitAtMost;
import static it.aboutbits.postgresql.core.Constants.CRD_GROUP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.fabric8.kubernetes.api.model.ConfigBuilder;
import io.fabric8.kubernetes.api.model.EnvVar;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.LocalObjectReference;
import io.fabric8.kubernetes.api.model.NodeSelectorRequirement;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.ServiceAccount;
import io.fabric8.kubernetes.api.model.Toleration;
import io.fabric8.kubernetes.api.model.Volume;
import io.fabric8.kubernetes.api.model.VolumeMount;
import io.fabric8.kubernetes.api.model.apiextensions.v1.CustomResourceDefinition;
import io.fabric8.kubernetes.api.model.apiextensions.v1.JSONSchemaProps;
import io.fabric8.kubernetes.api.model.apps.Deployment;
import io.fabric8.kubernetes.api.model.rbac.ClusterRole;
import io.fabric8.kubernetes.api.model.rbac.ClusterRoleBinding;
import io.fabric8.kubernetes.api.model.rbac.Role;
import io.fabric8.kubernetes.api.model.rbac.RoleBinding;
import io.fabric8.kubernetes.api.model.rbac.Subject;
import io.fabric8.kubernetes.api.model.rbac.SubjectBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.dsl.base.PatchContext;
import io.fabric8.kubernetes.client.dsl.base.PatchType;
import io.fabric8.kubernetes.client.utils.Serialization;
import io.javaoperatorsdk.operator.Operator;
import io.quarkiverse.operatorsdk.runtime.RunTimeControllerConfiguration;
import io.quarkiverse.operatorsdk.runtime.RunTimeOperatorConfiguration;
import io.quarkus.test.junit.QuarkusTest;
import io.smallrye.common.process.ProcessBuilder;
import io.smallrye.config.EnvConfigSource;
import io.smallrye.config.SmallRyeConfigBuilder;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

/// See
/// https://github.com/quarkiverse/quarkus-operator-sdk/blob/7.7.4/samples/exposedapp/src/test/java/io/halkyon/HelmDeploymentE2EIT.java
@Slf4j
@QuarkusTest
@NullMarked
class HelmTest {
    private static final String ENV_VAR_KUBECONFIG = "KUBECONFIG";

    /// The Pod and Container list fields that the chart exposes as free-form Helm values.
    private static final List<String> LIST_VALUES =
            List.of("tolerations", "imagePullSecrets", "volumes", "volumeMounts");

    private static final List<String> CRD_NAMES =
            List.of("clusterconnection", "database", "schema", "extension", "role", "grant", "defaultprivilege");

    private static final String RELEASE_NAMESPACE = "postgresql-operator-system";
    /// The arguments of `helm install` and `helm upgrade` for a cluster in which the test-mode operator already applied
    /// the CRDs.
    private static final String[] CRDS_DISABLED = {"--set", "crds.enabled=false"};
    private static final String PASSWORD_FINGERPRINT_ROLE_NAME = "postgresql-operator-password-fingerprint-key";

    private final String chartName;
    /// Dekorate uses this value for the Deployment name and for the container name.
    private final String kubernetesName;
    private final String rootValuesAlias;
    private final String passwordFingerprintSecretName;
    /// Without a cluster, `helm template` checks `kubeVersion` against the Kubernetes version that Helm was built
    /// with. Render for the version of the Dev Services cluster instead.
    private final String kubeVersion;
    private final KubernetesClient kubernetesClient;
    private final Operator operator;

    HelmTest(
            KubernetesClient kubernetesClient,
            Operator operator,
            @ConfigProperty(name = "quarkus.helm.name") String chartName,
            @ConfigProperty(name = "quarkus.kubernetes.name") String kubernetesName,
            @ConfigProperty(name = "quarkus.helm.values-root-alias", defaultValue = "app") String rootValuesAlias,
            @ConfigProperty(name = "postgresql-operator.password-fingerprint.secret-name")
                    String passwordFingerprintSecretName,
            @ConfigProperty(name = "quarkus.kubernetes-client.devservices.api-version") String kubeVersion) {
        this.kubernetesClient = kubernetesClient;
        this.operator = operator;
        this.chartName = chartName;
        this.kubernetesName = kubernetesName;
        this.rootValuesAlias = rootValuesAlias;
        this.passwordFingerprintSecretName = passwordFingerprintSecretName;
        this.kubeVersion = kubeVersion;
    }

    @Test
    @DisplayName("When the Helm chart is installed, the operator deployment should be created")
    void helmInstall_createsDeployment() throws IOException {
        // given
        var chartPath = chartPath();

        var serialization = kubernetesClient.getKubernetesSerialization();

        // 1. Verify files exist and contain expected data
        // ./Chart.yaml
        var chartMetadata = serialization.unmarshal(
                Files.newInputStream(chartPath.resolve("Chart.yaml")), new TypeReference<Map<String, Object>>() {});

        assertThat(chartMetadata.get("name")).isEqualTo(chartName);
        assertThat(chartMetadata.get("kubeVersion")).isEqualTo(">=1.30.0-0");

        // ./values.yaml
        var values = serialization.unmarshal(
                Files.newInputStream(chartPath.resolve("values.yaml")), new TypeReference<Map<String, Object>>() {});

        assertThat(rootValuesAlias).isEqualTo("operator");
        assertThat(values).containsKey(rootValuesAlias).doesNotContainKey("app");

        // Safe: Jackson reads the nested YAML mapping of the chart values as a Map<String, Object>
        @SuppressWarnings("unchecked")
        var operatorValues = (Map<String, Object>) values.get(rootValuesAlias);

        Objects.requireNonNull(operatorValues, "operatorValues should not be null");
        assertThat(operatorValues.get("image")).isNotNull();
        assertThat(operatorValues.get("replicas")).isEqualTo(1);
        assertThat(operatorValues.get("strategy")).isEqualTo(Map.of("type", "Recreate"));
        assertThat(operatorValues.get("affinity")).isEqualTo(Map.of());

        // `crds.enabled` installs and upgrades the CRDs, see `templates/crds.yaml`.
        // It is at the top level, not under the operator values: it is about the chart, not the Deployment.
        assertThat(values.get("crds")).isEqualTo(Map.of("enabled", true));

        // The list values must default to a real empty list.
        // `operator/src/main/helm/values.yaml` provides these defaults.
        for (var listValue : LIST_VALUES) {
            assertThat(operatorValues.get(listValue))
                    .withFailMessage(
                            "%s.%s should default to an empty list, but was %s",
                            rootValuesAlias, listValue, operatorValues.get(listValue))
                    .isEqualTo(List.of());
        }

        assertThat(chartPath.resolve("LICENSE")).exists();
        assertThat(chartPath.resolve("README.md")).exists();
        assertThat(chartPath.resolve("values.schema.json")).exists();

        // ./values.schema.json
        // The type must be declared for every list value, otherwise the generated schema
        // falls back to `string` and `helm install` rejects a list.
        var valuesSchema =
                serialization.unmarshal(Files.newInputStream(chartPath.resolve("values.schema.json")), JsonNode.class);

        assertThat(valuesSchema.at("/properties/app").isMissingNode()).isTrue();
        assertThat(valuesSchema
                        .at("/properties/%s/properties/replicas/description".formatted(rootValuesAlias))
                        .asString())
                .isNotBlank();
        var strategyTypeSchema =
                valuesSchema.at("/properties/%s/properties/strategy/properties/type".formatted(rootValuesAlias));
        assertThat(strategyTypeSchema.path("type").asString()).isEqualTo("string");
        assertThat(strategyTypeSchema.path("pattern").asString()).isEqualTo("^(Recreate|RollingUpdate)$");
        assertThat(strategyTypeSchema.path("description").asString()).isNotBlank();
        for (var objectValue : List.of("affinity", "resources")) {
            var schemaProperty =
                    valuesSchema.at("/properties/%s/properties/%s".formatted(rootValuesAlias, objectValue));

            assertThat(schemaProperty.path("type").asString())
                    .withFailMessage(
                            "%s.%s should be typed as an object in values.schema.json", rootValuesAlias, objectValue)
                    .isEqualTo("object");
            assertThat(schemaProperty.path("description").asString())
                    .withFailMessage(
                            "%s.%s should have a description in values.schema.json", rootValuesAlias, objectValue)
                    .isNotBlank();
        }

        // `nodeSelector` has no default in `values.yaml`, so Helm keeps `nodeSelector: null` overrides
        // instead of deleting them; `anyOf` allows both objects and `null`.
        var nodeSelectorSchema = valuesSchema.at("/properties/%s/properties/nodeSelector".formatted(rootValuesAlias));
        assertThat(nodeSelectorSchema.path("description").asString()).isNotBlank();
        assertThat(nodeSelectorSchema.path("anyOf"))
                .extracting(node -> node.path("type").asString())
                .containsExactlyInAnyOrder("object", "null");
        assertThat(nodeSelectorSchema.path("anyOf"))
                .filteredOn(node -> Objects.equals(node.path("type").asString(), "object"))
                .singleElement()
                .satisfies(objectSchema -> assertThat(objectSchema
                                .path("additionalProperties")
                                .path("type")
                                .asString())
                        .isEqualTo("string"));

        for (var listValue : LIST_VALUES) {
            var schemaProperty = valuesSchema.at("/properties/%s/properties/%s".formatted(rootValuesAlias, listValue));

            assertThat(schemaProperty.path("type").asString())
                    .withFailMessage(
                            "%s.%s should be typed as an array in values.schema.json", rootValuesAlias, listValue)
                    .isEqualTo("array");

            // These values have no `quarkus.helm.values` entry, so the description has to come from the schema.
            assertThat(schemaProperty.path("description").asString())
                    .withFailMessage(
                            "%s.%s should have a description in values.schema.json", rootValuesAlias, listValue)
                    .isNotBlank();
        }

        var crdsEnabledSchemaProperty = valuesSchema.at("/properties/crds/properties/enabled");

        assertThat(crdsEnabledSchemaProperty.path("type").asString()).isEqualTo("boolean");
        assertThat(crdsEnabledSchemaProperty.path("description").asString()).isNotBlank();

        // ./files/crds/
        // Helm installs `crds/` only on the first install and never upgrades it.
        // The Gradle task `helmChart` moves the CRDs to `files/crds/`, and `templates/crds.yaml` installs them.
        assertThat(chartPath.resolve("crds")).doesNotExist();

        for (var crdName : CRD_NAMES) {
            assertThat(chartPath.resolve("files/crds/%s-v1.yml".formatted(crdFullName(crdName))))
                    .exists();
        }

        // ./templates/
        assertThat(chartPath.resolve("templates/crds.yaml")).exists();
        // `operator/src/main/helm/NOTES.txt` replaces the default notes of quarkus-helm, which describe a Maven build.
        assertThat(chartPath.resolve("templates/NOTES.txt"))
                .content()
                .contains("UPGRADING.md")
                .doesNotContain("mvn clean package");
        assertThat(chartPath.resolve("templates/_helpers.tpl")).exists();
        assertThat(chartPath.resolve("templates/clusterrole.yaml")).exists();
        assertThat(chartPath.resolve("templates/deployment.yaml")).exists();
        // The namespaced Role that grants `get` and `create` for the password fingerprint key Secret
        assertThat(chartPath.resolve("templates/role.yaml")).exists();
        assertThat(chartPath.resolve("templates/rolebinding.yaml")).exists();
        assertThat(chartPath.resolve("templates/service.yaml")).exists();
        assertThat(chartPath.resolve("templates/serviceaccount.yaml")).exists();
        // `quarkus.operator-sdk.crd.validate: false`: its ClusterRole has a fixed name that another QOSDK chart also
        // uses.
        assertThat(chartPath.resolve("templates/clusterrolebinding.yaml")).doesNotExist();
        assertThat(chartPath.resolve("templates/validating-clusterrolebinding.yaml"))
                .doesNotExist();
        assertThat(chartPath.resolve("templates/clusterrole.yaml"))
                .content()
                .doesNotContain("josdk-crd-validating-cluster-role");

        // The indent of each expression has to match the depth of its field in the Deployment.
        // A wrong `nindent` produces invalid YAML as soon as a user sets the value.
        assertThat(chartPath.resolve("templates/deployment.yaml"))
                .content()
                .contains("include \"postgresql-operator.validateValues\" .")
                .contains(
                        "type: {{ ((.Values.operator | default dict).strategy | default dict).type | default \"Recreate\" }}")
                .contains("affinity: {{- toYaml (.Values.operator.affinity | default dict) | nindent 8 }}")
                .contains("nodeSelector: {{- toYaml (.Values.operator.nodeSelector | default dict) | nindent 8 }}")
                .contains("tolerations: {{- toYaml (.Values.operator.tolerations | default list) | nindent 8 }}")
                .contains(
                        "imagePullSecrets: {{- toYaml (.Values.operator.imagePullSecrets | default list) | nindent 8 }}")
                .contains(
                        "volumes: {{- toYaml (prepend (.Values.operator.volumes | default list) (dict \"name\" \"tmp\" \"emptyDir\" (dict \"medium\" \"Memory\"))) | nindent 8 }}")
                .contains(
                        "securityContext: {{- toYaml (.Values.operator.podSecurityContext | default dict) | nindent 8 }}")
                .contains(
                        "securityContext: {{- toYaml (.Values.operator.securityContext | default dict) | nindent 12 }}")
                .contains("resources: {{- toYaml (.Values.operator.resources | default dict) | nindent 12 }}")
                .contains(
                        "volumeMounts: {{- toYaml (prepend (.Values.operator.volumeMounts | default list) (dict \"name\" \"tmp\" \"mountPath\" \"/tmp\")) | nindent 12 }}");

        for (var crdName : CRD_NAMES) {
            assertThat(chartPath.resolve("templates/%s-crd-role-binding.yaml".formatted(controllerName(crdName))))
                    .exists();
        }

        // 2. Prepare a temporary KubeConfig for the 'helm' CLI
        // This ensures 'helm' uses the same Kubernetes cluster as the test environment (e.g., provided by DevServices).
        var kubeConfigPath = createTempKubeConfig();

        try {
            // 3. Install the Helm chart using 'helm install'
            var releaseName = "helm-install-test-%s".formatted(System.nanoTime());

            // The test-mode operator already applied the CRDs with the field manager `fabric8-kubernetes-client`.
            // Those CRDs have no Helm ownership metadata, so Helm 3 and Helm 4 refuse to install them as release
            // resources. Helm 4 also applies resources with server-side apply, which conflicts with that field manager
            // on `.spec.versions`.
            // `helmTemplate_rendersCrdsWithKeepPolicy` checks the CRDs of the chart instead.
            try (var release = new HelmRelease(kubeConfigPath, releaseName)) {
                var installResult = release.install(
                        chartArchivePath(),
                        CRDS_DISABLED[0],
                        CRDS_DISABLED[1],
                        "--set",
                        "%s.image=postgresql-operator:test".formatted(rootValuesAlias));

                assertThat(installResult.exitCode())
                        .withFailMessage(
                                "Helm install failed with output:%n%s%n%s",
                                installResult.stdout(), installResult.stderr())
                        .isZero();

                // 4. Verify that the deployment is created in Kubernetes
                awaitAtMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                    var deployment = kubernetesClient
                            .apps()
                            .deployments()
                            .withName(chartName)
                            .get();

                    assertThat(deployment).isNotNull();

                    // Helm sets labels based on the release name
                    assertThat(deployment.getMetadata())
                            .isNotNull()
                            .satisfies(metadata -> assertThat(metadata.getLabels())
                                    .containsAllEntriesOf(Map.of(
                                            "app.kubernetes.io/name",
                                            releaseName,
                                            "app.kubernetes.io/managed-by",
                                            "Helm")));

                    assertThat(deployment.getSpec()).isNotNull().satisfies(spec -> {
                        assertThat(spec.getReplicas()).isEqualTo(1);
                        assertThat(spec.getStrategy()).isNotNull();
                        assertThat(spec.getStrategy().getType()).isEqualTo("Recreate");

                        var podSpec = spec.getTemplate().getSpec();

                        assertThat(podSpec.getNodeSelector()).isEmpty();
                        assertThat(podSpec.getTolerations()).isEmpty();
                        assertThat(podSpec.getImagePullSecrets()).isEmpty();
                        assertThat(podSpec.getVolumes())
                                .extracting(Volume::getName)
                                .containsExactly("tmp");

                        assertThat(podSpec.getContainers()).singleElement().satisfies(container -> {
                            assertThat(container.getName()).isEqualTo(kubernetesName);
                            assertThat(container.getImage()).isEqualTo("postgresql-operator:test");
                            assertThat(container.getVolumeMounts())
                                    .extracting(VolumeMount::getMountPath)
                                    .containsExactly("/tmp");
                            var resources = container.getResources();
                            assertThat(resources.getLimits())
                                    .containsExactlyInAnyOrderEntriesOf(Map.of("memory", Quantity.parse("512Mi")));
                            assertThat(resources.getRequests())
                                    .containsExactlyInAnyOrderEntriesOf(Map.of(
                                            "cpu", Quantity.parse("50m"),
                                            "memory", Quantity.parse("300Mi")));
                        });
                    });

                    var selector = deployment.getSpec().getSelector();

                    var pods = kubernetesClient
                            .pods()
                            .withLabelSelector(selector)
                            .list()
                            .getItems();

                    assertThat(pods).isNotEmpty();
                });
            }
        } finally {
            Files.deleteIfExists(kubeConfigPath);
        }
    }

    @Test
    @DisplayName("When a release without CRDs is upgraded, the chart should adopt, upgrade and keep the existing CRDs")
    void helmUpgrade_adoptsAndUpgradesExistingCrds() throws Exception {
        // given: the test-mode operator applied the CRDs without Helm ownership metadata, as an install of 0.9.x has
        // them. Remove one field from a live CRD, as the CRD of an older version lacks it.
        var crdName = crdFullName("extension");
        var crdResource = kubernetesClient
                .apiextensions()
                .v1()
                .customResourceDefinitions()
                .withName(crdName);

        var kubeConfigPath = createTempKubeConfig();

        // The other tests share the CRDs: restore each of them, also when the adoption failed or `helm uninstall`
        // deleted them. An error of this cleanup is added to a failure of the test as suppressed.
        try (AutoCloseable _ = () -> restoreCrdsAndDelete(kubeConfigPath)) {
            crdResource.patch(
                    PatchContext.of(PatchType.JSON),
                    "[{\"op\":\"remove\",\"path\":\"/spec/versions/0/schema/openAPIV3Schema/properties/spec/properties/dropCascade\"}]");

            assertThat(specProperties(crdResource.get())).doesNotContainKey("dropCascade");

            var releaseName = "helm-crd-adoption-test-%s".formatted(System.nanoTime());
            var image = "%s.image=postgresql-operator:test".formatted(rootValuesAlias);

            try (var release = new HelmRelease(kubeConfigPath, releaseName)) {
                // and: a release without CRD resources, as a release of 0.9.x has its CRDs in `crds/` only
                var installResult =
                        release.install(chartArchivePath(), CRDS_DISABLED[0], CRDS_DISABLED[1], "--set", image);

                assertThat(installResult.exitCode())
                        .withFailMessage(
                                "Helm install failed with output:%n%s%n%s",
                                installResult.stdout(), installResult.stderr())
                        .isZero();

                // when: the upgrade to a chart that installs the CRDs, as documented in UPGRADING.md
                var upgradeArgs = new ArrayList<>(List.of(
                        "upgrade",
                        releaseName,
                        chartArchivePath().toAbsolutePath().toString(),
                        "--set",
                        image));
                if (helmSupportsTakeOwnership()) {
                    upgradeArgs.add("--take-ownership");
                } else {
                    // Before Helm 3.17, UPGRADING.md labels and annotates the CRDs instead.
                    // Helm uses `default` when the kubeconfig names no namespace
                    var clientNamespace = kubernetesClient.getNamespace();
                    var releaseNamespace =
                            clientNamespace == null || clientNamespace.isBlank() ? "default" : clientNamespace;
                    for (var name : CRD_NAMES) {
                        kubernetesClient
                                .apiextensions()
                                .v1()
                                .customResourceDefinitions()
                                .withName(crdFullName(name))
                                .edit(crd -> {
                                    crd.getMetadata().getLabels().put("app.kubernetes.io/managed-by", "Helm");
                                    crd.getMetadata().getAnnotations().put("meta.helm.sh/release-name", releaseName);
                                    crd.getMetadata()
                                            .getAnnotations()
                                            .put("meta.helm.sh/release-namespace", releaseNamespace);
                                    return crd;
                                });
                    }
                }
                // Helm 4 applies with server-side apply, which conflicts with the field manager of the test-mode
                // operator.
                if (isHelm4()) {
                    upgradeArgs.add("--force-conflicts");
                }
                var upgradeResult = runHelm(kubeConfigPath, upgradeArgs.toArray(String[]::new));

                // then
                assertThat(upgradeResult.exitCode())
                        .withFailMessage(
                                "Helm upgrade failed with output:%n%s%n%s",
                                upgradeResult.stdout(), upgradeResult.stderr())
                        .isZero();

                var crd = crdResource.get();

                assertThat(specProperties(crd)).containsKey("dropCascade");
                assertThat(crd.getMetadata().getLabels()).containsEntry("app.kubernetes.io/managed-by", "Helm");
                assertThat(crd.getMetadata().getAnnotations())
                        .containsEntry("meta.helm.sh/release-name", releaseName)
                        .containsEntry("helm.sh/resource-policy", "keep")
                        .containsEntry("argocd.argoproj.io/sync-options", "Prune=false")
                        .containsEntry("argocd.argoproj.io/compare-options", "IgnoreExtraneous");
            }

            // `HelmRelease.close` ran `helm uninstall`, and `keep` kept every CRD.
            for (var name : CRD_NAMES) {
                assertThat(kubernetesClient
                                .apiextensions()
                                .v1()
                                .customResourceDefinitions()
                                .withName(crdFullName(name))
                                .get())
                        .withFailMessage("helm uninstall deleted the CRD %s", crdFullName(name))
                        .isNotNull();
            }
        }
    }

    /// Restores every CRD from its generated file and deletes the temporary kubeconfig. One failed step does not stop
    /// the others; all errors are thrown together at the end.
    private void restoreCrdsAndDelete(Path kubeConfigPath) {
        var errors = new ArrayList<Exception>();
        for (var name : CRD_NAMES) {
            try {
                restoreCrd(crdFullName(name));
            } catch (IOException | RuntimeException e) {
                errors.add(e);
            }
        }
        try {
            Files.deleteIfExists(kubeConfigPath);
        } catch (IOException | RuntimeException e) {
            errors.add(e);
        }
        if (!errors.isEmpty()) {
            var error = new IllegalStateException("The cleanup failed %d times".formatted(errors.size()));
            errors.forEach(error::addSuppressed);
            throw error;
        }
    }

    /// Applies the generated CRD again with a forced server-side apply, under the default field manager `fabric8`.
    /// The test-mode operator wrote the CRD with an update instead, under `fabric8-kubernetes-client`.
    private void restoreCrd(String crdName) throws IOException {
        try (var crdFile = Files.newInputStream(Paths.get("build", "kubernetes", "%s-v1.yml".formatted(crdName)))) {
            var crd = kubernetesClient
                    .apiextensions()
                    .v1()
                    .customResourceDefinitions()
                    .load(crdFile)
                    .item();

            kubernetesClient.resource(crd).forceConflicts().serverSideApply();
        }
    }

    /// The properties of `spec` in the schema of the first version of a CRD.
    private static Map<String, JSONSchemaProps> specProperties(CustomResourceDefinition crd) {
        var specSchema = crd.getSpec()
                .getVersions()
                .getFirst()
                .getSchema()
                .getOpenAPIV3Schema()
                .getProperties()
                .get("spec");

        return Objects.requireNonNull(specSchema, "the CRD schema has no spec property")
                .getProperties();
    }

    @Test
    @DisplayName("When upgrading a RollingUpdate release to Recreate, the deployment should switch strategy")
    void helmUpgrade_fromRollingUpdateToRecreate_switchesStrategy() throws IOException {
        var kubeConfigPath = createTempKubeConfig();

        try {
            var helm4 = isHelm4();
            if (helm4) {
                verifyUpgradeFromRollingUpdateToRecreate(
                        kubeConfigPath, true, UpgradeApplyMode.SERVER_SIDE_WITH_MERGE_PATCH);
                verifyUpgradeFromRollingUpdateToRecreate(
                        kubeConfigPath, true, UpgradeApplyMode.SERVER_SIDE_TO_CLIENT_SIDE);
            }
            verifyUpgradeFromRollingUpdateToRecreate(kubeConfigPath, helm4, UpgradeApplyMode.CLIENT_SIDE);
        } finally {
            Files.deleteIfExists(kubeConfigPath);
        }
    }

    private void verifyUpgradeFromRollingUpdateToRecreate(
            Path kubeConfigPath, boolean helm4, UpgradeApplyMode applyMode) {
        // given
        // The test-mode operator already applied the CRDs, see `helmInstall_createsDeployment`.
        // Each `helm upgrade` resets the values to the chart defaults, so it disables the CRDs again.
        var chartPath = chartArchivePath();
        var releaseName = "helm-upgrade-test-%s".formatted(System.nanoTime());
        var installArgs = new ArrayList<>(List.of(
                CRDS_DISABLED[0],
                CRDS_DISABLED[1],
                "--set",
                "%s.image=postgresql-operator:test".formatted(rootValuesAlias),
                "--set",
                "%s.strategy.type=RollingUpdate".formatted(rootValuesAlias)));
        if (helm4 && applyMode == UpgradeApplyMode.CLIENT_SIDE) {
            installArgs.add("--server-side=false");
        }

        try (var release = new HelmRelease(kubeConfigPath, releaseName)) {
            var installResult = release.install(chartPath, installArgs.toArray(String[]::new));

            assertThat(installResult.exitCode())
                    .withFailMessage(
                            "Helm install failed with output:%n%s%n%s", installResult.stdout(), installResult.stderr())
                    .isZero();

            awaitAtMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                var deployment = kubernetesClient
                        .apps()
                        .deployments()
                        .withName(kubernetesName)
                        .get();

                assertThat(deployment).isNotNull();
                assertThat(deployment.getSpec().getStrategy()).isNotNull();
                assertThat(deployment.getSpec().getStrategy().getType()).isEqualTo("RollingUpdate");
                // Kubernetes defaults maxSurge/maxUnavailable when type is RollingUpdate.
                assertThat(deployment.getSpec().getStrategy().getRollingUpdate())
                        .isNotNull();
            });

            // when
            var upgradeArgs = new ArrayList<>(List.of(
                    "upgrade",
                    releaseName,
                    chartPath.toAbsolutePath().toString(),
                    CRDS_DISABLED[0],
                    CRDS_DISABLED[1],
                    "--set",
                    "%s.image=postgresql-operator:test".formatted(rootValuesAlias)));
            if (applyMode == UpgradeApplyMode.SERVER_SIDE_TO_CLIENT_SIDE) {
                upgradeArgs.add("--server-side=false");
            }
            var upgradeResult = runHelm(kubeConfigPath, upgradeArgs.toArray(String[]::new));

            // then
            if (applyMode == UpgradeApplyMode.SERVER_SIDE_WITH_MERGE_PATCH) {
                // Server-Side Apply keeps Kubernetes's unowned rollingUpdate default on the live Deployment.
                assertThat(upgradeResult.exitCode()).isNotZero();
                assertThat(upgradeResult.stderr())
                        .contains("spec.strategy.rollingUpdate")
                        .contains("Forbidden");

                // Apply the merge patch documented in UPGRADING.md and retry the Server-Side Apply upgrade.
                kubernetesClient
                        .apps()
                        .deployments()
                        .withName(kubernetesName)
                        .patch(
                                PatchContext.of(PatchType.JSON_MERGE),
                                "{\"spec\":{\"strategy\":{\"type\":\"Recreate\",\"rollingUpdate\":null}}}");

                var retryResult = runHelm(
                        kubeConfigPath,
                        "upgrade",
                        releaseName,
                        chartPath.toAbsolutePath().toString(),
                        CRDS_DISABLED[0],
                        CRDS_DISABLED[1],
                        "--set",
                        "%s.image=postgresql-operator:test".formatted(rootValuesAlias));

                assertThat(retryResult.exitCode())
                        .withFailMessage(
                                "Helm upgrade failed after clearing rollingUpdate:%n%s%n%s",
                                retryResult.stdout(), retryResult.stderr())
                        .isZero();
            } else {
                assertThat(upgradeResult.exitCode())
                        .withFailMessage(
                                "Client-side Helm upgrade failed with output:%n%s%n%s",
                                upgradeResult.stdout(), upgradeResult.stderr())
                        .isZero();
            }

            var updatedDeployment = kubernetesClient
                    .apps()
                    .deployments()
                    .withName(kubernetesName)
                    .get();

            assertThat(updatedDeployment).isNotNull();
            assertThat(updatedDeployment.getSpec().getStrategy()).isNotNull();
            assertThat(updatedDeployment.getSpec().getStrategy().getType()).isEqualTo("Recreate");
            assertThat(updatedDeployment.getSpec().getStrategy().getRollingUpdate())
                    .isNull();
        }
    }

    @Test
    @DisplayName(
            "When the chart is rendered, it should contain each CRD with the Helm keep policy and no Argo CD prune")
    void helmTemplate_rendersCrdsWithKeepPolicy() {
        // when
        var crds = itemsOf(render("crds-render-test"), CustomResourceDefinition.class);

        // then
        assertThat(crds)
                .extracting(crd -> crd.getMetadata().getName())
                .containsExactlyInAnyOrderElementsOf(
                        CRD_NAMES.stream().map(HelmTest::crdFullName).toList());

        // Without `keep`, `helm uninstall` deletes the CRDs and with them each custom resource.
        // Without `Prune=false`, an Argo CD sync deletes them when `crds.enabled` changes to `false`, and without
        // `IgnoreExtraneous`, the Application then stays OutOfSync.
        assertThat(crds)
                .allSatisfy(crd -> assertThat(crd.getMetadata().getAnnotations())
                        .containsEntry("helm.sh/resource-policy", "keep")
                        .containsEntry("argocd.argoproj.io/sync-options", "Prune=false")
                        .containsEntry("argocd.argoproj.io/compare-options", "IgnoreExtraneous"));
    }

    @Test
    @DisplayName("When the chart is rendered with crds.enabled false, it should contain no CRD")
    void helmTemplate_withCrdsDisabled_rendersNoCrds() {
        // when
        var crds = itemsOf(render("crds-disabled-render-test", CRDS_DISABLED), CustomResourceDefinition.class);

        // then
        assertThat(crds).isEmpty();
    }

    @Test
    @DisplayName("When the chart is rendered without crds.enabled, it should contain each CRD")
    void helmTemplate_withoutCrdsValue_rendersCrds() {
        // when
        // A user value can remove `crds`, such as `--set crds=null`. The chart then installs the CRDs by default.
        var crds =
                itemsOf(render("crds-value-missing-render-test", "--set", "crds=null"), CustomResourceDefinition.class);

        // then
        assertThat(crds)
                .extracting(crd -> crd.getMetadata().getName())
                .containsExactlyInAnyOrderElementsOf(
                        CRD_NAMES.stream().map(HelmTest::crdFullName).toList());
    }

    @Test
    @DisplayName(
            "When the chart is installed with the default values, the notes should show the next steps and no warning")
    void helmInstall_rendersNotesWithoutWarnings() {
        // when
        var notes = renderNotes("notes-default-test");

        // then
        assertThat(notes)
                .contains("kubectl rollout status deployment/postgresql-operator")
                .contains("kubectl get clusterconnections.postgresql.aboutbits.it --all-namespaces")
                .contains("kubectl get postgresql-operator --all-namespaces")
                .contains("kubectl logs deployment/postgresql-operator --namespace")
                .contains("UPGRADING.md")
                .doesNotContain("WARNING");
    }

    @Test
    @DisplayName("When operator.replicas is above 1, the notes should warn about the replicas only")
    void helmInstall_rendersNotesWithReplicasWarning() {
        // when
        // The operator has no leader election: more than one pod reconciles the same resources at the same time.
        var notes = renderNotes("notes-replicas-test", "--set", "operator.replicas=2");

        // then
        assertThat(notes)
                .contains("WARNING: operator.replicas is 2.")
                .doesNotContain("WARNING: operator.strategy.type");
    }

    @Test
    @DisplayName("When operator.strategy.type is RollingUpdate, the notes should warn about the strategy only")
    void helmInstall_rendersNotesWithStrategyWarning() {
        // when
        // During a rolling update, the old and the new pod reconcile the same resources at the same time.
        var notes = renderNotes("notes-strategy-test", "--set", "operator.strategy.type=RollingUpdate");

        // then
        assertThat(notes)
                .contains("WARNING: operator.strategy.type is RollingUpdate.")
                .doesNotContain("WARNING: operator.replicas");
    }

    @Test
    @DisplayName("When operator.replicas is above 1 and the strategy is RollingUpdate, the notes should warn twice")
    void helmInstall_rendersNotesWithBothWarnings() {
        // when
        var notes = renderNotes(
                "notes-both-warnings-test",
                "--set",
                "operator.replicas=2",
                "--set",
                "operator.strategy.type=RollingUpdate");

        // then
        assertThat(notes)
                .contains("WARNING: operator.replicas is 2.")
                .contains("WARNING: operator.strategy.type is RollingUpdate.");
    }

    @Test
    @DisplayName("When operator.strategy.type is overridden, the deployment should render the configured strategy")
    void helmTemplate_rendersStrategyOverride() throws IOException {
        // given / when
        var deployment = renderDeploymentWithValues("strategy-override-test", """
                operator:
                  strategy:
                    type: RollingUpdate
                """);

        // then
        assertThat(deployment.getSpec().getStrategy()).isNotNull();
        assertThat(deployment.getSpec().getStrategy().getType()).isEqualTo("RollingUpdate");
    }

    @ParameterizedTest
    @ValueSource(strings = {"""
        operator:
          strategy: null
        """, """
        operator:
          strategy:
            type: null
        """})
    @DisplayName("When operator.strategy or its type is null, the deployment should fall back to Recreate")
    void helmTemplate_fallsBackToRecreateWhenStrategyIsNull(String valuesYaml) throws IOException {
        // given / when
        var deployment = renderDeploymentWithValues("strategy-null-test", valuesYaml);

        // then
        assertThat(deployment.getSpec().getStrategy()).isNotNull();
        assertThat(deployment.getSpec().getStrategy().getType()).isEqualTo("Recreate");
    }

    @Test
    @DisplayName("When operator.strategy.type is invalid, helm template should reject it")
    void helmTemplate_rejectsInvalidStrategyType() throws IOException {
        // given / when
        var result = runHelmTemplateWithValues("strategy-invalid-test", """
                operator:
                  strategy:
                    type: Invalid
                """);

        // then
        assertThat(result.exitCode()).isNotZero();
        assertThat(result.stderr()).containsAnyOf("/operator/strategy/type", "operator.strategy.type");
    }

    @ParameterizedTest
    @ValueSource(strings = {"""
        app:
          replicas: 1
        """, """
        app: {}
        """, """
        # `helm upgrade --reuse-values` from 0.9.x: the 1.0.0 defaults under `operator` are gone.
        app:
          replicas: 1
        operator: null
        """})
    @DisplayName("When legacy top-level app values are set, helm template should fail with an upgrade hint")
    void helmTemplate_rejectsLegacyAppValues(String valuesYaml) throws IOException {
        // given / when
        var result = runHelmTemplateWithValues("legacy-app-test", valuesYaml);

        // then
        assertThat(result.exitCode()).isNotZero();
        assertThat(result.stderr())
                .contains("Helm values under 'app' moved to 'operator' in 1.0.0")
                .contains("UPGRADING.md");
    }

    @ParameterizedTest
    @ValueSource(strings = {"""
        operator:
          volumes:
            - name: tmp
              emptyDir: {}
        """, """
        operator:
          volumes:
            - name: scratch
              emptyDir: {}
          volumeMounts:
            - name: scratch
              mountPath: /tmp
        """, """
        operator:
          volumes:
            - name: scratch
              emptyDir: {}
          volumeMounts:
            - name: scratch
              mountPath: /tmp/
        """})
    @DisplayName("When a user volume is named tmp or a user mount uses /tmp, helm template should fail with a hint")
    void helmTemplate_rejectsOwnTmpVolumeOrMount(String valuesYaml) throws IOException {
        // given / when
        var result = runHelmTemplateWithValues("own-tmp-test", valuesYaml);

        // then
        assertThat(result.exitCode()).isNotZero();
        assertThat(result.stderr()).contains("the chart adds its own 'tmp'").contains("UPGRADING.md");
    }

    @Test
    @DisplayName("When a user mount reuses the tmp volume on another path, helm template should succeed")
    void helmTemplate_allowsOwnMountOfTmpVolumeOnAnotherPath() throws IOException {
        // given / when
        // A mount name refers to a volume, and one volume can be mounted on more than one path.
        var result = runHelmTemplateWithValues("tmp-second-mount-test", """
                operator:
                  volumeMounts:
                    - name: tmp
                      mountPath: /scratch
                """);

        // then
        assertThat(result.exitCode()).isZero();
    }

    @Test
    @DisplayName("When legacy top-level app is explicitly set to null, helm template should succeed")
    void helmTemplate_allowsNullLegacyAppValue() throws IOException {
        // given / when
        var deployment = renderDeploymentWithValues("legacy-app-null-test", """
                app: null
                """);

        // then
        assertThat(deployment.getMetadata().getLabels().get("app.kubernetes.io/name"))
                .isEqualTo("legacy-app-null-test");
        assertThat(deployment.getSpec().getStrategy().getType()).isEqualTo("Recreate");
    }

    @Test
    @DisplayName("When the target Kubernetes version is below 1.30, helm template should reject the chart")
    void helmTemplate_rejectsUnsupportedKubeVersion() {
        // given / when
        var result = runHelmTemplate("kube-version-test", "--kube-version", "1.29.0");

        // then
        assertThat(result.exitCode()).isNotZero();
        assertThat(result.stderr()).contains(">=1.30.0-0");
    }

    @Test
    @DisplayName(
            "When the chart is rendered with affinity, nodeSelector, and tolerations, the deployment should include them")
    void helmTemplate_rendersPodScheduling() throws IOException {
        // given / when
        var deployment = renderDeploymentWithValues("scheduling-render-test", """
                operator:
                  affinity:
                    nodeAffinity:
                      requiredDuringSchedulingIgnoredDuringExecution:
                        nodeSelectorTerms:
                          - matchExpressions:
                              - key: topology.kubernetes.io/zone
                                operator: In
                                values:
                                  - eu-central-1a
                  nodeSelector:
                    disktype: ssd
                    workload: operators
                  tolerations:
                    - key: dedicated
                      operator: Equal
                      value: operators
                      effect: NoSchedule
                    - key: node.kubernetes.io/unreachable
                      operator: Exists
                      effect: NoExecute
                      tolerationSeconds: 300
                """);

        // then
        var podSpec = deployment.getSpec().getTemplate().getSpec();

        assertThat(podSpec.getAffinity()).isNotNull().satisfies(affinity -> {
            assertThat(affinity.getNodeAffinity()).isNotNull();
            var terms = affinity.getNodeAffinity()
                    .getRequiredDuringSchedulingIgnoredDuringExecution()
                    .getNodeSelectorTerms();
            assertThat(terms)
                    .singleElement()
                    .satisfies(term -> assertThat(term.getMatchExpressions())
                            .singleElement()
                            .satisfies((NodeSelectorRequirement requirement) -> {
                                assertThat(requirement.getKey()).isEqualTo("topology.kubernetes.io/zone");
                                assertThat(requirement.getOperator()).isEqualTo("In");
                                assertThat(requirement.getValues()).containsExactly("eu-central-1a");
                            }));
        });

        assertThat(podSpec.getNodeSelector())
                .containsExactlyInAnyOrderEntriesOf(Map.of("disktype", "ssd", "workload", "operators"));

        assertThat(podSpec.getTolerations())
                .hasSize(2)
                .satisfiesExactly(
                        (Toleration first) -> {
                            assertThat(first.getKey()).isEqualTo("dedicated");
                            assertThat(first.getOperator()).isEqualTo("Equal");
                            assertThat(first.getValue()).isEqualTo("operators");
                            assertThat(first.getEffect()).isEqualTo("NoSchedule");
                            assertThat(first.getTolerationSeconds()).isNull();
                        },
                        (Toleration second) -> {
                            assertThat(second.getKey()).isEqualTo("node.kubernetes.io/unreachable");
                            assertThat(second.getOperator()).isEqualTo("Exists");
                            assertThat(second.getEffect()).isEqualTo("NoExecute");
                            assertThat(second.getTolerationSeconds()).isEqualTo(300L);
                        });
    }

    @Test
    @DisplayName(
            "When affinity, nodeSelector, and tolerations are set to null, the deployment should render empty scheduling fields")
    void helmTemplate_clearsPodSchedulingWhenNull() throws IOException {
        // given / when
        var deployment = renderDeploymentWithValues("scheduling-null-render-test", """
                operator:
                  affinity: null
                  nodeSelector: null
                  tolerations: null
                """);

        // then
        var podSpec = deployment.getSpec().getTemplate().getSpec();

        assertThat(podSpec.getAffinity())
                .satisfiesAnyOf(affinity -> assertThat(affinity).isNull(), affinity -> {
                    assertThat(affinity.getNodeAffinity()).isNull();
                    assertThat(affinity.getPodAffinity()).isNull();
                    assertThat(affinity.getPodAntiAffinity()).isNull();
                });
        assertThat(podSpec.getNodeSelector()).isEmpty();
        assertThat(podSpec.getTolerations()).isEmpty();
    }

    @Test
    @DisplayName("When nodeSelector contains a non-string value, helm template should reject it")
    void helmTemplate_rejectsNonStringNodeSelectorValue() throws IOException {
        // given / when
        var result = runHelmTemplateWithValues("node-selector-invalid-test", """
                operator:
                  nodeSelector:
                    rack: 42
                """);

        // then
        assertThat(result.exitCode()).isNotZero();
        assertThat(result.stderr()).containsAnyOf("/operator/nodeSelector/rack", "operator.nodeSelector.rack");
    }

    @Test
    @DisplayName("When the chart is rendered with volumes, the deployment should mount them")
    void helmTemplate_rendersVolumes() throws IOException {
        // given / when
        var deployment = renderDeploymentWithValues("volumes-render-test", """
                operator:
                  image: postgresql-operator:test
                  imagePullSecrets:
                    - name: my-registry-secret
                  volumes:
                    - name: db-credentials
                      secret:
                        secretName: db-credentials-secret
                    - name: aws-secrets
                      csi:
                        driver: secrets-store.csi.k8s.io
                        readOnly: true
                        volumeAttributes:
                          secretProviderClass: db-credentials
                  volumeMounts:
                    - name: db-credentials
                      mountPath: /mnt/secrets
                      readOnly: true
                    - name: aws-secrets
                      mountPath: /mnt/aws
                      readOnly: true
                """);

        // then
        // The baseline `kubernetes.yml` must name the Deployment `quarkus.kubernetes.name`.
        // Dekorate keeps a different name as a second Deployment.
        assertThat(deployment.getMetadata().getName()).isEqualTo(kubernetesName);

        var podSpec = deployment.getSpec().getTemplate().getSpec();

        assertThat(podSpec.getVolumes())
                .extracting(Volume::getName)
                .containsExactly("tmp", "db-credentials", "aws-secrets");

        // A Secrets Store CSI volume is the case that `adminSecretFileRef` was added for.
        assertThat(podSpec.getVolumes())
                .filteredOn(volume -> Objects.equals(volume.getName(), "aws-secrets"))
                .singleElement()
                .satisfies(volume -> assertThat(volume.getCsi()).isNotNull().satisfies(csi -> {
                    assertThat(csi.getDriver()).isEqualTo("secrets-store.csi.k8s.io");
                    assertThat(csi.getVolumeAttributes()).containsEntry("secretProviderClass", "db-credentials");
                }));

        assertThat(podSpec.getImagePullSecrets())
                .extracting(LocalObjectReference::getName)
                .containsExactly("my-registry-secret");

        assertThat(podSpec.getContainers()).singleElement().satisfies(container -> {
            assertThat(container.getName()).isEqualTo(kubernetesName);
            assertThat(container.getImage()).isEqualTo("postgresql-operator:test");
            assertThat(container.getVolumeMounts())
                    .extracting(VolumeMount::getMountPath)
                    .containsExactly("/tmp", "/mnt/secrets", "/mnt/aws");
        });
    }

    @Test
    @DisplayName(
            "When the chart is rendered with the default values, the Pod should meet the restricted Pod Security Standard")
    void helmTemplate_rendersRestrictedSecurityContext() throws IOException {
        // given / when
        var deployment = renderDeploymentWithValues("security-context-default-test", "{}");

        // then
        var podSpec = deployment.getSpec().getTemplate().getSpec();

        assertThat(podSpec.getSecurityContext()).isNotNull().satisfies(podSecurityContext -> {
            assertThat(podSecurityContext.getRunAsNonRoot()).isTrue();
            assertThat(podSecurityContext.getSeccompProfile().getType()).isEqualTo("RuntimeDefault");
        });

        assertThat(podSpec.getContainers()).singleElement().satisfies(container -> {
            var securityContext = container.getSecurityContext();

            assertThat(securityContext.getAllowPrivilegeEscalation()).isFalse();
            assertThat(securityContext.getReadOnlyRootFilesystem()).isTrue();
            assertThat(securityContext.getCapabilities().getDrop()).containsExactly("ALL");
            // The read-only root file system needs a writable `/tmp` for the JVM and Vert.x.
            assertThat(container.getVolumeMounts()).singleElement().satisfies(mount -> {
                assertThat(mount.getName()).isEqualTo("tmp");
                assertThat(mount.getMountPath()).isEqualTo("/tmp");
            });
        });

        assertThat(podSpec.getVolumes()).singleElement().satisfies(volume -> {
            assertThat(volume.getName()).isEqualTo("tmp");
            // A tmpfs, so nothing of the operator reaches the disk of the node.
            assertThat(volume.getEmptyDir().getMedium()).isEqualTo("Memory");
        });
    }

    @Test
    @DisplayName("The plain manifest should meet the restricted Pod Security Standard with a tmpfs on /tmp")
    void plainManifest_rendersRestrictedSecurityContext() throws IOException {
        // given: the Deployment of the generated plain manifest, which the Helm chart does not use
        Deployment deployment;
        try (var manifest = Files.newInputStream(Paths.get("build", "kubernetes", "kubernetes.yml"))) {
            deployment = kubernetesClient.load(manifest).items().stream()
                    .filter(Deployment.class::isInstance)
                    .map(Deployment.class::cast)
                    .findFirst()
                    .orElseThrow();
        }

        // when
        var podSpec = deployment.getSpec().getTemplate().getSpec();

        // then
        assertThat(podSpec.getSecurityContext().getRunAsNonRoot()).isTrue();

        assertThat(podSpec.getContainers()).singleElement().satisfies(container -> {
            var securityContext = container.getSecurityContext();

            assertThat(securityContext.getAllowPrivilegeEscalation()).isFalse();
            assertThat(securityContext.getReadOnlyRootFilesystem()).isTrue();
            assertThat(securityContext.getSeccompProfile().getType()).isEqualTo("RuntimeDefault");
            assertThat(securityContext.getCapabilities().getDrop()).containsExactly("ALL");
            assertThat(container.getVolumeMounts())
                    .filteredOn(mount -> Objects.equals(mount.getName(), "tmp"))
                    .singleElement()
                    .satisfies(mount -> assertThat(mount.getMountPath()).isEqualTo("/tmp"));
        });

        assertThat(podSpec.getVolumes())
                .filteredOn(volume -> Objects.equals(volume.getName(), "tmp"))
                .singleElement()
                .satisfies(
                        volume -> assertThat(volume.getEmptyDir().getMedium()).isEqualTo("Memory"));
    }

    @Test
    @DisplayName("When the security contexts are set as values, the deployment should use them")
    void helmTemplate_rendersSecurityContextOverride() throws IOException {
        // given / when
        var deployment = renderDeploymentWithValues("security-context-override-test", """
                operator:
                  podSecurityContext:
                    runAsNonRoot: true
                    fsGroup: 2000
                  securityContext:
                    readOnlyRootFilesystem: false
                """);

        // then
        var podSpec = deployment.getSpec().getTemplate().getSpec();

        assertThat(podSpec.getSecurityContext().getFsGroup()).isEqualTo(2000L);
        assertThat(podSpec.getContainers())
                .singleElement()
                .satisfies(
                        container -> assertThat(container.getSecurityContext().getReadOnlyRootFilesystem())
                                .isFalse());
    }

    @Test
    @DisplayName("When the chart is rendered with custom resources, the deployment should include them")
    void helmTemplate_rendersCustomResources() throws IOException {
        // given / when: add a CPU limit (not in defaults) and override defaults
        var deployment = renderDeploymentWithValues("resources-custom-render-test", """
                operator:
                  resources:
                    limits:
                      cpu: 1
                      memory: 1Gi
                    requests:
                      cpu: 250m
                """);

        // then
        assertThat(deployment.getSpec().getTemplate().getSpec().getContainers())
                .singleElement()
                .satisfies(container -> {
                    var resources = container.getResources();
                    assertThat(resources.getLimits())
                            .containsExactlyInAnyOrderEntriesOf(Map.of(
                                    "cpu", Quantity.parse("1"),
                                    "memory", Quantity.parse("1Gi")));
                    assertThat(resources.getRequests())
                            .containsExactlyInAnyOrderEntriesOf(Map.of(
                                    "cpu", Quantity.parse("250m"),
                                    "memory", Quantity.parse("300Mi")));
                });
    }

    @Test
    @DisplayName("When limits are set to null, the deployment should omit limits while keeping default requests")
    void helmTemplate_removesLimitsWhenNull() throws IOException {
        // given / when
        var deployment = renderDeploymentWithValues("resources-no-limits-render-test", """
                operator:
                  resources:
                    limits: null
                """);

        // then
        assertThat(deployment.getSpec().getTemplate().getSpec().getContainers())
                .singleElement()
                .satisfies(container -> {
                    var resources = container.getResources();
                    assertThat(resources.getLimits()).isEmpty();
                    assertThat(resources.getRequests())
                            .containsExactlyInAnyOrderEntriesOf(Map.of(
                                    "cpu", Quantity.parse("50m"),
                                    "memory", Quantity.parse("300Mi")));
                });
    }

    @Test
    @DisplayName("When resources are set to null, the deployment should clear requests and limits")
    void helmTemplate_clearsResourcesWhenNull() throws IOException {
        // given / when
        var deployment = renderDeploymentWithValues("resources-empty-render-test", """
                operator:
                  resources: null
                """);

        // then
        assertThat(deployment.getSpec().getTemplate().getSpec().getContainers())
                .singleElement()
                .satisfies(container -> {
                    var resources = container.getResources();
                    assertThat(resources.getLimits()).isEmpty();
                    assertThat(resources.getRequests()).isEmpty();
                });
    }

    @Test
    @DisplayName(
            "When the chart is rendered with the default values, every controller role should be bound cluster-wide")
    void helmTemplate_bindsControllerRolesClusterWide() {
        // when
        var items = render("rbac-default-render-test", "--namespace", RELEASE_NAMESPACE);

        // then
        var operator = operatorSubject(items);
        var clusterRoles = itemsOf(items, ClusterRole.class);
        var bindings = itemsOf(items, ClusterRoleBinding.class);

        assertThat(clusterRoles)
                .extracting(role -> role.getMetadata().getName())
                .containsExactlyInAnyOrderElementsOf(CRD_NAMES.stream()
                        .map(crdName -> "%s-cluster-role".formatted(controllerName(crdName)))
                        .toList());

        assertThat(clusterRoles)
                .filteredOn(role -> Objects.equals(
                        role.getMetadata().getName(), "postgresqlclusterconnectionreconciler-cluster-role"))
                .singleElement()
                .satisfies(role -> assertThat(role.getRules())
                        .filteredOn(rule -> rule.getResources().contains("secrets"))
                        .singleElement()
                        .satisfies(rule -> {
                            assertThat(rule.getApiGroups()).containsExactly("");
                            assertThat(rule.getResources()).containsExactly("secrets");
                            assertThat(rule.getVerbs()).containsExactly("get");
                        }));

        // Without these bindings the operator cannot reconcile any CRD, yet its Pod still starts.
        assertThat(bindings)
                .extracting(binding -> binding.getMetadata().getName())
                .containsExactlyInAnyOrderElementsOf(CRD_NAMES.stream()
                        .map(crdName -> "%s-role-binding".formatted(controllerName(crdName)))
                        .toList());

        for (var crdName : CRD_NAMES) {
            var clusterRole = "%s-cluster-role".formatted(controllerName(crdName));
            var bindingName = "%s-role-binding".formatted(controllerName(crdName));

            assertThat(bindings)
                    .filteredOn(
                            binding -> clusterRole.equals(binding.getRoleRef().getName()))
                    .withFailMessage("The chart must bind %s cluster-wide", clusterRole)
                    .singleElement()
                    .satisfies(binding -> {
                        assertThat(binding.getMetadata().getName()).isEqualTo(bindingName);
                        assertThat(binding.getRoleRef().getKind()).isEqualTo("ClusterRole");
                        assertThat(binding.getSubjects()).containsExactly(operator);
                    });
        }
    }

    @Test
    @DisplayName(
            "When the chart is rendered, the password fingerprint Role should grant get on the named Secret and create on Secrets")
    void helmTemplate_grantsPasswordFingerprintSecretPermissions() {
        // when
        var items = render("rbac-fingerprint-render-test", "--namespace", RELEASE_NAMESPACE);

        // then
        assertPasswordFingerprintSecretPermissions(items, passwordFingerprintSecretName);
    }

    @Test
    @DisplayName(
            "When a custom password fingerprint Secret name is configured, both the Deployment and Role should use it")
    void helmTemplate_usesCustomPasswordFingerprintSecretName() {
        // given
        var customSecretName = "custom-fingerprint-key";

        // when
        var items = render(
                "rbac-fingerprint-custom-render-test",
                "--namespace",
                RELEASE_NAMESPACE,
                "--set-string",
                "%s.envs.POSTGRESQL_OPERATOR_PASSWORD_FINGERPRINT_SECRET_NAME=%s"
                        .formatted(rootValuesAlias, customSecretName));

        // then
        assertPasswordFingerprintSecretPermissions(items, customSecretName);
    }

    private static void assertPasswordFingerprintSecretPermissions(List<HasMetadata> items, String expectedSecretName) {
        var operator = operatorSubject(items);
        var roles = itemsOf(items, Role.class);
        var roleBindings = itemsOf(items, RoleBinding.class);
        var deployments = itemsOf(items, Deployment.class);

        assertThat(deployments).singleElement().satisfies(deployment -> {
            assertThat(effectiveNamespace(deployment)).isEqualTo(RELEASE_NAMESPACE);
            assertThat(deployment.getSpec().getTemplate().getSpec().getContainers())
                    .singleElement()
                    .satisfies(container -> assertThat(container.getEnv())
                            .filteredOn(env -> Objects.equals(
                                    env.getName(), "POSTGRESQL_OPERATOR_PASSWORD_FINGERPRINT_SECRET_NAME"))
                            .singleElement()
                            .satisfies(env -> assertThat(env.getValue()).isEqualTo(expectedSecretName)));
        });

        assertThat(roles)
                .filteredOn(role -> Objects.equals(role.getMetadata().getName(), PASSWORD_FINGERPRINT_ROLE_NAME))
                .singleElement()
                .satisfies(role -> {
                    assertThat(effectiveNamespace(role)).isEqualTo(RELEASE_NAMESPACE);
                    assertThat(role.getRules()).hasSize(2);
                    assertThat(role.getRules())
                            .anySatisfy(rule -> {
                                assertThat(rule.getApiGroups()).containsExactly("");
                                assertThat(rule.getResources()).containsExactly("secrets");
                                assertThat(rule.getResourceNames()).containsExactly(expectedSecretName);
                                assertThat(rule.getVerbs()).containsExactly("get");
                            })
                            .anySatisfy(rule -> {
                                assertThat(rule.getApiGroups()).containsExactly("");
                                assertThat(rule.getResources()).containsExactly("secrets");
                                assertThat(rule.getResourceNames()).isEmpty();
                                assertThat(rule.getVerbs()).containsExactly("create");
                            });
                });

        assertThat(roleBindings)
                .filteredOn(binding -> Objects.equals(binding.getRoleRef().getKind(), "Role")
                        && Objects.equals(binding.getRoleRef().getName(), PASSWORD_FINGERPRINT_ROLE_NAME))
                .singleElement()
                .satisfies(binding -> {
                    assertThat(effectiveNamespace(binding)).isEqualTo(RELEASE_NAMESPACE);
                    assertThat(binding.getSubjects()).containsExactly(operator);
                });
    }

    @Test
    @DisplayName(
            "When the chart is rendered with a namespace list, every controller role should be bound in the listed namespaces only")
    void helmTemplate_bindsControllerRolesInListedNamespaces() {
        // given
        var args = new ArrayList<>(List.of("--namespace", RELEASE_NAMESPACE));

        for (var crdName : CRD_NAMES) {
            args.add("--set-string");
            // Helm splits a `--set` value at a comma, unless it is escaped.
            args.add("%s.envs.QUARKUS_OPERATOR_SDK_CONTROLLERS_%s_NAMESPACES=%s-a\\,%s-b"
                    .formatted(rootValuesAlias, controllerName(crdName).toUpperCase(Locale.ROOT), crdName, crdName));
        }

        // when
        var items = render("rbac-namespaces-render-test", args.toArray(String[]::new));

        // then
        var operatorSubject = operatorSubject(items);
        var roleBindings = itemsOf(items, RoleBinding.class);
        var clusterRoleBindings = itemsOf(items, ClusterRoleBinding.class);
        var deployments = itemsOf(items, Deployment.class);

        assertThat(clusterRoleBindings)
                .withFailMessage("The chart must not create any ClusterRoleBinding when namespaces are listed")
                .isEmpty();

        assertThat(deployments).hasSize(1);
        var containers =
                deployments.getFirst().getSpec().getTemplate().getSpec().getContainers();
        assertThat(containers).hasSize(1);
        var renderedEnv = containers.getFirst().getEnv().stream()
                .filter(env -> env.getName() != null && env.getValue() != null)
                .collect(Collectors.toMap(EnvVar::getName, EnvVar::getValue));
        var runtimeConfig = new SmallRyeConfigBuilder()
                .addDiscoveredConverters()
                .withSources(new EnvConfigSource(renderedEnv, EnvConfigSource.ORDINAL))
                .withMapping(RunTimeOperatorConfiguration.class)
                .build()
                .getConfigMapping(RunTimeOperatorConfiguration.class);

        assertThat(operator.getRegisteredControllers())
                .extracting(controller -> controller.getConfiguration().getName())
                .containsExactlyInAnyOrderElementsOf(
                        CRD_NAMES.stream().map(HelmTest::controllerName).toList());

        for (var crdName : CRD_NAMES) {
            var controllerName = controllerName(crdName);
            var clusterRole = "%s-cluster-role".formatted(controllerName);
            var expectedNamespaces = List.of("%s-a".formatted(crdName), "%s-b".formatted(crdName));

            assertThat(Optional.ofNullable(runtimeConfig.controllers().get(controllerName))
                            .flatMap(RunTimeControllerConfiguration::namespaces))
                    .withFailMessage(
                            "SmallRye Config must bind the rendered env var to registered controller %s",
                            controllerName)
                    .contains(expectedNamespaces);

            assertThat(roleBindings)
                    .filteredOn(
                            binding -> clusterRole.equals(binding.getRoleRef().getName()))
                    .allSatisfy(binding -> {
                        assertThat(binding.getRoleRef().getKind()).isEqualTo("ClusterRole");
                        assertThat(binding.getSubjects()).containsExactly(operatorSubject);
                    })
                    .extracting(binding -> binding.getMetadata().getNamespace())
                    .containsExactlyInAnyOrderElementsOf(expectedNamespaces);
        }
    }

    private static String effectiveNamespace(HasMetadata item) {
        var namespace = item.getMetadata().getNamespace();
        return namespace == null || namespace.isEmpty() ? RELEASE_NAMESPACE : namespace;
    }

    private static String controllerName(String crdName) {
        return "postgresql%sreconciler".formatted(crdName);
    }

    /// Renders the chart with `helm template` and returns all rendered items.
    /// `helm template` needs no cluster, and it validates the values against values.schema.json.
    private List<HasMetadata> render(String releaseName, String... args) {
        return parseRenderedItems(runHelmTemplate(releaseName, args));
    }

    private List<HasMetadata> parseRenderedItems(HelmResult result) {
        assertThat(result.exitCode())
                .withFailMessage("Helm template failed:%n%s", result.stderr())
                .isZero();

        if (!result.stderr().isBlank()) {
            log.warn("Helm template stderr:{}{}", System.lineSeparator(), result.stderr());
        }

        return kubernetesClient
                .load(new ByteArrayInputStream(result.stdout().getBytes(StandardCharsets.UTF_8)))
                .items();
    }

    /// Renders the notes of the chart: `helm template` does not render `NOTES.txt`, but a client-side dry run of
    /// `helm install` does, without a connection to a cluster.
    ///
    /// The dry run checks the `kubeVersion` of the chart against the Kubernetes version that Helm was built
    /// for, and `helm install` has no `--kube-version`. Helm 3.14 is built for Kubernetes 1.29, so the test
    /// is skipped before Helm 3.15.
    private String renderNotes(String releaseName, String... args) {
        assumeTrue(helmVersionIsAtLeast(3, 15), "The client-side dry run of the notes needs Helm 3.15 or later");

        var command = new ArrayList<>(List.of(
                "install", releaseName, chartArchivePath().toAbsolutePath().toString(), "--dry-run=client"));
        command.addAll(List.of(args));

        var result = runHelm(Map.of(), command.toArray(String[]::new));

        assertThat(result.exitCode())
                .withFailMessage("Helm install --dry-run failed with output:%n%s%n%s", result.stdout(), result.stderr())
                .isZero();
        assertThat(result.stdout()).contains("NOTES:");

        return result.stdout().substring(result.stdout().indexOf("NOTES:"));
    }

    private HelmResult runHelmTemplate(String releaseName, String... args) {
        var chartPath = chartArchivePath();

        var command = new ArrayList<>(
                List.of("template", releaseName, chartPath.toAbsolutePath().toString()));
        var hasKubeVersion =
                Arrays.stream(args).anyMatch(arg -> arg.equals("--kube-version") || arg.startsWith("--kube-version="));
        if (!hasKubeVersion) {
            command.add("--kube-version");
            command.add(kubeVersion);
        }
        command.addAll(List.of(args));

        return runHelm(Map.of(), command.toArray(String[]::new));
    }

    private static HelmResult runHelm(Path kubeConfigPath, String... args) {
        return runHelm(
                Map.of(ENV_VAR_KUBECONFIG, kubeConfigPath.toAbsolutePath().toString()), args);
    }

    private static HelmResult runHelm(Map<String, String> environment, String... args) {
        var holder = new Object() {
            int exitCode;
        };
        var stdout = new StringBuilder();
        var stderr = new StringBuilder();

        var builder = ProcessBuilder.newBuilder("helm", args);
        if (!environment.isEmpty()) {
            builder.environment(environment);
        }
        builder.exitCodeChecker(ec -> {
                    holder.exitCode = ec;
                    return true;
                })
                .error()
                .consumeLinesWith(8192, line -> stderr.append(line).append(System.lineSeparator()))
                .output()
                .consumeLinesWith(65536, line -> stdout.append(line).append(System.lineSeparator()))
                .run();

        return new HelmResult(holder.exitCode, stdout.toString(), stderr.toString());
    }

    private static boolean isHelm4() {
        var result = runHelm(Map.of(), "version", "--short");

        assertThat(result.exitCode())
                .withFailMessage("Helm version failed with output:%n%s%n%s", result.stdout(), result.stderr())
                .isZero();

        return result.stdout().trim().startsWith("v4.");
    }

    /// Whether `helm install` and `helm upgrade` know `--take-ownership`, which came with Helm 3.17.
    private static boolean helmSupportsTakeOwnership() {
        return helmVersionIsAtLeast(3, 17);
    }

    private static boolean helmVersionIsAtLeast(int requiredMajor, int requiredMinor) {
        var result = runHelm(Map.of(), "version", "--short");

        assertThat(result.exitCode())
                .withFailMessage("Helm version failed with output:%n%s%n%s", result.stdout(), result.stderr())
                .isZero();

        // For example `v3.16.4+g7877b45`
        var version = result.stdout().trim().substring(1).split("[.+-]");
        var major = Integer.parseInt(version[0]);
        var minor = Integer.parseInt(version[1]);

        return major > requiredMajor || (major == requiredMajor && minor >= requiredMinor);
    }

    private record HelmResult(int exitCode, String stdout, String stderr) {}

    private static final class HelmRelease implements AutoCloseable {
        private final Path kubeConfigPath;
        private final String releaseName;
        private boolean helmLaunched;
        private boolean installed;

        private HelmRelease(Path kubeConfigPath, String releaseName) {
            this.kubeConfigPath = kubeConfigPath;
            this.releaseName = releaseName;
        }

        private HelmResult install(Path chartPath, String... extraArgs) {
            var command = new ArrayList<>(
                    List.of("install", releaseName, chartPath.toAbsolutePath().toString()));
            command.addAll(List.of(extraArgs));

            var result = runHelm(kubeConfigPath, command.toArray(String[]::new));
            helmLaunched = true;
            installed = result.exitCode() == 0;
            return result;
        }

        @Override
        public void close() {
            if (!helmLaunched) {
                return;
            }
            var uninstallResult = runHelm(kubeConfigPath, "uninstall", releaseName, "--wait");
            if (installed) {
                assertThat(uninstallResult.exitCode())
                        .withFailMessage(
                                "Helm uninstall failed with output:%n%s%n%s",
                                uninstallResult.stdout(), uninstallResult.stderr())
                        .isZero();
            }
        }
    }

    private enum UpgradeApplyMode {
        SERVER_SIDE_WITH_MERGE_PATCH,
        SERVER_SIDE_TO_CLIENT_SIDE,
        CLIENT_SIDE
    }

    private static <T extends HasMetadata> List<T> itemsOf(List<HasMetadata> items, Class<T> type) {
        return items.stream().filter(type::isInstance).map(type::cast).toList();
    }

    /// The ServiceAccount of the operator, as the subject of a binding.
    private static Subject operatorSubject(List<HasMetadata> items) {
        var serviceAccounts = itemsOf(items, ServiceAccount.class);
        var deployments = itemsOf(items, Deployment.class);

        assertThat(serviceAccounts).hasSize(1);
        assertThat(deployments).hasSize(1);

        var serviceAccountName = serviceAccounts.getFirst().getMetadata().getName();
        var podSpec = deployments.getFirst().getSpec().getTemplate().getSpec();

        assertThat(podSpec.getServiceAccountName()).isEqualTo(serviceAccountName);

        return new SubjectBuilder()
                .withKind("ServiceAccount")
                .withName(serviceAccountName)
                .withNamespace(RELEASE_NAMESPACE)
                .build();
    }

    private static String crdFullName(String crdName) {
        return "%ss.%s".formatted(crdName, CRD_GROUP);
    }

    /// The Gradle task `helmChart` copies the chart that the quarkus-helm extension generates,
    /// and moves the CRDs from `crds/` to `files/crds/`.
    /// For Gradle, it's build/helm-chart/postgresql-operator
    private Path chartPath() {
        var chartPath = Paths.get("build", "helm-chart", chartName);

        assertThat(chartPath)
                .withFailMessage(
                        "Helm chart not found at %s. Ensure that the chart is generated before running this test.",
                        chartPath)
                .exists();

        return chartPath;
    }

    /// The Gradle task `helmChartPackage` packages the chart.
    /// The release pushes this file, so the tests that run `helm` use it too.
    private Path chartArchivePath() {
        var chartVersion = kubernetesClient
                .getKubernetesSerialization()
                .unmarshal(readChartYaml(), new TypeReference<Map<String, Object>>() {})
                .get("version");
        var chartArchivePath = Paths.get("build", "helm-chart", "%s-%s.tgz".formatted(chartName, chartVersion));

        assertThat(chartArchivePath)
                .withFailMessage(
                        "Helm chart archive not found at %s. Package the chart before running this test.",
                        chartArchivePath)
                .exists();

        return chartArchivePath;
    }

    private String readChartYaml() {
        try {
            return Files.readString(chartPath().resolve("Chart.yaml"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// Renders the chart with `helm template` using inline values YAML and returns its only Deployment.
    private Deployment renderDeploymentWithValues(String releaseName, String valuesYaml) throws IOException {
        var deployments =
                itemsOf(parseRenderedItems(runHelmTemplateWithValues(releaseName, valuesYaml)), Deployment.class);

        assertThat(deployments)
                .withFailMessage("The rendered chart must contain exactly one Deployment")
                .hasSize(1);

        return deployments.getFirst();
    }

    private HelmResult runHelmTemplateWithValues(String releaseName, String valuesYaml) throws IOException {
        var valuesPath = Files.createTempFile("values-helm-test-", ".yaml");
        try {
            Files.writeString(valuesPath, valuesYaml);
            return runHelmTemplate(
                    releaseName, "--values", valuesPath.toAbsolutePath().toString());
        } finally {
            Files.deleteIfExists(valuesPath);
        }
    }

    private Path createTempKubeConfig() throws IOException {
        var clientConfig = kubernetesClient.getConfiguration();

        var kubeConfig = new ConfigBuilder()
                .addNewCluster()
                .withName("dev-cluster")
                .withNewCluster()
                .withServer(clientConfig.getMasterUrl())
                .withCertificateAuthorityData(clientConfig.getCaCertData())
                .endCluster()
                .endCluster()
                .addNewUser()
                .withName("dev-user")
                .withNewUser()
                .withClientCertificateData(clientConfig.getClientCertData())
                .withClientKeyData(clientConfig.getClientKeyData())
                .endUser()
                .endUser()
                .addNewContext()
                .withName("dev-context")
                .withNewContext()
                .withCluster("dev-cluster")
                .withUser("dev-user")
                .withNamespace(clientConfig.getNamespace())
                .endContext()
                .endContext()
                .withCurrentContext("dev-context")
                .build();

        var path = Files.createTempFile("kubeconfig-helm-test-", ".yaml");

        Files.writeString(path, Serialization.asYaml(kubeConfig));

        return path;
    }
}
