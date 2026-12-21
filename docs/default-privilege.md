# DefaultPrivilege

The `DefaultPrivilege` Custom Resource Definition (CRD) manages default privileges (ALTER DEFAULT PRIVILEGES) for objects created in the future.

## Spec

| Field        | Type            | Description                                                                                                                                                                                                                                   | Required    | Mutable |
|--------------|-----------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------|---------|
| `clusterRef` | `ResourceRef`   | Reference to the `ClusterConnection` to use.                                                                                                                                                                                                  | Yes         | No      |
| `database`   | `string`        | The database where default privileges apply.                                                                                                                                                                                                  | Yes         | No      |
| `role`       | `string`        | The role to which default privileges are granted. `public` means all roles, see [PUBLIC](#public).                                                                                                                                            | Yes         | No      |
| `owner`      | `string`        | The role that owns the objects (the creator). Default privileges apply to objects created by this role. It cannot be `public`.                                                                                                                | Yes         | No      |
| `schema`     | `string`        | The schema where default privileges apply. If not set, they are global. Not allowed for `schema`.                                                                                                                                             | No          | No      |
| `objectType` | `string`        | The type of object.                                                                                                                                                                                                                           | Yes         | No      |
| `privileges` | `array[string]` | List of privileges to grant. An empty list revokes all default privileges of the role in the scope of this `DefaultPrivilege`: its schema, or global without a schema. With a schema, the global ones (built-in if none are set) still apply. | Yes         | Yes     |

### Object Types

Supported object types:

- `routine`: functions, procedures, aggregate functions and window functions
- `schema`
- `sequence`
- `table`
- `type`: all types and domains

### Privileges

Supported privileges depend on the `objectType`:

- `connect`
- `create`
- `delete`
- `execute`
- `insert`
- `maintain`
- `references`
- `select`
- `temporary`
- `trigger`
- `truncate`
- `update`
- `usage`

### Owner as Role

If `role` is the `owner`, the operator does not manage the default privileges of the owner on its own new objects.
PostgreSQL gives an owner all privileges on its own new objects by default.
The `DefaultPrivilege` goes to the READY status with a message, and it changes nothing, also on delete.

### Global Default Privileges

If `schema` is not set, the default privileges are global: they apply to the new objects of the `owner` in all schemas.
PostgreSQL adds the default privileges of a schema to the global default privileges.
A default privilege of a schema cannot revoke a global default privilege.

### PUBLIC

The value `public` in `role` means the PostgreSQL pseudo-role `PUBLIC`, which means all roles.

PostgreSQL gives `execute` on new routines and `usage` on new types to `PUBLIC` (the built-in global default privileges).
Only a global `DefaultPrivilege` can revoke them.
Use an empty `privileges` list:

```yaml
apiVersion: postgresql.aboutbits.it/v1
kind: DefaultPrivilege
metadata:
  name: revoke-execute-on-new-routines-from-public
spec:
  clusterRef:
    name: my-postgres-connection
  database: my_database
  role: public
  owner: app_user
  objectType: routine
  privileges: []
```

Deleting a `DefaultPrivilege` revokes its privileges.
Deleting a global `DefaultPrivilege` for `public` never revokes the built-in default privileges: it revokes only the privileges beyond them.
Deleting a `DefaultPrivilege` does not grant back a built-in default privilege that it revoked.
To restore it, create a global `DefaultPrivilege` for `public` with this privilege.

> [!NOTE]
> While a revoked built-in default privilege stays in place, PostgreSQL cannot drop the `owner` role.
> To delete that `Role`, first delete every `DefaultPrivilege` of the owner, then restore the built-in default privileges in PostgreSQL (for example `alter default privileges for role <owner> grant execute on routines to public`), and delete the `Role` last.

### Missing Database

When the database does not exist, the `DefaultPrivilege` goes to the error status with the message `The database does not exist`, and the operator tries again every 60 seconds.
This is often only a matter of order, for example a `Database` that the operator creates in a moment.

When no database with this name exists on the server of the `ClusterConnection`, the delete finishes without a revoke, and the operator logs a warning that names the server.
A dropped database takes its default privileges with it. Default privileges on a database that was renamed or moved to another server stay.

### ResourceRef (`clusterRef`)

| Field       | Type     | Description                                                                                        | Required |
|-------------|----------|----------------------------------------------------------------------------------------------------|----------|
| `namespace` | `string` | Namespace of the referenced `ClusterConnection`. If not specified, uses the owning CR's namespace. | No       |
| `name`      | `string` | Name of the referenced `ClusterConnection`.                                                        | Yes      |

## Example

```yaml
apiVersion: postgresql.aboutbits.it/v1
kind: DefaultPrivilege
metadata:
  name: default-privileges-tables
spec:
  clusterRef:
    name: my-postgres-connection
  database: my_database
  role: read_only_role
  owner: app_user
  objectType: table
  schema: public
  privileges:
    - select
```

## Official Documentation

- [ALTER DEFAULT PRIVILEGES](https://www.postgresql.org/docs/current/sql-alterdefaultprivileges.html)
