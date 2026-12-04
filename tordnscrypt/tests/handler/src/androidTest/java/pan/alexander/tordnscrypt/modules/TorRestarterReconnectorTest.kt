package pan.alexander.tordnscrypt.modules

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.domain.connection_checker.ConnectionCheckerInteractor
import pan.alexander.tordnscrypt.domain.connection_checker.OnInternetConnectionCheckedListener
import pan.alexander.tordnscrypt.settings.PathVars
import pan.alexander.tordnscrypt.utils.TestCoroutineClock
import pan.alexander.tordnscrypt.utils.enums.ModuleState
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class TorRestarterReconnectorTest {
    private class Checker : ConnectionCheckerInteractor {
        var network = true
        var requests = 0
        var probe: suspend () -> Boolean = { true }
        var onNetworkResultRead: (() -> Unit)? = null
        override suspend fun confirmTorConnectionFailure(): Boolean {
            requests++
            return probe()
        }
        override fun <T : OnInternetConnectionCheckedListener> addListener(listener: T) = Unit
        override fun <T : OnInternetConnectionCheckedListener> removeListener(listener: T) = Unit
        override fun checkInternetConnection() = Unit
        override fun checkInternetConnection(retryImmediately: Boolean) = Unit
        override fun checkInternetConnectionIfStale() = Unit
        override fun getInternetConnectionResult() = false
        override fun setInternetConnectionResult(internetIsAvailable: Boolean) = Unit
        override fun checkNetworkConnection() = Unit
        override fun getNetworkConnectionResult(): Boolean {
            onNetworkResultRead?.invoke()
            return network
        }
        override fun setNetworkConnectionResult(networkIsAvailable: Boolean) { network = networkIsAvailable }
        override fun onNetworkChanged() = Unit
        override fun onInteractiveStateChanged() = Unit
        override fun isFreeWiFiAccessPointDetected() = false
    }

    private class Fixture(ready: Boolean = true) : AutoCloseable {
        private val target = InstrumentationRegistry.getInstrumentation().targetContext
        private val preferences = target.getSharedPreferences("tor-recovery-regression", Context.MODE_PRIVATE)
        private val directory = File(target.cacheDir, "tor-recovery-regression")
        private val status = ModulesStatus.getInstance()
        private val savedState = status.torState
        private val savedReady = status.isTorReady
        val clock = TestCoroutineClock()
        val checker = Checker()
        val actions = mutableListOf<String?>()
        private val context = object : ContextWrapper(target) {
            override fun getSharedPreferences(name: String?, mode: Int) = preferences
            override fun getApplicationInfo() = ApplicationInfo(target.applicationInfo).apply {
                dataDir = directory.absolutePath
            }
            override fun startService(service: Intent): ComponentName {
                actions.add(service.action)
                return ComponentName(target, ModulesService::class.java)
            }
            override fun startForegroundService(service: Intent) = startService(service)
        }
        val restarter: TorRestarterReconnector
        val consensus = File(directory, "tor_data/cached-microdesc-consensus")

        init {
            preferences.edit(commit = true) { clear() }
            assertTrue(directory.isDirectory || directory.mkdirs())
            assertTrue(consensus.parentFile!!.isDirectory || consensus.parentFile!!.mkdirs())
            consensus.writeText("preserve until restart is confirmed")
            status.setTorState(ModuleState.RUNNING)
            status.isTorReady = ready
            val constructor = PathVars::class.java.getDeclaredConstructor(Context::class.java)
                .apply { isAccessible = true }
            restarter = TorRestarterReconnector(context, clock, constructor.newInstance(context), dagger.Lazy { checker })
        }

        fun start() {
            restarter.startRestarterCounter()
            clock.runCurrent()
        }

        fun recoveryActions() = actions.filter {
            it == ModulesServiceActions.ACTION_RESTART_TOR || it == ModulesServiceActions.ACTION_RESTART_TOR_FULL
        }

        override fun close() {
            restarter.stopRestarterCounters()
            clock.runCurrent()
            status.setTorState(savedState)
            status.isTorReady = savedReady
            preferences.edit(commit = true) { clear() }
            assertTrue(directory.deleteRecursively())
        }
    }

    @Test fun recoveredTorIsNotReconfiguredOrRestarted() {
        Fixture().use { f ->
            f.checker.probe = { false }
            f.start()
            f.clock.advanceBy(300_000)
            assertEquals(1, f.checker.requests)
            assertTrue(f.recoveryActions().isEmpty())
            assertTrue(f.consensus.exists())
        }
    }

    @Test fun reloadAndFullRestartEachRequireFreshConfirmation() {
        Fixture().use { f ->
            val response = CompletableDeferred<Boolean>()
            f.checker.probe = { response.await() }
            f.start()
            f.clock.advanceBy(10_000)
            assertEquals(1, f.checker.requests)
            assertTrue(f.recoveryActions().isEmpty())
            f.clock.advanceBy(60_000)
            assertEquals(1, f.checker.requests)
            assertTrue(f.consensus.exists())
            response.complete(true)
            f.clock.runCurrent()
            assertEquals(listOf(ModulesServiceActions.ACTION_RESTART_TOR), f.recoveryActions())
            assertTrue(f.consensus.exists())
            f.clock.advanceBy(50_000)
            assertEquals(2, f.checker.requests)
            assertEquals(listOf(ModulesServiceActions.ACTION_RESTART_TOR,
                ModulesServiceActions.ACTION_RESTART_TOR_FULL), f.recoveryActions())
            assertFalse(f.consensus.exists())
        }
    }

    @Test fun recoveryBeforeFullRestartPreservesConsensus() {
        Fixture().use { f ->
            f.checker.probe = { f.checker.requests == 1 }
            f.start()
            f.clock.advanceBy(60_000)
            assertEquals(2, f.checker.requests)
            assertEquals(listOf(ModulesServiceActions.ACTION_RESTART_TOR), f.recoveryActions())
            assertTrue(f.consensus.exists())
        }
    }

    @Test fun partialRecoveryAlsoWaitsForConfirmation() {
        for (failed in listOf(false, true)) {
            Fixture(ready = false).use { f ->
                val response = CompletableDeferred<Boolean>()
                f.checker.probe = { response.await() }
                f.start()
                f.clock.advanceBy(60_000)
                assertEquals(1, f.checker.requests)
                assertTrue(f.recoveryActions().isEmpty())
                response.complete(failed)
                f.clock.runCurrent()
                assertEquals(if (failed) listOf(ModulesServiceActions.ACTION_RESTART_TOR) else emptyList<String>(),
                    f.recoveryActions())
                assertTrue(f.consensus.exists())
            }
        }
    }

    @Test fun cancellationPreventsLateRecoveryAction() {
        Fixture().use { f ->
            val response = CompletableDeferred<Boolean>()
            f.checker.probe = { response.await() }
            f.start()
            f.clock.advanceBy(10_000)
            f.restarter.stopRestarterCounters()
            f.clock.runCurrent()
            response.complete(true)
            f.clock.advanceBy(300_000)
            assertTrue(f.recoveryActions().isEmpty())
            assertTrue(f.consensus.exists())
        }
    }

    @Test fun torOrNetworkChangesPreventLateRecoveryAction() {
        for (change in 0..2) {
            Fixture().use { f ->
                val response = CompletableDeferred<Boolean>()
                f.checker.probe = { response.await() }
                f.start()
                f.clock.advanceBy(10_000)
                when (change) {
                    0 -> ModulesStatus.getInstance().setTorState(ModuleState.STOPPED)
                    1 -> ModulesStatus.getInstance().isTorReady = false
                    2 -> f.checker.network = false
                }
                response.complete(true)
                f.clock.advanceBy(300_000)
                assertTrue(f.recoveryActions().isEmpty())
                assertTrue(f.consensus.exists())
            }
        }
    }

    @Test fun cancellationDuringFinalAvailabilityReadPreventsEveryRecoveryAction() {
        for (stage in 0..2) {
            Fixture(ready = stage != 0).use { f ->
                f.checker.probe = {
                    if (stage != 2 || f.checker.requests == 2) {
                        f.checker.onNetworkResultRead = { f.restarter.stopRestarterCounters() }
                    }
                    true
                }
                f.start()
                f.clock.advanceBy(60_000)
                assertEquals(if (stage == 2) listOf(ModulesServiceActions.ACTION_RESTART_TOR) else emptyList<String>(),
                    f.recoveryActions())
                assertTrue(f.consensus.exists())
            }
        }
    }

    @Test fun torChangesDuringFinalAvailabilityReadPreventRecovery() {
        for (change in 0..1) {
            Fixture().use { f ->
                f.checker.probe = {
                    f.checker.onNetworkResultRead = {
                        if (change == 0) ModulesStatus.getInstance().setTorState(ModuleState.STOPPED)
                        else ModulesStatus.getInstance().isTorReady = false
                    }
                    true
                }
                f.start()
                f.clock.advanceBy(60_000)
                assertTrue(f.recoveryActions().isEmpty())
                assertTrue(f.consensus.exists())
            }
        }
    }

    @Test fun unavailableNetworkDoesNotTriggerConfirmationOrRestart() {
        Fixture().use { f ->
            f.checker.network = false
            f.start()
            f.clock.advanceBy(60_000)
            assertEquals(0, f.checker.requests)
            assertTrue(f.recoveryActions().isEmpty())
            assertTrue(f.consensus.exists())
        }
    }
}
