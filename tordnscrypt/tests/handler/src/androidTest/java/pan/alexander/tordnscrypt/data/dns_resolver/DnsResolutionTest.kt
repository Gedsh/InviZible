package pan.alexander.tordnscrypt.data.dns_resolver

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.ObsoleteCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsInteractorImpl
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsResolutionResult
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.settings.PathVars
import pan.alexander.tordnscrypt.settings.tor_ips.DomainEntity
import pan.alexander.tordnscrypt.utils.enums.ModuleState.RUNNING
import pan.alexander.tordnscrypt.utils.enums.ModuleState.STOPPED
import pan.alexander.tordnscrypt.utils.dns.DohResolver
import pan.alexander.tordnscrypt.utils.dns.Domain
import pan.alexander.tordnscrypt.utils.dns.Record
import pan.alexander.tordnscrypt.utils.dns.UdpResolver
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class DnsResolutionTest {
    private class Fixture {
        val answers = mutableMapOf<Int, Array<Record>>()
        val failures = mutableSetOf<Int>()
        val failuresRemaining = mutableMapOf<Int, Int>()
        val exceptions = mutableMapOf<Int, Throwable>()
        val hostFailures = mutableMapOf<String, Set<Int>>()
        val aliases = mutableMapOf<String, String>()
        val attempts = mutableListOf<Int>()
        private fun resolve(type: Int, domain: Domain): Array<Record>? {
            attempts.add(type)
            exceptions[type]?.let { throw it }
            val remaining = failuresRemaining[type] ?: 0
            if (remaining > 0) {
                failuresRemaining[type] = remaining - 1
                throw IOException("Simulated transient DNS failure: $type")
            }
            if (type in failures || type in (hostFailures[domain.domain] ?: emptySet())) {
                throw IOException("Simulated DNS server failure: $type")
            }
            aliases[domain.domain]?.let {
                return if (type == Record.TYPE_A) arrayOf(Record(it, Record.TYPE_CNAME, 60)) else answers[type]
            }
            return answers[type]
        }

        val source = DnsDataSourceImpl(
            object : DnsDataSourceImpl.UdpResolverFactory {
                override fun createUdpResolver(domain: String, port: Int, type: Int, timeout: Int) =
                    object : UdpResolver(domain, port, type, timeout) {
                        override fun resolve(domain: Domain): Array<Record>? = resolve(type, domain)
                    }
            },
            object : DnsDataSourceImpl.DohResolverFactory {
                override fun createDohResolver(domain: String, type: Int, timeout: Int) =
                    object : DohResolver(domain, type, timeout) {
                        override fun resolve(domain: Domain): Array<Record>? = resolve(type, domain)
                    }
            }
        )
        val repository = DnsRepositoryImpl(source)

        fun lookup(doh: Boolean, includeIPv6: Boolean = true): DnsResolutionResult =
            if (doh) repository.resolveDomainDOH("https://example.com", includeIPv6, 1)
            else repository.resolveDomainUDP("https://example.com", includeIPv6, 5354, 1)
    }

    @Test fun ipv4AnswersRetainIpv6Failure() {
        for (doh in listOf(false, true)) {
            val f = Fixture()
            f.answers[Record.TYPE_A] = arrayOf(Record("192.0.2.1", Record.TYPE_A, 60))
            f.failures.add(Record.TYPE_AAAA)
            val result = f.lookup(doh)
            assertEquals(setOf("192.0.2.1"), result.addresses)
            assertTrue(result.failure?.cause is IOException)
            assertEquals(listOf(Record.TYPE_A, Record.TYPE_AAAA), f.attempts)
        }
    }

    @Test fun ipv6AnswersRetainIpv4Failure() {
        for (doh in listOf(false, true)) {
            val f = Fixture()
            f.answers[Record.TYPE_AAAA] = arrayOf(Record("2001:db8::1", Record.TYPE_AAAA, 60))
            f.failures.add(Record.TYPE_A)
            val result = f.lookup(doh)
            assertEquals(setOf("2001:db8::1"), result.addresses)
            assertTrue(result.failure?.cause is IOException)
            assertEquals(listOf(Record.TYPE_A, Record.TYPE_AAAA), f.attempts)
        }
    }

    @Test fun emptyAnswersDoNotHideOtherFamilyFailure() {
        for (doh in listOf(false, true)) {
            for (type in listOf(Record.TYPE_A, Record.TYPE_AAAA)) {
                val f = Fixture()
                f.failures.add(type)
                val result = f.lookup(doh)
                assertTrue(result.addresses.isEmpty())
                assertNotNull(result.failure)
            }
        }
    }

    @Test fun validEmptyResponsesHaveNoFailure() {
        for (doh in listOf(false, true)) {
            assertEquals(DnsResolutionResult(emptySet()), Fixture().lookup(doh))
        }
    }

    @Test fun successfulFamiliesAreCombinedWithoutFailure() {
        for (doh in listOf(false, true)) {
            val f = Fixture()
            f.answers[Record.TYPE_A] = arrayOf(Record("192.0.2.1", Record.TYPE_A, 60))
            f.answers[Record.TYPE_AAAA] = arrayOf(Record("2001:db8::1", Record.TYPE_AAAA, 60))
            assertEquals(DnsResolutionResult(setOf("192.0.2.1", "2001:db8::1")), f.lookup(doh))
        }
    }

    @Test fun ipv4OnlyDoesNotQueryIpv6OrHideFailure() {
        for (doh in listOf(false, true)) {
            val f = Fixture()
            f.failures.add(Record.TYPE_A)
            assertNotNull(f.lookup(doh, false).failure)
            assertEquals(listOf(Record.TYPE_A), f.attempts)
        }
    }

    @Test fun bothFamilyFailuresAreReported() {
        for (doh in listOf(false, true)) {
            val f = Fixture()
            f.failures.addAll(listOf(Record.TYPE_A, Record.TYPE_AAAA))
            val result = f.lookup(doh)
            assertTrue(result.addresses.isEmpty())
            assertNotNull(result.failure)
        }
    }

    @Test fun cnameChildRetainsAddressesAndFailure() {
        for (doh in listOf(false, true)) {
            val f = Fixture()
            f.aliases["example.com"] = "target.example"
            f.hostFailures["target.example"] = setOf(Record.TYPE_AAAA)
            f.answers[Record.TYPE_A] = arrayOf(Record("192.0.2.1", Record.TYPE_A, 60))
            val result = f.lookup(doh)
            assertEquals(setOf("192.0.2.1"), result.addresses)
            assertNotNull(result.failure)
        }
    }

    @Test fun failedCnameDoesNotDiscardOtherAddresses() {
        for (doh in listOf(false, true)) {
            val f = Fixture()
            f.aliases["example.com"] = "target.example"
            f.hostFailures["target.example"] = setOf(Record.TYPE_A, Record.TYPE_AAAA)
            f.answers[Record.TYPE_AAAA] = arrayOf(Record("2001:db8::1", Record.TYPE_AAAA, 60))
            val result = f.lookup(doh)
            assertEquals(setOf("2001:db8::1"), result.addresses)
            assertNotNull(result.failure)
        }
    }

    @Test fun dataSourcePerformsOnlyTheRequestedQuery() {
        for (doh in listOf(false, true)) {
            val f = Fixture()
            if (doh) f.source.resolveDomainDOH("https://example.com", Record.TYPE_AAAA, 1)
            else f.source.resolveDomainUDP("https://example.com", Record.TYPE_AAAA, 5354, 1)
            assertEquals(listOf(Record.TYPE_AAAA), f.attempts)
            f.failures.add(Record.TYPE_A)
            assertThrows(IOException::class.java) {
                if (doh) f.source.resolveDomainDOH("https://example.com", Record.TYPE_A, 1)
                else f.source.resolveDomainUDP("https://example.com", Record.TYPE_A, 5354, 1)
            }
        }
    }

    @Test fun cancellationIsNotConvertedToResolutionFailure() {
        val f = Fixture()
        f.exceptions[Record.TYPE_A] = CancellationException()
        assertThrows(CancellationException::class.java) { f.lookup(false) }
        assertEquals(listOf(Record.TYPE_A), f.attempts)
    }

    @Test fun interruptionIsNotConvertedToResolutionFailure() {
        val f = Fixture()
        f.failures.add(Record.TYPE_A)
        val failure = AtomicReference<Throwable>()
        val thread = Thread {
            Thread.currentThread().interrupt()
            try {
                f.lookup(false)
            } catch (e: Throwable) {
                failure.set(e)
            }
        }
        thread.start()
        thread.join(2_000)
        assertFalse(thread.isAlive)
        assertTrue(failure.get() is IOException)
        assertEquals(listOf(Record.TYPE_A), f.attempts)
    }

    @Test fun interactorSeparatesUsableAddressesFromFullResult() {
        withInteractor { f, interactor ->
            f.answers[Record.TYPE_A] = arrayOf(Record("192.0.2.1", Record.TYPE_A, 60))
            f.failures.add(Record.TYPE_AAAA)
            assertEquals(setOf("192.0.2.1"), interactor.resolveDomain("https://example.com", true))
            val result = interactor.resolveDomainWithResult("https://example.com", true)
            assertEquals(setOf("192.0.2.1"), result.addresses)
            assertNotNull(result.failure)
        }
    }

    @Test fun interactorReportsFailureWhenNoAddressesAreUsable() {
        withInteractor { f, interactor ->
            f.failures.addAll(listOf(Record.TYPE_A, Record.TYPE_AAAA))
            assertThrows(IOException::class.java) { interactor.resolveDomain("https://example.com", true) }
            assertNotNull(interactor.resolveDomainWithResult("https://example.com", true).failure)
        }
    }

    @OptIn(ObsoleteCoroutinesApi::class)
    @Test fun routingRefreshRetainsExistingAddressesAfterPartialFailures() {
        withInteractor { f, interactor ->
            for (failedType in listOf(Record.TYPE_A, Record.TYPE_AAAA)) {
                f.attempts.clear()
                f.failures.clear()
                f.failures.add(failedType)
                f.answers[Record.TYPE_A] = arrayOf(Record("192.0.2.1", Record.TYPE_A, 60))
                f.answers[Record.TYPE_AAAA] = arrayOf(Record("2001:db8::1", Record.TYPE_AAAA, 60))
                val original = DomainEntity("https://example.com", setOf("192.0.2.10", "2001:db8::10"), false)
                val result = runBlocking {
                    withTimeout(5_000) { interactor.resolveDomainOrIp(setOf(original), true, 1) }
                }.single() as DomainEntity
                assertEquals(original.ips, result.ips)
                assertFalse(result.isActive)
                assertEquals(listOf(Record.TYPE_A, Record.TYPE_AAAA, Record.TYPE_A, Record.TYPE_AAAA), f.attempts)
            }
        }
    }

    @OptIn(ObsoleteCoroutinesApi::class)
    @Test fun routingRefreshAcceptsCompleteResultsAfterRetry() {
        withInteractor { f, interactor ->
            f.failuresRemaining[Record.TYPE_AAAA] = 1
            f.answers[Record.TYPE_A] = arrayOf(Record("192.0.2.1", Record.TYPE_A, 60))
            f.answers[Record.TYPE_AAAA] = arrayOf(Record("2001:db8::1", Record.TYPE_AAAA, 60))
            val original = DomainEntity("https://example.com", setOf("192.0.2.10", "2001:db8::10"), true)
            val result = runBlocking {
                withTimeout(5_000) { interactor.resolveDomainOrIp(setOf(original), true, 1) }
            }.single() as DomainEntity
            assertEquals(setOf("192.0.2.1", "2001:db8::1"), result.ips)
            assertTrue(result.isActive)
            assertEquals(listOf(Record.TYPE_A, Record.TYPE_AAAA, Record.TYPE_A, Record.TYPE_AAAA), f.attempts)
        }
    }

    private fun withInteractor(check: (Fixture, DnsInteractorImpl) -> Unit) {
        val status = ModulesStatus.getInstance()
        val dnsState = status.dnsCryptState
        val torState = status.torState
        val dnsReady = status.isDnsCryptReady
        val torReady = status.isTorReady
        try {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val pathVars = PathVars::class.java.getDeclaredConstructor(Context::class.java)
                .apply { isAccessible = true }.newInstance(context)
            for (route in 0..2) {
                status.setDnsCryptState(if (route == 0) RUNNING else STOPPED)
                status.setTorState(if (route == 1) RUNNING else STOPPED)
                status.isDnsCryptReady = true
                status.isTorReady = true
                val f = Fixture()
                check(f, DnsInteractorImpl(pathVars, f.repository))
            }
        } finally {
            status.setDnsCryptState(dnsState)
            status.setTorState(torState)
            status.isDnsCryptReady = dnsReady
            status.isTorReady = torReady
        }
    }
}
