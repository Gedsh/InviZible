package pan.alexander.tordnscrypt.domain.connection_records

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.Lazy
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ObsoleteCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.App
import pan.alexander.tordnscrypt.domain.connection_checker.ConnectionCheckerInteractor
import pan.alexander.tordnscrypt.domain.connection_records.entities.DnsRecord
import pan.alexander.tordnscrypt.domain.connection_records.entities.PacketRecord
import pan.alexander.tordnscrypt.domain.connection_records.entities.PacketLogEntry
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsInteractor
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsResolutionResult
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.modules.ModulesReceiver
import pan.alexander.tordnscrypt.settings.tor_ips.DomainIpEntity
import pan.alexander.tordnscrypt.utils.TestCoroutineClock
import pan.alexander.tordnscrypt.utils.connectivitycheck.ConnectivityCheckManager
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.utils.executors.CoroutineExecutor
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.DNSCRYPT_BLOCK_IPv6
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.FIREWALL_ENABLED
import pan.alexander.tordnscrypt.vpn.service.VpnBuilder
import pan.alexander.tordnscrypt.vpn.service.ServiceVPN.LINES_IN_DNS_QUERY_RAW_RECORDS
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.BlockingQueue
import java.util.concurrent.ConcurrentSkipListSet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ConnectionRecordsConverterTest {
    private class Fixture(
        private val dispatcher: CoroutineDispatcher = TestCoroutineClock(),
        resolve: (String) -> String = { error("No DNS work should run in the paused worker") }
    ) : AutoCloseable {
        private val target = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = target.getSharedPreferences("converter-runtime-test", Context.MODE_PRIVATE)
        private val status = ModulesStatus.getInstance()
        private val savedMode = status.mode
        private val savedDns = VpnBuilder.vpnDnsSet
        private val savedMetered = status.isNetworkMetered
        private val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val flags = mutableMapOf(FIREWALL_ENABLED to false)
        var networkReads = 0
        private val context = object : ContextWrapper(target) {
            override fun getSharedPreferences(name: String?, mode: Int) = preferences
            override fun getSystemService(name: String): Any? {
                if (name != Context.CONNECTIVITY_SERVICE) {
                    return super.getSystemService(name)
                }
                networkReads++
                return null
            }
        }
        private val repository = Proxy.newProxyInstance(PreferenceRepository::class.java.classLoader,
            arrayOf(PreferenceRepository::class.java)) { _, method, args ->
            when (method.name) {
                "getBoolPreference" -> flags[args[0]] ?: false
                else -> error("Unexpected preference access: ${method.name}")
            }
        } as PreferenceRepository
        private val dns = object : DnsInteractor {
            override fun reverseResolve(ip: String): String = resolve(ip)
            override fun resolveDomain(domain: String, includeIPv6: Boolean): Set<String> =
                error("Unexpected forward resolution")
            override fun resolveDomain(domain: String, includeIPv6: Boolean, timeout: Int): Set<String> =
                error("Unexpected forward resolution")
            override fun resolveDomainWithResult(domain: String, includeIPv6: Boolean): DnsResolutionResult =
                error("Unexpected forward resolution")
            @OptIn(ObsoleteCoroutinesApi::class)
            override suspend fun resolveDomainOrIp(
                domainIps: Set<DomainIpEntity>, includeIPv6: Boolean, timeout: Int
            ): Set<DomainIpEntity> = error("Unexpected forward resolution")
        }
        val converter: ConnectionRecordsConverter
        private val receiver: ModulesReceiver

        init {
            assertTrue(preferences.edit().clear().commit())
            status.mode = OperationMode.VPN_MODE
            status.isNetworkMetered = false
            VpnBuilder.vpnDnsSet = null
            val checks = ConnectivityCheckManager(App.instance.daggerComponent.getPathVars().get(),
                dns, Lazy { preferences }, TestCoroutineClock())
            converter = ConnectionRecordsConverter(context, repository, Lazy { dns },
                CoroutineExecutor(scope, CoroutineExceptionHandler { _, error -> throw AssertionError(error) }),
                checks, Lazy { error("VPN conversion must not prepare root firewall rules") })
            val checker = Proxy.newProxyInstance(ConnectionCheckerInteractor::class.java.classLoader,
                arrayOf(ConnectionCheckerInteractor::class.java)) { _, method, _ ->
                check(method.name == "setNetworkConnectionResult")
                null
            } as ConnectionCheckerInteractor
            receiver = ModulesReceiver(null, null, Lazy { checker }, null, null, null, null, null, null)
            ModulesReceiver::class.java.getDeclaredField("context").apply {
                isAccessible = true
                set(receiver, context)
            }
        }

        fun networkAvailable(available: Boolean) {
            ModulesReceiver::class.java.getDeclaredMethod("setNetworkAvailable", Boolean::class.javaPrimitiveType).apply {
                isAccessible = true
                invoke(receiver, available)
            }
        }

        fun networkMetered(metered: Boolean) {
            status.isNetworkMetered = metered
        }

        @Suppress("UNCHECKED_CAST")
        fun queuedLookups(): List<String> =
            (ConnectionRecordsConverter::class.java.getDeclaredField("reverseLookupQueue").apply {
                isAccessible = true
            }.get(converter) as BlockingQueue<String>).toList()

        fun worker(): Job = field("task") as Job

        private fun field(name: String): Any? =
            ConnectionRecordsConverter::class.java.getDeclaredField(name).apply {
                isAccessible = true
            }.get(converter)

        @Suppress("UNCHECKED_CAST")
        private fun cache(): Map<String, String> = field("ipToHostAddressMap") as Map<String, String>

        fun cachedHost(ip: String): String? = cache()[ip]

        fun cacheSize(): Int = cache().size

        fun awaitHost(ip: String) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (cachedHost(ip) == null && System.nanoTime() < deadline) {
                Thread.sleep(1)
            }
            assertNotNull("Lookup did not populate cache for $ip", cachedHost(ip))
        }

        fun cancelScope() = scope.cancel()

        override fun close() {
            try {
                converter.onStop()
                scope.cancel()
                if (dispatcher !is TestCoroutineClock) {
                    runBlocking { withTimeout(5_000) { scope.coroutineContext[Job]!!.join() } }
                }
            } finally {
                status.mode = savedMode
                VpnBuilder.vpnDnsSet = savedDns
                status.isNetworkMetered = savedMetered
                assertTrue(preferences.edit().clear().commit())
            }
        }
    }

    private fun packet(address: String = "93.184.216.34", allowed: Boolean = false) =
        PacketRecord(1, 10123, "10.1.10.1", address, 443, 6, allowed)

    @Test fun firewallSettingChangesApplyWithoutRecreatingConverter() {
        Fixture().use { f ->
            assertFalse(f.converter.convertRecords(listOf(packet())).single().blocked)
            f.flags[FIREWALL_ENABLED] = true
            assertTrue(f.converter.convertRecords(listOf(packet())).single().blocked)
            assertFalse(f.converter.convertRecords(listOf(packet(allowed = true))).single().blocked)
            f.flags[FIREWALL_ENABLED] = false
            assertFalse(f.converter.convertRecords(listOf(packet())).single().blocked)
        }
    }

    @Test fun ipv6SettingChangesApplyToDnsRecordsWithoutRootNotifications() {
        Fixture().use { f ->
            val record = DnsRecord(1, "example.com", "example.com", "", "", 0, "2001:db8::1")
            assertFalse(f.converter.convertRecords(listOf(record)).single().blocked)
            assertTrue(f.preferences.edit().putBoolean(DNSCRYPT_BLOCK_IPv6, true).commit())
            assertTrue(f.converter.convertRecords(listOf(record)).single().blocked)
            assertTrue(f.preferences.edit().putBoolean(DNSCRYPT_BLOCK_IPv6, false).commit())
            assertFalse(f.converter.convertRecords(listOf(record)).single().blocked)
        }
    }

    @Test fun cachedMeteringChangesApplyWithoutQueriesDuringConversion() {
        Fixture().use { f ->
            f.networkAvailable(true)
            f.converter.convertRecords(listOf(packet()))
            assertEquals(listOf("93.184.216.34"), f.queuedLookups())
            val reads = f.networkReads
            repeat(3) { f.converter.convertRecords(listOf(packet())) }
            assertEquals(reads, f.networkReads)
            f.networkMetered(true)
            val meteredReads = f.networkReads
            f.converter.convertRecords(listOf(packet("8.8.4.4")))
            assertEquals(meteredReads, f.networkReads)
            assertTrue(f.queuedLookups().isEmpty())
            f.networkMetered(false)
            f.converter.convertRecords(listOf(packet("8.8.4.4")))
            assertEquals(listOf("8.8.4.4"), f.queuedLookups())
        }
    }

    @Test fun networkLossStopsPendingLookupsWithoutQueryingConnectivity() {
        Fixture().use { f ->
            f.networkAvailable(true)
            f.converter.convertRecords(listOf(packet()))
            assertFalse(f.queuedLookups().isEmpty())
            val reads = f.networkReads
            f.networkAvailable(false)
            f.converter.convertRecords(listOf(packet("8.8.4.4")))
            assertTrue(f.queuedLookups().isEmpty())
            assertEquals(reads, f.networkReads)
        }
    }

    @Test fun vpnDnsInitializedAfterConverterIsUsedByNextBatch() {
        Fixture().use { f ->
            val record = packet("8.8.8.8", allowed = true)
            assertEquals(1, f.converter.convertRecords(listOf(record)).size)
            VpnBuilder.vpnDnsSet = ConcurrentSkipListSet(listOf("8.8.8.8"))
            assertTrue(f.converter.convertRecords(listOf(record)).isEmpty())
        }
    }

    @Test fun cacheIsBoundedAndRetainsFrequentlyReadNamesDuringWorkerUpdates() {
        Fixture(Dispatchers.IO) { "host-$it.example" }.use { f ->
            val hot = "8.8.8.8"
            f.converter.convertRecords(listOf(packet(hot)))
            f.awaitHost(hot)
            repeat(LINES_IN_DNS_QUERY_RAW_RECORDS + 32) { index ->
                val address = "9.1.${index / 256}.${index % 256}"
                val records = f.converter.convertRecords(listOf(packet(address), packet(hot)))
                assertEquals("host-$hot.example", (records.last() as PacketLogEntry).reverseDns)
                f.awaitHost(address)
                assertTrue(f.cacheSize() <= LINES_IN_DNS_QUERY_RAW_RECORDS)
            }
            assertEquals(LINES_IN_DNS_QUERY_RAW_RECORDS, f.cacheSize())
            assertEquals("host-$hot.example", f.cachedHost(hot))
            assertNull(f.cachedHost("9.1.0.0"))
        }
    }

    @Test fun failedLookupsDoNotEvictSuccessfulCachedNames() {
        val calls = AtomicInteger()
        val attempts = CountDownLatch(2)
        Fixture(Dispatchers.IO) { ip ->
            calls.incrementAndGet()
            when (ip) {
                "8.8.4.4" -> {
                    attempts.countDown()
                    throw IOException("Injected lookup failure")
                }
                "8.8.8.8" -> {
                    attempts.countDown()
                    ""
                }
                else -> "host-$ip.example"
            }
        }.use { f ->
            repeat(LINES_IN_DNS_QUERY_RAW_RECORDS) { index ->
                val address = "9.1.${index / 256}.${index % 256}"
                f.converter.convertRecords(listOf(packet(address)))
                f.awaitHost(address)
            }
            f.converter.convertRecords(listOf(packet("8.8.4.4"), packet("8.8.8.8")))
            assertTrue(attempts.await(5, TimeUnit.SECONDS))
            f.converter.onStop()
            runBlocking { withTimeout(5_000) { f.worker().join() } }
            assertEquals(LINES_IN_DNS_QUERY_RAW_RECORDS + 2, calls.get())
            assertEquals(LINES_IN_DNS_QUERY_RAW_RECORDS, f.cacheSize())
            assertNotNull(f.cachedHost("9.1.0.0"))
            assertNull(f.cachedHost("8.8.4.4"))
            assertNull(f.cachedHost("8.8.8.8"))
        }
    }

    @Test fun stoppingIdleWorkerAllowsRestartAndPreservesCache() {
        Fixture(Dispatchers.IO) { "host-$it.example" }.use { f ->
            f.converter.convertRecords(listOf(packet()))
            f.awaitHost("93.184.216.34")
            val old = f.worker()
            f.converter.onStop()
            runBlocking { withTimeout(5_000) { old.join() } }
            assertTrue(old.isCompleted)
            assertTrue(f.queuedLookups().isEmpty())
            val record = f.converter.convertRecords(listOf(packet())).single() as PacketLogEntry
            assertNotSame(old, f.worker())
            assertEquals("host-93.184.216.34.example", record.reverseDns)
            f.converter.convertRecords(listOf(packet("8.8.4.4")))
            f.awaitHost("8.8.4.4")
        }
    }

    @Test fun cancelledLookupCannotPublishLateAnswerOrOverlapReplacement() {
        val entered = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val active = AtomicInteger()
        val maximumActive = AtomicInteger()
        Fixture(Dispatchers.IO) { ip ->
            val count = active.incrementAndGet()
            synchronized(maximumActive) {
                maximumActive.set(maxOf(maximumActive.get(), count))
            }
            try {
                if (ip == "93.184.216.34") {
                    entered.countDown()
                    var finished = false
                    while (!finished) {
                        try {
                            check(release.await(5, TimeUnit.SECONDS))
                            finished = true
                        } catch (_: InterruptedException) {
                            interrupted.countDown()
                        }
                    }
                }
                "host-$ip.example"
            } finally {
                active.decrementAndGet()
            }
        }.use { f ->
            try {
                f.converter.convertRecords(listOf(packet()))
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                val old = f.worker()
                f.converter.onStop()
                assertTrue(interrupted.await(5, TimeUnit.SECONDS))
                f.converter.convertRecords(listOf(packet("8.8.4.4")))
                assertSame(old, f.worker())
                assertFalse(old.isCompleted)
                release.countDown()
                runBlocking { withTimeout(5_000) { old.join() } }
                assertNull(f.cachedHost("93.184.216.34"))
                f.converter.convertRecords(listOf(packet("8.8.4.4")))
                f.awaitHost("8.8.4.4")
                assertNotSame(old, f.worker())
                assertEquals(1, maximumActive.get())
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun failedWorkerCanRestartOnNextConversion() {
        val calls = AtomicInteger()
        Fixture(Dispatchers.IO) {
            if (calls.incrementAndGet() == 1) {
                throw IllegalStateException("Injected worker failure")
            }
            "resolved.example"
        }.use { f ->
            f.converter.convertRecords(listOf(packet()))
            val old = f.worker()
            runBlocking { withTimeout(5_000) { old.join() } }
            f.converter.convertRecords(listOf(packet()))
            f.awaitHost("93.184.216.34")
            assertNotSame(old, f.worker())
            assertEquals("resolved.example", f.cachedHost("93.184.216.34"))
        }
    }

    @Test fun parentCancellationStopsLookupWithoutCachingItsResult() {
        val entered = CountDownLatch(1)
        Fixture(Dispatchers.IO) {
            entered.countDown()
            try {
                CountDownLatch(1).await()
                error("Lookup must be interrupted")
            } catch (_: InterruptedException) {
                "late.example"
            }
        }.use { f ->
            f.converter.convertRecords(listOf(packet()))
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val worker = f.worker()
            f.cancelScope()
            runBlocking { withTimeout(5_000) { worker.join() } }
            assertTrue(worker.isCompleted)
            assertNull(f.cachedHost("93.184.216.34"))
        }
    }
}
