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

    @Test fun coldDiscoveryAnimatesRows() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        for (proxy in listOf(false, true)) {
            lateinit var adapter: TorAppsAdapter
            lateinit var list: androidx.recyclerview.widget.RecyclerView
            lateinit var progress: android.widget.ProgressBar
            lateinit var fragment: UnlockTorAppsFragment
            var additions = 0
            fun layout() {
                list.measure(android.view.View.MeasureSpec.makeMeasureSpec(1000, android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec(1000, android.view.View.MeasureSpec.EXACTLY))
                list.layout(0, 0, 1000, 1000)
            }
            try {
                instrumentation.runOnMainSync {
                    val context = android.view.ContextThemeWrapper(App.instance, pan.alexander.tordnscrypt.R.style.AppTheme)
                    val activity = HostActivity(context)
                    val host = object : FragmentHostCallback<FragmentActivity>(activity, Handler(Looper.getMainLooper()), 0) {
                        override fun onGetHost() = activity
                    }
                    fragment = UnlockTorAppsFragment().apply {
                        appsRepository = InstalledAppsTestDependencies.inventory().get()
                        unlockAppsStr = if (proxy) pan.alexander.tordnscrypt.proxy.CLEARNET_APPS_FOR_PROXY
                            else pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.UNLOCK_APPS
                    }
                    Fragment::class.java.getDeclaredField("mHost").apply { isAccessible = true }.set(fragment, host)
                    field(fragment, "setUnlockApps", hashSetOf<String>())
                    progress = android.widget.ProgressBar(context).apply { isIndeterminate = true }
                    field(fragment, "pbTorApp", progress)
                    list = object : androidx.recyclerview.widget.RecyclerView(context) {
                        // This host has no window; dispatch discovery posts through the main looper.
                        override fun post(action: Runnable): Boolean = Handler(Looper.getMainLooper()).post(action)
                    }.apply {
                        layoutManager = androidx.recyclerview.widget.LinearLayoutManager(context)
                        itemAnimator = object : androidx.recyclerview.widget.DefaultItemAnimator() {
                            override fun animateAdd(holder: androidx.recyclerview.widget.RecyclerView.ViewHolder): Boolean {
                                additions++
                                return super.animateAdd(holder)
                            }
                        }
                    }
                    adapter = TorAppsAdapter(fragment).apply { setHasStableIds(true) }
                    list.adapter = adapter
                    field(fragment, "rvListTorApps", list)
                    field(fragment, "mAdapter", adapter)
                    layout()
                    assertTrue(fragment.appsUnlock.isEmpty())
                }
                for (uid in 10001..10002) {
                    instrumentation.runOnMainSync {
                        fragment.onAppAdded(ApplicationData("App $uid", "example.$uid", uid, hasInternetPermission = true))
                    }
                    instrumentation.waitForIdleSync()
                    instrumentation.runOnMainSync {
                        layout()
                        assertEquals(uid - 10000, adapter.itemCount)
                        assertEquals(uid, fragment.appsUnlock.first().uid)
                        assertEquals(android.view.View.VISIBLE, progress.visibility)
                        assertTrue(progress.isIndeterminate)
                        assertFalse(fragment.canEditApps())
                        assertEquals(uid - 10000, additions)
                        list.itemAnimator?.endAnimations()
                    }
                }
            } finally {
                instrumentation.runOnMainSync {
                    list.itemAnimator?.endAnimations()
                    list.adapter = null
                    adapter.close()
                }
            }
        }
    }

    @Test fun queuedLoadShowsProgress() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        for (initialLoading in listOf(true, false)) {
            val queued = java.util.ArrayDeque<Runnable>()
            val dispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
                override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                    queued.add(block)
                }
            }
            val scope = CoroutineScope(SupervisorJob() + dispatcher)
            val fragment = UnlockTorAppsFragment().apply {
                executor = CoroutineExecutor(scope, CoroutineExceptionHandler { _, error -> throw AssertionError(error) })
                handler = dagger.Lazy { Handler(Looper.getMainLooper()) }
            }
            lateinit var progress: android.widget.ProgressBar
            try {
                instrumentation.runOnMainSync {
                    progress = android.widget.ProgressBar(instrumentation.targetContext).apply {
                        visibility = android.view.View.GONE
                    }
                    field(fragment, "pbTorApp", progress)
                    if (!initialLoading) {
                        fragment.appsUnlock.add(ApplicationData("Existing", "example.existing", 10001,
                            hasInternetPermission = true).mapToTorAppData())
                    }
                    UnlockTorAppsFragment::class.java.getDeclaredMethod("getDeviceApps",
                        Boolean::class.javaPrimitiveType).apply { isAccessible = true }
                        .invoke(fragment, initialLoading)
                    assertEquals(if (initialLoading) android.view.View.VISIBLE else android.view.View.GONE,
                        progress.visibility)
                    assertTrue("The inventory worker must still be queued", queued.isNotEmpty())
                }
            } finally {
                instrumentation.runOnMainSync {
                    scope.cancel()
                    while (queued.isNotEmpty()) {
                        queued.removeFirst().run()
                    }
                }
                instrumentation.waitForIdleSync()
                instrumentation.runOnMainSync {
                    assertEquals(android.view.View.GONE, progress.visibility)
                }
            }
        }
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
                "getDeviceApps", Boolean::class.javaPrimitiveType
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
                    refresh.invoke(fragment, false)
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
                    assertTrue(fragment.appsUnlock.isEmpty())
                    assertFalse(fragment.canEditApps())
                    fragment.onStop()
                    assertEquals(setOf("12345"), saved[fragment.unlockAppsStr])
                    assertEquals(setOf("example.edited"), saved[APPS_BYPASS_VPN])
                    // An incomplete screen must not lose the notification from the first stop.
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
        fun snapshot(name: String, revision: Long) = InstalledAppsSnapshot(listOf(probe.watch(
            InstalledAppMapper.fromApplicationData(ApplicationData(name, "example.app", 10001,
                hasInternetPermission = true))
        )), true, revision)
        val cached = snapshot("Cached", 1)
        val refreshed = snapshot("Refreshed", 2)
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
            "getDeviceApps", Boolean::class.javaPrimitiveType
        ).apply { isAccessible = true }
        val task = UnlockTorAppsFragment::class.java.getDeclaredField("task").apply { isAccessible = true }
        try {
            instrumentation.runOnMainSync { load.invoke(fragment, true) }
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

    @Test fun confirmedSharedOwnerPreservesTorEditsAcrossRefreshAndSavingAnOlderRow() {
        saveSharedOwnerSelections(false)
    }

    @Test fun deselectBypassRemovesSavedSiblingAfterRefreshAndWhenSavingAnOlderRow() {
        saveSharedOwnerSelections(true)
        saveSharedOwnerSelections(true, true)
    }

    @Test fun partialRefreshKeepsTorEditsSaveableThroughTheMergedInventory() {
        saveSharedOwnerSelections(true, partialRefresh = true)
    }

    // No activity is launched; the host only supports the existing save notification.
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private fun saveSharedOwnerSelections(deselectBypass: Boolean, bothSiblingsBypassed: Boolean = false,
        partialRefresh: Boolean = false) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = App.instance
        val modules = ModulesStatus.getInstance()
        val mode = modules.mode
        try {
            for (refreshScreen in listOf(false, true)) {
                val saved = mutableMapOf<String, Set<String>>()
                if (deselectBypass) {
                    saved[APPS_BYPASS_VPN] = setOf("example.first", "example.unrelated")
                    if (bothSiblingsBypassed) {
                        saved[APPS_BYPASS_VPN] = saved.getValue(APPS_BYPASS_VPN) + "example.second"
                    }
                }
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
                val context = object : android.content.ContextWrapper(app) {
                    override fun getPackageManager(): android.content.pm.PackageManager =
                        object : android.test.mock.MockPackageManager() {
                            override fun getPackagesForUid(uid: Int) =
                                if (uid == 10001) arrayOf("example.first", "example.second") else null
                        }
                }
                val defaults = app.getSharedPreferences("tor-app-refresh-test", Context.MODE_PRIVATE)
                val policy = InstalledAppsPolicy(context, preferences, defaults,
                    InstalledAppsTestDependencies.inventory())
                var apps = listOf(ApplicationData("First", "example.first", 10001, hasInternetPermission = true))
                var complete = true
                val source = object : AndroidInstalledAppsDataSource(context, dagger.Lazy { policy }) {
                    override fun load(listener: InstalledAppsRepository.Listener?) =
                        InstalledAppsSnapshot(InstalledAppMapper.fromApplicationData(apps), complete)
                    override fun profiles() = listOf(android.os.Process.myUserHandle())
                    override fun onComplete(apps: List<pan.alexander.tordnscrypt.domain.apps.InstalledApp>,
                        removedCachedUids: List<Int>, scopeChanged: Boolean, updateRules: Boolean) {
                        policy.reconcile(InstalledAppMapper.fromInstalledApp(apps), scopeChanged, removedCachedUids)
                    }
                }
                val inventory = InstalledAppsRepositoryImpl(source)
                inventory.refreshApplications(null)
                val fragment = UnlockTorAppsFragment().apply {
                    appsRepository = inventory
                    installedAppsPolicy = dagger.Lazy { policy }
                    preferenceRepository = dagger.Lazy { preferences }
                    defaultPreferences = dagger.Lazy { defaults }
                    unlockAppsStr = "tor-shared-owner-test"
                }
                field(fragment, "setUnlockApps", hashSetOf<String>())
                field(fragment, "setDirectUdpApps", hashSetOf<String>())
                field(fragment, "setVpnBypassApps", saved[APPS_BYPASS_VPN]?.toMutableSet() ?: mutableSetOf<String>())
                val apply = UnlockTorAppsFragment::class.java.getDeclaredMethod(
                    "applyInstalledApps", List::class.java, Boolean::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType)
                    .apply { isAccessible = true }
                instrumentation.runOnMainSync {
                    modules.mode = OperationMode.PROXY_MODE
                    val activity = HostActivity(app)
                    val host = object : FragmentHostCallback<FragmentActivity>(activity,
                        Handler(Looper.getMainLooper()), 0) {
                        override fun onGetHost() = activity
                    }
                    Fragment::class.java.getDeclaredField("mHost").apply { isAccessible = true }
                        .set(fragment, host)
                    Fragment::class.java.getDeclaredField("mFragmentManager").apply { isAccessible = true }
                        .set(fragment, activity.supportFragmentManager)
                    apply.invoke(fragment, apps, true, true)
                    fragment.appsUnlock.single().apply { torifyApp = true; directUdp = true }
                }
                apps = listOf(ApplicationData("Second", "example.second", 10001, hasInternetPermission = true))
                complete = !partialRefresh
                assertTrue(inventory.refreshApplications(null).complete)
                instrumentation.runOnMainSync {
                    if (refreshScreen) {
                        apply.invoke(fragment, InstalledAppMapper.fromInstalledApp(
                            inventory.getCachedApplications()!!.apps), false, true)
                    }
                    assertTrue(fragment.appsUnlock.single().torifyApp)
                    assertTrue(fragment.appsUnlock.single().directUdp)
                    if (deselectBypass) {
                        assertTrue(fragment.appsUnlock.single().excludeFromAll)
                        fragment.appsUnlock.single().excludeFromAll = false
                    }
                    val save = UnlockTorAppsFragment::class.java.getDeclaredMethod(
                        "saveAppSelections", Context::class.java).apply { isAccessible = true }
                    policy.saveSelections { save.invoke(fragment, app) }
                    assertEquals(setOf("10001"), saved[fragment.unlockAppsStr])
                    assertEquals(setOf("10001"), saved[APPS_DIRECT_UDP])
                    if (deselectBypass) {
                        assertEquals(setOf("example.unrelated"), saved[APPS_BYPASS_VPN])
                    }
                }
            }
        } finally {
            instrumentation.runOnMainSync { modules.mode = mode }
        }
    }

    @Test fun publishedInventoryDropsAllPendingEditsOnlyWhenAnEditedOwnerChanges() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            for (editChangedApp in listOf(false, true)) {
                val preferences = Proxy.newProxyInstance(PreferenceRepository::class.java.classLoader,
                    arrayOf(PreferenceRepository::class.java)) { _, method, _ ->
                    when (method.name) {
                        "getStringSetPreference" -> hashSetOf<String>()
                        else -> error("Unexpected preference write: ${method.name}")
                    }
                } as PreferenceRepository
                val first = ApplicationData("First", "example.first", 10001, hasInternetPermission = true)
                val second = ApplicationData("Second", "example.second", 10002, hasInternetPermission = true)
                var cached = InstalledAppsSnapshot(InstalledAppMapper.fromApplicationData(listOf(first, second)), true, 1)
                val inventory = object : InstalledAppsRepository {
                    override fun invalidate() = Unit
                    override fun getVersion() = 0L
                    override fun getCachedApplications() = cached
                    override fun getApplications(listener: InstalledAppsRepository.Listener?) = cached
                    override fun getApplicationsForRules() = cached
                    override fun refreshApplications(listener: InstalledAppsRepository.Listener?) =
                        error("Publication must not start another scan")
                }
                val fragment = UnlockTorAppsFragment().apply {
                    appsRepository = inventory
                    installedAppsPolicy = appsPolicy
                    preferenceRepository = dagger.Lazy { preferences }
                    defaultPreferences = dagger.Lazy {
                        App.instance.getSharedPreferences("tor-app-publication-test", Context.MODE_PRIVATE)
                    }
                    unlockAppsStr = "tor-app-publication-test"
                }
                field(fragment, "setUnlockApps", hashSetOf<String>())
                val apply = UnlockTorAppsFragment::class.java.getDeclaredMethod("applyInstalledApps",
                    List::class.java, Boolean::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType).apply { isAccessible = true }
                apply.invoke(fragment, listOf(first, second), true, true)
                field(fragment, "inventoryRevision", 1L)
                fragment.appsUnlock.first { it.uid == 10001 }.torifyApp = true
                fragment.appsUnlock.first { it.uid == 10002 }.torifyApp = editChangedApp
                cached = InstalledAppsSnapshot(InstalledAppMapper.fromApplicationData(listOf(first,
                    ApplicationData("Replacement", "example.replacement", 10002, hasInternetPermission = true))), true, 2)
                val refresh = UnlockTorAppsFragment::class.java.getDeclaredMethod("refreshPublishedInventory")
                    .apply { isAccessible = true }
                refresh.invoke(fragment)
                assertEquals(!editChangedApp, fragment.appsUnlock.first { it.uid == 10001 }.torifyApp)
                assertFalse(fragment.appsUnlock.first { it.uid == 10002 }.torifyApp)
                assertEquals("example.replacement", fragment.appsUnlock.first { it.uid == 10002 }.pack)
                if (editChangedApp) {
                    val save = UnlockTorAppsFragment::class.java.getDeclaredMethod("saveAppSelections", Context::class.java)
                        .apply { isAccessible = true }
                    save.invoke(fragment, App.instance)
                }
            }
        }
    }

    @Test fun delayedInitialCacheDoesNotResetEditsAfterAnEqualRevisionPublication() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val first = ApplicationData("First", "example.first", 10001, hasInternetPermission = true)
        val snapshot = InstalledAppsSnapshot(InstalledAppMapper.fromApplicationData(listOf(first)), true, 1)
        val refreshEntered = CountDownLatch(1)
        val releaseRefresh = CountDownLatch(1)
        val inventory = object : InstalledAppsRepository {
            override fun invalidate() = Unit
            override fun getVersion() = 0L
            override fun getCachedApplications() = snapshot
            override fun getApplications(listener: InstalledAppsRepository.Listener?) = snapshot
            override fun getApplicationsForRules() = snapshot
            override fun refreshApplications(listener: InstalledAppsRepository.Listener?): InstalledAppsSnapshot {
                refreshEntered.countDown()
                check(releaseRefresh.await(10, TimeUnit.SECONDS))
                return snapshot
            }
        }
        val preferences = Proxy.newProxyInstance(PreferenceRepository::class.java.classLoader,
            arrayOf(PreferenceRepository::class.java)) { _, method, _ ->
            when (method.name) {
                "getStringSetPreference" -> hashSetOf<String>()
                else -> error("Unexpected preference call: ${method.name}")
            }
        } as PreferenceRepository
        val scope = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val fragment = UnlockTorAppsFragment().apply {
            appsRepository = inventory
            installedAppsPolicy = appsPolicy
            preferenceRepository = dagger.Lazy { preferences }
            defaultPreferences = dagger.Lazy {
                App.instance.getSharedPreferences("tor-app-equal-revision-test", Context.MODE_PRIVATE)
            }
            handler = dagger.Lazy { Handler(Looper.getMainLooper()) }
            executor = CoroutineExecutor(scope, CoroutineExceptionHandler { _, error -> throw AssertionError(error) })
            unlockAppsStr = "tor-app-equal-revision-test"
        }
        field(fragment, "setUnlockApps", hashSetOf<String>())
        val load = UnlockTorAppsFragment::class.java.getDeclaredMethod("getDeviceApps",
            Boolean::class.javaPrimitiveType).apply { isAccessible = true }
        val publish = UnlockTorAppsFragment::class.java.getDeclaredMethod("refreshPublishedInventory")
            .apply { isAccessible = true }
        val task = UnlockTorAppsFragment::class.java.getDeclaredField("task").apply { isAccessible = true }
        try {
            instrumentation.runOnMainSync {
                load.invoke(fragment, true)
                // Keep the initial cache callback queued while the same revision is published.
                assertTrue(refreshEntered.await(5, TimeUnit.SECONDS))
                publish.invoke(fragment)
                fragment.appsUnlock.single().torifyApp = true
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                assertTrue("The delayed cache must preserve the accepted edit",
                    fragment.appsUnlock.single().torifyApp)
            }
            releaseRefresh.countDown()
            runBlocking { withTimeout(10_000) { (task.get(fragment) as Job).join() } }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                assertTrue(fragment.appsUnlock.single().torifyApp)
            }
        } finally {
            releaseRefresh.countDown()
            scope.cancel()
            runBlocking { withTimeout(10_000) { (task.get(fragment) as? Job)?.join() } }
            instrumentation.waitForIdleSync()
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    @Test fun bypassDeselectionStillInvalidatesTheBatchAfterThePackageMovesUid() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val saved = mutableMapOf(APPS_BYPASS_VPN to setOf("example.first"))
            val preferences = Proxy.newProxyInstance(PreferenceRepository::class.java.classLoader,
                arrayOf(PreferenceRepository::class.java)) { _, method, args ->
                when (method.name) {
                    "getStringSetPreference" -> saved[args[0]]?.toMutableSet() ?: hashSetOf<String>()
                    "setStringSetPreference" -> {
                        @Suppress("UNCHECKED_CAST")
                        saved[args[0] as String] = (args[1] as Set<String>).toSet()
                        null
                    }
                    "getBoolPreference" -> false
                    else -> error("Unexpected preference call: ${method.name}")
                }
            } as PreferenceRepository
            val owners = mutableMapOf(10001 to arrayOf("example.first"), 10002 to arrayOf("example.second"))
            val context = object : android.content.ContextWrapper(App.instance) {
                override fun getPackageManager(): android.content.pm.PackageManager =
                    object : android.test.mock.MockPackageManager() {
                        override fun getPackagesForUid(uid: Int) = owners[uid]
                    }
            }
            val defaults = App.instance.getSharedPreferences("tor-app-bypass-baseline-test", Context.MODE_PRIVATE)
            val policy = InstalledAppsPolicy(context, preferences, defaults, InstalledAppsTestDependencies.inventory())
            val first = ApplicationData("First", "example.first", 10001, hasInternetPermission = true)
            val second = ApplicationData("Second", "example.second", 10002, hasInternetPermission = true)
            policy.reconcile(listOf(first, second), false)
            val fragment = UnlockTorAppsFragment().apply {
                preferenceRepository = dagger.Lazy { preferences }
                installedAppsPolicy = dagger.Lazy { policy }
                defaultPreferences = dagger.Lazy { defaults }
                unlockAppsStr = "tor-app-bypass-baseline-test"
            }
            field(fragment, "setUnlockApps", hashSetOf<String>())
            field(fragment, "setVpnBypassApps", hashSetOf("example.first"))
            val apply = UnlockTorAppsFragment::class.java.getDeclaredMethod("applyInstalledApps",
                List::class.java, Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType).apply { isAccessible = true }
            apply.invoke(fragment, listOf(first, second), true, true)
            assertTrue(fragment.appsUnlock.first { it.uid == 10001 }.excludeFromAll)
            fragment.appsUnlock.first { it.uid == 10001 }.excludeFromAll = false
            fragment.appsUnlock.first { it.uid == 10002 }.torifyApp = true
            owners.remove(10001)
            owners[10003] = arrayOf("example.first")
            val updated = listOf(first.copy(uid = 10003), second)
            policy.reconcile(updated, false)
            apply.invoke(fragment, updated, false, true)
            assertFalse("The unchanged app's edit must also be discarded",
                fragment.appsUnlock.first { it.uid == 10002 }.torifyApp)
            assertTrue(fragment.appsUnlock.first { it.uid == 10003 }.excludeFromAll)
        }
    }

    @Test fun progressRowControlsEnableWhenFinalInventoryIsApplied() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            for (proxy in listOf(false, true)) {
                val app = App.instance
                val fragment = UnlockTorAppsFragment().apply {
                    appsRepository = InstalledAppsTestDependencies.inventory().get()
                    unlockAppsStr = if (proxy) {
                        pan.alexander.tordnscrypt.proxy.CLEARNET_APPS_FOR_PROXY
                    } else {
                        pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.UNLOCK_APPS
                    }
                }
                val themedContext = android.view.ContextThemeWrapper(app, pan.alexander.tordnscrypt.R.style.AppTheme)
                val activity = HostActivity(themedContext)
                val host = object : FragmentHostCallback<FragmentActivity>(activity,
                    Handler(Looper.getMainLooper()), 0) {
                    override fun onGetHost() = activity
                }
                Fragment::class.java.getDeclaredField("mHost").apply { isAccessible = true }
                    .set(fragment, host)
                fragment.appsUnlock.add(ApplicationData("Progress", "example.progress", 10003,
                    hasInternetPermission = true).mapToTorAppData())
                val adapter = TorAppsAdapter(fragment)
                try {
                    val holder = adapter.onCreateViewHolder(android.widget.FrameLayout(themedContext), 0)
                    adapter.onBindViewHolder(holder, 0)
                    val ids = if (proxy) listOf(pan.alexander.tordnscrypt.R.id.swTorApp) else listOf(
                        pan.alexander.tordnscrypt.R.id.chipTorAppExclude,
                        pan.alexander.tordnscrypt.R.id.chipTorAppDirectUdp,
                        pan.alexander.tordnscrypt.R.id.chipTorAppExcludeFromAll)
                    ids.forEach { assertFalse(holder.itemView.findViewById<android.view.View>(it).isEnabled) }
                    field(fragment, "appsListComplete", true)
                    adapter.onBindViewHolder(holder, 0)
                    ids.forEach { assertTrue(holder.itemView.findViewById<android.view.View>(it).isEnabled) }
                } finally {
                    adapter.close()
                }
            }
        }
    }

    @Test fun incompleteFinalResultReplacesSampledRowsIncludingAnEmptyResult() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        for (empty in listOf(false, true)) {
            val fragment = UnlockTorAppsFragment().apply {
                preferenceRepository = App.instance.daggerComponent.getPreferenceRepository()
                defaultPreferences = dagger.Lazy {
                    App.instance.getSharedPreferences("tor-app-refresh-test", Context.MODE_PRIVATE)
                }
                unlockAppsStr = "tor-incomplete-result-test"
            }
            field(fragment, "setUnlockApps", hashSetOf<String>())
            val progress = ApplicationData("Progress", "example.progress", 10003,
                hasInternetPermission = true).mapToTorAppData()
            fragment.appsUnlock.add(progress)
            val result = if (empty) emptyList() else listOf(
                ApplicationData("First", "example.first", 10001, hasInternetPermission = true),
                ApplicationData("Last", "example.last", 10002, hasInternetPermission = true))
            val apply = UnlockTorAppsFragment::class.java.getDeclaredMethod(
                "applyInstalledApps", List::class.java, Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType).apply { isAccessible = true }
            instrumentation.runOnMainSync { apply.invoke(fragment, result, false, false) }
            assertEquals(result.map { it.uid }.toSet(), fragment.appsUnlock.map { it.uid }.toSet())
            assertFalse(UnlockTorAppsFragment::class.java.getDeclaredField("appsListComplete")
                .apply { isAccessible = true }.getBoolean(fragment))
            assertTrue(UnlockTorAppsFragment::class.java.getDeclaredField("inventoryScanFinished")
                .apply { isAccessible = true }.getBoolean(fragment))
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
            "getDeviceApps", Boolean::class.javaPrimitiveType
        ).apply { isAccessible = true }
        val task = UnlockTorAppsFragment::class.java.getDeclaredField("refreshTask").apply { isAccessible = true }
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                refresh.invoke(fragment, false)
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
