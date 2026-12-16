package it.aboutbits.postgresql._support.testdata.persisted;

import io.fabric8.kubernetes.client.KubernetesClient;
import it.aboutbits.postgresql._support.testdata.persisted.creator.ClusterConnectionCreate;
import it.aboutbits.postgresql._support.testdata.persisted.creator.DatabaseCreate;
import it.aboutbits.postgresql._support.testdata.persisted.creator.DefaultPrivilegeCreate;
import it.aboutbits.postgresql._support.testdata.persisted.creator.ExtensionCreate;
import it.aboutbits.postgresql._support.testdata.persisted.creator.GrantCreate;
import it.aboutbits.postgresql._support.testdata.persisted.creator.RoleCreate;
import it.aboutbits.postgresql._support.testdata.persisted.creator.SchemaCreate;
import it.aboutbits.postgresql._support.testdata.persisted.creator.SecretRefCreate;
import jakarta.enterprise.context.ApplicationScoped;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jspecify.annotations.NullMarked;

import java.net.URI;

@ApplicationScoped
@RequiredArgsConstructor
@NullMarked
public class Given {
    private final KubernetesClient kubernetesClient;

    @ConfigProperty(name = "quarkus.datasource.devservices.username")
    private final String username;

    @ConfigProperty(name = "quarkus.datasource.devservices.password")
    private final String password;

    @ConfigProperty(name = "quarkus.datasource.jdbc.url")
    private final String jdbcUrl;

    DBConnectionDetails dbConnectionDetails() {
        return new DBConnectionDetails(
                parsePortFromJdbcUrl(jdbcUrl),
                username,
                password
        );
    }

    public One one() {
        return new One(this);
    }

    public Many many(int numberOfItems) {
        return new Many(numberOfItems, this);
    }

    public class One extends Item {
        One(Given given) {
            super(1, given);
        }
    }

    public class Many extends Item {
        Many(int numberOfItems, Given given) {
            super(numberOfItems, given);
        }
    }

    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    public abstract class Item {
        private final int numberOfItems;
        private final Given given;

        @SuppressWarnings("unused")
        public Item describedAs(String description) {
            return this;
        }

        public SecretRefCreate secretRef() {
            return new SecretRefCreate(
                    numberOfItems,
                    kubernetesClient
            );
        }

        public ClusterConnectionCreate clusterConnection() {
            return new ClusterConnectionCreate(
                    numberOfItems,
                    given,
                    kubernetesClient,
                    dbConnectionDetails()
            );
        }

        public RoleCreate role() {
            return new RoleCreate(
                    numberOfItems,
                    given,
                    kubernetesClient
            );
        }

        public DatabaseCreate database() {
            return new DatabaseCreate(
                    numberOfItems,
                    given,
                    kubernetesClient
            );
        }

        public SchemaCreate schema() {
            return new SchemaCreate(
                    numberOfItems,
                    given,
                    kubernetesClient
            );
        }

        public ExtensionCreate extension() {
            return new ExtensionCreate(
                    numberOfItems,
                    given,
                    kubernetesClient
            );
        }

        public GrantCreate grant() {
            return new GrantCreate(
                    numberOfItems,
                    given,
                    kubernetesClient
            );
        }

        public DefaultPrivilegeCreate defaultPrivilege() {
            return new DefaultPrivilegeCreate(
                    numberOfItems,
                    given,
                    kubernetesClient
            );
        }
    }

    public record DBConnectionDetails(
            int port,
            String username,
            String password
    ) {
    }

    private static int parsePortFromJdbcUrl(String url) {
        // Typical format: jdbc:postgresql://localhost:5432/db
        // We strip "jdbc:" so URI.create can handle the "postgresql://..." part
        return URI.create(
                url.replace("jdbc:", "")
        ).getPort();
    }
}
