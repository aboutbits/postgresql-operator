# Upgrade guidelines

This file lists only the upgrades with manual steps; for any other upgrade, just upgrade.
When you skip versions, follow every section between your current and your target version, from the bottom of this file up.

Always pass your values files (`-f` or `--values`) to `helm upgrade`.
Up to `0.9.x`, `helm upgrade` does not update the CRDs: apply the listed CRDs first.

## 1.0.0 to 1.0.1

Up to `1.0.0`, the operator wrote the password of a `Role`, or its `SCRAM-SHA-256` verifier, in two cases:

- A `CREATE ROLE` or `ALTER ROLE` that sets a password failed: to `status.message` of the `Role` and to its log.
- The log level of `org.jooq` was `DEBUG` or `TRACE`: to its log for each such statement, also when it succeeded.

`1.0.1` hides it in both cases, but old logs and etcd backups can still contain it.

Search the operator logs from before the upgrade for `PASSWORD '`.
After the upgrade, put a new password into the Secret of each `Role` that you find; the operator then sets it in PostgreSQL.
If you no longer have all of these logs, do the same for every `Role` with a `passwordSecretRef`.

When a `CREATE ROLE` or `ALTER ROLE` that sets a password fails, `status.message` and the log now show `Statement failed [sql=…, error=…]` instead of `SQL […]; …`.
Update alerts or scripts that match the old text.

## 0.9.x to 1.0.0

| Change | Affects you if | When |
| --- | --- | --- |
| [Kubernetes 1.30 or later](#kubernetes-130-or-later) | You run Kubernetes 1.29 | Before |
| [Values root `app` is now `operator`](#helm-values-root-renamed-from-app-to-operator) | You use the Helm chart | Before |
| [Controller names start with `postgresql`](#controller-names-prefixed-with-postgresql) | You restrict controllers to namespaces, or filter metrics by `controller_name` | Before |
| [RBAC changes](#rbac-changes) | You patch the chart with a post-renderer, or use a cross-namespace `adminSecretRef` | Before |
| [Update strategy `Recreate`](#deployment-update-strategy-defaults-to-recreate) | You use Server-Side Apply | Before |
| [Restricted security context and read-only root file system](#restricted-security-context-and-read-only-root-file-system) | You add a volume named `tmp` or a mount on `/tmp`, or patch the Pod security with a post-renderer | Before |
| [Trailing line breaks removed from Secret values](#trailing-line-breaks-removed-from-secret-values) | A Secret password ends with a line break | Before |
| [The chart manages the CRDs](#crds-installed-and-upgraded-by-the-helm-chart) | You use the Helm chart | During (Before with `crds.enabled=false`) |
| [Database names in the JDBC URL](#database-names-encoded-in-the-jdbc-url) | A `spec.database` contains `+`, `%` or `?` | After |
| [Readiness check no longer connects to PostgreSQL](#readiness-check-no-longer-connects-to-postgresql) | You use the Pod readiness to watch PostgreSQL | Info |
| [`clusterRef` is immutable](#clusterref-is-immutable) | You move resources to another `ClusterConnection` | Info |
| [No line breaks in `Database` and `Role` names](#no-line-breaks-in-database-and-role-names) | You create such a name | Info |
| [Defaults in the CRDs](#defaults-in-the-crds) | You set optional fields to `null` | Info |
| [New keys in status and log messages](#new-keys-in-status-and-log-messages) | Alerts or scripts match the text of `status.message` or of log lines | Info |

In short:

1. Do the steps marked "Before".

2. Upgrade with `--reset-values`, your values file (leave out `-f values.yaml` if you have none), and `--take-ownership` (Helm 3.17 or later, or Helm 4):

   ```bash
   helm upgrade <release> oci://ghcr.io/aboutbits/helm-charts/postgresql-operator --version 1.0.0 --namespace <namespace> --reset-values -f values.yaml --take-ownership
   ```

   - **Older Helm, or Flux, with the CRDs in the chart:** first label and annotate the CRDs, as shown [below](#crds-installed-and-upgraded-by-the-helm-chart).
   - **`crds.enabled=false`:** first apply the `1.0.0` CRDs, as shown [below](#crds-managed-outside-of-helm).
   - **Helm 4 with Server-Side Apply:** also see [Recreate](#deployment-update-strategy-defaults-to-recreate) and the `--force-conflicts` case [below](#crds-installed-and-upgraded-by-the-helm-chart).
   - **Argo CD:** bump the chart version in the `Application` and sync; Argo CD needs no `--take-ownership`.

3. Do the steps marked "After".

### Kubernetes 1.30 or later

`1.0.0` needs Kubernetes 1.30 or later, and the Helm chart refuses an older cluster.
On 1.30 to 1.32, the feature gate `CRDValidationRatcheting` must stay on, which is the default: the CRDs use `optionalOldSelf`, which needs it.
Upgrade the cluster before the operator.

### Helm values root renamed from `app` to `operator`

The `1.0.0` chart fails when the values key `app` is set.

Before the upgrade:

1. Move everything under `app:` to `operator:` in your values, also in an Argo CD `Application` or Flux `HelmRelease`, and change `--set app.*` to `--set operator.*`.

2. If your values live only in the Helm release (for example from `--set` with `--reuse-values`), export them, then rename `app:` to `operator:` in the file:

   ```bash
   helm get values <release> -n <namespace> -o yaml > values.yaml
   ```

3. Upgrade with `--reset-values`, never with `--reuse-values`: it reuses the `0.9.x` defaults under `app`, and the chart fails.

### Controller names prefixed with `postgresql`

Each controller name now starts with `postgresql`, for example `postgresqldatabasereconciler`.

If you set `QUARKUS_OPERATOR_SDK_CONTROLLERS_*_NAMESPACES` (Helm values or your own Deployment), insert `POSTGRESQL` after `CONTROLLERS_` in each key before the upgrade, for example `QUARKUS_OPERATOR_SDK_CONTROLLERS_POSTGRESQLDATABASERECONCILER_NAMESPACES`.
The operator ignores the old keys: it watches all namespaces, and the chart creates cluster-wide `ClusterRoleBinding` resources.

The JOSDK metrics, such as `reconciliations_active`, use the new name in their `controller_name` label, for example `controller_name="postgresqldatabasereconciler"` instead of `"databasereconciler"`.
Update dashboards and alerts that filter on this label.

### RBAC changes

`helm upgrade` applies the new RBAC; act only in these cases:

- **A post-renderer sets the name of the password fingerprint Secret:** remove it and set `operator.envs.POSTGRESQL_OPERATOR_PASSWORD_FINGERPRINT_SECRET_NAME`, so the chart's `postgresql-operator-password-fingerprint-key` `Role` grants access to the same Secret.
- **An `adminSecretRef` points to another namespace:** the operator can now read Secrets in the namespaces that `postgresqlclusterconnectionreconciler` watches.
  For a Secret in a namespace that neither `postgresqlclusterconnectionreconciler` nor `postgresqlrolereconciler` watches, you still need a `Role` and `RoleBinding` there that grant the operator `ServiceAccount` `get` on it.

### Deployment update strategy defaults to `Recreate`

The Deployment now uses `strategy.type: Recreate` (`operator.strategy.type`), because the operator has no leader election yet.
During each upgrade, the old Pod stops before the new one starts: reconciliation pauses briefly, and PostgreSQL objects are not affected.

With Server-Side Apply (Helm 4 install defaults, `--server-side=true`, Argo CD `ServerSideApply=true`, or `kubectl apply --server-side`), the switch from `RollingUpdate` to `Recreate` fails with `spec.strategy.rollingUpdate: Forbidden`.
Helm 3 releases are not affected, also when Helm 4 upgrades them with `--server-side=auto` (the default).

Before the upgrade, do one of these:

- Clear `rollingUpdate` on the live Deployment:

  ```bash
  kubectl patch deployment postgresql-operator -n <namespace> --type=merge -p '{"spec":{"strategy":{"type":"Recreate","rollingUpdate":null}}}'
  ```

  A later Server-Side Apply upgrade that changes `operator.strategy.type` then needs `--force-conflicts`.

- With Helm 4, pass `--server-side=false` to this upgrade.
  The release then uses client-side apply until you pass `--server-side=true`.

### Restricted security context and read-only root file system

The operator Pod now meets the `restricted` Pod Security Standard, and its root file system is read-only.
The chart has two new values with these defaults:

```yaml
operator:
  podSecurityContext:
    runAsNonRoot: true
    seccompProfile:
      type: RuntimeDefault
  securityContext:
    allowPrivilegeEscalation: false
    readOnlyRootFilesystem: true
    capabilities:
      drop:
        - ALL
```

The JVM and Vert.x write to `/tmp`, so the chart always adds a `tmp` volume (`emptyDir` with `medium: Memory`) on `/tmp`, before `operator.volumes` and `operator.volumeMounts`.
The few files in `/tmp` count against the memory limit of the container.

Before the upgrade:

- Rename a volume of your own that is called `tmp`: Kubernetes refuses a Pod with two volumes of the same name.
- Remove a volume mount of your own on `/tmp`, in your values or in a post-renderer, and its volume if no other mount uses it: Kubernetes refuses a container with two mounts on the same path, and the chart now provides `/tmp`.
- Remove a post-renderer patch that sets the Pod or container security context, and use the two values instead.

The chart refuses values with a volume named `tmp` or a mount on `/tmp`, so `helm upgrade` reports these cases before it applies anything.

### Trailing line breaks removed from Secret values

The operator now removes trailing `\r` and `\n` from the `username` and `password` of the Secrets that `adminSecretRef` and `passwordSecretRef` reference.

- **Admin password:** if the password in PostgreSQL really ends with a line break, change it before the upgrade, or the `ClusterConnection` can no longer log in.
- **`Role` password:** the operator sets it again without the line break, so its clients must then use it without the line break.

### CRDs installed and upgraded by the Helm chart

The chart now installs and upgrades the seven CRDs; `helm uninstall` keeps them.

Helm must adopt the existing CRDs once, or the upgrade fails with `invalid ownership metadata`:

- **Helm 3.17 or later, or Helm 4:** add `--take-ownership`, as in the command above.
  A new install after `helm uninstall` with another release name or namespace needs it too; with an older Helm, run the commands below with the new values.

- **Older Helm, or Flux** (a `HelmRelease` cannot pass `--take-ownership`): label and annotate the CRDs, then upgrade, or reconcile the `HelmRelease` again.
  `<release>` and `<namespace>` are the name and namespace of the Helm release, as `helm list -A` shows them:

  ```bash
  kubectl label crd clusterconnections.postgresql.aboutbits.it databases.postgresql.aboutbits.it schemas.postgresql.aboutbits.it extensions.postgresql.aboutbits.it roles.postgresql.aboutbits.it grants.postgresql.aboutbits.it defaultprivileges.postgresql.aboutbits.it app.kubernetes.io/managed-by=Helm --overwrite
  kubectl annotate crd clusterconnections.postgresql.aboutbits.it databases.postgresql.aboutbits.it schemas.postgresql.aboutbits.it extensions.postgresql.aboutbits.it roles.postgresql.aboutbits.it grants.postgresql.aboutbits.it defaultprivileges.postgresql.aboutbits.it meta.helm.sh/release-name=<release> meta.helm.sh/release-namespace=<namespace> --overwrite
  ```

- **Helm 4, with CRDs applied by `kubectl apply --server-side`** (as in the earlier sections of this guide): add `--force-conflicts` to this upgrade, or it fails with `conflict with "kubectl": .spec.versions`.

#### CRDs managed outside of Helm

`--skip-crds`, Argo CD `skipCrds`, Flux `crds: Skip`, `helm template` without `--include-crds` and Kustomize `helmCharts` without `includeCRDs` no longer skip the CRDs.

To manage the CRDs yourself, set `crds.enabled=false`; you then need no adoption.
Before each upgrade, apply the CRDs of the new release, because `helm show crds` no longer returns them:

```bash
for crd in clusterconnections databases schemas extensions roles grants defaultprivileges; do
  kubectl apply --server-side --force-conflicts -f https://github.com/aboutbits/postgresql-operator/releases/download/v<version>/$crd.postgresql.aboutbits.it-v1.yml
done
```

- **Argo CD with `skipCrds`:** set `crds.enabled=false` in the same change as the bump to `1.0.0`.
- **Argo CD without `skipCrds`:**
  1. Sync the `1.0.0` chart with the default `crds.enabled`.
     This puts `argocd.argoproj.io/sync-options: Prune=false` and `argocd.argoproj.io/compare-options: IgnoreExtraneous` on the CRDs.
  2. Only then set `crds.enabled=false`.

> [!WARNING]
> If you set `crds.enabled=false` before the sync of step 1 finishes, for example in the same change as the bump to `1.0.0`, Argo CD prunes the CRDs, and with them every custom resource.

### Database names encoded in the JDBC URL

The operator now URL-encodes `spec.database` in the JDBC URL.
Up to `0.9.x`, pgJDBC read `+` as a space and `%XX` as an encoded character, and cut the name at `?`.

If a `spec.database` contains `+`, `%` or `?`, set it to the real database name after the upgrade:

1. Edit it in each `ClusterConnection`.
2. Delete and recreate each `Schema`, `Grant`, `DefaultPrivilege` and `Extension`, because their `spec.database` is immutable.

### Readiness check no longer connects to PostgreSQL

`/q/health/ready` no longer has the check `PostgreSQL Instances`, so an unreachable PostgreSQL server no longer makes the operator Pod unready or blocks `helm upgrade --wait`.

The phase of a `ClusterConnection` shows the result of its last connection only.
The operator connects again when the `ClusterConnection` changes, when the operator starts, every 60 seconds after an error, and otherwise after at most 10 hours.

### `clusterRef` is immutable

`spec.clusterRef` of a `Database`, `Schema`, `Role`, `Grant`, `DefaultPrivilege` and `Extension` can no longer change, because the object would stay on the old server without an owner.
To move such a resource to another `ClusterConnection`, delete it and create it again.
The delete acts on the old server.
A `Database`, `Schema` or `Extension` follows its `reclaimPolicy`: set `Retain` first to keep the object there.
A `Role`, `Grant` or `DefaultPrivilege` has no `reclaimPolicy`: its delete drops the role or revokes the privileges on the old server.

### No line breaks in `Database` and `Role` names

`spec.name` of a new `Database` or `Role` must not contain `\r` or `\n`; PostgreSQL 19 refuses such names too.

### Defaults in the CRDs

The CRDs now declare the default of each optional field that has one, such as `reclaimPolicy: Retain`, `passwordEncryption: scram-sha-256`, the `Role` flags and the `Extension` cascade flags.
`kubectl explain` and `kubectl get -o yaml` show them, and a `null` value gets the default.

### New keys in status and log messages

The keys in the brackets of status and log messages now follow one rule: a value from the CRD has its CRD path as key, a reference to one object is `key=namespace/name`, and any other value has a camelCase name.
The keys also have one order: `resource` first, then the values from the spec and the references, and `status.phase` and `message` last.
A current value stands just before its target value, also when the target is a spec value, as in `installedSchema=…, spec.schema=…`.
Update alerts or scripts that match these texts:

| Before | After |
| --- | --- |
| `[resource=ns/name]` for the referenced `ClusterConnection` | `[spec.clusterRef=ns/name]` |
| `secret.namespace=ns, secret.name=name` | `secret=ns/name` |
| `secret.name=name` alone, when the operator namespace is unknown | `secretName=name` |
| `expected.secret.type=…, actual.secret.type=…` | `actualType=…, expectedType=…` |
| `newOwner` | `spec.owner` |
| `objectType`, `allowedPrivilegesForObjectType` | `spec.objectType`, `allowedPrivileges` |
| `database` | `spec.database` |
| `extension`, and `schema` and `version` from the spec, in `Extension` messages | `spec.name`, `spec.schema`, `spec.version` |
| `newSchema` and `newVersion` in `Extension` messages | `spec.schema` and `spec.version` |
| The schema of the installed extension as `schema` or `previousSchema` | `installedSchema` |
| `previousVersion` in the `Extension` update log, and `version` in the log `Adopting Extension` | `installedVersion` |
| `status.phase`, `status.observedGeneration`, `metadata.generation` of the referenced `ClusterConnection` in "The specified ClusterConnection …" logs | `currentPhase`, `observedGeneration`, `generation` |
| `version` in "The version is not available on the server" | `requestedVersion` |
| `defaultVersion=…, installedVersion=…` | `installedVersion=…, defaultVersion=…` |
| `resource=ns/name` at the end of `Extension` and "database does not exist" messages | `resource=ns/name` first |
| `Retaining Database …` (also `Schema`, `Extension`) | `Deleting Database […, spec.reclaimPolicy=Retain, …]` |
| `Deleteing Database …` (also `Schema`, `Extension`) | `Deleting Database […, spec.reclaimPolicy=Delete, …]` |

`resource=ns/name` still names the resource that the message belongs to.

## 0.8.x to 0.9.0

### Before applying the new CRDs

1. **`Role` with empty `inherit:` or `connectionLimit:`:** set `inherit: false` or `connectionLimit: 0` to keep the old behavior.
   The new CRD drops `null`, also before the operator upgrade, so the defaults `INHERIT` and `-1` apply (see [RoleFlags](docs/role.md#roleflags)).

2. **`Grant` and `DefaultPrivilege` with `role: public`:** check that each spec is what you want.
   `0.9.0` reconciles them, retries deletes that were waiting, and revokes `PUBLIC` privileges outside the spec, also built-in ones (see [Grant: PUBLIC](docs/grant.md#public) and [DefaultPrivilege: PUBLIC](docs/default-privilege.md#public)):

   ```bash
   kubectl get grants.postgresql.aboutbits.it -A -o json | jq '.items[] | select(.spec.role == "public") | .metadata'
   kubectl get defaultprivileges.postgresql.aboutbits.it -A -o json | jq '.items[] | select(.spec.role == "public") | .metadata'
   ```

3. **Mixed-case or quoted `role`, `owner` or `schema` in `Grant` and `DefaultPrivilege`:** `0.9.0` quotes these names with `quote_ident`.
   Look for uppercase letters or characters that need quoting, such as hyphens, dots, spaces, leading digits, or keywords like `user`:
   - If both `"App"` and `app` exist in PostgreSQL, resolve this first, or `0.9.0` revokes privileges outside the spec from `"App"`.
   - A name like `app-reader` that stayed in `ERROR` now reconciles, retries a waiting delete, and revokes privileges outside its spec: check the spec.
   - Without an exact match in PostgreSQL, the resource enters `ERROR`: recreate it with the exact unquoted name; the delete revokes nothing.

### Apply the new and updated CRDs

The operator does not start without the new `Extension` CRD:

```bash
for crd in extensions roles grants defaultprivileges; do
  kubectl apply --server-side --force-conflicts -f https://github.com/aboutbits/postgresql-operator/releases/download/v0.9.0/$crd.postgresql.aboutbits.it-v1.yml
done
```

### Namespace-scoped Helm deployments

If you restrict the other controllers to namespaces, restrict the new `Extension` controller too, or it watches all namespaces:

```yaml
app:
  envs:
    QUARKUS_OPERATOR_SDK_CONTROLLERS_EXTENSIONRECONCILER_NAMESPACES: JOSDK_WATCH_CURRENT # or comma-separated namespaces
```

### Non-Helm deployments

Add RBAC rules for `extensions`, `extensions/status` and `extensions/finalizers` in the API group `postgresql.aboutbits.it`, with the verbs of the other CRDs.
If you restrict controllers to namespaces, also set `QUARKUS_OPERATOR_SDK_CONTROLLERS_EXTENSIONRECONCILER_NAMESPACES`.

### After upgrading

- `Grant` enters `ERROR` when PostgreSQL only warned, for example when the admin role lacks owner privileges (see [Applied Privileges](docs/grant.md#applied-privileges) and [Admin privileges](docs/cluster-connection.md#admin-privileges)).
- The operator no longer changes a role's privileges on objects it owns, or an owner's self-default privileges, and does not repair earlier revokes (see [Owned Objects](docs/grant.md#owned-objects) and [Owner as Role](docs/default-privilege.md#owner-as-role)).

## 0.8.0 to 0.8.1

The Helm chart moved from `oci://ghcr.io/aboutbits/charts/postgresql-operator` to `oci://ghcr.io/aboutbits/helm-charts/postgresql-operator`, where `0.8.1` and later are published.
Update the chart address everywhere you use it; `0.8.0` stays at the old address:

```bash
helm upgrade <release> oci://ghcr.io/aboutbits/helm-charts/postgresql-operator --version <version> --namespace <namespace> -f values.yaml
```

## 0.6.0 to 0.7.0

1. Apply the updated `Role` CRD before the upgrade, or the operator resets every role password on every reconcile:

   ```bash
   kubectl apply --server-side --force-conflicts -f https://github.com/aboutbits/postgresql-operator/releases/download/v0.7.0/roles.postgresql.aboutbits.it-v1.yml
   ```

2. The operator now hashes passwords with `SCRAM-SHA-256` itself (see [Password handling](docs/role.md#password-handling)).
   Set `passwordEncryption: server` before the upgrade on each `Role` whose clients need `MD5`, or whose password policies (`credcheck`, Cloud SQL) must see the cleartext password.
   `MD5` also needs `password_encryption = 'md5'` in the operator's PostgreSQL session (see [`passwordEncryption`](docs/role.md#passwordencryption)).

3. Without Helm, with custom Secret RBAC, or when `QUARKUS_OPERATOR_SDK_CONTROLLERS_ROLERECONCILER_NAMESPACES` excludes the operator namespace: in the operator namespace, give the operator `ServiceAccount` `get` on the Secret `postgresql-operator-password-fingerprint-key` and `create` on Secrets.

## 0.5.0 to 0.6.0

To use `spec.adminSecretFileRef` (see [FileRef](docs/cluster-connection.md#fileref-adminsecretfileref)), apply the updated `ClusterConnection` CRD before the upgrade:

```bash
kubectl apply --server-side --force-conflicts -f https://github.com/aboutbits/postgresql-operator/releases/download/v0.6.0/clusterconnections.postgresql.aboutbits.it-v1.yml
```

## 0.4.2 to 0.4.3

If you use no image pull secret, skip `0.4.3` and upgrade to `0.4.4` or later: `0.4.3` renders an empty `- {}` image pull secret.

If you set `app.imagePullSecret`, replace it with the list `app.imagePullSecrets` before the upgrade, because Helm ignores the old key:

```yaml
app:
  imagePullSecrets:
    - name: my-registry-secret
```

## 0.3.x to 0.4.0

`0.4.0` tightens the validation of all six CRDs:

- `name` and `namespace` of `clusterRef`, `adminSecretRef` and `passwordSecretRef` must match `^[a-z]([a-z0-9\-]{0,61}[a-z0-9])?$`.
- `ClusterConnection.spec.host` must be a valid hostname, IPv4 or IPv6 address.

`1.0.0` relaxes the reference rule: `name` may be any DNS subdomain, and `namespace` may start with a digit. If you upgrade straight to `1.0.0` or later, skip step 2 for a reference that `1.0.0` accepts.

Before the upgrade:

1. Fix each invalid `spec.host`.

2. For an invalid reference in the same namespace with a valid `name`, remove `namespace`.
   Otherwise, create a replacement Secret or `ClusterConnection` with a valid name and namespace, and update the reference in place.
   A replacement `ClusterConnection` needs a valid `adminSecretRef` and must reach `READY`.
   Do not delete and recreate `Database`, `Schema`, `Role`, `Grant` or `DefaultPrivilege` resources: a delete drops or revokes PostgreSQL objects.

3. Apply all six CRDs:

   ```bash
   for crd in clusterconnections databases schemas roles grants defaultprivileges; do
     kubectl apply --server-side --force-conflicts -f https://github.com/aboutbits/postgresql-operator/releases/download/v0.4.0/$crd.postgresql.aboutbits.it-v1.yml
   done
   ```

## 0.2.x to 0.3.0

`0.3.0` adds a required, immutable `spec.database` to `Schema`.

1. Apply the updated `Schema` CRD before the upgrade:

   ```bash
   kubectl apply --server-side --force-conflicts -f https://github.com/aboutbits/postgresql-operator/releases/download/v0.3.0/schemas.postgresql.aboutbits.it-v1.yml
   ```

2. On each existing `Schema`, set `spec.database` to the database that holds the schema: before `0.3.0`, that is the database of its `ClusterConnection`.

To recreate the `Schema` resources instead: set `reclaimPolicy: Retain`, delete them before you apply the CRD (a later delete can get stuck on the finalizer), apply your manifests with `spec.database`, then restore your `reclaimPolicy`.
