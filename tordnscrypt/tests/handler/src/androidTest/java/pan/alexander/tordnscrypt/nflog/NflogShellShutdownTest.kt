package pan.alexander.tordnscrypt.nflog

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jrummyapps.android.shell.Shell
import com.jrummyapps.android.shell.ShellTestFixtures.CleanupShell
import dagger.Lazy
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.App
import pan.alexander.tordnscrypt.utils.TestCoroutineClock
import java.io.DataOutputStream
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class NflogShellShutdownTest {
    private inner class Fixture(beforeClose: Runnable = Runnable {}) : AutoCloseable {
        val shell = CleanupShell(beforeClose)
        val clock = TestCoroutineClock()
        val failure = AtomicReference<Throwable>()
        val scope = CoroutineScope(SupervisorJob() + clock + CoroutineExceptionHandler { _, e ->
            failure.set(e)
        })

        fun block(): CountDownLatch = CountDownLatch(1).also { done ->
            shell.addCommand(arrayOf("read shutdown_signal"), 1) { _, _, _ -> done.countDown() }
            assertFalse(shell.isIdle)
        }

        fun shutdown(stop: suspend () -> Unit): Job = scope.launch {
            shutdownNflogShell(shell, stop)
        }.also { clock.runCurrent() }

        override fun close() {
            scope.cancel()
            clock.runCurrent()
            shell.dispose()
            assertReleased(shell)
            failure.get()?.let { throw AssertionError("Unexpected cleanup failure", it) }
        }
    }

    private fun field(target: Any, name: String): Any? = target.javaClass.getDeclaredField(name)
        .apply { isAccessible = true }.get(target)

    private fun assertReleased(shell: Shell.Interactive) {
        val process = Shell.Interactive::class.java.getDeclaredField("process")
            .apply { isAccessible = true }.get(shell) as Process
        assertFalse(shell.isRunning)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (true) {
            try {
                process.exitValue()
                break
            } catch (_: IllegalThreadStateException) {
                assertTrue("Shell process leaked", System.nanoTime() < deadline)
                Thread.sleep(10)
            }
        }
        for (name in listOf("stdout", "stderr")) {
            val reader = Shell.Interactive::class.java.getDeclaredField(name)
                .apply { isAccessible = true }.get(shell) as Thread
            reader.join(3000)
            assertFalse("$name reader leaked", reader.isAlive)
        }
    }

    private fun manager(clock: TestCoroutineClock): NflogManager {
        val paths = App.instance.daggerComponent.getPathVars()
        return NflogManager(Lazy { error("Injected NFLOG kill failure") }, clock,
            NflogParser(NflogSessionsHolder(), paths), Lazy { error("No connection checks expected") })
    }

    @Suppress("UNCHECKED_CAST")
    private fun shellReference(manager: NflogManager) =
        field(manager, "nflogShell") as AtomicReference<Shell.Interactive?>

    private suspend fun callManager(manager: NflogManager, methodName: String): Unit =
        suspendCoroutineUninterceptedOrReturn { continuation ->
            try {
                manager.javaClass.declaredMethods.single { it.name == methodName }
                    .apply { isAccessible = true }.invoke(manager, continuation)
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        }

    @Test fun timeoutForcesTerminationAndClosesShell() = Fixture().use { f ->
        f.block()
        val job = f.shutdown { awaitCancellation() }
        f.clock.advanceBy(10_000)
        assertTrue(job.isCompleted)
        assertFalse(job.isCancelled)
        assertEquals(2, f.shell.killCalls)
        assertEquals(1, f.shell.closeCalls)
        assertReleased(f.shell)
    }

    @Test fun cancellationStillReleasesShellAndPropagates() = Fixture().use { f ->
        f.block()
        val job = f.shutdown { awaitCancellation() }
        f.clock.advanceBy(100)
        job.cancel()
        f.clock.runCurrent()
        assertTrue(job.isCompleted)
        assertTrue(job.isCancelled)
        assertEquals(2, f.shell.killCalls)
        assertEquals(1, f.shell.closeCalls)
        assertReleased(f.shell)
    }

    @Test fun parentTimeoutIsNotSwallowed() = Fixture().use { f ->
        f.block()
        val job = f.scope.launch {
            withTimeout(500) { shutdownNflogShell(f.shell) { awaitCancellation() } }
        }
        f.clock.advanceBy(500)
        assertTrue(job.isCompleted)
        assertTrue(job.isCancelled)
        assertReleased(f.shell)
    }

    @Test fun stopFailureStillForcesTermination() = Fixture().use { f ->
        f.block()
        val job = f.shutdown { error("Injected stop failure") }
        f.clock.advanceBy(100)
        assertTrue(job.isCompleted)
        assertEquals(2, f.shell.killCalls)
        assertEquals(1, f.shell.closeCalls)
        assertReleased(f.shell)
    }

    @Test fun gracefulStopClosesWithoutForcedTermination() = Fixture().use { f ->
        val done = f.block()
        val job = f.shutdown {
            val stdin = Shell.Interactive::class.java.getDeclaredField("stdin")
                .apply { isAccessible = true }.get(f.shell) as DataOutputStream
            stdin.writeBytes("stop\n")
            stdin.flush()
            assertTrue(done.await(3, TimeUnit.SECONDS))
        }
        f.clock.advanceBy(100)
        assertTrue(job.isCompleted)
        // Shell.close itself calls kill after its graceful exit.
        assertEquals(1, f.shell.killCalls)
        assertEquals(1, f.shell.closeCalls)
        assertReleased(f.shell)
    }

    @Test fun failedCloseForcesTerminationAndClearsManagerReference() =
        Fixture(Runnable { error("Injected close failure") }).use { f ->
            val manager = manager(f.clock)
            val reference = shellReference(manager)
            reference.set(f.shell)
            val job = f.scope.launch { callManager(manager, "closeNflogShell") }
            f.clock.runCurrent()
            assertTrue(job.isCompleted)
            assertNull(reference.get())
            assertEquals(1, f.shell.closeCalls)
            assertEquals(1, f.shell.killCalls)
            assertReleased(f.shell)
        }

    @Test fun cleanupDoesNotClearReplacementShell() {
        lateinit var reference: AtomicReference<Shell.Interactive?>
        val replacement = CleanupShell(Runnable {})
        try {
            Fixture(Runnable { reference.set(replacement) }).use { f ->
                val manager = manager(f.clock)
                reference = shellReference(manager)
                reference.set(f.shell)
                f.scope.launch { callManager(manager, "closeNflogShell") }
                f.clock.runCurrent()
                assertSame(replacement, reference.get())
                assertTrue(replacement.isRunning)
                assertReleased(f.shell)
            }
        } finally {
            replacement.dispose()
            assertReleased(replacement)
        }
    }

    @Test fun initialKillFailureCannotSkipStopCleanup() = Fixture().use { f ->
        f.block()
        val manager = manager(f.clock)
        val reference = shellReference(manager)
        reference.set(f.shell)
        val job = f.scope.launch { callManager(manager, "stopSequence") }
        f.clock.advanceBy(100)
        assertTrue(job.isCompleted)
        assertNull(reference.get())
        assertReleased(f.shell)
    }

    @Test fun cancelledManagerCleanupClearsItsReference() = Fixture().use { f ->
        f.block()
        val manager = manager(f.clock)
        val reference = shellReference(manager)
        reference.set(f.shell)
        val job = f.scope.launch { callManager(manager, "closeNflogShell") }
        f.clock.runCurrent()
        job.cancel()
        f.clock.runCurrent()
        assertTrue(job.isCompleted)
        assertTrue(job.isCancelled)
        assertNull(reference.get())
        assertReleased(f.shell)
    }
}
