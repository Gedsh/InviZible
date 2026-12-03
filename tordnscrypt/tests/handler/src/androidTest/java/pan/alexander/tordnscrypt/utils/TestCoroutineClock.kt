package pan.alexander.tordnscrypt.utils

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Delay
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import java.util.PriorityQueue
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume

@OptIn(InternalCoroutinesApi::class)
internal class TestCoroutineClock : CoroutineDispatcher(), Delay {
    private data class Event(val time: Long, val order: Long, val work: Runnable)
    private val events = PriorityQueue(11, compareBy<Event>({ it.time }, { it.order }))
    private var order = 0L
    var time = 0L
        private set

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        schedule(0, block)
    }

    private fun schedule(delay: Long, block: Runnable): DisposableHandle {
        val event = Event(time + delay, order++, block)
        events.add(event)
        return object : DisposableHandle {
            override fun dispose() { events.remove(event) }
        }
    }

    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
        val handle = schedule(timeMillis, Runnable { continuation.resume(Unit) })
        continuation.invokeOnCancellation { handle.dispose() }
    }

    override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext) =
        schedule(timeMillis, block)

    fun runCurrent() {
        while (events.peek()?.time?.let { it <= time } == true) events.remove().work.run()
    }

    fun nextDelay() = requireNotNull(events.peek()).time - time

    fun advanceBy(milliseconds: Long) {
        val target = time + milliseconds
        while (events.peek()?.time?.let { it <= target } == true) {
            time = requireNotNull(events.peek()).time
            runCurrent()
        }
        time = target
    }
}
