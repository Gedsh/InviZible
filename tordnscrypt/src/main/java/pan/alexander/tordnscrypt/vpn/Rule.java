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

package pan.alexander.tordnscrypt.vpn;

import pan.alexander.tordnscrypt.domain.apps.InstalledApp;
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsRepository;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository;

import static pan.alexander.tordnscrypt.proxy.ProxyFragmentKt.CLEARNET_APPS_FOR_PROXY;
import static pan.alexander.tordnscrypt.utils.logger.Logger.loge;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.ALL_THROUGH_TOR;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.CLEARNET_APPS;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.UNLOCK_APPS;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.USE_PROXY_NON_TOR;

import androidx.preference.PreferenceManager;

public class Rule {
    public int uid;
    public String packageName;
    public String appName;
    public boolean apply = true;

    private Rule(InstalledApp info) {
        this.uid = info.uid;
        this.packageName = info.packageName;
        this.appName = info.toString();
    }

    public static List<Rule> getRules(
            Context context,
            PreferenceRepository preferences,
            InstalledAppsRepository appsRepository
    ) {
        try {
            return buildRules(PreferenceManager.getDefaultSharedPreferences(context),
                    preferences,
                    appsRepository.getApplicationsForRules().apps);
        } catch (Exception e) {
            loge("Rule getRules", e);
            return Collections.emptyList();
        }
    }

    public static List<Rule> buildRules(SharedPreferences prefs, PreferenceRepository preferences,
                                        List<InstalledApp> installedApps) {
        boolean routeAllThroughInviZible = prefs.getBoolean(ALL_THROUGH_TOR, true);

        String routingPreferenceKey;
        if (!routeAllThroughInviZible) {
            routingPreferenceKey = UNLOCK_APPS;
        } else {
            routingPreferenceKey = CLEARNET_APPS;
        }

        Set<String> setUnlockApps = preferences.getStringSetPreference(routingPreferenceKey);

        boolean useProxy = prefs.getBoolean(USE_PROXY_NON_TOR, false);
        Set<String> setBypassProxy;
        if (useProxy) {
            setBypassProxy = preferences.getStringSetPreference(CLEARNET_APPS_FOR_PROXY);
        } else {
            setBypassProxy = Collections.emptySet();
        }

        // Build rule list
        List<Rule> listRules = new ArrayList<>(installedApps.size());

        for (InstalledApp info : installedApps) {
            try {

                Rule rule = new Rule(info);

                String uidString = String.valueOf(info.uid);
                if (routeAllThroughInviZible) {
                    rule.apply = !setUnlockApps.contains(uidString) && !setBypassProxy.contains(uidString);
                } else {
                    rule.apply = setUnlockApps.contains(uidString) && !setBypassProxy.contains(uidString);
                }

                listRules.add(rule);
            } catch (Throwable ex) {
                loge("Rule buildRules", ex, true);
            }
        }

        return listRules;
    }
}
