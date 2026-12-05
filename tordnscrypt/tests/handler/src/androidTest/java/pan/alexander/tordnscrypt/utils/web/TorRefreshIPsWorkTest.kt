package pan.alexander.tordnscrypt.utils.web

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.testing.TestWorkerBuilder
import dagger.Lazy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsInteractor
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsResolutionResult
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsFailure
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.utils.enums.OperationMode.VPN_MODE
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.*
import pan.alexander.tordnscrypt.utils.workers.UpdateIPsWorker
import java.util.concurrent.Executor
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
        val stored = mutableMapOf<String, HashSet<String>>()
        val writes = mutableListOf<String>()
        val attempts = mutableListOf<String>()
        val answers = mutableMapOf<String, Set<String>>()
        val failures = mutableSetOf<String>()
        private val repository = Proxy.newProxyInstance(
            PreferenceRepository::class.java.classLoader, arrayOf(PreferenceRepository::class.java)
        ) { _, method, args ->
            val key = args!![0] as String
            when (method.name) {
                "getStringSetPreference" -> LinkedHashSet(stored[key] ?: emptySet())
                "setStringSetPreference" -> {
                    stored[key] = HashSet((args[1] as Set<*>).map { it as String })
                    writes.add(key)
                    null
                }
                else -> error("Unexpected preference method: ${method.name}")
            }
        } as PreferenceRepository
        private val dns = Proxy.newProxyInstance(
            DnsInteractor::class.java.classLoader, arrayOf(DnsInteractor::class.java)
        ) { _, method, args ->
            check(method.name == "resolveDomainWithResult" && args?.size == 2)
            val host = args[0] as String
            attempts.add(host)
            val failure = if (host in failures) {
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
            preferenceRepository = Lazy { repository }
            dnsInteractor = Lazy { dns }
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
        assertEquals(oldAddresses, f.stored[failedKey])
        assertEquals(setOf("192.0.2.2"), f.stored[successfulKey])
        assertEquals(listOf(successfulKey), f.writes)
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
        assertEquals(setOf("192.0.2.10"), f.stored[IPS_TO_UNLOCK])
        assertEquals(emptyList<String>(), f.writes)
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
}
