package it.aboutbits.postgresql.core;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import it.aboutbits.postgresql.crd.clusterconnection.ClusterConnection;
import it.aboutbits.postgresql.crd.clusterconnection.ClusterConnectionSpec;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

@EnableKubernetesMockClient(crud = true)
@NullMarked
class KubernetesServiceTest {
    @SuppressWarnings("NullAway.Init")
    KubernetesClient client;

    @TempDir
    Path tempDir;

    private final KubernetesService service =
            new KubernetesService(JsonMapper.builder().build());

    @BeforeEach
    void clearSecrets() {
        client.secrets().inAnyNamespace().delete();
    }

    @Nested
    class GetSecretFileRefCredentials {
        @Test
        @DisplayName("when both username and password present, should return credentials")
        void whenBothUsernameAndPassword_shouldReturnCredentials() throws IOException {
            // given
            var file = tempDir.resolve("secret.json");
            Files.writeString(file, """
                    {"username": "admin", "password": "s3cret"}
                    """);

            var fileRef = new FileRef();
            fileRef.setPath(file.toString());

            // when
            var result = service.getSecretFileRefCredentials(fileRef);

            // then
            assertThat(result.username()).isEqualTo("admin");
            assertThat(result.password()).isEqualTo("s3cret");
        }

        @Test
        @DisplayName("when file has extra keys (AWS Secrets Manager format), should ignore them")
        void whenFileHasExtraKeys_shouldIgnoreThem() throws IOException {
            // given
            var file = tempDir.resolve("secret.json");
            Files.writeString(file, """
                    {
                      "engine": "postgres",
                      "host": "db.example.com",
                      "username": "admin",
                      "password": "s3cret",
                      "dbname": "postgres",
                      "port": 5432
                    }
                    """);

            var fileRef = new FileRef();
            fileRef.setPath(file.toString());

            // when
            var result = service.getSecretFileRefCredentials(fileRef);

            // then
            assertThat(result.username()).isEqualTo("admin");
            assertThat(result.password()).isEqualTo("s3cret");
        }

        @ParameterizedTest(name = "when username {0}, should throw")
        @ValueSource(strings = {"{\"password\": \"s3cret\"}", "{\"username\": null, \"password\": \"s3cret\"}"})
        void whenUsernameMissingOrNull_shouldThrow(String json) throws IOException {
            // given
            var file = tempDir.resolve("secret.json");
            Files.writeString(file, json);

            var fileRef = new FileRef();
            fileRef.setPath(file.toString());

            // when / then
            assertThatThrownBy(() -> service.getSecretFileRefCredentials(fileRef))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("missing required field 'username'");
        }

        @ParameterizedTest(name = "when password {0}, should throw")
        @ValueSource(strings = {"{\"username\": \"admin\"}", "{\"username\": \"admin\", \"password\": null}"})
        void whenPasswordMissingOrNull_shouldThrow(String json) throws IOException {
            // given
            var file = tempDir.resolve("secret.json");
            Files.writeString(file, json);

            var fileRef = new FileRef();
            fileRef.setPath(file.toString());

            // when / then
            assertThatThrownBy(() -> service.getSecretFileRefCredentials(fileRef))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("missing required field 'password'");
        }

        @ParameterizedTest(name = "when field has wrong type {0}, should throw")
        @ValueSource(
                strings = {
                    "{\"username\": {}, \"password\": \"s3cret\"}",
                    "{\"username\": [], \"password\": \"s3cret\"}",
                    "{\"username\": \"admin\", \"password\": {}}",
                    "{\"username\": \"admin\", \"password\": []}"
                })
        void whenFieldHasWrongType_shouldThrow(String json) throws IOException {
            // given
            var file = tempDir.resolve("secret.json");
            Files.writeString(file, json);

            var fileRef = new FileRef();
            fileRef.setPath(file.toString());

            // when / then
            assertThatThrownBy(() -> service.getSecretFileRefCredentials(fileRef))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Failed to read");
        }

        @Test
        @DisplayName("when file not found, should throw")
        void whenFileNotFound_shouldThrow() {
            // given
            var fileRef = new FileRef();
            fileRef.setPath(tempDir.resolve("nonexistent.json").toString());

            // when / then
            assertThatThrownBy(() -> service.getSecretFileRefCredentials(fileRef))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Credentials file not found");
        }

        @Test
        @DisplayName("when invalid JSON, should throw")
        void whenInvalidJson_shouldThrow() throws IOException {
            // given
            var file = tempDir.resolve("secret.json");
            Files.writeString(file, "not valid json {{{");

            var fileRef = new FileRef();
            fileRef.setPath(file.toString());

            // when / then
            assertThatThrownBy(() -> service.getSecretFileRefCredentials(fileRef))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Failed to read");
        }
    }

    @Nested
    class GetSecretRefCredentials {
        @Test
        @DisplayName("when secret exists, should return decoded credentials")
        void whenSecretExists_shouldReturnDecodedCredentials() {
            // given
            var secret = basicAuthSecret("my-ns", "my-secret", "admin", "s3cret");
            client.secrets().inNamespace("my-ns").resource(secret).create();

            // when
            var result = service.getSecretRefCredentials(client, secretRef("my-ns", "my-secret"), "default-ns");

            // then
            assertThat(result.username()).isEqualTo("admin");
            assertThat(result.password()).isEqualTo("s3cret");
        }

        @ParameterizedTest
        @ValueSource(strings = {"\n", "\r\n", "\n\n", "\r"})
        @DisplayName("when the values end with line breaks, should return them without the line breaks")
        void whenValuesEndWithLineBreaks_shouldStripThem(String lineBreak) {
            // given
            // `echo admin | base64` and a text editor add a line break that is not part of the value.
            var secret = basicAuthSecret("my-ns", "my-secret", "admin" + lineBreak, "s3cret" + lineBreak);
            client.secrets().inNamespace("my-ns").resource(secret).create();

            // when
            var result = service.getSecretRefCredentials(client, secretRef("my-ns", "my-secret"), "default-ns");

            // then
            assertThat(result.username()).isEqualTo("admin");
            assertThat(result.password()).isEqualTo("s3cret");
        }

        @Test
        @DisplayName("when a value has a line break or spaces that do not end it, should keep them")
        void whenLineBreakInsideOrSpaces_shouldKeepThem() {
            // given
            var secret = basicAuthSecret("my-ns", "my-secret", " admin ", "s3\ncret ");
            client.secrets().inNamespace("my-ns").resource(secret).create();

            // when
            var result = service.getSecretRefCredentials(client, secretRef("my-ns", "my-secret"), "default-ns");

            // then
            assertThat(result.username()).isEqualTo(" admin ");
            assertThat(result.password()).isEqualTo("s3\ncret ");
        }

        @Test
        @DisplayName("when a value is not ASCII, should decode it as UTF-8")
        void whenValueNotAscii_shouldDecodeUtf8() {
            // given
            var secret = new SecretBuilder()
                    .withNewMetadata()
                    .withNamespace("my-ns")
                    .withName("my-secret")
                    .endMetadata()
                    .withType(KubernetesService.SECRET_TYPE_BASIC_AUTH)
                    .addToData("username", Base64.getEncoder().encodeToString("adm\u00EDn".getBytes(UTF_8)))
                    .addToData("password", Base64.getEncoder().encodeToString("p\u00E4ss\u20AC".getBytes(UTF_8)))
                    .build();
            client.secrets().inNamespace("my-ns").resource(secret).create();

            // when
            var result = service.getSecretRefCredentials(client, secretRef("my-ns", "my-secret"), "default-ns");

            // then
            assertThat(result.username()).isEqualTo("adm\u00EDn");
            assertThat(result.password()).isEqualTo("p\u00E4ss\u20AC");
        }

        @Test
        @DisplayName("when secret not found, should throw")
        void whenSecretNotFound_shouldThrow() {
            // given — no secret created

            // when / then
            assertThatThrownBy(() ->
                            service.getSecretRefCredentials(client, secretRef("my-ns", "my-secret"), "default-ns"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Secret reference not found");
        }

        @Test
        @DisplayName("when secret wrong type, should throw")
        void whenSecretWrongType_shouldThrow() {
            // given
            var secret = new SecretBuilder()
                    .withNewMetadata()
                    .withNamespace("my-ns")
                    .withName("my-secret")
                    .endMetadata()
                    .withType("Opaque")
                    .addToData("password", base64("s3cret"))
                    .build();
            client.secrets().inNamespace("my-ns").resource(secret).create();

            // when / then
            assertThatThrownBy(() ->
                            service.getSecretRefCredentials(client, secretRef("my-ns", "my-secret"), "default-ns"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("wrong type")
                    .hasMessageContaining(
                            "[secret=my-ns/my-secret, actualType=Opaque, expectedType=kubernetes.io/basic-auth]");
        }

        @Test
        @DisplayName("when secret has no data, should throw")
        void whenSecretHasNoData_shouldThrow() {
            // given
            var secret = new SecretBuilder()
                    .withNewMetadata()
                    .withNamespace("my-ns")
                    .withName("my-secret")
                    .endMetadata()
                    .withType(KubernetesService.SECRET_TYPE_BASIC_AUTH)
                    .build();
            client.secrets().inNamespace("my-ns").resource(secret).create();

            // when / then
            assertThatThrownBy(() ->
                            service.getSecretRefCredentials(client, secretRef("my-ns", "my-secret"), "default-ns"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("has no data set");
        }

        @Test
        @DisplayName("when namespace null, should use default namespace")
        void whenNamespaceNull_shouldUseDefaultNamespace() {
            // given
            var secret = basicAuthSecret("default-ns", "my-secret", "admin", "s3cret");
            client.secrets().inNamespace("default-ns").resource(secret).create();

            // when
            var result = service.getSecretRefCredentials(client, secretRef(null, "my-secret"), "default-ns");

            // then
            assertThat(result.username()).isEqualTo("admin");
            assertThat(result.password()).isEqualTo("s3cret");
        }

        @Test
        @DisplayName("when secret has empty data map, should throw")
        void whenSecretHasEmptyDataMap_shouldThrow() {
            // given
            var secret = new SecretBuilder()
                    .withNewMetadata()
                    .withNamespace("my-ns")
                    .withName("my-secret")
                    .endMetadata()
                    .withType(KubernetesService.SECRET_TYPE_BASIC_AUTH)
                    .withData(Map.of())
                    .build();
            client.secrets().inNamespace("my-ns").resource(secret).create();

            // when / then
            assertThatThrownBy(() ->
                            service.getSecretRefCredentials(client, secretRef("my-ns", "my-secret"), "default-ns"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("has no data set");
        }

        @Test
        @DisplayName("when secret has username only (no password), should throw")
        void whenSecretHasUsernameOnly_shouldThrow() {
            // given
            var secret = new SecretBuilder()
                    .withNewMetadata()
                    .withNamespace("my-ns")
                    .withName("my-secret")
                    .endMetadata()
                    .withType(KubernetesService.SECRET_TYPE_BASIC_AUTH)
                    .addToData("username", base64("admin"))
                    .build();
            client.secrets().inNamespace("my-ns").resource(secret).create();

            // when / then
            assertThatThrownBy(() ->
                            service.getSecretRefCredentials(client, secretRef("my-ns", "my-secret"), "default-ns"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("missing required data password");
        }

        @Test
        @DisplayName("when secret has password only (no username), should return null username")
        void whenSecretHasPasswordOnly_shouldReturnNullUsername() {
            // given
            var secret = new SecretBuilder()
                    .withNewMetadata()
                    .withNamespace("my-ns")
                    .withName("my-secret")
                    .endMetadata()
                    .withType(KubernetesService.SECRET_TYPE_BASIC_AUTH)
                    .addToData("password", base64("s3cret"))
                    .build();
            client.secrets().inNamespace("my-ns").resource(secret).create();

            // when
            var result = service.getSecretRefCredentials(client, secretRef("my-ns", "my-secret"), "default-ns");

            // then
            assertThat(result.username()).isNull();
            assertThat(result.password()).isEqualTo("s3cret");
        }
    }

    @Nested
    class GetAdminCredentials {
        @Test
        @DisplayName("when only adminSecretRef set, should delegate to secret ref")
        void whenOnlyAdminSecretRefSet_shouldDelegateToSecretRef() {
            // given
            var secret = basicAuthSecret("my-ns", "my-secret", "admin", "s3cret");
            client.secrets().inNamespace("my-ns").resource(secret).create();

            var spec = new ClusterConnectionSpec();
            spec.setAdminSecretRef(secretRef("my-ns", "my-secret"));

            var clusterConnection = buildClusterConnection(spec, "cr-ns");

            // when
            var result = service.getAdminCredentials(client, clusterConnection);

            // then
            assertThat(result.username()).isEqualTo("admin");
            assertThat(result.password()).isEqualTo("s3cret");
        }

        @Test
        @DisplayName("when only adminSecretFileRef set, should delegate to file ref")
        void whenOnlyAdminSecretFileRefSet_shouldDelegateToFileRef() throws IOException {
            // given
            var file = tempDir.resolve("secret.json");
            Files.writeString(file, """
                    {"username": "file-admin", "password": "file-s3cret"}
                    """);

            var fileRef = new FileRef();
            fileRef.setPath(file.toString());

            var spec = new ClusterConnectionSpec();
            spec.setAdminSecretFileRef(fileRef);

            var clusterConnection = buildClusterConnection(spec, "cr-ns");

            // when
            var result = service.getAdminCredentials(client, clusterConnection);

            // then
            assertThat(result.username()).isEqualTo("file-admin");
            assertThat(result.password()).isEqualTo("file-s3cret");
        }

        @Test
        @DisplayName("when adminSecretRef missing username, should throw with message not NPE")
        void whenAdminSecretRefMissingUsername_shouldThrowWithMessage() {
            // given
            var secret = new SecretBuilder()
                    .withNewMetadata()
                    .withNamespace("my-ns")
                    .withName("my-secret")
                    .endMetadata()
                    .withType(KubernetesService.SECRET_TYPE_BASIC_AUTH)
                    .addToData("password", base64("s3cret"))
                    .build();
            client.secrets().inNamespace("my-ns").resource(secret).create();

            var spec = new ClusterConnectionSpec();
            spec.setAdminSecretRef(secretRef("my-ns", "my-secret"));

            var clusterConnection = buildClusterConnection(spec, "cr-ns");

            // when / then
            assertThatThrownBy(() -> service.getAdminCredentials(client, clusterConnection))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("missing required data username");
        }

        @Test
        @DisplayName("when neither ref set, should throw")
        void whenNeitherRefSet_shouldThrow() {
            // given
            var spec = new ClusterConnectionSpec();

            var clusterConnection = buildClusterConnection(spec, "cr-ns");

            // when / then
            assertThatThrownBy(() -> service.getAdminCredentials(client, clusterConnection))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Exactly one of");
        }
    }

    private static ClusterConnection buildClusterConnection(ClusterConnectionSpec spec, String namespace) {
        var meta = new ObjectMeta();
        meta.setNamespace(namespace);

        var clusterConnection = new ClusterConnection();
        clusterConnection.setSpec(spec);
        clusterConnection.setMetadata(meta);

        return clusterConnection;
    }

    private static ResourceRef secretRef(@Nullable String namespace, String name) {
        var ref = new ResourceRef();
        ref.setNamespace(namespace);
        ref.setName(name);
        return ref;
    }

    private static Secret basicAuthSecret(String namespace, String name, @Nullable String username, String password) {
        var builder = new SecretBuilder()
                .withNewMetadata()
                .withNamespace(namespace)
                .withName(name)
                .endMetadata()
                .withType(KubernetesService.SECRET_TYPE_BASIC_AUTH)
                .addToData("password", base64(password));
        if (username != null) {
            builder.addToData("username", base64(username));
        }
        return builder.build();
    }

    private static String base64(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(Charset.defaultCharset()));
    }
}
