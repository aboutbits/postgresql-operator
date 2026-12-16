package it.aboutbits.postgresql.crd.extension;

import jakarta.inject.Singleton;
import org.jooq.DSLContext;
import org.jooq.QueryPart;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static it.aboutbits.postgresql.core.SQLUtil.concatenateQueryPartsWithSpaces;
import static it.aboutbits.postgresql.core.infrastructure.persistence.Tables.PG_AVAILABLE_EXTENSIONS;
import static it.aboutbits.postgresql.core.infrastructure.persistence.Tables.PG_AVAILABLE_EXTENSION_VERSIONS;
import static it.aboutbits.postgresql.core.infrastructure.persistence.Tables.PG_EXTENSION;
import static it.aboutbits.postgresql.core.infrastructure.persistence.Tables.PG_EXTENSION_UPDATE_PATHS;
import static it.aboutbits.postgresql.core.infrastructure.persistence.Tables.PG_NAMESPACE;
import static org.jooq.impl.DSL.inline;
import static org.jooq.impl.DSL.keyword;
import static org.jooq.impl.DSL.query;
import static org.jooq.impl.DSL.quotedName;
import static org.jooq.impl.DSL.selectOne;
import static org.jooq.impl.DSL.sql;

@Singleton
@NullMarked
public class ExtensionService {
    /// The installed extension with the given name, or empty if it is not installed in the current database.
    public Optional<InstalledExtension> fetchInstalledExtension(
            DSLContext tx,
            String name
    ) {
        /*
         * select n.nspname, e.extversion, e.extrelocatable
         * from pg_catalog.pg_extension e
         *   join pg_catalog.pg_namespace n on n.oid = e.extnamespace
         * where e.extname = '<name>'
         */
        return tx.select(
                        PG_NAMESPACE.NSPNAME,
                        PG_EXTENSION.EXTVERSION,
                        PG_EXTENSION.EXTRELOCATABLE
                )
                .from(PG_EXTENSION)
                .join(PG_NAMESPACE).on(PG_NAMESPACE.OID.eq(PG_EXTENSION.EXTNAMESPACE))
                .where(PG_EXTENSION.EXTNAME.eq(name))
                .fetchOptional(record -> new InstalledExtension(
                        record.get(PG_NAMESPACE.NSPNAME),
                        record.get(PG_EXTENSION.EXTVERSION),
                        record.get(PG_EXTENSION.EXTRELOCATABLE)
                ));
    }

    /// The extension on the server with its default version, or empty if the server has no package for it.
    public Optional<AvailableExtension> fetchAvailableExtension(
            DSLContext tx,
            String name
    ) {
        /*
         * select default_version
         * from pg_catalog.pg_available_extensions
         * where name = '<name>'
         */
        return tx.select(PG_AVAILABLE_EXTENSIONS.DEFAULT_VERSION)
                .from(PG_AVAILABLE_EXTENSIONS)
                .where(PG_AVAILABLE_EXTENSIONS.NAME.eq(name))
                .fetchOptional(record -> new AvailableExtension(
                        record.get(PG_AVAILABLE_EXTENSIONS.DEFAULT_VERSION)
                ));
    }

    /// The versions of the extension on the server, sorted by their names.
    public List<String> fetchAvailableVersions(
            DSLContext tx,
            String name
    ) {
        /*
         * select version
         * from pg_catalog.pg_available_extension_versions
         * where name = '<name>'
         * order by version
         */
        return tx.select(PG_AVAILABLE_EXTENSION_VERSIONS.VERSION)
                .from(PG_AVAILABLE_EXTENSION_VERSIONS)
                .where(PG_AVAILABLE_EXTENSION_VERSIONS.NAME.eq(name))
                .orderBy(PG_AVAILABLE_EXTENSION_VERSIONS.VERSION)
                .fetch(PG_AVAILABLE_EXTENSION_VERSIONS.VERSION)
                .stream()
                .<String>mapMulti((version, downstream) -> {
                    if (version != null) {
                        downstream.accept(version);
                    }
                })
                .toList();
    }

    /// The extensions that a version of the extension requires, or empty if the server has no such version.
    public Optional<AvailableVersion> fetchAvailableVersion(
            DSLContext tx,
            String name,
            String version
    ) {
        /*
         * select requires
         * from pg_catalog.pg_available_extension_versions
         * where name = '<name>'
         *   and version = '<version>'
         */
        return tx.select(PG_AVAILABLE_EXTENSION_VERSIONS.REQUIRES)
                .from(PG_AVAILABLE_EXTENSION_VERSIONS)
                .where(
                        PG_AVAILABLE_EXTENSION_VERSIONS.NAME.eq(name),
                        PG_AVAILABLE_EXTENSION_VERSIONS.VERSION.eq(version)
                )
                .fetchOptional(record -> {
                    var requires = record.get(PG_AVAILABLE_EXTENSION_VERSIONS.REQUIRES);

                    return new AvailableVersion(
                            requires == null ? Set.of() : Set.copyOf(Arrays.asList(requires))
                    );
                });
    }

    /// Whether the update scripts of the extension lead from the installed version to the target version.
    public boolean hasUpdatePath(
            DSLContext tx,
            String name,
            String sourceVersion,
            String targetVersion
    ) {
        /*
         * select exists (
         *   select 1
         *   from pg_catalog.pg_extension_update_paths('<name>')
         *   where source = '<source_version>'
         *     and target = '<target_version>'
         *     and path is not null
         * )
         */
        var updatePaths = PG_EXTENSION_UPDATE_PATHS(name);

        return tx.fetchExists(selectOne()
                .from(updatePaths)
                .where(
                        updatePaths.SOURCE.eq(sourceVersion),
                        updatePaths.TARGET.eq(targetVersion),
                        updatePaths.PATH.isNotNull()
                )
        );
    }

    /// The names of the given extensions that are not installed in the current database, sorted.
    public List<String> findNotInstalledExtensions(
            DSLContext tx,
            Collection<String> names
    ) {
        if (names.isEmpty()) {
            return List.of();
        }

        /*
         * select extname
         * from pg_catalog.pg_extension
         * where extname in ('<name_1>', '<name_2>', ...)
         */
        var installed = Set.copyOf(tx.select(PG_EXTENSION.EXTNAME)
                .from(PG_EXTENSION)
                .where(PG_EXTENSION.EXTNAME.in(names))
                .fetch(PG_EXTENSION.EXTNAME)
        );

        return names.stream()
                .filter(name -> !installed.contains(name))
                .sorted()
                .toList();
    }

    public void createExtension(
            DSLContext tx,
            ExtensionSpec spec
    ) {
        var schema = spec.getSchema();
        var version = spec.getVersion();

        // create extension <name> [schema <schema>] [version '<version>'] [cascade]
        var parts = new ArrayList<QueryPart>(5);

        parts.add(sql("create extension {0}", quotedName(spec.getName())));

        if (schema != null) {
            parts.add(sql("schema {0}", quotedName(schema)));
        }

        if (version != null) {
            parts.add(sql("version {0}", inline(version)));
        }

        if (spec.isCreateCascade()) {
            parts.add(keyword("cascade"));
        }

        tx.execute(query("{0}", concatenateQueryPartsWithSpaces(parts)));
    }

    public void updateExtension(
            DSLContext tx,
            ExtensionSpec spec,
            String version
    ) {
        tx.execute(query(
                "alter extension {0} update to {1}",
                quotedName(spec.getName()),
                inline(version)
        ));
    }

    public void changeExtensionSchema(
            DSLContext tx,
            ExtensionSpec spec,
            String schema
    ) {
        tx.execute(query(
                "alter extension {0} set schema {1}",
                quotedName(spec.getName()),
                quotedName(schema)
        ));
    }

    public void dropExtension(
            DSLContext tx,
            ExtensionSpec spec
    ) {
        tx.execute(query(
                "drop extension if exists {0} {1}",
                quotedName(spec.getName()),
                keyword(spec.isDropCascade() ? "cascade" : "restrict")
        ));
    }

    /// An extension as `pg_extension` records it.
    ///
    /// @param schema      the schema that contains the objects of the extension
    /// @param version     the installed version
    /// @param relocatable whether `alter extension ... set schema` can move the extension
    public record InstalledExtension(
            String schema,
            String version,
            boolean relocatable
    ) {
    }

    /// An extension as `pg_available_extensions` lists it.
    ///
    /// @param defaultVersion the default version of the control file, or `null` if it has none
    public record AvailableExtension(
            @Nullable String defaultVersion
    ) {
    }

    /// A version of an extension as `pg_available_extension_versions` lists it.
    ///
    /// @param requires the names of the extensions that this version requires
    public record AvailableVersion(
            Set<String> requires
    ) {
    }
}
