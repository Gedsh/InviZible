package pan.alexander.tordnscrypt.connection_logs

import android.content.pm.ActivityInfo
import android.os.Process
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.MotionEvent
import android.view.ViewTreeObserver
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager.widget.ViewPager
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import pan.alexander.tordnscrypt.AcceptedAgreementRule
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.MainActivity
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.TopFragment
import pan.alexander.tordnscrypt.domain.connection_records.entities.ConnectionLogRecord
import pan.alexander.tordnscrypt.domain.connection_records.entities.ConnectionProtocol
import pan.alexander.tordnscrypt.domain.connection_records.entities.RoutingDecision
import pan.alexander.tordnscrypt.domain.connection_records.entities.RoutingDirection
import pan.alexander.tordnscrypt.main_fragment.ViewPagerAdapter
import pan.alexander.tordnscrypt.utils.DotsWave
import pan.alexander.tordnscrypt.utils.enums.ModuleState.RUNNING
import pan.alexander.tordnscrypt.utils.enums.ModuleState.STOPPING
import pan.alexander.tordnscrypt.utils.enums.OperationMode.VPN_MODE
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.CONNECTION_LOGS

@RunWith(AndroidJUnit4::class)
class ConnectionLogsEmptyStateTest {
    @get:Rule val acceptedAgreement = AcceptedAgreementRule()

    private fun pinch(list: RecyclerView) {
        val start = SystemClock.uptimeMillis()
        val initialSpan = list.width * 0.2f
        val finalSpan = list.width * 0.7f
        val properties = Array(2) { index -> MotionEvent.PointerProperties().apply {
            id = index
            toolType = MotionEvent.TOOL_TYPE_FINGER
        } }
        fun send(action: Int, count: Int, span: Float, delay: Long) {
            val coordinates = Array(2) { index -> MotionEvent.PointerCoords().apply {
                x = 40f + index * span
                y = list.height - 30f
                pressure = 1f
                size = 1f
            } }
            val event = MotionEvent.obtain(start, start + delay, action, count, properties,
                coordinates, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
            list.dispatchTouchEvent(event)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 1, initialSpan, 0)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, initialSpan, 16)
        for (step in 1..6) {
            send(MotionEvent.ACTION_MOVE, 2, initialSpan + (finalSpan - initialSpan) * step / 6, 16L + step * 16)
        }
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, finalSpan, 128)
        send(MotionEvent.ACTION_UP, 1, finalSpan, 144)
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

    private fun fields(list: RecyclerView): List<TextView> {
        val row = list.getChildAt(0) as android.view.ViewGroup
        return (0 until row.childCount).mapNotNull { index ->
            (row.getChildAt(index) as? TextView)?.takeIf { it.visibility == View.VISIBLE }
        }
    }

    private fun iconLabels(list: RecyclerView): List<String> = fields(list).flatMap { field ->
        val text = field.text as? android.text.Spanned ?: return@flatMap emptyList()
        text.getSpans(0, text.length, InlineLogIconSpan::class.java).map {
            text.subSequence(text.getSpanStart(it), text.getSpanEnd(it)).toString()
        }
    }

    @Test fun emptyWaveAndSeparateFieldsFollowVisibilityAndLifecycle() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val enabled = preferences.getBoolean(CONNECTION_LOGS, true)
        val savedTextSize = TopFragment.logsTextSize
        val appPreferences = context.getSharedPreferences(
            pan.alexander.tordnscrypt.di.SharedPreferencesModule.APP_PREFERENCES_NAME,
            android.content.Context.MODE_PRIVATE)
        val savedPreferenceSize = if (appPreferences.contains("LogsTextSize")) {
            appPreferences.getFloat("LogsTextSize", 0f)
        } else {
            null
        }
        val initialSize = context.resources.getDimension(R.dimen.fragment_log_text_size)
        appPreferences.edit().putFloat("LogsTextSize", initialSize).commit()
        TopFragment.logsTextSize = initialSize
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
                scenario.onActivity {
                    val text = it.findViewById<TextView>(R.id.tvConnectionLog)
                    assertEquals(it.getString(R.string.tvConnectionLogIdle), text.text.toString())
                    assertEquals(Gravity.CENTER, text.gravity)
                    assertFalse(text.isSaveEnabled)
                    assertEquals(TopFragment.logsTextSize.takeIf { size -> size > 0 }
                        ?: it.resources.getDimension(R.dimen.fragment_log_text_size), text.textSize, 0.01f)
                    it.mainFragment.dnsCryptFragmentPresenter.onStop()
                    modules.setMode(VPN_MODE)
                    modules.status.dnsCryptState = RUNNING
                    log(it)!!.useSyntheticRecords()
                    log(it)!!.presenter.onConnectionRecordsUpdated(emptyList())
                }
                await(scenario) {
                    val text = it.findViewById<TextView>(R.id.tvConnectionLog)
                    text.text.toString() == ".".repeat(DotsWave.DOT_COUNT)
                }
                var frame: CharSequence? = null
                scenario.onActivity { frame = it.findViewById<TextView>(R.id.tvConnectionLog).text }
                await(scenario) { it.findViewById<TextView>(R.id.tvConnectionLog).text !== frame }
                scenario.onActivity { it.findViewById<ViewPager>(R.id.viewPager).setCurrentItem(0, false) }
                await(scenario) { log(it)?.isResumed == false }
                scenario.onActivity { frame = it.findViewById<TextView>(R.id.tvConnectionLog).text }
                SystemClock.sleep(DotsWave.FRAME_INTERVAL_MS * 3)
                scenario.onActivity {
                    assertSame(frame, it.findViewById<TextView>(R.id.tvConnectionLog).text)
                    val pager = it.findViewById<ViewPager>(R.id.viewPager)
                    pager.setCurrentItem((pager.adapter as ViewPagerAdapter)
                        .getPagePosition(ViewPagerAdapter.PagerTitle.LOG), false)
                }
                await(scenario) { log(it)?.isResumed == true }
                val packet = ConnectionLogRecord(System.currentTimeMillis(),
                    listOf("example.com", "cdn.example.com"), uid = Process.myUid(),
                    destination = "2001:db8::1", port = 443, protocol = ConnectionProtocol.TCP,
                    hasDns = true, direction = RoutingDirection.TOR, decision = RoutingDecision.ALLOWED)
                scenario.onActivity { log(it)!!.presenter.onConnectionRecordsUpdated(listOf(packet)) }
                await(scenario) {
                    val list = it.findViewById<RecyclerView>(R.id.rvConnectionLog)
                    list.visibility == View.VISIBLE && list.childCount == 1 && list.getChildAt(0).height > 0
                }
                scenario.onActivity {
                    val list = it.findViewById<RecyclerView>(R.id.rvConnectionLog)
                    assertEquals(View.GONE, it.findViewById<TextView>(R.id.tvConnectionLog).visibility)
                    assertTrue(list.getChildAt(0).top > list.height / 2)
                    val views = fields(list)
                    assertEquals(listOf("example.com → ", "cdn.example.com → "),
                        views.filter { field -> field.tag == ConnectionLogField.HOSTNAME }.map { field -> field.text.toString().replace('\u00a0', ' ') })
                    assertEquals("2001:db8::1:443 → tor", views.single { field -> field.tag == ConnectionLogField.DESTINATION_PORT }.text.toString().replace('\u00a0', ' '))
                    assertEquals("tor", iconLabels(list).single())
                    assertTrue(views.last().contentDescription.endsWith("Via Tor"))
                    assertTrue(views.all { field -> field.isTextSelectable })
                    assertTrue(views.all { field -> field.currentTextColor == it.getColor(R.color.liveLogEntryDnsUsed) })
                    val before = views.first().textSize
                    pinch(list)
                    val minimumSpan = if (android.os.Build.VERSION.SDK_INT >= 29) {
                        android.view.ViewConfiguration.get(it).scaledMinimumScalingSpan
                    } else {
                        -1
                    }
                    assertTrue("Pinch zoom must work over selectable fields: before=$before, after=${TopFragment.logsTextSize}, minimumSpan=$minimumSpan",
                        TopFragment.logsTextSize > before)
                    log(it)!!.presenter.onConnectionRecordsUpdated(listOf(packet.copy(
                        blocked = true, decision = RoutingDecision.BLOCKED)))
                }
                await(scenario) {
                    iconLabels(it.findViewById(R.id.rvConnectionLog)).contains("blocked")
                }
                scenario.onActivity {
                    val views = fields(it.findViewById(R.id.rvConnectionLog))
                    assertTrue(views.none { field -> field.tag == ConnectionLogField.DIRECTION })
                    assertEquals("blocked", iconLabels(it.findViewById(R.id.rvConnectionLog)).single())
                    assertTrue(views.last().contentDescription.endsWith("Blocked"))
                    assertTrue(views.all { field -> field.currentTextColor == it.getColor(R.color.liveLogEntryBlocked) })
                }
                scenario.onActivity {
                    log(it)!!.presenter.onConnectionRecordsUpdated((1..200).map { time -> packet.copy(time = time.toLong()) })
                }
                await(scenario) {
                    val list = it.findViewById<RecyclerView>(R.id.rvConnectionLog)
                    list.adapter!!.itemCount == 200 && !list.canScrollVertically(1)
                        && list.scrollState == RecyclerView.SCROLL_STATE_IDLE
                }
                lateinit var tailProbe: TailScrollProbe
                scenario.onActivity {
                    tailProbe = TailScrollProbe(it.findViewById(R.id.rvConnectionLog), 200L)
                    log(it)!!.presenter.onConnectionRecordsUpdated((2..201).map { time -> packet.copy(time = time.toLong()) })
                }
                await(scenario) {
                    val list = it.findViewById<RecyclerView>(R.id.rvConnectionLog)
                    (list.adapter as ConnectionLogsAdapter).currentList.filterIsInstance<ConnectionLogRow>()
                        .lastOrNull()?.record?.time == 201L && !list.canScrollVertically(1)
                        && list.scrollState == RecyclerView.SCROLL_STATE_IDLE
                }
                scenario.onActivity {
                    try {
                        tailProbe.assertSmoothForwardScroll()
                    } finally {
                        tailProbe.close()
                    }
                }
                for (readingOlderRecords in listOf(false, true)) {
                    if (readingOlderRecords) {
                        scenario.onActivity {
                            val list = it.findViewById<RecyclerView>(R.id.rvConnectionLog)
                            (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(80, 0)
                        }
                        await(scenario) { log(it)?.presenter?.isAutoScrollAllowed() == false }
                    }
                    scenario.onActivity { it.findViewById<ViewPager>(R.id.viewPager).setCurrentItem(0, false) }
                    await(scenario) { log(it)?.isResumed == false }
                    scenario.onActivity {
                        val pager = it.findViewById<ViewPager>(R.id.viewPager)
                        pager.setCurrentItem((pager.adapter as ViewPagerAdapter)
                            .getPagePosition(ViewPagerAdapter.PagerTitle.LOG), false)
                    }
                    await(scenario) {
                        log(it)?.isResumed == true && it.findViewById<RecyclerView>(R.id.rvConnectionLog).visibility == View.GONE
                    }
                    var firstFrame: Pair<Boolean, Int>? = null
                    lateinit var restoredList: RecyclerView
                    lateinit var firstDraw: ViewTreeObserver.OnPreDrawListener
                    scenario.onActivity {
                        restoredList = it.findViewById(R.id.rvConnectionLog)
                        firstDraw = ViewTreeObserver.OnPreDrawListener {
                            if (firstFrame == null && restoredList.visibility == View.VISIBLE
                                && restoredList.childCount > 0 && !restoredList.isLayoutRequested) {
                                firstFrame = !restoredList.canScrollVertically(1) to restoredList.scrollState
                            }
                            true
                        }
                        restoredList.viewTreeObserver.addOnPreDrawListener(firstDraw)
                        log(it)!!.presenter.onConnectionRecordsUpdated((2..201).map { time -> packet.copy(time = time.toLong()) })
                    }
                    try {
                        await(scenario) { firstFrame != null }
                        scenario.onActivity {
                            assertEquals("Returning to LOG must reveal the bottom immediately; readingOlderRecords=$readingOlderRecords",
                                true to RecyclerView.SCROLL_STATE_IDLE, firstFrame)
                        }
                    } finally {
                        scenario.onActivity {
                            restoredList.viewTreeObserver.removeOnPreDrawListener(firstDraw)
                        }
                    }
                }
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                await(scenario) { log(it)?.isResumed == true }
                scenario.onActivity {
                    val list = it.findViewById<RecyclerView>(R.id.rvConnectionLog)
                    assertEquals(0, list.adapter!!.itemCount)
                    assertEquals(View.GONE, list.visibility)
                    assertEquals(View.VISIBLE, it.findViewById<TextView>(R.id.tvConnectionLog).visibility)
                    it.mainFragment.dnsCryptFragmentPresenter.onStop()
                    modules.setMode(VPN_MODE)
                    modules.status.dnsCryptState = RUNNING
                    log(it)!!.presenter.onConnectionRecordsUpdated(emptyList())
                }
                await(scenario) {
                    it.findViewById<TextView>(R.id.tvConnectionLog).text.toString() == ".".repeat(DotsWave.DOT_COUNT)
                }
                scenario.onActivity { modules.status.dnsCryptState = STOPPING }
                await(scenario) {
                    it.findViewById<TextView>(R.id.tvConnectionLog).text.toString() == it.getString(R.string.tvConnectionLogIdle)
                }
            }
        } finally {
            modules.close()
            TopFragment.logsTextSize = savedTextSize
            if (savedPreferenceSize == null) {
                appPreferences.edit().remove("LogsTextSize").commit()
            } else {
                appPreferences.edit().putFloat("LogsTextSize", savedPreferenceSize).commit()
            }
            preferences.edit().putBoolean(CONNECTION_LOGS, enabled).commit()
        }
    }
}
