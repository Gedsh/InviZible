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
import java.util.concurrent.locks.ReentrantLock;
import javax.inject.Inject;
import javax.inject.Singleton;
import pan.alexander.tordnscrypt.domain.apps.InstalledApp;
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsRepository;
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsSnapshot;

@Singleton
public final class InstalledAppsRepositoryImpl implements InstalledAppsRepository {
    private static final long MAX_AGE_MS = 24L * 60 * 60 * 1000;
    private final InstalledAppsDataSource source;
    private final Object stateLock = new Object();
    private final ReentrantLock scanLock = new ReentrantLock();
    private long sequence;
    private long revision;
    private Snapshot lastAttempt;
    private static final class Snapshot {
        final List<InstalledApp> apps;
        final boolean complete;
        boolean reconciled;
        final InstalledAppsScope scope;
        final long version;
        final long scannedAt;
        final long revision;

        Snapshot(List<InstalledApp> apps, boolean complete, InstalledAppsScope scope, long version,
                 long scannedAt, long revision) {
            this.apps = apps;
            this.complete = complete;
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
        return toSnapshot(readSnapshot(null, false, false));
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
                : new InstalledAppsSnapshot(current.apps, current.complete, current.revision);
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
                long currentVersion = source.getVersion();
                InstalledAppsSnapshot scan;
                try {
                    scan = source.load(listener);
                } catch (Exception e) {
                    source.onFailure("scan", e);
                    scan = new InstalledAppsSnapshot(Collections.emptyList(), false);
                }
                List<InstalledApp> installed = scan.apps;
                List<InstalledApp> fresh = new ArrayList<>(installed);
                Collections.sort(fresh, (first, second) -> Integer.compare(first.uid, second.uid));
                InstalledAppsScope finalScope = source.getScope();
                synchronized (source.getCommitLock()) {
                    boolean complete = scan.complete && !fresh.isEmpty()
                            && currentVersion == source.getVersion() && scope.equals(finalScope);
                    Snapshot loaded;
                    boolean scopeChanged;
                    synchronized (stateLock) {
                        scopeChanged = snapshot != null && !scope.equals(snapshot.scope);
                        boolean changed = complete
                                && (snapshot == null || scopeChanged || !snapshot.apps.equals(fresh));
                        loaded = new Snapshot(fresh, complete, scope, currentVersion,
                                source.elapsedRealtime(), changed ? ++revision : revision);
                        lastAttempt = loaded;
                        sequence++;
                        if (complete) {
                            snapshot = loaded;
                        }
                    }
                    if (complete) {
                        try {
                            source.onComplete(installed, scopeChanged, updateRules);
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
            } finally {
                scanLock.unlock();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            source.onFailure("readSnapshot", e);
            return null;
        }
    }

    private boolean isFresh(Snapshot current, InstalledAppsScope scope) {
        return current != null && current.reconciled && scope.equals(current.scope)
                && current.version == source.getVersion()
                && source.elapsedRealtime() - current.scannedAt < MAX_AGE_MS;
    }
}
