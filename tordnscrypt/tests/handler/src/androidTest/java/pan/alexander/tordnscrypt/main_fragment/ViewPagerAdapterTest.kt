package pan.alexander.tordnscrypt.main_fragment

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.View
import androidx.fragment.app.FragmentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.main_fragment.ViewPagerAdapter.PagerTitle
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.utils.enums.ModuleState
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.CONNECTION_LOGS
import pan.alexander.tordnscrypt.R
import com.google.android.material.tabs.TabLayout

@RunWith(AndroidJUnit4::class)
class ViewPagerAdapterTest {
    private fun withAdapter(test: (ViewPagerAdapter, android.content.SharedPreferences, ModulesStatus) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val preferences = instrumentation.targetContext.getSharedPreferences("log-tab-order-test", Context.MODE_PRIVATE)
            preferences.edit().clear().commit()
            val status = ModulesStatus.getInstance()
            val savedMode = status.mode
            val saved = listOf(status.dnsCryptState, status.torState, status.itpdState)
            val firewall = ModulesStatus::class.java.getDeclaredField("firewallState").apply {
                isAccessible = true
            }
            val savedFirewall = status.firewallState
            try {
                status.mode = OperationMode.VPN_MODE
                status.dnsCryptState = ModuleState.STOPPED
                status.torState = ModuleState.STOPPED
                status.itpdState = ModuleState.STOPPED
                firewall.set(status, ModuleState.STOPPED)
                val adapter = ViewPagerAdapter(FragmentActivity().supportFragmentManager,
                    ViewPagerAdapter.BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT, preferences)
                test(adapter, preferences, status)
            } finally {
                status.mode = savedMode
                status.dnsCryptState = saved[0]
                status.torState = saved[1]
                status.itpdState = saved[2]
                firewall.set(status, savedFirewall)
                preferences.edit().clear().commit()
            }
        }
    }

    @Test fun proxyModeKeepsLogLastWithRunningModules() = withAdapter { adapter, _, status ->
        status.mode = OperationMode.PROXY_MODE
        status.dnsCryptState = ModuleState.RUNNING
        status.torState = ModuleState.RUNNING
        adapter.notifyDataSetChanged()
        assertEquals(PagerTitle.LOG, adapter.getPage(adapter.count - 1))
    }

    @Test fun loggingAndModuleStatesDetermineOrderWithoutRemovingPages() = withAdapter { adapter, preferences, status ->
        val firewall = ModulesStatus::class.java.getDeclaredField("firewallState").apply {
            isAccessible = true
        }
        for (enabled in listOf(true, false)) {
            preferences.edit().putBoolean(CONNECTION_LOGS, enabled).commit()
            for (mask in 0..15) {
                status.dnsCryptState = if (mask and 1 != 0) ModuleState.RUNNING else ModuleState.STOPPED
                status.torState = if (mask and 2 != 0) ModuleState.RUNNING else ModuleState.STOPPED
                status.itpdState = if (mask and 4 != 0) ModuleState.RUNNING else ModuleState.STOPPED
                firewall.set(status, if (mask and 8 != 0) ModuleState.RUNNING else ModuleState.STOPPED)
                adapter.notifyDataSetChanged()
                val modules = listOf(PagerTitle.TOR to 2, PagerTitle.DNS to 1, PagerTitle.I2P to 4)
                val expected = (listOf(PagerTitle.MAIN) +
                    modules.filter { mask and it.second != 0 }.map { it.first } +
                    modules.filter { mask and it.second == 0 }.map { it.first }).toMutableList()
                expected.add(if (enabled && mask and 11 != 0) 1 else expected.size, PagerTitle.LOG)
                assertEquals("enabled=$enabled mask=$mask", expected,
                    (0 until adapter.count).map { adapter.getPage(it) })
            }
        }
    }

    @Test fun activeFirewallKeepsLogAheadOfI2p() = withAdapter { adapter, preferences, status ->
        status.itpdState = ModuleState.RUNNING
        ModulesStatus::class.java.getDeclaredField("firewallState").apply {
            isAccessible = true
            set(status, ModuleState.RUNNING)
        }
        adapter.notifyDataSetChanged()
        assertEquals(listOf(PagerTitle.MAIN, PagerTitle.LOG, PagerTitle.I2P, PagerTitle.TOR, PagerTitle.DNS),
            (0 until adapter.count).map { adapter.getPage(it) })
        preferences.edit().putBoolean(CONNECTION_LOGS, false).commit()
        adapter.notifyDataSetChanged()
        assertEquals(listOf(PagerTitle.MAIN, PagerTitle.I2P, PagerTitle.TOR, PagerTitle.DNS, PagerTitle.LOG),
            (0 until adapter.count).map { adapter.getPage(it) })
    }

    @Test fun disablingLoggingMovesTheSameLogPageToTheEnd() = withAdapter { adapter, preferences, status ->
        status.torState = ModuleState.RUNNING
        adapter.notifyDataSetChanged()
        val log = adapter.getItem(adapter.getPagePosition(PagerTitle.LOG))
        val dns = adapter.getItem(adapter.getPagePosition(PagerTitle.DNS))
        preferences.edit().putBoolean(CONNECTION_LOGS, false).commit()
        adapter.notifyDataSetChanged()
        assertEquals(listOf(PagerTitle.MAIN, PagerTitle.TOR, PagerTitle.DNS, PagerTitle.I2P, PagerTitle.LOG),
            (0 until adapter.count).map { adapter.getPage(it) })
        assertEquals(4, adapter.getPagePosition(PagerTitle.LOG))
        assertEquals(4, adapter.getItemPosition(log))
        assertSame(log, adapter.getItem(4))
        assertEquals(2, adapter.getItemPosition(dns))
        preferences.edit().putBoolean(CONNECTION_LOGS, true).commit()
        adapter.notifyDataSetChanged()
        assertSame(log, adapter.getItem(1))
        assertSame(dns, adapter.getItem(3))
    }

    @Test fun stableIdsAndSelectedPageSurviveReordering() = withAdapter { adapter, _, status ->
        val tor = adapter.getItem(adapter.getPagePosition(PagerTitle.TOR))
        val ids = (0 until adapter.count).associate { adapter.getPage(it) to adapter.getItemId(it) }
        status.torState = ModuleState.RUNNING
        adapter.notifyDataSetChanged()
        assertEquals(2, adapter.getPagePosition(PagerTitle.TOR))
        assertEquals(2, adapter.getItemPosition(tor))
        for ((page, id) in ids) {
            assertEquals(id, adapter.getItemId(adapter.getPagePosition(page)))
        }
        assertEquals(ids.size, ids.values.toSet().size)
    }

    @Test fun autoTabsFitPortraitInBothLayoutDirections() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val target = instrumentation.targetContext
            val configuration = Configuration(target.resources.configuration).apply {
                orientation = Configuration.ORIENTATION_PORTRAIT
            }
            val context = ContextThemeWrapper(target.createConfigurationContext(configuration), R.style.AppTheme)
            for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
                val tabs = TabLayout(context).apply {
                    tabMode = TabLayout.MODE_AUTO
                    layoutDirection = direction
                }
                for (title in listOf("MAIN", "LOG", "TOR", "DNS", "I2P")) {
                    tabs.addTab(tabs.newTab().setText(title))
                }
                val width = (800 * context.resources.displayMetrics.density).toInt()
                tabs.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                tabs.layout(0, 0, width, tabs.measuredHeight)
                val tabViews = (0 until tabs.tabCount).map { tabs.getTabAt(it)!!.view }
                assertTrue(tabViews.minOf { it.left } >= 0)
                assertTrue(tabViews.maxOf { it.right } <= width)
                for (tab in tabViews) {
                    assertTrue(tab.width > 0)
                }
                if (direction == View.LAYOUT_DIRECTION_LTR) {
                    assertEquals(tabViews.minOf { it.left }, tabViews.first().left)
                } else {
                    assertEquals(tabViews.maxOf { it.right }, tabViews.first().right)
                }
            }
        }
    }

    @Test fun autoTabsScrollAtNarrowWidthsAndFitAtWideWidths() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
            val tabs = TabLayout(context).apply { tabMode = TabLayout.MODE_AUTO }
            listOf("MAIN", "LOG", "DNS", "TOR", "I2P").forEach {
                tabs.addTab(tabs.newTab().setText(it))
            }
            val density = context.resources.displayMetrics.density
            fun measure(widthDp: Int) {
                val width = (widthDp * density).toInt()
                tabs.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                tabs.layout(0, 0, width, tabs.measuredHeight)
            }
            measure(160)
            assertTrue(tabs.getChildAt(0).measuredWidth > tabs.width)
            measure(800)
            assertTrue(tabs.getChildAt(0).measuredWidth <= tabs.width)
            assertTrue(tabs.getTabAt(4)!!.view.right <= tabs.width)
        }
    }
}
