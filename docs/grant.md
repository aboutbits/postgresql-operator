# Grant

The `Grant` Custom Resource Definition (CRD) is responsible for managing privileges (GRANT/REVOKE) on PostgreSQL objects.

## Spec

| Field        | Type            | Description                                                                                                                                | Required    | Mutable |
|--------------|-----------------|--------------------------------------------------------------------------------------------------------------------------------------------|-------------|---------|
| `clusterRef` | `ResourceRef`   | Reference to the `ClusterConnection` to use.                                                                                               | Yes         | No      |
| `database`   | `string`        | The database containing the objects.                                                                                                       | Yes         | No      |
| `role`       | `string`        | The role to which privileges are granted. `public` means all roles, see [PUBLIC](#public).                                                 | Yes         | No      |
| `schema`     | `string`        | The schema containing the objects. Required, unless `objectType` is `database`.                                                            | Conditional | No      |
| `objectType` | `string`        | The type of object.                                                                                                                        | Yes         | No      |
| `objects`    | `array[string]` | List of object names. If empty, all objects of this `objectType` will be granted. Required, unless `objectType` is `database` or `schema`. | Conditional | Yes     |
| `privileges` | `array[string]` | List of privileges to grant. An empty list revokes all privileges of the role on the objects.                                              | Yes         | Yes     |

### Object Types

Supported object types:

- `database`
- `routine`
- `schema`
- `sequence`
- `table`
- `type`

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

### Routines

The `objectType` `routine` covers functions, procedures, aggregate functions and window functions.
The only privilege is `execute`.

PostgreSQL allows overloaded routines: two routines with the same name and different argument types.
An entry in `objects` identifies a routine in one of two ways:

- `calc(integer, text)` identifies one overload.
  List only the input arguments (`IN`, `INOUT` and `VARIADIC`); a procedure `p(OUT x integer)` is `p()`.
  PostgreSQL resolves the argument types, so `calc(int4, text)` identifies the same routine.
  The argument types follow the rules of SQL: an unquoted type name is folded to lower case, so write `calc("MyType")` for a mixed-case type.
  The operator looks up an argument type without a schema in the search path of the user of the `ClusterConnection`: by default `pg_catalog`, a schema with the name of that user, and `public`.
  Any other type needs its schema, also a type in the schema of the `Grant`, for example `calc(my_schema.my_type)`.
  A type with its schema, such as `calc(public.my_type)`, always identifies the intended type.
- `calc` identifies the one routine with this name.
  If the name is overloaded, the `Grant` goes to the error status and lists the overloads.

If `objects` is empty, the operator grants the privileges on all routines in the schema.
It checks each overload separately.

### Types

The `objectType` `type` covers user-defined enum, domain, standalone composite, range and base types.
The only privilege is `usage`.
PostgreSQL does not allow privileges on array and multirange types, and the operator does not manage the built-in types of PostgreSQL and the row types of tables, views and other relations.
If `objects` is empty, the operator skips these types.
If `objects` lists one of them, the `Grant` goes to the error status, as for a type that does not exist.

### Owned Objects

The operator does not manage the privileges of a role on the objects that it owns.
It never revokes them, also not on delete, and it does not grant them one by one.
The status message of the `Grant` names at most 100 owned objects, in sorted order.
When the role owns more, the message ends with the number of the others, and the log of the operator lists all of them.
If `objects` is empty, the statement `grant ... on all ... in schema` for tables, sequences and routines also covers the owned objects.

### PUBLIC

The value `public` in `role` means the PostgreSQL pseudo-role `PUBLIC`, which means all roles.

PostgreSQL gives some privileges to `PUBLIC` on each new object (the built-in default privileges):

- `connect` and `temporary` on databases
- `execute` on routines
- `usage` on types

Thus a `Grant` with `execute` on a routine has no effect in practice, until `PUBLIC` loses the privilege.
To revoke a built-in privilege, use a `Grant` for `public` with an empty `privileges` list:

```yaml
apiVersion: postgresql.aboutbits.it/v1
kind: Grant
metadata:
  name: revoke-execute-from-public
spec:
  clusterRef:
    name: my-postgres-connection
  database: my_database
  role: public
  objectType: routine
  schema: public
  objects: []
  privileges: []
```

Only the owner of an object, a superuser, or a role that inherits the owner's privileges can revoke a built-in privilege of `PUBLIC`.
If the admin role cannot, the `Grant` goes to the error status, see [Admin privileges](cluster-connection.md#admin-privileges).

The initial privileges of an object (as in `pg_init_privs`, for example `usage` of `PUBLIC` on the schema `public`) count as built-in privileges too.
The operator revokes a built-in privilege of `PUBLIC` only on the objects that the `Grant` lists, or on all objects when `objects` is empty.
It never revokes a built-in privilege of `PUBLIC` on an unlisted object or on delete:

- A `Grant` for `public` with `objects: [calc]` sets exactly its `privileges` on `calc`.
  On the other routines of the schema, it revokes only the privileges beyond the built-in ones, so `PUBLIC` keeps `execute` there.
- Deleting a `Grant` for `public` revokes only the privileges beyond the built-in ones.
  For example, it revokes `select` on a table, but `PUBLIC` keeps `connect` and `temporary` on the database, `execute` on routines and `usage` on types.
- Deleting a `Grant` does not grant back a built-in privilege that the `Grant` revoked.
  To restore it, create a `Grant` for `public` with this privilege.

New routines and types also get the built-in privileges.
To revoke them on new objects too, use a global [`DefaultPrivilege`](default-privilege.md#public) for `public`.

> [!WARNING]
> A `Grant` manages all privileges of its role on the objects of its `objectType` in its schema, not only on the listed `objects`.
> The operator revokes the privileges of the role on all other objects of that `objectType` in the schema.
> For `public`, it revokes there only the privileges beyond the built-in ones.

### Applied Privileges

The operator reads the privileges again after each grant and revoke.
When PostgreSQL did not apply a change, the `Grant` goes to the error status.
When it did not apply a revoke, the delete of the `Grant` waits too.
The error message lists these privileges, and the grantors of the privileges that stay.
A `Grant` in the error status applies none of its grants and revokes, also not on the objects that pass.
For example, a privilege that you remove from `privileges` stays on all objects until every object passes.
The revokes cover every object of the `objectType` in the schema, not only the listed `objects`.
So a privilege that another role granted on an unlisted object can also block the `Grant`.
If `objects` is empty, the grants cover every object of the `objectType` in the schema too, such as the routines of an extension that another role installed.
So one object that the admin cannot grant on blocks the `Grant`; list the `objects` to leave it out.
See [Admin privileges](cluster-connection.md#admin-privileges) for the privileges that the admin role needs.

### Missing Database

When the database does not exist, the `Grant` goes to the error status with the message `The database does not exist`, and the operator tries again every 60 seconds.
This is often only a matter of order, for example a `Database` that the operator creates in a moment.

When no database with this name exists on the server of the `ClusterConnection`, the delete finishes without a revoke, and the operator logs a warning that names the server.
A dropped database takes its privileges with it. Privileges on a database that was renamed or moved to another server stay.

### ResourceRef (`clusterRef`)

| Field       | Type     | Description                                                                                        | Required |
|-------------|----------|----------------------------------------------------------------------------------------------------|----------|
| `namespace` | `string` | Namespace of the referenced `ClusterConnection`. If not specified, uses the owning CR's namespace. | No       |
| `name`      | `string` | Name of the referenced `ClusterConnection`.                                                        | Yes      |

## Example

```yaml
apiVersion: postgresql.aboutbits.it/v1
kind: Grant
metadata:
  name: grant-select-tables
spec:
  clusterRef:
    name: my-postgres-connection
  database: my_database
  role: my_role
  objectType: table
  schema: public
  objects:
    - my_table
    - another_table
  privileges:
    - select
    - insert
---
apiVersion: postgresql.aboutbits.it/v1
kind: Grant
metadata:
  name: grant-execute-routines
spec:
  clusterRef:
    name: my-postgres-connection
  database: my_database
  role: my_role
  objectType: routine
  schema: public
  objects:
    - my_function
    - my_overloaded_function(integer, text)
  privileges:
    - execute
```

## Official Documentation

- [GRANT](https://www.postgresql.org/docs/current/sql-grant.html)
- [REVOKE](https://www.postgresql.org/docs/current/sql-revoke.html)
