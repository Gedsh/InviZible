package pan.alexander.tordnscrypt.settings.tor_apps

import pan.alexander.tordnscrypt.utils.apps.InstalledAppsTestDependencies

import android.content.Context
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.LinearLayoutManager
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.settings.firewall.FirewallAppModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.settings.firewall.adapter.FirewallAdapter
import pan.alexander.tordnscrypt.settings.tor_apps.TorAppData.Companion.mapToTorAppData
import pan.alexander.tordnscrypt.settings.tor_apps.TorAppData.Companion.sortByName
import pan.alexander.tordnscrypt.settings.tor_apps.TorAppData.Companion.sortByUid
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class AppSortingTest {
    private val apps = listOf(
        app(3, "Bravo", disabled = true),
        app(6, "alpha"),
        app(1, "alpha", archived = true),
        app(5, "Charlie"),
        app(2, "beta", archived = true, disabled = true),
        app(4, "alpha", disabled = true)
    )
    private val nameOrder = listOf(6, 5, 4, 3, 1, 2)
    private val selectedOrder = listOf(1, 3, 5, 6, 4, 2)

    private fun app(uid: Int, name: String, archived: Boolean = false, disabled: Boolean = false) =
        ApplicationData(name = name, pack = "example.$uid", uid = uid,
            active = uid % 2 != 0, archived = archived, disabled = disabled)

    @Test fun discoveryKeepsSelectedTogetherBeforeUnselectedStates() {
        assertEquals(selectedOrder, apps.sorted().map { it.uid })
        assertEquals(selectedOrder, apps.reversed().sorted().map { it.uid })
        assertEquals(nameOrder, apps.map { it.copy(active = false) }.sorted().map { it.uid })
    }

    private fun torApps() = CopyOnWriteArrayList(apps.map { data ->
        data.mapToTorAppData().apply {
            directUdp = data.active
            excludeFromAll = data.active
        }
    })

    @Test fun torNameSortPrioritizesSelectionOverState() {
        val rows = torApps()
        rows.sortByName()
        assertEquals(selectedOrder, rows.map { it.uid })
    }

    @Test fun torNameSortAlphabetizesEqualSelections() {
        val rows = torApps()
        rows.forEach { it.torifyApp = false; it.directUdp = false; it.excludeFromAll = false }
        rows.sortByName()
        assertEquals(nameOrder, rows.map { it.uid })
    }

    @Test fun torNameSortKeepsFlagHierarchyInRootAndVpnModes() {
        val modules = ModulesStatus.getInstance()
        val previousMode = modules.mode
        try {
            for (mode in listOf(OperationMode.VPN_MODE, OperationMode.ROOT_MODE)) {
                modules.mode = mode
                val rows = CopyOnWriteArrayList(listOf(
                    app(6, "Alpha").mapToTorAppData().copy(torifyApp = false, directUdp = false, excludeFromAll = false),
                    app(5, "Bravo").mapToTorAppData().copy(torifyApp = false, directUdp = true, excludeFromAll = false),
                    app(4, "Charlie").mapToTorAppData().copy(torifyApp = true, directUdp = false, excludeFromAll = false),
                    app(3, "Delta").mapToTorAppData().copy(torifyApp = false, directUdp = false, excludeFromAll = true),
                    app(2, "Echo").mapToTorAppData().copy(torifyApp = true, directUdp = true, excludeFromAll = false),
                    app(1, "Foxtrot").mapToTorAppData().copy(torifyApp = true, directUdp = false, excludeFromAll = true)
                ))
                rows.sortByName()
                val expected = if (mode == OperationMode.VPN_MODE) listOf(1, 3, 2, 4, 5, 6)
                    else listOf(2, 4, 1, 5, 6, 3)
                assertEquals(expected, rows.map { it.uid })
            }
        } finally {
            modules.mode = previousMode
        }
    }

    @Test fun torUidSortKeepsSelectionPriority() {
        val rows = torApps()
        rows.sortByUid()
        assertEquals(listOf(1, 3, 5, 2, 4, 6), rows.map { it.uid })
    }

    private fun firewallItems() = apps.map { data ->
        FirewallAdapter.AdapterItem(
            uid = data.uid, label = data.toString(), pack = data.pack, system = false,
            archived = data.archived, disabled = data.disabled, user = 0,
            hasInternetPermission = true, lan = data.active, wifi = data.active,
            gsm = data.active, roaming = data.active, vpn = data.active,
            newlyInstalled = data.active, bypassed = data.active
        )
    }

    private fun firewallAdapter(canEdit: () -> Boolean, onClicked: (Int) -> Unit,
                                onItemsCommitted: () -> Unit = {}): FirewallAdapter {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = Proxy.newProxyInstance(PreferenceRepository::class.java.classLoader,
            arrayOf(PreferenceRepository::class.java)) { _, method, _ ->
            when (method.name) {
                "getStringSetPreference" -> hashSetOf<String>()
                "setStringSetPreference" -> null
                else -> error("Unexpected preference call: ${method.name}")
            }
        } as PreferenceRepository
        return FirewallAdapter(context,
            context.getSharedPreferences("app-sorting-test", Context.MODE_PRIVATE), preferences,
            InstalledAppsTestDependencies.inventory(context),
            canEdit, onClicked, onClicked, onClicked, onClicked, onClicked, {}, onItemsCommitted)
    }

    @Test fun firewallReportsCommittedRowsEvenWithoutScrollingOrWithAnEmptyResult() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val committed = java.util.concurrent.LinkedBlockingQueue<Int>()
        lateinit var adapter: FirewallAdapter
        try {
            instrumentation.runOnMainSync {
                adapter = firewallAdapter({ true }, {}, { committed.add(adapter.itemCount) })
                adapter.updateItems(emptySet(), FirewallAdapter.SortMethod.BY_NAME, scrollToTop = false)
                adapter.updateItems(setOf(FirewallAppModel(apps.first().copy(hasInternetPermission = true), false, false, false,
                    false, false, false)), FirewallAdapter.SortMethod.BY_NAME, scrollToTop = false)
            }
            assertEquals(0, committed.poll(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(1, committed.poll(5, java.util.concurrent.TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                adapter.updateItems(emptySet(), FirewallAdapter.SortMethod.BY_NAME, scrollToTop = false)
            }
            assertEquals(0, committed.poll(5, java.util.concurrent.TimeUnit.SECONDS))
        } finally {
            instrumentation.runOnMainSync { adapter.close() }
        }
    }

    @Test fun firewallDiscoveryRowsStillAnimate() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val committed = java.util.concurrent.LinkedBlockingQueue<Int>()
        lateinit var adapter: FirewallAdapter
        lateinit var list: RecyclerView
        var additions = 0
        fun layout() {
            list.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY))
            list.layout(0, 0, 1000, 1000)
        }
        try {
            instrumentation.runOnMainSync {
                val context = android.view.ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
                adapter = firewallAdapter({ false }, {}, { committed.add(adapter.itemCount) })
                list = RecyclerView(context).apply {
                    layoutManager = LinearLayoutManager(context)
                    itemAnimator = object : androidx.recyclerview.widget.DefaultItemAnimator() {
                        override fun animateAdd(holder: RecyclerView.ViewHolder): Boolean {
                            additions++
                            return super.animateAdd(holder)
                        }
                    }.apply { supportsChangeAnimations = false }
                    this.adapter = adapter
                }
                adapter.updateItems(emptySet(), FirewallAdapter.SortMethod.BY_NAME, false)
                layout()
            }
            assertEquals(0, committed.poll(5, java.util.concurrent.TimeUnit.SECONDS))
            val rows = linkedSetOf<FirewallAppModel>()
            for (uid in 10001..10002) {
                instrumentation.runOnMainSync {
                    rows.add(FirewallAppModel(ApplicationData("App $uid", "example.$uid", uid,
                        hasInternetPermission = true), false, false, false, false, false, false))
                    adapter.updateItems(rows, FirewallAdapter.SortMethod.BY_NAME, false)
                }
                assertEquals(uid - 10000, committed.poll(5, java.util.concurrent.TimeUnit.SECONDS))
                instrumentation.runOnMainSync {
                    layout()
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

    @Test fun sortingCommitsPendingRows() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        for (byName in listOf(true, false)) {
            val committed = java.util.concurrent.LinkedBlockingQueue<Int>()
            lateinit var adapter: FirewallAdapter
            try {
                instrumentation.runOnMainSync {
                    adapter = firewallAdapter({ true }, {}, { committed.add(adapter.itemCount) })
                    adapter.updateItems(emptySet(), FirewallAdapter.SortMethod.BY_NAME, false)
                    val rows = listOf(
                        ApplicationData("Zulu", "example.zulu", 10001, hasInternetPermission = true),
                        ApplicationData("Alpha", "example.alpha", 10002, hasInternetPermission = true)
                    ).map { FirewallAppModel(it, false, false, false, false, false, false) }.toSet()
                    adapter.updateItems(rows, FirewallAdapter.SortMethod.BY_NAME, false)
                    // Keep the main thread occupied so sorting supersedes the pending diff.
                    if (byName) {
                        adapter.sortByName()
                    } else {
                        adapter.sortByUid()
                    }
                }
                assertEquals(0, committed.poll(5, java.util.concurrent.TimeUnit.SECONDS))
                assertEquals(2, committed.poll(5, java.util.concurrent.TimeUnit.SECONDS))
                instrumentation.runOnMainSync {
                    val differ = FirewallAdapter::class.java.getDeclaredField("diff")
                        .apply { isAccessible = true }.get(adapter) as androidx.recyclerview.widget.AsyncListDiffer<*>
                    assertEquals(if (byName) listOf(10002, 10001) else listOf(10001, 10002),
                        differ.currentList.map { (it as FirewallAdapter.AdapterItem).uid })
                }
            } finally {
                instrumentation.runOnMainSync { adapter.close() }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun firewallComparator(name: String): Comparator<FirewallAdapter.AdapterItem> {
        val adapter = firewallAdapter({ true }, {})
        return FirewallAdapter::class.java.getDeclaredField(name).apply { isAccessible = true }
            .get(adapter) as Comparator<FirewallAdapter.AdapterItem>
    }

    @Test fun firewallProgressRowsCannotChangeUntilInventoryIsUsable() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            var editable = false
            var clicks = 0
            val adapter = firewallAdapter({ editable }, { clicks++ })
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val themedContext = android.view.ContextThemeWrapper(context, R.style.AppTheme)
            val list = RecyclerView(themedContext).apply {
                layoutManager = LinearLayoutManager(context)
                this.adapter = adapter
            }
            try {
                adapter.updateItems(setOf(FirewallAppModel(
                    ApplicationData("Progress", "example.progress", 10003, hasInternetPermission = true),
                    false, false, false, false, false, false)), FirewallAdapter.SortMethod.BY_NAME)
                list.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY))
                list.layout(0, 0, 1000, 1000)
                val row = requireNotNull(list.findViewHolderForAdapterPosition(0))
                val button = row.itemView.findViewById<View>(R.id.btnLanFirewall)
                button.performClick()
                assertEquals(0, clicks)
                val getItem = FirewallAdapter::class.java.getDeclaredMethod("getItem", Int::class.javaPrimitiveType)
                    .apply { isAccessible = true }
                assertEquals(false, (getItem.invoke(adapter, 0) as FirewallAdapter.AdapterItem).lan)
                editable = true
                button.performClick()
                assertEquals(1, clicks)
                assertEquals(true, (getItem.invoke(adapter, 0) as FirewallAdapter.AdapterItem).lan)
            } finally {
                list.adapter = null
                adapter.close()
            }
        }
    }

    @Test fun firewallNameSortPrioritizesRulesOverState() {
        val rows = firewallItems().sortedWith(firewallComparator("comparatorByName"))
        assertEquals(selectedOrder, rows.map { it.uid })
    }

    @Test fun firewallNameSortAlphabetizesEqualRules() {
        val rows = firewallItems().map { it.copy(bypassed = false, newlyInstalled = false,
            lan = false, wifi = false, gsm = false, roaming = false, vpn = false) }
            .sortedWith(firewallComparator("comparatorByName"))
        assertEquals(nameOrder, rows.map { it.uid })
    }

    @Test fun firewallSortsRespectModeForBypassAndVpnAllowance() {
        val template = firewallItems().first().copy(archived = false, disabled = false,
            bypassed = false, newlyInstalled = false, lan = false, wifi = false,
            gsm = false, roaming = false, vpn = false)
        val rows = listOf(
            template.copy(uid = 4, label = "Alpha"),
            template.copy(uid = 3, label = "Bravo", lan = true),
            template.copy(uid = 2, label = "Charlie", newlyInstalled = true),
            template.copy(uid = 1, label = "Delta", bypassed = true, archived = true),
            template.copy(uid = 5, label = "Echo", vpn = true),
            template.copy(uid = 6, label = "Foxtrot", bypassed = true, disabled = true)
        )
        val modules = ModulesStatus.getInstance()
        val previousMode = modules.mode
        try {
            for (mode in listOf(OperationMode.VPN_MODE, OperationMode.ROOT_MODE)) {
                modules.mode = mode
                val expected = if (mode == OperationMode.VPN_MODE) listOf(1, 6, 2, 3, 4, 5)
                    else listOf(2, 3, 5, 4, 6, 1)
                for (name in listOf("comparatorByName", "comparatorByUid")) {
                    assertEquals(expected, rows.sortedWith(firewallComparator(name)).map { it.uid })
                }
            }
        } finally {
            modules.mode = previousMode
        }
    }

    @Test fun firewallUidSortPrioritizesRulesThenUnselectedStateThenUid() {
        val rows = firewallItems().sortedWith(firewallComparator("comparatorByUid"))
        assertEquals(listOf(1, 3, 5, 6, 4, 2), rows.map { it.uid })
    }

    @Test fun firewallUidSortOrdersWithinEachUnselectedStateByUid() {
        val rows = firewallItems().map { it.copy(bypassed = false, newlyInstalled = false,
            lan = false, wifi = false, gsm = false, roaming = false, vpn = false) }
            .sortedWith(firewallComparator("comparatorByUid"))
        assertEquals(listOf(5, 6, 3, 4, 1, 2), rows.map { it.uid })
    }
}
