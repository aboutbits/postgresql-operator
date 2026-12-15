# DefaultPrivilege

The `DefaultPrivilege` Custom Resource Definition (CRD) manages default privileges (ALTER DEFAULT PRIVILEGES) for objects created in the future.

## Spec

| Field        | Type            | Description                                                                                             | Required    | Mutable |
|--------------|-----------------|---------------------------------------------------------------------------------------------------------|-------------|---------|
| `clusterRef` | `ResourceRef`   | Reference to the `ClusterConnection` to use.                                                            | Yes         | Yes     |
| `database`   | `string`        | The database where default privileges apply.                                                            | Yes         | No      |
| `role`       | `string`        | The role to which default privileges are granted.                                                       | Yes         | No      |
| `owner`      | `string`        | The role that owns the objects (the creator). Default privileges apply to objects created by this role. | Yes         | No      |
| `schema`     | `string`        | The schema where default privileges apply. Required, unless `objectType` is `schema`.                   | Conditional | No      |
| `objectType` | `string`        | The type of object.                                                                                     | Yes         | No      |
| `privileges` | `array[string]` | List of privileges to grant.                                                                            | Yes         | Yes     |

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
