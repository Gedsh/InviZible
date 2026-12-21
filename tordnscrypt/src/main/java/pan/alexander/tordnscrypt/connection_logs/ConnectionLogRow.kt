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

import android.text.SpannedString
import androidx.annotation.ColorRes
import pan.alexander.tordnscrypt.domain.connection_records.entities.ConnectionLogRecord

enum class ConnectionLogField {
    TIME_APP_PROTOCOL,
    IPV6_BLOCKED,
    HOSTNAME,
    DESTINATION_PORT,
    DIRECTION,
    DECISION
}

data class ConnectionLogPart(
    val field: ConnectionLogField,
    val text: String,
    val separator: String = " → ",
    val boldRange: IntRange? = null,
    val icon: ConnectionLogIcon? = null
)

sealed interface ConnectionLogItem

data class DnsCryptLogRow(val text: SpannedString) : ConnectionLogItem

data class ConnectionLogRow(
    val record: ConnectionLogRecord,
    val parts: List<ConnectionLogPart>,
    @param:ColorRes val color: Int
) : ConnectionLogItem
