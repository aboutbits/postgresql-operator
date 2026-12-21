package it.aboutbits.postgresql.crd.clusterconnection;

import static it.aboutbits.postgresql.core.Constants.CRD_CATEGORY;
import static it.aboutbits.postgresql.core.Constants.CRD_GROUP;
import static it.aboutbits.postgresql.core.Constants.CRD_VERSION;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.fabric8.crd.generator.annotation.AdditionalPrinterColumn;
import io.fabric8.kubernetes.api.model.Namespaced;
import io.fabric8.kubernetes.client.CustomResource;
import io.fabric8.kubernetes.model.annotation.Categories;
import io.fabric8.kubernetes.model.annotation.Group;
import io.fabric8.kubernetes.model.annotation.ShortNames;
import io.fabric8.kubernetes.model.annotation.Version;
import it.aboutbits.postgresql.core.CRStatus;
import it.aboutbits.postgresql.core.JdbcUrl;
import it.aboutbits.postgresql.core.Named;
import org.jspecify.annotations.NullMarked;

@Version(CRD_VERSION)
@Group(CRD_GROUP)
@ShortNames("pgconn")
@Categories(CRD_CATEGORY)
@AdditionalPrinterColumn(name = "Name", jsonPath = ".status.name", type = AdditionalPrinterColumn.Type.STRING)
@AdditionalPrinterColumn(name = "Phase", jsonPath = ".status.phase", type = AdditionalPrinterColumn.Type.STRING)
@AdditionalPrinterColumn(name = "Message", jsonPath = ".status.message", type = AdditionalPrinterColumn.Type.STRING)
@AdditionalPrinterColumn(
        name = "Since",
        jsonPath = ".status.lastPhaseTransitionTime",
        type = AdditionalPrinterColumn.Type.DATE)
@AdditionalPrinterColumn(
        name = "Age",
        jsonPath = ".metadata.creationTimestamp",
        type = AdditionalPrinterColumn.Type.DATE)
@NullMarked
public class ClusterConnection extends CustomResource<ClusterConnectionSpec, CRStatus> implements Namespaced, Named {
    /// The JDBC URL of the maintenance database with the parameters, as the status shows it.
    @Override
    @JsonIgnore
    public String getName() {
        var spec = getSpec();

        return JdbcUrl.of(spec.getHost(), spec.getPort(), spec.getDatabase(), spec.getParameters());
    }
}
