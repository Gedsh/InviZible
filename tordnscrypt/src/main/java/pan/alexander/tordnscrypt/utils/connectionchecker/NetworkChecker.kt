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

package pan.alexander.tordnscrypt.utils.connectionchecker

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.utils.logger.Logger.loge
import pan.alexander.tordnscrypt.utils.logger.Logger.logw
import java.util.TreeMap

private const val DEFAULT_MTU = 1400
private const val ETHERNET_NETWORK_HASH = 1
private const val WIFI_NETWORK_HASH = 2
private const val CELLULAR_NETWORK_HASH = 3
const val UNKNOWN_NETWORK_HASH = 4
private val MTU_REGEX = Regex("\\d{4}")

@Suppress("deprecation")
object NetworkChecker {

    @JvmStatic
    fun isNetworkAvailable(context: Context): Boolean =
        try {
            val connectivityManager = context.getConnectivityManager()
            var capabilities: NetworkCapabilities? = null
            if (connectivityManager != null) {
                capabilities = connectivityManager.getNetworkCapabilities(
                    connectivityManager.activeNetwork
                )
            }

            if (capabilities != null && !isRootMode()) {
                hasActiveTransport(capabilities)
            } else connectivityManager?.allNetworks?.let {
                for (network in it) {
                    val networkCapabilities =
                        connectivityManager.getNetworkCapabilities(network)
                    if (networkCapabilities != null && hasActiveTransport(networkCapabilities)) {
                        return true
                    }
                }
                return !isServiceOnlyCellularNetwork(capabilities)
                        && connectivityManager.activeNetworkInfo?.isConnected == true
            } ?: (connectivityManager?.let { it.activeNetworkInfo?.isConnected ?: false } ?: true)
        } catch (e: Exception) {
            loge("NetworkChecker isNetworkAvailable", e)
            false
        }

    private fun hasActiveTransport(capabilities: NetworkCapabilities): Boolean =
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                        && !isServiceOnlyCellularNetwork(capabilities)
                        || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))


    @JvmStatic
    @JvmOverloads
    fun isCellularActive(context: Context, checkAllNetworks: Boolean = false): Boolean =
        try {
            val connectivityManager = context.getConnectivityManager()
            var capabilities: NetworkCapabilities? = null
            if (connectivityManager != null && !checkAllNetworks) {
                capabilities = connectivityManager.getNetworkCapabilities(
                    connectivityManager.activeNetwork
                )
            }

            if (capabilities != null) {
                hasCellularTransport(capabilities)
            } else connectivityManager?.allNetworks?.let {
                for (network in it) {
                    val networkCapabilities =
                        connectivityManager.getNetworkCapabilities(network)
                    if (networkCapabilities != null && hasCellularTransport(networkCapabilities)) {
                        return true
                    }
                }
                val activeCapabilities = connectivityManager.getNetworkCapabilities(
                    connectivityManager.activeNetwork
                )
                return !isServiceOnlyCellularNetwork(activeCapabilities)
                        && connectivityManager.activeNetworkInfo?.type == ConnectivityManager.TYPE_MOBILE
            } ?: (connectivityManager?.activeNetworkInfo?.type == ConnectivityManager.TYPE_MOBILE)
        } catch (e: java.lang.Exception) {
            loge("NetworkChecker isCellularActive", e)
            false
        }

    private fun hasCellularTransport(capabilities: NetworkCapabilities): Boolean =
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                && !isServiceOnlyCellularNetwork(capabilities)


    @JvmStatic
    fun isRoaming(context: Context): Boolean =
        try {
            val connectivityManager = context.getConnectivityManager()
            var capabilities: NetworkCapabilities? = null
            if (connectivityManager != null) {
                capabilities = connectivityManager.getNetworkCapabilities(
                    connectivityManager.activeNetwork
                )
            }

            if (isServiceOnlyCellularNetwork(capabilities)) {
                false
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && capabilities != null) {
                hasRoamingTransport(capabilities)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && connectivityManager != null) {
                connectivityManager.allNetworks.let {
                    for (network in it) {
                        val networkCapabilities =
                            connectivityManager.getNetworkCapabilities(network)
                        if (networkCapabilities != null && hasRoamingTransport(networkCapabilities)) {
                            return true
                        }
                    }
                    return connectivityManager.activeNetworkInfo?.let { info ->
                        info.type == ConnectivityManager.TYPE_MOBILE && info.isRoaming
                    } ?: false
                }

            } else {
                connectivityManager?.activeNetworkInfo?.let {
                    it.type == ConnectivityManager.TYPE_MOBILE && it.isRoaming
                } ?: if (isCellularActive(context, true)) {
                    val telephonyManager =
                        context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                    telephonyManager?.isNetworkRoaming ?: false
                } else {
                    false
                }
            }
        } catch (e: Exception) {
            loge("NetworkChecker isRoaming", e)
            false
        }


    @RequiresApi(Build.VERSION_CODES.P)
    private fun hasRoamingTransport(capabilities: NetworkCapabilities): Boolean =
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                && !isServiceOnlyCellularNetwork(capabilities)
                && !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)

    @JvmStatic
    @JvmOverloads
    fun isWifiActive(context: Context, checkAllNetworks: Boolean = false): Boolean =
        try {
            val connectivityManager = context.getConnectivityManager()
            var capabilities: NetworkCapabilities? = null
            if (connectivityManager != null && !checkAllNetworks) {
                capabilities = connectivityManager.getNetworkCapabilities(
                    connectivityManager.activeNetwork
                )
            }

            if (capabilities != null) {
                hasWifiTransport(capabilities)
            } else connectivityManager?.allNetworks?.let {
                for (network in it) {
                    val networkCapabilities =
                        connectivityManager.getNetworkCapabilities(network)
                    if (networkCapabilities != null && hasWifiTransport(networkCapabilities)) {
                        return true
                    }
                }
                return connectivityManager.activeNetworkInfo?.type == ConnectivityManager.TYPE_WIFI
            } ?: (connectivityManager?.activeNetworkInfo?.type == ConnectivityManager.TYPE_WIFI)
        } catch (e: Exception) {
            loge("NetworkChecker isWifiActive", e)
            false
        }

    private fun hasWifiTransport(capabilities: NetworkCapabilities): Boolean =
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)

    @JvmStatic
    fun isEthernetActive(context: Context): Boolean =
        try {
            val connectivityManager = context.getConnectivityManager()
            var capabilities: NetworkCapabilities? = null
            if (connectivityManager != null) {
                capabilities = connectivityManager.getNetworkCapabilities(
                    connectivityManager.activeNetwork
                )
            }

            if (capabilities != null) {
                hasEthernetTransport(capabilities)
            } else connectivityManager?.allNetworks?.let {
                for (network in it) {
                    val networkCapabilities =
                        connectivityManager.getNetworkCapabilities(network)
                    if (networkCapabilities != null && hasEthernetTransport(networkCapabilities)) {
                        return true
                    }
                }
                return connectivityManager.activeNetworkInfo?.type == ConnectivityManager.TYPE_ETHERNET
            }
                ?: (connectivityManager?.activeNetworkInfo?.type == ConnectivityManager.TYPE_ETHERNET)
        } catch (e: Exception) {
            loge("NetworkChecker isEthernetActive", e)
            false
        }

    private fun hasEthernetTransport(capabilities: NetworkCapabilities): Boolean =
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)

    @JvmStatic
    fun isMeteredNetwork(context: Context): Boolean =
        try {
            val connectivityManager = context.getConnectivityManager()

            var capabilities: NetworkCapabilities? = null
            if (connectivityManager != null) {
                capabilities = connectivityManager.getNetworkCapabilities(
                    connectivityManager.activeNetwork
                )
            }

            if (ModulesStatus.getInstance().mode == OperationMode.VPN_MODE
                && capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            ) {
                val underlying = getAvailableNetworksSorted(context).firstOrNull()
                val underlyingCapabilities = underlying?.let {
                    connectivityManager?.getNetworkCapabilities(it)
                }
                underlyingCapabilities == null
                        || !underlyingCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                        || !underlyingCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O && capabilities != null) {
                connectivityManager?.isActiveNetworkMetered ?: true
            } else {
                capabilities == null
                        || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            }
        } catch (e: Exception) {
            loge("NetworkChecker isMeteredNetwork", e)
            true
        }

    @JvmStatic
    fun isVpnActive(context: Context): Boolean =
        try {
            val connectivityManager = context.getConnectivityManager()

            connectivityManager?.allNetworks?.let {
                for (network in it) {
                    val networkCapabilities =
                        connectivityManager.getNetworkCapabilities(network)
                    if (networkCapabilities != null && hasVpnTransport(networkCapabilities)) {
                        return true
                    }
                }
                return false
            } ?: false
        } catch (e: Exception) {
            loge("NetworkChecker isVpnActive", e)
            false
        }

    private fun getVpnInterfaceName(context: Context): String = try {
        val connectivityManager = context.getConnectivityManager()

        connectivityManager?.allNetworks?.let {
            for (network in it) {
                val networkCapabilities =
                    connectivityManager.getNetworkCapabilities(network)
                if (networkCapabilities != null && hasVpnTransport(networkCapabilities)) {
                    return connectivityManager.getLinkProperties(network)?.interfaceName ?: ""
                }
            }
            return ""
        } ?: ""
    } catch (e: Exception) {
        loge("NetworkChecker getVpnInterfaceName", e)
        ""
    }

    private fun hasVpnTransport(capabilities: NetworkCapabilities): Boolean =
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)

    @JvmStatic
    fun getMtu(context: Context, network: Network): Int =
        try {
            val connectivityManager = context.getConnectivityManager()
            var linkProperties: LinkProperties? = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && connectivityManager != null) {
                linkProperties = connectivityManager.getLinkProperties(network)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && linkProperties != null) {
                val mtu = linkProperties.mtu
                if (MTU_REGEX.matches(mtu.toString())) mtu else DEFAULT_MTU
            } else {
                DEFAULT_MTU
            }
        } catch (e: Exception) {
            loge("NetworkChecker isEthernetActive", e)
            DEFAULT_MTU
        }

    @JvmStatic
    fun isVpnNetwork(
        connectivityManager: ConnectivityManager?,
        network: Network?
    ): Boolean {
        if (connectivityManager == null) {
            return false
        }
        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
        return !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
    }


    @JvmStatic
    fun isCaptivePortalDetected(context: Context): Boolean =
        try {
            val connectivityManager = context.getConnectivityManager()

            var capabilities: NetworkCapabilities? = null
            if (connectivityManager != null) {
                capabilities = connectivityManager.getNetworkCapabilities(
                    connectivityManager.activeNetwork
                )
            } else {
                logw("NetworkChecker unable to get connectivity manager")
            }

            capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
                ?: let {
                    logw("NetworkChecker unable to get network capabilities")
                    false
                }
        } catch (e: Exception) {
            loge("NetworkChecker isCaptivePortalDetected", e)
            false
        }

    //Use of background networks requires CHANGE_NETWORK_STATE permission.
    @JvmStatic
    fun getAvailableNetworksSorted(context: Context): Array<Network> {

        val networks = TreeMap<Int, Network>()

        try {
            val connectivityManager = context.getConnectivityManager()
            if (connectivityManager != null) {
                for (network in connectivityManager.allNetworks) {
                    val capabilities = connectivityManager.getNetworkCapabilities(network)
                    if (capabilities != null
                        && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                        && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    ) {
                        when {
                            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                                networks[1] = network

                            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                                networks[2] = network

                            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                                    && !isServiceOnlyCellularNetwork(capabilities) ->
                                networks[3] = network
                        }
                    } else if (capabilities != null
                        && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    ) {
                        when {
                            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                                networks[4] = network

                            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                                networks[5] = network

                            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                                    && !isServiceOnlyCellularNetwork(capabilities) ->
                                networks[6] = network
                        }
                    }
                }

                if (networks.isEmpty()) {
                    connectivityManager.activeNetwork?.let {
                        if (!isServiceOnlyCellularNetwork(connectivityManager.getNetworkCapabilities(it))) {
                            networks[1] = it
                        }
                    }
                }
            }

        } catch (e: Exception) {
            loge("NetworkChecker getAvailableNetworksSorted", e)
        }

        return networks.values.toTypedArray()
    }

    @JvmStatic
    fun isServiceOnlyCellularNetwork(capabilities: NetworkCapabilities?): Boolean {
        if (capabilities == null
            || !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            || capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            || capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_DUN)
            || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_ENTERPRISE)
        ) {
            return false
        }
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_IMS)
                || capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_EIMS)
                || capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_MMS)
                || capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_SUPL)
    }

    @JvmStatic
    fun getCurrentActiveInterface(context: Context): String = try {
        val connectivityManager = context.getConnectivityManager()
        if (connectivityManager != null) {
            getVpnInterfaceName(context).ifEmpty {
                connectivityManager.activeNetwork?.let {
                    connectivityManager.getLinkProperties(it)?.interfaceName
                } ?: ""
            }
        } else {
            ""
        }
    } catch (e: Exception) {
        loge("NetworkChecker getCurrentActiveInterface", e)
        ""
    }

    @JvmStatic
    fun getUnderlyingVpnActiveInterface(context: Context): String = try {
        val connectivityManager = context.getConnectivityManager()
        if (connectivityManager != null) {
            connectivityManager.activeNetwork?.let {
                connectivityManager.getLinkProperties(it)?.interfaceName
            } ?: ""
        } else {
            ""
        }
    } catch (e: Exception) {
        loge("NetworkChecker getUnderlyingVpnActiveInterface", e)
        ""
    }

    private fun Context.getConnectivityManager(): ConnectivityManager? =
        getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private fun isRootMode() = ModulesStatus.getInstance().run {
        mode == OperationMode.ROOT_MODE && !isFixTTL
    }

    @JvmStatic
    fun isActiveNetwork(
        connectivityManager: ConnectivityManager?,
        network: Network?
    ): Boolean {
        return connectivityManager == null || connectivityManager.activeNetwork == network
    }

    @JvmStatic
    fun getActiveNetworkHash(connectivityManager: ConnectivityManager?): Int {
        if (connectivityManager == null) {
            return UNKNOWN_NETWORK_HASH
        }
        val activeNetwork = connectivityManager.activeNetwork
        if (activeNetwork != null) {
            return networkToId(connectivityManager, activeNetwork)
        }
        return UNKNOWN_NETWORK_HASH
    }

    @JvmStatic
    fun networkToId(connectivityManager: ConnectivityManager?, network: Network?): Int {
        if (connectivityManager == null || network == null) {
            return UNKNOWN_NETWORK_HASH
        }
        return networkToId(connectivityManager.getNetworkCapabilities(network))
    }

    @JvmStatic
    fun networkToId(capabilities: NetworkCapabilities?): Int =
        when {
            capabilities == null -> UNKNOWN_NETWORK_HASH
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> ETHERNET_NETWORK_HASH
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> WIFI_NETWORK_HASH
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> CELLULAR_NETWORK_HASH
            else -> UNKNOWN_NETWORK_HASH
        }
}
