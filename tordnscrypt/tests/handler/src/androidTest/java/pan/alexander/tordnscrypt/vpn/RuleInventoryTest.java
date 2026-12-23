package pan.alexander.tordnscrypt.vpn;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;
import static pan.alexander.tordnscrypt.proxy.ProxyFragmentKt.CLEARNET_APPS_FOR_PROXY;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.*;

import android.content.ComponentName;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Parcel;
import android.os.Build;
import android.os.UserHandle;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.core.content.ContextCompat;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository;
import pan.alexander.tordnscrypt.modules.ModulesReceiver;
import pan.alexander.tordnscrypt.modules.ModulesStatus;
import pan.alexander.tordnscrypt.settings.tor_apps.ApplicationData;
import pan.alexander.tordnscrypt.utils.apps.InstalledApplicationsManager;
import pan.alexander.tordnscrypt.utils.apps.InstalledAppsPolicy;
import pan.alexander.tordnscrypt.utils.enums.ModuleState;
import pan.alexander.tordnscrypt.utils.enums.OperationMode;

/** Exercises the production inventory cache and routing decisions without starting services. */
@RunWith(AndroidJUnit4.class)
public final class RuleInventoryTest {
    private static ApplicationData app(String name, String pack, int uid) {
        return new ApplicationData(name, pack, uid, null, false, true, false, false, false, 0);
    }

    private static final class Fixture implements AutoCloseable {
        final Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        final SharedPreferences prefs = target.getSharedPreferences("rule-inventory-regression", 0);
        final Map<String, HashSet<String>> sets = new HashMap<>();
        final List<Intent> commands = new ArrayList<>();
        volatile int acrossUsersPermission = PackageManager.PERMISSION_DENIED;
        int ownUid = android.os.Process.myUid();
        final Context context = new ContextWrapper(target) {
            @Override public android.content.pm.ApplicationInfo getApplicationInfo() {
                android.content.pm.ApplicationInfo info =
                        new android.content.pm.ApplicationInfo(super.getApplicationInfo());
                info.uid = ownUid;
                return info;
            }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return prefs; }
            @Override public int checkPermission(String permission, int pid, int uid) {
                if (permission.equals("android.permission.INTERACT_ACROSS_USERS"))
                    return acrossUsersPermission;
                return super.checkPermission(permission, pid, uid);
            }
            @Override public ComponentName startService(Intent intent) {
                commands.add(new Intent(intent));
                return intent.getComponent();
            }
        };
        final PreferenceRepository repository = (PreferenceRepository) Proxy.newProxyInstance(
                PreferenceRepository.class.getClassLoader(), new Class[]{PreferenceRepository.class},
                (object, method, args) -> {
                    if (method.getName().equals("getStringSetPreference")) {
                        Set<String> saved = sets.get((String) args[0]);
                        return saved == null ? new HashSet<>() : new HashSet<>(saved);
                    }
                    if (method.getName().equals("getBoolPreference")) {
                        return false;
                    }
                    if (method.getName().equals("setStringSetPreference")) {
                        @SuppressWarnings("unchecked") Set<String> saved = (Set<String>) args[1];
                        sets.put((String) args[0], new HashSet<>(saved));
                        return null;
                    }
                    throw new AssertionError("Unexpected preference access: " + method.getName());
                });
        final AtomicInteger loads = new AtomicInteger();
        long now = 100;
        final AtomicInteger completions = new AtomicInteger();
        final List<Boolean> ruleUpdates = new ArrayList<>();
        volatile List<ApplicationData> installed = Arrays.asList(
                app("First", "example.first", 10001), app("Second", "example.second", 10002));
        volatile boolean fail;
        boolean complete = true;
        volatile Runnable duringLoad;
        volatile Runnable duringProfiles;
        volatile Runnable duringReconcile;
        List<UserHandle> profiles = Collections.singletonList(android.os.Process.myUserHandle());
        final Rule.Inventory inventory = new Rule.Inventory(new Rule.Inventory.Source() {
            @Override public Rule.Inventory.Scan load() {
                loads.incrementAndGet();
                Runnable action = duringLoad;
                if (action != null) action.run();
                if (fail) throw new IllegalStateException("Injected inventory failure");
                return new Rule.Inventory.Scan(installed, complete);
            }
            @Override public List<UserHandle> profiles(Context context) {
                if (duringProfiles != null) {
                    duringProfiles.run();
                }
                return profiles;
            }
            @Override public long elapsedRealtime() { return now; }
            @Override public void onComplete(List<ApplicationData> apps, boolean scopeChanged, boolean updateRules) {
                if (duringReconcile != null) {
                    duringReconcile.run();
                }
                completions.incrementAndGet();
                ruleUpdates.add(updateRules);
            }
        });

        Fixture() {
            assertTrue(prefs.edit().clear().putBoolean(MULTI_USER_SUPPORT, false)
                    .putBoolean(VPN_SERVICE_ENABLED, true).commit());
        }

        List<Rule> rules() { return inventory.getRules(context, prefs, repository); }
        void set(String name, String... uids) { sets.put(name, new HashSet<>(Arrays.asList(uids))); }

        @Override public void close() {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertTrue(prefs.edit().clear().commit());
        }
    }

    @Test public void backgroundCacheExpiresAfterOneDayWithoutATimer() {
        try (Fixture f = new Fixture()) {
            f.rules();
            f.now += 24L * 60 * 60 * 1000 - 1;
            f.rules();
            assertEquals(1, f.loads.get());
            f.now++;
            f.rules();
            assertEquals(2, f.loads.get());
            assertEquals(Arrays.asList(false, false), f.ruleUpdates);
        }
    }

    @Test public void foregroundRefreshRetainsRevisionUntilMetadataChangesAndRenewsExpiry() {
        try (Fixture f = new Fixture()) {
            Rule.Inventory.Scan first = f.inventory.getApplications(f.context, f.prefs, null);
            f.now += 23L * 60 * 60 * 1000;
            Rule.Inventory.Scan same = f.inventory.refreshApplications(f.context, null);
            assertTrue(same.complete);
            assertEquals(first.revision, same.revision);
            f.now += 2L * 60 * 60 * 1000;
            f.rules();
            assertEquals(2, f.loads.get());
            f.installed = Arrays.asList(app("Renamed", "example.first", 10001), f.installed.get(1));
            Rule.Inventory.Scan renamed = f.inventory.refreshApplications(f.context, null);
            assertTrue(renamed.revision > first.revision);
            assertEquals(3, f.loads.get());
            assertEquals(Arrays.asList(true, true, true), f.ruleUpdates);
        }
    }

    @Test public void failedAndIncompleteForegroundRefreshKeepTheCompleteDisplayCache() {
        try (Fixture f = new Fixture()) {
            Rule.Inventory.Scan first = f.inventory.getApplications(f.context, f.prefs, null);
            f.now += 24L * 60 * 60 * 1000;
            f.fail = true;
            assertFalse(f.inventory.refreshApplications(f.context, null).complete);
            Rule.Inventory.Scan cached = f.inventory.getCachedApplications(f.context);
            assertNotNull(cached);
            assertEquals(first.revision, cached.revision);
            assertEquals(2, cached.apps.size());
            f.fail = false;
            f.complete = false;
            f.installed = Collections.singletonList(f.installed.get(0));
            assertFalse(f.inventory.refreshApplications(f.context, null).complete);
            assertEquals(2, f.inventory.getCachedApplications(f.context).apps.size());
            assertEquals(1, f.completions.get());
            f.rules();
            assertEquals(4, f.loads.get());
        }
    }

    @Test public void cachedForegroundReadDoesNotWaitForAnOngoingScan() throws Exception {
        try (Fixture f = new Fixture()) {
            f.rules();
            CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
            f.duringLoad = () -> {
                entered.countDown();
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
            };
            java.util.concurrent.ExecutorService workers = java.util.concurrent.Executors.newFixedThreadPool(2);
            try {
                java.util.concurrent.Future<Rule.Inventory.Scan> refresh = workers.submit(
                        () -> f.inventory.refreshApplications(f.context, null));
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                java.util.concurrent.Future<Rule.Inventory.Scan> cached = workers.submit(
                        () -> f.inventory.getCachedApplications(f.context));
                assertEquals(2, cached.get(1, TimeUnit.SECONDS).apps.size());
                release.countDown();
                assertTrue(refresh.get(5, TimeUnit.SECONDS).complete);
            } finally {
                release.countDown();
                workers.shutdownNow();
                assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
            }
        }
    }

    @Test public void ruleReadersWaitForPolicyButCachedDisplayReadsDoNot() throws Exception {
        try (Fixture f = new Fixture()) {
            f.rules();
            CountDownLatch reconciling = new CountDownLatch(1), release = new CountDownLatch(1);
            f.duringReconcile = () -> {
                reconciling.countDown();
                await(release);
            };
            java.util.concurrent.ExecutorService workers = java.util.concurrent.Executors.newFixedThreadPool(2);
            try {
                java.util.concurrent.Future<Rule.Inventory.Scan> refresh = workers.submit(
                        () -> f.inventory.refreshApplications(f.context, null));
                assertTrue(reconciling.await(5, TimeUnit.SECONDS));
                assertNotNull(f.inventory.getCachedApplications(f.context));
                java.util.concurrent.Future<List<Rule>> rules = workers.submit(f::rules);
                try {
                    rules.get(100, TimeUnit.MILLISECONDS);
                    fail("Rules must not use new owners before their policy is reconciled");
                } catch (java.util.concurrent.TimeoutException expected) {
                    // The scan lock keeps policy and rule construction in order.
                }
                release.countDown();
                assertTrue(refresh.get(5, TimeUnit.SECONDS).complete);
                assertEquals(2, rules.get(5, TimeUnit.SECONDS).size());
                assertEquals(2, f.loads.get());
            } finally {
                release.countDown();
                workers.shutdownNow();
                assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
            }
        }
    }

    @Test public void overlappingForegroundRefreshesShareTheCompletedScan() throws Exception {
        try (Fixture f = new Fixture()) {
            assertTrue(f.prefs.edit().putBoolean(MULTI_USER_SUPPORT, true).commit());
            CountDownLatch scanning = new CountDownLatch(1), releaseScan = new CountDownLatch(1);
            CountDownLatch secondEntered = new CountDownLatch(1), releaseSecond = new CountDownLatch(1);
            f.duringLoad = () -> {
                scanning.countDown();
                await(releaseScan);
            };
            f.duringProfiles = () -> {
                if (Thread.currentThread().getName().equals("inventory-second-refresh")) {
                    secondEntered.countDown();
                    await(releaseSecond);
                }
            };
            java.util.concurrent.ExecutorService first = java.util.concurrent.Executors.newSingleThreadExecutor();
            java.util.concurrent.ExecutorService second = java.util.concurrent.Executors.newSingleThreadExecutor(
                    task -> new Thread(task, "inventory-second-refresh"));
            try {
                java.util.concurrent.Future<Rule.Inventory.Scan> one = first.submit(
                        () -> f.inventory.refreshApplications(f.context, null));
                assertTrue(scanning.await(5, TimeUnit.SECONDS));
                java.util.concurrent.Future<Rule.Inventory.Scan> two = second.submit(
                        () -> f.inventory.refreshApplications(f.context, null));
                assertTrue(secondEntered.await(5, TimeUnit.SECONDS));
                releaseScan.countDown();
                assertTrue(one.get(5, TimeUnit.SECONDS).complete);
                releaseSecond.countDown();
                assertTrue(two.get(5, TimeUnit.SECONDS).complete);
                assertEquals(1, f.loads.get());
            } finally {
                releaseScan.countDown();
                releaseSecond.countDown();
                first.shutdownNow();
                second.shutdownNow();
                assertTrue(first.awaitTermination(5, TimeUnit.SECONDS));
                assertTrue(second.awaitTermination(5, TimeUnit.SECONDS));
            }
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    @Test public void invalidationDuringFinalScopeValidationCannotCommitTheScan() {
        try (Fixture f = new Fixture()) {
            assertTrue(f.prefs.edit().putBoolean(MULTI_USER_SUPPORT, true).commit());
            f.rules();
            AtomicInteger scopes = new AtomicInteger();
            f.duringProfiles = () -> {
                if (scopes.incrementAndGet() == 3) {
                    Rule.invalidateInstalledApps();
                }
            };
            f.installed = Collections.singletonList(f.installed.get(0));
            Rule.Inventory.Scan scan = f.inventory.refreshApplications(f.context, null);
            assertFalse(scan.complete);
            assertEquals(1, f.completions.get());
            assertEquals(2, f.inventory.getCachedApplications(f.context).apps.size());
        }
    }

    @Test public void packagePolicyUpdateDuringFinalValidationRejectsTheOlderScan() {
        try (Fixture f = new Fixture()) {
            assertTrue(f.prefs.edit().putBoolean(MULTI_USER_SUPPORT, true).commit());
            InstalledAppsPolicy policy = new InstalledAppsPolicy(f.context, f.repository, f.prefs);
            policy.reconcile(f.installed, false);
            f.rules();
            f.duringReconcile = () -> policy.reconcile(f.installed, false);
            AtomicInteger scopes = new AtomicInteger();
            f.duringProfiles = () -> {
                if (scopes.incrementAndGet() == 3) {
                    assertTrue(policy.packageAdded(app("Added", "example.added", 10003)));
                    policy.setAllowed(10003, true);
                }
            };
            assertFalse(f.inventory.refreshApplications(f.context, null).complete);
            assertEquals(1, f.completions.get());
            assertTrue(f.sets.get(pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.APPS_ALLOW_WIFI_PREF)
                    .contains("10003"));
        }
    }

    @Test public void packagePolicyUpdatesCannotOvertakeTheScanCommit() throws Exception {
        try (Fixture f = new Fixture()) {
            InstalledAppsPolicy policy = new InstalledAppsPolicy(f.context, f.repository, f.prefs);
            policy.reconcile(f.installed, false);
            f.rules();
            CountDownLatch committing = new CountDownLatch(1), release = new CountDownLatch(1);
            f.duringReconcile = () -> {
                committing.countDown();
                await(release);
                policy.reconcile(f.installed, false);
            };
            java.util.concurrent.ExecutorService workers = java.util.concurrent.Executors.newFixedThreadPool(2);
            try {
                java.util.concurrent.Future<Rule.Inventory.Scan> scan = workers.submit(
                        () -> f.inventory.refreshApplications(f.context, null));
                assertTrue(committing.await(5, TimeUnit.SECONDS));
                java.util.concurrent.Future<Boolean> event = workers.submit(
                        () -> policy.packageAdded(app("Added", "example.added", 10003)));
                try {
                    event.get(100, TimeUnit.MILLISECONDS);
                    fail("Package policy must not overtake an in-progress scan commit");
                } catch (java.util.concurrent.TimeoutException expected) {
                    // The event must follow the complete scan, without losing its new owner.
                }
                release.countDown();
                assertTrue(scan.get(5, TimeUnit.SECONDS).complete);
                assertTrue(event.get(5, TimeUnit.SECONDS));
                assertFalse(policy.packageAdded(app("Added", "example.added", 10003)));
            } finally {
                release.countDown();
                workers.shutdownNow();
                assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
            }
        }
    }

    @Test public void scopeChangeHidesTheCachedForegroundSnapshot() {
        try (Fixture f = new Fixture()) {
            f.rules();
            assertNotNull(f.inventory.getCachedApplications(f.context));
            assertTrue(f.prefs.edit().putBoolean(MULTI_USER_SUPPORT, true).commit());
            assertNull(f.inventory.getCachedApplications(f.context));
        }
    }

    @Test public void invalidatedScanDoesNotPublishOrReconcileItsIncompleteMembership() {
        try (Fixture f = new Fixture()) {
            f.rules();
            f.duringLoad = Rule::invalidateInstalledApps;
            f.installed = Collections.singletonList(f.installed.get(0));
            assertFalse(f.inventory.refreshApplications(f.context, null).complete);
            assertEquals(1, f.completions.get());
            assertEquals(2, f.inventory.getCachedApplications(f.context).apps.size());
        }
    }

    @Test public void reloadsReuseIdentityButReadCurrentTorAndProxyPreferences() {
        try (Fixture f = new Fixture()) {
            assertTrue(f.rules().get(0).apply);
            f.set(CLEARNET_APPS, "10001");
            List<Rule> rules = f.rules();
            assertFalse(rules.get(0).apply);
            assertTrue(rules.get(1).apply);
            assertTrue(f.prefs.edit().putBoolean(ALL_THROUGH_TOR, false).commit());
            f.set(UNLOCK_APPS, "10002");
            rules = f.rules();
            assertFalse(rules.get(0).apply);
            assertTrue(rules.get(1).apply);
            assertTrue(f.prefs.edit().putBoolean(USE_PROXY_NON_TOR, true).commit());
            f.set(CLEARNET_APPS_FOR_PROXY, "10002");
            assertFalse(f.rules().get(1).apply);
            assertTrue(f.prefs.edit().putBoolean(USE_PROXY_NON_TOR, false).commit());
            assertTrue(f.rules().get(1).apply);
            assertEquals(1, f.loads.get());
        }
    }

    @Test public void returnedRulesCannotMutateCachedIdentities() {
        try (Fixture f = new Fixture()) {
            List<Rule> rules = f.rules();
            rules.get(0).uid = -1;
            rules.get(0).packageName = "changed";
            rules.get(0).appName = "changed";
            rules.get(0).apply = false;
            rules.clear();
            f.installed.get(0).addName("Not yet refreshed");
            Rule original = f.rules().get(0);
            assertEquals(10001, original.uid);
            assertEquals("example.first", original.packageName);
            assertEquals("First", original.appName);
            assertTrue(original.apply);
            assertEquals(1, f.loads.get());
        }
    }

    @Test public void screensReuseVpnMetadataWithoutSharingMutableStateOrIcons() {
        try (Fixture f = new Fixture()) {
            ApplicationData app = new ApplicationData("First", "example.first", 10001,
                    new android.graphics.drawable.ColorDrawable(android.graphics.Color.RED),
                    true, true, true, true, false, 0);
            app.addName("Shared UID sibling");
            f.installed = Collections.singletonList(app);
            assertEquals("First, Shared UID sibling", f.rules().get(0).appName);
            Rule.Inventory.Scan screen = f.inventory.getApplications(f.context, f.prefs, null);
            assertTrue(screen.complete);
            ApplicationData row = screen.apps.get(0);
            assertEquals(10001, row.getUid());
            assertEquals("example.first", row.getPack());
            assertEquals(new HashSet<>(Arrays.asList("First", "Shared UID sibling")), row.getNames());
            assertTrue(row.getSystem() && row.getHasInternetPermission() && row.getDisabled());
            assertFalse(row.getArchived() || row.getActive());
            assertNull(row.getIcon());
            row.setActive(true);
            row.addName("UI edit");
            screen.apps.clear();
            app.addName("Changed source");
            Rule.Inventory.Scan next = f.inventory.getApplications(f.context, f.prefs, null);
            assertFalse(next.apps.get(0).getActive());
            assertEquals("First, Shared UID sibling", next.apps.get(0).toString());
            assertEquals("First, Shared UID sibling", f.rules().get(0).appName);
            assertEquals(1, f.loads.get());
        }
    }

    @Test public void vpnReusesScreenMetadataAndStillReadsCurrentRoutingPreferences() {
        try (Fixture f = new Fixture()) {
            assertEquals(2, f.inventory.getApplications(f.context, f.prefs, null).apps.size());
            f.set(CLEARNET_APPS, "10001");
            assertFalse(f.rules().get(0).apply);
            assertEquals(1, f.loads.get());
        }
    }

    @Test public void incompleteScreenInventoryIsNotCached() {
        try (Fixture f = new Fixture()) {
            f.complete = false;
            assertFalse(f.inventory.getApplications(f.context, f.prefs, null).complete);
            f.complete = true;
            assertTrue(f.inventory.getApplications(f.context, f.prefs, null).complete);
            f.rules();
            assertEquals(2, f.loads.get());
        }
    }

    @Test public void torAndProxyScreensReceiveTheSameInjectedInventory() {
        pan.alexander.tordnscrypt.settings.tor_apps.UnlockTorAppsFragment tor =
                new pan.alexander.tordnscrypt.settings.tor_apps.UnlockTorAppsFragment();
        pan.alexander.tordnscrypt.settings.tor_apps.UnlockTorAppsFragment proxy =
                new pan.alexander.tordnscrypt.settings.tor_apps.UnlockTorAppsFragment();
        pan.alexander.tordnscrypt.App.getInstance().getDaggerComponent().inject(tor);
        pan.alexander.tordnscrypt.App.getInstance().getDaggerComponent().inject(proxy);
        assertSame(tor.appInventory, proxy.appInventory);
    }

    @Test public void simultaneousScreenAndVpnReadsShareOneScan() throws Exception {
        try (Fixture f = new Fixture()) {
            CountDownLatch scanning = new CountDownLatch(1), release = new CountDownLatch(1);
            java.util.concurrent.ExecutorService workers = java.util.concurrent.Executors.newFixedThreadPool(2);
            f.duringLoad = () -> {
                scanning.countDown();
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
            };
            try {
                java.util.concurrent.Future<Integer> screen = workers.submit(() ->
                        f.inventory.getApplications(f.context, f.prefs, null).apps.size());
                assertTrue(scanning.await(5, TimeUnit.SECONDS));
                java.util.concurrent.Future<Integer> vpn = workers.submit(() -> f.rules().size());
                release.countDown();
                assertEquals(2, screen.get(5, TimeUnit.SECONDS).intValue());
                assertEquals(2, vpn.get(5, TimeUnit.SECONDS).intValue());
                assertEquals(1, f.loads.get());
            } finally {
                release.countDown();
                workers.shutdownNow();
                assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
            }
        }
    }

    @Test public void applicationObserverInvalidatesWithoutAModuleServiceReceiver() {
        try (Fixture f = new Fixture()) {
            new Rule.Inventory(); // Register the production process-lifetime observer.
            PackageManager packages = f.target.getPackageManager();
            ComponentName component = new ComponentName(f.target,
                    pan.alexander.tordnscrypt.settings.SettingsActivity.class);
            int original = packages.getComponentEnabledSetting(component);
            int changed = original == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
            f.rules();
            long version = Rule.getInstalledAppsVersion();
            String changedPackage = InstrumentationRegistry.getArguments()
                    .getString("inventoryChangedPackage", f.target.getPackageName());
            boolean externalInstall = !changedPackage.equals(f.target.getPackageName());
            CountDownLatch delivered = new CountDownLatch(1);
            BroadcastReceiver probe = new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (intent.getData() != null
                            && changedPackage.equals(intent.getData().getSchemeSpecificPart())) {
                        delivered.countDown();
                    }
                }
            };
            IntentFilter filter = new IntentFilter(externalInstall
                    ? Intent.ACTION_PACKAGE_ADDED : Intent.ACTION_PACKAGE_CHANGED);
            filter.addDataScheme("package");
            ContextCompat.registerReceiver(f.target, probe, filter, ContextCompat.RECEIVER_EXPORTED);
            try {
                if (!externalInstall) {
                    packages.setComponentEnabledSetting(component, changed, PackageManager.DONT_KILL_APP);
                }
                long deadline = android.os.SystemClock.uptimeMillis() + (externalInstall ? 30000 : 15000);
                while ((Rule.getInstalledAppsVersion() == version || delivered.getCount() != 0)
                        && android.os.SystemClock.uptimeMillis() < deadline) {
                    android.os.SystemClock.sleep(10);
                }
                if (externalInstall) {
                    assertEquals("The platform must deliver the install broadcast", 0, delivered.getCount());
                } else {
                    assumeTrue("Device did not deliver the component-change broadcast to the independent receiver",
                            delivered.getCount() == 0);
                }
                assertNotEquals("The registered package observer must invalidate the inventory",
                        version, Rule.getInstalledAppsVersion());
                f.rules();
                assertEquals(2, f.loads.get());
                assertTrue(f.commands.isEmpty());
            } finally {
                f.target.unregisterReceiver(probe);
                if (!externalInstall) {
                    packages.setComponentEnabledSetting(component, original, PackageManager.DONT_KILL_APP);
                }
            }
        }
    }

    @Test public void invalidationRefreshesOnNextRead() {
        try (Fixture f = new Fixture()) {
            assertEquals(2, f.rules().size());
            f.installed = Collections.singletonList(app("New", "example.new", 10003));
            Rule.invalidateInstalledApps();
            assertEquals(1, f.loads.get());
            List<Rule> fresh = f.rules();
            assertEquals(1, fresh.size());
            assertEquals(10003, fresh.get(0).uid);
            assertEquals("New", fresh.get(0).appName);
            assertEquals(2, f.loads.get());
            f.rules();
            assertEquals(2, f.loads.get());
        }
    }

    @Test public void failedAndEmptyScansAreRetried() {
        try (Fixture f = new Fixture()) {
            f.installed = Collections.emptyList();
            assertTrue(f.rules().isEmpty());
            f.fail = true;
            assertTrue(f.rules().isEmpty());
            f.fail = false;
            f.installed = Collections.singletonList(app("Recovered", "example.recovered", 10004));
            assertEquals(10004, f.rules().get(0).uid);
            f.rules();
            assertEquals(3, f.loads.get());
        }
    }

    @Test public void invalidationDuringScanDoesNotMarkTheCacheFresh() throws Exception {
        try (Fixture f = new Fixture()) {
            CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
            AtomicReference<Throwable> failure = new AtomicReference<>();
            f.duringLoad = () -> {
                entered.countDown();
                try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new AssertionError(e); }
            };
            Thread worker = new Thread(() -> {
                try { assertEquals(2, f.rules().size()); }
                catch (Throwable e) { failure.set(e); }
            }, "inventory-regression");
            worker.start();
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                Rule.invalidateInstalledApps();
            } finally {
                release.countDown();
                worker.join(6000);
            }
            assertFalse(worker.isAlive());
            if (failure.get() != null) throw new AssertionError(failure.get());
            f.duringLoad = null;
            f.installed = Collections.singletonList(app("Updated", "example.updated", 10005));
            assertEquals(10005, f.rules().get(0).uid);
            f.rules();
            assertEquals(2, f.loads.get());
        }
    }

    @Test public void failedRefreshDoesNotReturnStaleIdentitiesOrSuppressRetry() {
        try (Fixture f = new Fixture()) {
            assertEquals(10001, f.rules().get(0).uid);
            Rule.invalidateInstalledApps();
            f.fail = true;
            assertTrue(f.rules().isEmpty());
            f.fail = false;
            f.installed = Collections.emptyList();
            assertTrue(f.rules().isEmpty());
            f.installed = Collections.singletonList(app("Recovered", "example.recovered", 10006));
            assertEquals(10006, f.rules().get(0).uid);
            f.rules();
            assertEquals(4, f.loads.get());
        }
    }

    @Test public void preferenceAccessFailureDoesNotLoadOrInvalidateInventory() {
        try (Fixture f = new Fixture()) {
            Context unavailable = new ContextWrapper(f.context) {
                @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                    throw new IllegalStateException("Injected preference access failure");
                }
            };
            assertTrue(f.inventory.getRules(unavailable).isEmpty());
            assertEquals(0, f.loads.get());
            assertEquals(2, f.rules().size());
            assertEquals(1, f.loads.get());
            assertTrue(f.inventory.getRules(unavailable).isEmpty());
            f.rules();
            assertEquals(1, f.loads.get());
        }
    }

    @Test public void scopeAndLocaleChangesRefreshInventory() throws Exception {
        ModulesStatus modules = ModulesStatus.getInstance();
        Field root = ModulesStatus.class.getDeclaredField("rootAvailable");
        root.setAccessible(true);
        boolean savedRoot = modules.isRootAvailable();
        Locale savedLocale = Locale.getDefault();
        try (Fixture f = new Fixture()) {
            f.rules();
            assertTrue(f.prefs.edit().putBoolean(MULTI_USER_SUPPORT, true).commit());
            f.rules();
            assertEquals(2, f.loads.get());
            root.setBoolean(modules, !savedRoot);
            f.rules();
            assertEquals(3, f.loads.get());
            Locale.setDefault(savedLocale.equals(Locale.FRENCH) ? Locale.ENGLISH : Locale.FRENCH);
            f.rules();
            f.rules();
            assertEquals(4, f.loads.get());
        } finally {
            root.setBoolean(modules, savedRoot);
            Locale.setDefault(savedLocale);
        }
    }

    @Test public void eachInventoryStartsFresh() {
        try (Fixture first = new Fixture(); Fixture second = new Fixture()) {
            first.rules(); second.rules(); first.rules(); second.rules();
            assertEquals(1, first.loads.get());
            assertEquals(1, second.loads.get());
        }
    }

    @Test public void crossProfilePermissionChangesRefreshInventory() {
        try (Fixture f = new Fixture()) {
            assertTrue(f.prefs.edit().putBoolean(MULTI_USER_SUPPORT, true).commit());
            f.rules(); f.rules();
            assertEquals(1, f.loads.get());
            f.acrossUsersPermission = PackageManager.PERMISSION_GRANTED;
            f.rules(); f.rules();
            assertEquals(2, f.loads.get());
            f.acrossUsersPermission = PackageManager.PERMISSION_DENIED;
            f.rules();
            assertEquals(3, f.loads.get());
        }
    }

    private static UserHandle profile(int id) {
        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeInt(id);
            parcel.setDataPosition(0);
            return UserHandle.CREATOR.createFromParcel(parcel);
        } finally {
            parcel.recycle();
        }
    }

    @Test public void multipleProfilesWithOnlyLocalAppsReuseInventoryWithoutPermission() {
        try (Fixture f = new Fixture()) {
            assertTrue(f.prefs.edit().putBoolean(MULTI_USER_SUPPORT, true).commit());
            f.profiles = Arrays.asList(profile(0), profile(100));
            f.rules(); f.rules();
            assertEquals(1, f.loads.get());
            f.installed = Collections.singletonList(app("New local app", "example.new", 10003));
            Rule.invalidateInstalledApps();
            assertEquals(10003, f.rules().get(0).uid);
            f.rules();
            assertEquals(2, f.loads.get());
        }
    }

    @Test public void workProfileLocalInventoryIgnoresSyntheticSystemIdentities() {
        try (Fixture f = new Fixture()) {
            f.ownUid = 10010001;
            assertTrue(f.prefs.edit().putBoolean(MULTI_USER_SUPPORT, true).commit());
            f.profiles = Arrays.asList(profile(0), profile(100));
            f.installed = Arrays.asList(app("Kernel", "uid -1", -1),
                    app("Root", "root", 0), app("Media", "media", 1013),
                    app("Work app", "example.work", 10010002));
            assertEquals(4, f.rules().size());
            f.rules();
            assertEquals(1, f.loads.get());
            // A package event reveals cross-profile entries even without a granted permission.
            f.installed = Arrays.asList(f.installed.get(3), app("Main app", "example.main", 10002));
            Rule.invalidateInstalledApps();
            f.rules(); f.rules();
            assertEquals(2, f.loads.get());
        }
    }

    @Test public void authorizedLocalInventoryIsCachedUntilInvalidated() {
        try (Fixture f = new Fixture()) {
            assertTrue(f.prefs.edit().putBoolean(MULTI_USER_SUPPORT, true).commit());
            f.profiles = Arrays.asList(profile(0), profile(100));
            f.acrossUsersPermission = PackageManager.PERMISSION_GRANTED;
            f.rules(); f.rules();
            assertEquals(1, f.loads.get());
            f.installed = Collections.singletonList(app("Work app", "example.work", 10010002));
            // A local-only snapshot remains cached until a normal invalidation or scope change.
            assertEquals(10001, f.rules().get(0).uid);
            assertEquals(1, f.loads.get());
            Rule.invalidateInstalledApps();
            assertEquals(10010002, f.rules().get(0).uid);
            f.rules();
            assertEquals(2, f.loads.get());
            f.installed = Collections.singletonList(app("Local app", "example.local", 10001));
            Rule.invalidateInstalledApps();
            f.rules(); f.rules();
            assertEquals(3, f.loads.get());
        }
    }

    @Test public void incompleteDiscoveryIsReturnedButNeverCached() {
        try (Fixture f = new Fixture()) {
            f.rules();
            Rule.invalidateInstalledApps();
            f.complete = false;
            f.installed = Collections.singletonList(app("Partial", "example.partial", 10003));
            assertEquals(10003, f.rules().get(0).uid);
            f.installed = Collections.singletonList(app("Recovered", "example.recovered", 10004));
            f.complete = true;
            assertEquals(10004, f.rules().get(0).uid);
            f.rules();
            assertEquals(3, f.loads.get());
        }
    }

    @Test public void crossProfileEntriesUseDailyExpiryAndForegroundRefresh() {
        try (Fixture f = new Fixture()) {
            assertTrue(f.prefs.edit().putBoolean(MULTI_USER_SUPPORT, true).commit());
            UserHandle main = android.os.Process.myUserHandle();
            f.rules();
            UserHandle other = profile(100);
            assertNotEquals(main, other);
            f.profiles = Arrays.asList(main, other);
            f.installed = Collections.singletonList(app("New profile app", "example.profile", 10010001));
            assertEquals(10010001, f.rules().get(0).uid);
            f.installed = Collections.singletonList(app("Updated profile app", "example.updated", 10010002));
            assertEquals(10010001, f.rules().get(0).uid);
            assertEquals(2, f.loads.get());
            f.now += 24L * 60 * 60 * 1000;
            assertEquals(10010002, f.rules().get(0).uid);
            assertEquals(3, f.loads.get());
            f.installed = Collections.singletonList(app("Local app", "example.local", 10001));
            assertEquals(10001, f.inventory.refreshApplications(f.context, null).apps.get(0).getUid());
            f.rules();
            assertEquals(4, f.loads.get());
        }
    }

    @Test public void packageUpdatesInvalidateInventoryWithoutReloadingVpn() throws Exception {
        ModulesStatus modules = ModulesStatus.getInstance();
        OperationMode savedMode = modules.getMode();
        ModuleState savedDns = modules.getDnsCryptState();
        try (Fixture f = new Fixture()) {
            modules.setMode(OperationMode.VPN_MODE);
            modules.setDnsCryptState(ModuleState.RUNNING);
            ModulesReceiver receiver = new ModulesReceiver(null, null, null, null, null, null, null, null, null);
            Field context = ModulesReceiver.class.getDeclaredField("context");
            context.setAccessible(true); context.set(receiver, f.context);
            Method changed = ModulesReceiver.class.getDeclaredMethod("packageChanged", Intent.class);
            changed.setAccessible(true);
            f.rules();
            for (String action : Arrays.asList(Intent.ACTION_PACKAGE_REMOVED, Intent.ACTION_PACKAGE_ADDED)) {
                int loads = f.loads.get();
                changed.invoke(receiver, new Intent(action, Uri.parse("package:example.first"))
                        .putExtra(Intent.EXTRA_REPLACING, true));
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertTrue(f.commands.isEmpty());
                assertEquals(loads, f.loads.get());
                f.rules();
                assertEquals(loads + 1, f.loads.get());
            }
        } finally {
            modules.setMode(savedMode); modules.setDnsCryptState(savedDns);
        }
    }

    @Test public void realInstalledAppInventoryHonorsDiscoveredProfileScope() {
        try (Fixture f = new Fixture()) {
            AtomicInteger loads = new AtomicInteger();
            AtomicReference<Rule.Inventory.Scan> lastScan = new AtomicReference<>();
            Rule.Inventory real = new Rule.Inventory(() -> {
                loads.incrementAndGet();
                InstalledApplicationsManager manager = new InstalledApplicationsManager.Builder().build();
                List<ApplicationData> apps = manager.getInstalledApps();
                Map<Integer, Integer> users = new java.util.TreeMap<>();
                for (ApplicationData app : apps) {
                    if (app.getUid() >= android.os.Process.FIRST_APPLICATION_UID) {
                        int user = app.getUid() / 100_000;
                        Integer count = users.get(user);
                        users.put(user, count == null ? 1 : count + 1);
                    }
                }
                android.os.UserManager userManager =
                        (android.os.UserManager) f.target.getSystemService(Context.USER_SERVICE);
                android.util.Log.i("InventoryDeviceTest", "profiles=" + userManager.getUserProfiles()
                        + " crossUserPermission=" + pan.alexander.tordnscrypt.utils.Utils
                                .isInteractAcrossUsersPermissionGranted(f.target)
                        + " complete=" + manager.isInventoryComplete() + " appCounts=" + users);
                String probeUser = InstrumentationRegistry.getArguments().getString("inventoryProbeUser");
                String probePackage = InstrumentationRegistry.getArguments().getString("inventoryProbePackage");
                if (probeUser != null && probePackage != null) {
                    try {
                        PackageManager packages = f.target.getPackageManager();
                        int appId = packages.getApplicationInfo(probePackage, 0).uid % 100_000;
                        long uid = Long.parseLong(probeUser) * 100_000 + appId;
                        if (uid < 0 || uid > Integer.MAX_VALUE)
                            throw new IllegalArgumentException("Invalid probe UID");
                        android.util.Log.i("InventoryDeviceTest", "probeUser=" + probeUser
                                + " packagesForUid=" + Arrays.toString(packages.getPackagesForUid((int) uid)));
                    } catch (Exception e) {
                        android.util.Log.i("InventoryDeviceTest", "profile probe rejected: " + e);
                    }
                }
                Rule.Inventory.Scan scan = new Rule.Inventory.Scan(apps, manager.isInventoryComplete());
                lastScan.set(scan);
                return scan;
            });
            List<Rule> first = real.getRules(f.context, f.prefs, f.repository);
            assertFalse(first.isEmpty());
            int expectedLoads = lastScan.get().complete ? 1 : 2;
            List<Rule> second = real.getRules(f.context, f.prefs, f.repository);
            assertEquals(first.size(), second.size());
            for (int i = 0; i < first.size(); i++) {
                assertEquals(first.get(i).uid, second.get(i).uid);
                assertEquals(first.get(i).packageName, second.get(i).packageName);
                assertNotSame(first.get(i), second.get(i));
            }
            assertEquals(expectedLoads, loads.get());
        }
    }

    @Test public void profileAvailabilityInvalidatesWithoutReloadingVpn() throws Exception {
        try (Fixture f = new Fixture()) {
            ModulesReceiver receiver = new ModulesReceiver(null, null, null, null, null, null, null, null, null);
            Field context = ModulesReceiver.class.getDeclaredField("context");
            context.setAccessible(true); context.set(receiver, f.context);
            Field mode = ModulesReceiver.class.getDeclaredField("savedOperationMode");
            mode.setAccessible(true); mode.set(receiver, ModulesStatus.getInstance().getMode());
            Method dispatch = ModulesReceiver.class.getDeclaredMethod("intentOnReceive", Intent.class, String.class);
            dispatch.setAccessible(true);
            f.rules();
            // Literal names also exercise ignoring unsupported actions on API 23.
            for (String action : Arrays.asList("android.intent.action.MANAGED_PROFILE_AVAILABLE",
                    "android.intent.action.MANAGED_PROFILE_UNAVAILABLE",
                    "android.intent.action.MANAGED_PROFILE_UNLOCKED", "android.intent.action.USER_UNLOCKED")) {
                int loads = f.loads.get();
                dispatch.invoke(receiver, new Intent(action), action);
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertTrue(f.commands.isEmpty());
                assertEquals(loads, f.loads.get());
                f.rules();
                assertEquals(loads + (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N ? 1 : 0), f.loads.get());
            }
        }
    }
}
