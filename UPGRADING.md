# Upgrade guidelines

These upgrade guidelines only contain instructions for version upgrades which require manual modifications on the user's side.
If neither your target version nor any version between your current version and your target version is listed here, then there is nothing to do for you. When upgrading across multiple versions, review every listed section above your current version up to and including your target version, from oldest to newest.
Up to `0.9.x`, `helm upgrade` does not install or update CRDs: for those versions, apply any listed CRDs before running `helm upgrade`. From `1.0.0`, the Helm chart installs and upgrades the CRDs itself. Pass your existing `-f` / `--values` files so Helm keeps custom values.
Just upgrade and enjoy.

## 0.9.x to 1.0.0

### Helm values root renamed from `app` to `operator`

`1.0.0` renames the top-level Helm values key from `app` to `operator` (for example `operator.image`, `operator.replicas`, `operator.resources`, `operator.envs`, `operator.affinity`, `operator.imagePullSecrets`, `operator.volumes`, and `operator.volumeMounts`).
The `1.0.0` chart fails fast when the legacy `app` key is set, so move all entries under `app:` in your `values.yaml` (and any `--set app.*` flags) to `operator:` before upgrading.
If you store overrides only in the Helm release (for example from earlier `--set` flags upgraded with `--reuse-values`), export them with `helm get values <release> -n <namespace> -o yaml > values.yaml`, rename `app:` to `operator:`, and pass the file to `helm upgrade --reset-values -f values.yaml`.
Do not pass `--reuse-values` to this upgrade, even without overrides: Helm then reuses the `0.9.x` chart defaults, which sit under `app`, and the `1.0.0` chart fails with the rename error. Without overrides, run `helm upgrade --reset-values` instead.

Before:

```yaml
app:
  replicas: 1
  envs:
    QUARKUS_LOG_CONSOLE_JSON_ENABLED: true
```

After:

```yaml
operator:
  replicas: 1
  envs:
    QUARKUS_LOG_CONSOLE_JSON_ENABLED: true
```

### CRDs installed and upgraded by the Helm chart

From `1.0.0`, the Helm chart installs and upgrades the seven CRDs as resources of the release, so each `helm upgrade` also upgrades them. Helm keeps the CRDs on `helm uninstall` (`helm.sh/resource-policy: keep`).

The CRDs that an earlier chart installed from its `crds/` directory have no Helm ownership metadata, so the first `helm upgrade` to `1.0.0` fails with `invalid ownership metadata`. Helm must adopt the CRDs once:

- With Helm 3.17 or later, or Helm 4, add `--take-ownership` to the upgrade, together with `--reset-values` from [the values root rename](#helm-values-root-renamed-from-app-to-operator):

  ```bash
  helm upgrade <release> oci://ghcr.io/aboutbits/helm-charts/postgresql-operator --version 1.0.0 --namespace <namespace> --reset-values -f values.yaml --take-ownership
  ```

- With an older Helm, label and annotate the CRDs once before the upgrade. Replace `<release>` and `<namespace>` with the name and the namespace of your Helm release:

  ```bash
  kubectl label crd clusterconnections.postgresql.aboutbits.it databases.postgresql.aboutbits.it schemas.postgresql.aboutbits.it extensions.postgresql.aboutbits.it roles.postgresql.aboutbits.it grants.postgresql.aboutbits.it defaultprivileges.postgresql.aboutbits.it app.kubernetes.io/managed-by=Helm --overwrite
  kubectl annotate crd clusterconnections.postgresql.aboutbits.it databases.postgresql.aboutbits.it schemas.postgresql.aboutbits.it extensions.postgresql.aboutbits.it roles.postgresql.aboutbits.it grants.postgresql.aboutbits.it defaultprivileges.postgresql.aboutbits.it meta.helm.sh/release-name=<release> meta.helm.sh/release-namespace=<namespace> --overwrite
  ```

- With Flux, a `HelmRelease` cannot pass `--take-ownership`. If its upgrade to `1.0.0` fails with `invalid ownership metadata`, run the commands above, then reconcile the `HelmRelease` again. Use the name of the Helm release that Flux manages (`spec.releaseName`; without it, `<targetNamespace>-<name>` when `spec.targetNamespace` is set, else the name of the `HelmRelease`) and the namespace of the release (`spec.targetNamespace`, else the namespace of the `HelmRelease`).

Also note:

- **Helm 4 and CRDs applied with server-side apply:** the [0.8.x to 0.9.0](#08x-to-090) steps apply the CRDs with `kubectl apply --server-side`. Helm 4 then fails with `conflict with "kubectl": .spec.versions`. Add `--force-conflicts` to that one `helm upgrade`.
- **CRDs managed outside of Helm:** `--skip-crds`, Argo CD `skipCrds`, and Flux `crds: Skip` affect only the `crds/` directory of a chart, so they no longer skip the CRDs. The same holds for `helm template` without `--include-crds` and for Kustomize `helmCharts` without `includeCRDs`: their output now contains the CRDs. Set `crds.enabled=false` instead. Helm then does not touch the CRDs, the adoption above is not necessary, and you apply the `*.postgresql.aboutbits.it-v1.yml` files of each release yourself before the upgrade. With Argo CD `skipCrds`, set `crds.enabled=false` in the same change as the version bump to `1.0.0`. An Argo CD Application that applied the `0.9.x` CRDs itself (without `skipCrds`) and moves to `crds.enabled=false` must first sync the `1.0.0` chart with `crds.enabled` at its default, so that the annotations `argocd.argoproj.io/sync-options: Prune=false` and `argocd.argoproj.io/compare-options: IgnoreExtraneous` reach the CRDs, and only then set `crds.enabled=false`: otherwise Argo CD prunes the CRDs, and with them every custom resource.
- **`helm show crds`:** it no longer returns the CRDs, because they are not in the `crds/` directory of the chart. Use the `*.postgresql.aboutbits.it-v1.yml` files of the release, or `helm template <chart> --show-only templates/crds.yaml`.
- **A new install after `helm uninstall`:** the kept CRDs still have the old release name and namespace in their annotations, so an install with a different release name or namespace needs `--take-ownership`, or the commands above with the new values.

### Controller names prefixed with `postgresql`

`1.0.0` prefixes every controller name with `postgresql` (for example `postgresqldatabasereconciler`) so the chart's `ClusterRole` and binding names do not collide with other Quarkus Operator SDK operators installed in the same cluster.
If you restrict controllers to specific namespaces via `QUARKUS_OPERATOR_SDK_CONTROLLERS_*_NAMESPACES` (in Helm `values.yaml` or on a non-Helm Deployment), add the `POSTGRESQL` prefix to every controller key before upgrading; otherwise, the operator ignores the old keys and falls back to `JOSDK_ALL_NAMESPACES` (and the Helm chart creates cluster-wide `ClusterRoleBinding` resources).

| Before (`0.9.x`) | After (`1.0.0`) |
| --- | --- |
| `QUARKUS_OPERATOR_SDK_CONTROLLERS_CLUSTERCONNECTIONRECONCILER_NAMESPACES` | `QUARKUS_OPERATOR_SDK_CONTROLLERS_POSTGRESQLCLUSTERCONNECTIONRECONCILER_NAMESPACES` |
| `QUARKUS_OPERATOR_SDK_CONTROLLERS_DATABASERECONCILER_NAMESPACES` | `QUARKUS_OPERATOR_SDK_CONTROLLERS_POSTGRESQLDATABASERECONCILER_NAMESPACES` |
| `QUARKUS_OPERATOR_SDK_CONTROLLERS_SCHEMARECONCILER_NAMESPACES` | `QUARKUS_OPERATOR_SDK_CONTROLLERS_POSTGRESQLSCHEMARECONCILER_NAMESPACES` |
| `QUARKUS_OPERATOR_SDK_CONTROLLERS_EXTENSIONRECONCILER_NAMESPACES` | `QUARKUS_OPERATOR_SDK_CONTROLLERS_POSTGRESQLEXTENSIONRECONCILER_NAMESPACES` |
| `QUARKUS_OPERATOR_SDK_CONTROLLERS_ROLERECONCILER_NAMESPACES` | `QUARKUS_OPERATOR_SDK_CONTROLLERS_POSTGRESQLROLERECONCILER_NAMESPACES` |
| `QUARKUS_OPERATOR_SDK_CONTROLLERS_GRANTRECONCILER_NAMESPACES` | `QUARKUS_OPERATOR_SDK_CONTROLLERS_POSTGRESQLGRANTRECONCILER_NAMESPACES` |
| `QUARKUS_OPERATOR_SDK_CONTROLLERS_DEFAULTPRIVILEGERECONCILER_NAMESPACES` | `QUARKUS_OPERATOR_SDK_CONTROLLERS_POSTGRESQLDEFAULTPRIVILEGERECONCILER_NAMESPACES` |

Additional RBAC changes in `1.0.0` (handled automatically by `helm upgrade`, except for the post-renderer and cross-namespace cases noted below):

- Startup CRD validation is disabled (`quarkus.operator-sdk.crd.validate: false`), removing the shared `josdk-crd-validating-cluster-role` `ClusterRole` and its bindings so the chart installs cleanly alongside other Quarkus Operator SDK operators.
- The chart now exposes `operator.envs.POSTGRESQL_OPERATOR_PASSWORD_FINGERPRINT_SECRET_NAME` and grants `get` on that Secret in the namespaced `postgresql-operator-password-fingerprint-key` `Role` in the operator namespace, so namespace-scoped Helm installs excluding the operator namespace no longer need a manual `Role` workaround. If you previously injected a custom Secret name via a post-renderer (`env` or `envFrom`), remove that override and set `operator.envs.POSTGRESQL_OPERATOR_PASSWORD_FINGERPRINT_SECRET_NAME` instead so both the Deployment and the `Role` use the same Secret name (`env` takes precedence over `envFrom`, and a post-renderer `env` override leaves the `Role` pointing at the default Secret).
- `postgresqlclusterconnectionreconciler-cluster-role` now includes `get` on `secrets` (for `adminSecretRef`), so namespace-scoped installs where `ClusterConnectionReconciler` watches namespaces not watched by `RoleReconciler` can read admin Secrets in those watched namespaces without manual RBAC. A cross-namespace `adminSecretRef` pointing outside namespaces watched by `ClusterConnectionReconciler` or `RoleReconciler` still needs a `Role` and `RoleBinding` in the Secret's namespace granting the operator `ServiceAccount` `get` on that Secret.

### Deployment update strategy defaults to `Recreate`

The operator Deployment now defaults to `strategy.type: Recreate` (configurable via `operator.strategy.type`) because the operator has no leader election yet and two overlapping Pods would reconcile the same resources concurrently. During upgrades, the old operator Pod stops before the new one starts, causing a brief pause in reconciliation while existing PostgreSQL databases, roles, and privileges remain unaffected.

If your release uses Server-Side Apply (for example a release installed with Helm 4 defaults, `helm upgrade --server-side=true`, Argo CD with `ServerSideApply=true`, or `kubectl apply --server-side`), Kubernetes rejects the switch from `RollingUpdate` to `Recreate` with `spec.strategy.rollingUpdate: Forbidden`, because Kubernetes defaulted `spec.strategy.rollingUpdate` on the live Deployment and Server-Side Apply does not drop unowned fields. The same error occurs when switching a `1.0.0` Server-Side Apply release from `operator.strategy.type: RollingUpdate` back to `Recreate`. Helm 3 releases (and Helm 4 upgrades of Helm 3 releases under `--server-side=auto`) clear `rollingUpdate` automatically via three-way strategic merge patch.

Before running a Server-Side Apply upgrade to `Recreate`, clear `rollingUpdate` on the live Deployment with `kubectl patch deployment postgresql-operator -n <namespace> --type=merge -p '{"spec":{"strategy":{"type":"Recreate","rollingUpdate":null}}}'` (keeps Server-Side Apply), or for Helm 4 pass `--server-side=false` on that upgrade (switches the release to client-side apply until `--server-side=true` is used again).
The patch makes `kubectl-patch` a co-owner of `spec.strategy.type`, so pass `--force-conflicts` to a later Server-Side Apply upgrade (`helm upgrade` on Helm 4, or `kubectl apply --server-side`) that changes `operator.strategy.type`.

### Database names encoded in the JDBC URL

The operator now URL-encodes the database name in the JDBC URL of each connection.
Up to `0.9.x`, the operator put the name into the URL as it was, so a name with `/`, `?` or a `%` without two hex digits gave no connection, and a `?` could add a connection parameter.
pgJDBC also URL-decoded the name: a `+` became a space, and `%XX` became the character it encodes.

A resource is affected only when its `spec.database` used this decode, for example `my+db` for the database `my db`, or `my%5Fdb` for `my_db`, or when it has a `?`, for example `app?sslmode=require` for the database `app`.
Find such resources before the upgrade:

```shell
kubectl get clusterconnections.postgresql.aboutbits.it,schemas.postgresql.aboutbits.it,grants.postgresql.aboutbits.it,defaultprivileges.postgresql.aboutbits.it,extensions.postgresql.aboutbits.it --all-namespaces \
  -o custom-columns=KIND:.kind,NAMESPACE:.metadata.namespace,NAME:.metadata.name,DATABASE:.spec.database | grep -E '[+%?]'
```

For each affected name, check on its PostgreSQL server that no database has the old name as its literal name, for example with `select datname from pg_database where datname = 'my+db';`.
If one exists, the upgraded operator connects to that database, and a later delete drops or revokes there.
So before the upgrade, make sure that no database has the literal old name, for example by renaming the database `my+db`.

After the upgrade, the operator reads `spec.database` as the real name, so an affected `Schema`, `Grant`, `DefaultPrivilege` or `Extension` goes to the error status with `The database does not exist [database=my+db, …]`.

- **`ClusterConnection`:** the status shows the PostgreSQL error that the database does not exist, not the message above.
  As long as a `ClusterConnection` cannot connect, the readiness check of the operator fails, so `helm upgrade --wait` waits until its timeout, and `helm upgrade --atomic` rolls the upgrade back.
  The resources that reference the `ClusterConnection` wait as `PENDING`, and most of their deletes wait too.
  Change `spec.database` to the real name.
  If the old name had a `?` part, such as `app?sslmode=require`, move its settings to `spec.parameters`.
  `spec.parameters` applies to every connection of the `ClusterConnection`. When it already sets the same parameter, keep its value, because the `?` part applied only to the connection to `spec.database`.
  When the real name has no `+`, `%`, `?` or `/`, change it before the upgrade instead: `0.9.x` reads such a name as it is.
- **`Schema`, `Grant`, `DefaultPrivilege` and `Extension`:** do this after the upgrade, not before: the `0.9.x` operator still reaches the database, so a delete then drops the schema or the extension, or revokes the privileges.
  `spec.database` is immutable, so delete the resource and create it again with the real name.
  The operator finds no database with the old name, so the delete changes nothing in PostgreSQL, also with `reclaimPolicy: Delete`.
  The new resource then finds the existing schema, privileges or extension.

The `NAME` column of `kubectl get clusterconnections` shows the encoded URL, for example `jdbc:postgresql://db:5432/my%20db`.

## 0.8.x to 0.9.0

### Before applying the new CRDs

1. **`Role` resources with empty `inherit:` or `connectionLimit:`:** Set `inherit: false` or `connectionLimit: 0` explicitly before applying the `Role` CRD if you want to keep the old behavior. Removing `nullable: true` from primitive `Role.spec.flags` fields causes Kubernetes to strip `null` on read or write under the updated CRD (taking effect even before the operator upgrades), falling back to the defaults (`INHERIT` and `-1`, see [RoleFlags](docs/role.md#roleflags)).
2. **`Grant` and `DefaultPrivilege` resources with `role: public`:** Audit existing manifests and verify each spec is intentional. These previously stayed in `ERROR` (and deletes waited); `0.9.0` reconciles them, revoking `PUBLIC` privileges outside the spec (including built-in or initial `PUBLIC` privileges on targeted objects for a `Grant`, or built-in defaults for a global `DefaultPrivilege`; see [Grant: PUBLIC](docs/grant.md#public) and [DefaultPrivilege: PUBLIC](docs/default-privilege.md#public)), and retries waiting deletes (preserving built-in `PUBLIC` privileges, while still waiting if PostgreSQL refuses a required revoke):

```bash
kubectl get grants.postgresql.aboutbits.it -A -o json | jq '.items[] | select(.spec.role == "public") | .metadata'
kubectl get defaultprivileges.postgresql.aboutbits.it -A -o json | jq '.items[] | select(.spec.role == "public") | .metadata'
```

3. **Mixed-case or quoted `role`, `owner`, or `schema` in `Grant` and `DefaultPrivilege`:** `0.9.0` quotes these identifiers with `quote_ident` instead of casting them unquoted to `regrole`/`regnamespace`. Audit for names with uppercase characters or characters requiring SQL quoting (such as hyphens, dots, spaces, leading digits, or SQL keywords like `user`) before upgrading:
   - If both mixed-case and lowercase identifiers exist in PostgreSQL (for example `"App"` and `app`), resolve the ambiguity first; otherwise, `0.9.0` immediately reconciles against `"App"` and revokes privileges outside the spec from it.
   - If an existing resource uses a lowercase name that requires SQL quoting (for example `app-reader` or `app.reader`) and previously stayed in `ERROR`, `0.9.0` now reconciles it immediately (revoking privileges outside its spec) and retries waiting deletes; verify its spec is intentional before upgrading.
   - If no exact match exists in PostgreSQL (for example, a mixed-case spec when only the lowercase name exists, or a spec with literal double quotes when no identifier literally contains those quotes), the resource enters `ERROR` after upgrading; verify no exact match exists, then delete and recreate it with the exact unquoted name (deletion revokes nothing when no matching identifier exists).

### Apply the new and updated CRDs

`0.9.0` adds the `Extension` CRD (without it, the operator does not start) and updates `Role`, `Grant`, and `DefaultPrivilege`:

```bash
kubectl apply --server-side --force-conflicts -f https://github.com/aboutbits/postgresql-operator/releases/download/v0.9.0/extensions.postgresql.aboutbits.it-v1.yml
kubectl apply --server-side --force-conflicts -f https://github.com/aboutbits/postgresql-operator/releases/download/v0.9.0/roles.postgresql.aboutbits.it-v1.yml
kubectl apply --server-side --force-conflicts -f https://github.com/aboutbits/postgresql-operator/releases/download/v0.9.0/grants.postgresql.aboutbits.it-v1.yml
kubectl apply --server-side --force-conflicts -f https://github.com/aboutbits/postgresql-operator/releases/download/v0.9.0/defaultprivileges.postgresql.aboutbits.it-v1.yml
```

### Namespace-scoped Helm deployments

The Helm chart adds `app.envs.QUARKUS_OPERATOR_SDK_CONTROLLERS_EXTENSIONRECONCILER_NAMESPACES` (default `JOSDK_ALL_NAMESPACES`). If you restrict the other controllers to specific namespaces, add it to your `values.yaml` as well; otherwise, `ExtensionReconciler` creates a cluster-wide `ClusterRoleBinding` and watches all namespaces:

```yaml
app:
  envs:
    QUARKUS_OPERATOR_SDK_CONTROLLERS_EXTENSIONRECONCILER_NAMESPACES: JOSDK_WATCH_CURRENT # or comma-separated namespaces
```

### Non-Helm deployments

If you deploy directly from the OCI image without the Helm chart, add RBAC rules for `extensions`, `extensions/status`, and `extensions/finalizers` in API group `postgresql.aboutbits.it` (same verbs as the other CRDs, cluster-wide or per watched namespace). If you restrict controllers to specific namespaces, also set `QUARKUS_OPERATOR_SDK_CONTROLLERS_EXTENSIONRECONCILER_NAMESPACES` on the operator Deployment.

### After upgrading

- **`Grant` verification:** `Grant` now verifies applied privileges and enters `ERROR` when PostgreSQL only warned (for example, missing owner privileges on the admin role, or a privilege granted by another role). See [Applied Privileges](docs/grant.md#applied-privileges) and [Admin privileges](docs/cluster-connection.md#admin-privileges).
- **Owned objects:** The operator no longer modifies a role's privileges on objects it owns or an owner's self-default privileges (earlier revocations are not repaired automatically). See [Owned Objects](docs/grant.md#owned-objects) and [Owner as Role](docs/default-privilege.md#owner-as-role).

## 0.8.0 to 0.8.1

The Helm OCI chart moved from `oci://ghcr.io/aboutbits/charts/postgresql-operator` to `oci://ghcr.io/aboutbits/helm-charts/postgresql-operator`. Update the chart reference in your `helm upgrade` command, Argo CD `Application`, or Flux `HelmRelease`. Version `0.8.0` remains available at the old coordinate, while `0.8.1` and later are published only at the new one.

Before:

```bash
helm upgrade postgresql-operator oci://ghcr.io/aboutbits/charts/postgresql-operator --version 0.8.0
```

After:

```bash
helm upgrade postgresql-operator oci://ghcr.io/aboutbits/helm-charts/postgresql-operator --version 0.8.1
```

## 0.6.0 to 0.7.0

`0.7.0` tracks applied `Role` passwords via `status.passwordFingerprint` and defaults to client-side `SCRAM-SHA-256` hashing (see [Password handling](docs/role.md#password-handling)).

1. Apply the updated `Role` CRD before upgrading; otherwise, Kubernetes prunes the new fields and the operator resets every role password on every reconcile:

```bash
kubectl apply --server-side --force-conflicts -f https://github.com/aboutbits/postgresql-operator/releases/download/v0.7.0/roles.postgresql.aboutbits.it-v1.yml
```

2. Set `passwordEncryption: server` before upgrading on any `Role` whose clients require `MD5` (verify that the operator's PostgreSQL session uses `password_encryption = 'md5'`, otherwise PostgreSQL still hashes the password as `SCRAM-SHA-256`) or where server-side password policies (`credcheck`, Cloud SQL) must inspect cleartext passwords. See [`passwordEncryption`](docs/role.md#passwordencryption).
3. **Non-Helm deployments, custom Secret RBAC, or namespace-scoped Helm deployments whose `QUARKUS_OPERATOR_SDK_CONTROLLERS_ROLERECONCILER_NAMESPACES` excludes the operator namespace:** Ensure the operator `ServiceAccount` has `get` on Secret `postgresql-operator-password-fingerprint-key` (and `create` on Secrets if not already granted by the chart) in the operator namespace.

## 0.5.0 to 0.6.0

`0.6.0` adds `spec.adminSecretFileRef` to the `ClusterConnection` CRD (see [FileRef (`adminSecretFileRef`)](docs/cluster-connection.md#fileref-adminsecretfileref)). Existing resources using `adminSecretRef` continue to work without changes.

If you plan to use `adminSecretFileRef`, apply the updated `ClusterConnection` CRD before upgrading:

```bash
kubectl apply --server-side --force-conflicts -f https://github.com/aboutbits/postgresql-operator/releases/download/v0.6.0/clusterconnections.postgresql.aboutbits.it-v1.yml
```

## 0.4.2 to 0.4.3

`0.4.3` replaces the Helm chart value `app.imagePullSecret` (a single secret name string) with `app.imagePullSecrets` (a list of objects). Helm ignores the removed `app.imagePullSecret` key, so users who pull from a private registry must update `values.yaml` before upgrading.

Skip `0.4.3` and upgrade directly to `0.4.4` or later if you do not set `app.imagePullSecrets`: `0.4.3` rendered an empty `- {}` entry in the Deployment when left at its default, which was fixed in `0.4.4`.

Before:

```yaml
app:
  imagePullSecret: my-registry-secret
```

After:

```yaml
app:
  imagePullSecrets:
    - name: my-registry-secret
```

## 0.3.x to 0.4.0

`0.4.0` tightens CRD validation across all six CRDs:

- `ResourceRef.name` and `ResourceRef.namespace` (`clusterRef`, `adminSecretRef`, `passwordSecretRef`) require the RFC 1035 label pattern `^[a-z]([a-z0-9\-]{0,61}[a-z0-9])?$` (lowercase letters, digits, and hyphens; must start with a lowercase letter, contain no dots, and be at most 63 characters).
- `ClusterConnection.spec.host` must match `hostname`, `ipv4`, or `ipv6`.

Before applying the CRDs, check existing resources against the new validation:

- **Invalid `ClusterConnection.spec.host`:** Update to a valid hostname or IP address.
- **Invalid `clusterRef`, `adminSecretRef`, or `passwordSecretRef` name or namespace:** If a same-namespace reference has an invalid `namespace` and a valid `name`, omit `namespace`. Otherwise, create a matching replacement Secret or `ClusterConnection` (in a matching Namespace if cross-namespace, ensuring a replacement `ClusterConnection`'s `adminSecretRef` is valid and the connection reaches `READY`) and update the reference on the existing resources in place before applying the CRDs; keep existing `Database`, `Schema`, `Role`, `Grant`, and `DefaultPrivilege` resources in place so deleting originals does not drop or revoke PostgreSQL objects.

Then apply all six CRDs before upgrading:

```bash
kubectl apply --server-side --force-conflicts -f https://github.com/aboutbits/postgresql-operator/releases/download/v0.4.0/clusterconnections.postgresql.aboutbits.it-v1.yml
kubectl apply --server-side --force-conflicts -f https://github.com/aboutbits/postgresql-operator/releases/download/v0.4.0/databases.postgresql.aboutbits.it-v1.yml
kubectl apply --server-side --force-conflicts -f https://github.com/aboutbits/postgresql-operator/releases/download/v0.4.0/schemas.postgresql.aboutbits.it-v1.yml
kubectl apply --server-side --force-conflicts -f https://github.com/aboutbits/postgresql-operator/releases/download/v0.4.0/roles.postgresql.aboutbits.it-v1.yml
kubectl apply --server-side --force-conflicts -f https://github.com/aboutbits/postgresql-operator/releases/download/v0.4.0/grants.postgresql.aboutbits.it-v1.yml
kubectl apply --server-side --force-conflicts -f https://github.com/aboutbits/postgresql-operator/releases/download/v0.4.0/defaultprivileges.postgresql.aboutbits.it-v1.yml
```

## 0.2.x to 0.3.0

`0.3.0` adds a required, immutable `spec.database` field to `Schema` (previously, `Schema` always targeted the default database of its `ClusterConnection`).

1. Apply the updated `Schema` CRD before upgrading:

```bash
kubectl apply --server-side --force-conflicts -f https://github.com/aboutbits/postgresql-operator/releases/download/v0.3.0/schemas.postgresql.aboutbits.it-v1.yml
```

2. Update existing `Schema` resources created before `0.3.0` in place to set `spec.database` to the database containing the schema.

> **Note:** If you prefer to recreate `Schema` resources instead of updating them in place, set `reclaimPolicy: Retain` and delete the old `Schema` resources before applying the CRD (deleting them afterward can fail finalizer removal while `spec.database` is missing), then reapply your manifests with `spec.database` set and restore your desired `reclaimPolicy`.
