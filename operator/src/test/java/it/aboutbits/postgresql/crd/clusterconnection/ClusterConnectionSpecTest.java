package it.aboutbits.postgresql.crd.clusterconnection;

import io.fabric8.kubernetes.client.utils.KubernetesSerialization;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@NullMarked
class ClusterConnectionSpecTest {
    @Test
    @DisplayName("An explicit null for parameters should keep the empty default map")
    void nullParameters_keepsEmptyMap() {
        // given
        var json = """
                   {"host":"localhost","port":5432,"parameters":null}
                   """;

        // when
        var spec = new KubernetesSerialization().unmarshal(
                json,
                ClusterConnectionSpec.class
        );

        // then
        assertThat(spec.getParameters()).isNotNull().isEmpty();
    }
}
