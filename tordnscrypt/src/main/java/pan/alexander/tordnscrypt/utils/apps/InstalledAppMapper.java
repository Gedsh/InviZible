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

package pan.alexander.tordnscrypt.utils.apps;

import java.util.ArrayList;
import java.util.List;

import pan.alexander.tordnscrypt.domain.apps.InstalledApp;
import pan.alexander.tordnscrypt.settings.tor_apps.ApplicationData;

/** Maps between shared metadata and independent Android application rows. */
public final class InstalledAppMapper {
    private InstalledAppMapper() {
    }

    public static InstalledApp fromApplicationData(ApplicationData app) {
        return new InstalledApp(
                app.getUid(),
                app.getPack(),
                app.getNames(),
                app.getPackages(),
                app.getSystem(),
                app.getHasInternetPermission(),
                app.getDisabled(),
                app.getArchived(),
                app.getUser()
        );
    }

    public static List<InstalledApp> fromApplicationData(List<ApplicationData> apps) {
        List<InstalledApp> result = new ArrayList<>(apps.size());
        for (ApplicationData app : apps) {
            result.add(fromApplicationData(app));
        }
        return result;
    }

    /** Creates an independent row without an icon or selection. */
    public static ApplicationData fromInstalledApp(InstalledApp app) {
        ApplicationData row = new ApplicationData(
                app.names.iterator().next(),
                app.packageName, app.uid,
                null,
                app.system,
                app.hasInternetPermission,
                false,
                app.disabled,
                app.archived,
                app.user
        );
        row.getNames().addAll(app.names);
        row.getPackages().addAll(app.packages);
        return row;
    }

    public static List<ApplicationData> fromInstalledApp(List<InstalledApp> apps) {
        List<ApplicationData> result = new ArrayList<>(apps.size());
        for (InstalledApp app : apps) {
            result.add(fromInstalledApp(app));
        }
        return result;
    }
}
