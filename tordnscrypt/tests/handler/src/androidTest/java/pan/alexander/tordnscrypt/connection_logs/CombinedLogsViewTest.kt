package pan.alexander.tordnscrypt.connection_logs

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Process
import android.os.SystemClock
import android.text.SpannedString
import android.text.Spanned
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.text.HtmlCompat
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.AcceptedAgreementRule
import pan.alexander.tordnscrypt.MainActivity
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.TopFragment
import pan.alexander.tordnscrypt.dnscrypt_fragment.DNSCryptRunFragment
import pan.alexander.tordnscrypt.domain.connection_records.ConnectionLogRecordsInteractor
import pan.alexander.tordnscrypt.domain.connection_records.OnConnectionLogRecordsUpdatedListener
import pan.alexander.tordnscrypt.domain.connection_records.entities.ConnectionLogRecord
import pan.alexander.tordnscrypt.domain.connection_records.entities.RoutingDirection
import pan.alexander.tordnscrypt.utils.enums.ModuleState.RUNNING
import pan.alexander.tordnscrypt.utils.enums.ModuleState.STOPPED
import pan.alexander.tordnscrypt.utils.enums.OperationMode.PROXY_MODE
import pan.alexander.tordnscrypt.utils.enums.OperationMode.VPN_MODE
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.CONNECTION_LOGS

@RunWith(AndroidJUnit4::class)
class CombinedLogsViewTest {
    @get:Rule val agreement = AcceptedAgreementRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun await(scenario: ActivityScenario<MainActivity>, label: String, check: (MainActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10000
        while (SystemClock.uptimeMillis() < deadline) {
            var done = false
            scenario.onActivity { done = check(it) }
            if (done) {
                return
            }
            SystemClock.sleep(25)
        }
        scenario.onActivity {
            val list = it.findViewById<RecyclerView>(R.id.rvDNSCryptLog)
            fail("$label: items=${list?.adapter?.itemCount}, height=${list?.height}, " +
                "canScrollDown=${list?.canScrollVertically(1)}, mode=${statesDescription()}")
        }
    }

    private fun statesDescription() = pan.alexander.tordnscrypt.modules.ModulesStatus.getInstance().let {
        "${it.mode}/${it.dnsCryptState}/${it.torState}/${it.firewallState}"
    }

    @Test fun moduleRowsPreserveSpansSizeAndEmptyTransitions() {
        lateinit var adapter: ConnectionLogsAdapter
        lateinit var holder: ConnectionLogsAdapter.DnsCryptLogHolder
        fun submit(rows: List<ConnectionLogItem>) {
            val committed = CountDownLatch(1)
            instrumentation.runOnMainSync {
                adapter.submitList(rows) { committed.countDown() }
            }
            assertTrue("Adapter diff did not commit", committed.await(5, TimeUnit.SECONDS))
        }
        instrumentation.runOnMainSync {
            val list = RecyclerView(instrumentation.targetContext).apply {
                layoutManager = LinearLayoutManager(context)
            }
            adapter = ConnectionLogsAdapter(24f)
            holder = adapter.createViewHolder(list, 1) as ConnectionLogsAdapter.DnsCryptLogHolder
        }
        val text = HtmlCompat.fromHtml("<b>DNSCrypt</b> output", HtmlCompat.FROM_HTML_MODE_LEGACY)
        submit(listOf(DnsCryptLogRow(SpannedString.valueOf(text))))
        instrumentation.runOnMainSync {
            adapter.bindViewHolder(holder, 0)
            assertEquals(1, adapter.itemCount)
            assertEquals("DNSCrypt output", holder.binding.moduleLog.text.toString())
            assertTrue((holder.binding.moduleLog.text as Spanned).getSpans(0, 8,
                android.text.style.StyleSpan::class.java).isNotEmpty())
            adapter.setTextSize(48f)
            adapter.bindViewHolder(holder, 0)
            assertEquals(48f, holder.binding.moduleLog.textSize, 0.01f)
        }
        submit(listOf(DnsCryptLogRow(SpannedString("DNSCrypt change"))))
        instrumentation.runOnMainSync {
            adapter.bindViewHolder(holder, 0)
            assertEquals("DNSCrypt change", holder.binding.moduleLog.text.toString())
        }
        submit(emptyList())
        instrumentation.runOnMainSync { assertEquals(0, adapter.itemCount) }
    }

    @Test fun landscapeCombinesStructuredRowsWithoutPortraitEmptyStates() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(instrumentation.targetContext)
        val savedLogging = preferences.getBoolean(CONNECTION_LOGS, true)
        val savedSize = TopFragment.logsTextSize
        val appPreferences = instrumentation.targetContext.getSharedPreferences(
            pan.alexander.tordnscrypt.di.SharedPreferencesModule.APP_PREFERENCES_NAME,
            android.content.Context.MODE_PRIVATE)
        val savedPreferenceSize = if (appPreferences.contains("LogsTextSize")) {
            appPreferences.getFloat("LogsTextSize", 0f)
        } else {
            null
        }
        val initialSize = instrumentation.targetContext.resources.getDimension(R.dimen.fragment_log_text_size)
        appPreferences.edit().putFloat("LogsTextSize", initialSize).commit()
        TopFragment.logsTextSize = initialSize
        val states = ConnectionLogModuleStates(useProxyMode = true)
        val savedFixTTL = states.status.isFixTTL
        states.status.isFixTTL = false
        val firewall = pan.alexander.tordnscrypt.modules.ModulesStatus::class.java
            .getDeclaredField("firewallState").apply { isAccessible = true }
        preferences.edit().putBoolean(CONNECTION_LOGS, true).commit()
        var adds = 0
        var removes = 0
        val presenter = newLogPresenter {
            object : ConnectionLogRecordsInteractor {
                override fun addOnConnectionRecordsUpdatedListener(listener: OnConnectionLogRecordsUpdatedListener) { adds++ }
                override fun removeOnConnectionRecordsUpdatedListener(listener: OnConnectionLogRecordsUpdatedListener) { removes++ }
                override fun clearConnectionRecords() { fail("Display must not clear history") }
            }
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                await(scenario, "Initial landscape") { it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                    && it.findViewById<RecyclerView>(R.id.rvDNSCryptLog) != null }
                await(scenario, "App initialization") { !TopFragment.initTasksRequired }
                lateinit var list: RecyclerView
                lateinit var combined: CombinedLogsView
                lateinit var adapter: ConnectionLogsAdapter
                val packet = ConnectionLogRecord(System.currentTimeMillis(),
                    listOf("a53a9a7f069fd1b6c.dualstack.awsglobalaccelerator.com"),
                    uid = Process.myUid(), destination = "2600:9000:a61f:527c:8e4a:4b48:bbfd:c9bb", port = 443, protocol = 6,
                    hasDns = true, direction = RoutingDirection.PROXY)
                scenario.onActivity { activity ->
                    list = activity.findViewById(R.id.rvDNSCryptLog)
                    val fragment = activity.supportFragmentManager.fragments
                        .filterIsInstance<DNSCryptRunFragment>().single {
                            it.view?.findViewById<RecyclerView>(R.id.rvDNSCryptLog) === list
                        }
                    (fragment.presenter as pan.alexander.tordnscrypt.dnscrypt_fragment.DNSCryptFragmentPresenter).onStop()
                    val field = DNSCryptRunFragment::class.java.getDeclaredField("combinedLogs").apply { isAccessible = true }
                    (field.get(fragment) as CombinedLogsView).close()
                    combined = CombinedLogsView(list, presenter) { }
                    field.set(fragment, combined)
                    combined.setModuleText("DNSCrypt version", true)
                    states.setMode(VPN_MODE)
                    firewall.set(states.status, RUNNING)
                    combined.start()
                    adapter = list.adapter as ConnectionLogsAdapter
                    assertEquals(1, adapter.itemCount)
                    assertNull(activity.findViewById<TextView>(R.id.tvConnectionLog))
                    assertNull(activity.findViewById<TextView>(R.id.tvDNSCryptLog))
                    presenter.onConnectionRecordsUpdated(listOf(packet))
                }
                await(scenario, "First connection") { adapter.currentList.count { it is ConnectionLogRow } == 1 && adapter.itemCount == 1 }
                await(scenario, "Wrapped hostname") {
                    val field = list.findViewWithTag<TextView>(ConnectionLogField.HOSTNAME)
                    field != null && field.lineCount > 1
                }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                scenario.onActivity {
                    val descendantFocusability = list.descendantFocusability
                    try {
                        list.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                        assertTrue("D-pad navigation must be able to focus the log list", list.requestFocus())
                    } finally {
                        list.descendantFocusability = descendantFocusability
                    }
                    assertTrue(list.isFocused)
                    assertTrue(list.background.state.contains(android.R.attr.state_focused))
                }
                val location = IntArray(2)
                scenario.onActivity { list.getLocationOnScreen(location) }
                val touchTime = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(touchTime, SystemClock.uptimeMillis(), action,
                        location[0] + 8f, location[1] + 8f, 0)
                    try {
                        instrumentation.sendPointerSync(event)
                    } finally {
                        event.recycle()
                    }
                }
                scenario.onActivity {
                    assertTrue(list.isInTouchMode)
                    assertFalse("Touch interaction must not retain the D-pad frame", list.isFocused)
                    assertFalse(list.background.state.contains(android.R.attr.state_focused))
                    val field = list.findViewWithTag<TextView>(ConnectionLogField.HOSTNAME)
                    assertTrue("Connection fields must remain selectable", field.isTextSelectable)
                    assertTrue("Touch users must still be able to focus selectable text", field.requestFocus())
                    assertFalse(list.isFocused)
                }
                instrumentation.waitForIdleSync()
                val screenshot = instrumentation.uiAutomation.takeScreenshot()
                if (screenshot != null) {
                    try {
                        java.io.File(instrumentation.targetContext.cacheDir, "landscape-inline-arrows.png")
                            .outputStream().use { output ->
                                assertTrue(screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output))
                            }
                    } finally {
                        screenshot.recycle()
                    }
                }
                scenario.onActivity {
                    assertEquals(ConnectionLogIcon.PROXY, adapter.currentList.filterIsInstance<ConnectionLogRow>().single().parts.last().icon)
                    combined.setModuleText(HtmlCompat.fromHtml("<b>DNSCrypt output</b>", 0), false)
                }
                await(scenario, "Both log types") { adapter.itemCount == 2 }
                scenario.onActivity {
                    combined.setTextSize(40f)
                    combined.setModuleText("DNSCrypt changed", false)
                    presenter.onConnectionRecordsUpdated((1..200).map { packet.copy(time = it.toLong()) })
                    list.post { combined.setModuleText("DNSCrypt latest", false) }
                }
                await(scenario, "Follow 200 records") { adapter.currentList.count { it is ConnectionLogRow } == 200
                    && adapter.currentList.filterIsInstance<DnsCryptLogRow>().singleOrNull()?.text?.toString() == "DNSCrypt latest"
                    && !list.canScrollVertically(1) && list.scrollState == RecyclerView.SCROLL_STATE_IDLE }
                lateinit var tailProbe: TailScrollProbe
                scenario.onActivity {
                    tailProbe = TailScrollProbe(list, 200L)
                    presenter.onConnectionRecordsUpdated((2..201).map { packet.copy(time = it.toLong()) })
                }
                await(scenario, "Smooth bounded-tail update") {
                    adapter.currentList.filterIsInstance<ConnectionLogRow>().lastOrNull()?.record?.time == 201L
                        && !list.canScrollVertically(1) && list.scrollState == RecyclerView.SCROLL_STATE_IDLE
                }
                scenario.onActivity {
                    try {
                        tailProbe.assertSmoothForwardScroll()
                    } finally {
                        tailProbe.close()
                    }
                    (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(80, 0)
                }
                await(scenario, "Pause in middle") { !presenter.isAutoScrollAllowed() }
                scenario.onActivity {
                    presenter.onConnectionRecordsUpdated(listOf(packet))
                    assertEquals(200, adapter.currentList.count { it is ConnectionLogRow })
                    preferences.edit().putBoolean(CONNECTION_LOGS, false).commit()
                }
                await(scenario, "Disable logging") { adapter.currentList.count { it is ConnectionLogRow } == 0 }
                scenario.onActivity {
                    combined.setModuleText("DNSCrypt version", true)
                    assertEquals(1, adapter.itemCount)
                    combined.stop()
                    presenter.onConnectionRecordsUpdated(listOf(packet))
                    states.setMode(PROXY_MODE)
                    preferences.edit().putBoolean(CONNECTION_LOGS, true).commit()
                    combined.start()
                    presenter.onConnectionRecordsUpdated(listOf(packet))
                }
                await(scenario, "Proxy mode") { adapter.currentList.count { it is ConnectionLogRow } == 0 && adapter.itemCount == 1 }
                scenario.onActivity {
                    combined.close()
                    assertEquals(adds, removes)
                    firewall.set(states.status, STOPPED)
                    it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
                await(scenario, "Restore portrait") { it.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
                    && it.findViewById<TextView>(R.id.tvDNSCryptLog) != null }
                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                await(scenario, "Restore landscape") { it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                    && it.findViewById<RecyclerView>(R.id.rvDNSCryptLog)?.childCount == 1 }
                scenario.onActivity {
                    val restored = it.findViewById<RecyclerView>(R.id.rvDNSCryptLog)
                    assertTrue(restored.adapter is ConnectionLogsAdapter)
                    assertEquals(it.getString(R.string.tvDNSDefaultLog) + " " + TopFragment.DNSCryptVersion,
                        restored.findViewById<TextView>(R.id.moduleLog).text.toString())
                }
            }
        } finally {
            preferences.edit().putBoolean(CONNECTION_LOGS, savedLogging).commit()
            TopFragment.logsTextSize = savedSize
            if (savedPreferenceSize == null) {
                appPreferences.edit().remove("LogsTextSize").commit()
            } else {
                appPreferences.edit().putFloat("LogsTextSize", savedPreferenceSize).commit()
            }
            states.status.isFixTTL = savedFixTTL
            states.close()
        }
    }
}
