package pan.alexander.tordnscrypt.connection_logs

import android.os.SystemClock
import android.view.ViewTreeObserver
import androidx.recyclerview.widget.RecyclerView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

internal class TailScrollProbe(
    private val list: RecyclerView,
    private val retainedTime: Long
) : AutoCloseable {
    private var previousTop = anchorTop()
    private var reverseFrames = 0
    private var reverseScrolls = 0
    private var forwardFrames = 0
    private var animated = false
    private var animationStartedAt = 0L
    private var animationDuration = 0L
    private val frames = ViewTreeObserver.OnPreDrawListener {
        val top = anchorTop()
        val previous = previousTop
        if (top != null && previous != null) {
            if (top > previous + 1) {
                reverseFrames++
            }
            if (top < previous) {
                forwardFrames++
            }
        }
        previousTop = top
        true
    }
    private val scrolling = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState == RecyclerView.SCROLL_STATE_SETTLING) {
                animated = true
                animationStartedAt = SystemClock.uptimeMillis()
            } else if (newState == RecyclerView.SCROLL_STATE_IDLE && animated) {
                animationDuration = SystemClock.uptimeMillis() - animationStartedAt
            }
        }

        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (dy < 0) {
                reverseScrolls++
            }
        }
    }

    init {
        requireNotNull(previousTop)
        list.viewTreeObserver.addOnPreDrawListener(frames)
        list.addOnScrollListener(scrolling)
    }

    private fun anchorTop(): Int? {
        val adapter = list.adapter as ConnectionLogsAdapter
        val position = adapter.currentList.indexOfFirst {
            it is ConnectionLogRow && it.record.time == retainedTime
        }
        return if (position >= 0) list.findViewHolderForAdapterPosition(position)?.itemView?.top else null
    }

    fun assertSmoothForwardScroll() {
        assertTrue("Following new records must animate", animated)
        assertTrue("Following must span multiple frames", forwardFrames >= 2)
        assertTrue("Short tail updates must ease gradually instead of finishing in a few frames",
            animationDuration >= 200)
        assertEquals("Visible content jumped down before following the new tail", 0, reverseFrames)
        assertEquals("The viewport scrolled backward", 0, reverseScrolls)
        assertEquals(RecyclerView.SCROLL_STATE_IDLE, list.scrollState)
    }

    override fun close() {
        list.viewTreeObserver.removeOnPreDrawListener(frames)
        list.removeOnScrollListener(scrolling)
    }
}
