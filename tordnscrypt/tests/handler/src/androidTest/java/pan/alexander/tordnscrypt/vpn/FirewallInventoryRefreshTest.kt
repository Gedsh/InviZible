package pan.alexander.tordnscrypt.vpn

import pan.alexander.tordnscrypt.utils.apps.InstalledAppsTestDependencies

import pan.alexander.tordnscrypt.utils.apps.InstalledAppMapper
import pan.alexander.tordnscrypt.utils.apps.InstalledAppsPolicy
import androidx.preference.PreferenceManager
import pan.alexander.tordnscrypt.utils.apps.MetadataMappingProbe
import pan.alexander.tordnscrypt.utils.apps.AndroidInstalledAppsDataSource
import pan.alexander.tordnscrypt.data.apps.InstalledAppsRepositoryImpl
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsRepository
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsSnapshot
import pan.alexander.tordnscrypt.domain.apps.InstalledApp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.Before
import org.junit.After
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.App
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import pan.alexander.tordnscrypt.settings.firewall.FirewallViewModel
import pan.alexander.tordnscrypt.settings.tor_apps.ApplicationData
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.*
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class FirewallInventoryRefreshTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = App.instance

    private var savedMode: OperationMode? = null

    @Before fun isolateServiceUpdates() {
        savedMode = ModulesStatus.getInstance().mode
        ModulesStatus.getInstance().mode = OperationMode.PROXY_MODE
    }

    @After fun restoreMode() {
        ModulesStatus.getInstance().mode = savedMode
    }

    // API 23-compatible package ownership fixture.
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private class Fixture {
        val owners = mutableMapOf<Int, Array<String>>()
        var reconcile = false
        var rejectOwners = false
        private val policyContext = object : android.content.ContextWrapper(App.instance) {
            override fun getPackageManager(): android.content.pm.PackageManager =
                object : android.test.mock.MockPackageManager() {
                    override fun getPackagesForUid(uid: Int): Array<String>? {
                        if (rejectOwners) {
                            throw SecurityException("Injected owner lookup failure")
                        }
                        return owners[uid]
                    }
                }
        }
        private val policy by lazy {
            InstalledAppsPolicy(policyContext,
                preferences,
                PreferenceManager.getDefaultSharedPreferences(App.instance),
                InstalledAppsTestDependencies.inventory())
        }
        val appsPolicy = dagger.Lazy { policy }
        var apps = listOf(ApplicationData("Old", "example.app", 10001, hasInternetPermission = true))
        var fail = false
        var interrupt = false
        var complete = true
        var progress: ApplicationData? = null
        var entered: CountDownLatch? = null
        var release: CountDownLatch? = null
        val loads = AtomicInteger()
        var mappingProbe: MetadataMappingProbe? = null
        val saved = mutableMapOf<String, Set<String>>()
        val preferences = Proxy.newProxyInstance(PreferenceRepository::class.java.classLoader,
            arrayOf(PreferenceRepository::class.java)) { _, method, args ->
            when (method.name) {
                "getBoolPreference" -> false
                "getStringSetPreference" -> saved[args[0]]?.toMutableSet() ?: mutableSetOf<String>()
                "setStringSetPreference" -> {
                    @Suppress("UNCHECKED_CAST")
                    saved[args[0] as String] = (args[1] as Set<String>).toSet()
                    null
                }
                else -> error("Unexpected preference call: ${method.name}")
            }
        } as PreferenceRepository
        private inner class Source : AndroidInstalledAppsDataSource(policyContext, appsPolicy) {
            override fun shouldRetainCachedApp(app: InstalledApp) =
                !reconcile || super.shouldRetainCachedApp(app)

            override fun onComplete(apps: List<InstalledApp>, removedCachedUids: List<Int>,
                                    scopeChanged: Boolean, updateRules: Boolean) {
                if (reconcile) {
                    policy.reconcile(InstalledAppMapper.fromInstalledApp(apps), scopeChanged, removedCachedUids)
                }
            }
            override fun load(listener: InstalledAppsRepository.Listener?): InstalledAppsSnapshot {
                loads.incrementAndGet()
                if (interrupt) {
                    throw InterruptedException("Injected interrupted scan")
                }
                entered?.countDown()
                check(release?.await(10, TimeUnit.SECONDS) != false)
                progress?.let { listener?.onAppAdded(InstalledAppMapper.fromApplicationData(it)) }
                if (fail) {
                    throw IllegalStateException("Inventory unavailable")
                }
                val metadata = InstalledAppMapper.fromApplicationData(apps)
                mappingProbe?.let { probe -> metadata.forEach { probe.watch(it) } }
                return InstalledAppsSnapshot(metadata, complete)
            }
            override fun profiles() = listOf(android.os.Process.myUserHandle())
        }
        val inventory = InstalledAppsRepositoryImpl(Source())
    }

    private fun awaitLoad(model: FirewallViewModel) {
        val task = FirewallViewModel::class.java.getDeclaredField("loadTask")
            .apply { isAccessible = true }.get(model) as Job
        runBlocking { withTimeout(15_000) { task.join() } }
        instrumentation.waitForIdleSync()
    }

    private fun model(f: Fixture, store: ViewModelStore,
                      dispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default): FirewallViewModel {
        val result = FirewallViewModel(dagger.Lazy { f.preferences }, dispatcher,
            app.daggerComponent.getPathVars(), dagger.Lazy { f.inventory },
            f.appsPolicy)
        instrumentation.runOnMainSync {
            ViewModelProvider(store, object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = result as T
            })[FirewallViewModel::class.java]
        }
        return result
    }

    private class QueuedDispatcher : kotlinx.coroutines.CoroutineDispatcher() {
        val tasks = java.util.concurrent.LinkedBlockingQueue<Runnable>()
        override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
            tasks.add(block)
        }

        fun runNext() {
            val worker = Thread(requireNotNull(tasks.poll(5, TimeUnit.SECONDS)))
            worker.start()
            worker.join(5000)
            assertFalse("Inventory computation must finish", worker.isAlive)
        }
    }

    private fun finishQueuedLoad(model: FirewallViewModel, dispatcher: QueuedDispatcher) {
        val task = FirewallViewModel::class.java.getDeclaredField("loadTask")
            .apply { isAccessible = true }.get(model) as Job
        val deadline = android.os.SystemClock.uptimeMillis() + 10_000
        while (task.isActive && android.os.SystemClock.uptimeMillis() < deadline) {
            instrumentation.waitForIdleSync()
            if (dispatcher.tasks.isNotEmpty()) {
                dispatcher.runNext()
            } else {
                Thread.yield()
            }
        }
        assertFalse("Queued inventory load must finish", task.isActive)
        awaitLoad(model)
    }

    @Test fun delayedInitialCacheCannotReplaceANewerPublicationOrItsEdits() {
        val f = Fixture()
        f.inventory.getApplications(null)
        val dispatcher = QueuedDispatcher()
        val store = ViewModelStore()
        val model = model(f, store, dispatcher)
        try {
            instrumentation.runOnMainSync { model.getDeviceApps() }
            instrumentation.runOnMainSync {
                // Cache mapping posts its old result while this main-thread callback is held.
                dispatcher.runNext()
                f.apps = listOf(ApplicationData("New", "example.new", 10002, hasInternetPermission = true))
                f.inventory.invalidate()
                f.inventory.refreshApplications(null)
                androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(app)
                    .sendBroadcastSync(android.content.Intent(AndroidInstalledAppsDataSource.INVENTORY_PUBLISHED))
                model.appsCompleteSet.first { it.applicationData.uid == 10002 }.allowWifi = true
            }
            finishQueuedLoad(model, dispatcher)
            instrumentation.runOnMainSync {
                assertTrue(model.appsCompleteSet.first { it.applicationData.uid == 10002 }.allowWifi)
                assertFalse(model.appsCompleteSet.any { it.applicationData.uid == 10001 })
            }
        } finally {
            instrumentation.runOnMainSync { store.clear() }
            while (dispatcher.tasks.isNotEmpty()) {
                dispatcher.runNext()
            }
        }
    }

    @Test fun delayedUnversionedFailureCannotClearANewerPublicationOrItsEdits() {
        val f = Fixture()
        val dispatcher = QueuedDispatcher()
        val store = ViewModelStore()
        val model = model(f, store, dispatcher)
        try {
            instrumentation.runOnMainSync { model.getDeviceApps() }
            finishQueuedLoad(model, dispatcher)
            f.interrupt = true
            instrumentation.runOnMainSync { model.getDeviceApps(false) }
            instrumentation.runOnMainSync {
                // The interrupted scan returns revision -1 and queues its continuation.
                dispatcher.runNext()
                f.interrupt = false
                f.apps = listOf(ApplicationData("New", "example.new", 10002, hasInternetPermission = true))
                f.inventory.invalidate()
                f.inventory.refreshApplications(null)
                androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(app)
                    .sendBroadcastSync(android.content.Intent(AndroidInstalledAppsDataSource.INVENTORY_PUBLISHED))
                model.appsCompleteSet.first { it.applicationData.uid == 10002 }.allowWifi = true
            }
            finishQueuedLoad(model, dispatcher)
            instrumentation.runOnMainSync {
                assertTrue(model.isInventoryComplete)
                assertTrue(model.appsCompleteSet.first { it.applicationData.uid == 10002 }.allowWifi)
            }
        } finally {
            instrumentation.runOnMainSync { store.clear() }
            while (dispatcher.tasks.isNotEmpty()) {
                dispatcher.runNext()
            }
        }
    }

    @Test fun clearingViewModelInterruptsAnOngoingInventoryScan() {
        val f = Fixture()
        f.entered = CountDownLatch(1)
        f.release = CountDownLatch(1)
        val store = ViewModelStore()
        val model = model(f, store)
        try {
            instrumentation.runOnMainSync { model.getDeviceApps() }
            assertTrue(f.entered!!.await(5, TimeUnit.SECONDS))
            val task = FirewallViewModel::class.java.getDeclaredField("loadTask")
                .apply { isAccessible = true }.get(model) as Job
            instrumentation.runOnMainSync { store.clear() }
            runBlocking { withTimeout(3_000) { task.join() } }
            assertTrue(task.isCancelled)
            assertNull(f.inventory.getCachedApplications())
        } finally {
            f.release!!.countDown()
            instrumentation.runOnMainSync { store.clear() }
        }
    }

    @Test fun cacheIsDisplayedAndRemainsEditableWhileTheFullRefreshIsBlocked() {
        val f = Fixture()
        val probe = MetadataMappingProbe()
        f.mappingProbe = probe
        f.inventory.getApplications(null)
        f.entered = CountDownLatch(1)
        f.release = CountDownLatch(1)
        val store = ViewModelStore()
        val model = model(f, store)
        try {
            instrumentation.runOnMainSync { model.getDeviceApps() }
            assertTrue(f.entered!!.await(5, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                assertTrue(model.isInventoryComplete)
                assertEquals(4, model.appsCompleteSet.size)
                assertTrue(model.appsCompleteSet.all { it.applicationData.icon == null })
                model.appsCompleteSet.first { it.applicationData.uid == 10001 }.allowWifi = true
            }
            assertTrue("Cached metadata must be mapped", probe.reads.get() > 0)
            assertEquals("Cached mapping must stay off the main thread", 0, probe.mainThreadReads.get())
            probe.reset()
            f.apps = listOf(ApplicationData("Renamed", "example.app", 10001,
                hasInternetPermission = true), ApplicationData("Added", "example.new", 10002,
                hasInternetPermission = true))
            f.release!!.countDown()
            awaitLoad(model)
            assertTrue("Refreshed metadata must be mapped", probe.reads.get() > 0)
            assertEquals("Refresh mapping must stay off the main thread", 0, probe.mainThreadReads.get())
            instrumentation.runOnMainSync {
                val edited = model.appsCompleteSet.first { it.applicationData.uid == 10001 }
                assertEquals("Renamed", edited.applicationData.toString())
                assertTrue(edited.allowWifi)
                assertTrue(model.isFirewallChangesSavingRequired())
                assertEquals(5, model.appsCompleteSet.size)
            }
        } finally {
            f.release!!.countDown()
            instrumentation.runOnMainSync { store.clear() }
        }
    }

    @Test fun unchangedRefreshDoesNotRepublishRowsAndRotationDoesNotRescan() {
        val f = Fixture()
        val store = ViewModelStore()
        val model = model(f, store)
        try {
            instrumentation.runOnMainSync { model.getDeviceApps() }
            awaitLoad(model)
            val version = model.itemsVersion
            val row = model.appsCompleteSet.first()
            instrumentation.runOnMainSync {
                model.screenStopped(true)
                model.refreshOnEntry()
            }
            assertEquals(1, f.loads.get())
            instrumentation.runOnMainSync {
                model.screenStopped(false)
                model.refreshOnEntry()
            }
            awaitLoad(model)
            assertEquals(2, f.loads.get())
            assertEquals(version, model.itemsVersion)
            assertSame(row, model.appsCompleteSet.first())
        } finally {
            instrumentation.runOnMainSync { store.clear() }
        }
    }

    @Test fun savedSelectionChangesReplaceRowsWithoutMetadataChanges() {
        val keys = listOf(APPS_ALLOW_LAN_PREF, APPS_ALLOW_WIFI_PREF, APPS_ALLOW_GSM_PREF,
            APPS_ALLOW_ROAMING, APPS_ALLOW_VPN)
        for ((selectedIndex, key) in keys.withIndex()) {
            val f = Fixture()
            val store = ViewModelStore()
            val model = model(f, store)
            try {
                instrumentation.runOnMainSync { model.getDeviceApps() }
                awaitLoad(model)
                val original = model.appsCompleteSet.first { it.applicationData.uid == 10001 }
                instrumentation.runOnMainSync {
                    f.saved[key] = setOf("10001")
                    model.getDeviceApps(false)
                }
                awaitLoad(model)
                val updated = model.appsCompleteSet.first { it.applicationData.uid == 10001 }
                assertNotSame(original, updated)
                val selected = listOf(updated.allowLan, updated.allowWifi, updated.allowGsm,
                    updated.allowRoaming, updated.allowVPN)
                assertEquals(keys.indices.map { it == selectedIndex }, selected)
                instrumentation.runOnMainSync { model.getDeviceApps(false) }
                awaitLoad(model)
                assertSame(updated, model.appsCompleteSet.first { it.applicationData.uid == 10001 })
            } finally {
                instrumentation.runOnMainSync { store.clear() }
            }
        }
    }

    @Test fun partialRefreshRetainsSyntheticSystemIdentitiesInAnotherProfile() {
        val f = Fixture()
        f.reconcile = true
        val first = f.apps.single()
        f.apps = listOf(first, ApplicationData("System", "system", 101000))
        f.inventory.getApplications(null)
        f.complete = false
        f.apps = listOf(first)

        val refreshed = f.inventory.refreshApplications(null)

        assertTrue(refreshed.complete)
        assertEquals(listOf(10001, 101000), refreshed.apps.map { it.uid })
    }

    @Test fun partialRefreshRetainsArchivedAndHiddenOwnersWhenLookupIsEmpty() {
        for (archived in listOf(false, true)) {
            for (owners in listOf<Array<String>?>(null, emptyArray())) {
                val f = Fixture()
                f.reconcile = true
                f.apps = listOf(f.apps.single().copy(archived = archived))
                f.inventory.getApplications(null)
                f.saved[APPS_ALLOW_WIFI_PREF] = setOf("10001")
                f.saved[UNLOCK_APPS] = setOf("10001")
                if (owners != null) {
                    f.owners[10001] = owners
                }
                f.complete = false
                f.apps = emptyList()

                val refreshed = f.inventory.refreshApplications(null)

                assertTrue(refreshed.complete)
                assertEquals(listOf(10001), refreshed.apps.map { it.uid })
                assertEquals(archived, refreshed.apps.single().archived)
                assertEquals(setOf("10001"), f.saved[APPS_ALLOW_WIFI_PREF])
                assertEquals(setOf("10001"), f.saved[UNLOCK_APPS])
            }
        }
    }

    @Test fun partialRefreshRetainsCachedOwnersWhenOwnershipCannotBeRead() {
        val f = Fixture()
        f.reconcile = true
        f.inventory.getApplications(null)
        f.saved[APPS_ALLOW_WIFI_PREF] = setOf("10001")
        f.rejectOwners = true
        f.complete = false
        f.apps = emptyList()

        val refreshed = f.inventory.refreshApplications(null)

        assertTrue(refreshed.complete)
        assertEquals(listOf(10001), refreshed.apps.map { it.uid })
        assertEquals(setOf("10001"), f.saved[APPS_ALLOW_WIFI_PREF])
    }

    @Test fun partialRefreshCanRemoveTheLastConfirmedStaleOwner() {
        val f = Fixture()
        f.reconcile = true
        f.inventory.getApplications(null)
        f.saved[APPS_ALLOW_WIFI_PREF] = setOf("10001")
        f.owners[10001] = arrayOf("example.replacement")
        f.complete = false
        f.apps = emptyList()

        val refreshed = f.inventory.refreshApplications(null)

        assertFalse(refreshed.complete)
        assertTrue(refreshed.apps.isEmpty())
        assertTrue(f.inventory.getCachedApplications()!!.apps.isEmpty())
        assertFalse(f.inventory.getCachedApplications()!!.complete)
        assertEquals(emptySet<String>(), f.saved[APPS_ALLOW_WIFI_PREF])
    }

    @Test fun emptyRefreshClearsStaleRowsAndDisablesSaving() {
        val f = Fixture()
        f.reconcile = true
        f.saved[APPS_ALLOW_WIFI_PREF] = setOf("10001")
        val store = ViewModelStore()
        val model = model(f, store)
        try {
            instrumentation.runOnMainSync { model.getDeviceApps() }
            awaitLoad(model)
            f.owners[10001] = arrayOf("example.replacement")
            f.apps = emptyList()
            f.complete = false
            instrumentation.runOnMainSync { model.getDeviceApps(false) }
            awaitLoad(model)
            instrumentation.runOnMainSync {
                assertFalse(model.isInventoryComplete)
                assertTrue(model.appsCompleteSet.isEmpty())
                assertFalse(model.isFirewallChangesSavingRequired())
                model.saveFirewallChanges()
                assertEquals(emptySet<String>(), f.saved[APPS_ALLOW_WIFI_PREF])
            }
            val loads = f.loads.get()
            assertFalse(f.inventory.getApplications(null).complete)
            assertTrue("Empty snapshots must not suppress another scan", f.loads.get() > loads)
        } finally {
            instrumentation.runOnMainSync { store.clear() }
        }
    }

    @Test fun partialRefreshRetainsAConfirmedSharedUidOwner() {
        val f = Fixture()
        f.reconcile = true
        f.inventory.getApplications(null)
        f.saved[APPS_ALLOW_WIFI_PREF] = setOf("10001")
        f.owners[10001] = arrayOf("example.app", "example.sibling")
        f.complete = false
        f.apps = emptyList()

        val refreshed = f.inventory.refreshApplications(null)

        assertTrue(refreshed.complete)
        assertEquals(listOf(10001), refreshed.apps.map { it.uid })
        assertEquals(setOf("10001"), f.saved[APPS_ALLOW_WIFI_PREF])
    }

    @Test fun partialRefreshDoesNotRetainAnUnobservedRecycledUid() {
        for (uid in listOf(10001, 1010001)) {
            val f = Fixture()
            f.reconcile = true
            f.apps = listOf(
                ApplicationData("First", "example.first", uid, hasInternetPermission = true),
                ApplicationData("Second", "example.second", 10002, hasInternetPermission = true)
            )
            f.inventory.getApplications(null)
            f.saved[APPS_ALLOW_WIFI_PREF] = setOf(uid.toString(), "10002")
            f.saved[UNLOCK_APPS] = setOf(uid.toString())
            f.owners[uid] = arrayOf("example.replacement")
            f.complete = false
            f.apps = f.apps.filter { it.uid == 10002 }

            val refreshed = f.inventory.refreshApplications(null)

            assertTrue(refreshed.complete)
            assertEquals(listOf(10002), refreshed.apps.map { it.uid })
            assertEquals(listOf(10002), f.inventory.getCachedApplications()!!.apps.map { it.uid })
            assertEquals(setOf("10002"), f.saved[APPS_ALLOW_WIFI_PREF])
            assertEquals(emptySet<String>(), f.saved[UNLOCK_APPS])
        }
    }

    @Test fun partialRefreshMergesNewRowsAndKeepsEditsSaveable() {
        val f = Fixture()
        val first = f.apps.single()
        f.apps = listOf(first, ApplicationData("Hidden", "example.hidden", 10002,
            hasInternetPermission = true))
        f.saved[APPS_ALLOW_WIFI_PREF] = setOf("110001")
        val store = ViewModelStore()
        val model = model(f, store)
        try {
            instrumentation.runOnMainSync { model.getDeviceApps() }
            awaitLoad(model)
            instrumentation.runOnMainSync {
                model.appsCompleteSet.first { it.applicationData.uid == 10001 }.allowWifi = true
            }
            f.complete = false
            f.apps = listOf(ApplicationData("Added", "example.added", 10003,
                hasInternetPermission = true))
            instrumentation.runOnMainSync { model.getDeviceApps(false) }
            awaitLoad(model)
            instrumentation.runOnMainSync {
                assertTrue(model.isInventoryComplete)
                assertTrue(model.appsCompleteSet.map { it.applicationData.uid }
                    .containsAll(listOf(10001, 10002, 10003)))
                assertTrue(model.isFirewallChangesSavingRequired())
                model.saveFirewallChanges()
                assertEquals(setOf("10001", "110001"), f.saved[APPS_ALLOW_WIFI_PREF])
            }
        } finally {
            instrumentation.runOnMainSync { store.clear() }
        }
    }

    @Test fun failedRefreshKeepsTheCompleteSnapshotAndUnsavedEdits() {
        val f = Fixture()
        f.inventory.getApplications(null)
        f.fail = true
        val store = ViewModelStore()
        val model = model(f, store)
        try {
            instrumentation.runOnMainSync { model.getDeviceApps() }
            awaitLoad(model)
            instrumentation.runOnMainSync {
                assertTrue(model.isInventoryComplete)
                assertEquals(4, model.appsCompleteSet.size)
                model.appsCompleteSet.first { it.applicationData.uid == 10001 }.allowWifi = true
                assertTrue(model.isFirewallChangesSavingRequired())
            }
        } finally {
            instrumentation.runOnMainSync { store.clear() }
        }
    }
    @Test fun savingEditsPreservesHiddenRulesAndNewPolicyForUntouchedRows() {
        val f = Fixture()
        f.saved[APPS_ALLOW_WIFI_PREF] = setOf("110001")
        val store = ViewModelStore()
        val model = model(f, store)
        try {
            instrumentation.runOnMainSync { model.getDeviceApps() }
            awaitLoad(model)
            instrumentation.runOnMainSync {
                assertFalse(model.isFirewallChangesSavingRequired())
                f.saved[APPS_ALLOW_GSM_PREF] = setOf("10001", "110001")
                model.appsCompleteSet.first { it.applicationData.uid == 10001 }.allowWifi = true
                model.saveFirewallChanges()
                assertEquals(setOf("10001", "110001"), f.saved[APPS_ALLOW_WIFI_PREF])
                assertEquals(setOf("10001", "110001"), f.saved[APPS_ALLOW_GSM_PREF])
                assertFalse(model.isFirewallChangesSavingRequired())
            }
        } finally {
            instrumentation.runOnMainSync { store.clear() }
        }
    }

    @Test fun confirmedSharedOwnerPreservesEditsAcrossRefreshAndSavingAnOlderRow() {
        for (refreshScreen in listOf(false, true)) {
            val f = Fixture()
            f.reconcile = true
            f.owners[10001] = arrayOf("example.first", "example.second")
            f.apps = listOf(ApplicationData("First", "example.first", 10001, hasInternetPermission = true))
            val store = ViewModelStore()
            val model = model(f, store)
            try {
                instrumentation.runOnMainSync { model.getDeviceApps() }
                awaitLoad(model)
                instrumentation.runOnMainSync {
                    model.appsCompleteSet.first { it.applicationData.uid == 10001 }.allowWifi = true
                }
                f.apps = listOf(ApplicationData("Second", "example.second", 10001, hasInternetPermission = true))
                if (refreshScreen) {
                    instrumentation.runOnMainSync { model.getDeviceApps(false) }
                    awaitLoad(model)
                } else {
                    f.inventory.refreshApplications(null)
                }
                instrumentation.runOnMainSync {
                    assertTrue(model.appsCompleteSet.first { it.applicationData.uid == 10001 }.allowWifi)
                    model.saveFirewallChanges()
                    assertEquals(setOf("10001"), f.saved[APPS_ALLOW_WIFI_PREF])
                }
            } finally {
                instrumentation.runOnMainSync { store.clear() }
            }
        }
    }

    @Test fun vpnBypassFollowsConfirmedSiblingsButNotAPackageThatChangesUid() {
        val f = Fixture()
        f.reconcile = true
        f.owners[10001] = arrayOf("example.first", "example.second")
        f.saved[APPS_BYPASS_VPN] = setOf("example.first")
        val unrelated = ApplicationData("Unrelated", "example.unrelated", 10002,
            hasInternetPermission = true)
        f.apps = listOf(ApplicationData("First", "example.first", 10001,
            hasInternetPermission = true), unrelated)
        val store = ViewModelStore()
        val model = model(f, store)
        try {
            instrumentation.runOnMainSync {
                ModulesStatus.getInstance().mode = OperationMode.VPN_MODE
                model.getDeviceApps()
            }
            awaitLoad(model)
            instrumentation.runOnMainSync {
                assertTrue(model.appsCompleteSet.first { it.applicationData.uid == 10001 }.bypassVPN)
                assertFalse(model.appsCompleteSet.first { it.applicationData.uid == 10002 }.bypassVPN)
            }
            val sibling = ApplicationData("Second", "example.second", 10001,
                hasInternetPermission = true)
            f.apps = listOf(sibling, unrelated)
            instrumentation.runOnMainSync { model.getDeviceApps(false) }
            awaitLoad(model)
            instrumentation.runOnMainSync {
                assertTrue("The saved sibling still bypasses this UID",
                    model.appsCompleteSet.first { it.applicationData.uid == 10001 }.bypassVPN)
            }

            f.owners[10001] = arrayOf("example.second")
            f.owners[10003] = arrayOf("example.first")
            f.apps = listOf(sibling, unrelated, ApplicationData("Moved", "example.first", 10003,
                hasInternetPermission = true))
            instrumentation.runOnMainSync { model.getDeviceApps(false) }
            awaitLoad(model)
            instrumentation.runOnMainSync {
                assertFalse(model.appsCompleteSet.first { it.applicationData.uid == 10001 }.bypassVPN)
                assertTrue(model.appsCompleteSet.first { it.applicationData.uid == 10003 }.bypassVPN)
                assertEquals(setOf("example.first"), f.saved[APPS_BYPASS_VPN])
            }
        } finally {
            instrumentation.runOnMainSync { store.clear() }
        }
    }

    @Test fun publishedInventoryDiscardsTheWholeBatchOnlyWhenAnEditedAppDisappears() {
        checkPublishedInventoryEdits(deliverBroadcast = true)
    }

    @Test fun checkingForUnsavedChangesAlsoReconcilesAPublicationNotYetDelivered() {
        checkPublishedInventoryEdits(deliverBroadcast = false)
    }

    private fun checkPublishedInventoryEdits(deliverBroadcast: Boolean) {
        for (editMissingApp in listOf(false, true)) {
            val f = Fixture()
            f.apps = f.apps + ApplicationData("Second", "example.second", 10002, hasInternetPermission = true)
            val store = ViewModelStore()
            val model = model(f, store)
            try {
                instrumentation.runOnMainSync { model.getDeviceApps() }
                awaitLoad(model)
                instrumentation.runOnMainSync {
                    model.appsCompleteSet.first { it.applicationData.uid == 10001 }.allowWifi = true
                    model.appsCompleteSet.first { it.applicationData.uid == 10002 }.allowWifi = editMissingApp
                }
                f.inventory.invalidate()
                f.apps = f.apps.take(1)
                f.inventory.refreshApplications(null)
                instrumentation.runOnMainSync {
                    if (deliverBroadcast) {
                        androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(app)
                            .sendBroadcastSync(android.content.Intent(AndroidInstalledAppsDataSource.INVENTORY_PUBLISHED))
                        assertFalse(model.appsCompleteSet.any { it.applicationData.uid == 10002 })
                    }
                    assertEquals(!editMissingApp, model.isFirewallChangesSavingRequired())
                    assertFalse(model.appsCompleteSet.any { it.applicationData.uid == 10002 })
                    assertEquals(!editMissingApp, model.appsCompleteSet.first {
                        it.applicationData.uid == 10001 }.allowWifi)
                    model.saveFirewallChanges()
                    assertEquals(if (editMissingApp) emptySet<String>() else setOf("10001"),
                        f.saved[APPS_ALLOW_WIFI_PREF] ?: emptySet<String>())
                    assertEquals(2, f.loads.get())
                }
            } finally {
                instrumentation.runOnMainSync { store.clear() }
            }
        }
    }

    @Test fun savingAnOldScreenDoesNotOverrideReusedUidPermissions() {
        val f = Fixture()
        f.reconcile = true
        val store = ViewModelStore()
        val model = model(f, store)
        try {
            instrumentation.runOnMainSync { model.getDeviceApps() }
            awaitLoad(model)
            f.apps = listOf(ApplicationData("Replacement", "example.replacement", 10001,
                hasInternetPermission = true))
            f.inventory.refreshApplications(null)
            instrumentation.runOnMainSync {
                model.appsCompleteSet.first { it.applicationData.uid == 10001 }.allowWifi = true
                model.saveFirewallChanges()
                assertTrue(f.saved[APPS_ALLOW_WIFI_PREF].isNullOrEmpty())
            }
        } finally {
            instrumentation.runOnMainSync { store.clear() }
        }
    }

    @Test fun reenableEmptyFilterKeepsProgressHidden() {
        val f = Fixture()
        val store = ViewModelStore()
        val model = model(f, store)
        try {
            instrumentation.runOnMainSync {
                model.appsCompleteSet.add(pan.alexander.tordnscrypt.settings.firewall.FirewallAppModel(
                    f.apps.first(), false, false, false, false, false, false))
                val fragment = pan.alexander.tordnscrypt.settings.firewall.FirewallFragment()
                val type = fragment.javaClass
                type.getDeclaredField("viewModel\$delegate").apply { isAccessible = true }
                    .set(fragment, lazyOf(model))
                val context = android.view.ContextThemeWrapper(app, pan.alexander.tordnscrypt.R.style.AppTheme)
                val binding = pan.alexander.tordnscrypt.databinding.FragmentFirewallBinding
                    .inflate(android.view.LayoutInflater.from(context))
                type.getDeclaredField("_binding").apply { isAccessible = true }.set(fragment, binding)
                val preferences = Proxy.newProxyInstance(PreferenceRepository::class.java.classLoader,
                    arrayOf(PreferenceRepository::class.java)) { _, method, _ ->
                    when (method.name) {
                        "getStringSetPreference" -> hashSetOf<String>()
                        "getBoolPreference" -> false
                        "setStringSetPreference", "setBoolPreference" -> null
                        else -> error("Unexpected preference call: ${method.name}")
                    }
                } as PreferenceRepository
                fragment.preferenceRepository = dagger.Lazy { preferences }
                val adapter = pan.alexander.tordnscrypt.settings.firewall.adapter.FirewallAdapter(
                    context, context.getSharedPreferences("empty-filter-test", android.content.Context.MODE_PRIVATE),
                    preferences, dagger.Lazy { f.inventory }, { true }, {}, {}, {}, {}, {}, {})
                try {
                    // The inventory is loaded, but the current filter matches no rows.
                    type.getDeclaredField("firewallAdapter").apply { isAccessible = true }.set(fragment, adapter)
                    type.getDeclaredField("renderedItemsVersion").apply { isAccessible = true }
                        .setLong(fragment, model.itemsVersion)
                    type.getDeclaredField("preparingApps").apply { isAccessible = true }.setBoolean(fragment, false)
                    type.getDeclaredMethod("disableFirewall").apply { isAccessible = true }.invoke(fragment)
                    type.getDeclaredMethod("enableFirewall").apply { isAccessible = true }.invoke(fragment)
                    assertEquals(android.view.View.GONE, binding.pbFirewallApp.visibility)
                    assertEquals(0, f.loads.get())
                } finally {
                    adapter.close()
                }
            }
        } finally {
            instrumentation.runOnMainSync { store.clear() }
        }
    }

    @Test fun incompleteReadyStateClearsTheFragmentsDisplayedProgressRows() {
        val f = Fixture()
        val store = ViewModelStore()
        val model = model(f, store)
        try {
            instrumentation.runOnMainSync {
                val fragment = pan.alexander.tordnscrypt.settings.firewall.FirewallFragment()
                val type = fragment.javaClass
                androidx.fragment.app.Fragment::class.java.getDeclaredField("mFragmentManager")
                    .apply { isAccessible = true }
                    .set(fragment, androidx.fragment.app.FragmentActivity().supportFragmentManager)
                type.getDeclaredField("viewModel\$delegate").apply { isAccessible = true }
                    .set(fragment, lazyOf(model))
                val context = android.view.ContextThemeWrapper(app, pan.alexander.tordnscrypt.R.style.AppTheme)
                val binding = pan.alexander.tordnscrypt.databinding.FragmentFirewallBinding
                    .inflate(android.view.LayoutInflater.from(context))
                type.getDeclaredField("_binding").apply { isAccessible = true }.set(fragment, binding)
                @Suppress("UNCHECKED_CAST")
                val displayed = type.getDeclaredField("appsCurrentSet").apply { isAccessible = true }
                    .get(fragment) as MutableSet<pan.alexander.tordnscrypt.settings.firewall.FirewallAppModel>
                displayed.add(pan.alexander.tordnscrypt.settings.firewall.FirewallAppModel(
                    f.apps.first(), false, false, false, false, false, false))
                type.getDeclaredMethod("firewallReady").apply { isAccessible = true }.invoke(fragment)
                assertTrue("An empty final inventory must clear the fragment as well as the ViewModel",
                    displayed.isEmpty())
            }
        } finally {
            instrumentation.runOnMainSync { store.clear() }
        }
    }

    @Test fun finalIncompleteResultReplacesProgressAndEmptyResultClearsIt() {
        for (empty in listOf(false, true)) {
            val f = Fixture()
            f.complete = false
            f.progress = ApplicationData("Progress", "example.progress", 10003, hasInternetPermission = true)
            f.apps = if (empty) emptyList() else listOf(
                ApplicationData("First", "example.first", 10001, hasInternetPermission = true),
                ApplicationData("Last", "example.last", 10002, hasInternetPermission = true))
            f.saved[APPS_ALLOW_WIFI_PREF] = setOf("10003")
            val store = ViewModelStore()
            val model = model(f, store)
            try {
                instrumentation.runOnMainSync { model.getDeviceApps() }
                awaitLoad(model)
                instrumentation.runOnMainSync {
                    assertEquals(!empty, model.isInventoryComplete)
                    assertFalse(model.appsCompleteSet.any { it.applicationData.uid == 10003 })
                    if (empty) {
                        assertTrue(model.appsCompleteSet.isEmpty())
                    } else {
                        assertTrue(model.appsCompleteSet.map { it.applicationData.uid }
                            .containsAll(listOf(10001, 10002)))
                    }
                    model.saveFirewallChanges()
                    assertEquals(setOf("10003"), f.saved[APPS_ALLOW_WIFI_PREF])
                }
            } finally {
                instrumentation.runOnMainSync { store.clear() }
            }
        }
    }

    @Test fun repeatedPartialScansAllowSavingVisibleRules() {
        val f = Fixture()
        f.complete = false
        val store = ViewModelStore()
        val model = model(f, store)
        try {
            repeat(2) {
                instrumentation.runOnMainSync {
                    model.onAppAdded(f.apps.first())
                    model.getDeviceApps(it == 0)
                }
                awaitLoad(model)
                instrumentation.runOnMainSync {
                    assertTrue(model.isInventoryComplete)
                    model.appsCompleteSet.first { it.applicationData.uid == 10001 }.allowWifi = true
                    if (it == 0) {
                        assertTrue(model.isFirewallChangesSavingRequired())
                    }
                    model.saveFirewallChanges()
                    assertEquals(setOf("10001"), f.saved[APPS_ALLOW_WIFI_PREF])
                }
            }
        } finally {
            instrumentation.runOnMainSync { store.clear() }
        }
    }

}
