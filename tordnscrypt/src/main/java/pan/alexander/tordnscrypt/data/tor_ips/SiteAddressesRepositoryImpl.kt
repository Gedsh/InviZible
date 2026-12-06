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

package pan.alexander.tordnscrypt.data.tor_ips

import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import pan.alexander.tordnscrypt.di.SharedPreferencesModule.Companion.APP_PREFERENCES_NAME
import pan.alexander.tordnscrypt.domain.tor_ips.SiteAddresses
import pan.alexander.tordnscrypt.domain.tor_ips.SiteAddressesRepository
import javax.inject.Inject
import javax.inject.Named

class SiteAddressesRepositoryImpl @Inject constructor(
    @param:Named(APP_PREFERENCES_NAME) private val preferences: SharedPreferences
) : SiteAddressesRepository {
    override fun getSavedAddresses(key: String): MutableSet<String> =
        preferences.getStringSet(key, emptySet()).orEmpty().toMutableSet()

    override fun saveAddresses(key: String, entries: Set<String>) {
        preferences.edit { putStringSet(key, entries.toSet()) }
    }

    override fun loadSiteAddresses(hostsKey: String): SiteAddresses? {
        val serialized = preferences.getString("${hostsKey}_addresses", "").orEmpty()
        if (serialized.isEmpty()) return null
        return try {
            val json = JSONObject(serialized)
            val hosts = json.getJSONObject("hosts")
            SiteAddresses(
                hosts.keys().asSequence().associateWith { hosts.getJSONArray(it).strings() }.toMutableMap(),
                json.getJSONArray("legacyHosts").strings().toMutableSet(),
                json.getJSONArray("legacyAddresses").strings().toMutableSet()
            )
        } catch (_: JSONException) {
            null
        }
    }

    override fun saveSiteAddresses(hostsKey: String, addresses: SiteAddresses) {
        val hosts = JSONObject()
        addresses.hosts.forEach { (host, ips) -> hosts.put(host, JSONArray(ips)) }
        val serialized = JSONObject().put("hosts", hosts)
            .put("legacyHosts", JSONArray(addresses.legacyHosts))
            .put("legacyAddresses", JSONArray(addresses.legacyAddresses)).toString()
        val key = "${hostsKey}_addresses"
        if (preferences.getString(key, "") != serialized) {
            preferences.edit { putString(key, serialized) }
        }
    }

    private fun JSONArray.strings(): Set<String> = (0 until length()).map { getString(it) }.toSet()
}
