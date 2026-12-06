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

import pan.alexander.tordnscrypt.settings.tor_ips.DomainEntity
import pan.alexander.tordnscrypt.settings.tor_ips.DomainIpEntity
import pan.alexander.tordnscrypt.settings.tor_ips.IpEntity
import javax.inject.Inject
import javax.inject.Singleton
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.*

@Singleton
class TorIpsInteractorImpl @Inject constructor(
    private val addressesRepository: SiteAddressesRepository
): TorIpsInteractor {
    private fun routingKey(hostsKey: String): String = when (hostsKey) {
        "unlockHosts" -> IPS_TO_UNLOCK
        "clearnetHosts" -> IPS_FOR_CLEARNET
        "unlockHostsTether" -> IPS_TO_UNLOCK_TETHER
        "clearnetHostsTether" -> IPS_FOR_CLEARNET_TETHER
        else -> error("Unknown site list: $hostsKey")
    }

    private fun loadAddresses(hostsKey: String): SiteAddresses {
        addressesRepository.loadSiteAddresses(hostsKey)?.let { return it }
        val preferences = addressesRepository
        return SiteAddresses(
            legacyHosts = preferences.getSavedAddresses(hostsKey)
                .filter { !it.startsWith('#') && SiteInput.isHostname(it) }.toMutableSet(),
            legacyAddresses = preferences.getSavedAddresses(routingKey(hostsKey))
                .filter { SiteInput.isIp(it) }.toMutableSet()
        ).also { addressesRepository.saveSiteAddresses(hostsKey, it) }
    }

    @Synchronized
    override fun saveResolvedAddresses(hostsKey: String, domain: String, addresses: Set<String>): Set<String> {
        val valid = addresses.filter { SiteInput.isIp(it) }.toSet()
        if (!SiteInput.isHostname(domain)) return emptySet()
        val configured = addressesRepository.getSavedAddresses(hostsKey)
        if (domain !in configured && "#$domain" !in configured) return emptySet()
        val saved = loadAddresses(hostsKey)
        if (valid.isEmpty()) return saved.hosts[domain].orEmpty()
        saved.hosts[domain] = valid
        saved.legacyHosts.remove(domain)
        addressesRepository.saveSiteAddresses(hostsKey, saved)
        return valid
    }

    @Synchronized
    override fun saveRoutingAddresses(hostsKey: String, ipsKey: String, includeIPv6: Boolean): Boolean {
        val preferences = addressesRepository
        val activeHosts = preferences.getSavedAddresses(hostsKey)
            .filter { !it.startsWith('#') && SiteInput.isHostname(it) }.toSet()
        val saved = loadAddresses(hostsKey)
        val configured = preferences.getSavedAddresses(hostsKey).map { it.removePrefix("#") }.toSet()
        saved.hosts.keys.retainAll(configured)
        saved.legacyHosts.retainAll(activeHosts)
        if (saved.legacyHosts.isEmpty()) saved.legacyAddresses.clear()
        addressesRepository.saveSiteAddresses(hostsKey, saved)
        val addresses = activeHosts.flatMap { saved.hosts[it].orEmpty() }.toMutableSet()
        addresses.addAll(saved.legacyAddresses)
        addresses.addAll(preferences.getSavedAddresses(ipsKey).filter { SiteInput.isIp(it) })
        return saveDomainIpsToPreferences(addresses.filter {
            SiteInput.isIp(it) && (includeIPv6 || !it.contains(':'))
        }.toSet(), routingKey(hostsKey))
    }

    @Synchronized
    override fun getDomainIpsFromPreferences(
        unlockHostsStr: String,
        unlockIPsStr: String,
        pleaseWaitMessage: String
    ): Set<DomainIpEntity> {
        val domainIps = linkedSetOf<DomainIpEntity>()
        val saved = loadAddresses(unlockHostsStr)

        val hosts = addressesRepository.getSavedAddresses(unlockHostsStr)
        val ips: Set<String> = addressesRepository.getSavedAddresses(unlockIPsStr)

        for (host in hosts) {
            val domainClear = host.replace("#", "")
            domainIps.add(
                DomainEntity(
                    domainClear,
                    saved.hosts[domainClear].orEmpty(),
                    !host.trim { it <= ' ' }.startsWith("#")
                )
            )
        }

        for (ip in ips) {
            val ipClear = ip.replace("#", "")
            domainIps.add(
                IpEntity(
                    ipClear,
                    pleaseWaitMessage,
                    !ip.trim { it <= ' ' }.startsWith("#")
                )
            )
        }

        return domainIps
    }

    @Synchronized
    override fun saveDomainIpsToPreferences(
        ipsToUnlock: Set<String>,
        settingsKey: String
    ): Boolean {
        val ips = addressesRepository.getSavedAddresses(settingsKey)
        return if (ips.size == ipsToUnlock.size && ips.containsAll(ipsToUnlock)) {
            false
        } else {
            addressesRepository.saveAddresses(settingsKey, ipsToUnlock)
            true
        }
    }

    @Synchronized
    override fun deleteDomainIpFromPreferences(
        domainIp: DomainIpEntity,
        unlockHostsStr: String,
        unlockIPsStr: String
    ) {
        val preferences = addressesRepository
        if (domainIp is IpEntity) {
            val ipSet = preferences.getSavedAddresses(unlockIPsStr)
            ipSet.remove(domainIp.ip)
            ipSet.remove("#${domainIp.ip}")
            preferences.saveAddresses(unlockIPsStr, ipSet)
        } else if (domainIp is DomainEntity) {
            val saved = loadAddresses(unlockHostsStr)
            saved.hosts.remove(domainIp.domain)
            saved.legacyHosts.remove(domainIp.domain)
            addressesRepository.saveSiteAddresses(unlockHostsStr, saved)
            val hostSet = preferences.getSavedAddresses(unlockHostsStr)
            hostSet.remove(domainIp.domain)
            hostSet.remove("#${domainIp.domain}")
            preferences.saveAddresses(unlockHostsStr, hostSet)
        }
    }

    @Synchronized
    override fun saveDomainActiveInPreferences(
        oldDomain: String,
        active: Boolean,
        unlockHostsStr: String
    ) {
        val hostsSet = addressesRepository.getSavedAddresses(unlockHostsStr)
        hostsSet.remove(oldDomain)
        hostsSet.remove("#$oldDomain")
        if (active) {
            hostsSet.add(oldDomain.replace("#", ""))
        } else {
            hostsSet.add("#${oldDomain.replace("#", "")}")
        }
        addressesRepository.saveAddresses(unlockHostsStr, hostsSet)
    }

    @Synchronized
    override fun saveIpActiveInPreferences(oldIp: String, active: Boolean, unlockIPsStr: String) {
        val ipsSet = addressesRepository.getSavedAddresses(unlockIPsStr)
        ipsSet.remove(oldIp)
        ipsSet.remove("#$oldIp")
        if (active) {
            ipsSet.add(oldIp.replace("#", ""))
        } else {
            ipsSet.add("#${oldIp.replace("#", "")}")
        }
        addressesRepository.saveAddresses(unlockIPsStr, ipsSet)
    }

    @Synchronized
    override fun addDomainToPreferences(domain: String, unlockHostsStr: String) {
        loadAddresses(unlockHostsStr)
        val hostsSet = addressesRepository.getSavedAddresses(unlockHostsStr)
        hostsSet.add(domain)
        addressesRepository.saveAddresses(unlockHostsStr, hostsSet)
    }

    @Synchronized
    override fun addIpToPreferences(ip: String, unlockIPsStr: String) {
        val ipsSet = addressesRepository.getSavedAddresses(unlockIPsStr)
        ipsSet.add(ip)
        addressesRepository.saveAddresses(unlockIPsStr, ipsSet)
    }

    @Synchronized
    override fun replaceDomainInPreferences(
        domain: String,
        oldDomain: String,
        unlockHostsStr: String
    ) {
        val hostsSet = addressesRepository.getSavedAddresses(unlockHostsStr)
        hostsSet.remove(oldDomain)
        hostsSet.add(domain)
        addressesRepository.saveAddresses(unlockHostsStr, hostsSet)
    }

    @Synchronized
    override fun replaceIpInPreferences(ip: String, oldIp: String, unlockIPsStr: String) {
        val ipsSet = addressesRepository.getSavedAddresses(unlockIPsStr)
        ipsSet.remove(oldIp)
        ipsSet.add(ip)
        addressesRepository.saveAddresses(unlockIPsStr, ipsSet)
    }
}
