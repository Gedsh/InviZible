package pan.alexander.tordnscrypt.connection_logs

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.domain.connection_records.entities.*
import pan.alexander.tordnscrypt.settings.tor_apps.ApplicationData
import pan.alexander.tordnscrypt.utils.apps.InstalledAppNamesStorage

@RunWith(AndroidJUnit4::class)
class ConnectionLogRoutingTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val names = InstalledAppNamesStorage(Dispatchers.Unconfined, dagger.Lazy { error("Unexpected app discovery") }).apply {
        updateAppUidToNames(listOf(ApplicationData(name = "Test app", uid = 10123)))
    }
    private val mapper = ConnectionLogRowMapper(context, { names },
        context.getSharedPreferences("routing-row-test", Context.MODE_PRIVATE))

    private fun formatRows(entries: List<ConnectionLogEntry>) = mapper
        .map(ConnectionLogRecord.snapshot(entries))
        .joinToString("\n") { row -> row.parts.joinToString("") { it.text + it.separator } }

    @Test fun allRoutesAppendAfterTheExistingAddressAndPort() {
        val labels = mapOf(
            RoutingDirection.DIRECT to "direct",
            RoutingDirection.TOR to "tor",
            RoutingDirection.PROXY to "proxy",
            RoutingDirection.DNSCRYPT to "dnscrypt",
            RoutingDirection.I2P to "i2p"
        )
        for ((route, label) in labels) {
            val packet = PacketLogEntry(10123, "10.1.10.1", "192.0.2.1", 443, 6,
                dnsLogEntry = DnsLogEntry(mutableListOf("example.com"), mutableSetOf("192.0.2.1")),
                direction = route, decision = RoutingDecision.ALLOWED)
            val output = formatRows(listOf(packet))
            assertTrue(output, output.endsWith("example.com → 192.0.2.1:443 → $label"))
        }
        val unknownRoute = PacketLogEntry(10123, "10.1.10.1", "192.0.2.1", 443, 6,
            decision = RoutingDecision.ALLOWED)
        assertTrue(formatRows(listOf(unknownRoute)).endsWith("192.0.2.1:443"))
    }

    @Test fun blockedPacketsOmitRoutesAndLegacyEntriesHaveNoSuffix() {
        val packet = PacketLogEntry(10123, "10.1.10.1", "192.0.2.1", 443, 6,
            direction = RoutingDirection.TOR).apply {
            blocked = true
            decision = RoutingDecision.BLOCKED
        }
        val output = formatRows(listOf(packet))
        assertTrue(output, output.contains("192.0.2.1:443 → blocked"))
        assertFalse(output.contains(" → tor"))
        val legacy = packet.copy(direction = RoutingDirection.UNSPECIFIED, decision = RoutingDecision.UNSPECIFIED)
        assertTrue(formatRows(listOf(legacy)).endsWith("192.0.2.1:443"))
        val previouslyBlocked = packet.copy(decision = RoutingDecision.ALLOWED).apply { blocked = true }
        assertFalse(formatRows(listOf(previouslyBlocked)).contains(" → tor"))
    }

    @Test fun domainOnlyFailureOmitsResolverAndSuccessfulDnsHasNoSuffix() {
        val dns = DnsLogEntry(mutableListOf("missing.example"), mutableSetOf(), vpnMode = true)
            .apply { blocked = true; decision = RoutingDecision.BLOCKED_OR_FAILED }
        val output = formatRows(listOf(dns))
        assertTrue(output, output.contains("missing.example → blocked/failed"))
        assertFalse(output.contains("dnscrypt"))
        assertTrue(formatRows(listOf(dns.copy(decision = RoutingDecision.ALLOWED))).endsWith("missing.example"))
    }

    @Test fun domainOnlyEntriesOmitRoutesWithoutRelabellingPacketRoutes() {
        val dns = DnsLogEntry(mutableListOf("site.onion"), mutableSetOf("192.0.2.1"),
            vpnMode = true, decision = RoutingDecision.ALLOWED)
        assertTrue(formatRows(listOf(dns)).endsWith("site.onion"))
        for (decision in listOf(RoutingDecision.BLOCKED, RoutingDecision.BLOCKED_OR_FAILED)) {
            val blocked = dns.copy(decision = decision).apply { this.blocked = true }
            val label = if (decision == RoutingDecision.BLOCKED) {
                "blocked"
            } else {
                "blocked/failed"
            }
            val output = formatRows(listOf(blocked))
            assertTrue(output, output.contains("site.onion → $label"))
        }
        val packet = PacketLogEntry(10123, "10.1.10.1", "192.0.2.1", 443, 6,
            dnsLogEntry = dns, direction = RoutingDirection.PROXY)
        val output = formatRows(listOf(packet))
        assertTrue(output, output.contains("site.onion → 192.0.2.1:443 → proxy"))
    }
}
