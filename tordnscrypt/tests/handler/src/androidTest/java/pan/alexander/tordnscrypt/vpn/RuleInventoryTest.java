package pan.alexander.tordnscrypt.vpn;

import pan.alexander.tordnscrypt.utils.apps.InstalledAppMapper;
import pan.alexander.tordnscrypt.data.apps.InstalledAppsRepositoryImpl;
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsSnapshot;
import pan.alexander.tordnscrypt.domain.apps.InstalledApp;
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsRepository.Listener;
import pan.alexander.tordnscrypt.utils.apps.AndroidInstalledAppsDataSource;
import static org.junit.Assert.*;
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
        boolean interruptLoad;
        boolean complete = true;
        final Set<Integer> replacedCachedUids = new HashSet<>();
        volatile Runnable duringLoad;
        volatile Runnable duringProfiles;
        volatile Runnable duringReconcile;
        List<UserHandle> profiles = Collections.singletonList(android.os.Process.myUserHandle());
        final InstalledAppsRepositoryImpl inventory = new InstalledAppsRepositoryImpl(
                new AndroidInstalledAppsDataSource(context, prefs, () -> { throw new AssertionError(); }) {
            @Override public InstalledAppsSnapshot load(Listener listener) throws InterruptedException {
                loads.incrementAndGet();
                if (interruptLoad) {
                    throw new InterruptedException("Injected scan interruption");
                }
                Runnable action = duringLoad;
                if (action != null) action.run();
                if (fail) throw new IllegalStateException("Injected inventory failure");
                return new InstalledAppsSnapshot(InstalledAppMapper.fromApplicationData(installed), complete);
            }
            @Override public List<UserHandle> profiles() {
                if (duringProfiles != null) {
                    duringProfiles.run();
                }
                return profiles;
            }
            @Override public boolean shouldRetainCachedApp(InstalledApp app) {
                return !replacedCachedUids.contains(app.uid);
            }
            @Override public long elapsedRealtime() { return now; }
            @Override public void onComplete(List<InstalledApp> apps, List<Integer> removedCachedUids, boolean scopeChanged, boolean updateRules) {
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

        List<Rule> rules() { return Rule.buildRules(prefs, repository, inventory.getApplicationsForRules().apps); }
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

    @Test public void cachedReadsReuseAnImmutableSnapshotWithoutChangingEarlierResults() {
        try (Fixture f = new Fixture()) {
            InstalledAppsSnapshot first = f.inventory.getApplications(null);
            assertSame(first, f.inventory.getCachedApplications());
            assertSame(first, f.inventory.getApplicationsForRules());
            assertSame(first, f.inventory.getApplications(null));
            assertEquals(1, f.loads.get());
            try {
                first.apps.clear();
                fail("Published app lists must be immutable");
            } catch (UnsupportedOperationException expected) {
                assertEquals(2, first.apps.size());
            }
            f.installed = Collections.singletonList(app("New", "example.new", 10003));
            InstalledAppsSnapshot refreshed = f.inventory.refreshApplications(null);
            assertSame(refreshed, f.inventory.getCachedApplications());
            assertEquals(10003, refreshed.apps.get(0).uid);
            assertEquals(2, first.apps.size());
            assertEquals(10001, first.apps.get(0).uid);
        }
    }

    @Test public void foregroundRefreshRetainsRevisionUntilMetadataChangesAndRenewsExpiry() {
        try (Fixture f = new Fixture()) {
            InstalledAppsSnapshot first = f.inventory.getApplications(null);
            f.now += 23L * 60 * 60 * 1000;
            InstalledAppsSnapshot same = f.inventory.refreshApplications(null);
            assertTrue(same.complete);
            assertEquals(first.revision, same.revision);
            f.now += 2L * 60 * 60 * 1000;
            f.rules();
            assertEquals(2, f.loads.get());
            f.installed = Arrays.asList(app("Renamed", "example.first", 10001), f.installed.get(1));
            InstalledAppsSnapshot renamed = f.inventory.refreshApplications(null);
            assertTrue(renamed.revision > first.revision);
            assertEquals(3, f.loads.get());
            assertEquals(Arrays.asList(true, true, true), f.ruleUpdates);
        }
    }

    @Test public void failedAndIncompleteForegroundRefreshKeepTheCompleteDisplayCache() {
        try (Fixture f = new Fixture()) {
            InstalledAppsSnapshot first = f.inventory.getApplications(null);
            f.now += 24L * 60 * 60 * 1000;
            f.fail = true;
            assertTrue(f.inventory.refreshApplications(null).complete);
            InstalledAppsSnapshot cached = f.inventory.getCachedApplications();
            assertNotNull(cached);
            assertEquals(first.revision, cached.revision);
            assertEquals(2, cached.apps.size());
            f.fail = false;
            f.complete = false;
            f.installed = Collections.singletonList(f.installed.get(0));
            assertTrue(f.inventory.refreshApplications(null).complete);
            assertEquals(2, f.inventory.getCachedApplications().apps.size());
            assertEquals(3, f.completions.get());
            f.rules();
            assertEquals(3, f.loads.get());
        }
    }

    @Test public void incompleteRefreshMergesNewOwnersAndRetainsUndiscoveredApps() {
        try (Fixture f = new Fixture()) {
            f.inventory.refreshApplications(null);
            f.complete = false;
            f.installed = Arrays.asList(app("Replacement", "example.replacement", 10001),
                    app("Added", "example.added", 10003));
            InstalledAppsSnapshot merged = f.inventory.refreshApplications(null);
            assertTrue(merged.complete);
            assertEquals(Arrays.asList(10001, 10002, 10003), Arrays.asList(
                    merged.apps.get(0).uid, merged.apps.get(1).uid, merged.apps.get(2).uid));
            assertEquals("example.replacement", merged.apps.get(0).packageName);
            assertEquals("example.second", merged.apps.get(1).packageName);
            assertEquals(merged.revision, f.inventory.getCachedApplications().revision);
            assertEquals(2, f.completions.get());
        }
    }

    @Test public void partialMergeDoesNotKeepAPackageAtItsPreviousUid() {
        try (Fixture f = new Fixture()) {
            f.inventory.refreshApplications(null);
            f.complete = false;
            f.installed = Collections.singletonList(app("Moved", "example.first", 10003));
            InstalledAppsSnapshot merged = f.inventory.refreshApplications(null);
            assertTrue(merged.complete);
            assertEquals(2, merged.apps.size());
            assertEquals(10002, merged.apps.get(0).uid);
            assertEquals(10003, merged.apps.get(1).uid);
        }
    }

    @Test public void interruptedScanPreservesCacheAndAllowsRetry() {
        try (Fixture f = new Fixture()) {
            assertTrue(f.inventory.refreshApplications(null).complete);
            f.interruptLoad = true;
            try {
                assertFalse(f.inventory.refreshApplications(null).complete);
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
            assertEquals(2, f.inventory.getCachedApplications().apps.size());
            assertEquals(1, f.completions.get());
            f.interruptLoad = false;
            assertTrue(f.inventory.refreshApplications(null).complete);
            assertEquals(2, f.completions.get());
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
                java.util.concurrent.Future<InstalledAppsSnapshot> refresh = workers.submit(
                        () -> f.inventory.refreshApplications(null));
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                java.util.concurrent.Future<InstalledAppsSnapshot> cached = workers.submit(
                        () -> f.inventory.getCachedApplications());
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
                java.util.concurrent.Future<InstalledAppsSnapshot> refresh = workers.submit(
                        () -> f.inventory.refreshApplications(null));
                assertTrue(reconciling.await(5, TimeUnit.SECONDS));
                assertNotNull(f.inventory.getCachedApplications());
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

    @Test public void overlappingForegroundRefreshesShareTheRetriedScan() throws Exception {
        try (Fixture f = new Fixture()) {
            assertTrue(f.prefs.edit().putBoolean(MULTI_USER_SUPPORT, true).commit());
            CountDownLatch scanning = new CountDownLatch(1), releaseScan = new CountDownLatch(1);
            CountDownLatch secondEntered = new CountDownLatch(1), releaseSecond = new CountDownLatch(1);
            f.duringLoad = () -> {
                scanning.countDown();
                await(releaseScan);
                if (f.loads.get() == 1) {
                    f.inventory.invalidate();
                }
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
                java.util.concurrent.Future<InstalledAppsSnapshot> one = first.submit(
                        () -> f.inventory.refreshApplications(null));
                assertTrue(scanning.await(5, TimeUnit.SECONDS));
                java.util.concurrent.Future<InstalledAppsSnapshot> two = second.submit(
                        () -> f.inventory.refreshApplications(null));
                assertTrue(secondEntered.await(5, TimeUnit.SECONDS));
                releaseScan.countDown();
                assertTrue(one.get(5, TimeUnit.SECONDS).complete);
                releaseSecond.countDown();
                assertTrue(two.get(5, TimeUnit.SECONDS).complete);
                assertEquals(2, f.loads.get());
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

    @Test public void invalidationDuringFinalScopeValidationRetriesBeforeCommit() {
        try (Fixture f = new Fixture()) {
            assertTrue(f.prefs.edit().putBoolean(MULTI_USER_SUPPORT, true).commit());
            f.rules();
            AtomicInteger scopes = new AtomicInteger();
            f.duringProfiles = () -> {
                if (scopes.incrementAndGet() == 3) {
                    f.inventory.invalidate();
                }
            };
            f.installed = Collections.singletonList(f.installed.get(0));
            InstalledAppsSnapshot scan = f.inventory.refreshApplications(null);
            assertTrue(scan.complete);
            assertEquals(3, f.loads.get());
            assertEquals(2, f.completions.get());
            assertEquals(1, f.inventory.getCachedApplications().apps.size());
        }
    }

    @Test public void packagePolicyUpdateDuringFinalValidationRetriesTheOlderScan() {
        try (Fixture f = new Fixture()) {
            assertTrue(f.prefs.edit().putBoolean(MULTI_USER_SUPPORT, true).commit());
            InstalledAppsPolicy policy = new InstalledAppsPolicy(f.context, f.repository, f.prefs, () -> f.inventory);
            policy.reconcile(f.installed, false);
            f.rules();
            f.duringReconcile = () -> policy.reconcile(f.installed, false);
            AtomicInteger scopes = new AtomicInteger();
            f.duringProfiles = () -> {
                if (scopes.incrementAndGet() == 3) {
                    ApplicationData added = app("Added", "example.added", 10003);
                    assertTrue(policy.packageAdded(added));
                    policy.setAllowed(10003, true);
                    f.installed = Arrays.asList(f.installed.get(0), f.installed.get(1), added);
                }
            };
            InstalledAppsSnapshot result = f.inventory.refreshApplications(null);
            assertTrue(result.complete);
            assertEquals(3, result.apps.size());
            assertEquals(3, f.loads.get());
            assertEquals(2, f.completions.get());
            assertTrue(f.sets.get(pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.APPS_ALLOW_WIFI_PREF)
                    .contains("10003"));
        }
    }

    @Test public void packagePolicyUpdatesCannotOvertakeTheScanCommit() throws Exception {
        try (Fixture f = new Fixture()) {
            InstalledAppsPolicy policy = new InstalledAppsPolicy(f.context, f.repository, f.prefs, () -> f.inventory);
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
                java.util.concurrent.Future<InstalledAppsSnapshot> scan = workers.submit(
                        () -> f.inventory.refreshApplications(null));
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
            assertNotNull(f.inventory.getCachedApplications());
            assertTrue(f.prefs.edit().putBoolean(MULTI_USER_SUPPORT, true).commit());
            assertNull(f.inventory.getCachedApplications());
        }
    }

    @Test public void invalidatedScanRetriesBeforePublishingOrReconcilingMembership() {
        try (Fixture f = new Fixture()) {
            f.rules();
            f.duringLoad = () -> {
                f.duringLoad = null;
                f.inventory.invalidate();
            };
            f.installed = Collections.singletonList(f.installed.get(0));
            assertTrue(f.inventory.refreshApplications(null).complete);
            assertEquals(3, f.loads.get());
            assertEquals("Discarded scans must not reconcile policy", 2, f.completions.get());
            assertEquals(1, f.inventory.getCachedApplications().apps.size());
        }
    }

    @Test public void scopeChangeDuringScanningRetriesWithTheNewScope() {
        try (Fixture f = new Fixture()) {
            assertTrue(f.prefs.edit().putBoolean(MULTI_USER_SUPPORT, true).commit());
            f.duringLoad = () -> {
                f.duringLoad = null;
                f.profiles = Arrays.asList(profile(0), profile(10));
                f.acrossUsersPermission = PackageManager.PERMISSION_GRANTED;
            };
            assertTrue(f.inventory.refreshApplications(null).complete);
            assertEquals(2, f.loads.get());
            assertEquals(1, f.completions.get());
            f.rules();
            assertEquals("The rescan must be cached under the new scope", 2, f.loads.get());
        }
    }

    @Test public void retriesPublishOnlyMetadataFromTheStableAttempt() {
        try (Fixture f = new Fixture()) {
            assertTrue(f.prefs.edit().putBoolean(MULTI_USER_SUPPORT, true).commit());
            AtomicInteger scopes = new AtomicInteger();
            f.duringProfiles = () -> {
                if (scopes.incrementAndGet() == 3) {
                    f.installed = Collections.singletonList(app("Latest", "example.latest", 10003));
                    f.inventory.invalidate();
                }
            };
            InstalledAppsSnapshot result = f.inventory.refreshApplications(null);
            assertTrue(result.complete);
            assertEquals(1, result.apps.size());
            assertEquals(10003, result.apps.get(0).uid);
            assertEquals(2, f.loads.get());
            assertEquals(1, f.completions.get());
        }
    }

    @Test public void repeatedChangesCanBeInterruptedWithoutReplacingTheCache() throws Exception {
        try (Fixture f = new Fixture()) {
            f.rules();
            CountDownLatch retrying = new CountDownLatch(1);
            AtomicReference<InstalledAppsSnapshot> result = new AtomicReference<>();
            AtomicReference<Throwable> failure = new AtomicReference<>();
            java.util.concurrent.atomic.AtomicBoolean interrupted = new java.util.concurrent.atomic.AtomicBoolean();
            f.duringLoad = () -> {
                f.inventory.invalidate();
                if (f.loads.get() >= 3) {
                    retrying.countDown();
                }
            };
            Thread worker = new Thread(() -> {
                try {
                    result.set(f.inventory.refreshApplications(null));
                    interrupted.set(Thread.currentThread().isInterrupted());
                } catch (Throwable e) {
                    failure.set(e);
                }
            }, "inventory-retry-cancellation");
            worker.start();
            try {
                assertTrue(retrying.await(5, TimeUnit.SECONDS));
            } finally {
                worker.interrupt();
                worker.join(5000);
            }
            assertFalse(worker.isAlive());
            if (failure.get() != null) {
                throw new AssertionError(failure.get());
            }
            assertNotNull(result.get());
            assertFalse(result.get().complete);
            assertTrue(interrupted.get());
            assertEquals(1, f.completions.get());
            assertEquals(2, f.inventory.getCachedApplications().apps.size());
            f.duringLoad = null;
            assertTrue(f.inventory.refreshApplications(null).complete);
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
            InstalledAppsSnapshot screen = f.inventory.getApplications(null);
            assertTrue(screen.complete);
            ApplicationData row = InstalledAppMapper.fromInstalledApp(screen.apps.get(0));
            assertEquals(10001, row.getUid());
            assertEquals("example.first", row.getPack());
            assertEquals(new HashSet<>(Arrays.asList("First", "Shared UID sibling")), row.getNames());
            assertTrue(row.getSystem() && row.getHasInternetPermission() && row.getDisabled());
            assertFalse(row.getArchived() || row.getActive());
            assertNull(row.getIcon());
            row.setActive(true);
            row.addName("UI edit");
            try {
                screen.apps.clear();
                fail("Shared metadata must be immutable");
            } catch (UnsupportedOperationException expected) {
                // Screens receive a separate mutable presentation model.
            }
            app.addName("Changed source");
            InstalledAppsSnapshot next = f.inventory.getApplications(null);
            assertFalse(InstalledAppMapper.fromInstalledApp(next.apps.get(0)).getActive());
            assertEquals("First, Shared UID sibling", next.apps.get(0).toString());
            assertEquals("First, Shared UID sibling", f.rules().get(0).appName);
            assertEquals(1, f.loads.get());
        }
    }

    @Test public void vpnReusesScreenMetadataAndStillReadsCurrentRoutingPreferences() {
        try (Fixture f = new Fixture()) {
            assertEquals(2, f.inventory.getApplications(null).apps.size());
            f.set(CLEARNET_APPS, "10001");
            assertFalse(f.rules().get(0).apply);
            assertEquals(1, f.loads.get());
        }
    }

    @Test public void partialScreenInventoryIsUsableAndCached() {
        try (Fixture f = new Fixture()) {
            f.complete = false;
            assertTrue(f.inventory.getApplications(null).complete);
            f.complete = true;
            assertTrue(f.inventory.refreshApplications(null).complete);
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
        assertSame(tor.appsRepository, proxy.appsRepository);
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
                        f.inventory.getApplications(null).apps.size());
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

    @Test public void dataSourceDoesNotRegisterReceiversWhileServicesAreIdle() {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        AtomicInteger registrations = new AtomicInteger();
        Context context = new ContextWrapper(target) {
            @Override public Context getApplicationContext() { return this; }
            @Override public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter) {
                registrations.incrementAndGet();
                return null;
            }
            @Override public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter, int flags) {
                registrations.incrementAndGet();
                return null;
            }
        };
        InstalledAppsRepositoryImpl inventory = new InstalledAppsRepositoryImpl(
                new AndroidInstalledAppsDataSource(context,
                        target.getSharedPreferences("inventory-no-observer-test", Context.MODE_PRIVATE),
                        () -> { throw new AssertionError("Unexpected policy initialization"); }));
        long version = inventory.getVersion();
        inventory.invalidate();
        assertTrue(inventory.getVersion() > version);
        assertEquals(0, registrations.get());
    }

    @Test public void invalidationIsSharedWithoutScanningOrReloadingRules() {
        try (Fixture first = new Fixture(); Fixture second = new Fixture()) {
            long version = first.inventory.getVersion();
            assertEquals(version, second.inventory.getVersion());
            first.inventory.invalidate();
            assertTrue(first.inventory.getVersion() > version);
            assertEquals(first.inventory.getVersion(), second.inventory.getVersion());
            assertEquals(0, first.loads.get());
            assertEquals(0, second.loads.get());
            assertEquals(0, first.completions.get());
            assertEquals(0, second.completions.get());
            assertTrue(first.commands.isEmpty());
            assertTrue(second.commands.isEmpty());
        }
    }

    @Test public void invalidationRefreshesOnNextRead() {
        try (Fixture f = new Fixture()) {
            assertEquals(2, f.rules().size());
            f.installed = Collections.singletonList(app("New", "example.new", 10003));
            f.inventory.invalidate();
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

    @Test public void invalidationDuringScanRetriesBeforeCaching() throws Exception {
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
                f.inventory.invalidate();
            } finally {
                release.countDown();
                worker.join(6000);
            }
            assertFalse(worker.isAlive());
            if (failure.get() != null) throw new AssertionError(failure.get());
            assertEquals(2, f.loads.get());
            assertEquals(2, f.rules().size());
            assertEquals(2, f.loads.get());
            f.duringLoad = null;
            f.inventory.invalidate();
            f.installed = Collections.singletonList(app("Updated", "example.updated", 10005));
            assertEquals(10005, f.rules().get(0).uid);
            f.rules();
            assertEquals(3, f.loads.get());
        }
    }

    @Test public void failedRuleRefreshRetainsInventoryWithoutHidingForegroundFailureOrSuppressingRetry() {
        try (Fixture f = new Fixture()) {
            assertEquals(10001, f.rules().get(0).uid);
            f.inventory.invalidate();
            f.fail = true;
            assertEquals(2, f.rules().size());
            assertFalse(f.inventory.refreshApplications(null).complete);
            assertTrue(f.inventory.refreshApplications(null).apps.isEmpty());
            assertEquals(1, f.completions.get());
            f.fail = false;
            f.installed = Collections.emptyList();
            assertEquals(2, f.rules().size());
            f.installed = Collections.singletonList(app("Recovered", "example.recovered", 10006));
            assertEquals(10006, f.rules().get(0).uid);
            f.rules();
            assertEquals(6, f.loads.get());
        }
    }

    @Test public void failedRuleRefreshExcludesConfirmedReplacementsWithoutChangingTheDisplayCache() {
        try (Fixture f = new Fixture()) {
            f.rules();
            f.inventory.invalidate();
            f.fail = true;
            f.replacedCachedUids.add(10001);
            List<Rule> retained = f.rules();
            assertEquals(1, retained.size());
            assertEquals(10002, retained.get(0).uid);
            assertEquals(2, f.inventory.getCachedApplications().apps.size());
            assertEquals(1, f.completions.get());
            f.replacedCachedUids.add(10002);
            assertTrue(f.rules().isEmpty());
        }
    }

    @Test public void failedRuleRefreshDoesNotReuseInventoryFromADifferentScope() {
        try (Fixture f = new Fixture()) {
            f.rules();
            assertTrue(f.prefs.edit().putBoolean(MULTI_USER_SUPPORT, true).commit());
            f.fail = true;
            assertTrue(f.rules().isEmpty());
            assertEquals(1, f.completions.get());
        }
    }

    @Test public void preferenceAccessFailureDoesNotLoadOrInvalidateInventory() {
        try (Fixture f = new Fixture()) {
            Context unavailable = new ContextWrapper(f.context) {
                @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                    throw new IllegalStateException("Injected preference access failure");
                }
            };
            assertTrue(Rule.getRules(unavailable, f.repository, f.inventory).isEmpty());
            assertEquals(0, f.loads.get());
            assertEquals(2, f.rules().size());
            assertEquals(1, f.loads.get());
            assertTrue(Rule.getRules(unavailable, f.repository, f.inventory).isEmpty());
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
            f.inventory.invalidate();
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
            f.inventory.invalidate();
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
            f.inventory.invalidate();
            assertEquals(10010002, f.rules().get(0).uid);
            f.rules();
            assertEquals(2, f.loads.get());
            f.installed = Collections.singletonList(app("Local app", "example.local", 10001));
            f.inventory.invalidate();
            f.rules(); f.rules();
            assertEquals(3, f.loads.get());
        }
    }

    @Test public void partialDiscoveryIsCachedAndExplicitRefreshStillUpdatesIt() {
        try (Fixture f = new Fixture()) {
            f.rules();
            f.inventory.invalidate();
            f.complete = false;
            f.installed = Collections.singletonList(app("Partial", "example.partial", 10003));
            assertEquals(10003, f.rules().get(0).uid);
            f.installed = Collections.singletonList(app("Recovered", "example.recovered", 10004));
            f.complete = true;
            f.inventory.refreshApplications(null);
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
            assertEquals(10001, f.inventory.refreshApplications(null).apps.get(0).uid);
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
            ModulesReceiver receiver = new ModulesReceiver(null, null, null, null, null, null, null, null, null, null,
                    () -> f.inventory);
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
            InstalledAppsRepositoryImpl real = new InstalledAppsRepositoryImpl(
                    new AndroidInstalledAppsDataSource(f.context, f.prefs, () -> { throw new AssertionError(); }) {
                @Override public void onComplete(List<InstalledApp> apps, List<Integer> removedCachedUids, boolean scopeChanged, boolean updateRules) { }
                @Override public InstalledAppsSnapshot load(Listener listener) {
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
                            + " complete=" + manager.isAppsListComplete() + " appCounts=" + users);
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
                    InstalledAppsSnapshot scan = new InstalledAppsSnapshot(InstalledAppMapper.fromApplicationData(apps), manager.isAppsListComplete());
                    return scan;
                }
            });
            long version = f.inventory.getVersion();
            InstalledAppsSnapshot firstScan = real.getApplicationsForRules();
            List<Rule> first = Rule.buildRules(f.prefs, f.repository, firstScan.apps);
            assertFalse(first.isEmpty());
            List<Rule> second = Rule.buildRules(f.prefs, f.repository, real.getApplicationsForRules().apps);
            // An incomplete or concurrently invalidated first scan must be retried.
            int expectedLoads = firstScan.complete
                    && version == f.inventory.getVersion() ? 1 : 2;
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
            ModulesReceiver receiver = new ModulesReceiver(null, null, null, null, null, null, null, null, null, null,
                    () -> f.inventory);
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
