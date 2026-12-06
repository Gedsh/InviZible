package pan.alexander.tordnscrypt.utils.web

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.testing.TestWorkerBuilder
import dagger.Lazy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsInteractor
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsResolutionResult
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsFailure
import pan.alexander.tordnscrypt.domain.tor_ips.TorIpsInteractorImpl
import pan.alexander.tordnscrypt.domain.tor_ips.SiteAddressesRepository
import pan.alexander.tordnscrypt.settings.tor_ips.SiteTestPreferences
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.utils.enums.OperationMode.VPN_MODE
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.*
import pan.alexander.tordnscrypt.utils.workers.UpdateIPsWorker
import java.util.concurrent.Executor
import java.util.concurrent.CancellationException
import java.lang.reflect.Proxy
import java.net.SocketTimeoutException

@RunWith(AndroidJUnit4::class)
class TorRefreshIPsWorkTest {
    private class Fixture : AutoCloseable {
        private val target = InstrumentationRegistry.getInstrumentation().targetContext
        private val preferences = target.getSharedPreferences("ip-refresh-results-test", Context.MODE_PRIVATE)
        private val status = ModulesStatus.getInstance()
        private val savedMode = status.mode
        private val savedRulesRequested = ModulesStatus::class.java
            .getDeclaredMethod("isIptablesRulesUpdateRequested")
            .apply { isAccessible = true }.invoke(status) as Boolean
        private val context = object : ContextWrapper(target) {
            override fun startService(service: Intent) = null
            override fun startForegroundService(service: Intent) = null
        }
        private val sitePreferences = SiteTestPreferences()
        val stored = sitePreferences.sets
        val writes = mutableListOf<String>()
        val attempts = mutableListOf<String>()
        val answers = mutableMapOf<String, Set<String>>()
        val failures = mutableSetOf<String>()
        var onLookup: () -> Unit = {}
        var onWrite: () -> Unit = {}
        var resolutionFailure: Throwable? = null
        private val repository = object : SiteAddressesRepository by sitePreferences.repository {
            override fun saveAddresses(key: String, entries: Set<String>) {
                sitePreferences.repository.saveAddresses(key, entries)
                if (key in setOf(IPS_TO_UNLOCK, IPS_FOR_CLEARNET, IPS_TO_UNLOCK_TETHER, IPS_FOR_CLEARNET_TETHER)) {
                    writes.add(key)
                    onWrite()
                }
            }
        }
        private val dns = Proxy.newProxyInstance(
            DnsInteractor::class.java.classLoader, arrayOf(DnsInteractor::class.java)
        ) { _, method, args ->
            check(method.name == "resolveDomainWithResult" && args?.size == 2)
            val host = args[0] as String
            attempts.add(host)
            onLookup()
            val failure = resolutionFailure?.let { DnsFailure("Simulated failure", it) } ?: if (host in failures) {
                DnsFailure("Simulated DNS timeout", SocketTimeoutException("Simulated DNS timeout"))
            } else null
            DnsResolutionResult(answers[host] ?: emptySet(), failure)
        } as DnsInteractor

        // Never enqueued: the refresh implementation only reads Worker.isStopped().
        private val worker = TestWorkerBuilder.from(
            context, UpdateIPsWorker::class.java, Executor { it.run() }
        ).build()
        val work = TorRefreshIPsWork(worker).apply {
            context = this@Fixture.context
            defaultPreferences = Lazy { preferences }
            dnsInteractor = Lazy { dns }
            torIpsInteractor = Lazy {
                TorIpsInteractorImpl(repository)
            }
        }

        fun stop() {
            ListenableWorker::class.java.getMethod("stop", Int::class.javaPrimitiveType)
                .invoke(worker, WorkInfo.STOP_REASON_CANCELLED_BY_APP)
        }

        init {
            preferences.edit {
                clear()
                putBoolean(ALL_THROUGH_TOR, false)
                putBoolean("pref_common_tor_route_all", false)
                putBoolean(TOR_TETHERING, true)
            }
            status.mode = VPN_MODE
        }

        fun routeAll(enabled: Boolean) {
            preferences.edit {
                putBoolean(ALL_THROUGH_TOR, enabled)
                putBoolean("pref_common_tor_route_all", enabled)
            }
        }

        override fun close() {
            preferences.edit { clear() }
            status.mode = savedMode
            status.setIptablesRulesUpdateRequested(savedRulesRequested)
        }
    }

    private fun checkPartialFailure(routeAll: Boolean, failedTether: Boolean) = Fixture().use { f ->
        f.routeAll(routeAll)
        val deviceKey = if (routeAll) IPS_FOR_CLEARNET else IPS_TO_UNLOCK
        val tetherKey = if (routeAll) IPS_FOR_CLEARNET_TETHER else IPS_TO_UNLOCK_TETHER
        val prefix = if (routeAll) "clearnet" else "unlock"
        val failedKey = if (failedTether) tetherKey else deviceKey
        val successfulKey = if (failedTether) deviceKey else tetherKey
        val failedSuffix = if (failedTether) "Tether" else ""
        val successfulSuffix = if (failedTether) "" else "Tether"
        val oldAddresses = hashSetOf("192.0.2.10", "192.0.2.11")
        f.stored[failedKey] = HashSet(oldAddresses)
        f.stored[successfulKey] = hashSetOf("192.0.2.20")
        f.stored["${prefix}Hosts$failedSuffix"] = linkedSetOf(
            "https://good.example", "https://timeout.example"
        )
        f.stored["${prefix}IPs$failedSuffix"] = hashSetOf("192.0.2.99")
        f.stored["${prefix}Hosts$successfulSuffix"] = hashSetOf("https://other.example")
        f.answers["https://good.example"] = setOf("192.0.2.1")
        f.answers["https://other.example"] = setOf("192.0.2.2")
        f.failures.add("https://timeout.example")
        f.answers["https://timeout.example"] = setOf("192.0.2.222")

        assertEquals(ListenableWorker.Result.retry(), f.work.refreshIPs())
        assertEquals(oldAddresses + setOf("192.0.2.1", "192.0.2.99"), f.stored[failedKey])
        assertEquals(setOf("192.0.2.2"), f.stored[successfulKey])
        assertEquals(setOf(failedKey, successfulKey), f.writes.toSet())
        assertEquals(1, f.attempts.count { it == "https://good.example" })
        assertEquals(1, f.attempts.count { it == "https://timeout.example" })

        f.failures.clear()
        f.answers["https://timeout.example"] = setOf("192.0.2.3")
        assertEquals(ListenableWorker.Result.success(), f.work.refreshIPs())
        assertEquals(setOf("192.0.2.1", "192.0.2.3", "192.0.2.99"), f.stored[failedKey])
    }

    @Test fun failedDeviceListIsPreservedWhileTetheringUpdates(): Unit =
        checkPartialFailure(false, false)

    @Test fun failedTetheringListIsPreservedWhileDeviceUpdates(): Unit =
        checkPartialFailure(false, true)

    @Test fun failedClearnetDeviceListIsPreserved(): Unit = checkPartialFailure(true, false)

    @Test fun failedClearnetTetheringListIsPreserved(): Unit = checkPartialFailure(true, true)

    @Test fun allFailedLookupsPreserveExplicitAndSavedAddresses(): Unit = Fixture().use { f ->
        f.stored["unlockHosts"] = hashSetOf("https://timeout.example")
        f.stored["unlockIPs"] = hashSetOf("192.0.2.99")
        f.stored[IPS_TO_UNLOCK] = hashSetOf("192.0.2.10")
        f.failures.add("https://timeout.example")
        assertEquals(ListenableWorker.Result.retry(), f.work.refreshIPs())
        assertEquals(setOf("192.0.2.10", "192.0.2.99"), f.stored[IPS_TO_UNLOCK])
        assertEquals(listOf(IPS_TO_UNLOCK), f.writes)
    }

    @Test fun completeListReplacesSavedAddresses(): Unit = Fixture().use { f ->
        f.stored["unlockHosts"] = hashSetOf("https://good.example")
        f.stored["unlockIPs"] = hashSetOf("192.0.2.99")
        f.stored[IPS_TO_UNLOCK] = hashSetOf("192.0.2.10")
        f.answers["https://good.example"] = setOf("192.0.2.1", "2001:db8::1")
        assertEquals(ListenableWorker.Result.success(), f.work.refreshIPs())
        assertEquals(setOf("192.0.2.1", "2001:db8::1", "192.0.2.99"), f.stored[IPS_TO_UNLOCK])
    }

    @Test fun failedResolutionDoesNotRetryImmediately(): Unit = Fixture().use { f ->
        f.stored["unlockHosts"] = hashSetOf("https://timeout.example")
        f.failures.add("https://timeout.example")
        assertEquals(ListenableWorker.Result.retry(), f.work.refreshIPs())
        assertEquals(listOf("https://timeout.example"), f.attempts)
        assertTrue(f.writes.isEmpty())
    }

    @Test fun emptyResolutionDoesNotRetryImmediately(): Unit = Fixture().use { f ->
        f.stored["unlockHosts"] = hashSetOf("https://empty.example")
        assertEquals(ListenableWorker.Result.retry(), f.work.refreshIPs())
        assertEquals(listOf("https://empty.example"), f.attempts)
        assertTrue(f.writes.isEmpty())
    }

    @Test fun emptyHostnameRetainsItsOwnAddressesWhileOtherHostUpdates(): Unit = Fixture().use { f ->
        val sites = f.work.torIpsInteractor.get()
        sites.addDomainToPreferences("https://old.example", "unlockHosts")
        sites.saveResolvedAddresses("unlockHosts", "https://old.example", setOf("192.0.2.10"))
        sites.addDomainToPreferences("https://good.example", "unlockHosts")
        f.answers["https://good.example"] = setOf("192.0.2.1")
        assertEquals(ListenableWorker.Result.retry(), f.work.refreshIPs())
        assertEquals(setOf("192.0.2.10", "192.0.2.1"), f.stored[IPS_TO_UNLOCK])
    }

    @Test fun malformedSavedEntriesAreNotResolvedOrUsedForRouting(): Unit = Fixture().use { f ->
        f.stored["unlockHosts"] = hashSetOf("https://bad name")
        f.stored["unlockIPs"] = hashSetOf("999.1.1.1", "#192.0.2.2", "192.0.2.1")
        assertEquals(ListenableWorker.Result.success(), f.work.refreshIPs())
        assertTrue(f.attempts.isEmpty())
        assertEquals(setOf("192.0.2.1"), f.stored[IPS_TO_UNLOCK])
    }

    @Test fun stoppedWorkerDoesNotStartAnyLookup(): Unit = Fixture().use { f ->
        f.stored["unlockHosts"] = hashSetOf("https://device.example")
        f.stored["unlockHostsTether"] = hashSetOf("https://tether.example")
        f.stop()
        assertEquals(ListenableWorker.Result.failure(), f.work.refreshIPs())
        assertTrue(f.attempts.isEmpty())
        assertTrue(f.writes.isEmpty())
    }

    @Test fun stoppingDuringLookupDiscardsPartialResultsAndSkipsRemainingWork(): Unit = Fixture().use { f ->
        f.stored["unlockHosts"] = linkedSetOf("https://first.example", "https://second.example")
        f.stored["unlockHostsTether"] = hashSetOf("https://tether.example")
        f.stored[IPS_TO_UNLOCK] = hashSetOf("192.0.2.10")
        f.answers["https://first.example"] = setOf("192.0.2.1")
        f.onLookup = { f.stop() }
        assertEquals(ListenableWorker.Result.failure(), f.work.refreshIPs())
        assertEquals(listOf("https://first.example"), f.attempts)
        assertEquals(setOf("192.0.2.10"), f.stored[IPS_TO_UNLOCK])
        assertTrue(f.writes.isEmpty())
    }

    @Test fun cancellationBetweenBatchesKeepsCompletedDeviceUpdate(): Unit = Fixture().use { f ->
        f.stored["unlockIPs"] = hashSetOf("192.0.2.1")
        f.stored["unlockHostsTether"] = hashSetOf("https://tether.example")
        f.onWrite = { f.stop() }
        assertEquals(ListenableWorker.Result.failure(), f.work.refreshIPs())
        assertEquals(setOf("192.0.2.1"), f.stored[IPS_TO_UNLOCK])
        assertEquals(listOf(IPS_TO_UNLOCK), f.writes)
        assertTrue(f.attempts.isEmpty())
        assertTrue(ModulesStatus::class.java.getDeclaredMethod("isIptablesRulesUpdateRequested")
            .apply { isAccessible = true }.invoke(ModulesStatus.getInstance()) as Boolean)
    }

    @Test fun resolverCancellationDoesNotBecomeDnsRetry(): Unit = Fixture().use { f ->
        f.stored["unlockHosts"] = hashSetOf("https://cancelled.example")
        f.stored["unlockHostsTether"] = hashSetOf("https://tether.example")
        f.onLookup = { throw CancellationException("Simulated cancellation") }
        assertEquals(ListenableWorker.Result.failure(), f.work.refreshIPs())
        assertEquals(listOf("https://cancelled.example"), f.attempts)
        assertTrue(f.writes.isEmpty())
    }

    @Test fun interruptedThreadDoesNotStartDnsAndKeepsInterruptFlag(): Unit = Fixture().use { f ->
        f.stored["unlockHosts"] = hashSetOf("https://device.example")
        try {
            Thread.currentThread().interrupt()
            assertEquals(ListenableWorker.Result.failure(), f.work.refreshIPs())
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
        assertTrue(f.attempts.isEmpty())
        assertTrue(f.writes.isEmpty())
    }

    @Test fun interruptedResolutionRestoresInterruptAndSkipsTethering(): Unit = Fixture().use { f ->
        f.stored["unlockHosts"] = hashSetOf("https://device.example")
        f.stored["unlockHostsTether"] = hashSetOf("https://tether.example")
        f.resolutionFailure = InterruptedException("Simulated interrupted lookup")
        try {
            assertEquals(ListenableWorker.Result.failure(), f.work.refreshIPs())
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
        assertEquals(listOf("https://device.example"), f.attempts)
        assertTrue(f.writes.isEmpty())
    }
}
