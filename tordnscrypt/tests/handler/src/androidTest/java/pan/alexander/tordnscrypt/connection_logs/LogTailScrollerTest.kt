package pan.alexander.tordnscrypt.connection_logs

import android.os.SystemClock
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.AcceptedAgreementRule
import pan.alexander.tordnscrypt.MainActivity
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.domain.connection_records.entities.ConnectionLogRecord

@RunWith(AndroidJUnit4::class)
class LogTailScrollerTest {
    @get:Rule val agreement = AcceptedAgreementRule()

    private fun await(scenario: ActivityScenario<MainActivity>, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10000
        while (SystemClock.uptimeMillis() < deadline) {
            var done = false
            scenario.onActivity { done = check() }
            if (done) {
                return
            }
            SystemClock.sleep(16)
        }
        scenario.onActivity { assertTrue("The log list did not reach its new tail", check()) }
    }

    private fun rows(first: Int, last: Int) = (first..last).map { time ->
        ConnectionLogRow(
            ConnectionLogRecord(time.toLong(), emptyList(), uid = 10123),
            listOf(
                ConnectionLogPart(ConnectionLogField.TIME_APP_PROTOCOL, "Test application (TCP)"),
                ConnectionLogPart(ConnectionLogField.HOSTNAME,
                    "a53a9a7f069fd1b6c.dualstack.awsglobalaccelerator.com"),
                ConnectionLogPart(ConnectionLogField.DESTINATION_PORT,
                    "2600:9000:a61f:527c:8e4a:4b48:bbfd:c9bb:443", separator = "")
            ),
            R.color.liveLogEntryBlocked
        )
    }

    @Test fun boundedTailScrollsForwardInNarrowAndWideViewports() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            for ((width, height) in listOf(360 to 600, 900 to 400)) {
                lateinit var list: RecyclerView
                lateinit var adapter: ConnectionLogsAdapter
                lateinit var scroller: LogTailScroller
                var probe: TailScrollProbe? = null
                scenario.onActivity { activity ->
                    list = RecyclerView(activity).apply {
                        layoutManager = LinearLayoutManager(activity).apply { stackFromEnd = true }
                        itemAnimator = null
                    }
                    adapter = ConnectionLogsAdapter(40f)
                    list.adapter = adapter
                    scroller = LogTailScroller(list)
                    (activity.window.decorView as ViewGroup).addView(list,
                        FrameLayout.LayoutParams(width, height, Gravity.CENTER))
                    adapter.submitList(rows(1, 200)) { scroller.follow({ true }) {} }
                }
                try {
                    await(scenario) {
                        adapter.itemCount == 200 && list.childCount > 0
                            && !list.canScrollVertically(1) && list.scrollState == RecyclerView.SCROLL_STATE_IDLE
                    }
                    scenario.onActivity {
                        probe = TailScrollProbe(list, 200L)
                        adapter.submitList(rows(2, 201)) { scroller.follow({ true }) {} }
                    }
                    await(scenario) {
                        (adapter.currentList.lastOrNull() as? ConnectionLogRow)?.record?.time == 201L
                            && !list.canScrollVertically(1) && list.scrollState == RecyclerView.SCROLL_STATE_IDLE
                    }
                    scenario.onActivity { requireNotNull(probe).assertSmoothForwardScroll() }
                } finally {
                    scenario.onActivity {
                        probe?.close()
                        scroller.close()
                        list.adapter = null
                        (list.parent as? ViewGroup)?.removeView(list)
                    }
                }
            }
        }
    }
}
