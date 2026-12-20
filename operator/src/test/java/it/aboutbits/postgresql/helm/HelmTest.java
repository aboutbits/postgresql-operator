package it.aboutbits.postgresql.helm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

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
import io.fabric8.kubernetes.api.model.apps.Deployment;
import io.fabric8.kubernetes.api.model.rbac.ClusterRole;
import io.fabric8.kubernetes.api.model.rbac.ClusterRoleBinding;
import io.fabric8.kubernetes.api.model.rbac.Role;
import io.fabric8.kubernetes.api.model.rbac.RoleBinding;
import io.fabric8.kubernetes.api.model.rbac.Subject;
import io.fabric8.kubernetes.api.model.rbac.SubjectBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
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

    private static final String CRD_GROUP = "postgresql.aboutbits.it";
    private static final List<String> CRD_NAMES =
            List.of("clusterconnection", "database", "schema", "extension", "role", "grant", "defaultprivilege");

    private static final String RELEASE_NAMESPACE = "postgresql-operator-system";
    private static final String PASSWORD_FINGERPRINT_ROLE_NAME = "postgresql-operator-password-fingerprint-key";

    private final String chartName;
    /// Dekorate uses this value for the Deployment name and for the container name.
    private final String kubernetesName;
    private final String rootValuesAlias;
    private final String passwordFingerprintSecretName;
    private final KubernetesClient kubernetesClient;
    private final Operator operator;

    HelmTest(
            KubernetesClient kubernetesClient,
            Operator operator,
            @ConfigProperty(name = "quarkus.helm.name") String chartName,
            @ConfigProperty(name = "quarkus.kubernetes.name") String kubernetesName,
            @ConfigProperty(name = "quarkus.helm.values-root-alias", defaultValue = "app") String rootValuesAlias,
            @ConfigProperty(name = "postgresql-operator.password-fingerprint.secret-name")
                    String passwordFingerprintSecretName) {
        this.kubernetesClient = kubernetesClient;
        this.operator = operator;
        this.chartName = chartName;
        this.kubernetesName = kubernetesName;
        this.rootValuesAlias = rootValuesAlias;
        this.passwordFingerprintSecretName = passwordFingerprintSecretName;
    }

    @Test
    @DisplayName("When the Helm chart is installed, the operator deployment should be created")
    void helmInstall_createsDeployment() throws IOException {
        // given
        var chartPath = chartPath();

        assertThat(chartPath)
                .withFailMessage(
                        "Helm chart not found at %s. Ensure that the chart is generated before running this test.",
                        chartPath)
                .exists();

        var serialization = kubernetesClient.getKubernetesSerialization();

        // 1. Verify files exist and contain expected data
        // ./Chart.yaml
        var chartMetadata = serialization.unmarshal(
                Files.newInputStream(chartPath.resolve("Chart.yaml")), new TypeReference<Map<String, Object>>() {});

        assertThat(chartMetadata.get("name")).isEqualTo(chartName);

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
        assertThat(operatorValues.get("affinity")).isEqualTo(Map.of());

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

        // ./crds/
        for (var crdName : CRD_NAMES) {
            assertThat(chartPath.resolve("crds/%ss.%s-v1.yml".formatted(crdName, CRD_GROUP)))
                    .exists();
        }

        // ./templates/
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
                .contains("affinity: {{- toYaml (.Values.operator.affinity | default dict) | nindent 8 }}")
                .contains("nodeSelector: {{- toYaml (.Values.operator.nodeSelector | default dict) | nindent 8 }}")
                .contains("tolerations: {{- toYaml (.Values.operator.tolerations | default list) | nindent 8 }}")
                .contains(
                        "imagePullSecrets: {{- toYaml (.Values.operator.imagePullSecrets | default list) | nindent 8 }}")
                .contains("volumes: {{- toYaml (.Values.operator.volumes | default list) | nindent 8 }}")
                .contains("resources: {{- toYaml (.Values.operator.resources | default dict) | nindent 12 }}")
                .contains("volumeMounts: {{- toYaml (.Values.operator.volumeMounts | default list) | nindent 12 }}");

        for (var crdName : CRD_NAMES) {
            assertThat(chartPath.resolve("templates/%s-crd-role-binding.yaml".formatted(controllerName(crdName))))
                    .exists();
        }

        // 2. Prepare a temporary KubeConfig for the 'helm' CLI
        // This ensures 'helm' uses the same Kubernetes cluster as the test environment (e.g., provided by DevServices).
        var kubeConfigPath = createTempKubeConfig();

        try {
            // 3. Install the Helm chart using 'helm install'
            var releaseName = "helm-install-test-" + System.nanoTime();

            var holder = new Object() {
                int exitCode;
            };
            var installOutput = new StringBuilder();

            // The test-mode operator already applied the CRDs with the field manager `fabric8-kubernetes-client`.
            // Helm 4 installs CRDs with server-side apply, which conflicts with that field manager on `.spec.versions`.
            // Helm 3 skipped a CRD that already existed, so `--skip-crds` keeps that behavior on both versions.
            ProcessBuilder.newBuilder(
                            "helm",
                            "install",
                            releaseName,
                            chartPath.toAbsolutePath().toString(),
                            "--skip-crds",
                            "--set",
                            rootValuesAlias + ".image=postgresql-operator:test")
                    .environment(Map.of(
                            ENV_VAR_KUBECONFIG, kubeConfigPath.toAbsolutePath().toString()))
                    .exitCodeChecker(ec -> {
                        holder.exitCode = ec;
                        return true;
                    })
                    .error()
                    .redirect()
                    .output()
                    .consumeLinesWith(65536, line -> installOutput.append(line).append(System.lineSeparator()))
                    .run();

            var installExitCode = holder.exitCode;
            assertThat(installExitCode)
                    .withFailMessage("Helm install failed with output:\n" + installOutput)
                    .isZero();

            try {
                // 4. Verify that the deployment is created in Kubernetes
                await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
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
                        var podSpec = spec.getTemplate().getSpec();

                        assertThat(podSpec.getNodeSelector()).isEmpty();
                        assertThat(podSpec.getTolerations()).isEmpty();
                        assertThat(podSpec.getImagePullSecrets()).isEmpty();
                        assertThat(podSpec.getVolumes()).isEmpty();

                        assertThat(podSpec.getContainers()).singleElement().satisfies(container -> {
                            assertThat(container.getName()).isEqualTo(kubernetesName);
                            assertThat(container.getImage()).isEqualTo("postgresql-operator:test");
                            assertThat(container.getVolumeMounts()).isEmpty();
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
            } finally {
                // 5. Cleanup the created resources using 'helm uninstall'
                ProcessBuilder.newBuilder("helm", "uninstall", releaseName)
                        .environment(Map.of(
                                ENV_VAR_KUBECONFIG,
                                kubeConfigPath.toAbsolutePath().toString()))
                        .error()
                        .consumeLinesWith(8192, log::error)
                        .run();
            }
        } finally {
            Files.deleteIfExists(kubeConfigPath);
        }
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

        assertThat(podSpec.getVolumes()).extracting(Volume::getName).containsExactly("db-credentials", "aws-secrets");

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
                    .containsExactly("/mnt/secrets", "/mnt/aws");
        });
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

    private List<HasMetadata> parseRenderedItems(HelmTemplateResult result) {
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

    private HelmTemplateResult runHelmTemplate(String releaseName, String... args) {
        var chartPath = chartPath();

        assertThat(chartPath)
                .withFailMessage(
                        "Helm chart not found at %s. Ensure that the chart is generated before running this test.",
                        chartPath)
                .exists();

        var command = new ArrayList<>(List.of(
                "helm", "template", releaseName, chartPath.toAbsolutePath().toString()));
        command.addAll(List.of(args));

        var holder = new Object() {
            int exitCode;
        };
        var stdout = new StringBuilder();
        var stderr = new StringBuilder();

        ProcessBuilder.newBuilder(
                        command.getFirst(), command.subList(1, command.size()).toArray(String[]::new))
                .exitCodeChecker(ec -> {
                    holder.exitCode = ec;
                    return true;
                })
                .error()
                .consumeLinesWith(8192, line -> stderr.append(line).append(System.lineSeparator()))
                .output()
                .consumeLinesWith(65536, line -> stdout.append(line).append(System.lineSeparator()))
                .run();

        return new HelmTemplateResult(holder.exitCode, stdout.toString(), stderr.toString());
    }

    private record HelmTemplateResult(int exitCode, String stdout, String stderr) {}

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

    /// The chart is generated by the quarkus-helm extension in the build directory.
    /// For Gradle, it's build/helm/kubernetes/postgresql-operator
    private Path chartPath() {
        return Paths.get("build", "helm", "kubernetes", chartName);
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

    private HelmTemplateResult runHelmTemplateWithValues(String releaseName, String valuesYaml) throws IOException {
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
