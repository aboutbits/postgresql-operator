package it.aboutbits.postgresql.crd.schema;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import it.aboutbits.postgresql._support.DatabaseReconcilerErrorTestBase;
import it.aboutbits.postgresql.core.CRPhase;
import it.aboutbits.postgresql.core.CRStatus;
import it.aboutbits.postgresql.core.PostgreSQLContextFactory;
import it.aboutbits.postgresql.core.ReclaimPolicy;
import org.jooq.CloseableDSLContext;
import org.jooq.exception.DataAccessException;
import org.jspecify.annotations.NullMarked;
import org.mockito.ArgumentMatchers;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

@NullMarked
class SchemaReconcilerErrorTest extends DatabaseReconcilerErrorTestBase<Schema, CRStatus, SchemaReconciler> {
    private static final String RESOURCE_NAME = "test-schema";

    @SuppressWarnings("NullAway.Init")
    private SchemaService schemaService;

    @Override
    protected SchemaReconciler createReconciler(
            KubernetesClient kubernetesClient,
            PostgreSQLContextFactory contextFactory
    ) {
        schemaService = mock(SchemaService.class);

        return new SchemaReconciler(schemaService, kubernetesClient, contextFactory);
    }

    @Override
    protected void stubCleanupStatementFailure(
            CloseableDSLContext dsl,
            DataAccessException exception
    ) {
        doThrow(exception).when(schemaService).dropSchema(ArgumentMatchers.eq(dsl), ArgumentMatchers.any(SchemaSpec.class));
    }

    @Override
    protected Schema newResource(CRPhase phase) {
        var spec = new SchemaSpec();
        spec.setClusterRef(clusterRef());
        spec.setDatabase(DATABASE);
        spec.setName("app_schema");
        spec.setReclaimPolicy(ReclaimPolicy.DELETE);

        var schema = new Schema();
        schema.setMetadata(new ObjectMetaBuilder()
                .withName(RESOURCE_NAME)
                .withNamespace(NAMESPACE)
                .withGeneration(GENERATION)
                .build()
        );
        schema.setSpec(spec);
        schema.setStatus(new CRStatus().updatePhase(phase));

        return schema;
    }

    @Override
    protected String resourceName() {
        return RESOURCE_NAME;
    }
}
