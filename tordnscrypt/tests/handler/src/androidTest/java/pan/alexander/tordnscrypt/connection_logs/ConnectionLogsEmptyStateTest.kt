package pan.alexander.tordnscrypt.connection_logs

import android.content.pm.ActivityInfo
import android.os.Parcelable
import android.os.SystemClock
import android.text.Spanned
import android.text.style.SuperscriptSpan
import android.util.SparseArray
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager.widget.ViewPager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.MainActivity
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.TopFragment
import pan.alexander.tordnscrypt.main_fragment.ViewPagerAdapter
import pan.alexander.tordnscrypt.utils.DotsWave
import pan.alexander.tordnscrypt.utils.enums.ModuleState.RUNNING
import pan.alexander.tordnscrypt.utils.enums.ModuleState.STARTING
import pan.alexander.tordnscrypt.utils.enums.ModuleState.STOPPING
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.CONNECTION_LOGS
import pan.alexander.tordnscrypt.utils.enums.OperationMode.PROXY_MODE
import pan.alexander.tordnscrypt.utils.enums.OperationMode.VPN_MODE

@RunWith(AndroidJUnit4::class)
class ConnectionLogsEmptyStateTest {
    private fun assertEmptyLog(text: TextView) {
        val value = text.text.toString()
        assertTrue("Paused or resumed LOG must not retain old records",
            value == ".".repeat(DotsWave.DOT_COUNT)
                || value == text.context.getString(R.string.tvConnectionLogIdle))
        assertEquals(Gravity.CENTER, text.gravity)
    }

    private fun log(activity: MainActivity): ConnectionLogsFragment? {
        val pager = activity.findViewById<ViewPager>(R.id.viewPager) ?: return null
        val adapter = pager.adapter as ViewPagerAdapter
        return activity.supportFragmentManager.findFragmentByTag(
            "android:switcher:${R.id.viewPager}:${adapter.getItemId(adapter.getPagePosition(ViewPagerAdapter.PagerTitle.LOG))}"
        ) as? ConnectionLogsFragment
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
        fail("LOG did not reach the expected state")
    }

    @Test fun emptyWaveIsCenteredAndAnimatesOnlyWhileVisibleAndEmpty() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val logTextSize = TopFragment.logsTextSize.takeIf { it > 0 }
            ?: context.resources.getDimension(R.dimen.fragment_log_text_size)
        val enabled = preferences.getBoolean(CONNECTION_LOGS, true)
        val modules = ConnectionLogModuleStates(useProxyMode = true)
        preferences.edit().putBoolean(CONNECTION_LOGS, true).commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
                await(scenario) { it.findViewById<ViewPager>(R.id.viewPager) != null }
                scenario.onActivity {
                    val pager = it.findViewById<ViewPager>(R.id.viewPager)
                    pager.setCurrentItem((pager.adapter as ViewPagerAdapter)
                        .getPagePosition(ViewPagerAdapter.PagerTitle.LOG), false)
                }
                await(scenario) { log(it)?.isResumed == true }
                await(scenario) {
                    val dns = it.findViewById<ScrollView>(R.id.svDNSCryptLog)
                    val logs = log(it)!!.requireView().findViewById<ScrollView>(R.id.svConnectionLog)
                    dns != null && dns.height > 0 && logs.height > 0
                }
                await(scenario) {
                    val text = it.findViewById<TextView>(R.id.tvDNSCryptLog)
                    text.text.toString() == it.getString(R.string.tvDNSDefaultLog) + " " + TopFragment.DNSCryptVersion
                        && text.gravity == Gravity.CENTER
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity {
                    val dnsCard = it.findViewById<ScrollView>(R.id.svDNSCryptLog).parent as View
                    val logCard = log(it)!!.requireView()
                        .findViewById<ScrollView>(R.id.svConnectionLog).parent as View
                    val dnsPosition = IntArray(2)
                    val logPosition = IntArray(2)
                    dnsCard.getLocationInWindow(dnsPosition)
                    logCard.getLocationInWindow(logPosition)
                    assertEquals(dnsPosition[1], logPosition[1])
                    assertEquals(dnsPosition[1] + dnsCard.height, logPosition[1] + logCard.height)
                    val text = log(it)!!.requireView().findViewById<TextView>(R.id.tvConnectionLog)
                    assertEquals(it.getString(R.string.tvConnectionLogIdle), text.text.toString())
                    assertEquals(Gravity.CENTER, text.gravity)
                    assertEquals(logTextSize, text.textSize, 0.01f)
                    val dnsText = it.findViewById<TextView>(R.id.tvDNSCryptLog)
                    dnsText.getLocationInWindow(dnsPosition)
                    text.getLocationInWindow(logPosition)
                    assertEquals((dnsPosition[1] + dnsText.baseline).toFloat(),
                        (logPosition[1] + text.baseline).toFloat(), 1f)
                    it.mainFragment.dnsCryptFragmentPresenter.onStop()
                    modules.setMode(PROXY_MODE)
                    modules.status.dnsCryptState = RUNNING
                    log(it)!!.presenter.onConnectionRecordsUpdated("")
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                var proxyIdleText: CharSequence? = null
                scenario.onActivity {
                    val text = log(it)!!.requireView().findViewById<TextView>(R.id.tvConnectionLog)
                    assertEquals(it.getString(R.string.tvConnectionLogIdle), text.text.toString())
                    assertEquals(Gravity.CENTER, text.gravity)
                    assertEquals(logTextSize, text.textSize, 0.01f)
                    proxyIdleText = text.text
                }
                SystemClock.sleep(DotsWave.FRAME_INTERVAL_MS * 3)
                scenario.onActivity {
                    assertSame(proxyIdleText, log(it)!!.requireView().findViewById<TextView>(R.id.tvConnectionLog).text)
                    modules.setMode(VPN_MODE)
                    modules.status.dnsCryptState = RUNNING
                    log(it)!!.presenter.onConnectionRecordsUpdated("")
                }
                await(scenario) {
                    log(it)!!.requireView().findViewById<TextView>(R.id.tvConnectionLog)
                        .text.toString() == ".".repeat(DotsWave.DOT_COUNT)
                }
                var initialFrame: CharSequence? = null
                await(scenario) {
                    val scroll = log(it)!!.requireView().findViewById<ScrollView>(R.id.svConnectionLog)
                    val text = scroll.findViewById<TextView>(R.id.tvConnectionLog)
                    text.height >= scroll.height && scroll.height > 0
                }
                scenario.onActivity {
                    val text = log(it)!!.requireView().findViewById<TextView>(R.id.tvConnectionLog)
                    assertEquals(Gravity.CENTER, text.gravity)
                    assertEquals(logTextSize * 1.5f, text.textSize, 0.01f)
                    assertEquals(".".repeat(DotsWave.DOT_COUNT), text.text.toString())
                    val frame = text.text as Spanned
                    assertEquals(1, frame.getSpans(0, frame.length, SuperscriptSpan::class.java).size)
                    initialFrame = frame
                }
                await(scenario) {
                    log(it)!!.requireView().findViewById<TextView>(R.id.tvConnectionLog).text !== initialFrame
                }
                scenario.onActivity { it.findViewById<ViewPager>(R.id.viewPager).setCurrentItem(0, false) }
                await(scenario) { log(it)?.isResumed == false }
                var hiddenFrame: CharSequence? = null
                scenario.onActivity {
                    hiddenFrame = log(it)!!.requireView().findViewById<TextView>(R.id.tvConnectionLog).text
                }
                SystemClock.sleep(DotsWave.FRAME_INTERVAL_MS * 3)
                scenario.onActivity {
                    assertSame(hiddenFrame, log(it)!!.requireView().findViewById<TextView>(R.id.tvConnectionLog).text)
                    modules.status.dnsCryptState = RUNNING
                    val pager = it.findViewById<ViewPager>(R.id.viewPager)
                    pager.setCurrentItem((pager.adapter as ViewPagerAdapter)
                        .getPagePosition(ViewPagerAdapter.PagerTitle.LOG), false)
                }
                await(scenario) { log(it)?.isResumed == true }
                await(scenario) {
                    log(it)!!.requireView().findViewById<TextView>(R.id.tvConnectionLog).text !== hiddenFrame
                }
                scenario.onActivity {
                    log(it)!!.useSyntheticRecords()
                    log(it)!!.presenter.onConnectionRecordsUpdated("Chrome → example.com → direct")
                }
                await(scenario) {
                    val scroll = log(it)!!.requireView().findViewById<ScrollView>(R.id.svConnectionLog)
                    val text = scroll.findViewById<TextView>(R.id.tvConnectionLog)
                    text.text.toString() == "Chrome → example.com → direct"
                        && text.totalPaddingTop > scroll.height / 2
                }
                var rendered: CharSequence? = null
                scenario.onActivity {
                    val text = log(it)!!.requireView().findViewById<TextView>(R.id.tvConnectionLog)
                    assertEquals(Gravity.BOTTOM or Gravity.START, text.gravity)
                    assertEquals(logTextSize, text.textSize, 0.01f)
                    val scroll = log(it)!!.requireView().findViewById<ScrollView>(R.id.svConnectionLog)
                    assertTrue(scroll.isFillViewport)
                    assertEquals(text.height - text.totalPaddingBottom,
                        text.totalPaddingTop + text.layout.getLineBottom(text.lineCount - 1))
                    rendered = text.text
                }
                SystemClock.sleep(DotsWave.FRAME_INTERVAL_MS * 3)
                scenario.onActivity {
                    assertSame(rendered, log(it)!!.requireView().findViewById<TextView>(R.id.tvConnectionLog).text)
                }
                var pausedText: TextView? = null
                scenario.onActivity {
                    pausedText = log(it)!!.requireView().findViewById(R.id.tvConnectionLog)
                }
                scenario.moveToState(Lifecycle.State.CREATED)
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    assertEmptyLog(pausedText!!)
                }
                scenario.moveToState(Lifecycle.State.RESUMED)
                await(scenario) { log(it)?.isResumed == true }
                scenario.onActivity {
                    val fragment = log(it)!!
                    val text = fragment.requireView().findViewById<TextView>(R.id.tvConnectionLog)
                    assertEmptyLog(text)
                    it.mainFragment.dnsCryptFragmentPresenter.onStop()
                    modules.setMode(VPN_MODE)
                    modules.status.dnsCryptState = RUNNING
                    fragment.presenter.onConnectionRecordsUpdated("")
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity {
                    log(it)!!.presenter.onConnectionRecordsUpdated("Chrome → example.com → direct")
                }
                await(scenario) {
                    log(it)!!.requireView().findViewById<TextView>(R.id.tvConnectionLog)
                        .text.toString() == "Chrome → example.com → direct"
                }
                scenario.onActivity {
                    val fragment = log(it)!!
                    val saved = SparseArray<Parcelable>()
                    fragment.requireView().saveHierarchyState(saved)
                    val restored = it.layoutInflater.inflate(R.layout.fragment_connection_logs, FrameLayout(it), false)
                    restored.restoreHierarchyState(saved)
                    assertTrue(restored.findViewById<TextView>(R.id.tvConnectionLog).text.isEmpty())
                    it.findViewById<ViewPager>(R.id.viewPager).setCurrentItem(0, false)
                }
                await(scenario) { log(it)?.isResumed == false }
                scenario.onActivity {
                    val fragment = log(it)!!
                    assertEmptyLog(fragment.requireView().findViewById(R.id.tvConnectionLog))
                    val pager = it.findViewById<ViewPager>(R.id.viewPager)
                    pager.setCurrentItem((pager.adapter as ViewPagerAdapter)
                        .getPagePosition(ViewPagerAdapter.PagerTitle.LOG), false)
                }
                await(scenario) { log(it)?.isResumed == true }
                scenario.onActivity {
                    modules.status.dnsCryptState = RUNNING
                    log(it)!!.presenter.setAutoScroll(false)
                    log(it)!!.presenter.onConnectionRecordsUpdated("")
                }
                await(scenario) {
                    val text = log(it)!!.requireView().findViewById<TextView>(R.id.tvConnectionLog)
                    text.gravity == Gravity.CENTER && text.text.toString() == ".".repeat(DotsWave.DOT_COUNT)
                }
                scenario.onActivity {
                    modules.status.dnsCryptState = STOPPING
                }
                await(scenario) {
                    log(it)!!.requireView().findViewById<TextView>(R.id.tvConnectionLog)
                        .text.toString() == it.getString(R.string.tvConnectionLogIdle)
                }
                var idleText: CharSequence? = null
                scenario.onActivity {
                    val scroll = log(it)!!.requireView().findViewById<ScrollView>(R.id.svConnectionLog)
                    val text = scroll.findViewById<TextView>(R.id.tvConnectionLog)
                    assertTrue(scroll.isFillViewport)
                    assertEquals(Gravity.CENTER, text.gravity)
                    assertEquals(logTextSize, text.textSize, 0.01f)
                    idleText = text.text
                }
                SystemClock.sleep(DotsWave.FRAME_INTERVAL_MS * 3)
                scenario.onActivity {
                    assertSame(idleText, log(it)!!.requireView().findViewById<TextView>(R.id.tvConnectionLog).text)
                    modules.status.torState = STARTING
                    log(it)!!.presenter.onConnectionRecordsUpdated("")
                }
                await(scenario) {
                    val text = log(it)!!.requireView().findViewById<TextView>(R.id.tvConnectionLog)
                    text.text.toString() == ".".repeat(DotsWave.DOT_COUNT)
                        && text.textSize == logTextSize * 1.5f
                }
                scenario.onActivity { modules.setMode(PROXY_MODE) }
                await(scenario) {
                    val text = log(it)!!.requireView().findViewById<TextView>(R.id.tvConnectionLog)
                    text.text.toString() == it.getString(R.string.tvConnectionLogIdle)
                        && text.textSize == logTextSize
                }
            }
        } finally {
            modules.close()
            preferences.edit().putBoolean(CONNECTION_LOGS, enabled).commit()
        }
    }
}
