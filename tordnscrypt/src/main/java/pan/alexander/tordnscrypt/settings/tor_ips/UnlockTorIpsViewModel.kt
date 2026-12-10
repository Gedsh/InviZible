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

package pan.alexander.tordnscrypt.settings.tor_ips

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import pan.alexander.tordnscrypt.di.CoroutinesModule.Companion.DISPATCHER_IO
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsInteractor
import pan.alexander.tordnscrypt.domain.resources.ResourceRepository
import pan.alexander.tordnscrypt.domain.tor_ips.SiteInput
import pan.alexander.tordnscrypt.domain.tor_ips.TorIpsInteractor
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.settings.tor_ips.UnlockTorIpsFragment.DEVICE_VALUE
import javax.inject.Inject
import javax.inject.Named
import kotlin.time.Duration.Companion.milliseconds

private const val RESOLUTION_ATTEMPTS = 3
private const val RESOLUTION_RETRY_DELAY_MS = 500L

class UnlockTorIpsViewModel @Inject constructor(
    private val torIpsInteractor: TorIpsInteractor,
    private val dnsInteractor: dagger.Lazy<DnsInteractor>,
    @param:Named(DISPATCHER_IO) private val dispatcherIo: CoroutineDispatcher,
    private val exceptionHandler: CoroutineExceptionHandler,
    private val resourceRepository: dagger.Lazy<ResourceRepository>,
    context: Context
) : ViewModel() {
    private val applicationContext = context.applicationContext
    var deviceOrTether = ""
    var routeAllThroughTorDevice = false
    var routeAllThroughTorTether = false
    private var unlockHostsStr = ""
    private var unlockIPsStr = ""
    private var includeIPv6 = false
    private val domainIps = linkedSetOf<DomainIpEntity>()
    private val resolutionJobs = mutableMapOf<DomainIpEntity, Job>()
    private val resolutionSlots = Semaphore(1)
    private val mutableDomainIpLiveData = MutableLiveData<Set<DomainIpEntity>>()
    val domainIpLiveData: LiveData<Set<DomainIpEntity>> get() = mutableDomainIpLiveData

    fun defineAppropriatePreferenceKeys(deviceOrTether: String, routeAllThroughTorDevice: Boolean,
                                        routeAllThroughTorTether: Boolean) {
        this.deviceOrTether = deviceOrTether
        this.routeAllThroughTorDevice = routeAllThroughTorDevice
        this.routeAllThroughTorTether = routeAllThroughTorTether
        val bypass = if (deviceOrTether == DEVICE_VALUE) routeAllThroughTorDevice else routeAllThroughTorTether
        val prefix = if (bypass) "clearnet" else "unlock"
        val suffix = if (deviceOrTether == DEVICE_VALUE) "" else "Tether"
        unlockHostsStr = "${prefix}Hosts$suffix"
        unlockIPsStr = "${prefix}IPs$suffix"
    }

    fun getDomainIps(includeIPv6: Boolean) {
        this.includeIPv6 = includeIPv6 && deviceOrTether == DEVICE_VALUE
        resolutionJobs.values.forEach { it.cancel() }
        resolutionJobs.clear()
        domainIps.clear()
        domainIps.addAll(torIpsInteractor.getDomainIpsFromPreferences(unlockHostsStr, unlockIPsStr, ""))
        val jobs = domainIps.mapNotNull { createResolutionJob(it) }
        publish()
        jobs.forEach { it.start() }
    }

    fun submitEntry(input: String, oldEntry: DomainIpEntity?, includeIPv6: Boolean): Boolean {
        val normalized = SiteInput.normalize(input) ?: return false
        val entry = if (SiteInput.isIp(normalized)) IpEntity(normalized, "", oldEntry?.isActive ?: true)
            else DomainEntity(normalized, emptySet(), oldEntry?.isActive ?: true)
        if (oldEntry == entry) return true
        if (oldEntry is DomainEntity && SiteInput.normalize(oldEntry.domain) == normalized) return true
        if (oldEntry == null && domainIps.any { it == entry }) return true
        // Capture legacy routing before changing its hostname configuration.
        torIpsInteractor.getDomainIpsFromPreferences(unlockHostsStr, unlockIPsStr, "")
        if (oldEntry != null) {
            deleteDomainIpFromPreferences(oldEntry)
            resolutionJobs.remove(oldEntry)?.cancel()
            domainIps.remove(oldEntry)
        }
        when (entry) {
            is DomainEntity -> {
                torIpsInteractor.addDomainToPreferences(entry.domain, unlockHostsStr)
                torIpsInteractor.saveDomainActiveInPreferences(entry.domain, entry.isActive, unlockHostsStr)
            }
            is IpEntity -> {
                torIpsInteractor.addIpToPreferences(entry.ip, unlockIPsStr)
                torIpsInteractor.saveIpActiveInPreferences(entry.ip, entry.isActive, unlockIPsStr)
            }
        }
        addDomainIp(entry, includeIPv6)
        return true
    }

    fun addDomainIp(domainIp: DomainIpEntity, includeIPv6: Boolean) {
        this.includeIPv6 = includeIPv6 && deviceOrTether == DEVICE_VALUE
        resolutionJobs.remove(domainIp)?.cancel()
        domainIps.remove(domainIp)
        val entry = if (domainIp is DomainEntity) domainIp.copy(
            ips = domainIp.ips.filter { SiteInput.isIp(it) }.toSet(), isResolving = false
        ) else domainIp
        domainIps.add(entry)
        val job = createResolutionJob(entry)
        publish()
        saveDomainIps()
        job?.start()
    }

    fun removeDomainIp(domainIp: DomainIpEntity, includeIPv6: Boolean) {
        this.includeIPv6 = includeIPv6 && deviceOrTether == DEVICE_VALUE
        resolutionJobs.remove(domainIp)?.cancel()
        domainIps.remove(domainIp)
        publish()
        saveDomainIps()
    }

    private fun createResolutionJob(entry: DomainIpEntity): Job? {
        val valid = when (entry) {
            is DomainEntity -> SiteInput.isHostname(entry.domain)
            is IpEntity -> SiteInput.isIp(entry.ip)
        }
        if (!valid || !entry.isActive) return null
        val job = viewModelScope.launch(exceptionHandler, start = CoroutineStart.LAZY) {
            val resolved = try {
                when (entry) {
                    is DomainEntity -> resolveHostname(entry)
                    is IpEntity -> resolveIp(entry)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                entry
            }
            ensureActive()
            // Equality identifies the key; identity rejects a replaced version of that key.
            if (domainIps.none { it === entry }) return@launch
            val updated = if (resolved is DomainEntity) {
                val addresses = torIpsInteractor.saveResolvedAddresses(unlockHostsStr, resolved.domain,
                    if (resolved !== entry) resolved.ips else emptySet())
                resolved.copy(ips = addresses)
            } else resolved
            domainIps.remove(entry)
            domainIps.add(updated)
            resolutionJobs.remove(entry)
            publish()
            saveDomainIps()
        }
        resolutionJobs[entry] = job
        return job
    }

    private suspend fun resolveIp(entry: IpEntity): IpEntity = resolutionSlots.withPermit {
        runInterruptible(dispatcherIo) {
            entry.copy(domain = dnsInteractor.get().reverseResolve(entry.ip))
        }
    }

    private suspend fun resolveHostname(entry: DomainEntity): DomainEntity {
        val hostname = requireNotNull(SiteInput.normalize(entry.domain))
        repeat(RESOLUTION_ATTEMPTS) { attempt ->
            if (attempt > 0) delay((RESOLUTION_RETRY_DELAY_MS * attempt).milliseconds)
            val result = try {
                resolutionSlots.withPermit {
                    runInterruptible(dispatcherIo) {
                        dnsInteractor.get().resolveDomainWithResult(hostname, includeIPv6)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            val ips = result?.addresses.orEmpty().filter { SiteInput.isIp(it) }.toSet()
            if (result != null && result.failure == null && ips.isNotEmpty()) {
                return entry.copy(ips = ips)
            }
        }
        return entry
    }

    private fun publish() {
        mutableDomainIpLiveData.value = domainIps.map { entry ->
            when (entry) {
                is DomainEntity -> if (!SiteInput.isHostname(entry.domain)) {
                    entry.copy(ips = setOf(resourceRepository.get().getWrongIpString()), isResolving = false)
                } else if (entry.ips.isEmpty() && entry !in resolutionJobs) {
                    entry.copy(ips = setOf(resourceRepository.get().getNoAddressesString()), isResolving = false)
                } else entry.copy(isResolving = entry in resolutionJobs)
                is IpEntity -> if (!SiteInput.isIp(entry.ip)) {
                    entry.copy(domain = resourceRepository.get().getWrongIpString())
                } else entry.copy()
            }
        }.toSet()
    }

    fun saveDomainIps(): Boolean {
        if (unlockHostsStr.isEmpty()) return false
        val changed = torIpsInteractor.saveRoutingAddresses(unlockHostsStr, unlockIPsStr, includeIPv6)
        if (changed) ModulesStatus.getInstance().setIptablesRulesUpdateRequested(applicationContext, true)
        return changed
    }

    fun deleteDomainIpFromPreferences(domainIp: DomainIpEntity) =
        torIpsInteractor.deleteDomainIpFromPreferences(domainIp, unlockHostsStr, unlockIPsStr)

    fun saveDomainActiveInPreferences(oldDomain: String, active: Boolean) =
        torIpsInteractor.saveDomainActiveInPreferences(oldDomain, active, unlockHostsStr)

    fun saveIpActiveInPreferences(oldIp: String, active: Boolean) =
        torIpsInteractor.saveIpActiveInPreferences(oldIp, active, unlockIPsStr)
}
