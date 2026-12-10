package pan.alexander.tordnscrypt.settings.tor_ips

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.text.Spanned
import android.text.style.SuperscriptSpan
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isEmpty
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.settings.SettingsActivity

@RunWith(AndroidJUnit4::class)
class DomainIpAnimationTest {
    private class AnimationRecyclerView(context: Context) : RecyclerView(context) {
        var pendingFrame: Runnable? = null
        override fun postDelayed(action: Runnable, delayMillis: Long): Boolean {
            if (delayMillis == 100L) {
                pendingFrame = action
                return true
            }
            return super.postDelayed(action, delayMillis)
        }
        override fun removeCallbacks(action: Runnable): Boolean {
            if (pendingFrame === action) pendingFrame = null
            return super.removeCallbacks(action)
        }
        fun advanceFrame() {
            val frame = checkNotNull(pendingFrame) { "Animation is not scheduled" }
            pendingFrame = null
            frame.run()
        }
    }

    private class Editor(activity: SettingsActivity) : AutoCloseable {
        private val content = activity.findViewById<ViewGroup>(android.R.id.content)
        val recycler = AnimationRecyclerView(activity)
        private val fragment = object : UnlockTorIpsFragment() {
            override fun getContext(): Context = activity
        }
        val adapter = object : DomainIpAdapter(fragment) {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DomainIpViewHolder =
                DomainIpViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_tor_ips, parent, false))
        }
        init {
            fragment.rvListHostIP = recycler
            recycler.layoutManager = LinearLayoutManager(activity)
            recycler.adapter = adapter
            content.addView(recycler, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 700))
            adapter.setAnimationsEnabled(true)
        }
        fun submit(entry: DomainIpEntity) = adapter.updateDomainIps(setOf(entry))
        fun label(): String? = recycler.findViewById<TextView>(R.id.tvTorItemIP)?.text?.toString()
        fun assertWave(raisedDot: Int) {
            val text = recycler.findViewById<TextView>(R.id.tvTorItemIP).text as Spanned
            assertEquals(".".repeat(35), text.toString())
            val raised = text.getSpans(0, text.length, SuperscriptSpan::class.java)
            assertEquals(1, raised.size)
            assertEquals(raisedDot, text.getSpanStart(raised.single()))
            assertEquals(raisedDot + 1, text.getSpanEnd(raised.single()))
        }
        override fun close() {
            adapter.setAnimationsEnabled(false)
            recycler.adapter = null
            content.removeView(recycler)
            fragment.rvListHostIP = null
        }
    }

    private fun withEditor(check: (Editor) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch<SettingsActivity>(Intent(instrumentation.targetContext, SettingsActivity::class.java)).use { scenario ->
            lateinit var editor: Editor
            scenario.onActivity { editor = Editor(it) }
            try { check(editor) } finally { scenario.onActivity { editor.close() } }
        }
    }

    private fun onMain(check: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(check)

    private fun await(check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5000
        do {
            var complete = false
            onMain { complete = check() }
            if (complete) return
            SystemClock.sleep(20)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("RecyclerView did not reach the expected state")
    }

    @Test fun existingTextViewCyclesRaisedDotAndStopsAfterCompletion() = withEditor { e ->
        val pending = DomainEntity("https://example.com", emptySet(), true, true)
        onMain { e.submit(pending) }
        await { e.label() == ".".repeat(35) && e.recycler.pendingFrame != null }
        onMain {
            e.assertWave(0)
            for (raisedDot in 1..34) {
                e.recycler.advanceFrame()
                e.assertWave(raisedDot)
            }
            e.recycler.advanceFrame(); e.assertWave(0)
            e.submit(pending.copy(ips = setOf("192.0.2.1"), isResolving = false))
        }
        await { e.label() == "192.0.2.1" && e.recycler.pendingFrame == null }
        onMain {
            e.submit(pending)
        }
        await { e.recycler.pendingFrame != null }
        onMain { e.submit(pending.copy(ips = setOf("No addresses found"), isResolving = false)) }
        await { e.label() == "No addresses found" && e.recycler.pendingFrame == null }
    }

    @Test fun stoppingDisablingAndRemovingRowsCancelAnimation() = withEditor { e ->
        val pending = DomainEntity("https://example.com", emptySet(), true, true)
        onMain { e.submit(pending) }
        await { e.recycler.pendingFrame != null }
        onMain {
            e.adapter.setAnimationsEnabled(false)
            assertNull(e.recycler.pendingFrame)
            e.adapter.setAnimationsEnabled(true)
            assertNotNull(e.recycler.pendingFrame)
            e.submit(pending.copy(isActive = false))
        }
        await { e.recycler.pendingFrame == null && e.label() != ".".repeat(35) }
        onMain { e.submit(pending) }
        await { e.recycler.pendingFrame != null }
        onMain { e.adapter.updateDomainIps(emptySet()) }
        await { e.recycler.isEmpty() }
        onMain {
            // A callback already queued before detachment must not schedule another frame.
            e.recycler.pendingFrame?.let { e.recycler.advanceFrame() }
            assertNull(e.recycler.pendingFrame)
            e.submit(pending)
        }
        await { e.recycler.pendingFrame != null }
        onMain {
            e.close()
            assertNull(e.recycler.pendingFrame)
        }
    }

    @Test fun cachedAddressesAndManualIpsDoNotScheduleAnimation() = withEditor { e ->
        onMain { e.submit(DomainEntity("https://cached.example", setOf("192.0.2.1"), true, true)) }
        await { e.label() == "192.0.2.1" }
        onMain {
            assertNull(e.recycler.pendingFrame)
            e.submit(IpEntity("198.51.100.1", "", true))
        }
        await { e.label() == "198.51.100.1" }
        onMain { assertNull(e.recycler.pendingFrame) }
    }

    @Test fun diffDetectsLoadingCompletionAndActiveChanges() {
        val diff = DomainIpDiffUtilItemCallback()
        val pending = DomainEntity("https://example.com", emptySet(), true, true)
        assertTrue(diff.areItemsTheSame(pending, pending.copy(isResolving = false)))
        assertFalse(diff.areContentsTheSame(pending, pending.copy(isResolving = false)))
        assertFalse(diff.areContentsTheSame(pending, pending.copy(isActive = false)))
    }
}
