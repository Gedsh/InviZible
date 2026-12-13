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

import pan.alexander.tordnscrypt.utils.enums.AccessPointState

/** An address read from an active interface, rather than an assumed tethering subnet. */
data class LocalIpv4Interface(
    val name: String,
    val address: String,
    val prefixLength: Int
) {
    val subnet: String
        get() {
            val bytes = address.split('.').map(String::toInt)
            val bits = bytes.fold(0L) { value, byte -> (value shl 8) or byte.toLong() }
            val mask = if (prefixLength == 0) 0L else (0xffffffffL shl (32 - prefixLength))
            val network = bits and mask
            return (3 downTo 0).joinToString(".") { ((network shr (it * 8)) and 255).toString() } +
                    "/$prefixLength"
        }
}

data class LocalNetworkState(
    val hotspotState: Int = AccessPointState.STATE_UNKNOWN,
    val hotspot: LocalIpv4Interface? = null,
    val wifi: LocalIpv4Interface? = null
) {
    val sharingAddress: String?
        get() = hotspot?.address ?: wifi?.address
}
