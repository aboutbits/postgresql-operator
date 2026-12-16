package it.aboutbits.postgresql.crd.role;

import io.fabric8.kubernetes.client.utils.KubernetesSerialization;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@NullMarked
class RoleSpecTest {
    @Test
    @DisplayName("An explicit null for flags should keep the default flags")
    void nullFlags_keepsDefaultFlags() {
        // given
        var json = """
                   {"name":"app","flags":null}
                   """;

        // when
        var spec = new KubernetesSerialization().unmarshal(
                json,
                RoleSpec.class
        );

        // then
        assertThat(spec.getFlags()).isEqualTo(new RoleSpec.Flags());
    }

    @Test
    @DisplayName("An explicit null for a list flag should keep the empty default list")
    void nullListFlags_keepEmptyLists() {
        // given
        var json = """
                   {"name":"app","flags":{"inRole":null,"role":null}}
                   """;

        // when
        var spec = new KubernetesSerialization().unmarshal(
                json,
                RoleSpec.class
        );

        // then
        assertThat(spec.getFlags().getInRole()).isNotNull().isEmpty();
        assertThat(spec.getFlags().getRole()).isNotNull().isEmpty();
    }
}
