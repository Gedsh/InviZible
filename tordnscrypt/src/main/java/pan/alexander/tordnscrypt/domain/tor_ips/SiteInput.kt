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

package pan.alexander.tordnscrypt.domain.tor_ips

import pan.alexander.tordnscrypt.utils.Constants.IPv4_REGEX
import pan.alexander.tordnscrypt.utils.Constants.IPv6_REGEX
import java.net.IDN
import java.net.URI
import java.util.Locale

object SiteInput {
    private val ipv4 = Regex(IPv4_REGEX)
    private val ipv6 = Regex(IPv6_REGEX)

    @JvmStatic fun isIp(value: String): Boolean =
        ipv4.matches(value) && value.split('.').all { it.toInt() <= 255 } || ipv6.matches(value)

    @JvmStatic fun normalize(value: String): String? {
        val text = value.trim()
        if (isIp(text)) return text
        return try {
            val uri = URI(if (text.contains("://")) text else "https://$text")
            if (!uri.scheme.equals("http", true) && !uri.scheme.equals("https", true) || uri.rawUserInfo != null) return null
            val authority = uri.rawAuthority ?: return null
            val name = authority.substringBefore(':').removeSuffix(".")
            if (name.isEmpty()) return null
            if (authority.contains(':')) {
                val port = authority.substringAfter(':').toIntOrNull() ?: return null
                if (port !in 1..65535) return null
            }
            val ascii = IDN.toASCII(name, IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT)
            if (ascii.length > 253 || ascii.all { it.isDigit() || it == '.' } ||
                ascii.split('.').any { it.isEmpty() || it.length > 63 }) return null
            "https://$ascii"
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: java.net.URISyntaxException) {
            null
        }
    }

    @JvmStatic fun isHostname(value: String): Boolean = normalize(value)?.let { !isIp(it) } == true
}
