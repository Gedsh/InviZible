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

    private class Fixture {
        private val policy by lazy {
            InstalledAppsPolicy(App.instance,
                App.instance.daggerComponent.getPreferenceRepository().get(),
                PreferenceManager.getDefaultSharedPreferences(App.instance),
                InstalledAppsTestDependencies.inventory())
        }
        val appsPolicy = dagger.Lazy { policy }
        var apps = listOf(ApplicationData("Old", "example.app", 10001, hasInternetPermission = true))
        var fail = false
        var complete = true
        var entered: CountDownLatch? = null
        var release: CountDownLatch? = null
        val loads = AtomicInteger()
        var mappingProbe: MetadataMappingProbe? = null
        val saved = mutableMapOf<String, Set<String>>()
        val preferences = Proxy.newProxyInstance(PreferenceRepository::class.java.classLoader,
            arrayOf(PreferenceRepository::class.java)) { _, method, args ->
            when (method.name) {
                "getStringSetPreference" -> saved[args[0]]?.toMutableSet() ?: mutableSetOf<String>()
                "setStringSetPreference" -> {
                    @Suppress("UNCHECKED_CAST")
                    saved[args[0] as String] = (args[1] as Set<String>).toSet()
                    null
                }
                else -> error("Unexpected preference call: ${method.name}")
            }
        } as PreferenceRepository
        private inner class Source : AndroidInstalledAppsDataSource(App.instance, appsPolicy) {
            override fun onComplete(apps: List<InstalledApp>, scopeChanged: Boolean, updateRules: Boolean) {}
            override fun load(listener: InstalledAppsRepository.Listener?): InstalledAppsSnapshot {
                loads.incrementAndGet()
                entered?.countDown()
                check(release?.await(10, TimeUnit.SECONDS) != false)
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

    private fun model(f: Fixture, store: ViewModelStore): FirewallViewModel {
        val result = FirewallViewModel(dagger.Lazy { f.preferences }, Dispatchers.Default,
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

    @Test fun savingAnOldScreenDoesNotOverrideReusedUidPermissions() {
        val f = Fixture()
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

    @Test fun repeatedIncompleteScansNeverEnableSavingPartialRules() {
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
                    assertFalse(model.isInventoryComplete)
                    model.appsCompleteSet.first().allowWifi = true
                    assertFalse(model.isFirewallChangesSavingRequired())
                    model.saveFirewallChanges()
                    assertTrue(f.saved.isEmpty())
                }
            }
        } finally {
            instrumentation.runOnMainSync { store.clear() }
        }
    }

}
