package pan.alexander.tordnscrypt.domain.connection_records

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
class ConnectionRecordsParserTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val names = InstalledAppNamesStorage(Dispatchers.Unconfined).apply {
        updateAppUidToNames(listOf(ApplicationData(name = "Test app", uid = 10123)))
    }
    private val parser = ConnectionRecordsParser(context, { names },
        context.getSharedPreferences("routing-parser-test", Context.MODE_PRIVATE))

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
            val output = parser.formatLines(listOf(packet))
            assertTrue(output, output.contains("example.com → 192.0.2.1<i>:</i>443 → $label</font>"))
        }
        val unknownRoute = PacketLogEntry(10123, "10.1.10.1", "192.0.2.1", 443, 6,
            decision = RoutingDecision.ALLOWED)
        assertTrue(parser.formatLines(listOf(unknownRoute)).contains("192.0.2.1<i>:</i>443</font>"))
    }

    @Test fun blockedPacketsOmitRoutesAndLegacyEntriesHaveNoSuffix() {
        val packet = PacketLogEntry(10123, "10.1.10.1", "192.0.2.1", 443, 6,
            direction = RoutingDirection.TOR).apply {
            blocked = true
            decision = RoutingDecision.BLOCKED
        }
        val output = parser.formatLines(listOf(packet))
        assertTrue(output, output.contains("192.0.2.1<i>:</i>443 → blocked</font>"))
        assertFalse(output.contains(" → tor"))
        val legacy = packet.copy(direction = RoutingDirection.UNSPECIFIED, decision = RoutingDecision.UNSPECIFIED)
        assertTrue(parser.formatLines(listOf(legacy)).contains("192.0.2.1<i>:</i>443</font>"))
        val previouslyBlocked = packet.copy(decision = RoutingDecision.ALLOWED).apply { blocked = true }
        assertFalse(parser.formatLines(listOf(previouslyBlocked)).contains(" → tor"))
    }

    @Test fun domainOnlyFailureOmitsResolverAndSuccessfulDnsHasNoSuffix() {
        val dns = DnsLogEntry(mutableListOf("missing.example"), mutableSetOf(), vpnMode = true)
            .apply { blocked = true; decision = RoutingDecision.BLOCKED_OR_FAILED }
        val output = parser.formatLines(listOf(dns))
        assertTrue(output, output.contains("missing.example → blocked/failed</font>"))
        assertFalse(output.contains("dnscrypt"))
        assertTrue(parser.formatLines(listOf(dns.copy(decision = RoutingDecision.ALLOWED))).contains("missing.example</font>"))
    }

    @Test fun domainOnlyEntriesOmitRoutesWithoutRelabellingPacketRoutes() {
        val dns = DnsLogEntry(mutableListOf("site.onion"), mutableSetOf("192.0.2.1"),
            vpnMode = true, decision = RoutingDecision.ALLOWED)
        assertTrue(parser.formatLines(listOf(dns)).contains("site.onion</font>"))
        for (decision in listOf(RoutingDecision.BLOCKED, RoutingDecision.BLOCKED_OR_FAILED)) {
            val blocked = dns.copy(decision = decision).apply { this.blocked = true }
            val label = if (decision == RoutingDecision.BLOCKED) {
                "blocked"
            } else {
                "blocked/failed"
            }
            val output = parser.formatLines(listOf(blocked))
            assertTrue(output, output.contains("site.onion → $label</font>"))
        }
        val packet = PacketLogEntry(10123, "10.1.10.1", "192.0.2.1", 443, 6,
            dnsLogEntry = dns, direction = RoutingDirection.PROXY)
        val output = parser.formatLines(listOf(packet))
        assertTrue(output, output.contains("site.onion → 192.0.2.1<i>:</i>443 → proxy</font>"))
    }
}
