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

data class SiteAddresses(
    val hosts: MutableMap<String, Set<String>> = linkedMapOf(),
    val legacyHosts: MutableSet<String> = linkedSetOf(),
    val legacyAddresses: MutableSet<String> = linkedSetOf()
)

interface SiteAddressesRepository {
    fun getSavedAddresses(key: String): MutableSet<String>
    fun saveAddresses(key: String, entries: Set<String>)
    fun loadSiteAddresses(hostsKey: String): SiteAddresses?
    fun saveSiteAddresses(hostsKey: String, addresses: SiteAddresses)
}
