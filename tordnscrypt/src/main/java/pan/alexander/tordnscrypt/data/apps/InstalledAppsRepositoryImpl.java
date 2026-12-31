/*
    This file is part of InviZible Pro.

    InviZible Pro is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    InviZible Pro is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with InviZible Pro.  If not, see <http://www.gnu.org/licenses/>.

    Copyright 2019-2026 by Garmatin Oleksandr invizible.soft@gmail.com
 */

package pan.alexander.tordnscrypt.data.apps;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.locks.ReentrantLock;
import javax.inject.Inject;
import javax.inject.Singleton;
import pan.alexander.tordnscrypt.domain.apps.InstalledApp;
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsRepository;
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsSnapshot;

@Singleton
public final class InstalledAppsRepositoryImpl implements InstalledAppsRepository {
    private static final long SCAN_RETRY_DELAY_MS = 100;
    private static final long MAX_AGE_MS = 24L * 60 * 60 * 1000;
    private final InstalledAppsDataSource source;
    private final Object stateLock = new Object();
    private final ReentrantLock scanLock = new ReentrantLock();
    private long sequence;
    private long revision;
    private Snapshot lastAttempt;
    private static final class Snapshot {
        final InstalledAppsSnapshot exported;
        final List<InstalledApp> apps;
        final boolean complete;
        boolean reconciled;
        final InstalledAppsScope scope;
        final long version;
        final long scannedAt;
        final long revision;

        Snapshot(List<InstalledApp> apps, boolean complete, InstalledAppsScope scope, long version,
                 long scannedAt, long revision) {
            this.exported = new InstalledAppsSnapshot(apps, complete, revision);
            this.apps = exported.apps;
            this.complete = exported.complete;
            this.scope = scope;
            this.version = version;
            this.scannedAt = scannedAt;
            this.revision = revision;
        }
    }

    private Snapshot snapshot;

    @Inject
    public InstalledAppsRepositoryImpl(InstalledAppsDataSource source) {
        this.source = source;
    }

    @Override public InstalledAppsSnapshot getApplications(Listener listener) {
        return toSnapshot(readSnapshot(listener, false, true));
    }

    @Override public void invalidate() {
        source.invalidate();
    }

    @Override public long getVersion() {
        return source.getVersion();
    }

    @Override public InstalledAppsSnapshot getApplicationsForRules() {
        Snapshot current = readSnapshot(null, false, false);
        if (current != null && current.complete || Thread.currentThread().isInterrupted()) {
            return toSnapshot(current);
        }
        try {
            synchronized (source.getCommitLock()) {
                InstalledAppsScope scope = source.getScope();
                Snapshot cached;
                synchronized (stateLock) {
                    cached = snapshot;
                }
                if (cached != null && cached.complete && cached.reconciled && scope.equals(cached.scope)) {
                    List<InstalledApp> retained = new ArrayList<>();
                    for (InstalledApp app : cached.apps) {
                        if (source.shouldRetainCachedApp(app)) {
                            retained.add(app);
                        }
                    }
                    return new InstalledAppsSnapshot(retained, true, cached.revision);
                }
            }
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            source.onFailure("rule inventory fallback", e);
        }
        return toSnapshot(current);
    }

    @Override public InstalledAppsSnapshot getCachedApplications() {
        try {
            InstalledAppsScope scope = source.getScope();
            synchronized (stateLock) {
                return snapshot != null && scope.equals(snapshot.scope) ? toSnapshot(snapshot) : null;
            }
        } catch (Exception e) {
            source.onFailure("getCachedApplications", e);
            return null;
        }
    }

    @Override public InstalledAppsSnapshot refreshApplications(Listener listener) {
        return toSnapshot(readSnapshot(listener, true, true));
    }

    private InstalledAppsSnapshot toSnapshot(Snapshot current) {
        return current == null ? new InstalledAppsSnapshot(Collections.emptyList(), false)
                : current.exported;
    }

    private Snapshot readSnapshot(Listener listener,
                                  boolean refresh, boolean updateRules) {
        try {
            long requestedSequence;
            synchronized (stateLock) {
                requestedSequence = sequence;
            }
            InstalledAppsScope scope = source.getScope();
            synchronized (stateLock) {
                if (!refresh && isFresh(snapshot, scope)) {
                    return snapshot;
                }
            }
            scanLock.lockInterruptibly();
            try {
                scope = source.getScope();
                synchronized (stateLock) {
                    if (sequence != requestedSequence && lastAttempt != null
                            && scope.equals(lastAttempt.scope)
                            && lastAttempt.version == source.getVersion()
                            && (!lastAttempt.complete || lastAttempt.reconciled)) {
                        return lastAttempt;
                    }
                    if (!refresh && isFresh(snapshot, scope)) {
                        return snapshot;
                    }
                }
                return scanSnapshot(listener, updateRules, scope);
            } finally {
                scanLock.unlock();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            source.onFailure("readSnapshot", e);
            return null;
        }
    }

    private Snapshot scanSnapshot(Listener listener, boolean updateRules, InstalledAppsScope scope)
            throws InterruptedException {
        while (true) {
            long currentVersion = source.getVersion();
            InstalledAppsSnapshot scan;
            try {
                scan = source.load(listener);
            } catch (CancellationException | InterruptedException e) {
                throw e;
            } catch (Exception e) {
                source.onFailure("scan", e);
                scan = new InstalledAppsSnapshot(Collections.emptyList(), false);
            }
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("Inventory scan interrupted");
            }
            List<InstalledApp> installed = scan.apps;
            List<InstalledApp> fresh = new ArrayList<>(installed);
            Collections.sort(fresh, (first, second) -> Integer.compare(first.uid, second.uid));
            InstalledAppsScope finalScope = source.getScope();
            synchronized (source.getCommitLock()) {
                if (currentVersion == source.getVersion() && scope.equals(finalScope)) {
                    List<Integer> removedCachedUids = new ArrayList<>();
                    if (!scan.complete) {
                        Snapshot cached;
                        synchronized (stateLock) {
                            cached = snapshot;
                        }
                        if (cached != null && cached.reconciled
                                && cached.version == currentVersion && scope.equals(cached.scope)) {
                            fresh = mergeWithCached(fresh, cached.apps, removedCachedUids);
                        }
                    }
                    boolean complete = !fresh.isEmpty();
                    boolean commitInventory = complete || !removedCachedUids.isEmpty();
                    if (!complete) {
                        source.onFailure("incomplete scan", new IllegalStateException(
                                "apps=" + fresh.size() + " enumerated=" + scan.complete));
                    }
                    Snapshot loaded;
                    boolean scopeChanged;
                    synchronized (stateLock) {
                        scopeChanged = snapshot != null && !scope.equals(snapshot.scope);
                        boolean changed = commitInventory
                                && (snapshot == null || scopeChanged || !snapshot.apps.equals(fresh));
                        loaded = new Snapshot(fresh, complete, scope, currentVersion,
                                source.elapsedRealtime(), changed ? ++revision : revision);
                        lastAttempt = loaded;
                        sequence++;
                        if (commitInventory) {
                            snapshot = loaded;
                        }
                    }
                    if (commitInventory) {
                        try {
                            source.onComplete(fresh, removedCachedUids, scopeChanged, updateRules);
                            synchronized (stateLock) {
                                loaded.reconciled = true;
                            }
                        } catch (Exception e) {
                            source.invalidate();
                            throw e;
                        }
                    }
                    return loaded;
                }
            }
            // Interruptible backoff before rescanning after an inventory version or scope change.
            //noinspection BusyWait
            Thread.sleep(SCAN_RETRY_DELAY_MS);
            scope = source.getScope();
        }
    }

    private List<InstalledApp> mergeWithCached(List<InstalledApp> observed, List<InstalledApp> cached,
                                                List<Integer> removedCachedUids) {
        Map<Integer, Map<String, Integer>> observedOwners = new HashMap<>();
        for (InstalledApp app : observed) {
            Map<String, Integer> owners = observedOwners.get(app.user);
            if (owners == null) {
                owners = new HashMap<>();
                observedOwners.put(app.user, owners);
            }
            for (String pack : app.packages) {
                owners.put(pack, app.uid);
            }
        }
        Map<Integer, InstalledApp> merged = new TreeMap<>();
        for (InstalledApp app : observed) {
            merged.put(app.uid, app);
        }
        for (InstalledApp app : cached) {
            if (merged.containsKey(app.uid)) {
                continue;
            }
            Map<String, Integer> owners = observedOwners.get(app.user);
            boolean moved = false;
            if (owners != null) {
                for (String pack : app.packages) {
                    Integer uid = owners.get(pack);
                    if (uid != null && uid != app.uid) {
                        moved = true;
                        break;
                    }
                }
            }
            if (!moved) {
                if (source.shouldRetainCachedApp(app)) {
                    merged.put(app.uid, app);
                } else {
                    removedCachedUids.add(app.uid);
                }
            }
        }
        return new ArrayList<>(merged.values());
    }

    private boolean isFresh(Snapshot current, InstalledAppsScope scope) {
        return current != null && current.complete && current.reconciled && scope.equals(current.scope)
                && current.version == source.getVersion()
                && source.elapsedRealtime() - current.scannedAt < MAX_AGE_MS;
    }
}
