package pan.alexander.tordnscrypt.main_fragment

import android.content.pm.ActivityInfo
import android.content.Intent
import android.content.res.Configuration
import android.database.DataSetObserver
import android.os.SystemClock
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager.widget.ViewPager
import com.google.android.material.tabs.TabLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.MainActivity
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.modules.ModulesStatusBroadcaster
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.CONNECTION_LOGS
import pan.alexander.tordnscrypt.connection_logs.ConnectionLogsFragment
import pan.alexander.tordnscrypt.connection_logs.ConnectionLogsPresenter
import pan.alexander.tordnscrypt.connection_logs.useSyntheticRecords

@RunWith(AndroidJUnit4::class)
class MainTabsTest {
    private fun awaitLogBottom(scenario: ActivityScenario<MainActivity>, lastLine: String) {
        val deadline = SystemClock.uptimeMillis() + 10000
        while (SystemClock.uptimeMillis() < deadline) {
            var atBottom = false
            scenario.onActivity {
                val scroll = it.findViewById<android.widget.ScrollView>(R.id.svConnectionLog)
                val text = it.findViewById<android.widget.TextView>(R.id.tvConnectionLog)
                atBottom = text.text.endsWith(lastLine) && scroll.canScrollVertically(-1)
                    && !scroll.canScrollVertically(1)
            }
            if (atBottom) {
                return
            }
            SystemClock.sleep(50)
        }
        fail("Updated logs did not reach the bottom: $lastLine")
    }

    private fun awaitOrientation(scenario: ActivityScenario<MainActivity>, orientation: Int) {
        val deadline = SystemClock.uptimeMillis() + 10000
        while (SystemClock.uptimeMillis() < deadline) {
            var matches = false
            scenario.onActivity { matches = it.resources.configuration.orientation == orientation }
            if (matches) {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                return
            }
            SystemClock.sleep(50)
        }
        fail("Orientation did not change to $orientation")
    }

    @Test fun logSelectionSurvivesRecreationAndLoggingSettings() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val enabled = preferences.getBoolean(CONNECTION_LOGS, true)
        preferences.edit().putBoolean(CONNECTION_LOGS, true).commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
                awaitOrientation(scenario, Configuration.ORIENTATION_PORTRAIT)
                scenario.onActivity {
                    val pager = it.findViewById<ViewPager>(R.id.viewPager)
                    val adapter = pager.adapter as ViewPagerAdapter
                    assertEquals(5, adapter.count)
                    assertEquals(ViewPagerAdapter.PagerTitle.MAIN, adapter.getPage(0))
                    pager.setCurrentItem(adapter.getPagePosition(ViewPagerAdapter.PagerTitle.LOG), false)
                }
                val resumeDeadline = SystemClock.uptimeMillis() + 10000
                var logResumed = false
                while (!logResumed && SystemClock.uptimeMillis() < resumeDeadline) {
                    scenario.onActivity {
                        val pager = it.findViewById<ViewPager>(R.id.viewPager)
                        val adapter = pager.adapter as ViewPagerAdapter
                        logResumed = it.supportFragmentManager.findFragmentByTag(
                            "android:switcher:${R.id.viewPager}:${adapter.getItemId(adapter.getPagePosition(ViewPagerAdapter.PagerTitle.LOG))}")?.isResumed == true
                    }
                    if (!logResumed) {
                        SystemClock.sleep(50)
                    }
                }
                assertTrue("LOG page did not resume", logResumed)
                var previousPresenter: ConnectionLogsPresenter? = null
                scenario.onActivity {
                    val pager = it.findViewById<ViewPager>(R.id.viewPager)
                    val adapter = pager.adapter as ViewPagerAdapter
                    val log = it.supportFragmentManager.findFragmentByTag(
                        "android:switcher:${R.id.viewPager}:${adapter.getItemId(adapter.getPagePosition(ViewPagerAdapter.PagerTitle.LOG))}") as ConnectionLogsFragment
                    assertTrue(log.presenter.isActive())
                    log.useSyntheticRecords()
                    previousPresenter = log.presenter
                    log.presenter.onConnectionRecordsUpdated("<br />Chrome → example.com → direct")
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity {
                    assertEquals("Chrome → example.com → direct",
                        it.findViewById<android.widget.TextView>(R.id.tvConnectionLog).text.toString())
                }
                val longLog = (1..200).joinToString("<br />") { "Connection $it" }
                scenario.onActivity {
                    val pager = it.findViewById<ViewPager>(R.id.viewPager)
                    val adapter = pager.adapter as ViewPagerAdapter
                    val log = it.supportFragmentManager.findFragmentByTag(
                        "android:switcher:${R.id.viewPager}:${adapter.getItemId(adapter.getPagePosition(ViewPagerAdapter.PagerTitle.LOG))}") as ConnectionLogsFragment
                    log.presenter.onConnectionRecordsUpdated(longLog)
                }
                awaitLogBottom(scenario, "Connection 200")
                scenario.onActivity {
                    val pager = it.findViewById<ViewPager>(R.id.viewPager)
                    val adapter = pager.adapter as ViewPagerAdapter
                    val log = it.supportFragmentManager.findFragmentByTag(
                        "android:switcher:${R.id.viewPager}:${adapter.getItemId(adapter.getPagePosition(ViewPagerAdapter.PagerTitle.LOG))}") as ConnectionLogsFragment
                    val scroll = it.findViewById<android.widget.ScrollView>(R.id.svConnectionLog)
                    scroll.scrollTo(0, 0)
                    log.onScrollChanged()
                    assertTrue("Top of the list must allow auto-scroll like DNS", log.presenter.isAutoScrollAllowed())
                    log.presenter.onConnectionRecordsUpdated("$longLog<br />Latest connection")
                }
                awaitLogBottom(scenario, "Latest connection")
                scenario.onActivity {
                    val pager = it.findViewById<ViewPager>(R.id.viewPager)
                    val adapter = pager.adapter as ViewPagerAdapter
                    val log = it.supportFragmentManager.findFragmentByTag(
                        "android:switcher:${R.id.viewPager}:${adapter.getItemId(adapter.getPagePosition(ViewPagerAdapter.PagerTitle.LOG))}") as ConnectionLogsFragment
                    val scroll = it.findViewById<android.widget.ScrollView>(R.id.svConnectionLog)
                    log.presenter.onConnectionRecordsUpdated("$longLog<br />Invalidated snapshot")
                    scroll.scrollTo(0, scroll.height / 2)
                    log.onScrollChanged()
                    assertFalse(log.presenter.isAutoScrollAllowed())
                    scroll.scrollTo(0, scroll.getChildAt(0).bottom + scroll.paddingBottom - scroll.height)
                    log.onScrollChanged()
                    assertTrue(log.presenter.isAutoScrollAllowed())
                    log.presenter.onConnectionRecordsUpdated("$longLog<br />Latest connection")
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity {
                    assertTrue("Resuming must not render an invalidated queued snapshot",
                        it.findViewById<android.widget.TextView>(R.id.tvConnectionLog)
                            .text.endsWith("Latest connection"))
                }
                repeat(2) { phase ->
                    scenario.onActivity {
                        val pager = it.findViewById<ViewPager>(R.id.viewPager)
                        val adapter = pager.adapter as ViewPagerAdapter
                        val log = it.supportFragmentManager.findFragmentByTag(
                            "android:switcher:${R.id.viewPager}:${adapter.getItemId(adapter.getPagePosition(ViewPagerAdapter.PagerTitle.LOG))}") as ConnectionLogsFragment
                        val scroll = it.findViewById<android.widget.ScrollView>(R.id.svConnectionLog)
                        scroll.isSmoothScrollingEnabled = false
                        scroll.scrollTo(0, scroll.getChildAt(0).bottom + scroll.paddingBottom - scroll.height)
                        log.onScrollChanged()
                        assertTrue(log.presenter.isAutoScrollAllowed())
                        log.presenter.onConnectionRecordsUpdated("$longLog<br />Queued $phase")
                        val pause = Runnable {
                            scroll.scrollTo(0, scroll.height / 2)
                            log.onScrollChanged()
                        }
                        if (phase == 0) {
                            pause.run()
                        } else {
                            log.requireView().post(pause)
                        }
                    }
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                    scenario.onActivity {
                        val scroll = it.findViewById<android.widget.ScrollView>(R.id.svConnectionLog)
                        assertEquals("Queued update $phase must preserve paused scrolling",
                            scroll.height / 2, scroll.scrollY)
                        if (phase == 0) {
                            assertFalse(it.findViewById<android.widget.TextView>(R.id.tvConnectionLog)
                                .text.contains("Queued 0"))
                        }
                    }
                }
                scenario.recreate()
                assertFalse(previousPresenter!!.isActive())
                scenario.onActivity {
                    val pager = it.findViewById<ViewPager>(R.id.viewPager)
                    assertEquals(ViewPagerAdapter.PagerTitle.LOG,
                        (pager.adapter as ViewPagerAdapter).getPage(pager.currentItem))
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                var statusRefreshes = 0
                lateinit var observedAdapter: ViewPagerAdapter
                val observer = object : DataSetObserver() {
                    override fun onChanged() {
                        statusRefreshes++
                    }
                }
                scenario.onActivity {
                    observedAdapter = it.findViewById<ViewPager>(R.id.viewPager).adapter as ViewPagerAdapter
                    observedAdapter.registerDataSetObserver(observer)
                    for (module in listOf(ModulesStatusBroadcaster.FIREWALL, ModulesStatusBroadcaster.TOR)) {
                        LocalBroadcastManager.getInstance(it).sendBroadcastSync(
                            Intent(ModulesStatusBroadcaster.STATUS_ACTION)
                                .putExtra(ModulesStatusBroadcaster.MODULE_ARG, module))
                    }
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity {
                    observedAdapter.unregisterDataSetObserver(observer)
                    assertEquals("Status broadcasts must not rebuild tabs", 0, statusRefreshes)
                }
                preferences.edit().putBoolean(CONNECTION_LOGS, false).commit()
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity {
                    val pager = it.findViewById<ViewPager>(R.id.viewPager)
                    assertEquals(5, pager.adapter!!.count)
                    assertEquals(4, pager.currentItem)
                    assertEquals(ViewPagerAdapter.PagerTitle.LOG,
                        (pager.adapter as ViewPagerAdapter).getPage(pager.currentItem))
                    val tabs = it.findViewById<TabLayout>(R.id.tabs)
                    assertEquals(TabLayout.MODE_AUTO, tabs.tabMode)
                    assertEquals(it.getString(R.string.tvConnectionLogIdle),
                        it.findViewById<android.widget.TextView>(R.id.tvConnectionLog).text.toString())
                }
                preferences.edit().putBoolean(CONNECTION_LOGS, true).commit()
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity {
                    val tabs = it.findViewById<TabLayout>(R.id.tabs)
                    assertEquals(5, tabs.tabCount)
                    assertEquals(TabLayout.MODE_AUTO, tabs.tabMode)
                    val pager = it.findViewById<ViewPager>(R.id.viewPager)
                    assertEquals(ViewPagerAdapter.PagerTitle.LOG,
                        (pager.adapter as ViewPagerAdapter).getPage(pager.currentItem))
                }
                scenario.recreate()
                scenario.onActivity {
                    assertEquals(TabLayout.MODE_AUTO, it.findViewById<TabLayout>(R.id.tabs).tabMode)
                    it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                }
                awaitOrientation(scenario, Configuration.ORIENTATION_LANDSCAPE)
                scenario.onActivity {
                    assertNull(it.findViewById<ViewPager>(R.id.viewPager))
                    assertNotNull(it.findViewById<android.view.View>(R.id.DNSCryptfrg))
                }
            }
        } finally {
            preferences.edit().putBoolean(CONNECTION_LOGS, enabled).commit()
        }
    }
}
