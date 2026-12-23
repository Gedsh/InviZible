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

import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.UserHandle;
import android.os.UserManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

import pan.alexander.tordnscrypt.App;
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository;
import pan.alexander.tordnscrypt.modules.ModulesStatus;
import pan.alexander.tordnscrypt.settings.tor_apps.ApplicationData;
import pan.alexander.tordnscrypt.utils.apps.InstalledApplicationsManager;
import pan.alexander.tordnscrypt.utils.apps.InstalledAppsPolicy;
import pan.alexander.tordnscrypt.utils.Utils;

import static pan.alexander.tordnscrypt.proxy.ProxyFragmentKt.CLEARNET_APPS_FOR_PROXY;
import static pan.alexander.tordnscrypt.utils.logger.Logger.loge;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.ALL_THROUGH_TOR;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.CLEARNET_APPS;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.UNLOCK_APPS;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.USE_PROXY_NON_TOR;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.MULTI_USER_SUPPORT;

import androidx.preference.PreferenceManager;
import androidx.core.content.ContextCompat;
import javax.inject.Inject;
import javax.inject.Singleton;

public class Rule {
    public int uid;
    public String packageName;
    public String appName;
    public boolean apply = true;
    private static final AtomicLong inventoryVersion = new AtomicLong();
    private static boolean inventoryObserverRegistered;

    private static boolean isSystem(String packageName, Context context) {
        return VpnUtils.isSystem(packageName, context);
    }

    private static boolean hasInternet(String packageName, Context context) {
        return VpnUtils.hasInternet(packageName, context);
    }

    private static boolean isEnabled(PackageInfo info, Context context) {
        return VpnUtils.isEnabled(info, context);
    }

    private Rule(AppIdentity info) {
        this.uid = info.uid;
        this.packageName = info.packageName;
        this.appName = info.appName;
    }

    private static final class AppIdentity {
        final int uid;
        final String packageName;
        final String appName;
        final Set<String> names;
        final Set<String> packages;
        final boolean system;
        final boolean internet;
        final boolean disabled;
        final boolean archived;
        final int user;

        AppIdentity(ApplicationData app) {
            uid = app.getUid();
            packageName = app.getPack();
            appName = app.toString();
            names = Collections.unmodifiableSet(new TreeSet<>(app.getNames()));
            packages = Collections.unmodifiableSet(new TreeSet<>(app.getPackages()));
            system = app.getSystem();
            internet = app.getHasInternetPermission();
            disabled = app.getDisabled();
            archived = app.getArchived();
            user = app.getUser();
        }

        ApplicationData toApplicationData() {
            ApplicationData app = new ApplicationData(names.iterator().next(), packageName, uid,
                    null, system, internet, false, disabled, archived, user);
            app.getNames().addAll(names);
            app.getPackages().addAll(packages);
            return app;
        }

        @Override public boolean equals(Object other) {
            if (!(other instanceof AppIdentity app)) {
                return false;
            }
            return uid == app.uid && user == app.user && system == app.system
                    && internet == app.internet && disabled == app.disabled && archived == app.archived
                    && packageName.equals(app.packageName) && names.equals(app.names)
                    && packages.equals(app.packages);
        }

        @Override public int hashCode() {
            return Objects.hash(uid, packageName, names, packages, system, internet, disabled, archived, user);
        }
    }

    public static void invalidateInstalledApps() {
        synchronized (InstalledAppsPolicy.inventoryLock) {
            inventoryVersion.incrementAndGet();
        }
    }

    public static long getInstalledAppsVersion() {
        return inventoryVersion.get();
    }

    private static synchronized boolean observeInstalledApps(Context context) {
        if (inventoryObserverRegistered) {
            return true;
        }
        Context app = context.getApplicationContext();
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                invalidateInstalledApps();
            }
        };
        try {
            IntentFilter packages = new IntentFilter();
            packages.addAction(Intent.ACTION_PACKAGE_ADDED);
            packages.addAction(Intent.ACTION_PACKAGE_REMOVED);
            packages.addAction(Intent.ACTION_PACKAGE_REPLACED);
            packages.addAction(Intent.ACTION_PACKAGE_CHANGED);
            packages.addDataScheme("package");
            ContextCompat.registerReceiver(app, receiver, packages, ContextCompat.RECEIVER_EXPORTED);
            IntentFilter profiles = new IntentFilter();
            profiles.addAction(Intent.ACTION_MANAGED_PROFILE_ADDED);
            profiles.addAction(Intent.ACTION_MANAGED_PROFILE_REMOVED);
            profiles.addAction(Intent.ACTION_EXTERNAL_APPLICATIONS_AVAILABLE);
            profiles.addAction(Intent.ACTION_EXTERNAL_APPLICATIONS_UNAVAILABLE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                profiles.addAction(Intent.ACTION_MANAGED_PROFILE_AVAILABLE);
                profiles.addAction(Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE);
                profiles.addAction(Intent.ACTION_MANAGED_PROFILE_UNLOCKED);
                profiles.addAction(Intent.ACTION_USER_UNLOCKED);
            }
            ContextCompat.registerReceiver(app, receiver, profiles, ContextCompat.RECEIVER_EXPORTED);
            inventoryObserverRegistered = true;
            return true;
        } catch (Exception e) {
            try {
                app.unregisterReceiver(receiver);
            } catch (IllegalArgumentException ignored) {
                // Registration may have failed before either filter was installed.
            }
            loge("Rule.Inventory observeInstalledApps", e);
            return false;
        }
    }

    /** Shared metadata only; retains no Context, icons or routing decisions. */
    @Singleton
    public static final class Inventory {
        // Android partitions application UIDs into ranges of this size per user.
        private static final int UIDS_PER_USER = 100_000;
        private static final long MAX_AGE_MS = 24L * 60 * 60 * 1000;
        public static final class Scan {
            public final List<ApplicationData> apps;
            public final boolean complete;
            public final long revision;

            Scan(List<ApplicationData> apps, boolean complete) {
                this(apps, complete, -1);
            }

            private Scan(List<ApplicationData> apps, boolean complete, long revision) {
                this.apps = apps;
                this.complete = complete;
                this.revision = revision;
            }
        }

        interface Source {
            Scan load();

            default Scan load(InstalledApplicationsManager.OnAppAddListener listener) {
                return load();
            }

            default List<UserHandle> profiles(Context context) {
                UserManager users = (UserManager) context.getSystemService(Context.USER_SERVICE);
                return users == null ? Collections.emptyList() : users.getUserProfiles();
            }

            default long elapsedRealtime() {
                return android.os.SystemClock.elapsedRealtime();
            }

            default void onComplete(List<ApplicationData> apps, boolean scopeChanged, boolean updateRules) {
            }
        }

        private final Source source;
        private final Object stateLock = new Object();
        private final ReentrantLock scanLock = new ReentrantLock();
        private long sequence;
        private long revision;
        private Snapshot lastAttempt;
        private static final class Snapshot {
            final List<AppIdentity> apps;
            final boolean complete;
            boolean reconciled;
            final Scope scope;
            final long version;
            final long scannedAt;
            final long revision;

            Snapshot(List<AppIdentity> apps, boolean complete, Scope scope, long version,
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

        private static final class Scope {
            final boolean multiUser;
            final boolean rootAvailable;
            final boolean acrossUsersAllowed;
            final List<UserHandle> profiles;
            final Locale locale = Locale.getDefault();

            Scope(Context context, SharedPreferences prefs, Source source) {
                multiUser = prefs.getBoolean(MULTI_USER_SUPPORT, true);
                rootAvailable = ModulesStatus.getInstance().isRootAvailable();
                acrossUsersAllowed = !multiUser || Utils.isInteractAcrossUsersPermissionGranted(context);
                profiles = multiUser ? new ArrayList<>(source.profiles(context)) : Collections.emptyList();
            }

            @Override public boolean equals(Object other) {
                if (!(other instanceof Scope)) {
                    return false;
                }
                Scope scope = (Scope) other;
                return multiUser == scope.multiUser && rootAvailable == scope.rootAvailable
                        && acrossUsersAllowed == scope.acrossUsersAllowed
                        && profiles.equals(scope.profiles) && locale.equals(scope.locale);
            }

            @Override public int hashCode() {
                return Objects.hash(multiUser, rootAvailable, acrossUsersAllowed, profiles, locale);
            }
        }

        @Inject
        public Inventory() {
            this(new Source() {
                @Override public Scan load() {
                    return load(null);
                }

                @Override public Scan load(InstalledApplicationsManager.OnAppAddListener listener) {
                    InstalledApplicationsManager.Builder builder = new InstalledApplicationsManager.Builder();
                    if (listener != null) {
                        builder.setOnAppAddListener(listener);
                    }
                    InstalledApplicationsManager manager = builder.build();
                    return new Scan(manager.getInstalledApps(), manager.isInventoryComplete());
                }

                @Override public void onComplete(List<ApplicationData> apps, boolean scopeChanged, boolean updateRules) {
                    pan.alexander.tordnscrypt.utils.apps.InstalledAppsPolicy policy =
                            App.getInstance().getDaggerComponent().getInstalledAppsPolicy().get();
                    if (policy.reconcile(apps, scopeChanged) && updateRules) {
                        policy.requestRulesUpdate();
                    }
                }
            });
            observeInstalledApps(App.getInstance());
        }

        Inventory(Source source) {
            this.source = source;
        }

        public List<Rule> getRules(Context context) {
            try {
                return getRules(context, PreferenceManager.getDefaultSharedPreferences(context),
                        App.getInstance().getDaggerComponent().getPreferenceRepository().get());
            } catch (Exception e) {
                loge("Rule.Inventory getRules", e);
                return Collections.emptyList();
            }
        }

        List<Rule> getRules(Context context, SharedPreferences prefs,
                                         PreferenceRepository preferences) {
            Snapshot current = readSnapshot(context, prefs, null, false, false);
            return buildRules(prefs, preferences, current == null ? Collections.emptyList() : current.apps);
        }

        public Scan getApplications(Context context, InstalledApplicationsManager.OnAppAddListener listener) {
            return getApplications(context, PreferenceManager.getDefaultSharedPreferences(context), listener);
        }

        Scan getApplications(Context context, SharedPreferences prefs,
                                         InstalledApplicationsManager.OnAppAddListener listener) {
            return toScan(readSnapshot(context, prefs, listener, false, true));
        }

        public Scan getApplicationsForRules(Context context) {
            return toScan(readSnapshot(context, PreferenceManager.getDefaultSharedPreferences(context),
                    null, false, false));
        }

        public Scan getCachedApplications(Context context) {
            try {
                Scope scope = new Scope(context, PreferenceManager.getDefaultSharedPreferences(context), source);
                synchronized (stateLock) {
                    return snapshot != null && scope.equals(snapshot.scope) ? toScan(snapshot) : null;
                }
            } catch (Exception e) {
                loge("Rule.Inventory getCachedApplications", e);
                return null;
            }
        }

        public Scan refreshApplications(Context context, InstalledApplicationsManager.OnAppAddListener listener) {
            return toScan(readSnapshot(context, PreferenceManager.getDefaultSharedPreferences(context), listener, true, true));
        }

        private Scan toScan(Snapshot current) {
            if (current == null) {
                return new Scan(Collections.emptyList(), false);
            }
            List<ApplicationData> result = new ArrayList<>(current.apps.size());
            for (AppIdentity app : current.apps) {
                result.add(app.toApplicationData());
            }
            return new Scan(result, current.complete, current.revision);
        }

        private Snapshot readSnapshot(Context context, SharedPreferences prefs,
                                      InstalledApplicationsManager.OnAppAddListener listener,
                                      boolean refresh, boolean updateRules) {
            try {
                long requestedSequence;
                synchronized (stateLock) {
                    requestedSequence = sequence;
                }
                Scope scope = new Scope(context, prefs, source);
                synchronized (stateLock) {
                    if (!refresh && isFresh(snapshot, scope)) {
                        return snapshot;
                    }
                }
                scanLock.lockInterruptibly();
                try {
                    scope = new Scope(context, prefs, source);
                    synchronized (stateLock) {
                        if (sequence != requestedSequence && lastAttempt != null
                                && scope.equals(lastAttempt.scope)
                                && lastAttempt.version == inventoryVersion.get()
                                && (!lastAttempt.complete || lastAttempt.reconciled)) {
                            return lastAttempt;
                        }
                        if (!refresh && isFresh(snapshot, scope)) {
                            return snapshot;
                        }
                    }
                    long currentVersion = inventoryVersion.get();
                    Scan scan;
                    try {
                        scan = source.load(listener);
                    } catch (Exception e) {
                        loge("Rule.Inventory scan", e);
                        scan = new Scan(Collections.emptyList(), false);
                    }
                    List<ApplicationData> installed = scan.apps;
                    List<AppIdentity> fresh = new ArrayList<>(installed.size());
                    for (ApplicationData app : installed) {
                        fresh.add(new AppIdentity(app));
                    }
                    Collections.sort(fresh, (first, second) -> Integer.compare(first.uid, second.uid));
                    Scope finalScope = new Scope(context, prefs, source);
                    synchronized (InstalledAppsPolicy.inventoryLock) {
                        boolean complete = scan.complete && !fresh.isEmpty()
                                && currentVersion == inventoryVersion.get() && scope.equals(finalScope);
                        Snapshot loaded;
                        boolean scopeChanged;
                        synchronized (stateLock) {
                            scopeChanged = snapshot != null && !scope.equals(snapshot.scope);
                            boolean changed = snapshot == null || scopeChanged || !snapshot.apps.equals(fresh);
                            loaded = new Snapshot(fresh, complete, scope, currentVersion,
                                    source.elapsedRealtime(), complete && changed ? ++revision : revision);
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
                                invalidateInstalledApps();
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
                loge("Rule.Inventory readSnapshot", e);
                return null;
            }
        }

        private boolean isFresh(Snapshot current, Scope scope) {
            return current != null && current.reconciled && scope.equals(current.scope)
                    && current.version == inventoryVersion.get()
                    && source.elapsedRealtime() - current.scannedAt < MAX_AGE_MS;
        }
    }

    private static List<Rule> buildRules(SharedPreferences prefs, PreferenceRepository preferences,
                                         List<AppIdentity> installedApps) {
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

        for (AppIdentity info : installedApps) {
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
