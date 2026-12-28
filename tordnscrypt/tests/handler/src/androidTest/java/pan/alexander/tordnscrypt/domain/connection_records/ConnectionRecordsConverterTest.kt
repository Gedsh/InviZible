package pan.alexander.tordnscrypt.domain.connection_records

import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.Lazy
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CancellationException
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
import pan.alexander.tordnscrypt.domain.connection_records.entities.DnsLogEntry
import pan.alexander.tordnscrypt.domain.connection_records.entities.ConnectionData
import pan.alexander.tordnscrypt.domain.connection_records.entities.PacketRecord
import pan.alexander.tordnscrypt.domain.connection_records.entities.PacketLogEntry
import pan.alexander.tordnscrypt.domain.connection_records.entities.RoutingDirection
import pan.alexander.tordnscrypt.domain.connection_records.entities.RoutingDecision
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
            receiver = ModulesReceiver(null, null, Lazy { checker }, null, null, null, null, null, null, null, null)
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
        private fun cache(): Map<String, Any> = field("ipToHostAddressMap") as Map<String, Any>

        fun cachedHost(ip: String): String? = cache()[ip]?.let { result ->
            result.javaClass.getDeclaredField("host").apply { isAccessible = true }.get(result) as String
        }

        fun expiresAt(ip: String): Long = cache().getValue(ip).let { result ->
            result.javaClass.getDeclaredField("expiresAt").apply { isAccessible = true }.getLong(result)
        }

        fun lookup(ip: String, now: Long): String? = ConnectionRecordsConverter::class.java
            .getDeclaredMethod("getReverseLookup", String::class.java, Long::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(converter, ip, now) as String?

        @Suppress("UNCHECKED_CAST")
        fun pendingLookups(): Set<String> = synchronized(cache()) {
            (field("pendingReverseLookups") as Set<String>).toSet()
        }

        fun stopWorker() {
            converter.onStop()
            runBlocking { withTimeout(5_000) { worker().join() } }
        }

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

    private fun dns(host: String, ip: String = "", cname: String = "", rcode: Int = 0, query: String = host) =
        DnsRecord(1, query, host, cname, "", rcode, ip)

    @Test fun capturedRoutesSurviveConversionAndRemainDistinct() {
        Fixture().use { f ->
            f.networkMetered(true)
            val packets = listOf(RoutingDirection.TOR, RoutingDirection.PROXY, RoutingDirection.DIRECT)
                .map { PacketRecord(1, 10123, "10.1.10.1", "192.0.2.1", 443, 6, true, it, RoutingDecision.ALLOWED) }
            assertEquals(3, packets.toSet().size)
            val records = f.converter.convertRecords(packets).filterIsInstance<PacketLogEntry>()
            assertEquals(packets.map { it.direction }, records.map { it.direction })
            assertTrue(records.all { it.decision == RoutingDecision.ALLOWED })
        }
    }

    @Test fun successfulVpnAndLegacyDnsRecordsRemainDistinct() {
        Fixture().use { f ->
            val records = listOf(true, false).map {
                DnsRecord(1, "printer.local", "printer.local", "", "", 0, "192.168.1.2", it)
            }
            assertEquals(2, records.toSet().size)
            val entries = f.converter.convertRecords(records).filterIsInstance<DnsLogEntry>()
            assertEquals(records.map { it.vpnMode }, entries.map { it.vpnMode })
            assertEquals(listOf(RoutingDecision.ALLOWED, RoutingDecision.UNSPECIFIED),
                entries.map { it.decision })
        }
    }

    @Test fun vpnDnsFailuresHaveAnOutcomeWithoutChangingLegacyDnsRecords() {
        Fixture().use { f ->
            val records = f.converter.convertRecords(listOf(
                DnsRecord(1, "missing.example", "missing.example", "", "", 3, "", true),
                dns("missing.example", rcode = 3)
            )).filterIsInstance<DnsLogEntry>()
            assertEquals(2, records.size)
            assertEquals(RoutingDecision.BLOCKED_OR_FAILED, records[0].decision)
            assertEquals(RoutingDecision.UNSPECIFIED, records[1].decision)
        }
    }

    @Test fun outcomeIsPartOfPacketIdentityAndExplicitBlockSurvivesConversion() {
        Fixture().use { f ->
            f.networkMetered(true)
            val blocked = PacketRecord(1, 10123, "10.1.10.1", "192.0.2.1", 443, 6, false,
                RoutingDirection.UNSPECIFIED, RoutingDecision.BLOCKED)
            assertNotEquals(packet("192.0.2.1"), blocked)
            val entry = f.converter.convertRecords(listOf(blocked)).single() as PacketLogEntry
            assertTrue(entry.blocked)
            assertEquals(RoutingDecision.BLOCKED, entry.decision)
        }
    }

    @Test fun routeMetadataDoesNotRevealAllowedVpnResolverPackets() {
        Fixture().use { f ->
            f.networkMetered(true)
            VpnBuilder.vpnDnsSet = ConcurrentSkipListSet(listOf("9.9.9.9", "2620:fe::fe"))
            for (address in VpnBuilder.vpnDnsSet) {
                for (protocol in listOf(6, 17)) {
                    for (route in RoutingDirection.entries) {
                        val packet = PacketRecord(1, 10123, "10.1.10.1", address, 53, protocol, true, route)
                        assertTrue(f.converter.convertRecords(listOf(packet)).isEmpty())
                        val blocked = PacketRecord(1, 10123, "10.1.10.1", address, 53, protocol, false,
                            route, RoutingDecision.BLOCKED)
                        val entry = f.converter.convertRecords(listOf(blocked)).single() as PacketLogEntry
                        assertEquals(route, entry.direction)
                        assertEquals(RoutingDecision.BLOCKED, entry.decision)
                    }
                }
            }
            val external = PacketRecord(1, 10123, "10.1.10.1", "192.0.2.53", 53, 17, true,
                RoutingDirection.DIRECT)
            assertEquals(RoutingDirection.DIRECT,
                (f.converter.convertRecords(listOf(external)).single() as PacketLogEntry).direction)
        }
    }

    @Test fun separateQueriesSharingCnameKeepTheirOwnChainsAndAddresses() {
        Fixture().use { f ->
            f.networkMetered(true)
            val records = f.converter.convertRecords(listOf(
                dns("alpha.example", cname = "shared.cdn.example"),
                dns("beta.example", cname = "shared.cdn.example"),
                dns("shared.cdn.example", "192.0.2.1", query = "alpha.example"),
                dns("shared.cdn.example", "2001:db8::2", query = "beta.example"),
                packet("192.0.2.1"),
                packet("2001:db8::2")
            ))
            assertEquals(4, records.size)
            val alpha = records[0] as DnsLogEntry
            val beta = records[1] as DnsLogEntry
            assertEquals(listOf("alpha.example", "shared.cdn.example"), alpha.domainsChain)
            assertEquals(listOf("beta.example", "shared.cdn.example"), beta.domainsChain)
            assertEquals(setOf("192.0.2.1"), alpha.ips)
            assertEquals(setOf("2001:db8::2"), beta.ips)
            assertSame(alpha, (records[2] as PacketLogEntry).dnsLogEntry)
            assertSame(beta, (records[3] as PacketLogEntry).dnsLogEntry)
            assertFalse(alpha.visible)
            assertFalse(beta.visible)
        }
    }

    @Test fun missingQueryNamesUseAnswerOwnerWithoutJoiningSharedAliases() {
        Fixture().use { f ->
            val records = f.converter.convertRecords(listOf(
                dns("alpha.example", "192.0.2.1", "shared.cdn.example", query = ""),
                dns("beta.example", "192.0.2.2", "shared.cdn.example", query = ""),
                dns("alpha.example", "192.0.2.3", query = "")
            ))
            assertEquals(2, records.size)
            val alpha = records[0] as DnsLogEntry
            val beta = records[1] as DnsLogEntry
            assertEquals(listOf("alpha.example", "shared.cdn.example"), alpha.domainsChain)
            assertEquals(listOf("beta.example", "shared.cdn.example"), beta.domainsChain)
            assertEquals(setOf("192.0.2.1", "192.0.2.3"), alpha.ips)
            assertEquals(setOf("192.0.2.2"), beta.ips)
        }
    }

    @Test fun answerBeforeAliasesStillBuildsTheOriginalQueryChain() {
        Fixture().use { f ->
            f.networkMetered(true)
            val records = f.converter.convertRecords(listOf(
                dns("final.example", "192.0.2.1", query = "query.example"),
                dns("query.example", cname = "middle.example"),
                dns("middle.example", cname = "final.example", query = "query.example"),
                packet("192.0.2.1")
            ))
            assertEquals(2, records.size)
            val entry = records[0] as DnsLogEntry
            assertEquals(listOf("query.example", "middle.example", "final.example"), entry.domainsChain)
            assertEquals(setOf("192.0.2.1"), entry.ips)
            assertSame(entry, (records[1] as PacketLogEntry).dnsLogEntry)
        }
    }

    @Test fun queryNameFallbackMergesDuplicateAndDualStackAnswersForTcpAndUdp() {
        Fixture().use { f ->
            f.networkMetered(true)
            val records = f.converter.convertRecords(listOf(
                DnsRecord(10, "query.example", "", "edge.example", "", 0, ""),
                DnsRecord(20, "query.example", "edge.example", "", "", 0, "192.0.2.1"),
                DnsRecord(30, "query.example", "edge.example", "", "", 0, "2001:db8::1"),
                DnsRecord(40, "query.example", "edge.example", "", "", 0, "192.0.2.1"),
                PacketRecord(50, 10123, "10.1.10.1", "192.0.2.1", 443, 6, true),
                PacketRecord(60, 10123, "fd00::1", "2001:db8::1", 443, 17, true)
            ))
            assertEquals(3, records.size)
            val entry = records[0] as DnsLogEntry
            assertEquals(listOf("query.example", "edge.example"), entry.domainsChain)
            assertEquals(setOf("192.0.2.1", "2001:db8::1"), entry.ips)
            assertEquals(10L, entry.time)
            assertFalse(entry.blocked)
            assertFalse(entry.visible)
            val tcp = records[1] as PacketLogEntry
            val udp = records[2] as PacketLogEntry
            assertSame(entry, tcp.dnsLogEntry)
            assertSame(entry, udp.dnsLogEntry)
            assertEquals(50L, tcp.time)
            assertEquals(60L, udp.time)
            assertEquals(6, tcp.protocol)
            assertEquals(17, udp.protocol)
        }
    }

    @Test fun distinctQueryAndAnswerNamesRemainInTheCorrelatedChain() {
        Fixture().use { f ->
            f.networkMetered(true)
            val records = f.converter.convertRecords(listOf(
                DnsRecord(10, "query.example", "answer.example", "canonical.example", "", 0, ""),
                dns("canonical.example", "192.0.2.1", query = "query.example"),
                packet("192.0.2.1")
            ))
            assertEquals(2, records.size)
            val entry = records[0] as DnsLogEntry
            assertEquals(listOf("query.example", "answer.example", "canonical.example"), entry.domainsChain)
            assertEquals(setOf("192.0.2.1"), entry.ips)
            assertEquals(10L, entry.time)
            assertFalse(entry.blocked)
            assertSame(entry, (records[1] as PacketLogEntry).dnsLogEntry)
        }
    }

    @Test fun blockedResultSuppressionRequiresTheWholeQueryAndAnswerChain() {
        Fixture().use { f ->
            val records = f.converter.convertRecords(listOf(
                DnsRecord(10, "query.example", "answer.example", "canonical.example", "", 0, "192.0.2.1"),
                DnsRecord(20, "query.example", "answer.example", "canonical.example", "", 3, ""),
                DnsRecord(30, "query.example", "other.example", "canonical.example", "", 3, "")
            ))
            assertEquals(2, records.size)
            val successful = records[0] as DnsLogEntry
            val incomplete = records[1] as DnsLogEntry
            assertFalse(successful.blocked)
            assertTrue(successful.visible)
            assertEquals(10L, successful.time)
            assertEquals(listOf("query.example", "other.example", "canonical.example"), incomplete.domainsChain)
            assertEquals(30L, incomplete.time)
            assertTrue(incomplete.blocked)
            assertTrue(incomplete.visible)
            assertFalse(incomplete.blockedByIpv6)
        }
    }

    @Test fun blockedDnsCannotReplaceSuccessfulPacketAssociation() {
        Fixture().use { f ->
            f.networkMetered(true)
            f.flags[FIREWALL_ENABLED] = true
            val records = f.converter.convertRecords(listOf(
                dns("success.example", "192.0.2.1"),
                dns("failed.example", "192.0.2.1", rcode = 3),
                dns("failed-only.example", "192.0.2.2", rcode = 3),
                packet("192.0.2.1", allowed = false),
                packet("192.0.2.2", allowed = true)
            ))
            assertEquals(5, records.size)
            val successful = records[0] as DnsLogEntry
            val failed = records[1] as DnsLogEntry
            val failedOnly = records[2] as DnsLogEntry
            val deniedPacket = records[3] as PacketLogEntry
            val allowedPacket = records[4] as PacketLogEntry
            assertSame(successful, deniedPacket.dnsLogEntry)
            assertTrue(deniedPacket.blocked)
            assertFalse(successful.visible)
            assertTrue(failed.blocked)
            assertTrue(failed.visible)
            assertTrue(failedOnly.blocked)
            assertTrue(failedOnly.visible)
            assertNull(allowedPacket.dnsLogEntry)
            assertFalse(allowedPacket.blocked)
        }
    }

    @Test fun rejectedDnsNamesCannotCreatePacketAssociations() {
        Fixture().use { f ->
            f.networkMetered(true)
            val records = f.converter.convertRecords(listOf(
                DnsRecord(1, "not a hostname", "also invalid", "", "", 0, "192.0.2.1"),
                dns("valid.example", "192.0.2.2"),
                packet("192.0.2.1"),
                packet("192.0.2.2")
            ))
            assertEquals(3, records.size)
            val entry = records[0] as DnsLogEntry
            assertEquals(listOf("valid.example"), entry.domainsChain)
            assertEquals(setOf("192.0.2.2"), entry.ips)
            assertNull((records[1] as PacketLogEntry).dnsLogEntry)
            assertSame(entry, (records[2] as PacketLogEntry).dnsLogEntry)
        }
    }

    @Test fun emptyBatchClearsPreviousConvertedRecordsAndAssociations() {
        Fixture().use { f ->
            f.networkMetered(true)
            val first = f.converter.convertRecords(listOf(dns("first.example", "192.0.2.1"), packet("192.0.2.1")))
            assertSame(first[0], (first[1] as PacketLogEntry).dnsLogEntry)
            assertTrue(f.converter.convertRecords(emptyList()).isEmpty())
            val next = f.converter.convertRecords(listOf(packet("192.0.2.1")))
            assertEquals(1, next.size)
            assertNull((next.single() as PacketLogEntry).dnsLogEntry)
        }
    }

    @Test fun mergingAliasesAndAddressesPreservesNewestDnsAssociation() {
        Fixture().use { f ->
            f.networkMetered(true)
            val records = f.converter.convertRecords(listOf(
                dns("alpha.example", cname = "shared.example"),
                dns("beta.example", cname = "other.example"),
                dns("shared.example", "192.0.2.1", "other.example", query = "alpha.example"),
                dns("beta.example", cname = "shared.example"),
                dns("other.example", "192.0.2.2", "final.example", query = "alpha.example"),
                dns("other.example", "192.0.2.2", "final.example", query = "beta.example"),
                packet("192.0.2.2"),
                dns("final.example", "192.0.2.3", query = "alpha.example"),
                dns("final.example", "192.0.2.3", query = "beta.example"),
                packet("192.0.2.3")
            ))
            assertEquals(4, records.size)
            val alpha = records[0] as DnsLogEntry
            val beta = records[1] as DnsLogEntry
            assertEquals(listOf("alpha.example", "shared.example", "other.example", "final.example"), alpha.domainsChain)
            assertEquals(listOf("beta.example", "shared.example", "other.example", "final.example"), beta.domainsChain)
            assertEquals(setOf("192.0.2.1", "192.0.2.2", "192.0.2.3"), alpha.ips)
            assertEquals(setOf("192.0.2.2", "192.0.2.3"), beta.ips)
            assertTrue(alpha.visible)
            assertFalse(beta.visible)
            assertSame(beta, (records[2] as PacketLogEntry).dnsLogEntry)
            assertSame(beta, (records[3] as PacketLogEntry).dnsLogEntry)
        }
    }

    @Test fun sharedAddressesKeepDifferentQueriesVisible() {
        Fixture().use { f ->
            f.networkMetered(true)
            val records = f.converter.convertRecords(listOf(
                dns("alpha.example", "192.0.2.1"),
                dns("beta.example", "192.0.2.1"),
                packet("192.0.2.1")
            ))
            assertTrue((records[0] as DnsLogEntry).visible)
            assertFalse((records[1] as DnsLogEntry).visible)
            assertSame(records[1], (records[2] as PacketLogEntry).dnsLogEntry)

        }
    }

    @Test fun blockedDnsSuppressionPreservesChainsAndIpv6Failures() {
        Fixture().use { f ->
            val records = f.converter.convertRecords(listOf(
                dns("recovered.example", rcode = 3),
                dns("recovered.example", "192.0.2.1"),
                dns("success.example", "192.0.2.2"),
                dns("success.example", rcode = 3),
                dns("different.example", cname = "missing.example", rcode = 3),
                dns("ipv6.example", "::"),
                dns("ipv6.example", "192.0.2.3")
            )).map { it as DnsLogEntry }
            assertEquals(6, records.size)
            assertTrue(records[0].blocked)
            assertFalse(records[0].visible)
            assertFalse(records[1].blocked)
            assertEquals(listOf("success.example"), records[2].domainsChain)
            assertFalse(records[2].blocked)
            assertEquals(listOf("different.example", "missing.example"), records[3].domainsChain)
            assertTrue(records[3].blocked)
            assertTrue(records[3].visible)
            assertTrue(records[4].blockedByIpv6)
            assertTrue(records[4].visible)
            assertFalse(records[5].blocked)
        }
    }

    @Test fun packetAssociationsRespectChronologyAndDoNotSurviveConversion() {
        Fixture().use { f ->
            f.networkMetered(true)
            val records = f.converter.convertRecords(listOf(
                packet("192.0.2.1"),
                dns("alpha.example", "192.0.2.1"),
                packet("192.0.2.1"),
                dns("alpha.example", "192.0.2.2", "alias.example")
            ))
            assertNull((records[0] as PacketLogEntry).dnsLogEntry)
            val entry = records[1] as DnsLogEntry
            assertSame(entry, (records[2] as PacketLogEntry).dnsLogEntry)
            assertEquals(listOf("alpha.example", "alias.example"), entry.domainsChain)
            assertEquals(setOf("192.0.2.1", "192.0.2.2"), entry.ips)
            val next = f.converter.convertRecords(listOf(packet("192.0.2.1")))
            assertNull((next.single() as PacketLogEntry).dnsLogEntry)
        }
    }

    @Test fun largeConversionKeepsIndependentDnsAndPacketPairs() {
        Fixture().use { f ->
            f.networkMetered(true)
            val input = ArrayList<ConnectionData>()
            repeat(256) { index -> input.add(dns("host$index.example", "192.0.2.$index")) }
            repeat(256) { index -> input.add(packet("192.0.2.$index")) }
            repeat(5) { f.converter.convertRecords(input) }
            val started = SystemClock.elapsedRealtimeNanos()
            repeat(30) { f.converter.convertRecords(input) }
            android.util.Log.i("ConverterPerformance", "512 records, 30 conversions ns=${SystemClock.elapsedRealtimeNanos() - started}")
            val records = f.converter.convertRecords(input)
            assertEquals(512, records.size)
            repeat(256) { index ->
                val entry = records[index] as DnsLogEntry
                assertEquals(listOf("host$index.example"), entry.domainsChain)
                assertFalse(entry.visible)
                assertSame(entry, (records[256 + index] as PacketLogEntry).dnsLogEntry)
            }
        }
    }

    @Test fun distinctDestinationPortsSurviveDeduplicationAndConversion() {
        Fixture().use { f ->
            f.networkMetered(true)
            for (protocol in listOf(6, 17)) {
                val records = LinkedHashMap<PacketRecord, Long>()
                for ((time, port) in listOf(443, 993, 443).withIndex()) {
                    val record = PacketRecord(time.toLong(), 10123, "10.1.10.1",
                        "93.184.216.34", port, protocol, true)
                    records.remove(record)
                    records[record] = time.toLong()
                }
                val converted = f.converter.convertRecords(records.keys.toList())
                    .map { it as PacketLogEntry }
                assertEquals(listOf(993, 443), converted.map { it.dport })
                assertEquals(listOf(1L, 2L), converted.map { it.time })
                assertTrue(converted.all { it.protocol == protocol })
            }
        }
    }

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

    @Test fun ipv4AndIpv6PointerRecordsWithoutAddressesAreNotMarkedBlocked() {
        Fixture().use { f ->
            for (name in listOf("4.3.2.1.in-addr.arpa", "1." + "0.".repeat(31) + "ip6.arpa")) {
                val record = DnsRecord(1, name, name, "", "", 0, "")
                assertFalse(f.converter.convertRecords(listOf(record)).single().blocked)
                val failed = DnsRecord(1, name, name, "", "", 3, "")
                assertTrue(f.converter.convertRecords(listOf(failed)).single().blocked)
            }
            for (name in listOf("example.com", "notip6.arpa", "notin-addr.arpa")) {
                val record = DnsRecord(1, name, name, "", "", 0, "")
                assertTrue(f.converter.convertRecords(listOf(record)).single().blocked)
            }
        }
    }

    @Test fun rootModeHidesBothIpv4AndIpv6PointerRecords() {
        Fixture().use { f ->
            ModulesStatus.getInstance().mode = OperationMode.ROOT_MODE
            for (name in listOf("4.3.2.1.in-addr.arpa", "1." + "0.".repeat(31) + "ip6.arpa")) {
                val record = DnsRecord(1, name, name, "", "", 0, "")
                assertTrue(f.converter.convertRecords(listOf(record)).isEmpty())
            }
            val ordinary = DnsRecord(1, "example.com", "example.com", "", "", 0, "192.0.2.1")
            assertFalse(f.converter.convertRecords(listOf(ordinary)).single().blocked)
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

    @Test fun negativeResultsShareTheCacheBoundAndSuppressRepeatedFailures() {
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
            f.awaitHost("8.8.4.4")
            f.awaitHost("8.8.8.8")
            repeat(10) { f.converter.convertRecords(listOf(packet("8.8.4.4"), packet("8.8.8.8"))) }
            f.stopWorker()
            assertEquals(LINES_IN_DNS_QUERY_RAW_RECORDS + 2, calls.get())
            assertEquals(LINES_IN_DNS_QUERY_RAW_RECORDS, f.cacheSize())
            assertNull(f.cachedHost("9.1.0.0"))
            assertEquals("", f.cachedHost("8.8.4.4"))
            assertEquals("", f.cachedHost("8.8.8.8"))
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
                f.converter.convertRecords(listOf(packet()))
                f.awaitHost("93.184.216.34")
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun cancelledWorkerCanRestartOnNextConversion() {
        val calls = AtomicInteger()
        Fixture(Dispatchers.IO) {
            if (calls.incrementAndGet() == 1) {
                throw CancellationException("Injected resolver cancellation")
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

    @Test fun cacheLifetimesExpireWithoutBeingExtendedByReads() {
        for (answer in listOf("resolved.example", "")) {
            val before = SystemClock.elapsedRealtime()
            Fixture(Dispatchers.IO) { answer }.use { f ->
                val ip = "8.8.8.8"
                f.converter.convertRecords(listOf(packet(ip)))
                f.awaitHost(ip)
                f.stopWorker()
                val ttl = if (answer.isEmpty()) { 30_000L } else { 900_000L }
                val expiry = f.expiresAt(ip)
                assertTrue(expiry >= before + ttl)
                assertTrue(expiry <= SystemClock.elapsedRealtime() + ttl)
                assertEquals(answer, f.lookup(ip, expiry - 2))
                assertEquals(answer, f.lookup(ip, expiry - 1))
                assertTrue(f.queuedLookups().isEmpty())
                assertNull(f.lookup(ip, expiry))
                assertEquals(listOf(ip), f.queuedLookups())
                assertEquals(setOf(ip), f.pendingLookups())
            }
        }
    }

    @Test fun unexpectedErrorsAndAddressOnlyAnswersAreNegativeCached() {
        val calls = AtomicInteger()
        Fixture(Dispatchers.IO) { ip ->
            calls.incrementAndGet()
            if (ip == "8.8.8.8") {
                throw IllegalStateException("Injected resolver error")
            }
            ip
        }.use { f ->
            for (ip in listOf("8.8.8.8", "8.8.4.4")) {
                f.converter.convertRecords(listOf(packet(ip)))
                f.awaitHost(ip)
                assertEquals("", f.cachedHost(ip))
            }
            repeat(10) {
                val records = f.converter.convertRecords(listOf(packet("8.8.8.8"), packet("8.8.4.4")))
                assertTrue(records.all { (it as PacketLogEntry).reverseDns == null })
            }
            f.stopWorker()
            assertEquals(2, calls.get())
        }
    }

    @Test fun queueOverflowAndStopReleasePendingAddresses() {
        Fixture().use { f ->
            val packets = (0..32).map { packet("9.1.0.$it") }
            f.converter.convertRecords(packets)
            assertEquals(32, f.queuedLookups().size)
            assertEquals(32, f.pendingLookups().size)
            assertFalse(f.pendingLookups().contains("9.1.0.32"))
            f.converter.onStop()
            assertTrue(f.pendingLookups().isEmpty())
            f.converter.convertRecords(listOf(packet("9.1.0.32")))
            assertEquals(listOf("9.1.0.32"), f.queuedLookups())
            assertEquals(setOf("9.1.0.32"), f.pendingLookups())
        }
    }

    @Test fun inFlightAddressStaysDeduplicatedWhenMeteringClearsQueue() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        Fixture(Dispatchers.IO) { ip ->
            calls.incrementAndGet()
            if (ip == "8.8.8.8") {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
            "host-$ip.example"
        }.use { f ->
            try {
                f.converter.convertRecords(listOf(packet("8.8.8.8")))
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                repeat(10) { f.converter.convertRecords(listOf(packet("8.8.8.8"))) }
                assertTrue(f.queuedLookups().isEmpty())
                assertEquals(setOf("8.8.8.8"), f.pendingLookups())
                f.converter.convertRecords(listOf(packet("8.8.4.4")))
                f.networkMetered(true)
                f.converter.convertRecords(emptyList())
                assertTrue(f.queuedLookups().isEmpty())
                assertEquals(setOf("8.8.8.8"), f.pendingLookups())
                f.networkMetered(false)
                f.converter.convertRecords(listOf(packet("8.8.8.8"), packet("8.8.4.4")))
                assertEquals(listOf("8.8.4.4"), f.queuedLookups())
                release.countDown()
                f.awaitHost("8.8.8.8")
                f.awaitHost("8.8.4.4")
                f.stopWorker()
                assertEquals(2, calls.get())
                assertTrue(f.pendingLookups().isEmpty())
            } finally {
                release.countDown()
            }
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
