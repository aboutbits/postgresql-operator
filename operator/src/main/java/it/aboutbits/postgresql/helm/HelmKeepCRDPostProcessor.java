package it.aboutbits.postgresql.helm;

import io.fabric8.crdv2.generator.CRDPostProcessor;
import io.fabric8.kubernetes.api.model.HasMetadata;
import java.util.HashMap;
import org.jspecify.annotations.NullMarked;

/// Adds the annotations `helm.sh/resource-policy: keep`, `argocd.argoproj.io/sync-options: Prune=false` and
/// `argocd.argoproj.io/compare-options: IgnoreExtraneous` to each generated CRD.
///
/// The Helm chart installs the CRDs as templates, so that `helm upgrade` also upgrades them.
/// Helm deletes a template resource on `helm uninstall`, and when `crds.enabled` changes to `false`.
/// A deleted CRD deletes each of its custom resources. When `crds.enabled` changes to `false`, the operator still
/// runs and cleans up their PostgreSQL objects as for any deleted custom resource: the database, schema and extension
/// resources follow their reclaim policy. After `helm uninstall`, no operator runs, and that cleanup blocks the
/// deletion.
/// With `keep`, Helm keeps the CRDs.
///
/// Argo CD does not run `helm upgrade`: it renders the chart and prunes each resource that is no longer in the
/// output. It reads `keep` only when the Application is deleted, so `crds.enabled=false` would prune the CRDs on the
/// next sync. `Prune=false` stops that prune. Argo CD would then still expect to prune the CRDs and show the
/// Application as OutOfSync. `IgnoreExtraneous` leaves a CRD out of the sync status when it is no longer rendered; it
/// has no effect while the chart renders the CRDs.
///
/// Tools other than Helm and Argo CD ignore the annotations.
///
/// `quarkus.operator-sdk.crd.post-processor` registers this class.
/// The Fabric8 CRD generator calls it at build time, before it writes each CRD file.
@NullMarked
public class HelmKeepCRDPostProcessor implements CRDPostProcessor {
    static final String RESOURCE_POLICY_ANNOTATION = "helm.sh/resource-policy";
    static final String RESOURCE_POLICY_KEEP = "keep";
    static final String ARGOCD_SYNC_OPTIONS_ANNOTATION = "argocd.argoproj.io/sync-options";
    static final String ARGOCD_SYNC_OPTIONS_NO_PRUNE = "Prune=false";
    static final String ARGOCD_COMPARE_OPTIONS_ANNOTATION = "argocd.argoproj.io/compare-options";
    static final String ARGOCD_COMPARE_OPTIONS_IGNORE_EXTRANEOUS = "IgnoreExtraneous";

    @Override
    public HasMetadata process(HasMetadata crd, String crdSpecVersion) {
        var metadata = crd.getMetadata();

        //noinspection ConstantConditions
        if (metadata.getAnnotations() == null) {
            metadata.setAnnotations(new HashMap<>());
        }

        metadata.getAnnotations().put(RESOURCE_POLICY_ANNOTATION, RESOURCE_POLICY_KEEP);
        metadata.getAnnotations().put(ARGOCD_SYNC_OPTIONS_ANNOTATION, ARGOCD_SYNC_OPTIONS_NO_PRUNE);
        metadata.getAnnotations().put(ARGOCD_COMPARE_OPTIONS_ANNOTATION, ARGOCD_COMPARE_OPTIONS_IGNORE_EXTRANEOUS);

        return crd;
    }
}
