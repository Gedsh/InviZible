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

import androidx.annotation.NonNull;

import java.util.Collection;
import java.util.Collections;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** Immutable installed-app metadata, shared without icons or screen selections. */
public final class InstalledApp {
    public final int uid;
    public final String packageName;
    public final Set<String> names;
    public final Set<String> packages;
    public final boolean system;
    public final boolean hasInternetPermission;
    public final boolean disabled;
    public final boolean archived;
    public final int user;
    private final String displayName;

    public InstalledApp(int uid, String packageName, Collection<String> names,
                        Collection<String> packages, boolean system, boolean hasInternetPermission,
                        boolean disabled, boolean archived, int user) {
        this.uid = uid;
        this.packageName = packageName;
        this.names = Collections.unmodifiableSet(new TreeSet<>(names));
        this.packages = Collections.unmodifiableSet(new TreeSet<>(packages));
        this.system = system;
        this.hasInternetPermission = hasInternetPermission;
        this.disabled = disabled;
        this.archived = archived;
        this.user = user;
        displayName = formatNames(this.names);
    }

    private static String formatNames(Set<String> names) {
        StringBuilder result = new StringBuilder();
        boolean first = true;
        for (String name : names) {
            if (!first) {
                result.append(", ");
            }
            result.append(name);
            first = false;
        }
        return result.toString();
    }

    @NonNull
    @Override public String toString() {
        return displayName;
    }

    @Override public boolean equals(Object other) {
        if (!(other instanceof InstalledApp app)) {
            return false;
        }
        return uid == app.uid && user == app.user && system == app.system
                && hasInternetPermission == app.hasInternetPermission
                && disabled == app.disabled && archived == app.archived
                && packageName.equals(app.packageName) && names.equals(app.names)
                && packages.equals(app.packages);
    }

    @Override public int hashCode() {
        return Objects.hash(uid, packageName, names, packages, system,
                hasInternetPermission, disabled, archived, user);
    }
}
