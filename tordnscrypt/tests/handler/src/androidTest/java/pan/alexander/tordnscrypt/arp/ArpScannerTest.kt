package pan.alexander.tordnscrypt.arp

import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jrummyapps.android.shell.Shell
import dagger.Lazy
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import pan.alexander.tordnscrypt.utils.TestCoroutineClock
import pan.alexander.tordnscrypt.utils.executors.CoroutineExecutor
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.ARP_SPOOFING_DETECTION
import java.lang.reflect.Proxy
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ArpScannerTest {
    private class Fixture(productionExecutor: Boolean = false) : AutoCloseable {
        private val target = InstrumentationRegistry.getInstrumentation().targetContext
        private val preferences = target.getSharedPreferences("arp-scanner-test", Context.MODE_PRIVATE)
        // No actual network is queried. An available connection with unknown transport
        // exercises the scanner's existing fallback eligibility rule.
        private val context = object : ContextWrapper(target) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.CONNECTIVITY_SERVICE) null else super.getSystemService(name)
        }
        private val clock = TestCoroutineClock()
        private val scope = CoroutineScope(SupervisorJob() + clock)
        private val coroutineExecutor = CoroutineExecutor(scope, CoroutineExceptionHandler { _, e ->
            throw AssertionError(e)
        })
        private val repository = Proxy.newProxyInstance(PreferenceRepository::class.java.classLoader,
            arrayOf(PreferenceRepository::class.java)) { _, method, _ ->
            when (method.name) {
                "getBoolPreference" -> false
                else -> throw AssertionError("Unexpected preference call: ${method.name}")
            }
        } as PreferenceRepository
        val connections = ConnectionManager(context)
        private val ui = ArpRelatedUiUpdater(context, Handler(Looper.getMainLooper()))
        private val commands = CommandExecutor()
        private val helper: ArpScannerHelper by lazy {
            ArpScannerHelper(context, preferences, repository, coroutineExecutor,
                Lazy { gateway }, Lazy { table }, Lazy { loop }, Lazy { ui })
        }
        private val gateway by lazy { DefaultGatewayManager(context, connections, commands, helper) }
        private val table by lazy { ArpTableManager(Lazy { commands }, Lazy { helper }) }
        val loop by lazy {
            ArpScannerLoop(ArpWarningNotification(context), ui, table, connections,
                helper, gateway, commands)
        }
        val scanner = ArpScanner(Lazy { loop }, Lazy { helper }, Lazy { ui }, Lazy { connections })
        val executor: ScheduledThreadPoolExecutor

        init {
            preferences.edit { clear(); putBoolean(ARP_SPOOFING_DETECTION, true) }
            ArpScanner.arpAttackDetected = false
            ArpScanner.dhcpGatewayAttackDetected = false
            val executorField = ArpScanner::class.java.getDeclaredField("scheduledExecutorService")
                .apply { isAccessible = true }
            if (productionExecutor) {
                connections.connectionAvailable = true
                scanner.start()
                executor = executorField.get(scanner) as ScheduledThreadPoolExecutor
            } else {
                executor = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
                executorField.set(scanner, executor)
            }
        }

        fun disableProtection() {
            preferences.edit { putBoolean(ARP_SPOOFING_DETECTION, false) }
        }

        fun installConsole(console: Shell.Console) {
            CommandExecutor::class.java.getDeclaredField("console").apply {
                isAccessible = true
                set(commands, console)
            }
        }

        fun consoleReference(): Any? = CommandExecutor::class.java.getDeclaredField("console")
            .apply { isAccessible = true }.get(commands)

        override fun close() {
            scanner.stop()
            val terminated = executor.awaitTermination(5, TimeUnit.SECONDS)
            if (!terminated) executor.shutdownNow()
            scope.cancel()
            ui.stopUpdates()
            preferences.edit { clear() }
            ArpScanner.arpAttackDetected = false
            ArpScanner.dhcpGatewayAttackDetected = false
            assertTrue(terminated)
        }
    }

    @Test fun unavailableConnectionCancelsPeriodicScanning() = Fixture().use { f ->
        f.scanner.reset(true)
        val task = f.executor.queue.single()
        f.scanner.reset(false)
        assertTrue(f.loop.paused)
        assertTrue((task as java.util.concurrent.Future<*>).isCancelled)
        assertTrue(f.executor.queue.isEmpty())
        assertFalse(f.executor.isShutdown)
    }

    @Test fun eligibleConnectionResumesExactlyOneTimer() = Fixture().use { f ->
        f.scanner.reset(true)
        f.scanner.reset(false)
        f.scanner.reset(true)
        val resumed = f.executor.queue.single()
        repeat(4) { f.scanner.reset(true) }
        assertFalse(f.loop.paused)
        assertEquals(listOf(resumed), f.executor.queue.toList())
    }

    @Test fun repeatedPausesDoNotScheduleWork() = Fixture().use { f ->
        f.scanner.reset(true)
        repeat(4) { f.scanner.reset(false) }
        assertTrue(f.executor.queue.isEmpty())
        assertFalse(f.executor.isShutdown)
    }

    @Test fun pausedScannerRemainsIdleAcrossItsFormerDeadline() = Fixture(productionExecutor = true).use { f ->
        f.scanner.reset(true)
        f.scanner.reset(false)
        val completed = f.executor.completedTaskCount
        Thread.sleep(11_100)
        assertEquals(completed, f.executor.completedTaskCount)
        assertTrue(f.executor.queue.isEmpty())
    }

    @Test fun stopWhilePausedTerminatesExecutor() = Fixture().use { f ->
        f.scanner.reset(true)
        f.scanner.reset(false)
        f.scanner.stop()
        assertTrue(f.executor.awaitTermination(5, TimeUnit.SECONDS))
        assertTrue(f.executor.isShutdown)
        assertTrue(f.loop.stopping)
    }

    @Test fun stopWhileActiveTerminatesExecutor() = Fixture().use { f ->
        f.scanner.reset(true)
        f.scanner.stop()
        assertTrue(f.executor.awaitTermination(5, TimeUnit.SECONDS))
        assertTrue(f.executor.queue.isEmpty())
    }

    @Test fun failedShellCloseWhilePausedStillTerminatesExecutor() {
        checkFailedShellClose(paused = true)
    }

    @Test fun failedShellCloseWhileActiveStillTerminatesExecutor() {
        checkFailedShellClose(paused = false)
    }

    private fun checkFailedShellClose(paused: Boolean) = Fixture().use { f ->
        val closeCalls = AtomicInteger()
        val console = Shell.Console.Builder().useSH().setWatchdogTimeout(1).setOnCloseListener {
            closeCalls.incrementAndGet()
            throw IOException("Injected shell close failure")
        }.build()
        f.installConsole(console)
        f.scanner.reset(true)
        if (paused) f.scanner.reset(false)
        f.scanner.stop()
        assertTrue("Executor survives a shell-close failure",
            f.executor.awaitTermination(5, TimeUnit.SECONDS))
        assertTrue(closeCalls.get() > 0)
        assertTrue(console.isClosed)
        val callbackThread = Shell.Console::class.java.getDeclaredField("callbackThread")
            .apply { isAccessible = true }.get(console) as Thread
        callbackThread.join(5_000)
        assertFalse(callbackThread.isAlive)
        assertNull(f.consoleReference())
    }

    @Test fun lateConnectivityEventsCannotReviveStoppedScanner() = Fixture().use { f ->
        f.scanner.reset(true)
        f.scanner.stop()
        f.scanner.reset(true)
        f.scanner.start()
        f.scanner.stop()
        assertTrue(f.executor.awaitTermination(5, TimeUnit.SECONDS))
        assertTrue(f.executor.queue.isEmpty())
    }

    @Test fun disabledProtectionDoesNotScheduleScanning() = Fixture().use { f ->
        f.disableProtection()
        f.scanner.reset(true)
        f.scanner.start()
        assertTrue(f.executor.queue.isEmpty())
    }

    @Test fun concurrentResumeAndStopLeaveNoTimerOrExecutor() = Fixture().use { f ->
        f.scanner.reset(true)
        f.scanner.reset(false)
        val gate = CountDownLatch(1)
        val failure = AtomicReference<Throwable>()
        val workers = listOf<() -> Unit>({ f.scanner.reset(true) }, { f.scanner.stop() })
            .map { action ->
                Thread {
                    try {
                        gate.await()
                        action()
                    } catch (e: Throwable) {
                        failure.set(e)
                    }
                }.apply { start() }
            }
        gate.countDown()
        workers.forEach { it.join(5_000) }
        assertTrue(workers.none { it.isAlive })
        failure.get()?.let { throw AssertionError(it) }
        assertTrue(f.executor.awaitTermination(5, TimeUnit.SECONDS))
        assertTrue(f.executor.queue.isEmpty())
    }
}
