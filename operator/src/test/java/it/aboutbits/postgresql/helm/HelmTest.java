package it.aboutbits.postgresql.helm;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import io.fabric8.kubernetes.api.model.ConfigBuilder;
import io.fabric8.kubernetes.api.model.LocalObjectReference;
import io.fabric8.kubernetes.api.model.Volume;
import io.fabric8.kubernetes.api.model.VolumeMount;
import io.fabric8.kubernetes.api.model.apiextensions.v1.CustomResourceDefinition;
import io.fabric8.kubernetes.api.model.apps.Deployment;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.utils.Serialization;
import io.quarkus.test.junit.QuarkusTest;
import io.smallrye.common.process.ProcessBuilder;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/// See https://github.com/quarkiverse/quarkus-operator-sdk/blob/7.7.4/samples/exposedapp/src/test/java/io/halkyon/HelmDeploymentE2EIT.java
@Slf4j
@QuarkusTest
@NullMarked
class HelmTest {
    private static final String ENV_VAR_KUBECONFIG = "KUBECONFIG";

    /// The Pod and Container list fields that the chart exposes as free-form Helm values.
    private static final List<String> LIST_VALUES = List.of(
            "imagePullSecrets",
            "volumes",
            "volumeMounts"
    );

    private static final String CRD_GROUP = "postgresql.aboutbits.it";
    private static final List<String> CRD_NAMES = List.of(
            "clusterconnection",
            "database",
            "schema",
            "extension",
            "role",
            "grant",
            "defaultprivilege"
    );

    private final String chartName;
    /// Dekorate uses this value for the Deployment name and for the container name.
    private final String kubernetesName;
    private final String rootValuesAlias;
    private final KubernetesClient kubernetesClient;

    HelmTest(
            KubernetesClient kubernetesClient,
            @ConfigProperty(name = "quarkus.helm.name") String chartName,
            @ConfigProperty(name = "quarkus.kubernetes.name") String kubernetesName,
            @ConfigProperty(name = "quarkus.helm.values-root-alias", defaultValue = "app") String rootValuesAlias
    ) {
        this.kubernetesClient = kubernetesClient;
        this.chartName = chartName;
        this.kubernetesName = kubernetesName;
        this.rootValuesAlias = rootValuesAlias;
    }

    @Test
    @DisplayName("When the Helm chart is installed, the operator deployment should be created")
    void helmInstall_createsDeployment() throws IOException {
        // given
        var chartPath = chartPath();

        assertThat(chartPath)
                .withFailMessage("Helm chart not found at %s. Ensure that the chart is generated before running this test.", chartPath)
                .exists();

        var serialization = kubernetesClient.getKubernetesSerialization();

        // 1. Verify files exist and contain expected data
        // ./Chart.yaml
        var chartMetadata = serialization.unmarshal(
                Files.newInputStream(chartPath.resolve("Chart.yaml")),
                new TypeReference<Map<String, Object>>() {
                }
        );

        assertThat(chartMetadata.get("name")).isEqualTo(chartName);

        // ./values.yaml
        var values = serialization.unmarshal(
                Files.newInputStream(chartPath.resolve("values.yaml")),
                new TypeReference<Map<String, Object>>() {
                }
        );

        assertThat(values).containsKey(rootValuesAlias);

        // Safe: Jackson reads the nested YAML mapping of the chart values as a Map<String, Object>
        @SuppressWarnings("unchecked")
        var appValues = (Map<String, Object>) values.get(rootValuesAlias);

        Objects.requireNonNull(appValues, "appValues should not be null");
        assertThat(appValues.get("image")).isNotNull();

        // The list values must default to a real empty list, not to `- {}`.
        // `operator/src/main/helm/values.yaml` provides these defaults.
        for (var listValue : LIST_VALUES) {
            assertThat(appValues.get(listValue))
                    .withFailMessage("app.%s should default to an empty list, but was %s", listValue, appValues.get(listValue))
                    .isEqualTo(List.of());
        }

        assertThat(chartPath.resolve("LICENSE")).exists();
        assertThat(chartPath.resolve("README.md")).exists();
        assertThat(chartPath.resolve("values.schema.json")).exists();

        // ./values.schema.json
        // The type must be declared for every list value, otherwise the generated schema
        // falls back to `string` and `helm install` rejects a list.
        var valuesSchema = serialization.unmarshal(
                Files.newInputStream(chartPath.resolve("values.schema.json")),
                JsonNode.class
        );

        for (var listValue : LIST_VALUES) {
            var schemaProperty = valuesSchema.at("/properties/%s/properties/%s".formatted(
                    rootValuesAlias,
                    listValue
            ));

            assertThat(schemaProperty.path("type").asText())
                    .withFailMessage("app.%s should be typed as an array in values.schema.json", listValue)
                    .isEqualTo("array");

            // A value that `src/main/helm/values.yaml` provides loses the description of its
            // `quarkus.helm.values` entry, so the description has to come from the schema.
            assertThat(schemaProperty.path("description").asText())
                    .withFailMessage("app.%s should have a description in values.schema.json", listValue)
                    .isNotBlank();
        }

        // `app.crds.enabled` installs and upgrades the CRDs, see `templates/crds.yaml`.
        assertThat(appValues.get("crds"))
                .isEqualTo(Map.of("enabled", true));

        var crdsEnabledSchemaProperty = valuesSchema.at("/properties/%s/properties/crds/properties/enabled".formatted(
                rootValuesAlias
        ));

        assertThat(crdsEnabledSchemaProperty.path("type").asText()).isEqualTo("boolean");
        assertThat(crdsEnabledSchemaProperty.path("description").asText()).isNotBlank();

        // ./files/crds/
        // Helm installs `crds/` only on the first install and never upgrades it.
        // The Gradle task `helmChart` moves the CRDs to `files/crds/`, and `templates/crds.yaml` installs them.
        assertThat(chartPath.resolve("crds")).doesNotExist();

        for (var crdName : CRD_NAMES) {
            assertThat(chartPath.resolve("files/crds/%s-v1.yml".formatted(
                    crdFullName(crdName)
            ))).exists();
        }

        // ./templates/
        assertThat(chartPath.resolve("templates/crds.yaml")).exists();
        assertThat(chartPath.resolve("templates/clusterrole.yaml")).exists();
        assertThat(chartPath.resolve("templates/clusterrolebinding.yaml")).exists();
        assertThat(chartPath.resolve("templates/deployment.yaml")).exists();
        // The namespaced Role that grants `create` on the password fingerprint key Secret
        assertThat(chartPath.resolve("templates/role.yaml")).exists();
        assertThat(chartPath.resolve("templates/rolebinding.yaml")).exists();
        assertThat(chartPath.resolve("templates/service.yaml")).exists();
        assertThat(chartPath.resolve("templates/serviceaccount.yaml")).exists();
        assertThat(chartPath.resolve("templates/validating-clusterrolebinding.yaml")).exists();

        // The indent of each expression has to match the depth of its field in the Deployment.
        // A wrong `nindent` produces invalid YAML as soon as a user sets the value.
        assertThat(chartPath.resolve("templates/deployment.yaml"))
                .content()
                .contains("imagePullSecrets: {{- toYaml (.Values.app.imagePullSecrets | default list) | nindent 8 }}")
                .contains("volumes: {{- toYaml (.Values.app.volumes | default list) | nindent 8 }}")
                .contains("volumeMounts: {{- toYaml (.Values.app.volumeMounts | default list) | nindent 12 }}");

        for (var crdName : CRD_NAMES) {
            assertThat(chartPath.resolve("templates/%sreconciler-crd-role-binding.yaml".formatted(
                    crdName
            ))).exists();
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
            // Those CRDs have no Helm ownership metadata, so Helm 3 and Helm 4 refuse to install them as release
            // resources. Helm 4 also applies resources with server-side apply, which conflicts with that field manager
            // on `.spec.versions`.
            // `helmTemplate_rendersCrdsWithKeepPolicy` checks the CRDs of the chart instead.
            ProcessBuilder.newBuilder(
                            "helm",
                            "install", releaseName, chartArchivePath().toAbsolutePath().toString(),
                            "--set", "%s.crds.enabled=false".formatted(rootValuesAlias),
                            "--set", rootValuesAlias + ".image=postgresql-operator:test"
                    ).environment(Map.of(
                            ENV_VAR_KUBECONFIG,
                            kubeConfigPath.toAbsolutePath().toString()
                    ))
                    .exitCodeChecker(ec -> {
                        holder.exitCode = ec;
                        return true;
                    })
                    .error().redirect()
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
                    var deployment = kubernetesClient.apps().deployments().withName(chartName).get();

                    assertThat(deployment).isNotNull();

                    // Helm sets labels based on the release name
                    assertThat(deployment.getMetadata())
                            .isNotNull()
                            .satisfies(metadata -> assertThat(metadata.getLabels())
                                    .containsAllEntriesOf(Map.of(
                                            "app.kubernetes.io/name", releaseName,
                                            "app.kubernetes.io/managed-by", "Helm"
                                    ))
                            );

                    assertThat(deployment.getSpec())
                            .isNotNull()
                            .satisfies(spec -> {
                                var podSpec = spec.getTemplate().getSpec();

                                assertThat(podSpec.getImagePullSecrets()).isEmpty();
                                assertThat(podSpec.getVolumes()).isEmpty();

                                // The baseline `kubernetes.yml` names the container, so Dekorate must
                                // not add a second one.
                                assertThat(podSpec.getContainers())
                                        .singleElement()
                                        .satisfies(container -> {
                                            assertThat(container.getName()).isEqualTo(kubernetesName);
                                            assertThat(container.getVolumeMounts()).isEmpty();
                                        });
                            });

                    var selector = deployment.getSpec().getSelector();

                    var pods = kubernetesClient.pods()
                            .withLabelSelector(selector)
                            .list()
                            .getItems();

                    assertThat(pods).isNotEmpty();
                });
            } finally {
                // 5. Cleanup the created resources using 'helm uninstall'
                ProcessBuilder.newBuilder(
                                "helm",
                                "uninstall", releaseName
                        ).environment(Map.of(
                                ENV_VAR_KUBECONFIG,
                                kubeConfigPath.toAbsolutePath().toString()
                        ))
                        .error().consumeLinesWith(
                                8192,
                                log::error
                        )
                        .run();
            }
        } finally {
            Files.deleteIfExists(kubeConfigPath);
        }
    }

    @Test
    @DisplayName("When the chart is rendered with volumes, the deployment should mount them")
    void helmTemplate_rendersVolumes() throws IOException {
        // given
        var chartPath = chartPath();

        assertThat(chartPath)
                .withFailMessage("Helm chart not found at %s. Ensure that the chart is generated before running this test.", chartPath)
                .exists();

        var valuesPath = createTempValuesWithVolumes();

        try {
            // when
            var renderedOutput = helmTemplate(
                    "volumes-render-test",
                    "--values", valuesPath.toAbsolutePath().toString()
            );

            // then
            var deployments = renderedResources(renderedOutput, Deployment.class);

            assertThat(deployments)
                    .withFailMessage("The rendered chart must contain exactly one Deployment:%n%s", renderedOutput)
                    .hasSize(1);

            var deployment = deployments.getFirst();

            // The baseline `kubernetes.yml` must name the Deployment `quarkus.kubernetes.name`.
            // Dekorate keeps a different name as a second Deployment.
            assertThat(deployment.getMetadata().getName()).isEqualTo(kubernetesName);

            var podSpec = deployment.getSpec().getTemplate().getSpec();

            assertThat(podSpec.getVolumes())
                    .extracting(Volume::getName)
                    .containsExactly("db-credentials", "aws-secrets");

            // A Secrets Store CSI volume is the case that `adminSecretFileRef` was added for.
            assertThat(podSpec.getVolumes())
                    .filteredOn(volume -> Objects.equals(volume.getName(), "aws-secrets"))
                    .singleElement()
                    .satisfies(volume -> assertThat(volume.getCsi())
                            .isNotNull()
                            .satisfies(csi -> {
                                assertThat(csi.getDriver()).isEqualTo("secrets-store.csi.k8s.io");
                                assertThat(csi.getVolumeAttributes())
                                        .containsEntry("secretProviderClass", "db-credentials");
                            })
                    );

            assertThat(podSpec.getImagePullSecrets())
                    .extracting(LocalObjectReference::getName)
                    .containsExactly("my-registry-secret");

            assertThat(podSpec.getContainers())
                    .singleElement()
                    .satisfies(container -> {
                        assertThat(container.getName()).isEqualTo(kubernetesName);
                        assertThat(container.getVolumeMounts())
                                .extracting(VolumeMount::getMountPath)
                                .containsExactly("/mnt/secrets", "/mnt/aws");
                    });
        } finally {
            Files.deleteIfExists(valuesPath);
        }
    }

    @Test
    @DisplayName("When the chart is rendered, it should contain each CRD with the Helm resource policy keep")
    void helmTemplate_rendersCrdsWithKeepPolicy() {
        // when
        var renderedOutput = helmTemplate("crds-render-test");

        // then
        var crds = renderedResources(renderedOutput, CustomResourceDefinition.class);

        assertThat(crds)
                .extracting(crd -> crd.getMetadata().getName())
                .containsExactlyInAnyOrderElementsOf(CRD_NAMES.stream()
                        .map(HelmTest::crdFullName)
                        .toList()
                );

        // Without the annotation, `helm uninstall` deletes the CRDs and with them each custom resource.
        assertThat(crds).allSatisfy(crd -> assertThat(crd.getMetadata().getAnnotations())
                .containsEntry("helm.sh/resource-policy", "keep")
        );
    }

    @Test
    @DisplayName("When the chart is rendered with crds.enabled false, it should contain no CRD")
    void helmTemplate_withCrdsDisabled_rendersNoCrds() {
        // when
        var renderedOutput = helmTemplate(
                "crds-disabled-render-test",
                "--set", "%s.crds.enabled=false".formatted(rootValuesAlias)
        );

        // then
        assertThat(renderedResources(renderedOutput, CustomResourceDefinition.class)).isEmpty();
    }

    @Test
    @DisplayName("When the chart is rendered without crds.enabled, it should contain each CRD")
    void helmTemplate_withoutCrdsValue_rendersCrds() {
        // when
        // `helm upgrade --reuse-values` from a chart without `app.crds` renders the chart with the old values.
        // `null` removes the value, the same as those old values.
        var renderedOutput = helmTemplate(
                "crds-value-missing-render-test",
                "--set", "%s.crds=null".formatted(rootValuesAlias)
        );

        // then
        assertThat(renderedResources(renderedOutput, CustomResourceDefinition.class))
                .extracting(crd -> crd.getMetadata().getName())
                .containsExactlyInAnyOrderElementsOf(CRD_NAMES.stream()
                        .map(HelmTest::crdFullName)
                        .toList()
                );
    }

    /// Renders the packaged chart with `helm template`.
    /// `helm template` needs no cluster, and it validates the values against values.schema.json.
    private String helmTemplate(String releaseName, String... arguments) {
        var chartArchivePath = chartArchivePath();

        assertThat(chartArchivePath)
                .withFailMessage(
                        "Helm chart archive not found at %s. Package the chart before running this test.",
                        chartArchivePath
                )
                .exists();

        var command = new ArrayList<>(List.of(
                "template", releaseName, chartArchivePath.toAbsolutePath().toString()
        ));
        command.addAll(List.of(arguments));

        var holder = new Object() {
            int exitCode;
        };
        var renderedOutput = new StringBuilder();

        ProcessBuilder.newBuilder("helm", command)
                .exitCodeChecker(ec -> {
                    holder.exitCode = ec;
                    return true;
                })
                .error().consumeLinesWith(8192, log::error)
                .output()
                .consumeLinesWith(65536, line -> renderedOutput.append(line).append(System.lineSeparator()))
                .run();

        assertThat(holder.exitCode)
                .withFailMessage("Helm template failed, see the logged error output")
                .isZero();

        return renderedOutput.toString();
    }

    private <T> List<T> renderedResources(String renderedOutput, Class<T> type) {
        return kubernetesClient.load(new ByteArrayInputStream(
                        renderedOutput.getBytes(StandardCharsets.UTF_8)
                ))
                .items()
                .stream()
                .filter(type::isInstance)
                .map(type::cast)
                .toList();
    }

    private static String crdFullName(String crdName) {
        return "%ss.%s".formatted(crdName, CRD_GROUP);
    }

    /// The Gradle task `helmChart` copies the chart that the quarkus-helm extension generates,
    /// and moves the CRDs from `crds/` to `files/crds/`.
    /// For Gradle, it's build/helm-chart/postgresql-operator
    private Path chartPath() {
        return Paths.get("build", "helm-chart", chartName);
    }

    /// The Gradle task `helmChartPackage` packages the chart.
    /// The release pushes this file, so the tests that run `helm` use it too.
    private Path chartArchivePath() {
        var chartVersion = kubernetesClient.getKubernetesSerialization().unmarshal(
                readChartYaml(),
                new TypeReference<Map<String, Object>>() {
                }
        ).get("version");

        return Paths.get("build", "helm-chart", "%s-%s.tgz".formatted(chartName, chartVersion));
    }

    private String readChartYaml() {
        try {
            return Files.readString(chartPath().resolve("Chart.yaml"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path createTempValuesWithVolumes() throws IOException {
        var values =
                """
                app:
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
                """;

        var path = Files.createTempFile("values-volumes-helm-test-", ".yaml");

        Files.writeString(path, values);

        return path;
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
