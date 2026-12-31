package pan.alexander.tordnscrypt.utils.apps;

import static org.junit.Assert.*;

import android.Manifest;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Parcel;
import android.os.UserHandle;
import android.test.mock.MockPackageManager;

import androidx.annotation.RequiresApi;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.filters.SdkSuppress;

import org.junit.Test;
import org.junit.Assume;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.LinkedHashMap;

import kotlinx.coroutines.Dispatchers;
import kotlin.jvm.functions.Function1;

import pan.alexander.tordnscrypt.settings.tor_apps.ApplicationData;
import pan.alexander.tordnscrypt.settings.tor_apps.TorAppData;

/** Runs the production discovery helpers against controlled Android package-manager responses. */
@RunWith(AndroidJUnit4.class)
public final class InstalledAppsTest {
    private static final int MATCH_ANY_USER = 0x00400000;

    private static ApplicationInfo app(int uid, String name) {
        ApplicationInfo info = new ApplicationInfo();
        info.uid = uid;
        info.packageName = name;
        info.flags = ApplicationInfo.FLAG_INSTALLED | ApplicationInfo.FLAG_HAS_CODE;
        info.enabled = true;
        info.nonLocalizedLabel = name;
        return info;
    }

    private static class Packages extends MockPackageManager {
        final ApplicationInfo local = app(10001, "example.local");
        final ApplicationInfo workOnly = app(10002, "example.work");
        final List<Integer> flagsSeen = new ArrayList<>();
        final List<Integer> uidsSeen = new ArrayList<>();
        final Map<Integer, String[]> owners = new HashMap<>();
        final List<String> permissionsSeen = new ArrayList<>();
        final List<Long> permissionFlagsSeen = new ArrayList<>();
        final Set<String> packagesWithoutInternet = new HashSet<>();
        final Set<String> archivedPackages = new HashSet<>();
        final Set<String> packagesWithUnavailablePermissions = new HashSet<>();
        final Set<Integer> deniedOwnerProfiles = new HashSet<>();
        boolean rejectCrossUser;
        boolean rejectCurrent;
        boolean rejectOwner;
        boolean rejectPermissions;
        boolean rejectArchivedPermissions;
        List<ApplicationInfo> candidates;

        @Override public List<ApplicationInfo> getInstalledApplications(int flags) {
            flagsSeen.add(flags);
            if (candidates != null) return candidates;
            if ((flags & MATCH_ANY_USER) != 0) {
                if (rejectCrossUser) throw new SecurityException("Injected cross-user denial");
                return Arrays.asList(local, workOnly);
            }
            if (rejectCurrent) {
                throw new SecurityException("Injected current-profile denial");
            }
            // Model newer Android: MATCH_UNINSTALLED_PACKAGES does not imply MATCH_ANY_USER.
            return Collections.singletonList(local);
        }

        @Override public String[] getPackagesForUid(int uid) {
            uidsSeen.add(uid);
            if (rejectOwner || deniedOwnerProfiles.contains(uid / 100000)) {
                throw new SecurityException("Injected owner denial");
            }
            return owners.get(uid);
        }

        @Override public PackageInfo getPackageInfo(String name, int flags) throws NameNotFoundException {
            return queryPackageInfo(name, flags);
        }

        PackageInfo queryPackageInfo(String name, long flags) throws NameNotFoundException {
            permissionsSeen.add(name);
            permissionFlagsSeen.add(flags);
            if (Build.VERSION.SDK_INT >= 35 && archivedPackages.contains(name)
                    && (rejectArchivedPermissions || (flags & PackageManager.MATCH_ARCHIVED_PACKAGES) == 0)) {
                throw new NameNotFoundException(name);
            }
            if (rejectPermissions && local.packageName.equals(name)) {
                throw new SecurityException("Injected vendor permission restriction");
            }
            PackageInfo info = new PackageInfo();
            if (!packagesWithUnavailablePermissions.contains(name)) {
                info.requestedPermissions = packagesWithoutInternet.contains(name)
                        ? new String[0] : new String[]{Manifest.permission.INTERNET};
            }
            return info;
        }

    }

    // Keep API 33 types out of the class loaded on older Android versions.
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private static final class Packages33 extends Packages {
        @Override public List<ApplicationInfo> getInstalledApplications(PackageManager.ApplicationInfoFlags flags) {
            return getInstalledApplications((int) flags.getValue());
        }

        @Override public PackageInfo getPackageInfo(String name, PackageManager.PackageInfoFlags flags)
                throws NameNotFoundException {
            return queryPackageInfo(name, flags.getValue());
        }
    }

    private static Packages packages() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ? new Packages33() : new Packages();
    }

    private static InstalledApplicationsManager manager() throws Exception {
        return manager(false);
    }

    private static InstalledApplicationsManager manager(boolean rejectMetadata) throws Exception {
        InstalledApplicationsManager manager = new InstalledApplicationsManager.Builder().build();
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        field(manager, "context", new ContextWrapper(target) {
            @Override public Object getSystemService(String name) {
                // Controlled owner fixtures must not consult the real profile service.
                if (Context.LAUNCHER_APPS_SERVICE.equals(name)) {
                    if (rejectMetadata) throw new SecurityException("Injected profile metadata denial");
                    return null;
                }
                return super.getSystemService(name);
            }
        });
        return manager;
    }

    private static void field(InstalledApplicationsManager manager, String name, Object value) throws Exception {
        Field field = InstalledApplicationsManager.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(manager, value);
    }

    @SuppressWarnings("unchecked")
    private static List<ApplicationInfo> load(InstalledApplicationsManager manager, Packages packages,
                                              boolean across) throws Exception {
        Method method = InstalledApplicationsManager.class.getDeclaredMethod(
                "loadApplications", PackageManager.class, boolean.class);
        method.setAccessible(true);
        return (List<ApplicationInfo>) method.invoke(manager, packages, across);
    }

    private static Map<Integer, ApplicationData> discover(InstalledApplicationsManager manager,
                                                         Packages packages, ApplicationInfo app,
                                                         Integer... users) throws Exception {
        Method method = InstalledApplicationsManager.class.getDeclaredMethod("checkPartOfMultiUser",
                ApplicationInfo.class, String.class,
                List.class, PackageManager.class, Map.class);
        method.setAccessible(true);
        Map<Integer, ApplicationData> found = new HashMap<>();
        method.invoke(manager, app, "App", Arrays.asList(users), packages, found);
        return found;
    }

    private static void cachePermissions(InstalledApplicationsManager manager, Packages packages,
                                         ApplicationInfo... candidates) throws Exception {
        Method method = InstalledApplicationsManager.class.getDeclaredMethod(
                "cacheCurrentProfileInternetPermissions", List.class, PackageManager.class);
        method.setAccessible(true);
        method.invoke(manager, Arrays.asList(candidates), packages);
    }

    @Test public void foreignProfilesReuseLocalPermissionsWithoutQueryingForeignOnlyPackages() throws Exception {
        for (int ownUser : Arrays.asList(0, 10)) {
            InstalledApplicationsManager manager = manager();
            field(manager, "ownUID", ownUser * 100000 + 10000);
            Packages packages = packages();
            load(manager, packages, false);
            ApplicationInfo local = app(ownUser * 100000 + 10001, "example.shared");
            packages.packagesWithoutInternet.add(local.packageName);
            int otherUser = ownUser == 0 ? 10 : 0;
            ApplicationInfo shared = app(otherUser * 100000 + 10001, local.packageName);
            ApplicationInfo foreignOnly = app(otherUser * 100000 + 10002, "example.foreign.only");
            cachePermissions(manager, packages, foreignOnly, shared, local, local);
            Map<Integer, ApplicationData> rows = new HashMap<>();
            for (int attempt = 0; attempt < 2; attempt++) {
                addProfiles(manager, packages, Collections.singletonMap(otherUser, user(otherUser)), rows,
                        profile -> Arrays.asList(foreignOnly, shared));
            }
            assertFalse(rows.get(shared.uid).getHasInternetPermission());
            assertTrue(rows.get(foreignOnly.uid).getHasInternetPermission());
            assertEquals(Collections.singletonList(local.packageName), packages.permissionsSeen);
        }
    }

    @Test public void badMetadataDoesNotDiscardEarlierOrLaterApps() throws Exception {
        InstalledApplicationsManager manager = manager();
        Packages packages = packages();
        ApplicationInfo malformed = app(10003, "example.malformed");
        malformed.packageName = null;
        ApplicationInfo labelFailure = new ApplicationInfo(app(10004, "example.hidden")) {
            @Override public CharSequence loadLabel(PackageManager pm) {
                throw new SecurityException("Injected vendor label restriction");
            }
        };
        packages.candidates = Arrays.asList(packages.local, malformed, labelFailure, packages.workOnly);
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        field(manager, "context", new ContextWrapper(target) {
            @Override public PackageManager getPackageManager() { return packages; }
        });
        field(manager, "multiUserSupport", false);
        field(manager, "ownUID", 10000);
        for (int attempt = 0; attempt < 2; attempt++) {
            if (attempt == 1) {
                packages.packagesWithoutInternet.add(packages.local.packageName);
            }
            List<ApplicationData> result = manager.getInstalledApps();
            Set<Integer> uids = new HashSet<>();
            for (ApplicationData row : result) {
                uids.add(row.getUid());
                if (row.getUid() == 10001) {
                    assertEquals(attempt == 0, row.getHasInternetPermission());
                }
                if (row.getUid() == 10004) {
                    assertTrue(row.getNames().contains("example.hidden"));
                }
            }
            assertTrue(uids.containsAll(Arrays.asList(10001, 10002, 10004)));
            assertFalse(uids.contains(10003));
            assertTrue("Successful discovery must retain built-in entries", uids.contains(-1));
            assertTrue("Repeated per-app failure must not poison completeness", manager.isAppsListComplete());
        }
        assertEquals(2, Collections.frequency(packages.permissionsSeen, packages.local.packageName));
    }

    @Test public void noDiscoveredAppsDoesNotAddBuiltInSystemEntries() throws Exception {
        InstalledApplicationsManager manager = manager();
        Packages packages = packages();
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        field(manager, "context", new ContextWrapper(target) {
            @Override public PackageManager getPackageManager() { return packages; }
        });
        field(manager, "multiUserSupport", false);
        field(manager, "ownUID", 10000);
        field(manager, "installedAppNamesStorage", new InstalledAppNamesStorage(Dispatchers.getUnconfined(),
                () -> { throw new AssertionError("Unexpected app discovery"); }));
        Field finished = InstalledApplicationsManager.class.getDeclaredField("captivePortalUidSearchingFinished");
        finished.setAccessible(true);
        boolean savedFinished = finished.getBoolean(null);
        try {
            for (int scenario = 0; scenario < 3; scenario++) {
                if (scenario == 0) {
                    packages.candidates = Collections.emptyList();
                } else if (scenario == 1) {
                    packages.candidates = Collections.singletonList(app(10000, "example.own"));
                } else {
                    packages.candidates = null;
                    packages.rejectCurrent = true;
                }
                assertTrue("Empty discovery must stay visibly empty", manager.getInstalledApps().isEmpty());
                assertFalse(manager.isAppsListComplete());
            }
        } finally {
            finished.setBoolean(null, savedFinished);
        }
    }

    @Test public void profileDiscoveryFailureStillReturnsACompleteCurrentProfileList() throws Exception {
        InstalledApplicationsManager manager = manager();
        Packages packages = packages();
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        field(manager, "context", new ContextWrapper(target) {
            @Override public Context getApplicationContext() { return this; }
            @Override public int checkPermission(String permission, int pid, int uid) {
                if ("android.permission.INTERACT_ACROSS_USERS".equals(permission)) {
                    return PackageManager.PERMISSION_GRANTED;
                }
                return super.checkPermission(permission, pid, uid);
            }
            @Override public PackageManager getPackageManager() { return packages; }
            @Override public Object getSystemService(String name) {
                if (Context.USER_SERVICE.equals(name)) {
                    throw new SecurityException("Injected profile-list denial");
                }
                return super.getSystemService(name);
            }
        });
        field(manager, "multiUserSupport", true);
        field(manager, "ownUID", 10000);
        List<ApplicationData> result = manager.getInstalledApps();
        boolean found = false;
        for (ApplicationData row : result) {
            if (row.getUid() == 10001) {
                found = true;
                break;
            }
        }
        assertTrue(found);
        assertTrue(manager.isAppsListComplete());
        assertEquals(0, packages.flagsSeen.get(0) & MATCH_ANY_USER);
    }

    @Test public void permissionFailureKeepsTheAppAndLaterPackages() throws Exception {
        InstalledApplicationsManager manager = manager();
        field(manager, "ownUID", 10000);
        Packages packages = packages();
        packages.rejectPermissions = true;
        load(manager, packages, false);
        cachePermissions(manager, packages, packages.local, packages.local);
        Map<Integer, UserHandle> profiles = new LinkedHashMap<>();
        profiles.put(10, user(10));
        Map<Integer, ApplicationData> rows = new HashMap<>();
        addProfiles(manager, packages, profiles, rows, profile -> Arrays.asList(
                app(1010001, "example.local"), app(1010002, "example.after")));
        assertTrue(rows.get(1010001).getHasInternetPermission());
        assertNotNull(rows.get(1010002));
        assertEquals(Collections.singletonList(packages.local.packageName), packages.permissionsSeen);
        assertTrue(manager.isAppsListComplete());
    }

    @Test public void badProfileAppDoesNotSkipTheRestOfItsProfile() throws Exception {
        InstalledApplicationsManager manager = manager();
        field(manager, "ownUID", 10000);
        Packages packages = packages();
        load(manager, packages, false);
        ApplicationInfo bad = app(1010002, "example.bad");
        bad.packageName = null;
        Map<Integer, UserHandle> profiles = new LinkedHashMap<>();
        profiles.put(10, user(10));
        Map<Integer, ApplicationData> rows = new HashMap<>();
        addProfiles(manager, packages, profiles, rows, profile -> Arrays.asList(
                app(1010001, "example.before"), bad, app(1010003, "example.after")));
        assertEquals(new HashSet<>(Arrays.asList(1010001, 1010003)), rows.keySet());
        assertTrue(manager.isAppsListComplete());
    }

    @Test public void explicitCrossUserCandidates() throws Exception {
        InstalledApplicationsManager manager = manager();
        Packages packages = packages();
        assertEquals(Collections.singletonList(packages.local), load(manager, packages, false));
        assertEquals(0, packages.flagsSeen.get(0) & MATCH_ANY_USER);
        assertEquals(Arrays.asList(packages.local, packages.workOnly), load(manager, packages, true));
        assertNotEquals(0, packages.flagsSeen.get(1) & MATCH_ANY_USER);
        assertTrue(manager.isAppsListComplete());
    }

    @Test public void deniedQueryFallbackAndRecovery() throws Exception {
        InstalledApplicationsManager manager = manager();
        Packages packages = packages();
        packages.rejectCrossUser = true;
        assertEquals(Collections.singletonList(packages.local), load(manager, packages, true));
        assertTrue(manager.isAppsListComplete());
        assertEquals(2, packages.flagsSeen.size());
        assertNotEquals(0, packages.flagsSeen.get(0) & MATCH_ANY_USER);
        assertEquals(0, packages.flagsSeen.get(1) & MATCH_ANY_USER);
        packages.rejectCrossUser = false;
        assertEquals(2, load(manager, packages, true).size());
        assertTrue(manager.isAppsListComplete());
    }

    @Test public void systemUidAndCurrentProfile() throws Exception {
        InstalledApplicationsManager manager = manager();
        field(manager, "ownUID", 10001);
        Packages packages = packages();
        packages.owners.put(1001000, new String[]{"android"});
        Map<Integer, ApplicationData> found = discover(manager, packages, app(1000, "android"), 0, 10);
        assertEquals(Collections.singletonList(1001000), packages.uidsSeen);
        assertEquals("android", found.get(1001000).getPack());
        assertEquals(10, found.get(1001000).getUser());
    }

    @Test public void secondaryProfileDiscovery() throws Exception {
        InstalledApplicationsManager manager = manager();
        field(manager, "ownUID", 1010001);
        Packages packages = packages();
        packages.owners.put(10002, new String[]{"example.work"});
        packages.owners.put(1110002, new String[]{"example.work"});
        Map<Integer, ApplicationData> found = discover(manager, packages,
                app(1010002, "example.work"), 0, 10, 11);
        assertEquals(Arrays.asList(10002, 1110002), packages.uidsSeen);
        assertEquals(2, found.size());
        assertEquals(0, found.get(10002).getUser());
        assertEquals(11, found.get(1110002).getUser());
    }

    @Test public void overflowAndMissingOwners() throws Exception {
        InstalledApplicationsManager manager = manager();
        field(manager, "ownUID", 10001);
        Packages packages = packages();
        load(manager, packages, false);
        assertTrue(discover(manager, packages, app(10002, "example.local"), Integer.MAX_VALUE).isEmpty());
        assertTrue(packages.uidsSeen.isEmpty());
        assertTrue(manager.isAppsListComplete());
        packages.owners.put(1010002, new String[0]);
        assertTrue(discover(manager, packages, app(10002, "example.local"), 10, 11).isEmpty());
    }

    @Test public void ownerDenialCompleteness() throws Exception {
        InstalledApplicationsManager manager = manager();
        field(manager, "ownUID", 10001);
        Packages packages = packages();
        packages.rejectOwner = true;
        load(manager, packages, false);
        assertTrue(discover(manager, packages, app(10002, "example.local"), 10).isEmpty());
        assertTrue(manager.isAppsListComplete());
        field(manager, "crossUserQueriesAllowed", true);
        assertTrue(discover(manager, packages, app(10002, "example.local"), 10).isEmpty());
        assertTrue(manager.isAppsListComplete());
    }

    @Test public void ownerDenialSkipsOnlyThatProfilesFallbackAndKeepsLauncherDiscovery() throws Exception {
        InstalledApplicationsManager manager = manager();
        field(manager, "ownUID", 10000);
        Packages packages = packages();
        load(manager, packages, false);
        packages.deniedOwnerProfiles.add(10);
        packages.owners.put(1110001, new String[]{"example.first"});
        packages.owners.put(1110002, new String[]{"example.second"});

        assertNotNull(discover(manager, packages, app(10001, "example.first"), 10, 11).get(1110001));
        assertNotNull(discover(manager, packages, app(10002, "example.second"), 10, 11).get(1110002));
        assertEquals(Arrays.asList(1010001, 1110001, 1110002), packages.uidsSeen);

        Map<Integer, ApplicationData> rows = new HashMap<>();
        addProfiles(manager, packages, Collections.singletonMap(10, user(10)), rows,
                profile -> Collections.singletonList(app(1018888, "example.work.only")));
        assertNotNull("Owner denial must not disable independent launcher enumeration", rows.get(1018888));
        assertTrue(manager.isAppsListComplete());
    }

    @Test public void ownerDenialIsForgottenForTheNextScan() throws Exception {
        InstalledApplicationsManager manager = manager();
        field(manager, "ownUID", 10000);
        Packages packages = packages();
        packages.rejectOwner = true;
        assertTrue(discover(manager, packages, packages.local, 10).isEmpty());
        assertTrue(discover(manager, packages, packages.workOnly, 10).isEmpty());
        assertEquals(Collections.singletonList(1010001), packages.uidsSeen);

        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        field(manager, "context", new ContextWrapper(target) {
            @Override public PackageManager getPackageManager() { return packages; }
        });
        field(manager, "multiUserSupport", false);
        assertFalse(manager.getInstalledApps().isEmpty());
        packages.rejectOwner = false;
        packages.owners.put(1010001, new String[]{packages.local.packageName});
        assertNotNull(discover(manager, packages, packages.local, 10).get(1010001));
        assertEquals(Arrays.asList(1010001, 1010001), packages.uidsSeen);
    }

    @Test public void absentOwnerDoesNotDisableLaterQueriesInTheProfile() throws Exception {
        InstalledApplicationsManager manager = manager();
        field(manager, "ownUID", 10000);
        Packages packages = packages();
        assertTrue(discover(manager, packages, packages.local, 10).isEmpty());
        packages.owners.put(1010002, new String[]{packages.workOnly.packageName});
        assertNotNull(discover(manager, packages, packages.workOnly, 10).get(1010002));
        assertEquals(Arrays.asList(1010001, 1010002), packages.uidsSeen);
    }

    @Test public void metadataDenialKeepsSuccessfulOwnershipFallbackComplete() throws Exception {
        Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 26);
        InstalledApplicationsManager manager = manager(true);
        field(manager, "ownUID", 10000);
        field(manager, "crossUserQueriesAllowed", true);
        Packages packages = packages();
        ApplicationInfo source = app(10001, "example.foreign");
        source.enabled = false;
        packages.owners.put(1010001, new String[]{source.packageName});
        load(manager, packages, false);
        ApplicationData row = discover(manager, packages, source, 10).get(1010001);
        assertNotNull(row);
        assertFalse(row.getDisabled());
        assertEquals(10, row.getUser());
        assertTrue("Optional metadata denial must not invalidate confirmed ownership",
                manager.isAppsListComplete());

        packages.owners.clear();
        assertTrue(discover(manager, packages, source, 10).isEmpty());
        assertTrue("A successful owner query may confirm absence", manager.isAppsListComplete());

        packages.rejectOwner = true;
        assertTrue(discover(manager, packages, source, 10).isEmpty());
        assertTrue("Per-package owner denial must not invalidate enumeration", manager.isAppsListComplete());
    }

    @Test public void ownershipFallbackDoesNotRepairEarlierIncompleteScan() throws Exception {
        Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 26);
        InstalledApplicationsManager manager = manager(true);
        field(manager, "ownUID", 10000);
        field(manager, "crossUserQueriesAllowed", true);
        Packages packages = packages();
        packages.rejectCrossUser = true;
        packages.rejectCurrent = true;
        load(manager, packages, true);
        assertFalse(manager.isAppsListComplete());
        packages.owners.put(1010001, new String[]{"example.foreign"});
        assertNotNull(discover(manager, packages, app(10001, "example.foreign"), 10).get(1010001));
        assertFalse("Fallback must preserve earlier enumeration failure", manager.isAppsListComplete());
    }

    private static UserHandle user(int id) {
        // Public parcel API also works on API 23, before getUserHandleForUid was public.
        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeInt(id);
            parcel.setDataPosition(0);
            return UserHandle.CREATOR.createFromParcel(parcel);
        } finally {
            parcel.recycle();
        }
    }

    private static void addProfiles(InstalledApplicationsManager manager, Packages packages,
                                    Map<Integer, UserHandle> profiles, Map<Integer, ApplicationData> rows,
                                    Function1<UserHandle, List<ApplicationInfo>> query) throws Exception {
        Method method = InstalledApplicationsManager.class.getDeclaredMethod("addProfileApplications",
                Map.class, PackageManager.class, Map.class, Function1.class);
        method.setAccessible(true);
        method.invoke(manager, profiles, packages, rows, query);
    }

    @Test public void launcherFindsWorkOnlyPackageWithoutCrossUserPermission() throws Exception {
        InstalledApplicationsManager manager = manager();
        field(manager, "ownUID", 10000);
        Packages packages = packages();
        assertEquals(Collections.singletonList(packages.local), load(manager, packages, false));
        field(manager, "crossUserQueriesAllowed", false);
        Map<Integer, ApplicationData> rows = new HashMap<>();
        rows.put(10001, new ApplicationData("Local", "example.local", 10001));
        List<UserHandle> queried = new ArrayList<>();
        addProfiles(manager, packages, Collections.singletonMap(10, user(10)), rows, profile -> {
            queried.add(profile);
            return Collections.singletonList(app(1018888, "example.work.only"));
        });
        assertEquals(Collections.singletonList(user(10)), queried);
        assertEquals(2, rows.size());
        assertEquals("example.work.only", rows.get(1018888).getPack());
        assertEquals(10, rows.get(1018888).getUser());
        assertFalse(rows.get(1018888).getActive());
        assertNull(rows.get(1018888).getIcon());
        assertTrue("Direct enumeration must not need a guessed UID owner", packages.uidsSeen.isEmpty());
        assertTrue(manager.isAppsListComplete());
    }

    @Test public void launcherDeduplicatesActivitiesAndMergesSharedUidPackages() throws Exception {
        InstalledApplicationsManager manager = manager();
        field(manager, "ownUID", 10000);
        Packages packages = packages();
        load(manager, packages, false);
        ApplicationInfo disabled = app(1010001, "example.long.disabled");
        disabled.enabled = false;
        ApplicationInfo enabled = app(1010001, "example.a");
        enabled.flags |= ApplicationInfo.FLAG_SYSTEM;
        Map<Integer, ApplicationData> rows = new HashMap<>();
        rows.put(1010001, new ApplicationData("Existing", "example.existing", 1010001));
        addProfiles(manager, packages, Collections.singletonMap(10, user(10)), rows,
                profile -> Arrays.asList(disabled, disabled, enabled, enabled));
        assertEquals(1, rows.size());
        ApplicationData row = rows.get(1010001);
        assertEquals("example.a", row.getPack());
        assertEquals(new HashSet<>(Arrays.asList("Existing", disabled.packageName, enabled.packageName)), row.getNames());
        assertTrue(row.getSystem());
        assertFalse(row.getDisabled());
        assertTrue("Foreign-only packages must not use the current-profile permission query",
                packages.permissionsSeen.isEmpty());
    }

    @Test public void launcherSkipsOwnProfileWrongUidsAndUninstalledRecords() throws Exception {
        InstalledApplicationsManager manager = manager();
        field(manager, "ownUID", 10000);
        Packages packages = packages();
        load(manager, packages, false);
        ApplicationInfo removed = app(1010002, "example.removed");
        removed.flags = ApplicationInfo.FLAG_HAS_CODE | ApplicationInfo.FLAG_STOPPED;
        ApplicationInfo disabled = app(1010003, "example.disabled");
        disabled.enabled = false;
        Map<Integer, UserHandle> profiles = new LinkedHashMap<>();
        profiles.put(0, user(0));
        profiles.put(10, user(10));
        List<UserHandle> queried = new ArrayList<>();
        Map<Integer, ApplicationData> rows = new HashMap<>();
        addProfiles(manager, packages, profiles, rows, profile -> {
            queried.add(profile);
            return Arrays.asList(app(10001, "example.wrong.profile"), app(-1, "example.invalid"), removed, disabled);
        });
        assertEquals(Collections.singletonList(user(10)), queried);
        assertEquals(Collections.singleton(1010003), rows.keySet());
        assertTrue(rows.get(1010003).getDisabled());
        assertTrue(packages.permissionsSeen.isEmpty());
    }

    @Test public void launcherFailureKeepsOtherProfilesAndExistingRows() throws Exception {
        for (boolean denied : Arrays.asList(true, false)) {
            InstalledApplicationsManager manager = manager();
            field(manager, "ownUID", 10000);
            field(manager, "crossUserQueriesAllowed", true);
            Packages packages = packages();
            load(manager, packages, false);
            Map<Integer, UserHandle> profiles = new LinkedHashMap<>();
            profiles.put(10, user(10));
            profiles.put(11, user(11));
            Map<Integer, ApplicationData> rows = new HashMap<>();
            ApplicationData existing = new ApplicationData("Existing", "example.existing", 1010001);
            rows.put(existing.getUid(), existing);
            addProfiles(manager, packages, profiles, rows, profile -> {
                if (profile.equals(user(10))) {
                    if (denied) throw new SecurityException("Injected launcher denial");
                    throw new IllegalStateException("Injected launcher service failure");
                }
                return Collections.singletonList(app(1118888, "example.other.profile"));
            });
            assertSame(existing, rows.get(existing.getUid()));
            assertNotNull(rows.get(1118888));
            assertTrue("An unavailable profile must not invalidate discovered apps",
                    manager.isAppsListComplete());
        }
    }

    @Test public void launcherSuccessDoesNotRepairEarlierEnumerationFailure() throws Exception {
        InstalledApplicationsManager manager = manager();
        field(manager, "ownUID", 10000);
        Packages packages = packages();
        packages.rejectCrossUser = true;
        packages.rejectCurrent = true;
        load(manager, packages, true);
        Map<Integer, ApplicationData> rows = new HashMap<>();
        addProfiles(manager, packages, Collections.singletonMap(10, user(10)), rows,
                profile -> Collections.singletonList(app(1018888, "example.work.only")));
        assertNotNull(rows.get(1018888));
        assertFalse(manager.isAppsListComplete());
    }

    @SuppressWarnings("unchecked")
    @Test public void realLauncherQueryWorksForCurrentProfile() throws Exception {
        InstalledApplicationsManager manager = new InstalledApplicationsManager.Builder().build();
        Method query = InstalledApplicationsManager.class.getDeclaredMethod("queryProfileApplications", UserHandle.class);
        query.setAccessible(true);
        List<ApplicationInfo> rows = (List<ApplicationInfo>) query.invoke(manager, android.os.Process.myUserHandle());
        assertFalse("The device should expose at least its launcher", rows.isEmpty());
        int ownUser = android.os.Process.myUid() / 100000;
        for (ApplicationInfo info : rows) assertEquals(ownUser, info.uid / 100000);
    }

    @SuppressWarnings("unchecked")
    private static List<ApplicationData> scan(ApplicationInfo... candidates) throws Exception {
        return scan(packages(), candidates);
    }

    private static List<ApplicationData> scan(Packages packages, ApplicationInfo... candidates) throws Exception {
        InstalledApplicationsManager manager = manager();
        packages.candidates = Arrays.asList(candidates);
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        field(manager, "context", new ContextWrapper(target) {
            @Override public PackageManager getPackageManager() { return packages; }
        });
        field(manager, "ownUID", 10000);
        field(manager, "multiUserSupport", false);
        field(manager, "installedAppNamesStorage", new InstalledAppNamesStorage(Dispatchers.getUnconfined(),
                () -> { throw new AssertionError("Unexpected app discovery"); }));
        Field finished = InstalledApplicationsManager.class.getDeclaredField("captivePortalUidSearchingFinished");
        finished.setAccessible(true);
        Field portals = InstalledApplicationsManager.class.getDeclaredField("portalUids");
        portals.setAccessible(true);
        boolean savedFinished = finished.getBoolean(null);
        Set<Integer> portalUids = (Set<Integer>) portals.get(null);
        Set<Integer> savedPortals = new HashSet<>(portalUids);
        try {
            List<ApplicationData> rows = new ArrayList<>();
            for (ApplicationData row : manager.getInstalledApps()) {
                if (row.getPack().startsWith("example.")) rows.add(row);
            }
            assertTrue(manager.isAppsListComplete());
            return rows;
        } finally {
            finished.setBoolean(null, savedFinished);
            portalUids.clear();
            portalUids.addAll(savedPortals);
        }
    }

    @Test public void uninstalledStoppedRecordsAreExcludedButDisabledAppsRemain() throws Exception {
        ApplicationInfo removed = app(10001, "example.removed");
        removed.flags &= ~ApplicationInfo.FLAG_INSTALLED;
        removed.flags |= ApplicationInfo.FLAG_STOPPED;
        ApplicationInfo disabled = app(10002, "example.disabled");
        disabled.enabled = false;
        ApplicationInfo stopped = app(10003, "example.stopped");
        stopped.flags |= ApplicationInfo.FLAG_STOPPED;
        List<ApplicationData> rows = scan(removed, disabled, stopped);
        assertEquals(2, rows.size());
        for (ApplicationData row : rows) {
            assertFalse(row.getArchived());
            assertEquals(row.getPack().equals("example.disabled"), row.getDisabled());
            assertEquals(row.getDisabled(), TorAppData.mapToTorAppData(row).getDisabled());
        }
    }

    @Test public void excludedLocalCandidatesDoNotLoadLabels() throws Exception {
        int[] labelReads = {0};
        ApplicationInfo removed = new ApplicationInfo(app(10001, "example.removed")) {
            @Override public CharSequence loadLabel(PackageManager pm) {
                labelReads[0]++;
                return super.loadLabel(pm);
            }
        };
        removed.flags &= ~ApplicationInfo.FLAG_INSTALLED;
        List<ApplicationData> rows = scan(removed, app(10002, "example.installed"));
        assertEquals(0, labelReads[0]);
        assertEquals(1, rows.size());
        assertEquals("example.installed", rows.get(0).getPack());
    }

    @Test public void sharedUidIgnoresUninstalledNamesAndMergesDisabledStateInEitherOrder() throws Exception {
        ApplicationInfo removed = app(10001, "example.a");
        removed.flags &= ~ApplicationInfo.FLAG_INSTALLED;
        removed.flags |= ApplicationInfo.FLAG_STOPPED;
        ApplicationInfo disabled = app(10001, "example.disabled");
        disabled.enabled = false;
        ApplicationInfo enabled = app(10001, "example.enabled");
        for (List<ApplicationInfo> order : Arrays.asList(Arrays.asList(removed, disabled, enabled),
                Arrays.asList(enabled, disabled, removed))) {
            ApplicationData row = scan(order.toArray(new ApplicationInfo[0])).get(0);
            assertFalse(row.getDisabled());
            assertFalse(row.getNames().contains("example.a"));
            assertEquals(2, row.getNames().size());
        }
        assertTrue(scan(disabled).get(0).getDisabled());
    }

    @Test public void foreignOwnershipDoesNotCopyLocalDisabledOrStoppedState() throws Exception {
        InstalledApplicationsManager manager = manager();
        field(manager, "ownUID", 10000);
        Packages packages = packages();
        ApplicationInfo source = app(10001, "example.foreign");
        source.flags = ApplicationInfo.FLAG_HAS_CODE | ApplicationInfo.FLAG_STOPPED;
        source.enabled = false;
        packages.owners.put(1010001, new String[]{source.packageName});
        ApplicationData row = discover(manager, packages, source, 10).get(1010001);
        assertNotNull(row);
        assertFalse(row.getArchived());
        assertFalse(row.getDisabled());
        assertEquals(10, row.getUser());
        packages.owners.put(1010001, new String[]{"example.sibling"});
        assertTrue(discover(manager, packages, source, 10).isEmpty());
    }

    @Test public void matchingForeignRecordUsesItsOwnStateAndRejectsUninstalledRecord() throws Exception {
        InstalledApplicationsManager manager = manager();
        field(manager, "ownUID", 10000);
        Packages packages = packages();
        ApplicationInfo foreign = app(1010001, "example.foreign");
        foreign.enabled = false;
        assertTrue(discover(manager, packages, foreign, 10).get(1010001).getDisabled());
        foreign.flags &= ~ApplicationInfo.FLAG_INSTALLED;
        foreign.flags |= ApplicationInfo.FLAG_STOPPED;
        assertTrue(discover(manager, packages, foreign, 10).isEmpty());
    }

    private static ApplicationInfo archived(int uid, String name) throws Exception {
        ApplicationInfo info = app(uid, name);
        info.flags &= ~ApplicationInfo.FLAG_INSTALLED;
        info.enabled = false;
        ApplicationInfo.class.getField("isArchived").setBoolean(info, true);
        return info;
    }

    @Test public void confirmedArchiveIsIncludedWithArchiveLabelState() throws Exception {
        Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 35);
        ApplicationData row = scan(archived(10001, "example.archived")).get(0);
        assertTrue(row.getArchived());
        assertFalse(row.getDisabled());
        assertTrue(TorAppData.mapToTorAppData(row).getArchived());
    }

    @SdkSuppress(minSdkVersion = 35)
    @Test public void archivedPermissionQueryUsesLongFlagsAndPreservesUnavailableFallback() throws Exception {
        for (int scenario = 0; scenario < 4; scenario++) {
            Packages packages = packages();
            ApplicationInfo archive = archived(10001, "example.archived");
            packages.archivedPackages.add(archive.packageName);
            if (scenario != 0) {
                packages.packagesWithoutInternet.add(archive.packageName);
            }
            packages.rejectArchivedPermissions = scenario == 2;
            if (scenario == 3) {
                packages.packagesWithUnavailablePermissions.add(archive.packageName);
            }
            ApplicationData row = scan(packages, archive).get(0);
            assertTrue(row.getArchived());
            assertEquals("Unavailable permission metadata must keep the existing fallback",
                    scenario != 1, row.getHasInternetPermission());
            assertEquals(Collections.singletonList(PackageManager.GET_PERMISSIONS
                    | PackageManager.MATCH_ARCHIVED_PACKAGES), packages.permissionFlagsSeen);
        }
    }

    @Test public void installedPermissionQueryKeepsExistingFlags() throws Exception {
        Packages packages = packages();
        packages.packagesWithoutInternet.add(packages.local.packageName);
        ApplicationData row = scan(packages, packages.local).get(0);
        assertFalse(row.getHasInternetPermission());
        assertEquals(Collections.singletonList((long) PackageManager.GET_PERMISSIONS), packages.permissionFlagsSeen);
    }

    @Test public void archiveAndDisabledSharedUidStatusIsOrderIndependent() throws Exception {
        Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 35);
        ApplicationInfo archive = archived(10001, "example.archived");
        ApplicationInfo enabled = app(10001, "example.enabled");
        ApplicationInfo disabled = app(10001, "example.disabled");
        disabled.enabled = false;
        for (ApplicationInfo[] order : Arrays.asList(new ApplicationInfo[]{archive, enabled},
                new ApplicationInfo[]{enabled, archive})) {
            ApplicationData row = scan(order).get(0);
            assertFalse(row.getArchived());
            assertFalse(row.getDisabled());
        }
        ApplicationData disabledRow = scan(archive, disabled).get(0);
        assertFalse(disabledRow.getArchived());
        assertTrue(disabledRow.getDisabled());
        assertTrue(scan(archive, archived(10001, "example.other")).get(0).getArchived());
    }
}
