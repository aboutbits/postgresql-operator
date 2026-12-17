package it.aboutbits.postgresql.helm;

import io.fabric8.crdv2.generator.CRDPostProcessor;
import io.fabric8.kubernetes.api.model.HasMetadata;
import org.jspecify.annotations.NullMarked;

import java.util.HashMap;

/// Adds the annotation `helm.sh/resource-policy: keep` to each generated CRD.
///
/// The Helm chart installs the CRDs as templates, so that `helm upgrade` also upgrades them.
/// Helm deletes a template resource on `helm uninstall`, and when `app.crds.enabled` changes to `false`.
/// A deleted CRD deletes each of its custom resources. When `app.crds.enabled` changes to `false`, the operator still
/// runs and cleans up their PostgreSQL objects as for any deleted custom resource: the database and schema resources
/// follow their reclaim policy. After `helm uninstall`, no operator runs, and that cleanup blocks the deletion.
/// With this annotation, Helm keeps the CRDs.
///
/// Only Helm reads the annotation. It has no effect on the CRDs that `kubectl apply` installs from the release assets.
///
/// `quarkus.operator-sdk.crd.post-processor` registers this class.
/// The Fabric8 CRD generator calls it at build time, before it writes each CRD file.
@NullMarked
public class HelmKeepCRDPostProcessor implements CRDPostProcessor {
    static final String RESOURCE_POLICY_ANNOTATION = "helm.sh/resource-policy";
    static final String RESOURCE_POLICY_KEEP = "keep";

    @Override
    public HasMetadata process(HasMetadata crd, String crdSpecVersion) {
        var metadata = crd.getMetadata();

        //noinspection ConstantConditions
        if (metadata.getAnnotations() == null) {
            metadata.setAnnotations(new HashMap<>());
        }

        metadata.getAnnotations().put(RESOURCE_POLICY_ANNOTATION, RESOURCE_POLICY_KEEP);

        return crd;
    }
}
