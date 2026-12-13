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

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.TetheringInterface
import android.net.TetheringManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import pan.alexander.tordnscrypt.utils.enums.AccessPointState
import pan.alexander.tordnscrypt.utils.logger.Logger.logw
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton

/** Shares event registration between the visible UI and root-mode tethering consumers. */
@Singleton
class LocalNetworkRepository @Inject constructor(context: Context) {
    private val context = context.applicationContext
    private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val handler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val listeners = linkedSetOf<Runnable>()
    private val wifiLinks = linkedMapOf<Network, LinkProperties>()
    private val tethering = HotspotInterfaces()
    private var session: Any? = null
    private var receiver: BroadcastReceiver? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var tetheringObservation: AutoCloseable? = null
    private val changed = Runnable {
        val current = synchronized(lock) { listeners.toList() }
        current.forEach { listener ->
            if (synchronized(lock) { listener in listeners }) listener.run()
        }
    }

    fun addListener(listener: Runnable) = synchronized(lock) {
        if (listeners.add(listener) && listeners.size == 1) start()
        handler.removeCallbacks(changed)
        handler.post(changed)
        Unit
    }

    fun removeListener(listener: Runnable) = synchronized(lock) {
        listeners.remove(listener)
        if (listeners.isEmpty()) stop()
    }

    fun getState(): LocalNetworkState = synchronized(lock) {
        // Synchronous consumers also work before the service or settings starts observing.
        if (session == null) {
            tethering.clear()
            readStickyBroadcasts()
            readWifiLinks()
        }
        val interfaces = readInterfaces()
        val wifiNames = wifiLinks.values.mapNotNull { it.interfaceName }.toSet()
        val hotspotNames = tethering.hotspotNames(wifiNames)
        val hotspot = interfaces.firstOrNull { it.name in hotspotNames }
        val wifi = wifiLinks.values.asSequence().flatMap { link ->
            interfaces.asSequence().filter { it.name == link.interfaceName }
        }.firstOrNull()
        LocalNetworkState(tethering.state(wifiNames), hotspot, wifi)
    }

    private fun start() {
        tethering.clear()
        readStickyBroadcasts()
        readWifiLinks()
        val token = Any()
        session = token
        val broadcastReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = update(token) {
                tethering.read(intent)
            }
        }
        try {
            ContextCompat.registerReceiver(context, broadcastReceiver, IntentFilter().apply {
                addAction(ACTION_TETHER_STATE_CHANGED)
                addAction(ACTION_AP_STATE_CHANGED)
            }, ContextCompat.RECEIVER_EXPORTED)
            receiver = broadcastReceiver
        } catch (e: Exception) {
            logw("LocalNetworkRepository register tethering receiver", e)
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = update(token) {
                wifiLinks[network] = properties
            }

            override fun onLost(network: Network) = update(token) {
                wifiLinks.remove(network)
            }
        }
        try {
            connectivity.registerNetworkCallback(NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build(), callback)
            networkCallback = callback
        } catch (e: Exception) {
            logw("LocalNetworkRepository register Wi-Fi callback", e)
        }
        if (Build.VERSION.SDK_INT >= 36) {
            try {
                tetheringObservation = TetheringApi36.observe(context, { handler.post(it) }) { names ->
                    update(token) { tethering.confirmedNames = names }
                }
            } catch (e: Exception) {
                logw("LocalNetworkRepository register tethering callback", e)
            }
        }
    }

    private fun update(token: Any, block: () -> Unit) = synchronized(lock) {
        if (session === token) {
            block()
            handler.removeCallbacks(changed)
            handler.post(changed)
        }
    }

    private fun stop() {
        session = null
        handler.removeCallbacks(changed)
        receiver?.let {
            try { context.unregisterReceiver(it) }
            catch (e: Exception) { logw("LocalNetworkRepository unregister receiver", e) }
        }
        receiver = null
        networkCallback?.let {
            try { connectivity.unregisterNetworkCallback(it) }
            catch (e: Exception) { logw("LocalNetworkRepository unregister Wi-Fi callback", e) }
        }
        networkCallback = null
        try { tetheringObservation?.close() }
        catch (e: Exception) { logw("LocalNetworkRepository unregister tethering callback", e) }
        tetheringObservation = null
        wifiLinks.clear()
        tethering.clear()
    }

    private fun readStickyBroadcasts() {
        for (action in listOf(ACTION_AP_STATE_CHANGED, ACTION_TETHER_STATE_CHANGED)) {
            try { context.registerReceiver(null, IntentFilter(action))?.let(tethering::read) }
            catch (e: Exception) { logw("LocalNetworkRepository read tethering state", e) }
        }
    }

    @Suppress("DEPRECATION") // One snapshot, not polling; callbacks maintain it while observed.
    private fun readWifiLinks() {
        wifiLinks.clear()
        try {
            for (network in connectivity.allNetworks) {
                val caps = connectivity.getNetworkCapabilities(network) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) {
                    connectivity.getLinkProperties(network)?.let { wifiLinks[network] = it }
                }
            }
        } catch (e: Exception) {
            logw("LocalNetworkRepository read Wi-Fi links", e)
        }
    }

    private fun readInterfaces(): List<LocalIpv4Interface> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().asSequence()
            .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
            .flatMap { network -> network.interfaceAddresses.asSequence().mapNotNull { link ->
                val address = link.address
                if (address is Inet4Address && !address.isAnyLocalAddress && !address.isLoopbackAddress
                    && !address.isMulticastAddress && link.networkPrefixLength in 0..32) {
                    address.hostAddress?.let { LocalIpv4Interface(network.name, it, link.networkPrefixLength.toInt()) }
                } else null
            } }.sortedWith(compareBy({ it.name }, { it.address })).toList()
    } catch (e: Exception) {
        logw("LocalNetworkRepository read interface addresses", e)
        emptyList()
    }

    @RequiresApi(36)
    private object TetheringApi36 {
        fun observe(context: Context, executor: Executor, changed: (Set<String>) -> Unit): AutoCloseable {
            val manager = context.getSystemService(TetheringManager::class.java)
            val callback = object : TetheringManager.TetheringEventCallback {
                override fun onTetheredInterfacesChanged(interfaces: Set<TetheringInterface>) {
                    changed(interfaces.filter { it.type == TetheringManager.TETHERING_WIFI }
                        .map { it.getInterface() }.toSet())
                }
            }
            manager.registerTetheringEventCallback(executor, callback)
            return AutoCloseable { manager.unregisterTetheringEventCallback(callback) }
        }
    }

    companion object {
        internal const val ACTION_TETHER_STATE_CHANGED = "android.net.conn.TETHER_STATE_CHANGED"
        internal const val ACTION_AP_STATE_CHANGED = "android.net.wifi.WIFI_AP_STATE_CHANGED"
    }
}

/** Legacy broadcasts confirm activity; interface-name patterns only classify their active list. */
internal class HotspotInterfaces {
    var confirmedNames: Set<String>? = null
    private var activeNames: Set<String>? = null
    private var localOnlyNames = emptySet<String>()
    private var apState = AccessPointState.STATE_UNKNOWN
    private var apInterface: String? = null
    private val wifiName = Regex("(?:wlan|swlan|tiwlan|ra|ap|softap)\\d+")

    fun clear() {
        confirmedNames = null
        activeNames = null
        localOnlyNames = emptySet()
        apState = AccessPointState.STATE_UNKNOWN
        apInterface = null
    }

    @Suppress("DEPRECATION") // Broadcast extras use both String[] and ArrayList<String> across releases.
    fun read(intent: Intent) {
        when (intent.action) {
            LocalNetworkRepository.ACTION_TETHER_STATE_CHANGED -> {
                val extras = intent.extras ?: return
                val key = when {
                    extras.containsKey("tetherArray") -> "tetherArray"
                    extras.containsKey("activeArray") -> "activeArray"
                    else -> return
                }
                val value = extras.get(key)
                activeNames = when (value) {
                    is Array<*> -> value.filterIsInstance<String>().toSet()
                    is List<*> -> value.filterIsInstance<String>().toSet()
                    else -> null
                }
                val localOnly = extras.get("android.net.extra.ACTIVE_LOCAL_ONLY")
                localOnlyNames = when (localOnly) {
                    is Array<*> -> localOnly.filterIsInstance<String>().toSet()
                    is List<*> -> localOnly.filterIsInstance<String>().toSet()
                    else -> emptySet()
                }
                activeNames = activeNames?.plus(localOnlyNames)
                if (activeNames?.isEmpty() == true) {
                    apState = AccessPointState.STATE_OFF
                    apInterface = null
                } else if (activeNames.orEmpty().any(wifiName::matches) && apState == AccessPointState.STATE_OFF) {
                    apState = AccessPointState.STATE_UNKNOWN
                }
            }
            LocalNetworkRepository.ACTION_AP_STATE_CHANGED -> {
                apState = when (intent.getIntExtra("wifi_state", -1)) {
                    13 -> AccessPointState.STATE_ON
                    11, 14 -> AccessPointState.STATE_OFF
                    else -> AccessPointState.STATE_UNKNOWN
                }
                apInterface = if (apState == AccessPointState.STATE_ON)
                    intent.getStringExtra("android.net.wifi.extra.WIFI_AP_INTERFACE_NAME") else null
                if (apState == AccessPointState.STATE_OFF) {
                    activeNames = emptySet()
                    localOnlyNames = emptySet()
                }
            }
        }
    }

    fun hotspotNames(wifiNames: Set<String>): Set<String> {
        confirmedNames?.let { names ->
            return names + localOnlyNames.filter {
                it == apInterface || wifiName.matches(it) && it !in wifiNames
            }
        }
        if (apState == AccessPointState.STATE_OFF) return emptySet()
        apInterface?.takeIf { it.isNotBlank() }?.let { return setOf(it) }
        return activeNames.orEmpty().filter { wifiName.matches(it) && it !in wifiNames }.toSet()
    }

    fun state(wifiNames: Set<String>): Int {
        if (confirmedNames != null) {
            return if (hotspotNames(wifiNames).isEmpty()) AccessPointState.STATE_OFF else AccessPointState.STATE_ON
        }
        if (apState == AccessPointState.STATE_OFF) return apState
        if (hotspotNames(wifiNames).isNotEmpty() || apState == AccessPointState.STATE_ON) return AccessPointState.STATE_ON
        return if (activeNames?.isEmpty() == true) AccessPointState.STATE_OFF else AccessPointState.STATE_UNKNOWN
    }
}
