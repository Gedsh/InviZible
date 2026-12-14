/*
    This file is part of InviZible Pro.

    InviZible Pro is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    InviZible Pro is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with InviZible Pro.  If not, see <http://www.gnu.org/licenses/>.

    Copyright 2019-2026 by Garmatin Oleksandr invizible.soft@gmail.com
 */

package pan.alexander.tordnscrypt.utils.ap

import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build

/** Classifies physical links for sharing-address discovery. Callers hold their state lock. */
internal class LocalNetworkLinks {
    private val links = linkedMapOf<Network, LinkProperties>()
    private val localNetworks = hashSetOf<Network>()
    private val ethernetNetworks = hashSetOf<Network>()

    val wifiLinks: Collection<LinkProperties>
        get() = if (localNetworks.isEmpty() && ethernetNetworks.isEmpty()) links.values
                else links.filterKeys { it !in localNetworks && it !in ethernetNetworks }.values

    val ethernetLinks: Collection<LinkProperties>
        get() = if (ethernetNetworks.isEmpty()) emptyList()
                else links.filterKeys { it in ethernetNetworks && it !in localNetworks }.values

    operator fun set(network: Network, properties: LinkProperties) {
        links[network] = properties
    }

    /** Only a classification change needs another discovery notification. */
    fun updateCapabilities(network: Network, capabilities: NetworkCapabilities): Boolean {
        val local = Build.VERSION.SDK_INT >= 35 &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_LOCAL_NETWORK)
        val localChanged = if (local) localNetworks.add(network) else localNetworks.remove(network)
        val ethernetChanged = if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            ethernetNetworks.add(network) else ethernetNetworks.remove(network)
        return localChanged || ethernetChanged
    }

    fun remove(network: Network) {
        links.remove(network)
        localNetworks.remove(network)
        ethernetNetworks.remove(network)
    }

    fun clear() {
        links.clear()
        localNetworks.clear()
        ethernetNetworks.clear()
    }

    fun isEmpty(): Boolean = links.isEmpty() && localNetworks.isEmpty() && ethernetNetworks.isEmpty()
}
