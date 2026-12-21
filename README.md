# AboutBits PostgreSQL Operator

AboutBits PostgreSQL Operator is a Kubernetes operator that helps you manage PostgreSQL databases, schemas, extensions, roles (users), and privileges in a declarative way using Custom Resource Definitions (CRDs).

## Compatibility

| Component      | Supported Versions |
|----------------|--------------------|
| **PostgreSQL** | 15, 16, 17, 18, 19 |
| **Kubernetes** | 1.30+              |

> **Note:** Kubernetes 1.30+ is required: the CRDs use CEL validations, and from 1.30 the API server lets an unchanged field that breaks a newer rule pass (validation ratcheting). The Helm chart enforces `>=1.30.0-0`. On Kubernetes 1.30 to 1.32, keep the feature gate `CRDValidationRatcheting` on, which is the default. Tests run against K3s 1.35.

The admin role used by the operator does not need to be a superuser.  
Managed services such as AWS RDS, Amazon Aurora, Google Cloud SQL, and Azure Database for PostgreSQL are supported.  
See [Admin privileges](docs/cluster-connection.md#admin-privileges).

## Architecture

```text
┌──────────────────────────────────────────────────────────────────────────┐
│                            Kubernetes Cluster                            │
│  ┌────────────────────────┐   ┌────────────────────────────────────────┐ │
│  │ PostgreSQL             │   │          PostgreSQL Operator           │ │
│  │ Operator CRDs          │──▶│  ┌──────────────────────────────────┐  │ │
│  │                        │   │  │   ClusterConnection Controller   │  │ │
│  │ ┌────────────────────┐ │   │  ├──────────────────────────────────┤  │ │
│  │ │ ClusterConnection  │ │   │  │       Database Controller        │  │ │
│  │ └─────────▲──────────┘ │   │  ├──────────────────────────────────┤  │ │
│  │           │            │   │  │        Schema Controller         │  │ │
│  │ ┌─────────┴──────────┐ │   │  ├──────────────────────────────────┤  │ │
│  │ │ - Database         │ │   │  │       Extension Controller       │  │ │
│  │ │ - Schema           │ │   │  ├──────────────────────────────────┤  │ │
│  │ │ - Extension        │ │   │  │         Role Controller          │  │ │
│  │ │ - Role             │ │   │  ├──────────────────────────────────┤  │ │
│  │ │ - Grant            │ │   │  │         Grant Controller         │  │ │
│  │ │ - DefaultPrivilege │ │   │  ├──────────────────────────────────┤  │ │
│  │ └────────────────────┘ │   │  │   DefaultPrivilege Controller    │  │ │
│  │                        │   │  └──────────────────────────────────┘  │ │
│  └────────────────────────┘   └───────────────────┬────────────────────┘ │
│                                                   │                      │
│                                  ┌────────────────▼─────────────────┐    │
│                                  │        PostgreSQL Server         │    │
│                                  │            (JDBC/SQL)            │    │
│                                  └──────────────────────────────────┘    │
└──────────────────────────────────────────────────────────────────────────┘
```

## Installation

### Helm Chart

```bash
helm install postgresql-operator oci://ghcr.io/aboutbits/helm-charts/postgresql-operator --version 1.0.0
```

Alternatively, install the Helm chart from the release asset:

```bash
helm install postgresql-operator https://github.com/aboutbits/postgresql-operator/releases/download/v1.0.0/postgresql-operator-1.0.0.tgz
```

From `1.0.0`, the Helm chart installs and upgrades the Custom Resource Definitions (CRDs) automatically.  
Set `crds.enabled=false` to manage the CRDs outside of Helm.  
Helm keeps the CRDs on `helm uninstall`. A deleted CRD would also delete each of its custom resources. While the operator runs, it cleans up their PostgreSQL objects as for any deleted custom resource (`Database`, `Schema` and `Extension` follow their `reclaimPolicy`). Without a running operator, that cleanup blocks the deletion.  
However, if you deploy the operator directly from the OCI image, the CRDs are not automatically applied and must be installed separately.  
See the release notes for the [latest version](https://github.com/aboutbits/postgresql-operator/releases/latest) for more information.

## Upgrading

See [UPGRADING.md](UPGRADING.md).

## Usage

This operator allows you to manage PostgreSQL resources using Kubernetes manifests.  
Further documentation of each Custom Resource can be found here:

- [ClusterConnection](docs/cluster-connection.md) - Define a connection to a PostgreSQL cluster.
- [Database](docs/database.md) - Manage databases.
- [Role](docs/role.md) - Manage roles (users).
- [Schema](docs/schema.md) - Manage schemas.
- [Extension](docs/extension.md) - Manage extensions.
- [Grant](docs/grant.md) - Manage privileges.
- [DefaultPrivilege](docs/default-privilege.md) - Manage default privileges.

From `1.0.0`, each Custom Resource has a short name for `kubectl`:

| Kind                | Short name |
|---------------------|------------|
| `ClusterConnection` | `pgconn`   |
| `Database`          | `pgdb`     |
| `Role`              | `pgrole`   |
| `Schema`            | `pgschema` |
| `Extension`         | `pgext`    |
| `Grant`             | `pggrant`  |
| `DefaultPrivilege`  | `pgdp`     |

All of them are in the category `postgresql-operator`, so one command lists every resource of the operator:

```shell
kubectl get postgresql-operator --all-namespaces
```

If you manage the Custom Resources with Terraform, please also read:

- [Terraform](docs/terraform.md) - Pitfalls when using the `kubernetes_manifest` resource.

### Declarative Management

The Operator leverages the power of Kubernetes Custom Resource Definitions (CRDs) to manage PostgreSQL resources declaratively.  
This means the Operator continuously reconciles the state of the cluster to match your desired state defined in the CRs.

#### Updates

If you modify a mutable field in a Custom Resource, the Operator automatically applies these changes to the PostgreSQL cluster.  
The operator, for example, handles:

- Changing a `Role`'s flags, password, or comment.
- Updating the `Role` password if the password in the referenced Secret changes.
- Updating `Grant`/`DefaultPrivilege` objects or privileges.
- Changing a `Schema` or `Database` owner.
- Updating the version of an `Extension` or moving it to another schema.

#### Deletions

Deleting a Custom Resource triggers the cleanup of the corresponding PostgreSQL object:

- For `Grant`, `DefaultPrivilege`, and `Role` resources, the operator revokes privileges or drops the role.
  A delete never restores the built-in privileges of `PUBLIC`, see [Grant: PUBLIC](docs/grant.md#public).
- For `Database`, `Schema` and `Extension` resources, the behavior depends on the `reclaimPolicy` (defaults to `Retain` to prevent accidental data loss).

This ensures that your PostgreSQL cluster configuration always reflects your Kubernetes manifests, simplifying management and automation.

### Showcase

The following example shows how to set up a connection to a PostgreSQL cluster, create a database and schema, a login role (user), and configure permissions.

If you want to try this out locally, you can follow the [Docker Environment](docs/docker-environment.md) guide.

```yaml
# Define a ClusterConnection resource to connect to a PostgreSQL cluster.
---
apiVersion: v1
kind: Secret
metadata:
  name: my-postgres-secret
type: kubernetes.io/basic-auth
stringData:
  username: postgres
  password: password
---
apiVersion: postgresql.aboutbits.it/v1
kind: ClusterConnection
metadata:
  name: my-postgres-connection
spec:
  host: postgres-host
  port: 5432
  database: postgres
  adminSecretRef:
    name: my-postgres-secret

# Create a Database
---
apiVersion: postgresql.aboutbits.it/v1
kind: Database
metadata:
  name: my-database
spec:
  clusterRef:
    name: my-postgres-connection
  name: my_app_db
  reclaimPolicy: Retain
  owner: dba_user

# Create a Schema
---
apiVersion: postgresql.aboutbits.it/v1
kind: Schema
metadata:
  name: my-schema
spec:
  clusterRef:
    name: my-postgres-connection
  database: my_app_db
  name: my_app_schema
  reclaimPolicy: Retain
  owner: dba_user

# Create a Login Role (User)
---
apiVersion: v1
kind: Secret
metadata:
  name: my-app-user-secret
type: kubernetes.io/basic-auth
stringData:
  password: secret_password
---
apiVersion: postgresql.aboutbits.it/v1
kind: Role
metadata:
  name: my-role
spec:
  clusterRef:
    name: my-postgres-connection
  name: my_app_user
  passwordSecretRef:
    name: my-app-user-secret
  flags:
    createdb: false

# Configure Permissions
---
apiVersion: postgresql.aboutbits.it/v1
kind: Grant
metadata:
  name: my-grant
spec:
  clusterRef:
    name: my-postgres-connection
  database: my_app_db
  role: my_app_user
  objectType: schema
  schema: my_app_schema
  privileges:
    - usage

# Configure Default Privileges
---
apiVersion: postgresql.aboutbits.it/v1
kind: DefaultPrivilege
metadata:
  name: my-default-privilege
spec:
  clusterRef:
    name: my-postgres-connection
  database: my_app_db
  role: my_app_user
  owner: shared_developer_user
  objectType: table
  schema: my_app_schema
  privileges:
    - select
    - insert
    - update
    - delete
```

## Contribute

These instructions will get you a copy of the project up and running on your local machine for development and testing purposes.

### Prerequisites

To build the project, the following prerequisites must be met:

- Java JDK (e.g. [OpenJDK](https://openjdk.java.net/))
- Git 2.53 or later, so that `git blame` works with `:(optional)` on checkouts without `.git-blame-ignore-revs` (older Git fails with `:(optional)`, and Git 2.52 crashes when the file is missing)
- [Gradle](https://gradle.org/) (Optional)
- [Docker](https://www.docker.com/)
- Markdown linter [`rumdl`](https://github.com/rvben/rumdl), for `make lint` and the Git pre-commit hook: `brew install rumdl`

### Setup

Build the project with:

```bash
make init

# or

../gradlew --console=colored :operator:quarkusBuild
```

`make init` also configures `git blame` to skip the bulk-reformatting commits listed in `.git-blame-ignore-revs` (pass `--ignore-revs-file ''` to `git blame` when you need full attribution for a squashed commit). In an existing clone, run this command once:

```bash
git config blame.ignoreRevsFile ':(optional).git-blame-ignore-revs'
```

Enable the Git pre-commit hook, which runs `make lint` before each commit:

```bash
git config core.hooksPath .githooks
```

Run `make lint` to run `rumdl`, check Java formatting with Spotless, and compile the Java sources (including Error Prone and NullAway checks), and `make lint-fix` to format the Java code with Spotless and fix the Markdown problems that `rumdl` can fix.

### Development

You can run your application in dev mode that enables live coding and continuous testing using:

```bash
make run

# or

./gradlew --console=colored :operator:quarkusDev
```

The app service will be available at [http://localhost:8080](http://localhost:8080).

You can also use the Dev UI (available in dev mode only) at [http://localhost:8080/q/dev-ui/welcome](http://localhost:8080/q/dev-ui/welcome).  
There you can find a set of guides for the used extensions in this project to get up-to-speed faster.

To execute the test without continuous testing in the dev mode, you can run the following command:

```bash
make test

# or

./gradlew --console=colored :operator:test
```

#### Run the project as a service in IntelliJ

1. Open the `Services` tool on the left side of the IDE
2. Click on "+" and select "Quarkus"

Afterward, the project can be started in IntelliJ by navigating to `Run` -> `Run '...'`.

#### Generating jOOQ sources

To update the generated jOOQ sources from schema `pg_catalog`, you need to run the application in dev mode first to start the PostgreSQL Dev Service:

```bash
make run

# or

./gradlew --console=colored :operator:quarkusDev
```

Once the application is running (and the database is available on port 5432), run the following command:

```bash
make generate-jooq

# or

./gradlew --console=colored :generated:jooqCodegen
```

The generator writes JSpecify nullability annotations into the generated sources, so NullAway reads the real nullness of every generated column accessor instead of guessing.  
Routine return values stay unannotated, so `Routines.shobjDescription` still counts as non-null even though PostgreSQL returns `NULL` for an object without a comment.  
Three consequences are worth knowing:

- jOOQ does not officially support the `TYPE_USE` positioning that JSpecify requires yet ([jOOQ/jOOQ#10759](https://github.com/jOOQ/jOOQ/issues/10759)).  
  The positioning is correct for every scalar column, because the generated code uses no generics, collections, maps or forced types with inner
  classes.  
  Keep the `includes` list free of such objects, or review the annotation positions after a regeneration.
- The positioning is wrong for every array column.  
  Java applies a `TYPE_USE` annotation written before an array type to the element type, and NullAway drops array-dimension annotations in `JSpecifyMode`.  
  So `@Nullable String[] getNspacl()` reads as a non-null array of nullable strings, while the column is a nullable array of non-null strings.  
  This applies to every accessor of an array column, for example `getNspacl`, `getRelacl`, `getDefaclacl`, `getProacl` and `getTypacl`.  
  No operator code calls them today, because the operator uses the table field constants and `Routines.aclexplode` instead.  
  A declaration annotation for `nullableAnnotationType` would fix the positioning, because such an annotation always applies to the method. That is a design change.
- Every generated class carries `@SuppressWarnings({"all", ...})`, which Error Prone honours.  
  That suppression, and nothing else, is why the generated sources are exempt from the checks in `errorprone.args`, including `RequireExplicitNullMarking`.  
  Do not add `NullAway:TreatGeneratedAsUnannotated`: it would make NullAway discard the nullability annotations that this generator now writes.

### Docker Environment

See [Docker Environment](docs/docker-environment.md) for setting up a local development environment using Quarkus Dev Services.

## Build

The application can be packaged using:

```bash
./gradlew --console=colored :operator:build
```

It produces the `quarkus-run.jar` file in the `build/quarkus-app/` directory.
Be aware that it’s not an _über-jar_ as the dependencies are copied into the `build/quarkus-app/lib/` directory.

The application is now runnable using `java -jar build/quarkus-app/quarkus-run.jar`.

If you want to build an _über-jar_, execute the following command:

```bash
./gradlew --console=colored :operator:build -Dquarkus.package.jar.type=uber-jar
```

The application, packaged as an _über-jar_, is now runnable using `java -jar build/*-runner.jar`.

### Creating a native executable

You can create a native executable using:

```bash
./gradlew --console=colored :operator:build -Dquarkus.native.enabled=true
```

Or, if you don't have GraalVM installed, you can run the native executable build in a container using:

```bash
./gradlew --console=colored :operator:build -Dquarkus.native.enabled=true -Dquarkus.native.container-build=true
```

You can then execute your native executable with: `./build/postgresql-operator-1.0.0-SNAPSHOT-runner`

## Information

About Bits is a company based in South Tyrol, Italy. You can find more information about us on [our website](https://aboutbits.it).

### Support

For support, please contact [info@aboutbits.it](mailto:info@aboutbits.it).

### Credits

- [All Contributors](https://github.com/aboutbits/postgresql-operator/graphs/contributors)

### License

The MIT License (MIT). Please see the [license file](LICENSE) for more information.
