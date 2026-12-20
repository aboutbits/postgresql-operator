package it.aboutbits.postgresql.crd.grant;

import io.fabric8.kubernetes.client.KubernetesClient;
import io.javaoperatorsdk.operator.api.reconciler.Cleaner;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.DeleteControl;
import io.javaoperatorsdk.operator.api.reconciler.Reconciler;
import io.javaoperatorsdk.operator.api.reconciler.UpdateControl;
import it.aboutbits.postgresql.core.BaseReconciler;
import it.aboutbits.postgresql.core.CRPhase;
import it.aboutbits.postgresql.core.CRStatus;
import it.aboutbits.postgresql.core.DatabaseDoesNotExistException;
import it.aboutbits.postgresql.core.PostgreSQLContextFactory;
import it.aboutbits.postgresql.core.Privilege;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jooq.DSLContext;
import org.jspecify.annotations.NullMarked;

import java.io.Serial;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static it.aboutbits.postgresql.core.SQLUtil.isPublicRole;

@Slf4j
@RequiredArgsConstructor
@NullMarked
public class GrantReconciler
        extends BaseReconciler<Grant, CRStatus>
        implements Reconciler<Grant>, Cleaner<Grant> {
    /// The status of a resource must stay small enough for Kubernetes, and a [Grant] with empty `objects` can list
    /// every object of a large schema.
    private static final int MAX_LISTED_LINES_IN_MESSAGE = 100;

    private static final String NOT_APPLIED_MESSAGE = "Could not apply the listed privileges, so no grant or revoke of this Grant was applied. PostgreSQL grants a privilege only as a role that holds it with the grant option, such as the owner of the object, and a revoke removes only the grants of that role";

    private final GrantService grantService;

    private final KubernetesClient kubernetesClient;
    private final PostgreSQLContextFactory contextFactory;

    @Override
    public UpdateControl<Grant> reconcile(
            Grant resource,
            Context<Grant> context
    ) {
        var spec = resource.getSpec();
        var status = initializeStatus(resource);

        var namespace = resource.getMetadata().getNamespace();
        var name = resource.getMetadata().getName();

        log.info(
                "Reconciling Grant [resource={}/{}, status.phase={}]",
                namespace,
                name,
                status.getPhase()
        );

        var clusterRef = spec.getClusterRef();

        var clusterConnectionOptional = getReferencedClusterConnection(
                kubernetesClient,
                resource,
                clusterRef
        );

        var objectType = spec.getObjectType();
        var grantPrivileges = Set.copyOf(spec.getPrivileges());
        var allowedPrivilegesForObjectType = objectType.privilegesSet();

        if (!allowedPrivilegesForObjectType.containsAll(grantPrivileges)) {
            var invalid = new HashSet<>(grantPrivileges);

            invalid.removeAll(allowedPrivilegesForObjectType);

            setErrorPhase(
                    resource,
                    status,
                    "Grant contains invalid privileges for the specified objectType. [resource=%s/%s, objectType=%s, invalidPrivileges=%s, allowedPrivilegesForObjectType=%s]".formatted(
                            namespace,
                            name,
                            objectType,
                            invalid,
                            objectType.privileges()
                    )
            );

            return UpdateControl.patchStatus(resource);
        }

        if (clusterConnectionOptional.isEmpty()) {
            status.updatePhase(CRPhase.PENDING)
                    .setMessage("The specified ClusterConnection does not exist or is not ready yet [resource=%s/%s]".formatted(
                            getResourceNamespaceOrOwn(resource, clusterRef.getNamespace()),
                            clusterRef.getName()
                    ));

            return UpdateControl.patchStatus(resource)
                    .rescheduleAfter(Duration.ofSeconds(60));
        }

        var database = spec.getDatabase();
        var clusterConnection = clusterConnectionOptional.get();

        UpdateControl<Grant> updateControl;

        try (var dsl = contextFactory.getDSLContext(clusterConnection, database)) {
            // Run everything in a single transaction
            updateControl = dsl.transactionResult(
                    cfg -> reconcileInTransaction(
                            cfg.dsl(),
                            resource,
                            status
                    )
            );
        } catch (DatabaseDoesNotExistException _) {
            return handleUserError(
                    resource,
                    status,
                    databaseDoesNotExistMessage(resource, database)
            );
        } catch (PrivilegesNotAppliedException e) {
            return handleUserError(
                    resource,
                    status,
                    e.getMessage()
            );
        } catch (RuntimeException e) {
            return handleError(
                    resource,
                    status,
                    e
            );
        }

        return updateControl;
    }

    @Override
    public DeleteControl cleanup(
            Grant resource,
            Context<Grant> context
    ) {
        var spec = resource.getSpec();
        var status = initializeStatus(resource);

        var namespace = resource.getMetadata().getNamespace();
        var name = resource.getMetadata().getName();

        log.info(
                "Deleting Grant [resource={}/{}, status.phase={}]",
                namespace,
                name,
                status.getPhase()
        );

        if (status.getPhase() != CRPhase.DELETING) {
            status.updatePhase(CRPhase.DELETING)
                    .setMessage("Grant deletion in progress");

            context.getClient().resource(resource).patchStatus();

            return DeleteControl.noFinalizerRemoval()
                    .rescheduleAfter(Duration.ofMillis(100));
        }

        var clusterRef = spec.getClusterRef();

        var clusterConnectionOptional = getReferencedClusterConnection(
                kubernetesClient,
                resource,
                clusterRef
        );

        if (clusterConnectionOptional.isEmpty()) {
            status.setMessage("The specified ClusterConnection no longer exists or is not ready yet [resource=%s/%s]".formatted(
                    getResourceNamespaceOrOwn(resource, clusterRef.getNamespace()),
                    clusterRef.getName()
            ));

            context.getClient().resource(resource).patchStatus();

            return DeleteControl.noFinalizerRemoval()
                    .rescheduleAfter(Duration.ofSeconds(60));
        }

        var database = spec.getDatabase();
        var clusterConnection = clusterConnectionOptional.get();

        try (var dsl = contextFactory.getDSLContext(clusterConnection, database)) {
            dsl.transaction(cfg -> {
                var tx = cfg.dsl();

                // A role or schema that does not exist holds no privileges, so there is nothing to revoke
                if (!grantService.roleAndSchemaExist(tx, spec)) {
                    return;
                }

                var currentObjectPrivileges = grantService.determineCurrentObjectPrivileges(tx, spec);
                var initialPublicPrivileges = determineInitialPublicPrivileges(tx, spec);
                var revokedPrivileges = HashMap.<String, Set<Privilege>>newHashMap(currentObjectPrivileges.size());

                for (var objectPrivileges : currentObjectPrivileges.entrySet()) {
                    var object = objectPrivileges.getKey();
                    var privileges = revocablePrivileges(
                            spec,
                            objectPrivileges.getValue(),
                            initialPublicPrivileges.getOrDefault(object, Set.of())
                    );

                    if (privileges.isEmpty()) {
                        continue;
                    }

                    grantService.revoke(
                            tx,
                            spec,
                            object,
                            privileges
                    );
                    revokedPrivileges.put(object, privileges);
                }

                assertPrivilegesApplied(tx, resource, Map.of(), revokedPrivileges);
            });

            return DeleteControl.defaultDelete();
        } catch (DatabaseDoesNotExistException _) {
            warnDatabaseDoesNotExistOnDelete(resource, clusterConnection, database, "revoke of the privileges");

            return DeleteControl.defaultDelete();
        } catch (PrivilegesNotAppliedException e) {
            // An error that the user must fix, not a failure of the operator, so no stack trace
            log.warn(
                    "Failed to delete Grant [resource={}/{}, status.phase={}, message={}]",
                    namespace,
                    name,
                    status.getPhase(),
                    e.getMessage()
            );

            status.setMessage("Deletion failed: %s".formatted(e.getMessage()));

            context.getClient().resource(resource).patchStatus();

            return DeleteControl.noFinalizerRemoval()
                    .rescheduleAfter(Duration.ofSeconds(60));
        } catch (RuntimeException e) {
            log.error(
                    "Failed to delete Grant [resource={}/{}, status.phase={}]",
                    namespace,
                    name,
                    status.getPhase(),
                    e
            );

            status.setMessage("Deletion failed: %s".formatted(e.getMessage()));

            context.getClient().resource(resource).patchStatus();

            return DeleteControl.noFinalizerRemoval()
                    .rescheduleAfter(Duration.ofSeconds(60));
        }
    }

    /// The privileges that the operator revokes on its own initiative: on an object that the spec does not list, and
    /// on delete. For `public`, these are the current privileges without the built-in privileges of `PUBLIC` and
    /// without its initial privileges on the object, which the operator never revokes on its own. On a listed
    /// object, the operator sets exactly the listed privileges.
    private static Set<Privilege> revocablePrivileges(
            GrantSpec spec,
            Set<Privilege> currentPrivileges,
            Set<Privilege> initialPublicPrivileges
    ) {
        if (!isPublicRole(spec.getRole())) {
            return currentPrivileges;
        }

        var builtInPrivileges = spec.getObjectType().builtInPublicPrivileges();

        return currentPrivileges.stream()
                .filter(privilege -> !builtInPrivileges.contains(privilege) && !initialPublicPrivileges.contains(privilege))
                .collect(Collectors.toUnmodifiableSet());
    }

    /// The initial privileges of `PUBLIC` per object, read only for the role `public`, see [#revocablePrivileges].
    private Map<String, Set<Privilege>> determineInitialPublicPrivileges(
            DSLContext tx,
            GrantSpec spec
    ) {
        if (!isPublicRole(spec.getRole())) {
            return Map.of();
        }

        return grantService.determineInitialPublicPrivileges(tx, spec);
    }

    /// Fails when PostgreSQL did not apply a grant or a revoke, so that the transaction rolls back all statements of
    /// this pass, and the resource goes to the error status or keeps its finalizer.
    private void assertPrivilegesApplied(
            DSLContext tx,
            Grant resource,
            Map<String, Set<Privilege>> grantedPrivileges,
            Map<String, Set<Privilege>> revokedPrivileges
    ) {
        var notAppliedPrivileges = determineNotAppliedPrivileges(
                tx,
                resource.getSpec(),
                grantedPrivileges,
                revokedPrivileges
        );

        if (notAppliedPrivileges.isEmpty()) {
            return;
        }

        var namespace = resource.getMetadata().getNamespace();
        var name = resource.getMetadata().getName();

        if (notAppliedPrivileges.size() > MAX_LISTED_LINES_IN_MESSAGE) {
            // The message lists only the first lines, so the log keeps all of them
            log.warn(
                    "Could not apply the privileges of Grant [resource={}/{}]\n  • {}",
                    namespace,
                    name,
                    String.join("\n  • ", notAppliedPrivileges)
            );
        }

        throw new PrivilegesNotAppliedException("%s [resource=%s/%s]%s".formatted(
                NOT_APPLIED_MESSAGE,
                namespace,
                name,
                listedLines(notAppliedPrivileges)
        ));
    }

    /// PostgreSQL grants and revokes a privilege only as its grantor. An admin that is neither the owner, a superuser,
    /// nor inherits the privileges of a role that holds the privilege with the grant option, such as the owner,
    /// acts as itself, and when it holds the privilege without the grant option, PostgreSQL changes nothing and
    /// only warns.
    /// A privilege that another role granted stays after a revoke.
    ///
    /// @param grantedPrivileges the privileges per object that the grant statements asked PostgreSQL to give
    /// @param revokedPrivileges the privileges per object that the revoke statements asked PostgreSQL to take away
    /// @return one line per object with the privileges that PostgreSQL did not grant or did not revoke, and the
    /// grantors of the ones that stay, sorted
    private List<String> determineNotAppliedPrivileges(
            DSLContext tx,
            GrantSpec spec,
            Map<String, Set<Privilege>> grantedPrivileges,
            Map<String, Set<Privilege>> revokedPrivileges
    ) {
        if (grantedPrivileges.isEmpty() && revokedPrivileges.isEmpty()) {
            return List.of();
        }

        var grantorsAfterStatements = grantService.determineCurrentObjectPrivilegeGrantors(tx, spec);
        // Per object, the parts of its bullet; an object can have a grant and a revoke in the same pass
        var notAppliedPrivileges = HashMap.<String, List<String>>newHashMap(grantedPrivileges.size() + revokedPrivileges.size());

        grantedPrivileges.forEach((object, privileges) -> {
            var currentPrivileges = grantorsAfterStatements.getOrDefault(object, Map.of());
            var missingPrivileges = privileges.stream()
                    .filter(privilege -> !currentPrivileges.containsKey(privilege))
                    .sorted()
                    .toList();

            if (!missingPrivileges.isEmpty()) {
                notAppliedPrivileges.computeIfAbsent(object, _ -> new ArrayList<>(2))
                        .add("not granted %s".formatted(missingPrivileges));
            }
        });

        revokedPrivileges.forEach((object, privileges) -> {
            var currentPrivileges = grantorsAfterStatements.getOrDefault(object, Map.of());
            var remainingPrivileges = privileges.stream()
                    .filter(currentPrivileges::containsKey)
                    .sorted()
                    .toList();

            if (!remainingPrivileges.isEmpty()) {
                var remainingPrivilegesWithGrantors = remainingPrivileges.stream()
                        .map(privilege -> "%s (granted by %s)".formatted(
                                privilege,
                                String.join(", ", currentPrivileges.getOrDefault(privilege, Set.of())
                                        .stream()
                                        .sorted()
                                        .toList())
                        ))
                        .toList();

                notAppliedPrivileges.computeIfAbsent(object, _ -> new ArrayList<>(2))
                        .add("not revoked %s".formatted(String.join(", ", remainingPrivilegesWithGrantors)));
            }
        });

        return notAppliedPrivileges.entrySet()
                .stream()
                .map(entry -> "%s: %s".formatted(
                        grantService.displayName(tx, spec, entry.getKey()),
                        String.join(", ", entry.getValue())
                ))
                .sorted()
                .toList();
    }

    @Override
    protected CRStatus newStatus() {
        return new CRStatus();
    }

    @SuppressWarnings("java:S3776")
    private UpdateControl<Grant> reconcileInTransaction(
            DSLContext tx,
            Grant resource,
            CRStatus status
    ) {
        var namespace = resource.getMetadata().getNamespace();
        var name = resource.getMetadata().getName();

        var spec = resource.getSpec();

        var objectType = spec.getObjectType();

        var expectedObjects = Set.copyOf(
                Objects.requireNonNullElse(
                        spec.getObjects(),
                        Collections.emptySet()
                )
        );
        var isAllMode = expectedObjects.isEmpty();

        var expectedPrivileges = Set.copyOf(spec.getPrivileges());

        int databaseMajorVersion = tx.connectionResult(connection ->
                connection.getMetaData().getDatabaseMajorVersion()
        );

        var unsupportedPrivileges = expectedPrivileges.stream()
                .filter(privilege -> privilege.minimumPostgresVersion() != null
                        && databaseMajorVersion < privilege.minimumPostgresVersion()
                )
                .collect(Collectors.toMap(
                        Function.identity(),
                        Privilege::minimumPostgresVersion
                ));

        if (!unsupportedPrivileges.isEmpty()) {
            setErrorPhase(
                    resource,
                    status,
                    "The following privileges require a newer PostgreSQL version (current: %d): %s [resource=%s/%s]".formatted(
                            databaseMajorVersion,
                            unsupportedPrivileges,
                            namespace,
                            name
                    )
            );

            return UpdateControl.patchStatus(resource);
        }

        var resolvedRoutines = grantService.resolveRoutines(tx, spec);

        var ambiguousRoutines = resolvedRoutines.entrySet()
                .stream()
                .filter(entry -> entry.getValue().size() > 1)
                .map(entry -> "%s matches %s".formatted(
                        entry.getKey(),
                        String.join(", ", entry.getValue().keySet())
                ))
                .toList();

        if (!ambiguousRoutines.isEmpty()) {
            setErrorPhase(
                    resource,
                    status,
                    "Did not grant or revoke any privileges as the listed routine names are overloaded. Add the argument types to the name, for example calc(integer, text) [resource=%s/%s]%n  • %s".formatted(
                            namespace,
                            name,
                            String.join("\n  • ", ambiguousRoutines)
                    )
            );

            return UpdateControl.patchStatus(resource)
                    .rescheduleAfter(Duration.ofSeconds(60));
        }

        var currentObjectPrivileges = grantService.determineCurrentObjectPrivileges(tx, spec);
        var initialPublicPrivileges = determineInitialPublicPrivileges(tx, spec);
        var ownershipMap = grantService.determineObjectExistenceAndOwnership(tx, spec, resolvedRoutines);

        // Classify objects in a single pass
        var missingObjects = new ArrayList<String>();
        var ownedObjects = new ArrayList<String>();
        var processObjects = new ArrayList<String>();

        ownershipMap.forEach((object, isOwned) -> {
            var qualifiedObject = grantService.displayName(tx, spec, object);

            if (isOwned == null) {
                missingObjects.add(qualifiedObject);
            } else if (isOwned) {
                ownedObjects.add(qualifiedObject);
            } else {
                processObjects.add(object);
            }
        });

        if (!missingObjects.isEmpty()) {
            setErrorPhase(
                    resource,
                    status,
                    "Did not grant or revoke any privileges as the listed %s objects do not exist [resource=%s/%s]%n  • %s".formatted(
                            objectType,
                            namespace,
                            name,
                            String.join("\n  • ", missingObjects)
                    )
            );

            return UpdateControl.patchStatus(resource)
                    .rescheduleAfter(Duration.ofSeconds(60));
        }

        var revokedPrivileges = HashMap.<String, Set<Privilege>>newHashMap(currentObjectPrivileges.size());
        var grantedPrivileges = HashMap.<String, Set<Privilege>>newHashMap(processObjects.size());

        // 1. Reconcile objects explicitly listed in the Spec (processObjects).
        // We know these are NOT owned (filtered above) and ARE in the spec.
        for (var object : processObjects) {
            var currentPrivileges = currentObjectPrivileges.getOrDefault(object, Set.of());

            // Calculate Revokes: Current - Expected
            var privilegesToRevoke = new HashSet<>(currentPrivileges);
            privilegesToRevoke.removeAll(expectedPrivileges);

            if (!privilegesToRevoke.isEmpty()) {
                grantService.revoke(
                        tx,
                        spec,
                        object,
                        privilegesToRevoke
                );
                revokedPrivileges.put(object, privilegesToRevoke);
            }

            // If we are not in the "ALL" mode (objects is not empty), do explicit grants
            // In the "ALL" mode, an objectType without a bulk grant also needs explicit grants
            if (!isAllMode || !objectType.supportsGrantOnAll()) {
                // Calculate Grants: Expected - Current
                var privilegesToGrant = new HashSet<>(expectedPrivileges);
                privilegesToGrant.removeAll(currentPrivileges);

                if (!privilegesToGrant.isEmpty()) {
                    grantService.grant(
                            tx,
                            spec,
                            object,
                            privilegesToGrant
                    );
                    grantedPrivileges.put(object, privilegesToGrant);
                }
            }
        }

        // 2. Bulk grant ("ALL" mode only)
        if (isAllMode && !expectedPrivileges.isEmpty()) {
            var executed = grantService.grantOnAll(
                    tx,
                    spec,
                    expectedPrivileges
            );

            // The bulk grant changes something only if a non-owned object misses an expected privilege
            if (executed) {
                for (var object : processObjects) {
                    var privilegesToGrant = new HashSet<>(expectedPrivileges);
                    privilegesToGrant.removeAll(currentObjectPrivileges.getOrDefault(object, Set.of()));

                    if (!privilegesToGrant.isEmpty()) {
                        grantedPrivileges.put(object, privilegesToGrant);
                    }
                }
            }
        }

        // 2. Revoke orphaned object privileges (Objects with privileges but not in Spec)
        // We iterate current privileges and skip those we just processed.
        // Any object currently having privileges but not a key of 'ownershipMap' is an orphan.
        // The keys of 'ownershipMap' were either processed in Step 1 or skipped as 'owned'.
        for (var entry : currentObjectPrivileges.entrySet()) {
            var object = entry.getKey();

            // If the role owns the object, we can skip it:
            // - In "Explicit" mode: ownershipMap contains exactly the spec objects (a routine by its signature).
            // - In "ALL" mode: ownershipMap contains ALL objects.
            // Therefore, if it's in ownershipMap, it is NOT an orphan so we should not revoke anything
            if (ownershipMap.containsKey(object)) {
                continue;
            }

            // For public, the built-in and the initial privileges of PUBLIC on an unlisted object stay
            var privilegesToRevoke = revocablePrivileges(
                    spec,
                    entry.getValue(),
                    initialPublicPrivileges.getOrDefault(object, Set.of())
            );
            if (!privilegesToRevoke.isEmpty()) {
                grantService.revoke(
                        tx,
                        spec,
                        object,
                        privilegesToRevoke
                );
                revokedPrivileges.put(object, privilegesToRevoke);
            }
        }

        assertPrivilegesApplied(tx, resource, grantedPrivileges, revokedPrivileges);

        if (!grantedPrivileges.isEmpty() || !revokedPrivileges.isEmpty()) {
            log.info(
                    "Updating Grant [resource={}/{}]",
                    namespace,
                    name
            );
        } else {
            log.info(
                    "Grant up-to-date [resource={}/{}]",
                    namespace,
                    name
            );
        }

        String message = null;
        if (!ownedObjects.isEmpty()) {
            // A stable order, so that the message shows the same objects on each reconcile
            ownedObjects.sort(Comparator.naturalOrder());

            if (ownedObjects.size() > MAX_LISTED_LINES_IN_MESSAGE) {
                // The message lists only the first lines, so the log keeps all of them
                log.info(
                        "The role of Grant is the owner of the listed {} objects [resource={}/{}]\n  • {}",
                        objectType,
                        namespace,
                        name,
                        String.join("\n  • ", ownedObjects)
                );
            }

            message = "The role is the owner of the listed %s objects, so the Operator does not manage its privileges on them and did not grant or revoke them explicitly [resource=%s/%s]%s".formatted(
                    objectType,
                    namespace,
                    name,
                    listedLines(ownedObjects)
            );
        }

        status.updatePhase(CRPhase.READY)
                .setMessage(message);

        return UpdateControl.patchStatus(resource);
    }

    /// Lists at most [#MAX_LISTED_LINES_IN_MESSAGE] lines, one per line, and counts the lines that it leaves out.
    /// The caller logs the full list when it is longer.
    private static String listedLines(List<String> lines) {
        var notShownCount = lines.size() - MAX_LISTED_LINES_IN_MESSAGE;

        return "%n  • %s%s".formatted(
                String.join("\n  • ", lines.subList(0, Math.min(lines.size(), MAX_LISTED_LINES_IN_MESSAGE))),
                notShownCount > 0 ? "%n  and %d more, see the log of the operator".formatted(notShownCount) : ""
        );
    }

    private static final class PrivilegesNotAppliedException extends IllegalStateException {
        @Serial
        private static final long serialVersionUID = 1L;

        private PrivilegesNotAppliedException(String message) {
            super(message);
        }

        /// The message of the constructor, never `null`.
        @Override
        public String getMessage() {
            return Objects.requireNonNull(super.getMessage());
        }
    }
}
