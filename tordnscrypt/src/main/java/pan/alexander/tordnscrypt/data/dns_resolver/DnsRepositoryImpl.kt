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

package pan.alexander.tordnscrypt.data.dns_resolver

import pan.alexander.tordnscrypt.utils.dns.Record
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsRepository
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsFailure
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsResolutionResult
import java.io.IOException
import javax.inject.Inject

class DnsRepositoryImpl @Inject constructor(
    private val dnsDataSource: DnsDataSource
) : DnsRepository {

    override fun resolveDomainUDP(
        domain: String,
        includeIPv6: Boolean,
        port: Int,
        timeout: Int
    ): DnsResolutionResult {
        return resolveDomain(domain, includeIPv6) { name, type ->
            dnsDataSource.resolveDomainUDP(name, type, port, timeout)
        }
    }

    override fun resolveDomainDOH(
        domain: String,
        includeIPv6: Boolean,
        timeout: Int
    ): DnsResolutionResult {
        return resolveDomain(domain, includeIPv6) { name, type ->
            dnsDataSource.resolveDomainDOH(name, type, timeout)
        }
    }

    private fun resolveDomain(
        domain: String,
        includeIPv6: Boolean,
        query: (String, Int) -> Array<Record>?
    ): DnsResolutionResult {
        val addresses = HashSet<String>()
        var failure: DnsFailure? = null
        fun lookup(type: Int): Array<Record> = try {
            query(domain, type) ?: emptyArray()
        } catch (e: IOException) {
            if (Thread.currentThread().isInterrupted) throw e
            if (failure == null) failure = DnsFailure(e.message ?: "DNS lookup failed", e)
            emptyArray()
        }

        val records = if (includeIPv6) lookup(Record.TYPE_A) + lookup(Record.TYPE_AAAA)
                      else lookup(Record.TYPE_A)
        records.forEach {
            if (isRecordValid(it)) {
                when {
                    it.isA || it.isAAAA -> addresses.add(it.value.trim())
                    it.isCname -> {
                        val alias = resolveDomain("https://${it.value}", includeIPv6, query)
                        addresses.addAll(alias.addresses)
                        if (failure == null) failure = alias.failure
                    }
                }
            }
        }
        return DnsResolutionResult(addresses, failure)
    }

    override fun reverseResolveDomainUDP(ip: String, port: Int, timeout: Int): String {
        return dnsDataSource.reverseResolveUDP(ip, port, timeout)
            ?.getOrNull(0)?.value ?: ""
    }

    override fun reverseResolveDomainDOH(ip: String, timeout: Int): String {
        return dnsDataSource.reverseResolveDOH(ip, timeout)
            ?.getOrNull(0)?.value ?: ""
    }

    private fun isRecordValid(record: Record?): Boolean {
        return record?.value != null && record.value.isNotEmpty() && !record.isExpired
    }
}
