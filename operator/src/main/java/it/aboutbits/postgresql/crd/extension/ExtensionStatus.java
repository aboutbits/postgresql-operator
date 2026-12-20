package it.aboutbits.postgresql.crd.extension;

import it.aboutbits.postgresql.core.CRStatus;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@Getter
@Setter
@Accessors(chain = true)
@NullMarked
public class ExtensionStatus extends CRStatus {
    /// The schema that contains the objects of the installed extension.
    private @Nullable String schema = null;

    /// The `extversion` of the extension in `pg_extension`, which `ALTER EXTENSION ... UPDATE` changes.
    private @Nullable String installedVersion = null;

    /// The default version of the extension on the server. It changes when the server gets a new package of the
    /// extension.
    private @Nullable String defaultVersion = null;
}
