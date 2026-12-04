package pan.alexander.tordnscrypt.utils.workers

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.edit
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentHostCallback
import androidx.preference.Preference
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dagger.Lazy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.modules.ModulesAux
import pan.alexander.tordnscrypt.settings.PreferencesFastFragment
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.SITES_IPS_REFRESH_INTERVAL
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.lang.reflect.Proxy

@RunWith(AndroidJUnit4::class)
class UpdateIPsManagerTest {
    private class HostActivity(context: Context) : FragmentActivity() {
        init { attachBaseContext(context) }
    }

    private class Fixture : AutoCloseable {
        private val instrumentation = InstrumentationRegistry.getInstrumentation()
        private val target = instrumentation.targetContext
        val preferences = target.getSharedPreferences("ip-refresh-test", Context.MODE_PRIVATE)
        val onIntervalRead = AtomicReference<(() -> Unit)?>()
        private val managedPreferences = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            val result = method.invoke(preferences, *(args ?: emptyArray()))
            if (method.name == "getString" && args?.firstOrNull() == SITES_IPS_REFRESH_INTERVAL) {
                onIntervalRead.getAndSet(null)?.invoke()
            }
            result
        } as SharedPreferences
        private val context = object : ContextWrapper(target) {
            override fun getSharedPreferences(name: String?, mode: Int) = managedPreferences
        }
        private val savedTorRunning = ModulesAux.isTorSavedStateRunning()
        val manager = UpdateIPsManager(context)
        private val workManager = WorkManager.getInstance(target)
        private val workName = "pan.alexander.tordnscrypt.REFRESH_IPS_WORK"

        init {
            workManager.cancelUniqueWork(workName).result.get(10, TimeUnit.SECONDS)
            preferences.edit { clear(); putString(SITES_IPS_REFRESH_INTERVAL, "2") }
            ModulesAux.saveTorStateRunning(false)
        }

        fun activeWork(): List<WorkInfo> = workManager.getWorkInfosForUniqueWork(workName)
            .get(10, TimeUnit.SECONDS).filterNot { it.state.isFinished }

        fun awaitWork(predicate: (List<WorkInfo>) -> Boolean): List<WorkInfo> {
            val deadline = SystemClock.elapsedRealtime() + 5_000
            do {
                val work = activeWork()
                if (predicate(work)) return work
                Thread.sleep(20)
            } while (SystemClock.elapsedRealtime() < deadline)
            throw AssertionError("Unexpected active IP-refresh work: ${activeWork()}")
        }

        fun start(): WorkInfo {
            manager.startRefreshTorUnlockIPs()
            return awaitWork { it.size == 1 }.single()
        }

        fun changeInterval(value: String, beforeChange: () -> Unit = {}): Boolean {
            var accepted = false
            instrumentation.runOnMainSync {
                val activity = HostActivity(context)
                val fragment = PreferencesFastFragment().apply {
                    updateIPsManager = Lazy { manager }
                    defaultPreferences = Lazy { preferences }
                }
                val host = object : FragmentHostCallback<FragmentActivity>(
                    activity, Handler(Looper.getMainLooper()), 0
                ) {
                    override fun onGetHost() = activity
                }
                Fragment::class.java.getDeclaredField("mHost").apply { isAccessible = true }
                    .set(fragment, host)
                val preference = Preference(context).apply { key = SITES_IPS_REFRESH_INTERVAL }
                beforeChange()
                accepted = fragment.onPreferenceChange(preference, value)
                if (accepted) {
                    preferences.edit { putString(SITES_IPS_REFRESH_INTERVAL, value) }
                }
            }
            return accepted
        }

        fun awaitSchedulingOperations() {
            workManager.cancelUniqueWork("$workName.barrier").result.get(10, TimeUnit.SECONDS)
        }

        override fun close() {
            workManager.cancelUniqueWork(workName).result.get(10, TimeUnit.SECONDS)
            preferences.edit { clear() }
            ModulesAux.saveTorStateRunning(savedTorRunning)
        }
    }

    @Test fun stopCancelsExistingWorkEvenWhenIntervalIsZero(): Unit = Fixture().use { f ->
        f.start()
        f.preferences.edit { putString(SITES_IPS_REFRESH_INTERVAL, "0") }
        f.manager.stopRefreshTorUnlockIPs()
        f.awaitWork { it.isEmpty() }
    }

    @Test fun startingWithZeroIntervalCancelsExistingWork(): Unit = Fixture().use { f ->
        f.start()
        f.preferences.edit { putString(SITES_IPS_REFRESH_INTERVAL, "0") }
        f.manager.startRefreshTorUnlockIPs()
        f.awaitWork { it.isEmpty() }
    }

    @Test fun disablingInSettingsPersistsAndCancelsWork(): Unit = Fixture().use { f ->
        ModulesAux.saveTorStateRunning(true)
        f.start()
        assertTrue(f.changeInterval("0"))
        assertEquals("0", f.preferences.getString(SITES_IPS_REFRESH_INTERVAL, null))
        f.awaitWork { it.isEmpty() }
    }

    @Test fun changingIntervalUsesNewValueImmediately(): Unit = Fixture().use { f ->
        ModulesAux.saveTorStateRunning(true)
        val previous = f.start()
        assertTrue(f.changeInterval("8"))
        val current = f.awaitWork {
            it.size == 1 && it.single().periodicityInfo?.repeatIntervalMillis == TimeUnit.HOURS.toMillis(8)
        }.single()
        assertTrue(previous.id != current.id)
        assertEquals("8", f.preferences.getString(SITES_IPS_REFRESH_INTERVAL, null))
    }

    @Test fun enablingWhileTorIsRunningSchedulesWork(): Unit = Fixture().use { f ->
        ModulesAux.saveTorStateRunning(true)
        f.preferences.edit { putString(SITES_IPS_REFRESH_INTERVAL, "0") }
        assertTrue(f.changeInterval("4"))
        f.awaitWork { it.size == 1 }
    }

    @Test fun autostartAllowsSchedulingWhileTorIsStopped(): Unit = Fixture().use { f ->
        f.preferences.edit { putBoolean("swAutostartTor", true) }
        assertTrue(f.changeInterval("4"))
        f.awaitWork { it.size == 1 }
    }

    @Test fun idleSettingsChangeCancelsStaleWork(): Unit = Fixture().use { f ->
        f.start()
        assertTrue(f.changeInterval("4"))
        f.awaitWork { it.isEmpty() }
    }

    @Test fun invalidAndOverflowingIntervalsLeaveScheduleUnchanged(): Unit = Fixture().use { f ->
        ModulesAux.saveTorStateRunning(true)
        val previous = f.start()
        listOf("", "-1", "abc", "9223372036854775808").forEach {
            assertFalse("Accepted invalid interval: $it", f.changeInterval(it))
        }
        assertEquals(previous.id, f.activeWork().single().id)
    }

    @Test fun enabledWorkRetainsConstraintsAndInitialDelay(): Unit = Fixture().use { f ->
        val work = f.start()
        assertEquals(TimeUnit.HOURS.toMillis(2), work.periodicityInfo?.repeatIntervalMillis)
        assertEquals(TimeUnit.MINUTES.toMillis(1), work.initialDelayMillis)
        assertTrue(work.constraints.requiresBatteryNotLow())
        assertTrue(work.constraints.requiresStorageNotLow())
        assertEquals(NetworkType.CONNECTED, work.constraints.requiredNetworkType)
    }

    @Test fun overlappingStartCannotUndoDisabling() {
        checkOverlappingStart("0")
    }

    @Test fun overlappingStartCannotRestoreOldInterval() {
        checkOverlappingStart("8")
    }

    private fun checkOverlappingStart(value: String) = Fixture().use { f ->
        ModulesAux.saveTorStateRunning(true)
        f.start()
        val readStarted = CountDownLatch(1)
        val releaseRead = CountDownLatch(1)
        val changeStarted = CountDownLatch(1)
        val changeFinished = CountDownLatch(1)
        val serializedRead = AtomicBoolean()
        val failure = AtomicReference<Throwable>()
        f.onIntervalRead.set {
            serializedRead.set(Thread.holdsLock(f.manager))
            readStarted.countDown()
            check(releaseRead.await(10, TimeUnit.SECONDS)) { "Interval read was not released" }
        }
        val starter = Thread {
            try {
                f.manager.startRefreshTorUnlockIPs()
            } catch (e: Throwable) {
                failure.set(e)
            }
        }
        val changer = Thread {
            try {
                check(f.changeInterval(value) { changeStarted.countDown() })
            } catch (e: Throwable) {
                failure.set(e)
            } finally {
                changeFinished.countDown()
            }
        }
        try {
            starter.start()
            assertTrue(readStarted.await(5, TimeUnit.SECONDS))
            changer.start()
            assertTrue(changeStarted.await(5, TimeUnit.SECONDS))
            // Before serialization, finish the edit before releasing the stale read.
            // A reader holding the manager monitor must be released to let the edit finish.
            if (!serializedRead.get()) {
                assertTrue(changeFinished.await(5, TimeUnit.SECONDS))
            }
        } finally {
            releaseRead.countDown()
            starter.join(5_000)
            changer.join(5_000)
        }
        assertFalse(starter.isAlive)
        assertFalse(changer.isAlive)
        failure.get()?.let { throw AssertionError(it) }
        f.awaitSchedulingOperations()
        assertEquals(value, f.preferences.getString(SITES_IPS_REFRESH_INTERVAL, null))
        val work = f.activeWork()
        if (value == "0") {
            assertTrue("A stale start recreated disabled work", work.isEmpty())
        } else {
            assertEquals(1, work.size)
            assertEquals(TimeUnit.HOURS.toMillis(value.toLong()), work.single().periodicityInfo?.repeatIntervalMillis)
        }
    }
}
