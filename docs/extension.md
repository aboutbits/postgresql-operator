# Extension

The `Extension` Custom Resource Definition (CRD) is responsible for managing PostgreSQL extensions, such as `pgcrypto`, `hstore` or `postgis`.

PostgreSQL installs an extension per database. The operator runs the SQL commands `CREATE EXTENSION`, `ALTER EXTENSION` and `DROP EXTENSION`.
It does not install the package of an extension on the server, and it does not change server settings such as `shared_preload_libraries`.

## Spec

| Field           | Type          | Description                                                                                                         | Required | Mutable |
|-----------------|---------------|---------------------------------------------------------------------------------------------------------------------|----------|---------|
| `clusterRef`    | `ResourceRef` | Reference to the `ClusterConnection` to use.                                                                        | Yes      | No      |
| `database`      | `string`      | The name of the database in which the extension is installed.                                                       | Yes      | No      |
| `name`          | `string`      | The name of the extension, as `pg_available_extensions` lists it.                                                   | Yes      | No      |
| `schema`        | `string`      | The schema that contains the objects of the extension. See [Schema](#schema).                                       | No       | Yes     |
| `version`       | `string`      | The version of the extension. See [Version](#version).                                                              | No       | Yes     |
| `createCascade` | `boolean`     | Whether the operator also creates the required extensions that are not installed. Default: `false`. See [Required Extensions](#required-extensions). | No       | Yes     |
| `dropCascade`   | `boolean`     | Whether the delete also drops the objects that depend on the extension. Default: `false`. See [Reclaim Policy](#reclaim-policy). | No       | Yes     |
| `reclaimPolicy` | `string`      | The policy for reclaiming the extension when the CR is deleted. Values: `Retain` (Default), `Delete`.               | No       | Yes     |

### ResourceRef (`clusterRef`)

| Field       | Type     | Description                                                                                        | Required |
|-------------|----------|----------------------------------------------------------------------------------------------------|----------|
| `namespace` | `string` | Namespace of the referenced `ClusterConnection`. If not specified, uses the owning CR's namespace. | No       |
| `name`      | `string` | Name of the referenced `ClusterConnection`.                                                        | Yes      |

### Version

- If `version` is set, the operator creates the extension in this version. When the installed version differs, the operator runs `ALTER EXTENSION ... UPDATE TO`, also after a change outside the operator. It finds such a change at its next reconcile: after a change of the `spec` of the resource, a restart of the operator, or by default after 10 hours. A change of a label or an annotation does not start a reconcile.
- If `version` is not set, PostgreSQL uses the default version of the server. Later, the operator does not change the version.
- If `version` is removed later, the extension keeps its installed version.

A new PostgreSQL image often contains a new package of an extension with a new default version. The operator does not update the extension on its own, because an update can change the functions that an application uses.
The status shows the installed and the default version. When they differ and `version` is not set, the message says so.

PostgreSQL updates an extension along the update scripts of its package. When no script path leads from the installed version to `version`, for example for a downgrade, the resource goes to the error status, and the operator changes nothing.
The same happens when the new version requires an extension that is not installed, because `ALTER EXTENSION ... UPDATE` cannot create it. Create an `Extension` resource for it first.

Some extensions allow `ALTER EXTENSION ... UPDATE` only as the first statement of a new session, for example TimescaleDB. The operator reads the catalog before the update in the same session, so such an update fails, and the resource goes to the error status with the message of PostgreSQL.
For such an extension, leave `version` unset, and update it by hand in a new session:

```bash
psql -X -d <database> -c "ALTER EXTENSION timescaledb UPDATE TO '<version>';"
```

The operator then shows the new version in the status. If `version` is set, change it to the new version after the manual update, so that the operator does not try the update again.

### Schema

The control file of an extension decides whether its objects can move to another schema:

| Kind                             | `CREATE EXTENSION ... SCHEMA` | `ALTER EXTENSION ... SET SCHEMA` |
|----------------------------------|-------------------------------|----------------------------------|
| Relocatable, for example `hstore` | Yes                           | Yes                              |
| Relocatable only at create, for example `xml2` | Yes             | No                               |
| Fixed schema, for example `plpgsql` in `pg_catalog` | Only the fixed schema | No                       |

- If `schema` is set, the operator creates the extension in this schema. When the extension is in a different schema, the operator moves it, also after a change outside the operator. It finds such a change at its next reconcile, as for `version`.
  For an extension that cannot move, the resource goes to the error status, and the operator changes nothing. Only a drop and a new create can move such an extension, and only when its control file does not set a fixed schema.
- If `schema` is not set, PostgreSQL uses the fixed schema of the control file, or else the first schema in the search path of the `ClusterConnection` user, usually `public`. Later, the operator does not change the schema.
- If `schema` is removed later, the extension stays in its current schema.

The operator does not create the schema. Use a [Schema](schema.md) resource for it.
When the schema does not exist, the resource goes to the error status and the operator tries again after 60 seconds.

> **Note:** Install an extension only into a schema in which no untrusted role has the `CREATE` privilege.
> See the security notes of [CREATE EXTENSION](https://www.postgresql.org/docs/current/sql-createextension.html).

### Required Extensions

Some extensions require other extensions, for example `earthdistance` requires `cube`. The view `pg_available_extension_versions` lists them in the column `requires`.

- By default, the operator creates the extension only when all required extensions are installed. Otherwise, the resource goes to the error status, and the message lists the missing extensions. Create an `Extension` resource for each of them, or set `createCascade: true`.
- With `createCascade: true`, the operator runs `CREATE EXTENSION ... CASCADE`. PostgreSQL then also creates the missing required extensions, in their default version and in the `schema` of this resource, unless their control file sets a fixed schema.
  No resource manages them, and the delete of this resource does not drop them. An `Extension` resource that you create for one of them later adopts it.

`createCascade` is only used when the operator creates the extension. A change after the create has no effect.

### Reclaim Policy

The `reclaimPolicy` controls what happens to the PostgreSQL extension when the Custom Resource is deleted from Kubernetes.

- `Retain` (Default): The extension remains in the database. Only the Kubernetes Custom Resource is deleted.
- `Delete`: The operator runs `DROP EXTENSION ... RESTRICT`, which drops the extension and all of its objects.

`RESTRICT` fails when other objects depend on the extension, for example a table column of a type of the extension.
The resource then stays in the deleting status, and the message names the dependent objects. To finish the delete, do one of these:

- Set `dropCascade: true`. The operator then runs `DROP EXTENSION ... CASCADE`.
  **Warning:** This also drops the dependent objects, for example every column of the type `geometry` when you drop `postgis`.
- Set `reclaimPolicy: Retain`. The operator then deletes only the resource and keeps the extension.

With `reclaimPolicy: Delete`, when no database with this name exists on the server of the `ClusterConnection`, the delete finishes without `DROP EXTENSION`, and the operator logs a warning that names the server.
A dropped database takes its extension with it. An extension in a database that was renamed or moved to another server stays.

### Missing Database

When the database does not exist, the `Extension` goes to the error status with the message `The database does not exist`, and the operator tries again every 60 seconds.
This is often only a matter of order, for example a `Database` that the operator creates in a moment.

## Existing Extensions

When the extension already exists in the database, the operator adopts it: it does not create it again, and it applies `schema` and `version` as described above.
With `reclaimPolicy: Delete`, the delete of the resource then drops the adopted extension too.

The operator does not detect two `Extension` resources for the same extension in the same database. When their specs differ, they change the extension in turn.

## Checks

Before the operator creates or updates an extension, it checks with `pg_available_extensions` and `pg_available_extension_versions` that the server has the package and the version.
When one is missing, the resource goes to the error status and the operator tries again after 60 seconds, because a new PostgreSQL image can add the package.

The operator does not check privileges. Most extensions need a superuser, unless their control file marks them as `trusted`. Managed services, such as AWS RDS, Google Cloud SQL and Azure, use their own rules to allow extensions.
When the `ClusterConnection` user cannot create the extension, the resource goes to the error status with the message of PostgreSQL.

## Status

| Field              | Description                                                                        |
|--------------------|------------------------------------------------------------------------------------|
| `schema`           | The schema that contains the objects of the installed extension.                   |
| `installedVersion` | The installed version of the extension.                                            |
| `defaultVersion`   | The default version of the extension on the server.                                |

From `1.0.0`, `kubectl get pgext` shows them (before, `kubectl get extensions`) in the columns `Schema`, `Installed Version` and `Default Version`.

## Example

```yaml
apiVersion: postgresql.aboutbits.it/v1
kind: Extension
metadata:
  name: my-extension
spec:
  clusterRef:
    name: my-postgres-connection
  database: my_database
  name: pgcrypto
  schema: extensions
  version: "1.3"
  reclaimPolicy: Retain
```

## Official Documentation

- [CREATE EXTENSION](https://www.postgresql.org/docs/current/sql-createextension.html)
- [ALTER EXTENSION](https://www.postgresql.org/docs/current/sql-alterextension.html)
- [DROP EXTENSION](https://www.postgresql.org/docs/current/sql-dropextension.html)
- [Packaging Related Objects into an Extension](https://www.postgresql.org/docs/current/extend-extensions.html)
- [Additional Supplied Modules and Extensions](https://www.postgresql.org/docs/current/contrib.html)
