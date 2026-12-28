package pan.alexander.tordnscrypt.modules

import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import pan.alexander.tordnscrypt.domain.connection_checker.ConnectionCheckerInteractor
import pan.alexander.tordnscrypt.utils.executors.CoroutineExecutor
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import java.lang.reflect.Proxy
import kotlin.coroutines.CoroutineContext
import java.util.concurrent.Delayed
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class UsageStatisticTest {
    private class ScreenContext(base: Context) : ContextWrapper(base) {
        var receiver: BroadcastReceiver? = null
        var registrations = 0
        var removals = 0
        // Exercise startup without an interactive screen, independently of the test device.
        override fun getSystemService(name: String): Any? =
            if (name == POWER_SERVICE) null else super.getSystemService(name)
        private fun register(receiver: BroadcastReceiver?): Intent? {
            this.receiver = receiver
            registrations++
            return null
        }
        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter) = register(receiver)
        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter, flags: Int) = register(receiver)
        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter,
                                      permission: String?, scheduler: Handler?) = register(receiver)
        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter,
                                      permission: String?, scheduler: Handler?, flags: Int) = register(receiver)
        override fun unregisterReceiver(receiver: BroadcastReceiver) {
            assertSame(this.receiver, receiver)
            this.receiver = null
            removals++
        }
        fun screen(on: Boolean) {
            receiver!!.onReceive(this, Intent(if (on) Intent.ACTION_SCREEN_ON else Intent.ACTION_SCREEN_OFF))
        }
    }

    private class Pending(val command: Runnable, val initialDelay: Long, val period: Long) :
        FutureTask<Unit>(command, Unit), ScheduledFuture<Unit> {
        override fun getDelay(unit: TimeUnit) = 0L
        override fun compareTo(other: Delayed) = 0
    }

    private class Scheduler : ScheduledThreadPoolExecutor(1) {
        val pending = mutableListOf<Pending>()
        override fun scheduleWithFixedDelay(command: Runnable, initialDelay: Long,
                                           delay: Long, unit: TimeUnit): ScheduledFuture<*> =
            Pending(command, unit.toSeconds(initialDelay), unit.toSeconds(delay)).also(pending::add)
    }

    private class Fixture : AutoCloseable {
        val context = ScreenContext(InstrumentationRegistry.getInstrumentation().targetContext)
        private val oldTitle = savedTitle
        private val oldMessage = savedMessage
        private val oldStartTime = startTime
        private val status = ModulesStatus.getInstance()
        private val oldMode = status.mode
        private val oldInteractive = status.isDeviceInteractive
        val statistic = UsageStatistic(context)
        val scheduler = Scheduler()
        val workerTasks = mutableListOf<Runnable>()
        private val scope = CoroutineScope(SupervisorJob() + object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { workerTasks.add(block) }
        })
        val checkerScreenStates = mutableListOf<Boolean>()
        private val checker = Proxy.newProxyInstance(
            ConnectionCheckerInteractor::class.java.classLoader,
            arrayOf(ConnectionCheckerInteractor::class.java)
        ) { _, method, _ ->
            if (method.name == "onInteractiveStateChanged") {
                checkerScreenStates.add(status.isDeviceInteractive)
            }
            if (method.returnType == Boolean::class.javaPrimitiveType) true else null
        }
            as ConnectionCheckerInteractor
        val receiver = ModulesReceiver(null, null, { checker }, null,
            CoroutineExecutor(scope, CoroutineExceptionHandler { _, error -> throw AssertionError(error) }),
            null, null, null, null, null, null)
        init {
            status.mode = OperationMode.PROXY_MODE
            status.isDeviceInteractive = false
            set("timer", scheduler)
            for ((name, value) in listOf("context" to context, "savedOperationMode" to OperationMode.PROXY_MODE)) {
                ModulesReceiver::class.java.getDeclaredField(name).apply { isAccessible = true }.set(receiver, value)
            }
            receiver.setUsageStatistic(statistic)
            ModulesReceiver::class.java.getDeclaredMethod("registerInteractiveStateReceiver").apply {
                isAccessible = true
            }.invoke(receiver)
        }
        fun drainWorkers() {
            while (workerTasks.isNotEmpty()) workerTasks.removeAt(0).run()
        }
        fun stopService() {
            receiver.setUsageStatistic(null)
            receiver.unregisterReceivers()
            statistic.stopUpdate()
        }
        fun get(name: String): Any? = UsageStatistic::class.java.getDeclaredField(name).let {
            it.isAccessible = true
            it.get(statistic)
        }
        fun set(name: String, value: Any?) {
            UsageStatistic::class.java.getDeclaredField(name).let {
                it.isAccessible = true
                it.set(statistic, value)
            }
        }
        override fun close() {
            stopService()
            scope.cancel()
            workerTasks.clear()
            scheduler.shutdownNow()
            savedTitle = oldTitle
            savedMessage = oldMessage
            startTime = oldStartTime
            status.mode = oldMode
            status.isDeviceInteractive = oldInteractive
        }
    }

    @Test fun screenChangesNotifyCheckerSynchronouslyOncePerTransition() {
        Fixture().use { f ->
            f.context.screen(true)
            f.context.screen(true)
            f.context.screen(false)
            f.context.screen(false)
            assertEquals(listOf(true, false), f.checkerScreenStates)
        }
    }

    @Test fun startingWhileScreenOffRegistersOnceWithoutSchedulingOrSampling() {
        Fixture().use { f ->
            f.statistic.startUpdate()
            f.statistic.startUpdate()
            assertEquals(1, f.context.registrations)
            assertTrue(f.scheduler.pending.isEmpty())
            assertEquals(0L, f.get("savedTime"))
            assertEquals(0, f.get("counter"))
        }
    }

    @Test fun screenOnRefreshesImmediatelyAndScreenOffCancelsSampling() {
        Fixture().use { f ->
            f.statistic.startUpdate()
            f.context.screen(true)
            val first = f.scheduler.pending.single()
            assertEquals(0L, first.initialDelay)
            assertEquals(3L, first.period)
            first.command.run()
            assertEquals(1, f.get("counter"))
            val sampledTime = f.get("savedTime") as Long
            assertTrue(sampledTime > 0)
            f.context.screen(false)
            assertTrue(first.isCancelled)
            // A callback already dispatched before cancellation must also do no work.
            first.command.run()
            assertEquals(1, f.get("counter"))
            assertEquals(sampledTime, f.get("savedTime"))
            f.statistic.startUpdate(5)
            assertEquals(1, f.scheduler.pending.size)
            f.context.screen(true)
            val resumed = f.scheduler.pending.last()
            assertEquals(0L, resumed.initialDelay)
            assertEquals(5L, resumed.period)
            first.command.run()
            assertEquals(1, f.get("counter"))
            resumed.command.run()
            assertEquals(2, f.get("counter"))
        }
    }

    @Test fun duplicateScreenEventsAndRepeatedStartsDoNotDuplicateTimers() {
        Fixture().use { f ->
            f.statistic.startUpdate()
            f.context.screen(true)
            f.context.screen(true)
            f.statistic.startUpdate()
            assertEquals(1, f.scheduler.pending.size)
            f.context.screen(false)
            f.context.screen(false)
            f.context.screen(true)
            assertEquals(2, f.scheduler.pending.size)
            assertEquals(1, f.context.registrations)
        }
    }

    @Test fun stoppedStatisticsIgnoreScreenEventsAndReleaseTimer() {
        Fixture().use { f ->
            f.statistic.startUpdate()
            f.context.screen(true)
            val oldReceiver = f.context.receiver!!
            val pending = f.scheduler.pending.single()
            f.statistic.stopUpdate()
            f.statistic.stopUpdate()
            assertEquals(0, f.context.removals)
            assertTrue(f.scheduler.isShutdown)
            assertTrue(pending.isCancelled)
            assertNull(f.get("timer"))
            oldReceiver.onReceive(f.context, Intent(Intent.ACTION_SCREEN_ON))
            pending.command.run()
            assertEquals(0, f.get("counter"))
            assertEquals(1, f.scheduler.pending.size)
        }
    }

    @Test fun longPeriodSurvivesPauseAndStaleShortPeriodCallbackIsIgnored() {
        Fixture().use { f ->
            f.statistic.startUpdate()
            f.context.screen(true)
            f.set("counter", 101)
            val old = f.scheduler.pending.single()
            old.command.run()
            assertEquals(5, f.get("updatePeriod"))
            assertTrue(old.isCancelled)
            assertEquals(-1, f.get("counter"))
            f.context.screen(false)
            f.context.screen(true)
            assertEquals(5L, f.scheduler.pending.last().period)
            val time = f.get("savedTime")
            old.command.run()
            assertEquals(time, f.get("savedTime"))
        }
    }

    @Test fun restartingUpdatesDoesNotReviveOldCallbacksOrKeepOldResources() {
        Fixture().use { f ->
            f.statistic.startUpdate()
            f.context.screen(true)
            val old = f.scheduler.pending.single()
            f.statistic.stopUpdate()
            f.context.screen(false)
            val replacement = Scheduler()
            try {
                f.set("timer", replacement)
                f.statistic.startUpdate()
                assertTrue(replacement.pending.isEmpty())
                f.context.screen(true)
                old.command.run()
                assertEquals(0, f.get("counter"))
                replacement.pending.single().command.run()
                assertEquals(1, f.get("counter"))
                f.statistic.stopUpdate()
                assertTrue(replacement.isShutdown)
                assertEquals(1, f.context.registrations)
                assertEquals(0, f.context.removals)
            } finally {
                replacement.shutdownNow()
            }
        }
    }

    @Test fun realExecutorStopsSamplingWhilePausedAndTerminatesOnStop() {
        Fixture().use { f ->
            val executor = ScheduledThreadPoolExecutor(1)
            try {
                f.set("timer", executor)
                f.statistic.startUpdate(1)
                f.context.screen(true)
                executor.submit {}.get(3, TimeUnit.SECONDS)
                val count = f.get("counter") as Int
                assertEquals(1, count)
                f.context.screen(false)
                val sampledTime = f.get("savedTime")
                // Wait across a sampling deadline using the real scheduler.
                assertEquals(count, executor.schedule(
                    Callable { f.get("counter") }, 1200, TimeUnit.MILLISECONDS
                ).get(3, TimeUnit.SECONDS))
                assertEquals(sampledTime, f.get("savedTime"))
                f.context.screen(true)
                executor.submit {}.get(3, TimeUnit.SECONDS)
                assertEquals(count + 1, f.get("counter"))
                f.statistic.stopUpdate()
                assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS))
            } finally {
                executor.shutdownNow()
            }
        }
    }
    @Test fun delayedWorkersCannotReverseTheLatestScreenState() {
        Fixture().use { f ->
            f.statistic.startUpdate()
            f.context.screen(true)
            val pending = f.scheduler.pending.single()
            f.context.screen(false)
            assertTrue(pending.isCancelled)
            // Run the old screen-on worker after the newer screen-off worker.
            f.workerTasks.reverse()
            f.drainWorkers()
            assertFalse(ModulesStatus.getInstance().isDeviceInteractive)
            pending.command.run()
            assertEquals(0, f.get("counter"))
            assertEquals(1, f.scheduler.pending.size)
        }
    }

    @Test fun serviceCleanupDetachesSharedReceiverAndRejectsLateScreenEvents() {
        Fixture().use { f ->
            f.statistic.startUpdate()
            f.context.screen(true)
            val pending = f.scheduler.pending.single()
            f.stopService()
            assertEquals(1, f.context.removals)
            assertNull(f.context.receiver)
            f.receiver.onReceive(f.context, Intent(Intent.ACTION_SCREEN_ON))
            f.drainWorkers()
            pending.command.run()
            assertEquals(0, f.get("counter"))
            assertTrue(f.scheduler.isShutdown)
            assertEquals(1, f.scheduler.pending.size)
        }
    }

}
