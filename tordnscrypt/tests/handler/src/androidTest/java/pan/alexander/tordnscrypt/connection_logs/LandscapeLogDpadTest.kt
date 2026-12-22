package pan.alexander.tordnscrypt.connection_logs

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.AcceptedAgreementRule
import pan.alexander.tordnscrypt.MainActivity
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.TopFragment
import pan.alexander.tordnscrypt.domain.connection_records.ConnectionLogRecordsInteractor
import pan.alexander.tordnscrypt.domain.connection_records.OnConnectionLogRecordsUpdatedListener
import pan.alexander.tordnscrypt.utils.enums.ModuleState.RUNNING
import pan.alexander.tordnscrypt.utils.enums.OperationMode.VPN_MODE

@RunWith(AndroidJUnit4::class)
class LandscapeLogDpadTest {
    @get:Rule val agreement = AcceptedAgreementRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun await(scenario: ActivityScenario<MainActivity>, label: String, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            scenario.onActivity { ready = check() }
            if (ready) {
                return
            }
            SystemClock.sleep(25)
        }
        scenario.onActivity { assertTrue(label, check()) }
    }

    @Test fun dpadFocusesAndScrollsWholeLandscapeLog() {
        val states = ConnectionLogModuleStates(useProxyMode = true)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                await(scenario, "Landscape layout") {
                    instrumentation.targetContext.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                }
                await(scenario, "App initialization") { !TopFragment.initTasksRequired }
                lateinit var root: ViewGroup
                lateinit var list: RecyclerView
                lateinit var combined: CombinedLogsView
                lateinit var button: View
                val presenter = newLogPresenter {
                    object : ConnectionLogRecordsInteractor {
                        override fun addOnConnectionRecordsUpdatedListener(listener: OnConnectionLogRecordsUpdatedListener) = Unit
                        override fun removeOnConnectionRecordsUpdatedListener(listener: OnConnectionLogRecordsUpdatedListener) = Unit
                        override fun clearConnectionRecords() = Unit
                    }
                }
                scenario.onActivity { activity ->
                    root = activity.layoutInflater.inflate(R.layout.fragment_dnscrypt_run,
                        activity.window.decorView as ViewGroup, false) as ViewGroup
                    list = root.findViewById(R.id.rvDNSCryptLog)
                    button = root.findViewById<View>(R.id.btnDNSCryptStart).apply { isEnabled = true }
                    assertEquals(list.id, button.nextFocusDownId)
                    assertEquals(button.id, list.nextFocusUpId)
                    // Keep the fixture's navigation independent of the screen underneath it.
                    button.id = View.generateViewId()
                    list.id = View.generateViewId()
                    button.nextFocusDownId = list.id
                    list.nextFocusUpId = button.id
                    (activity.window.decorView as ViewGroup).addView(root)
                    combined = CombinedLogsView(list, presenter) { }
                    combined.setModuleText((1..200).joinToString("\n") { "DNSCrypt log line $it" }, false)
                    combined.start()
                }
                try {
                    await(scenario, "Initial module tail") {
                        list.childCount > 0 && list.canScrollVertically(-1) && !list.canScrollVertically(1)
                            && list.scrollState == RecyclerView.SCROLL_STATE_IDLE
                    }
                    scenario.onActivity {
                        assertFalse("Landscape module text must not take selection focus",
                            list.findViewById<TextView>(R.id.moduleLog).isTextSelectable)
                        button.requestFocus()
                    }
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                    scenario.onActivity {
                        assertTrue("Down from Start must focus the whole log", list.isFocused)
                        assertTrue(list.background.state.contains(android.R.attr.state_focused))
                    }
                    for (connections in listOf(false, true)) {
                        if (connections) {
                            scenario.onActivity {
                                states.setMode(VPN_MODE)
                                states.status.dnsCryptState = RUNNING
                                presenter.setLoggingEnabled(true)
                                presenter.onConnectionRecordsUpdated(syntheticRecords(
                                    (1..200).joinToString("<br />") { "Connection record $it" }))
                            }
                            await(scenario, "Mixed log tail") { list.adapter!!.itemCount == 201 && !list.canScrollVertically(1) }
                            scenario.onActivity {
                                assertFalse("Landscape connection fields must not take selection focus",
                                    list.findViewWithTag<TextView>(ConnectionLogField.HOSTNAME).isTextSelectable)
                            }
                        }
                        val offset = intArrayOf(0)
                        scenario.onActivity { offset[0] = list.computeVerticalScrollOffset() }
                        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
                        await(scenario, "Up scroll, connections=$connections") {
                            list.computeVerticalScrollOffset() < offset[0]
                                && list.scrollState == RecyclerView.SCROLL_STATE_IDLE
                        }
                        scenario.onActivity {
                            assertTrue("Scrolling must retain the log frame", list.isFocused)
                            assertFalse("Reading older logs must pause following", presenter.isAutoScrollAllowed())
                        }
                        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                        await(scenario, "Down scroll, connections=$connections") {
                            !list.canScrollVertically(1) && presenter.isAutoScrollAllowed()
                        }
                    }
                    scenario.onActivity {
                        (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(0, 0)
                    }
                    await(scenario, "Beginning of logs") { !list.canScrollVertically(-1) }
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
                    scenario.onActivity { assertTrue("Up at the beginning must return to Start", button.isFocused) }
                } finally {
                    scenario.onActivity {
                        combined.close()
                        (root.parent as ViewGroup).removeView(root)
                    }
                }
            }
        } finally {
            states.close()
        }
    }
}
