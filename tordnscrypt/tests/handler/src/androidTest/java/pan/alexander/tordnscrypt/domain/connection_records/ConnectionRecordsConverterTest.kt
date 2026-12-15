package pan.alexander.tordnscrypt.domain.connection_records

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.Lazy
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.App
import pan.alexander.tordnscrypt.domain.connection_checker.ConnectionCheckerInteractor
import pan.alexander.tordnscrypt.domain.connection_records.entities.DnsRecord
import pan.alexander.tordnscrypt.domain.connection_records.entities.PacketRecord
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsInteractor
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.modules.ModulesReceiver
import pan.alexander.tordnscrypt.utils.TestCoroutineClock
import pan.alexander.tordnscrypt.utils.connectivitycheck.ConnectivityCheckManager
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.utils.executors.CoroutineExecutor
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.DNSCRYPT_BLOCK_IPv6
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.FIREWALL_ENABLED
import pan.alexander.tordnscrypt.vpn.service.VpnBuilder
import java.lang.reflect.Proxy
import java.util.concurrent.BlockingQueue
import java.util.concurrent.ConcurrentSkipListSet

@RunWith(AndroidJUnit4::class)
class ConnectionRecordsConverterTest {
    private class Fixture : AutoCloseable {
        private val target = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = target.getSharedPreferences("converter-runtime-test", Context.MODE_PRIVATE)
        private val status = ModulesStatus.getInstance()
        private val savedMode = status.mode
        private val savedDns = VpnBuilder.vpnDnsSet
        private val savedMetered = status.isNetworkMetered
        private val scope = CoroutineScope(SupervisorJob() + TestCoroutineClock())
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
        private val dns = Proxy.newProxyInstance(DnsInteractor::class.java.classLoader,
            arrayOf(DnsInteractor::class.java)) { _, method, _ ->
            error("No DNS work should run in the paused worker: ${method.name}")
        } as DnsInteractor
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

        override fun close() {
            converter.onStop()
            scope.cancel()
            status.mode = savedMode
            VpnBuilder.vpnDnsSet = savedDns
            status.isNetworkMetered = savedMetered
            assertTrue(preferences.edit().clear().commit())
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
}
