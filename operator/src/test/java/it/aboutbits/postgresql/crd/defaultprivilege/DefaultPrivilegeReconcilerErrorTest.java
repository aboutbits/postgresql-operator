package it.aboutbits.postgresql.crd.defaultprivilege;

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
class DefaultPrivilegeReconcilerErrorTest extends DatabaseReconcilerErrorTestBase<
        DefaultPrivilege,
        CRStatus,
        DefaultPrivilegeReconciler
        > {
    private static final String RESOURCE_NAME = "test-default-privilege";

    @Override
    protected DefaultPrivilegeReconciler createReconciler(
            KubernetesClient kubernetesClient,
            PostgreSQLContextFactory contextFactory
    ) {
        return new DefaultPrivilegeReconciler(mock(DefaultPrivilegeService.class), kubernetesClient, contextFactory);
    }

    @Override
    protected void stubCleanupStatementFailure(
            CloseableDSLContext dsl,
            DataAccessException exception
    ) {
        doThrow(exception).when(dsl).transaction(ArgumentMatchers.any(TransactionalRunnable.class));
    }

    @Override
    protected DefaultPrivilege newResource(CRPhase phase) {
        var spec = new DefaultPrivilegeSpec();
        spec.setClusterRef(clusterRef());
        spec.setDatabase(DATABASE);
        spec.setRole("app_role");
        spec.setOwner("app_owner");
        spec.setObjectType(DefaultPrivilegeObjectType.SCHEMA);
        spec.setPrivileges(List.of(Privilege.USAGE));

        var defaultPrivilege = new DefaultPrivilege();
        defaultPrivilege.setMetadata(new ObjectMetaBuilder()
                .withName(RESOURCE_NAME)
                .withNamespace(NAMESPACE)
                .withGeneration(GENERATION)
                .build()
        );
        defaultPrivilege.setSpec(spec);
        defaultPrivilege.setStatus(new CRStatus().updatePhase(phase));

        return defaultPrivilege;
    }

    @Override
    protected String resourceName() {
        return RESOURCE_NAME;
    }
}
