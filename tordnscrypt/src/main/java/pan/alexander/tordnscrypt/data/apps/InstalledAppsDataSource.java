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

import java.util.List;
import pan.alexander.tordnscrypt.domain.apps.InstalledApp;
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsRepository.Listener;
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsSnapshot;

public interface InstalledAppsDataSource {
    InstalledAppsSnapshot load(Listener listener) throws InterruptedException;
    InstalledAppsScope getScope();
    long elapsedRealtime();
    long getVersion();
    void invalidate();
    // Scan commits and existing package-policy edits must use the same monitor.
    Object getCommitLock();
    // Called only for cached rows missing from a partial scan, under the commit lock.
    boolean shouldRetainCachedApp(InstalledApp app);
    void onComplete(List<InstalledApp> apps, List<Integer> removedCachedUids, boolean scopeChanged, boolean updateRules);
    void onFailure(String operation, Exception error);
}
