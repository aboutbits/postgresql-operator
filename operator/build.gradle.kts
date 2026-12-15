plugins {
    id("io.quarkus")
}

dependencies {
    /**
     * Quarkus Extensions
     */
    implementation("io.quarkus:quarkus-arc")
    implementation("io.quarkus:quarkus-config-yaml")
    implementation("io.quarkus:quarkus-jackson")
    implementation("io.quarkus:quarkus-jdbc-postgresql")
    implementation("io.quarkus:quarkus-kubernetes-client")
    implementation("io.quarkus:quarkus-logging-json")
    implementation("io.quarkus:quarkus-micrometer")
    implementation("io.quarkus:quarkus-micrometer-registry-prometheus")
    implementation("io.quarkus:quarkus-smallrye-health")

    /**
     * Fabric8 Kubernetes Client
     */
    implementation("io.fabric8:generator-annotations")
    implementation("io.fabric8:crd-generator-api-v2")

    /**
     * jOOQ
     */
    implementation(libs.jooq)
    implementation(project(":generated"))

    /**
     * JSpecify
     */
    implementation(libs.jspecify)

    /**
     * Lombok
     */
    compileOnly(libs.lombok)
    annotationProcessor(libs.lombok)
    testImplementation(libs.lombok)
    testAnnotationProcessor(libs.lombok)

    /**
     * Quarkiverse Helm
     */
    implementation(libs.quarkiverse.helm)

    /**
     * Quarkiverse Operator SDK
     */
    implementation("io.quarkiverse.operatorsdk:quarkus-operator-sdk")
    implementation("io.quarkiverse.operatorsdk:quarkus-operator-sdk-annotations")

    /**
     * SCRAM
     */
    implementation(libs.scram.client)

    /**
     * Testing
     */
    testImplementation("io.quarkus:quarkus-junit")
    testImplementation("io.quarkus:quarkus-junit-mockito")
    testImplementation("io.fabric8:kubernetes-server-mock")
    testImplementation("org.awaitility:awaitility")
    testImplementation(libs.assertj)
    testImplementation(libs.datafaker)
}

tasks.quarkusAppPartsBuild {
    doNotTrackState("Always execute Gradle task quarkusAppPartsBuild to generate the K8s deploy manifest kubernetes.yml, the CRDs, and to publish the Helm chart")
}

/**
 * Helm chart
 *
 * Quarkus Helm writes the CRDs to the `crds/` directory of the chart. Helm installs that directory only on the first
 * install and never upgrades it. These tasks copy the generated chart, move the CRDs to `files/crds/`, add the template
 * `templates/crds.yaml` that installs them, and package the chart. The tests and the release use this chart.
 *
 * `helmChartName` must match `quarkus.helm.name`, which is `quarkus.kubernetes.name` in `application.yml` by default,
 * and `HELM_CHART_NAME` in `.github/workflows/release.yml`.
 */
val helmChartName = "postgresql-operator"
val helmChartOutputDir = layout.buildDirectory.dir("helm-chart")

val helmChart = tasks.register<Sync>("helmChart") {
    description = "Copies the generated Helm chart and moves the CRDs from crds/ to files/crds/."
    group = "build"

    val generatedChartDir = layout.buildDirectory.dir("helm/kubernetes/$helmChartName")

    dependsOn(tasks.quarkusAppPartsBuild)

    // Without this check, a different chart name makes Gradle copy from a missing directory without an error.
    val generatedChartYaml = generatedChartDir.map { it.file("Chart.yaml") }
    val missingChartMessage =
        "No Helm chart at build/helm/kubernetes/$helmChartName: helmChartName must match quarkus.helm.name"

    doFirst {
        check(generatedChartYaml.get().asFile.isFile) { missingChartMessage }
    }

    from(generatedChartDir) {
        exclude("crds/**")
    }
    from(generatedChartDir.map { it.dir("crds") }) {
        into("files/crds")
    }
    from(layout.projectDirectory.dir("src/main/helm-chart"))
    into(helmChartOutputDir.map { it.dir(helmChartName) })
}

val helmChartPackage = tasks.register<Tar>("helmChartPackage") {
    description = "Packages the Helm chart as a .tgz file, the same as helm package."
    group = "build"

    from(helmChart) {
        into(helmChartName)
    }
    compression = Compression.GZIP
    archiveFileName = "$helmChartName-$version.tgz"
    destinationDirectory = helmChartOutputDir
}

tasks.assemble {
    dependsOn(helmChartPackage)
}

val mockitoAgentProvider = configurations.named("testRuntimeClasspath").map { classpath ->
    classpath.find { it.name.contains("mockito-core") }
}

tasks.withType<Test>().configureEach {
    // Required for the HelmTest
    dependsOn(helmChartPackage)

    jvmArgumentProviders.add(MockitoArgumentProvider(mockitoAgentProvider))
}

class MockitoArgumentProvider(
    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    val agentProvider: Provider<File>
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> {
        val agentFile = agentProvider.orNull
        return if (agentFile != null) {
            listOf("-javaagent:${agentFile.absolutePath}")
        } else {
            emptyList()
        }
    }
}
