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

import android.content.Context;
import android.content.SharedPreferences;
import android.os.UserHandle;
import android.os.UserManager;

import androidx.preference.PreferenceManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

import javax.inject.Inject;
import javax.inject.Singleton;

import pan.alexander.tordnscrypt.data.apps.InstalledAppsDataSource;
import pan.alexander.tordnscrypt.data.apps.InstalledAppsScope;
import pan.alexander.tordnscrypt.domain.apps.InstalledApp;
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsRepository.Listener;
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsSnapshot;
import pan.alexander.tordnscrypt.modules.ModulesStatus;
import pan.alexander.tordnscrypt.utils.Utils;

import static pan.alexander.tordnscrypt.utils.logger.Logger.loge;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.MULTI_USER_SUPPORT;

@Singleton
public class AndroidInstalledAppsDataSource implements InstalledAppsDataSource {
    private static final AtomicLong inventoryVersion = new AtomicLong();
    private final Context context;
    private final SharedPreferences prefs;
    private final dagger.Lazy<InstalledAppsPolicy> policy;

    @Inject
    public AndroidInstalledAppsDataSource(Context context, dagger.Lazy<InstalledAppsPolicy> policy) {
        this(context, PreferenceManager.getDefaultSharedPreferences(context), policy);
    }

    public AndroidInstalledAppsDataSource(Context context, SharedPreferences prefs,
                                          dagger.Lazy<InstalledAppsPolicy> policy) {
        this.context = context;
        this.prefs = prefs;
        this.policy = policy;
    }

    protected List<UserHandle> profiles() {
        UserManager users = (UserManager) context.getSystemService(Context.USER_SERVICE);
        return users == null ? Collections.emptyList() : users.getUserProfiles();
    }

    @Override
    public InstalledAppsScope getScope() {
        boolean multiUser = prefs.getBoolean(MULTI_USER_SUPPORT, true);
        List<String> profiles = new ArrayList<>();
        if (multiUser) {
            for (UserHandle user : profiles()) {
                profiles.add(user.toString());
            }
        }
        return new InstalledAppsScope(
                multiUser,
                ModulesStatus.getInstance().isRootAvailable(),
                !multiUser || Utils.isInteractAcrossUsersPermissionGranted(context),
                profiles,
                Locale.getDefault()
        );
    }

    @Override
    public InstalledAppsSnapshot load(Listener listener) {
        InstalledApplicationsManager.Builder builder = new InstalledApplicationsManager.Builder();
        if (listener != null) {
            builder.setOnAppAddListener(app ->
                    listener.onAppAdded(InstalledAppMapper.fromApplicationData(app))
            );
        }
        InstalledApplicationsManager manager = builder.build();
        return new InstalledAppsSnapshot(
                InstalledAppMapper.fromApplicationData(manager.getInstalledApps()),
                manager.isAppsListComplete()
        );
    }

    @Override
    public long elapsedRealtime() {
        return android.os.SystemClock.elapsedRealtime();
    }

    @Override
    public long getVersion() {
        return inventoryVersion.get();
    }

    @Override
    public void invalidate() {
        synchronized (InstalledAppsPolicy.appsListLock) {
            inventoryVersion.incrementAndGet();
        }
    }

    @Override
    public Object getCommitLock() {
        return InstalledAppsPolicy.appsListLock;
    }

    @Override
    public void onComplete(List<InstalledApp> apps, boolean scopeChanged, boolean updateRules) {
        InstalledAppsPolicy current = policy.get();
        if (current.reconcile(InstalledAppMapper.fromInstalledApp(apps), scopeChanged) && updateRules) {
            current.requestRulesUpdate();
        }
    }

    @Override
    public void onFailure(String operation, Exception error) {
        loge("InstalledAppsRepository " + operation, error);
    }
}
