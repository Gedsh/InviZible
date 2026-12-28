package pan.alexander.tordnscrypt.iptables

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.Lazy
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.App
import pan.alexander.tordnscrypt.data.internet_sharing.InternetSharingDataSource
import pan.alexander.tordnscrypt.data.internet_sharing.InternetSharingRepositoryImpl
import pan.alexander.tordnscrypt.domain.internet_sharing.InternetSharingInteractor
import pan.alexander.tordnscrypt.domain.internet_sharing.LocalIpv4Interface
import pan.alexander.tordnscrypt.domain.internet_sharing.LocalNetworkState
import pan.alexander.tordnscrypt.domain.internet_sharing.TetheringState
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import pan.alexander.tordnscrypt.utils.ap.AndroidInternetSharingDataSource
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.FIREWALL_ENABLED
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.FIREWALL_WAS_STARTED
import java.lang.reflect.Proxy

@RunWith(AndroidJUnit4::class)
class IptablesFirewallTetheringTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private class Source : InternetSharingDataSource {
        var interfaces = emptyList<LocalIpv4Interface>()
        var reads = 0
        override fun getLocalNetworkState(): LocalNetworkState {
            reads++
            return LocalNetworkState(tetheredIpv4Interfaces = interfaces)
        }
        override fun getTetheringState(): TetheringState = error("Not needed for DNS reply rules")
        override fun addListener(listener: Runnable) = error("No observation needed")
        override fun removeListener(listener: Runnable) = error("No observation needed")
        override fun setTetherInterfaceNames(names: List<String>?) = error("No metadata changes")
        override fun resetTetherInterfaceNames() = error("No metadata changes")
    }

    private val preferences = Proxy.newProxyInstance(PreferenceRepository::class.java.classLoader,
            arrayOf(PreferenceRepository::class.java)) { _, method, args ->
            when (method.name) {
                "getStringSetPreference" -> hashSetOf<String>()
                "getBoolPreference" -> args[0] == FIREWALL_ENABLED || args[0] == FIREWALL_WAS_STARTED
                "setBoolPreference" -> null
                else -> error(method.name)
            }
        } as PreferenceRepository

    private fun firewall(source: InternetSharingDataSource): IptablesFirewall {
        val interactor = InternetSharingInteractor(InternetSharingRepositoryImpl(source) { false })
        return IptablesFirewall(context, preferences,
            context.getSharedPreferences("tethered-dns-test", 0),
            App.instance.daggerComponent.getPathVars().get(), Lazy { error("No connectivity probe") },
            Lazy { interactor }, Lazy { error("Unexpected app discovery") })
    }

    @Test fun unknownOwnerRepliesAreScopedToConfirmedInterfacesAndEstablishedConnections() {
        val source = Source()
        source.interfaces = listOf(LocalIpv4Interface("ap0", "172.20.5.17", 28),
            LocalIpv4Interface("rndis0", "10.20.7.1", 16))
        val rules = firewall(source).getTetheringRules("iptables", true)
        assertEquals(6, rules.size)
        assertTrue(rules.take(2).all { it.contains("--uid-owner") })
        for (link in source.interfaces) {
            for (protocol in listOf("tcp", "udp")) {
                assertTrue(rules.contains("iptables -A ipro_fwl_output -o ${link.name} -s ${link.address}" +
                    " -d ${link.subnet} -p $protocol --sport 53 -m conntrack --ctstate ESTABLISHED -j RETURN"))
            }
        }
        assertTrue(rules.drop(2).none { it.contains("--uid-owner") || it.contains("eth0") })
        assertEquals(1, source.reads)
        source.interfaces = emptyList()
        assertEquals(2, firewall(source).getTetheringRules("iptables", true).size)
    }

    @Test fun disabledTetheringDoesNotReadInterfacesOrCreateExceptions() {
        val source = Source()
        source.interfaces = listOf(LocalIpv4Interface("ap0", "172.20.5.17", 28))
        assertTrue(firewall(source).getTetheringRules("iptables", false).isEmpty())
        assertEquals(0, source.reads)
    }

    @Test fun scopedReplyRulesPrecedeLanFilteringAndDefaultRejection() {
        val source = Source()
        source.interfaces = listOf(LocalIpv4Interface("ap0", "172.20.5.17", 28))
        val status = ModulesStatus.getInstance()
        val mode = status.mode
        val firewallState = status.firewallState
        try {
            status.mode = OperationMode.ROOT_MODE
            val rules = firewall(source).getFirewallRules(true)
            val reply = rules.indexOfFirst { it.contains("-o ap0 -s 172.20.5.17") }
            val lan = rules.indexOfFirst { it.contains("-j ipro_fwl_lan") }
            val reject = rules.indexOfLast { it.endsWith("-A ipro_fwl_output -j REJECT") }
            assertTrue(reply >= 0 && lan > reply && reject > lan)
        } finally {
            status.mode = mode
            status.setFirewallState(firewallState, preferences)
        }
    }

    @Test fun liveHotspotRulesUseActualAddressAndExcludeEthernetUpstream() {
        val expected = InstrumentationRegistry.getArguments().getString("expectedHotspotAddress")
        assumeNotNull(expected)
        val source = AndroidInternetSharingDataSource(context)
        val links = source.getLocalNetworkState().tetheredIpv4Interfaces
        assertTrue(links.any { it.address == expected })
        val rules = firewall(source).getTetheringRules("iptables", true).drop(2)
        assertTrue(rules.any { it.contains("-s $expected ") })
        InstrumentationRegistry.getArguments().getString("expectedUpstreamInterface")?.let { upstream ->
            assertTrue(links.none { it.name == upstream })
            assertTrue(rules.none { it.contains("-o $upstream ") })
        }
        instrumentation.sendStatus(0, Bundle().apply { putString("tetheredDnsRules", rules.joinToString("\n")) })
    }
}
