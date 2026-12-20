# ClusterConnection

The `ClusterConnection` Custom Resource Definition (CRD) defines the connection details for a PostgreSQL cluster.  
It specifies the host, port, database, and the credentials to use for administrative operations.

Other Custom Resources (like `Database`, `Role`, `Schema`, `Extension`, `Grant`, `DefaultPrivilege`) reference a specific target PostgreSQL cluster using `clusterRef` on which to execute the operations.

## Spec

| Field                | Type                | Description                                                           | Required | Mutable |
|----------------------|---------------------|-----------------------------------------------------------------------|----------|---------|
| `host`               | `string`            | The hostname of the PostgreSQL instance.                              | Yes      | Yes     |
| `port`               | `integer`           | The port of the PostgreSQL instance (1-65535).                        | Yes      | Yes     |
| `database`           | `string`            | The database to connect to (usually `postgres` for admin operations). | Yes      | Yes     |
| `adminSecretRef`     | `ResourceRef`       | Reference to the Kubernetes Secret containing the admin credentials.  | No       | Yes     |
| `adminSecretFileRef` | `FileRef`           | Reference to a file containing the admin credentials.                 | No       | Yes     |
| `parameters`         | `map[string]string` | Additional connection parameters.                                     | No       | Yes     |

> **Note:** Exactly one of `adminSecretRef` or `adminSecretFileRef` must be provided.

### ResourceRef (`adminSecretRef`)

| Field       | Type     | Description                                                                                        | Required |
|-------------|----------|----------------------------------------------------------------------------------------------------|----------|
| `namespace` | `string` | Namespace of the referenced Kubernetes `Secret`. If not specified, uses the owning CR's namespace. | No       |
| `name`      | `string` | Name of the referenced Kubernetes `Secret`.                                                        | Yes      |

The referenced secret must be of type `kubernetes.io/basic-auth` and contain the keys `username` and `password`.

### FileRef (`adminSecretFileRef`)

Use this option when the credentials should be mounted as a file inside the operator Pod instead of reading a Kubernetes Secret directly.

| Field  | Type     | Description                                                                             | Required |
|--------|----------|-----------------------------------------------------------------------------------------|----------|
| `path` | `string` | The absolute path inside the operator Pod to the file containing the admin credentials. | Yes      |

#### File format

The file must contain JSON with the following fields:

```json
{
  "username": "root",
  "password": "password"
}
```

- `password` **required**
- `username` **required**

#### Mount the credentials file

The file must be accessible inside the operator Pod at the path in `adminSecretFileRef.path`.

The Helm chart exposes the `operator.volumes` and `operator.volumeMounts` values for this.  
Both take the raw Kubernetes syntax, so any volume source that provides a file works.

The value of `adminSecretFileRef.path` is the `mountPath` plus the name of the file. The volume source decides the file name:

| Volume source                    | The file name comes from        |
|----------------------------------|---------------------------------|
| `secret`                         | the key of the Secret           |
| `csi` (Secrets Store CSI driver) | the `objectAlias` of the object |

See [Using a file reference](#using-a-file-reference-adminsecretfileref) in the examples for a complete setup with each volume source.

## Admin privileges

The admin role does not need to be a superuser. This makes the operator usable with managed services such as AWS RDS, Amazon Aurora, Google Cloud SQL, or Azure Database for PostgreSQL, where no superuser is available.

| Custom Resource              | Required privilege of the admin role                                                                                      |
|------------------------------|---------------------------------------------------------------------------------------------------------------------------|
| `ClusterConnection`          | `LOGIN`                                                                                                                   |
| `Role`                       | `CREATEROLE`                                                                                                              |
| `Database`                   | `CREATEDB`, and `SET` on the `owner` role if the `Database` has an `owner`                                                |
| `Schema`, `DefaultPrivilege` | Ownership of, or the matching privileges on, the target objects                                                           |
| `Extension`                  | Create: superuser, or `CREATE` on the database for an extension that its control file marks `trusted`, or only the privileges of the install script for an extension whose control file sets `superuser = false`, plus `CREATE` on the database when its control file names a schema that does not exist yet. Update, move and drop: ownership of the extension. An update also needs a superuser, or `CREATE` on the database for a `trusted` extension, or only the privileges of the update script for `superuser = false`, and a move `CREATE` on the new schema. A move of a `trusted` extension also needs a superuser, as its objects belong to the bootstrap superuser |
| `Grant`                      | Ownership of the target objects, the granted privileges `WITH GRANT OPTION`, or `INHERIT` on their owner role (see below) |

The `owner` of a `Database` is set with `ALTER DATABASE ... OWNER TO`. PostgreSQL requires that the admin can `SET ROLE` to the new owner.  
On PostgreSQL 16 and later, the implicit membership that a `CREATEROLE` admin gets in the roles it creates does not include `SET`. Give the admin `SET` on the owner role in one of these ways:

- `ALTER ROLE <admin> SET createrole_self_grant = 'set, inherit'` before the operator creates the owner role. This applies to new sessions of the admin only.
- `GRANT <owner> TO <admin> WITH SET TRUE` for an owner role that already exists.

A `Grant` on objects that the admin does not own needs more.
PostgreSQL grants a privilege only as a role that holds it with the grant option: the owner of the object, or a role that got it `WITH GRANT OPTION`. A superuser and a role that inherits the owner's privileges act as the owner.
A revoke removes only the grants of that role. A grant that another role made stays.
To remove it, run the revoke as that role: run `SET ROLE <grantor>` as a superuser or as a member of that role, then the `REVOKE`.
On PostgreSQL 16 and later, the membership needs `SET`, for example from `GRANT <grantor> TO <member> WITH SET TRUE`.

Thus a non-superuser admin that does not hold the privileges with the grant option needs `INHERIT` on the owner role for every `Grant` on objects of another owner.
A `Grant` for `public` that revokes a built-in privilege of `PUBLIC` on an object of another owner needs it too, also when the admin holds that privilege with the grant option, because only the owner is the grantor of the built-in privileges of `PUBLIC`:

- On PostgreSQL 16 and later, use `GRANT <owner> TO <admin> WITH INHERIT TRUE`.
- On PostgreSQL 15, `GRANT <owner> TO <admin>` is enough when the admin role has `INHERIT`, which is the default.

Without it, the result depends on the privileges of the admin on the object:

- If the admin holds no privilege on the object, PostgreSQL fails with `permission denied`, and the `Grant` goes to the error status with this error.
- If the admin holds a privilege without the grant option, PostgreSQL grants or revokes nothing and only warns.
  This is the usual case for routines, types and databases, because every role holds the built-in privileges of `PUBLIC` on them, unless the owner revoked them.
  The operator reads the privileges again, and the `Grant` goes to the error status with a list of the privileges that it could not grant or revoke, and with the grantors of the privileges that stay.

In both cases, the `Grant` applies none of its grants and revokes.
When PostgreSQL did not apply a revoke, a delete of the `Grant` waits too.

The master user of the managed services above has `LOGIN`, `CREATEDB`, and `CREATEROLE`. See [Role](role.md#non-superuser-admins) for the limits that apply to a non-superuser admin.

The operator reads role state from the public view `pg_roles`. It does not read `pg_authid` or `pg_shadow`, which these services deny.

## Examples

### Using a Kubernetes Secret (`adminSecretRef`)

```yaml
apiVersion: v1
kind: Secret
metadata:
  name: my-db-secret
type: kubernetes.io/basic-auth
stringData:
  username: postgres
  password: password
```

```yaml
apiVersion: postgresql.aboutbits.it/v1
kind: ClusterConnection
metadata:
  name: my-postgres-connection
spec:
  adminSecretRef:
    name: my-db-secret
  host: localhost
  port: 5432
  database: postgres
  # Example parameters
  parameters:
    ApplicationName: "k8s-operator" # Helps identify this connection in Postgres logs
    #sslmode: "require" # Enforce SSL encryption
    #connectTimeout: "10" # Timeout in seconds for connection attempts
```

### Using a file reference (`adminSecretFileRef`)

```yaml
apiVersion: postgresql.aboutbits.it/v1
kind: ClusterConnection
metadata:
  name: my-postgres-connection
spec:
  adminSecretFileRef:
    path: "/mnt/secrets/db-credentials.json"
  host: localhost
  port: 5432
  database: postgres
  # Example parameters
  parameters:
    ApplicationName: "k8s-operator" # Helps identify this connection in Postgres logs
    #sslmode: "require" # Enforce SSL encryption
    #connectTimeout: "10" # Timeout in seconds for connection attempts
```

The mount that creates `/mnt/secrets/db-credentials.json` depends on the volume source.

#### From a Secret volume

Create the Secret. Its key becomes the file name:

```yaml
apiVersion: v1
kind: Secret
metadata:
  name: db-credentials-secret
stringData:
  db-credentials.json: |
    {
      "username": "root",
      "password": "password"
    }
```

Then mount it through the chart values:

```yaml
operator:
  volumes:
    - name: db-credentials
      secret:
        secretName: db-credentials-secret
  volumeMounts:
    - name: db-credentials
      mountPath: /mnt/secrets
      readOnly: true
```

#### From the Secrets Store CSI driver

Use this option to read the credentials from an external secret store, for example AWS Secrets Manager.

> **Note:** Install the [Secrets Store CSI driver](https://secrets-store-csi-driver.sigs.k8s.io/getting-started/installation) and the [provider](https://secrets-store-csi-driver.sigs.k8s.io/providers) for your secret store first. Neither the operator nor the chart installs them. Without the driver, the operator Pod stays in `ContainerCreating` and reports a failed mount.

The chart does not create the `SecretProviderClass`, so you have to apply it yourself. Its `objectAlias` becomes the file name:

```yaml
apiVersion: secrets-store.csi.x-k8s.io/v1
kind: SecretProviderClass
metadata:
  name: db-credentials
spec:
  provider: aws
  parameters:
    objects: |
      - objectName: "my/db/credentials"
        objectAlias: "db-credentials.json"
```

> **Note:** The `SecretProviderClass` must live in the namespace of the operator.

Then mount it through the chart values:

```yaml
operator:
  volumes:
    - name: db-credentials
      csi:
        driver: secrets-store.csi.k8s.io
        readOnly: true
        volumeAttributes:
          secretProviderClass: db-credentials
  volumeMounts:
    - name: db-credentials
      mountPath: /mnt/secrets
      readOnly: true
```

#### Without the Helm chart

If you deploy the operator directly from the OCI image, set the same `volumes` and `volumeMounts` fields on the Deployment:

```yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: postgresql-operator
spec:
  template:
    spec:
      containers:
        - name: postgresql-operator
          volumeMounts:
            - name: db-credentials
              mountPath: /mnt/secrets
              readOnly: true
      volumes:
        - name: db-credentials
          secret:
            secretName: db-credentials-secret
```
