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

import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import pan.alexander.tordnscrypt.R

enum class ConnectionLogIcon(
    val label: String,
    val description: String,
    @param:DrawableRes val drawable: Int,
    @param:ColorRes val color: Int
) {
    DIRECT(
        "direct",
        "Direct connection",
        R.drawable.ic_log_direct,
        R.color.liveLogEntryDnsUsed
    ),
    TOR(
        "tor",
        "Via Tor",
        R.drawable.ic_log_tor,
        R.color.connectionLogTor
    ),
    DNSCRYPT(
        "dnscrypt",
        "Via DNSCrypt",
        R.drawable.ic_log_dnscrypt,
        R.color.connectionLogDnscrypt
    ),
    I2P(
        "i2p",
        "Via I2P",
        R.drawable.ic_log_i2p,
        R.color.connectionLogI2p
    ),
    PROXY(
        "proxy",
        "Via proxy",
        R.drawable.ic_log_proxy,
        R.color.connectionLogProxy
    ),
    BLOCKED(
        "blocked",
        "Blocked",
        R.drawable.ic_log_blocked,
        R.color.liveLogEntryBlocked
    ),
    BLOCKED_OR_FAILED(
        "blocked/failed",
        "Blocked or failed",
        R.drawable.ic_log_blocked_or_failed,
        R.color.liveLogEntryBlocked
    )
}
