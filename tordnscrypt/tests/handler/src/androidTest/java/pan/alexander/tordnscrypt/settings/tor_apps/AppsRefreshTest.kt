package pan.alexander.tordnscrypt.settings.tor_apps

import pan.alexander.tordnscrypt.utils.apps.InstalledAppsTestDependencies

import pan.alexander.tordnscrypt.utils.apps.AndroidInstalledAppsDataSource
import pan.alexander.tordnscrypt.data.apps.InstalledAppsRepositoryImpl
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentHostCallback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.App
import pan.alexander.tordnscrypt.settings.tor_apps.TorAppData.Companion.mapToTorAppData
import pan.alexander.tordnscrypt.utils.apps.InstalledApplicationsManager
import pan.alexander.tordnscrypt.utils.apps.InstalledAppsPolicy
import androidx.preference.PreferenceManager
import pan.alexander.tordnscrypt.utils.apps.BlockedInventory
import pan.alexander.tordnscrypt.utils.apps.MetadataMappingProbe
import pan.alexander.tordnscrypt.utils.apps.InstalledAppMapper
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsRepository
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsSnapshot
import pan.alexander.tordnscrypt.utils.executors.CoroutineExecutor
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.APPS_DIRECT_UDP
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.APPS_BYPASS_VPN
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class AppsRefreshTest {
    private val policy by lazy {
        InstalledAppsPolicy(App.instance, App.instance.daggerComponent.getPreferenceRepository().get(),
            PreferenceManager.getDefaultSharedPreferences(App.instance),
            InstalledAppsTestDependencies.inventory())
    }
    private val appsPolicy = dagger.Lazy { policy }
    private class HostActivity(context: Context) : FragmentActivity() {
        init { attachBaseContext(context) }
        // This host is not attached to a window; older Android inflates Toast views locally.
        override fun getSystemService(name: String): Any? =
            if (name == Context.WINDOW_SERVICE) baseContext.getSystemService(name)
            else super.getSystemService(name)
    }

    private fun field(fragment: UnlockTorAppsFragment, name: String, value: Any) {
        UnlockTorAppsFragment::class.java.getDeclaredField(name).apply { isAccessible = true }.set(fragment, value)
    }

    @Test fun stopDuringFailedRefresh() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = App.instance
        val modules = ModulesStatus.getInstance()
        val mode = modules.mode
        val saved = mutableMapOf<String, Set<String>>()
        val repository = Proxy.newProxyInstance(
            PreferenceRepository::class.java.classLoader, arrayOf(PreferenceRepository::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getStringSetPreference" -> saved[args[0]]?.toMutableSet() ?: mutableSetOf<String>()
                "setStringSetPreference" -> {
                    @Suppress("UNCHECKED_CAST")
                    saved[args[0] as String] = (args[1] as Set<String>).toSet()
                    null
                }
                else -> error("Unexpected call ${method.name}")
            }
        } as PreferenceRepository
        val edited = ApplicationData("Edited", "example.edited", 12345, null, false, true, false, false, false, 0)
            .mapToTorAppData().apply { torifyApp = true; directUdp = true; excludeFromAll = true }
        BlockedInventory().use { scan ->
            val scope = CoroutineScope(SupervisorJob() + scan.dispatcher)
            val fragment = UnlockTorAppsFragment().apply {
                appsRepository = InstalledAppsRepositoryImpl(AndroidInstalledAppsDataSource(App.instance, appsPolicy))
                installedAppsPolicy = appsPolicy
                executor = CoroutineExecutor(scope, CoroutineExceptionHandler { _, error -> throw AssertionError(error) })
                preferenceRepository = dagger.Lazy { repository }
                defaultPreferences = dagger.Lazy { app.getSharedPreferences("tor-app-refresh-test", Context.MODE_PRIVATE) }
                handler = dagger.Lazy { Handler(Looper.getMainLooper()) }
                savedAppsUnlockWhenSearch = CopyOnWriteArrayList(listOf(edited))
                unlockAppsStr = "tor-refresh-selection-test"
            }
            field(fragment, "setUnlockApps", hashSetOf<String>())
            field(fragment, "setDirectUdpApps", hashSetOf<String>())
            field(fragment, "setVpnBypassApps", hashSetOf<String>())
            field(fragment, "appsListComplete", true)
            val refresh = UnlockTorAppsFragment::class.java.getDeclaredMethod(
                "getDeviceApps", Set::class.java, Boolean::class.javaPrimitiveType
            ).apply { isAccessible = true }
            val task = UnlockTorAppsFragment::class.java.getDeclaredField("refreshTask").apply { isAccessible = true }
            val notifications = AtomicInteger()
            val owner = object : LifecycleOwner {
                val registry = LifecycleRegistry(this)
                override val lifecycle: Lifecycle get() = registry
            }
            try {
                instrumentation.runOnMainSync {
                    modules.mode = OperationMode.PROXY_MODE
                    val activity = HostActivity(app)
                    val host = object : FragmentHostCallback<FragmentActivity>(activity, Handler(Looper.getMainLooper()), 0) {
                        override fun onGetHost() = activity
                    }
                    Fragment::class.java.getDeclaredField("mHost").apply { isAccessible = true }.set(fragment, host)
                    Fragment::class.java.getDeclaredField("mFragmentManager").apply { isAccessible = true }
                        .set(fragment, activity.supportFragmentManager)
                    owner.registry.currentState = Lifecycle.State.CREATED
                    activity.supportFragmentManager.setFragmentResultListener(
                        UnlockTorAppsFragment.SETTINGS_CHANGED, owner
                    ) { _, _ -> notifications.incrementAndGet() }
                    refresh.invoke(fragment, Collections.emptySet<String>(), false)
                }
                scan.awaitScan()
                instrumentation.runOnMainSync {
                    fragment.onStop()
                    assertEquals(setOf("12345"), saved[fragment.unlockAppsStr])
                    assertEquals(setOf("12345"), saved[APPS_DIRECT_UDP])
                    assertEquals(setOf("example.edited"), saved[APPS_BYPASS_VPN])
                    assertEquals("A stopped firewall must not receive the result yet", 0, notifications.get())
                }
                scan.failScan()
                runBlocking { withTimeout(10_000) { (task.get(fragment) as Job).join() } }
                instrumentation.waitForIdleSync()
                instrumentation.runOnMainSync {
                    assertSame(edited, fragment.appsUnlock.single())
                    fragment.onStop()
                    assertEquals(setOf("12345"), saved[fragment.unlockAppsStr])
                    assertEquals(setOf("example.edited"), saved[APPS_BYPASS_VPN])
                    // Saving again without edits must not lose the notification from the first stop.
                    owner.registry.currentState = Lifecycle.State.STARTED
                    assertEquals("Returning must deliver the pending settings change", 1, notifications.get())
                    owner.registry.currentState = Lifecycle.State.CREATED
                    owner.registry.currentState = Lifecycle.State.STARTED
                    assertEquals("A consumed notification must not refresh twice", 1, notifications.get())
                }
            } finally {
                scope.cancel()
                instrumentation.runOnMainSync {
                    modules.mode = mode
                    owner.registry.currentState = Lifecycle.State.DESTROYED
                    fragment.handler.get().removeCallbacksAndMessages(null)
                }
            }
        }
    }

    @Test fun cachedAndRefreshedModelsAreMappedOffMainThread() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = App.instance
        val probe = MetadataMappingProbe()
        fun snapshot(name: String) = InstalledAppsSnapshot(listOf(probe.watch(
            InstalledAppMapper.fromApplicationData(ApplicationData(name, "example.app", 10001,
                hasInternetPermission = true))
        )), true)
        val cached = snapshot("Cached")
        val refreshed = snapshot("Refreshed")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val fragment = UnlockTorAppsFragment().apply {
            appsRepository = object : InstalledAppsRepository {
                override fun invalidate() = error("Unexpected invalidation")
                override fun getVersion(): Long = error("Unexpected version lookup")
                override fun getApplications(listener: InstalledAppsRepository.Listener?) = cached
                override fun getApplicationsForRules() = cached
                override fun getCachedApplications() = cached
                override fun refreshApplications(listener: InstalledAppsRepository.Listener?): InstalledAppsSnapshot {
                    entered.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    return refreshed
                }
            }
            executor = app.daggerComponent.getCoroutineExecutor()
            preferenceRepository = app.daggerComponent.getPreferenceRepository()
            defaultPreferences = dagger.Lazy { app.getSharedPreferences("tor-app-refresh-test", Context.MODE_PRIVATE) }
            handler = dagger.Lazy { Handler(Looper.getMainLooper()) }
            unlockAppsStr = "tor-mapping-test"
        }
        field(fragment, "setUnlockApps", hashSetOf<String>())
        val load = UnlockTorAppsFragment::class.java.getDeclaredMethod(
            "getDeviceApps", Set::class.java, Boolean::class.javaPrimitiveType
        ).apply { isAccessible = true }
        val task = UnlockTorAppsFragment::class.java.getDeclaredField("task").apply { isAccessible = true }
        try {
            instrumentation.runOnMainSync { load.invoke(fragment, emptySet<String>(), true) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            assertEquals("Cached", fragment.appsUnlock.single().names.single())
            assertTrue(probe.reads.get() > 0)
            assertEquals("Cached mapping must stay off the main thread", 0, probe.mainThreadReads.get())
            probe.reset()
            release.countDown()
            runBlocking { withTimeout(10_000) { (task.get(fragment) as Job).join() } }
            instrumentation.waitForIdleSync()
            assertEquals("Refreshed", fragment.appsUnlock.single().names.single())
            assertTrue(probe.reads.get() > 0)
            assertEquals("Refresh mapping must stay off the main thread", 0, probe.mainThreadReads.get())
        } finally {
            release.countDown()
            runBlocking { withTimeout(10_000) { (task.get(fragment) as? Job)?.join() } }
            instrumentation.runOnMainSync { fragment.handler.get().removeCallbacksAndMessages(null) }
        }
    }

    @Test fun refreshKeepsFilteredEdits() {
        checkRefresh(false)
    }

    @Test fun refreshUpdatesAppStateAndKeepsFilteredEdits() {
        checkRefresh(true)
    }

    private fun checkRefresh(staleState: Boolean) {
        val app = App.instance
        val component = app.daggerComponent
        val data = InstalledApplicationsManager.Builder().build().getInstalledApps()
            .first { it.hasInternetPermission && it.uid >= android.os.Process.FIRST_APPLICATION_UID }
        val edited = (if (staleState) data.copy(archived = !data.archived, disabled = !data.disabled) else data)
            .mapToTorAppData().apply {
            torifyApp = true
            directUdp = true
            excludeFromAll = true
        }
        val fragment = UnlockTorAppsFragment().apply {
            appsRepository = InstalledAppsRepositoryImpl(AndroidInstalledAppsDataSource(App.instance, appsPolicy))
            installedAppsPolicy = appsPolicy
            executor = component.getCoroutineExecutor()
            preferenceRepository = component.getPreferenceRepository()
            defaultPreferences = dagger.Lazy { app.getSharedPreferences("tor-app-refresh-test", Context.MODE_PRIVATE) }
            handler = dagger.Lazy { Handler(Looper.getMainLooper()) }
            // A filtered list is empty while the backing list retains edited rows.
            savedAppsUnlockWhenSearch = CopyOnWriteArrayList(listOf(edited))
            unlockAppsStr = pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.CLEARNET_APPS
        }
        field(fragment, "setUnlockApps", hashSetOf<String>())
        field(fragment, "setDirectUdpApps", hashSetOf<String>())
        field(fragment, "setVpnBypassApps", hashSetOf<String>())
        val refresh = UnlockTorAppsFragment::class.java.getDeclaredMethod(
            "getDeviceApps", Set::class.java, Boolean::class.javaPrimitiveType
        ).apply { isAccessible = true }
        val task = UnlockTorAppsFragment::class.java.getDeclaredField("refreshTask").apply { isAccessible = true }
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                refresh.invoke(fragment, Collections.emptySet<String>(), false)
            }
            runBlocking { withTimeout(30_000) { (task.get(fragment) as Job).join() } }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            val refreshed = fragment.appsUnlock.first { it.uid == data.uid }
            if (staleState) assertNotSame(edited, refreshed) else assertSame(edited, refreshed)
            assertEquals(data.archived, refreshed.archived)
            assertEquals(data.disabled, refreshed.disabled)
            assertTrue(refreshed.torifyApp && refreshed.directUdp && refreshed.excludeFromAll)
        } finally {
            (task.get(fragment) as? Job)?.cancel()
        }
    }
}
