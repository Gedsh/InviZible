package pan.alexander.tordnscrypt.utils.root

import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import com.jrummyapps.android.shell.Shell
import androidx.core.os.BundleCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.ArrayDeque
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import kotlin.coroutines.CoroutineContext

/** Exercise queue overflow and teardown without opening a root shell. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class RootExecutorQueueTest {
    @Test fun shutdownDuringShellRetryTerminatesAndReleasesReceiverOnce() {
        checkShellCancellation(shutdownDuringRetry = true)
    }

    @Test fun cancellationFromShellOpenDoesNotRetryOrReportTimeout() {
        checkShellCancellation(shutdownDuringRetry = false)
    }

    private fun checkShellCancellation(shutdownDuringRetry: Boolean) {
        val attempted = CountDownLatch(1)
        val attempts = AtomicInteger()
        val completed = CountDownLatch(1)
        val completions = AtomicInteger()
        val notifications = AtomicInteger()
        var output: List<String>? = null
        val executor = RootExecutor(
            { error("No root shell should be opened") },
            { error("Cancellation must not change root availability") },
            { error("No default preferences should be read") },
            Dispatchers.Main, Dispatchers.IO,
            object : RootConsoleFactory() {
                override fun open(): Shell.Console {
                    attempts.incrementAndGet()
                    attempted.countDown()
                    if (shutdownDuringRetry) {
                        throw IllegalStateException("Simulated shell-open failure")
                    } else {
                        throw CancellationException("Simulated shell-open cancellation")
                    }
                }
            }
        )
        executor.onCommandsDoneListener = object : RootExecutor.OnCommandsDoneListener {
            override fun onCommandsDone(results: List<String>, mark: Int) {
                notifications.incrementAndGet()
            }
        }
        val scope = RootExecutor::class.java.getDeclaredField("coroutineScope").let {
            it.isAccessible = true
            it.get(executor) as CoroutineScope
        }
        try {
            executor.execute(listOf("echo test"), RootCommandsMark.NULL_MARK,
                object : ResultReceiver(Handler(Looper.getMainLooper())) {
                    override fun onReceiveResult(resultCode: Int, data: android.os.Bundle?) {
                        output = data?.let {
                            BundleCompat.getSerializable(it, "CommandsResult", RootCommands::class.java)?.commands
                        }
                        completions.incrementAndGet()
                        completed.countDown()
                    }
                })
            assertTrue(attempted.await(5, TimeUnit.SECONDS))
            if (shutdownDuringRetry) {
                executor.stopExecutor()
                runBlocking {
                    withTimeout(5000) { requireNotNull(scope.coroutineContext[Job]).join() }
                }
            }
            assertTrue(completed.await(5, TimeUnit.SECONDS))
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            assertEquals(1, attempts.get())
            assertEquals(1, completions.get())
            assertEquals(0, notifications.get())
            assertEquals(listOf("Root command execution was cancelled"), output)
        } finally {
            executor.stopExecutor()
        }
    }

    @Test fun completionIncludesResultsAfterNormalCommandsDoneCallback() {
        val preferences = Proxy.newProxyInstance(
            PreferenceRepository::class.java.classLoader,
            arrayOf(PreferenceRepository::class.java)
        ) { _, method, _ ->
            check(method.name == "getBoolPreference")
            false
        } as PreferenceRepository
        val executor = RootExecutor(
            { error("No root shell should be opened") }, { preferences },
            { error("No default preferences should be read") }, Dispatchers.Main, Dispatchers.IO,
            unexpectedConsoleFactory()
        )
        val completed = CountDownLatch(1)
        var broadcastResults: List<String>? = null
        var callbackResults: List<String>? = null
        var code = -1
        executor.onCommandsDoneListener = object : RootExecutor.OnCommandsDoneListener {
            override fun onCommandsDone(results: List<String>, mark: Int) {
                broadcastResults = results
            }
        }
        try {
            executor.execute(emptyList(), RootCommandsMark.NULL_MARK,
                object : ResultReceiver(Handler(Looper.getMainLooper())) {
                    override fun onReceiveResult(resultCode: Int, data: android.os.Bundle?) {
                        code = resultCode
                        callbackResults = data?.let {
                            BundleCompat.getSerializable(it, "CommandsResult", RootCommands::class.java)?.commands
                        }
                        completed.countDown()
                    }
                })
            assertTrue(completed.await(5, TimeUnit.SECONDS))
            assertEquals(0, code)
            assertEquals(emptyList<String>(), broadcastResults)
            assertEquals(broadcastResults, callbackResults)
        } finally {
            executor.stopExecutor()
        }
    }

    private fun unexpectedConsoleFactory() = object : RootConsoleFactory() {
        override fun open(): Shell.Console = error("No root shell should be opened")
    }

    private class PausedDispatcher : CoroutineDispatcher() {
        val pending = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { pending.add(block) }
        fun drain() { while (pending.isNotEmpty()) pending.removeFirst().run() }
    }

    @Test fun overflowReleasesOldestAndShutdownReleasesRemainingReceivers() {
        val dispatcher = PausedDispatcher()
        val executor = RootExecutor(
            { error("No root shell should be opened") },
            { error("No root preferences should be read") },
            { error("No root preferences should be read") },
            Dispatchers.Main, dispatcher, unexpectedConsoleFactory()
        )
        val results = IntArray(12)
        val codes = IntArray(12) { -1 }
        fun receiver(index: Int) = object : ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(resultCode: Int, resultData: android.os.Bundle?) {
                results[index]++
                codes[index] = resultCode
            }
        }
        try {
            for (index in 0..10) executor.execute(listOf("echo $index"), RootCommandsMark.NULL_MARK, receiver(index))
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            assertEquals(1, results[0])
            assertEquals(1, codes[0])
            for (index in 1..10) assertEquals(0, results[index])
            executor.stopExecutor()
            dispatcher.drain()
            executor.execute(listOf("echo closed"), RootCommandsMark.NULL_MARK, receiver(11))
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            for (index in results.indices) {
                assertEquals("Receiver $index must be released once", 1, results[index])
                assertEquals(1, codes[index])
            }
        } finally {
            executor.stopExecutor()
            dispatcher.drain()
        }
    }
}
