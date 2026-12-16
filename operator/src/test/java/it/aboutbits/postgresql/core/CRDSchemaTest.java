package it.aboutbits.postgresql.core;

import io.fabric8.kubernetes.api.model.apiextensions.v1.JSONSchemaProps;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.quarkus.test.junit.QuarkusTest;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
@RequiredArgsConstructor
@NullMarked
class CRDSchemaTest {
    private static final String CRD_GROUP = "postgresql.aboutbits.it";

    private static final Set<String> PRIMITIVE_TYPES = Set.of("boolean", "integer", "number");

    private final KubernetesClient kubernetesClient;

    @Test
    @DisplayName("No boolean or number property of a CRD should be nullable, so that the API server drops a null and the Java default applies")
    void primitiveProperties_areNotNullable() {
        // given
        var crds = kubernetesClient.apiextensions()
                .v1()
                .customResourceDefinitions()
                .list()
                .getItems()
                .stream()
                .filter(crd -> crd.getSpec().getGroup().equals(CRD_GROUP))
                .toList();

        // precondition: the operator applied its CRDs
        assertThat(crds).isNotEmpty();

        // when
        var nullablePrimitives = new ArrayList<String>();
        for (var crd : crds) {
            for (var version : crd.getSpec().getVersions()) {
                collectNullablePrimitives(
                        crd.getSpec().getNames().getKind(),
                        version.getSchema().getOpenAPIV3Schema(),
                        nullablePrimitives
                );
            }
        }

        // then
        assertThat(nullablePrimitives).isEmpty();
    }

    private static void collectNullablePrimitives(
            String path,
            JSONSchemaProps schema,
            List<String> nullablePrimitives
    ) {
        var nullable = schema.getNullable();
        var type = schema.getType();
        if (type != null && PRIMITIVE_TYPES.contains(type) && nullable != null && nullable) {
            nullablePrimitives.add(path);
        }

        Map<String, JSONSchemaProps> properties = schema.getProperties();
        if (properties != null) {
            properties.forEach((name, property) -> collectNullablePrimitives(path + "." + name, property, nullablePrimitives));
        }

        var items = schema.getItems();
        if (items != null && items.getSchema() != null) {
            collectNullablePrimitives(path + "[]", items.getSchema(), nullablePrimitives);
        }

        var additionalProperties = schema.getAdditionalProperties();
        if (additionalProperties != null && additionalProperties.getSchema() != null) {
            collectNullablePrimitives(path + "{}", additionalProperties.getSchema(), nullablePrimitives);
        }
    }
}
