package pan.alexander.tordnscrypt.settings.tor_ips

import pan.alexander.tordnscrypt.domain.tor_ips.SiteAddresses
import pan.alexander.tordnscrypt.domain.tor_ips.SiteAddressesRepository
import pan.alexander.tordnscrypt.domain.tor_ips.TorIpsInteractorImpl

class SiteTestPreferences {
    val sets = linkedMapOf<String, Set<String>>()
    val repository = object : SiteAddressesRepository {
        private val snapshots = linkedMapOf<String, SiteAddresses>()
        override fun getSavedAddresses(key: String): MutableSet<String> = sets[key].orEmpty().toMutableSet()
        override fun saveAddresses(key: String, entries: Set<String>) { sets[key] = entries.toSet() }
        override fun loadSiteAddresses(hostsKey: String): SiteAddresses? = snapshots[hostsKey]?.snapshot()
        override fun saveSiteAddresses(hostsKey: String, addresses: SiteAddresses) { snapshots[hostsKey] = addresses.snapshot() }
        private fun SiteAddresses.snapshot() = SiteAddresses(
            hosts.toMutableMap(), legacyHosts.toMutableSet(), legacyAddresses.toMutableSet()
        )
    }

    fun interactor() = TorIpsInteractorImpl(repository)
}
