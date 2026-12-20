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

package pan.alexander.tordnscrypt.domain.connection_records.entities

const val MAX_CONNECTION_LOG_RECORDS = 200

/** Detached from the converter's mutable entries before delivery to a UI. */
data class ConnectionLogRecord(
    val time: Long,
    val domains: List<String>,
    val uid: Int? = null,
    val source: String = "",
    val destination: String = "",
    val port: Int = 0,
    val protocol: Int = ConnectionProtocol.UNDEFINED,
    val hasDns: Boolean = false,
    val blocked: Boolean = false,
    val blockedByIpv6: Boolean = false,
    val direction: RoutingDirection = RoutingDirection.UNSPECIFIED,
    val decision: RoutingDecision = RoutingDecision.UNSPECIFIED
) {
    companion object {
        fun snapshot(entries: List<ConnectionLogEntry>): List<ConnectionLogRecord> =
            entries.takeLast(MAX_CONNECTION_LOG_RECORDS).mapNotNull { entry ->
                when (entry) {
                    is DnsLogEntry -> if (entry.visible) {
                        ConnectionLogRecord(
                            entry.time,
                            entry.domainsChain.toList(),
                            blocked = entry.blocked,
                            blockedByIpv6 = entry.blockedByIpv6,
                            decision = entry.decision
                        )
                    } else {
                        null
                    }

                    is PacketLogEntry -> ConnectionLogRecord(
                        time = entry.time,
                        domains = entry.dnsLogEntry?.domainsChain?.toList()
                            ?: listOfNotNull(entry.reverseDns),
                        uid = entry.uid,
                        source = entry.saddr,
                        destination = entry.daddr,
                        port = entry.dport,
                        protocol = entry.protocol,
                        hasDns = entry.dnsLogEntry != null,
                        blocked = entry.blocked,
                        direction = entry.direction,
                        decision = entry.decision
                    )
                }
            }
    }
}
