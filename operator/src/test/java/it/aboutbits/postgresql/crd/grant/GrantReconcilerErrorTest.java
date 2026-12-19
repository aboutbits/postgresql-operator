package it.aboutbits.postgresql.crd.grant;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import it.aboutbits.postgresql._support.DatabaseReconcilerErrorTestBase;
import it.aboutbits.postgresql.core.CRPhase;
import it.aboutbits.postgresql.core.CRStatus;
import it.aboutbits.postgresql.core.PostgreSQLContextFactory;
import it.aboutbits.postgresql.core.Privilege;
import org.jooq.CloseableDSLContext;
import org.jooq.TransactionalRunnable;
import org.jooq.exception.DataAccessException;
import org.jspecify.annotations.NullMarked;
import org.mockito.ArgumentMatchers;

import java.util.List;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

@NullMarked
class GrantReconcilerErrorTest extends DatabaseReconcilerErrorTestBase<Grant, CRStatus, GrantReconciler> {
    private static final String RESOURCE_NAME = "test-grant";

    @Override
    protected GrantReconciler createReconciler(
            KubernetesClient kubernetesClient,
            PostgreSQLContextFactory contextFactory
    ) {
        return new GrantReconciler(mock(GrantService.class), kubernetesClient, contextFactory);
    }

    @Override
    protected void stubCleanupStatementFailure(
            CloseableDSLContext dsl,
            DataAccessException exception
    ) {
        doThrow(exception).when(dsl).transaction(ArgumentMatchers.any(TransactionalRunnable.class));
    }

    @Override
    protected Grant newResource(CRPhase phase) {
        var spec = new GrantSpec();
        spec.setClusterRef(clusterRef());
        spec.setDatabase(DATABASE);
        spec.setRole("app_role");
        spec.setObjectType(GrantObjectType.DATABASE);
        spec.setPrivileges(List.of(Privilege.CONNECT));

        var grant = new Grant();
        grant.setMetadata(new ObjectMetaBuilder()
                .withName(RESOURCE_NAME)
                .withNamespace(NAMESPACE)
                .withGeneration(GENERATION)
                .build()
        );
        grant.setSpec(spec);
        grant.setStatus(new CRStatus().updatePhase(phase));

        return grant;
    }

    @Override
    protected String resourceName() {
        return RESOURCE_NAME;
    }
}
