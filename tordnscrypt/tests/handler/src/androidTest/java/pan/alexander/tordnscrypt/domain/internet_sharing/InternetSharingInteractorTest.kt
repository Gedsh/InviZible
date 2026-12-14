package pan.alexander.tordnscrypt.domain.internet_sharing

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.data.internet_sharing.HotspotControlDataSource
import pan.alexander.tordnscrypt.data.internet_sharing.InternetSharingDataSource
import pan.alexander.tordnscrypt.data.internet_sharing.InternetSharingRepositoryImpl

@RunWith(AndroidJUnit4::class)
class InternetSharingInteractorTest {
    private class Source : InternetSharingDataSource {
        var local = LocalNetworkState()
        var routing = TetheringState(null, false, false, "192.168.43.0/24", "192.168.42.0/24",
            "tun0", "wlan0", "rndis0", "eth0")
        var localReads = 0
        var routingReads = 0
        var names: List<String>? = null
        val listeners = linkedSetOf<Runnable>()
        override fun getLocalNetworkState(): LocalNetworkState {
            localReads++
            return local
        }
        override fun getTetheringState(): TetheringState {
            routingReads++
            return routing
        }
        override fun addListener(listener: Runnable) { listeners.add(listener) }
        override fun removeListener(listener: Runnable) { listeners.remove(listener) }
        override fun setTetherInterfaceNames(names: List<String>?) { this.names = names }
        override fun resetTetherInterfaceNames() { names = null }
    }

    private class Control : HotspotControlDataSource {
        var accepted = false
        var requests = 0
        override fun toggleHotspot(): Boolean {
            requests++
            return accepted
        }
    }

    @Test fun sharingPrefersHotspotThenWifiThenEthernetWithoutGuessingAnAddress() {
        val source = Source()
        val interactor = InternetSharingInteractor(InternetSharingRepositoryImpl(source, Control()))
        val wifi = LocalIpv4Interface("wlan0", "192.168.1.15", 24)
        val hotspot = LocalIpv4Interface("ap0", "172.20.5.1", 28)
        val ethernet = LocalIpv4Interface("eth0", "192.168.0.2", 24)
        source.local = LocalNetworkState(HotspotState.ON, hotspot, wifi, ethernet)
        assertEquals(hotspot.address, interactor.getSharingAddress())
        source.local = LocalNetworkState(HotspotState.ON, wifi = wifi, ethernet = ethernet)
        assertEquals(wifi.address, interactor.getSharingAddress())
        assertEquals("An active hotspot can still lack an IPv4 address", HotspotState.ON,
            interactor.getHotspotState())
        source.local = LocalNetworkState(HotspotState.OFF, ethernet = ethernet)
        assertEquals(ethernet.address, interactor.getSharingAddress())
        source.local = LocalNetworkState(HotspotState.OFF)
        assertNull(interactor.getSharingAddress())
        assertEquals(0, source.routingReads)
    }

    @Test fun observersRetainTheirIdentityAndDoNotStartExtraReads() {
        val source = Source()
        val interactor = InternetSharingInteractor(InternetSharingRepositoryImpl(source, Control()))
        var calls = 0
        val listener = Runnable { calls++ }
        interactor.addListener(listener)
        interactor.addListener(listener)
        assertEquals(setOf(listener), source.listeners)
        source.listeners.forEach(Runnable::run)
        assertEquals(1, calls)
        interactor.removeListener(listener)
        assertTrue(source.listeners.isEmpty())
        assertEquals(0, source.localReads)
        assertEquals(0, source.routingReads)
    }

    @Test fun tetheredInterfacesComeFromConfirmedDiscoveryWithoutUsingWifiOrEthernetFallbacks() {
        val source = Source()
        val interactor = InternetSharingInteractor(InternetSharingRepositoryImpl(source, Control()))
        source.local = LocalNetworkState(ethernet = LocalIpv4Interface("eth0", "192.168.0.2", 24))
        assertTrue(interactor.getTetheredIpv4Interfaces().isEmpty())
        val usb = LocalIpv4Interface("rndis0", "172.20.42.1", 28)
        source.local = source.local.copy(tetheredIpv4Interfaces = listOf(usb))
        assertEquals(listOf(usb), interactor.getTetheredIpv4Interfaces())
        source.local = LocalNetworkState()
        assertTrue(interactor.getTetheredIpv4Interfaces().isEmpty())
    }

    @Test fun routingSnapshotsAndUsbResetRemainIndependentOfUiAddressSelection() {
        val source = Source()
        val interactor = InternetSharingInteractor(InternetSharingRepositoryImpl(source, Control()))
        source.routing = source.routing.copy(usbTetherOn = true,
            usbModemInterfaceName = "rndis9", usbModemAddressesRange = "172.20.42.0/24")
        interactor.setTetherInterfaceNames(listOf("rndis9"))
        assertEquals(listOf("rndis9"), source.names)
        val previous = interactor.getTetheringState()
        source.routing = source.routing.copy(usbTetherOn = false)
        assertFalse(interactor.getTetheringState().usbTetherOn)
        assertTrue(previous.usbTetherOn)
        assertEquals("172.20.42.0/24", previous.usbModemAddressesRange)
        interactor.setTetherInterfaceNames(emptyList())
        assertEquals(emptyList<String>(), source.names)
        interactor.resetTetherInterfaceNames()
        assertNull(source.names)
        assertEquals(0, source.localReads)
    }

    @Test fun hotspotControlReturnsAcceptanceWithoutPretendingStateChanged() {
        val source = Source()
        val control = Control()
        val interactor = InternetSharingInteractor(InternetSharingRepositoryImpl(source, control))
        assertFalse(interactor.toggleHotspot())
        control.accepted = true
        assertTrue(interactor.toggleHotspot())
        assertEquals(2, control.requests)
        assertEquals(HotspotState.UNKNOWN, interactor.getHotspotState())
    }
}
