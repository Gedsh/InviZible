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

package pan.alexander.tordnscrypt.connection_logs

import android.content.Context
import android.content.SharedPreferences
import android.text.format.DateUtils
import dagger.Lazy
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.di.SharedPreferencesModule
import pan.alexander.tordnscrypt.domain.connection_records.entities.ConnectionLogRecord
import pan.alexander.tordnscrypt.domain.connection_records.entities.ConnectionProtocol
import pan.alexander.tordnscrypt.domain.connection_records.entities.RoutingDecision
import pan.alexander.tordnscrypt.domain.connection_records.entities.RoutingDirection
import pan.alexander.tordnscrypt.iptables.Tethering
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.utils.Constants
import pan.alexander.tordnscrypt.utils.apps.InstalledAppNamesStorage
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.vpn.VpnUtils
import java.text.SimpleDateFormat
import java.util.Locale
import javax.inject.Inject
import javax.inject.Named

class ConnectionLogRowMapper @Inject constructor(
    private val context: Context,
    private val appNames: Lazy<InstalledAppNamesStorage>,
    @Named(SharedPreferencesModule.DEFAULT_PREFERENCES_NAME)
    preferences: SharedPreferences
) {
    private val ethernetAddress = preferences.getString(
        "pref_common_local_eth_device_addr",
        Constants.STANDARD_ADDRESS_LOCAL_PC
    ) ?: Constants.STANDARD_ADDRESS_LOCAL_PC

    fun map(records: List<ConnectionLogRecord>): List<ConnectionLogRow> {
        if (records.isEmpty()) {
            return emptyList()
        }
        val today = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
        val older = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
        val names = HashMap<Int, String>()
        val status = ModulesStatus.getInstance()
        val fixTTL =
            status.isFixTTL && status.mode == OperationMode.ROOT_MODE && !status.isUseModulesWithRoot
        val usbPrefix = Tethering.usbModemAddressesRange.let {
            if (it.lastIndexOf('.') > 0) {
                it.substring(0, it.lastIndexOf('.'))
            } else {
                Constants.STANDARD_USB_MODEM_INTERFACE_RANGE
            }
        }
        return records.map { record ->
            val parts = ArrayList<ConnectionLogPart>()
            val date = if (DateUtils.isToday(record.time)) today else older
            val timestamp = "[${date.format(record.time)}]"
            val ipv6Blocked = record.uid == null && record.blocked && record.blockedByIpv6
            if (record.uid != null) {
                val app = when {
                    fixTTL && Tethering.apIsOn && VpnUtils.isIpInSubnet(
                        record.source,
                        Tethering.wifiAPAddressesRange
                    ) -> "WiFi"

                    fixTTL && Tethering.usbTetherOn && record.source.contains(usbPrefix) -> "USB"
                    fixTTL && Tethering.ethernetOn && record.source.contains(ethernetAddress) -> "LAN"
                    else -> names.getOrPut(record.uid) { appName(record.uid) }
                }
                val appStart = timestamp.length + 1
                parts.add(
                    ConnectionLogPart(
                        ConnectionLogField.TIME_APP_PROTOCOL,
                        "$timestamp $app (${ConnectionProtocol.toString(record.protocol)})",
                        boldRange = appStart until appStart + app.length
                    )
                )
            } else {
                parts.add(
                    ConnectionLogPart(
                        ConnectionLogField.TIME_APP_PROTOCOL,
                        timestamp,
                        if (record.domains.isNotEmpty() || ipv6Blocked) " " else " → "
                    )
                )
            }
            for ((index, domain) in record.domains.withIndex()) {
                parts.add(
                    ConnectionLogPart(
                        ConnectionLogField.HOSTNAME,
                        domain,
                        if (ipv6Blocked && index == record.domains.lastIndex) " " else " → "
                    )
                )
            }
            if (record.uid != null) {
                val destination =
                    record.destination + if (record.port != 0) ":${record.port}" else ""
                parts.add(ConnectionLogPart(ConnectionLogField.DESTINATION_PORT, destination))
            } else if (ipv6Blocked) {
                parts.add(ConnectionLogPart(ConnectionLogField.IPV6_BLOCKED, "ipv6"))
            }
            if (record.uid != null
                && !record.blocked
                && record.decision != RoutingDecision.BLOCKED
                && record.decision != RoutingDecision.BLOCKED_OR_FAILED
            ) {
                val route = when (record.direction) {
                    RoutingDirection.UNSPECIFIED -> null
                    RoutingDirection.DIRECT -> ConnectionLogIcon.DIRECT
                    RoutingDirection.TOR -> ConnectionLogIcon.TOR
                    RoutingDirection.PROXY -> ConnectionLogIcon.PROXY
                    RoutingDirection.DNSCRYPT -> ConnectionLogIcon.DNSCRYPT
                    RoutingDirection.I2P -> ConnectionLogIcon.I2P
                }
                if (route != null) {
                    parts.add(ConnectionLogPart(ConnectionLogField.DIRECTION, route.label, icon = route))
                }
            }
            val outcome = when (record.decision) {
                RoutingDecision.UNSPECIFIED, RoutingDecision.ALLOWED -> null
                RoutingDecision.BLOCKED -> ConnectionLogIcon.BLOCKED
                RoutingDecision.BLOCKED_OR_FAILED -> ConnectionLogIcon.BLOCKED_OR_FAILED
            }
            if (outcome != null) {
                parts.add(ConnectionLogPart(ConnectionLogField.DECISION, outcome.label, icon = outcome))
            }
            val color = when {
                record.blocked -> R.color.liveLogEntryBlocked
                record.uid == null -> R.color.liveLogEntryDnsUnused
                !record.hasDns -> R.color.liveLogEntryNoDns
                else -> R.color.liveLogEntryDnsUsed
            }
            parts[parts.lastIndex] = parts.last().copy(separator = "")
            ConnectionLogRow(record, parts, color)
        }
    }

    private fun appName(uid: Int): String {
        val name = appNames.get().getAppNameByUid(uid).orEmpty()
        return if (name.isEmpty() || uid == 1000) {
            context.packageManager.getNameForUid(uid) ?: "Undefined UID$uid"
        } else {
            name
        }
    }
}
