package it.aboutbits.postgresql.core;

import org.jspecify.annotations.NullMarked;

/// The API group, the version and the `kubectl` category of all CRDs of the operator.
@NullMarked
public final class Constants {
    public static final String CRD_GROUP = "postgresql.aboutbits.it";
    public static final String CRD_VERSION = "v1";
    public static final String CRD_CATEGORY = "postgresql-operator";

    private Constants() {}
}
