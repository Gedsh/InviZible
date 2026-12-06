package pan.alexander.tordnscrypt.settings.tor_ips

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.domain.tor_ips.SiteInput
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.*

@RunWith(AndroidJUnit4::class)
class TorIpsInteractorTest {
    @Test fun validInputsNormalizeAndMalformedInputsAreRejected() {
        assertEquals("https://example.com", SiteInput.normalize(" HTTPS://EXAMPLE.COM/path "))
        assertEquals("https://xn--bcher-kva.de", SiteInput.normalize("bücher.de"))
        assertEquals("https://example.com", SiteInput.normalize("https://example.com:443/path"))
        for (value in listOf("192.0.2.1", "2001:db8::1")) assertEquals(value, SiteInput.normalize(value))
        for (value in listOf("", "hello world", "999.2.3.4", "1.2.3", "2001:db8::xx", "-bad.example",
            "bad_.example", "a..example", "example.com..", "https://", "https://example.com:65536",
            "ftp://example.com", "https://user@example.com")) {
            assertNull("Invalid input: $value", SiteInput.normalize(value))
        }
    }

    @Test fun unresolvedNewHostDoesNotPreventIndependentSaves() {
        val p = SiteTestPreferences()
        val sites = p.interactor()
        sites.addDomainToPreferences("https://empty.example", "clearnetHosts")
        sites.addIpToPreferences("198.51.100.1", "clearnetIPs")
        assertTrue(sites.saveRoutingAddresses("clearnetHosts", "clearnetIPs", true))
        assertEquals(setOf("198.51.100.1"), p.sets[IPS_FOR_CLEARNET])
    }

    @Test fun successfulAddressesSurviveEmptyRefreshAndProcessRecreation() {
        val p = SiteTestPreferences()
        val sites = p.interactor()
        sites.addDomainToPreferences("https://example.com", "clearnetHosts")
        sites.saveResolvedAddresses("clearnetHosts", "https://example.com", setOf("192.0.2.1", "2001:db8::1"))
        sites.saveResolvedAddresses("clearnetHosts", "https://example.com", emptySet())
        val reopened = p.interactor()
        val entry = reopened.getDomainIpsFromPreferences("clearnetHosts", "clearnetIPs", "").single() as DomainEntity
        assertEquals(setOf("192.0.2.1", "2001:db8::1"), entry.ips)
        assertTrue(reopened.saveRoutingAddresses("clearnetHosts", "clearnetIPs", true))
        assertEquals(entry.ips, p.sets[IPS_FOR_CLEARNET])
    }

    @Test fun legacyRulesSurviveUntilOriginalHostnamesAreResolved() {
        val p = SiteTestPreferences()
        p.sets["clearnetHosts"] = setOf("https://old.example", "https://other.example")
        p.sets[IPS_FOR_CLEARNET] = setOf("192.0.2.10", "192.0.2.11")
        val sites = p.interactor()
        sites.addDomainToPreferences("https://new.example", "clearnetHosts")
        sites.saveResolvedAddresses("clearnetHosts", "https://old.example", setOf("192.0.2.1"))
        sites.saveRoutingAddresses("clearnetHosts", "clearnetIPs", true)
        assertEquals(setOf("192.0.2.10", "192.0.2.11", "192.0.2.1"), p.sets[IPS_FOR_CLEARNET])
        sites.saveResolvedAddresses("clearnetHosts", "https://other.example", setOf("192.0.2.2"))
        sites.saveRoutingAddresses("clearnetHosts", "clearnetIPs", true)
        assertEquals(setOf("192.0.2.1", "192.0.2.2"), p.sets[IPS_FOR_CLEARNET])
    }

    @Test fun sharedAddressesRemainUntilLastContributorIsDisabledOrDeleted() {
        val p = SiteTestPreferences()
        val sites = p.interactor()
        for (host in listOf("https://a.example", "https://b.example")) {
            sites.addDomainToPreferences(host, "clearnetHosts")
            sites.saveResolvedAddresses("clearnetHosts", host, setOf("192.0.2.1"))
        }
        sites.deleteDomainIpFromPreferences(DomainEntity("https://a.example", emptySet(), true), "clearnetHosts", "clearnetIPs")
        sites.saveRoutingAddresses("clearnetHosts", "clearnetIPs", true)
        assertEquals(setOf("192.0.2.1"), p.sets[IPS_FOR_CLEARNET])
        sites.saveDomainActiveInPreferences("https://b.example", false, "clearnetHosts")
        sites.saveRoutingAddresses("clearnetHosts", "clearnetIPs", true)
        assertTrue(p.sets[IPS_FOR_CLEARNET]!!.isEmpty())
    }

    @Test fun listsStayIndependentAndTetheringRemainsIpv4Only() {
        val p = SiteTestPreferences()
        val sites = p.interactor()
        for ((hosts, key) in listOf("unlockHosts" to IPS_TO_UNLOCK, "clearnetHosts" to IPS_FOR_CLEARNET,
            "unlockHostsTether" to IPS_TO_UNLOCK_TETHER, "clearnetHostsTether" to IPS_FOR_CLEARNET_TETHER)) {
            sites.addDomainToPreferences("https://example.com", hosts)
            sites.saveResolvedAddresses(hosts, "https://example.com", setOf("192.0.2.1", "2001:db8::1"))
            sites.saveRoutingAddresses(hosts, hosts.replace("Hosts", "IPs"), !hosts.endsWith("Tether"))
            assertEquals(if (hosts.endsWith("Tether")) setOf("192.0.2.1") else setOf("192.0.2.1", "2001:db8::1"), p.sets[key])
        }
    }

    @Test fun lateResultsCannotRestoreDeletedHostname() {
        val p = SiteTestPreferences()
        val sites = p.interactor()
        sites.addDomainToPreferences("https://example.com", "clearnetHosts")
        sites.deleteDomainIpFromPreferences(DomainEntity("https://example.com", emptySet(), true), "clearnetHosts", "clearnetIPs")
        sites.saveResolvedAddresses("clearnetHosts", "https://example.com", setOf("192.0.2.1"))
        sites.saveRoutingAddresses("clearnetHosts", "clearnetIPs", true)
        assertTrue(p.sets[IPS_FOR_CLEARNET].orEmpty().isEmpty())
        assertTrue(sites.getDomainIpsFromPreferences("clearnetHosts", "clearnetIPs", "").isEmpty())
    }
}
