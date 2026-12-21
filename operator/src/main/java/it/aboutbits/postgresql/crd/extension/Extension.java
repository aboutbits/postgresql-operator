package it.aboutbits.postgresql.crd.extension;

import io.fabric8.crd.generator.annotation.AdditionalPrinterColumn;
import io.fabric8.kubernetes.api.model.Namespaced;
import io.fabric8.kubernetes.client.CustomResource;
import io.fabric8.kubernetes.model.annotation.Categories;
import io.fabric8.kubernetes.model.annotation.Group;
import io.fabric8.kubernetes.model.annotation.ShortNames;
import io.fabric8.kubernetes.model.annotation.Version;
import it.aboutbits.postgresql.core.Named;
import org.jspecify.annotations.NullMarked;

@Version("v1")
@Group("postgresql.aboutbits.it")
@ShortNames("pgext")
@Categories("postgresql-operator")
@AdditionalPrinterColumn(name = "Name", jsonPath = ".status.name", type = AdditionalPrinterColumn.Type.STRING)
@AdditionalPrinterColumn(name = "Schema", jsonPath = ".status.schema", type = AdditionalPrinterColumn.Type.STRING)
@AdditionalPrinterColumn(
        name = "Installed Version",
        jsonPath = ".status.installedVersion",
        type = AdditionalPrinterColumn.Type.STRING)
@AdditionalPrinterColumn(
        name = "Default Version",
        jsonPath = ".status.defaultVersion",
        type = AdditionalPrinterColumn.Type.STRING)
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
public class Extension extends CustomResource<ExtensionSpec, ExtensionStatus> implements Namespaced, Named {
    @Override
    public String getName() {
        return getSpec().getName();
    }
}
