package it.aboutbits.postgresql.crd.clusterconnection;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@NullMarked
class ClusterConnectionTest {
    @Test
    @DisplayName("When the database name and the parameters have URL characters, the name should encode them")
    void getName_whenUrlCharacters_encodesThem() {
        // given
        var parameters = new LinkedHashMap<String, String>();
        parameters.put("sslmode", "require");
        parameters.put("application name", "a&b");

        var spec = new ClusterConnectionSpec();
        spec.setHost("db.example.com");
        spec.setPort(5432);
        spec.setDatabase("my db?x");
        spec.setParameters(parameters);

        var clusterConnection = new ClusterConnection();
        clusterConnection.setSpec(spec);

        // when
        // BaseReconciler writes this name to status.name.
        var name = clusterConnection.getName();

        // then
        assertThat(name)
                .isEqualTo(
                        "jdbc:postgresql://db.example.com:5432/my%20db%3Fx?sslmode=require&application%20name=a%26b");
    }
}
