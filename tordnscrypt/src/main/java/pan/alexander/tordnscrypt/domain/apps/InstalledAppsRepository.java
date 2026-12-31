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

package pan.alexander.tordnscrypt.domain.apps;

public interface InstalledAppsRepository {
    /** Mark metadata and icons stale without scanning or requesting a rule reload. */
    void invalidate();
    /** Shared invalidation generation; reading it must not scan applications. */
    long getVersion();

    interface Listener {
        void onAppAdded(InstalledApp app);
    }

    /** Reuse compatible, unexpired metadata; otherwise scan and reconcile membership. */
    InstalledAppsSnapshot getApplications(Listener listener);
    /** As above, without requesting a rule reload; failed scans may reuse compatible reconciled
     * metadata after excluding confirmed ownership replacements, without renewing its expiry. */
    InstalledAppsSnapshot getApplicationsForRules();
    /** Return compatible cached metadata immediately, or null; verify completeness before editing. */
    InstalledAppsSnapshot getCachedApplications();
    /** Request a scan, sharing work with overlapping requests. */
    InstalledAppsSnapshot refreshApplications(Listener listener);
}
