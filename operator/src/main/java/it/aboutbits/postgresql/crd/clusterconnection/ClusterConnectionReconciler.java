package it.aboutbits.postgresql.crd.clusterconnection;

import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.ControllerConfiguration;
import io.javaoperatorsdk.operator.api.reconciler.Reconciler;
import io.javaoperatorsdk.operator.api.reconciler.UpdateControl;
import io.quarkiverse.operatorsdk.annotations.AdditionalRBACRules;
import io.quarkiverse.operatorsdk.annotations.RBACRule;
import it.aboutbits.postgresql.core.BaseReconciler;
import it.aboutbits.postgresql.core.CRPhase;
import it.aboutbits.postgresql.core.CRStatus;
import it.aboutbits.postgresql.core.PostgreSQLContextFactory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NullMarked;

@Slf4j
@ControllerConfiguration(name = "postgresqlclusterconnectionreconciler")
@AdditionalRBACRules({
    @RBACRule(
            apiGroups = {""},
            resources = {"secrets"},
            verbs = {"get"})
})
@RequiredArgsConstructor
@NullMarked
public class ClusterConnectionReconciler extends BaseReconciler<ClusterConnection, CRStatus>
        implements Reconciler<ClusterConnection> {
    private final PostgreSQLContextFactory contextFactory;

    @Override
    public UpdateControl<ClusterConnection> reconcile(ClusterConnection resource, Context<ClusterConnection> context) {
        var status = initializeStatus(resource);

        var namespace = resource.getMetadata().getNamespace();
        var name = resource.getMetadata().getName();

        log.info("Reconciling ClusterConnection [resource={}/{}, status.phase={}]", namespace, name, status.getPhase());

        try (var dsl = contextFactory.getDSLContext(resource)) {
            var version = dsl.fetchSingle("select version()").into(String.class);

            status.updatePhase(CRPhase.READY).setMessage(version);

            return UpdateControl.patchStatus(resource);
        } catch (RuntimeException e) {
            return handleError(resource, status, e);
        }
    }

    @Override
    protected CRStatus newStatus() {
        return new CRStatus();
    }
}
