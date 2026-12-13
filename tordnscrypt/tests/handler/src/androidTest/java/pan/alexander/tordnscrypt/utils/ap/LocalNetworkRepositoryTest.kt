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
import pan.alexander.tordnscrypt.utils.enums.AccessPointState.*
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class LocalNetworkRepositoryTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun active(vararg names: String, key: String = "tetherArray") =
        Intent(LocalNetworkRepository.ACTION_TETHER_STATE_CHANGED)
            .putStringArrayListExtra(key, ArrayList(names.toList()))

    private fun ap(state: Int, name: String? = null) =
        Intent(LocalNetworkRepository.ACTION_AP_STATE_CHANGED).putExtra("wifi_state", state)
            .putExtra("android.net.wifi.extra.WIFI_AP_INTERFACE_NAME", name)

    @Test fun modernCallbackIdentifiesUnusualInterfaceWithoutSubnetGuessing() {
        val state = HotspotInterfaces()
        state.confirmedNames = setOf("vendor_hotspot")
        assertEquals(setOf("vendor_hotspot"), state.hotspotNames(setOf("wlan0")))
        assertEquals(STATE_ON, state.state(emptySet()))
        state.confirmedNames = emptySet()
        state.read(ap(13, "stale_ap"))
        assertTrue(state.hotspotNames(emptySet()).isEmpty())
        assertEquals(STATE_OFF, state.state(emptySet()))
    }

    @Test fun oldAndNewBroadcastKeysAndArrayFormatsAreSupported() {
        val state = HotspotInterfaces()
        state.read(active("wlan0", key = "activeArray"))
        assertEquals(setOf("wlan0"), state.hotspotNames(emptySet()))
        state.read(Intent(LocalNetworkRepository.ACTION_TETHER_STATE_CHANGED)
            .putExtra("tetherArray", arrayOf("ap1")))
        assertEquals(setOf("ap1"), state.hotspotNames(emptySet()))
    }

    @Test fun ordinaryWifiAndUsbAreNotMistakenForHotspot() {
        val state = HotspotInterfaces()
        assertEquals(STATE_UNKNOWN, state.state(setOf("wlan0")))
        assertTrue(state.hotspotNames(setOf("wlan0")).isEmpty())
        state.read(active("wlan0", "rndis0"))
        assertTrue(state.hotspotNames(setOf("wlan0")).isEmpty())
        assertEquals(STATE_UNKNOWN, state.state(setOf("wlan0")))
    }

    @Test fun explicitApInterfaceSupportsWifiAndHotspotTogether() {
        val state = HotspotInterfaces()
        state.read(ap(13, "vendor_ap"))
        assertEquals(setOf("vendor_ap"), state.hotspotNames(setOf("wlan0")))
        assertEquals(STATE_ON, state.state(setOf("wlan0")))
    }

    @Test fun stopAndRestartCannotRetainPreviousInterface() {
        val state = HotspotInterfaces()
        state.read(ap(13, "ap0"))
        state.read(active())
        assertTrue(state.hotspotNames(emptySet()).isEmpty())
        assertEquals(STATE_OFF, state.state(emptySet()))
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
        assertEquals(STATE_ON, state.state(emptySet()))
    }

    @Test fun modernTetheredCallbackPreservesLocalOnlyHotspot() {
        val state = HotspotInterfaces()
        state.confirmedNames = emptySet()
        state.read(ap(13, "vendor_ap"))
        state.read(active().putStringArrayListExtra("android.net.extra.ACTIVE_LOCAL_ONLY",
            arrayListOf("vendor_ap")))
        assertEquals(setOf("vendor_ap"), state.hotspotNames(setOf("wlan0")))
        assertEquals(STATE_ON, state.state(setOf("wlan0")))
        state.confirmedNames = setOf("ap1")
        assertEquals(setOf("vendor_ap", "ap1"), state.hotspotNames(setOf("wlan0")))
        state.read(active())
        assertEquals(setOf("ap1"), state.hotspotNames(setOf("wlan0")))
        state.confirmedNames = emptySet()
        assertEquals(STATE_OFF, state.state(setOf("wlan0")))
    }

    @Test fun modernCallbackAndLocalOnlyBroadcastOrderDoNotMatter() {
        val state = HotspotInterfaces()
        state.read(active().putExtra("android.net.extra.ACTIVE_LOCAL_ONLY", arrayOf("ap0", "rndis0")))
        state.confirmedNames = emptySet()
        assertEquals(setOf("ap0"), state.hotspotNames(setOf("wlan0")))
        assertEquals(STATE_ON, state.state(setOf("wlan0")))
        state.read(ap(11))
        assertTrue(state.hotspotNames(emptySet()).isEmpty())
        assertEquals(STATE_OFF, state.state(emptySet()))
        state.read(active().putExtra("android.net.extra.ACTIVE_LOCAL_ONLY", arrayOf("ap1")))
        assertEquals(setOf("ap1"), state.hotspotNames(emptySet()))
        state.clear()
        state.confirmedNames = emptySet()
        assertTrue(state.hotspotNames(emptySet()).isEmpty())
    }

    @Test fun addressPriorityAndUnknownAddressRemainSeparateFromUiFallback() {
        val wifi = LocalIpv4Interface("wlan0", "192.168.1.15", 24)
        val hotspot = LocalIpv4Interface("ap0", "172.20.5.1", 28)
        assertEquals("172.20.5.1", LocalNetworkState(STATE_ON, hotspot, wifi).sharingAddress)
        assertEquals("192.168.1.15", LocalNetworkState(wifi = wifi).sharingAddress)
        assertNull(LocalNetworkState().sharingAddress)
        assertNull(LocalNetworkState(STATE_ON).hotspot)
    }

    @Test fun subnetUsesActualPrefixRatherThanAssuming24() {
        assertEquals("172.20.5.16/28", LocalIpv4Interface("ap0", "172.20.5.17", 28).subnet)
        assertEquals("10.20.0.0/16", LocalIpv4Interface("ap0", "10.20.7.1", 16).subnet)
        assertEquals("192.168.2.1/32", LocalIpv4Interface("ap0", "192.168.2.1", 32).subnet)
        assertEquals("0.0.0.0/0", LocalIpv4Interface("ap0", "192.168.2.1", 0).subnet)
    }

    private fun field(repository: LocalNetworkRepository, name: String): Any? =
        LocalNetworkRepository::class.java.getDeclaredField(name).apply { isAccessible = true }
            .get(repository)

    @Test fun observersShareRegistrationsAndLastRemovalReleasesCallbacks() {
        val repository = LocalNetworkRepository(context)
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
                val state = repository.getState()
                assertEquals(STATE_ON, state.hotspotState)
                assertEquals("Hotspot discovery differs from the device address", address, state.hotspot?.address)
                assertEquals("Hotspot must take priority over Wi-Fi", address, state.sharingAddress)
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
            } finally {
                parcel.recycle()
            }
            assertTrue((field(repository, "wifiLinks") as Map<*, *>).isEmpty())
            assertTrue((field(repository, "listeners") as Set<*>).isEmpty())
        } finally {
            instrumentation.runOnMainSync {
                repository.removeListener(first)
                repository.removeListener(second)
            }
        }
    }

    @Test fun discoveredAddressesBelongToReportedPhysicalInterfaces() {
        val state = LocalNetworkRepository(context).getState()
        InstrumentationRegistry.getArguments().getString("expectedWifiAddress")?.let {
            assertEquals("Wi-Fi discovery differs from the device address", it, state.wifi?.address)
        }
        for (entry in listOfNotNull(state.hotspot, state.wifi)) {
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
