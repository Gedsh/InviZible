package pan.alexander.tordnscrypt.main_fragment

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.database.DataSetObserver
import android.os.SystemClock
import android.widget.TextView
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager.widget.ViewPager
import com.google.android.material.tabs.TabLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import pan.alexander.tordnscrypt.AcceptedAgreementRule
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.MainActivity
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.connection_logs.ConnectionLogRow
import pan.alexander.tordnscrypt.connection_logs.ConnectionLogsAdapter
import pan.alexander.tordnscrypt.connection_logs.ConnectionLogsFragment
import pan.alexander.tordnscrypt.connection_logs.onConnectionRecordsUpdated
import pan.alexander.tordnscrypt.connection_logs.useSyntheticRecords
import pan.alexander.tordnscrypt.modules.ModulesStatusBroadcaster
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.CONNECTION_LOGS

@RunWith(AndroidJUnit4::class)
class MainTabsTest {
    @get:Rule val acceptedAgreement = AcceptedAgreementRule()

    private fun log(activity: MainActivity): ConnectionLogsFragment {
        val pager = activity.findViewById<ViewPager>(R.id.viewPager)
        val adapter = pager.adapter as ViewPagerAdapter
        return activity.supportFragmentManager.findFragmentByTag(
            "android:switcher:${R.id.viewPager}:${adapter.getItemId(adapter.getPagePosition(ViewPagerAdapter.PagerTitle.LOG))}"
        ) as ConnectionLogsFragment
    }

    private fun await(scenario: ActivityScenario<MainActivity>, condition: (MainActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            scenario.onActivity { ready = condition(it) }
            if (ready) {
                return
            }
            SystemClock.sleep(25)
        }
        fail("Tabs or logs did not reach the expected state")
    }

    private fun awaitBottom(scenario: ActivityScenario<MainActivity>, last: String) {
        await(scenario) {
            val list = it.findViewById<RecyclerView>(R.id.rvConnectionLog)
            (list.adapter as ConnectionLogsAdapter).currentList.filterIsInstance<ConnectionLogRow>().lastOrNull()?.record?.domains?.single() == last
                && list.canScrollVertically(-1) && !list.canScrollVertically(1)
        }
    }

    @Test fun logSelectionSurvivesRecreationAndLoggingSettings() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val enabled = preferences.getBoolean(CONNECTION_LOGS, true)
        preferences.edit().putBoolean(CONNECTION_LOGS, true).commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
                await(scenario) { it.findViewById<ViewPager>(R.id.viewPager) != null }
                scenario.onActivity {
                    val pager = it.findViewById<ViewPager>(R.id.viewPager)
                    assertEquals(5, pager.adapter!!.count)
                    pager.setCurrentItem((pager.adapter as ViewPagerAdapter).getPagePosition(ViewPagerAdapter.PagerTitle.LOG), false)
                }
                await(scenario) { log(it).isResumed }
                scenario.onActivity { log(it).useSyntheticRecords() }
                val longLog = (1..200).joinToString("<br />") { "Connection $it" }
                scenario.onActivity { log(it).presenter.onConnectionRecordsUpdated(longLog) }
                awaitBottom(scenario, "Connection 200")
                scenario.onActivity {
                    (it.findViewById<RecyclerView>(R.id.rvConnectionLog).layoutManager as LinearLayoutManager)
                        .scrollToPositionWithOffset(0, 0)
                }
                await(scenario) { !it.findViewById<RecyclerView>(R.id.rvConnectionLog).canScrollVertically(-1) }
                scenario.onActivity {
                    log(it).onScrollChanged()
                    assertTrue(log(it).presenter.isAutoScrollAllowed())
                    log(it).presenter.onConnectionRecordsUpdated("$longLog<br />Latest connection")
                }
                awaitBottom(scenario, "Latest connection")
                repeat(2) { phase ->
                    scenario.onActivity {
                        val fragment = log(it)
                        val list = it.findViewById<RecyclerView>(R.id.rvConnectionLog)
                        fragment.presenter.onConnectionRecordsUpdated("$longLog<br />Queued $phase")
                        val pause = Runnable {
                            list.scrollBy(0, -list.height / 2)
                            fragment.onScrollChanged()
                        }
                        if (phase == 0) {
                            pause.run()
                        } else {
                            fragment.requireView().post(pause)
                        }
                    }
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                    scenario.onActivity {
                        val list = it.findViewById<RecyclerView>(R.id.rvConnectionLog)
                        assertTrue(list.canScrollVertically(-1) && list.canScrollVertically(1))
                        assertFalse(log(it).presenter.isAutoScrollAllowed())
                        if (phase == 0) {
                            assertFalse((list.adapter as ConnectionLogsAdapter).currentList.filterIsInstance<ConnectionLogRow>().any { row -> row.record.domains == listOf("Queued 0") })
                        }
                        list.scrollToPosition(list.adapter!!.itemCount - 1)
                    }
                    await(scenario) { !it.findViewById<RecyclerView>(R.id.rvConnectionLog).canScrollVertically(1) }
                    scenario.onActivity {
                        log(it).onScrollChanged()
                        log(it).presenter.onConnectionRecordsUpdated("$longLog<br />Latest connection")
                    }
                    awaitBottom(scenario, "Latest connection")
                }
                var previous: ConnectionLogsFragment? = null
                scenario.onActivity { previous = log(it) }
                scenario.recreate()
                assertFalse(previous!!.presenter.isActive())
                scenario.onActivity {
                    val pager = it.findViewById<ViewPager>(R.id.viewPager)
                    assertEquals(ViewPagerAdapter.PagerTitle.LOG, (pager.adapter as ViewPagerAdapter).getPage(pager.currentItem))
                }
                var refreshes = 0
                val observer = object : DataSetObserver() {
                    override fun onChanged() { refreshes++ }
                }
                scenario.onActivity {
                    val adapter = it.findViewById<ViewPager>(R.id.viewPager).adapter!!
                    adapter.registerDataSetObserver(observer)
                    for (module in listOf(ModulesStatusBroadcaster.FIREWALL, ModulesStatusBroadcaster.TOR)) {
                        LocalBroadcastManager.getInstance(it).sendBroadcastSync(Intent(ModulesStatusBroadcaster.STATUS_ACTION)
                            .putExtra(ModulesStatusBroadcaster.MODULE_ARG, module))
                    }
                    adapter.unregisterDataSetObserver(observer)
                    assertEquals(0, refreshes)
                }
                preferences.edit().putBoolean(CONNECTION_LOGS, false).commit()
                await(scenario) { it.findViewById<ViewPager>(R.id.viewPager).currentItem == 4 }
                scenario.onActivity {
                    assertEquals(it.getString(R.string.tvConnectionLogIdle), it.findViewById<TextView>(R.id.tvConnectionLog).text.toString())
                    assertEquals(0, it.findViewById<RecyclerView>(R.id.rvConnectionLog).adapter!!.itemCount)
                    assertEquals(TabLayout.MODE_AUTO, it.findViewById<TabLayout>(R.id.tabs).tabMode)
                }
                preferences.edit().putBoolean(CONNECTION_LOGS, true).commit()
                scenario.recreate()
                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                await(scenario) { it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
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
