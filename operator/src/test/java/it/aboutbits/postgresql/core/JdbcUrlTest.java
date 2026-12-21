package it.aboutbits.postgresql.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.Driver;

@NullMarked
class JdbcUrlTest {
    @Nested
    class Of {
        @Test
        @DisplayName("When the database name is plain, it should build the URL unchanged")
        void whenPlainDatabaseName_shouldBuildUrl() {
            // given / when
            var url = JdbcUrl.of("db.example.com", 5432, "app_db");

            // then
            assertThat(url).isEqualTo("jdbc:postgresql://db.example.com:5432/app_db");
        }

        @Test
        @DisplayName("When the database name has URL characters, it should encode them")
        void whenDatabaseNameWithUrlCharacters_shouldEncodeThem() {
            // given / when
            var url = JdbcUrl.of("localhost", 5432, "app/db?ssl=false 100%+");

            // then
            assertThat(url).isEqualTo("jdbc:postgresql://localhost:5432/app%2Fdb%3Fssl%3Dfalse%20100%25%2B");
        }

        @ParameterizedTest
        @ValueSource(
                strings = {"app_db", "app/db", "app?sslmode=disable", "100%", "a+b", "a b", "a&b=c", "#db", "ÄÖÜ_db"})
        @DisplayName("When pgJDBC parses the URL, it should read the same database name and no parameter")
        void whenPgJdbcParsesUrl_shouldReadSameDatabaseName(String database) {
            // given
            var url = JdbcUrl.of("localhost", 5432, database);

            // when
            var properties = parse(url);

            // then
            assertThat(properties.getProperty("PGDBNAME")).isEqualTo(database);
            assertThat(properties.getProperty("sslmode")).isNull();
        }

        @Test
        @DisplayName("When parameters are given, pgJDBC should decode each value but not the key")
        void whenParameters_shouldDecodeValuesOnly() {
            // given
            var parameters = new LinkedHashMap<String, String>();
            parameters.put("sslmode", "require");
            parameters.put("application name", "a&b=c");

            // when
            var url = JdbcUrl.of("localhost", 5432, "app?db", parameters);

            // then
            assertThat(url)
                    .isEqualTo(
                            "jdbc:postgresql://localhost:5432/app%3Fdb?sslmode=require&application%20name=a%26b%3Dc");

            var properties = parse(url);
            assertThat(properties.getProperty("PGDBNAME")).isEqualTo("app?db");
            assertThat(properties.getProperty("sslmode")).isEqualTo("require");
            // The URL of the parameters is for the status only: the connection passes them as properties.
            assertThat(properties.getProperty("application%20name")).isEqualTo("a&b=c");
        }

        @Test
        @DisplayName("When there are no parameters, it should build the URL without a query")
        void whenNoParameters_shouldBuildUrlWithoutQuery() {
            // given / when
            var url = JdbcUrl.of("localhost", 5432, "app_db", Map.of());

            // then
            assertThat(url).isEqualTo("jdbc:postgresql://localhost:5432/app_db");
        }
    }

    private static Properties parse(String url) {
        var properties = Driver.parseURL(url, null);

        assertThat(properties).as("pgJDBC parses %s", url).isNotNull();

        return properties;
    }
}
