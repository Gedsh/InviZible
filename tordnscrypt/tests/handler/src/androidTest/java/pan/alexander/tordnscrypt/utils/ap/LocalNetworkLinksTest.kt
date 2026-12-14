package pan.alexander.tordnscrypt.utils.ap

import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Parcel
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import androidx.test.filters.SdkSuppress
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalNetworkLinksTest {
    private fun network(id: Int): Network {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeInt(id)
            parcel.writeInt(0)
            parcel.setDataPosition(0)
            Network.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
    }

    private fun properties(name: String): LinkProperties =
        LinkProperties::class.java.getConstructor().newInstance().also {
            LinkProperties::class.java.getMethod("setInterfaceName", String::class.java).invoke(it, name)
        }

    @Test fun wifiWithoutInternetRemainsAStationCandidate() {
        val links = LocalNetworkLinks()
        val station = network(10001)
        val properties = properties("wlan0")
        assertFalse(links.updateCapabilities(station, networkCapabilities()))
        links[station] = properties
        assertEquals(listOf(properties), links.wifiLinks.toList())
        links.remove(station)
        assertTrue(links.isEmpty())
    }

    @Test fun ethernetClassificationHandlesEitherCallbackOrderAndLoss() {
        val links = LocalNetworkLinks()
        val ethernet = network(10001)
        val station = network(10002)
        val ethernetProperties = properties("eth0")
        val stationProperties = properties("wlan0")
        val capabilities = networkCapabilities(NetworkCapabilities.TRANSPORT_ETHERNET)
        for (capabilitiesFirst in listOf(true, false)) {
            if (capabilitiesFirst) assertTrue(links.updateCapabilities(ethernet, capabilities))
            links[ethernet] = ethernetProperties
            if (!capabilitiesFirst) assertTrue(links.updateCapabilities(ethernet, capabilities))
            links[station] = stationProperties
            links.updateCapabilities(station, networkCapabilities())
            assertEquals(listOf(stationProperties), links.wifiLinks.toList())
            assertEquals(listOf(ethernetProperties), links.ethernetLinks.toList())
            assertFalse(links.updateCapabilities(ethernet, capabilities))
            links.remove(ethernet)
            assertTrue(links.ethernetLinks.isEmpty())
            assertEquals(listOf(stationProperties), links.wifiLinks.toList())
            links.clear()
            assertTrue(links.isEmpty())
        }
        links.updateCapabilities(ethernet, capabilities)
        links.clear()
        assertTrue(links.isEmpty())
        links[ethernet] = ethernetProperties
        assertTrue(links.ethernetLinks.isEmpty())
        assertEquals(listOf(ethernetProperties), links.wifiLinks.toList())
    }

    @Test fun transportChangesReclassifyLinksWithoutAnotherPropertiesEvent() {
        val links = LocalNetworkLinks()
        val network = network(10001)
        val properties = properties("eth0")
        links[network] = properties
        assertTrue(links.updateCapabilities(network,
            networkCapabilities(NetworkCapabilities.TRANSPORT_ETHERNET)))
        assertTrue(links.wifiLinks.isEmpty())
        assertEquals(listOf(properties), links.ethernetLinks.toList())
        assertTrue(links.updateCapabilities(network, networkCapabilities()))
        assertTrue(links.ethernetLinks.isEmpty())
        assertEquals(listOf(properties), links.wifiLinks.toList())
    }

    @Test @SdkSuppress(minSdkVersion = 35) fun localHotspotIsNotAStationOrExcludedFromLegacyHotspotEvidence() {
        val links = LocalNetworkLinks()
        val hotspot = network(10001)
        val station = network(10002)
        val hotspotProperties = properties("swlan0")
        val stationProperties = properties("wlan0")
        links[hotspot] = hotspotProperties
        links[station] = stationProperties
        links.updateCapabilities(station, networkCapabilities())
        assertTrue(links.updateCapabilities(hotspot,
            networkCapabilities(local = true)))
        assertEquals(listOf(stationProperties), links.wifiLinks.toList())
        val evidence = HotspotInterfaces()
        evidence.read(android.content.Intent(AndroidInternetSharingDataSource.ACTION_TETHER_STATE_CHANGED)
            .putExtra("tetherArray", arrayOf("swlan0")))
        assertEquals(setOf("swlan0"),
            evidence.hotspotNames(links.wifiLinks.mapNotNull { it.interfaceName }.toSet()))
    }

    @Test @SdkSuppress(minSdkVersion = 35) fun capabilityChangesReclassifyExistingLinksWithoutAnotherPropertiesEvent() {
        val links = LocalNetworkLinks()
        val network = network(10001)
        val properties = properties("swlan0")
        val local = networkCapabilities(local = true)
        assertTrue(links.updateCapabilities(network, local))
        assertFalse("Unchanged capabilities must not request another refresh",
            links.updateCapabilities(network, local))
        links[network] = properties
        assertTrue(links.wifiLinks.isEmpty())
        assertTrue(links.updateCapabilities(network, networkCapabilities()))
        assertEquals(listOf(properties), links.wifiLinks.toList())
        assertFalse(links.updateCapabilities(network, networkCapabilities()))
        assertTrue(links.updateCapabilities(network, local))
        assertTrue(links.wifiLinks.isEmpty())
    }

    @Test @SdkSuppress(minSdkVersion = 35) fun lossAndClearCannotRetainLocalClassification() {
        val links = LocalNetworkLinks()
        val network = network(10001)
        val properties = properties("wlan0")
        links.updateCapabilities(network,
            networkCapabilities(local = true))
        links.remove(network)
        assertTrue(links.isEmpty())
        links[network] = properties
        assertEquals(listOf(properties), links.wifiLinks.toList())
        links.updateCapabilities(network,
            networkCapabilities(local = true))
        links.clear()
        assertTrue(links.isEmpty())
        links[network] = properties
        assertEquals(listOf(properties), links.wifiLinks.toList())
    }
}

/** Public NetworkRequest builders provide capability fixtures without hidden SDK mutators. */
@Suppress("DEPRECATION")
internal fun networkCapabilities(
    transport: Int = NetworkCapabilities.TRANSPORT_WIFI,
    local: Boolean = false
): NetworkCapabilities {
    val builder = NetworkRequest.Builder().addTransportType(transport)
    if (local) {
        check(Build.VERSION.SDK_INT >= 35)
        builder.addCapability(NetworkCapabilities.NET_CAPABILITY_LOCAL_NETWORK)
    }
    val parcel = Parcel.obtain()
    return try {
        builder.build().writeToParcel(parcel, 0)
        parcel.setDataPosition(0)
        if (Build.VERSION.SDK_INT < 28) {
            requireNotNull(parcel.readParcelable(NetworkCapabilities::class.java.classLoader))
        } else NetworkCapabilities.CREATOR.createFromParcel(parcel)
    } finally {
        parcel.recycle()
    }
}
