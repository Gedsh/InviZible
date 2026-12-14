package pan.alexander.tordnscrypt.utils.ap

import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.domain.internet_sharing.HotspotState.*
import pan.alexander.tordnscrypt.domain.internet_sharing.LocalIpv4Interface
import pan.alexander.tordnscrypt.domain.internet_sharing.InternetSharingInteractor
import pan.alexander.tordnscrypt.data.internet_sharing.InternetSharingRepositoryImpl
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class AndroidInternetSharingDataSourceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun active(vararg names: String, key: String = "tetherArray") =
        Intent(AndroidInternetSharingDataSource.ACTION_TETHER_STATE_CHANGED)
            .putStringArrayListExtra(key, ArrayList(names.toList()))

    private fun ap(state: Int, name: String? = null) =
        Intent(AndroidInternetSharingDataSource.ACTION_AP_STATE_CHANGED).putExtra("wifi_state", state)
            .putExtra("android.net.wifi.extra.WIFI_AP_INTERFACE_NAME", name)

    @Test fun modernCallbackIdentifiesUnusualInterfaceWithoutSubnetGuessing() {
        val state = HotspotInterfaces()
        state.confirmedNames = setOf("vendor_hotspot")
        assertEquals(setOf("vendor_hotspot"), state.hotspotNames(setOf("wlan0")))
        assertEquals(ON, state.state(emptySet()))
        state.confirmedNames = emptySet()
        state.read(ap(13, "stale_ap"))
        assertTrue(state.hotspotNames(emptySet()).isEmpty())
        assertEquals(OFF, state.state(emptySet()))
    }

    @Test fun oldAndNewBroadcastKeysAndArrayFormatsAreSupported() {
        val state = HotspotInterfaces()
        state.read(active("wlan0", key = "activeArray"))
        assertEquals(setOf("wlan0"), state.hotspotNames(emptySet()))
        state.read(Intent(AndroidInternetSharingDataSource.ACTION_TETHER_STATE_CHANGED)
            .putExtra("tetherArray", arrayOf("ap1")))
        assertEquals(setOf("ap1"), state.hotspotNames(emptySet()))
    }

    @Test fun ordinaryWifiAndUsbAreNotMistakenForHotspot() {
        val state = HotspotInterfaces()
        assertEquals(UNKNOWN, state.state(setOf("wlan0")))
        assertTrue(state.hotspotNames(setOf("wlan0")).isEmpty())
        state.read(active("wlan0", "rndis0"))
        assertTrue(state.hotspotNames(setOf("wlan0")).isEmpty())
        assertEquals(UNKNOWN, state.state(setOf("wlan0")))
    }

    @Test fun confirmedDownstreamsExcludeUpstreamAndKeepUsbWhenHotspotStops() {
        val state = HotspotInterfaces()
        state.read(active("wlan0", "rndis0"))
        state.read(ap(13, "wlan0"))
        assertEquals(setOf("wlan0", "rndis0"), state.tetheredNames(emptySet()))
        assertFalse(state.tetheredNames(emptySet()).contains("eth0"))
        state.read(ap(11))
        assertEquals(setOf("rndis0"), state.tetheredNames(emptySet()))
        state.read(active())
        assertTrue(state.tetheredNames(emptySet()).isEmpty())
    }

    @Test fun publicTetheredNamesOverrideStaleLegacyNamesAndClearOnReset() {
        val state = HotspotInterfaces()
        state.read(active("eth0", "rndis0"))
        state.confirmedNames = setOf("vendor_ap")
        state.confirmedTetheredNames = setOf("vendor_ap", "usb9", "eth9")
        assertEquals(setOf("vendor_ap", "usb9", "eth9"), state.tetheredNames(emptySet()))
        state.confirmedNames = emptySet()
        state.confirmedTetheredNames = emptySet()
        assertTrue(state.tetheredNames(emptySet()).isEmpty())
        state.clear()
        assertTrue(state.tetheredNames(emptySet()).isEmpty())
    }

    @Test fun explicitApInterfaceSupportsWifiAndHotspotTogether() {
        val state = HotspotInterfaces()
        state.read(ap(13, "vendor_ap"))
        assertEquals(setOf("vendor_ap"), state.hotspotNames(setOf("wlan0")))
        assertEquals(ON, state.state(setOf("wlan0")))
    }

    @Test fun stopAndRestartCannotRetainPreviousInterface() {
        val state = HotspotInterfaces()
        state.read(ap(13, "ap0"))
        state.read(active())
        assertTrue(state.hotspotNames(emptySet()).isEmpty())
        assertEquals(OFF, state.state(emptySet()))
        state.read(active("ap1"))
        assertEquals(setOf("ap1"), state.hotspotNames(emptySet()))
        state.read(ap(11))
        state.read(ap(13))
        assertTrue(state.hotspotNames(emptySet()).isEmpty())
    }

    @Test fun localOnlyHotspotIsNotClearedByEmptyTetheredList() {
        val state = HotspotInterfaces()
        state.read(ap(13, "ap0"))
        state.read(active().putStringArrayListExtra("android.net.extra.ACTIVE_LOCAL_ONLY",
            arrayListOf("ap0")))
        assertEquals(setOf("ap0"), state.hotspotNames(emptySet()))
        assertEquals(ON, state.state(emptySet()))
    }

    @Test fun modernTetheredCallbackPreservesLocalOnlyHotspot() {
        val state = HotspotInterfaces()
        state.confirmedNames = emptySet()
        state.read(ap(13, "vendor_ap"))
        state.read(active().putStringArrayListExtra("android.net.extra.ACTIVE_LOCAL_ONLY",
            arrayListOf("vendor_ap")))
        assertEquals(setOf("vendor_ap"), state.hotspotNames(setOf("wlan0")))
        assertEquals(ON, state.state(setOf("wlan0")))
        state.confirmedNames = setOf("ap1")
        assertEquals(setOf("vendor_ap", "ap1"), state.hotspotNames(setOf("wlan0")))
        state.read(active())
        assertEquals(setOf("ap1"), state.hotspotNames(setOf("wlan0")))
        state.confirmedNames = emptySet()
        assertEquals(OFF, state.state(setOf("wlan0")))
    }

    @Test fun modernCallbackAndLocalOnlyBroadcastOrderDoNotMatter() {
        val state = HotspotInterfaces()
        state.read(active().putExtra("android.net.extra.ACTIVE_LOCAL_ONLY", arrayOf("ap0", "rndis0")))
        state.confirmedNames = emptySet()
        assertEquals(setOf("ap0"), state.hotspotNames(setOf("wlan0")))
        assertEquals(ON, state.state(setOf("wlan0")))
        state.read(ap(11))
        assertTrue(state.hotspotNames(emptySet()).isEmpty())
        assertEquals(OFF, state.state(emptySet()))
        state.read(active().putExtra("android.net.extra.ACTIVE_LOCAL_ONLY", arrayOf("ap1")))
        assertEquals(setOf("ap1"), state.hotspotNames(emptySet()))
        state.clear()
        state.confirmedNames = emptySet()
        assertTrue(state.hotspotNames(emptySet()).isEmpty())
    }

    @Test fun subnetUsesActualPrefixRatherThanAssuming24() {
        assertEquals("172.20.5.16/28", LocalIpv4Interface("ap0", "172.20.5.17", 28).subnet)
        assertEquals("10.20.0.0/16", LocalIpv4Interface("ap0", "10.20.7.1", 16).subnet)
        assertEquals("192.168.2.1/32", LocalIpv4Interface("ap0", "192.168.2.1", 32).subnet)
        assertEquals("0.0.0.0/0", LocalIpv4Interface("ap0", "192.168.2.1", 0).subnet)
    }

    private fun field(repository: AndroidInternetSharingDataSource, name: String): Any? =
        AndroidInternetSharingDataSource::class.java.getDeclaredField(name).apply { isAccessible = true }
            .get(repository)

    @Test fun observersShareRegistrationsAndLastRemovalReleasesCallbacks() {
        val repository = AndroidInternetSharingDataSource(context)
        val ready = CountDownLatch(1)
        val first = Runnable {
            if (android.os.Build.VERSION.SDK_INT < 36
                || (field(repository, "tethering") as HotspotInterfaces).confirmedNames != null) {
                ready.countDown()
            }
        }
        val second = Runnable {}
        try {
            instrumentation.runOnMainSync { repository.addListener(first) }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            if (android.os.Build.VERSION.SDK_INT >= 36) {
                assertNotNull("Public tethering callback was not registered",
                    field(repository, "tetheringObservation"))
            }
            InstrumentationRegistry.getArguments().getString("expectedHotspotAddress")?.let { address ->
                val state = repository.getLocalNetworkState()
                assertEquals(ON, state.hotspotState)
                assertEquals("Hotspot discovery differs from the device address", address, state.hotspot?.address)
                assertTrue(state.tetheredIpv4Interfaces.any { it.address == address })
                assertEquals("Hotspot must take priority over Wi-Fi", address,
                    InternetSharingInteractor(InternetSharingRepositoryImpl(repository) { false }).getSharingAddress())
            }
            InstrumentationRegistry.getArguments().getString("expectedEthernetAddress")?.let { address ->
                assertEquals("Observed Ethernet discovery differs from the device address", address,
                    repository.getLocalNetworkState().ethernet?.address)
            }
            InstrumentationRegistry.getArguments().getString("expectedSharingAddress")?.let { address ->
                assertEquals(address,
                    InternetSharingInteractor(InternetSharingRepositoryImpl(repository) { false }).getSharingAddress())
            }
            val callback = field(repository, "networkCallback")
            assertNotNull(callback)
            instrumentation.runOnMainSync {
                repository.addListener(second)
                assertSame(callback, field(repository, "networkCallback"))
                repository.removeListener(first)
                assertSame(callback, field(repository, "networkCallback"))
                repository.removeListener(second)
            }
            assertNull(field(repository, "receiver"))
            assertNull(field(repository, "networkCallback"))
            assertNull(field(repository, "tetheringObservation"))
            assertNull(field(repository, "session"))
            val parcel = android.os.Parcel.obtain()
            try {
                parcel.writeInt(123)
                parcel.writeInt(0) // Private-DNS bypass flag on releases that parcel it.
                parcel.setDataPosition(0)
                val network = Network.CREATOR.createFromParcel(parcel)
                (callback as ConnectivityManager.NetworkCallback).onLinkPropertiesChanged(network, LinkProperties())
                callback.onCapabilitiesChanged(network,
                    networkCapabilities(android.net.NetworkCapabilities.TRANSPORT_ETHERNET))
                if (android.os.Build.VERSION.SDK_INT >= 35) {
                    callback.onCapabilitiesChanged(network, networkCapabilities(local = true))
                }
            } finally {
                parcel.recycle()
            }
            assertTrue((field(repository, "links") as LocalNetworkLinks).isEmpty())
            assertTrue((field(repository, "listeners") as Set<*>).isEmpty())
        } finally {
            instrumentation.runOnMainSync {
                repository.removeListener(first)
                repository.removeListener(second)
            }
        }
    }

    @Test fun discoveredAddressesBelongToReportedPhysicalInterfaces() {
        val repository = AndroidInternetSharingDataSource(context)
        val state = repository.getLocalNetworkState()
        InstrumentationRegistry.getArguments().getString("expectedWifiAddress")?.let {
            assertEquals("Wi-Fi discovery differs from the device address", it, state.wifi?.address)
        }
        InstrumentationRegistry.getArguments().getString("expectedEthernetAddress")?.let {
            assertEquals("Ethernet discovery differs from the device address", it, state.ethernet?.address)
        }
        InstrumentationRegistry.getArguments().getString("expectedSharingAddress")?.let {
            assertEquals(it,
                InternetSharingInteractor(InternetSharingRepositoryImpl(repository) { false }).getSharingAddress())
        }
        for (entry in listOfNotNull(state.hotspot, state.wifi, state.ethernet) + state.tetheredIpv4Interfaces) {
            val network = NetworkInterface.getByName(entry.name)
            assertNotNull(network)
            assertFalse(network.isPointToPoint)
            assertTrue(network.isUp)
            assertTrue(network.interfaceAddresses.any {
                it.address is Inet4Address && it.address.hostAddress == entry.address
                        && it.networkPrefixLength.toInt() == entry.prefixLength
            })
        }
    }

    @Test fun translatedSummariesAcceptAddressAndPortWithoutChangingWording() {
        for (tag in context.assets.locales) {
            val config = android.content.res.Configuration(context.resources.configuration)
            config.setLocale(Locale.forLanguageTag(tag))
            val resources = context.createConfigurationContext(config).resources
            val summary = resources.getString(R.string.vpn_tor_tether_summ, "172.20.5.1", "8118")
            assertTrue("Missing address in $tag", summary.contains("172.20.5.1"))
            assertTrue("Missing port in $tag", summary.contains("8118"))
            assertFalse("Unexpanded format in $tag", summary.contains("%s"))
        }
    }
}
