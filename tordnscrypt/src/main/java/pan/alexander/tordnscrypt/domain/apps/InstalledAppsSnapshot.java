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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class InstalledAppsSnapshot {
    public final List<InstalledApp> apps;
    /** Repository results use this for stable, nonempty usable lists, not exhaustive app visibility. */
    public final boolean complete;
    public final long revision;

    public InstalledAppsSnapshot(List<InstalledApp> apps, boolean complete) {
        this(apps, complete, -1);
    }

    public InstalledAppsSnapshot(List<InstalledApp> apps, boolean complete, long revision) {
        this.apps = Collections.unmodifiableList(new ArrayList<>(apps));
        this.complete = complete && !this.apps.isEmpty();
        this.revision = revision;
    }
}
