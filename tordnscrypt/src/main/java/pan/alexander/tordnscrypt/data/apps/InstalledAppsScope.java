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
import java.util.Locale;
import java.util.Objects;

/** Platform-independent description of the visibility and naming scope. */
public final class InstalledAppsScope {
    private final boolean multiUser;
    private final boolean rootAvailable;
    private final boolean acrossUsersAllowed;
    private final List<String> profiles;
    private final Locale locale;

    public InstalledAppsScope(boolean multiUser, boolean rootAvailable, boolean acrossUsersAllowed,
                              List<String> profiles, Locale locale) {
        this.multiUser = multiUser;
        this.rootAvailable = rootAvailable;
        this.acrossUsersAllowed = acrossUsersAllowed;
        this.profiles = Collections.unmodifiableList(new ArrayList<>(profiles));
        this.locale = locale;
    }

    @Override public boolean equals(Object other) {
        if (!(other instanceof InstalledAppsScope scope)) {
            return false;
        }
        return multiUser == scope.multiUser && rootAvailable == scope.rootAvailable
                && acrossUsersAllowed == scope.acrossUsersAllowed
                && profiles.equals(scope.profiles) && locale.equals(scope.locale);
    }

    @Override public int hashCode() {
        return Objects.hash(multiUser, rootAvailable, acrossUsersAllowed, profiles, locale);
    }
}
