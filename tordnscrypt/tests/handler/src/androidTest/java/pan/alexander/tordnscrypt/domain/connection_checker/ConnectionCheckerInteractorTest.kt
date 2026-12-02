package pan.alexander.tordnscrypt.domain.connection_checker

import android.content.Context
import android.content.ContextWrapper
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsRepository
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.settings.PathVars
import pan.alexander.tordnscrypt.utils.enums.ModuleState
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.DNSCRYPT_BOOTSTRAP_RESOLVERS
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.USE_PROXY_NON_TOR
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

/** Exercises real probe selection and listener delivery without external network traffic. */
@RunWith(AndroidJUnit4::class)
class ConnectionCheckerInteractorTest {
    private class Repository : ConnectionCheckerRepository {
        val attempts = mutableListOf<String>()
        var probe: (String) -> Boolean = { false }
        var httpCalls = 0
        override fun checkInternetAvailableOverSocks(
            ip: String, port: Int, proxyAddress: String, proxyPort: Int,
            proxyUser: String, proxyPass: String
        ): Boolean {
            assertEquals(53, port)
            assertEquals("", proxyAddress)
            assertEquals(0, proxyPort)
            assertEquals("", proxyUser)
            assertEquals("", proxyPass)
            attempts.add(ip)
            return probe(ip)
        }
        override fun checkInternetAvailableOverHttp(
            site: String, proxyAddress: String, proxyPort: Int,
            proxyUser: String, proxyPass: String
        ): Boolean {
            httpCalls++
            return true
        }
        override fun checkNetworkAvailable() = true
        override fun isCaptivePortalOnWiFiDetected() = false
    }

    private class Fixture(fallbacks: String = "192.0.2.1, 2001:db8::1") : AutoCloseable {
        private val target = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = target.getSharedPreferences("direct-probe-regression", Context.MODE_PRIVATE)
        private val context = object : ContextWrapper(target) {
            override fun getSharedPreferences(name: String?, mode: Int) = preferences
            override fun getSystemService(name: String): Any? =
                if (name == Context.CONNECTIVITY_SERVICE) null else super.getSystemService(name)
        }
        private val status = ModulesStatus.getInstance()
        private val savedMode = status.mode
        private val savedTor = status.torState
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = Repository()
        val dnsQueries = mutableListOf<Boolean>()
        var dnsResult = setOf("192.0.2.99")
        private val dns = Proxy.newProxyInstance(DnsRepository::class.java.classLoader,
            arrayOf(DnsRepository::class.java)) { _, method, args ->
            assertEquals("resolveDomainUDP", method.name)
            val includeIPv6 = args[1] as Boolean
            dnsQueries.add(includeIPv6)
            // Model a valid A response followed by a failed AAAA lookup in the repository.
            if (includeIPv6) throw SocketTimeoutException("AAAA timed out after A succeeded")
            dnsResult
        } as DnsRepository
        val checker: ConnectionCheckerInteractorImpl

        init {
            preferences.edit(commit = true) {
                clear()
                putString(DNSCRYPT_BOOTSTRAP_RESOLVERS, fallbacks)
            }
            status.mode = OperationMode.VPN_MODE
            status.setTorState(ModuleState.STOPPED)
            val constructor = PathVars::class.java.getDeclaredConstructor(Context::class.java)
                .apply { isAccessible = true }
            checker = ConnectionCheckerInteractorImpl(repository, constructor.newInstance(context),
                scope, dns, preferences, context)
        }

        fun rootMode() { status.mode = OperationMode.ROOT_MODE }
        fun torRunning() { status.setTorState(ModuleState.RUNNING) }
        fun assertDnsCalls(count: Int) = assertEquals(count, dnsQueries.size)

        suspend fun round(networkDns: List<String> = emptyList()): Boolean =
            suspendCoroutineUninterceptedOrReturn { continuation ->
                val method = checker.javaClass.getDeclaredMethod("checkDirectConnection",
                    List::class.java, Continuation::class.java).apply { isAccessible = true }
                try {
                    method.invoke(checker, networkDns, continuation)
                } catch (error: InvocationTargetException) {
                    throw error.targetException
                }
            }

        fun assertNotification(expected: Boolean = true) {
            val completed = CountDownLatch(1)
            val results = mutableListOf<Boolean>()
            val listener = object : OnInternetConnectionCheckedListener {
                override fun onConnectionChecked(available: Boolean) {
                    results.add(available)
                    completed.countDown()
                }
                override fun isActive() = true
            }
            checker.addListener(listener)
            try {
                checker.checkInternetConnection()
                assertTrue("Connection check did not notify in time",
                    completed.await(5, TimeUnit.SECONDS))
                assertEquals(listOf(expected), results)
                assertEquals(expected, checker.getInternetConnectionResult())
            } finally {
                checker.removeListener(listener)
            }
        }

        override fun close() {
            runBlocking { scope.coroutineContext.job.cancelAndJoin() }
            status.mode = savedMode
            status.setTorState(savedTor)
            preferences.edit(commit = true) { clear() }
        }
    }

    @Test fun failedIpv4FallsBackWithoutPublishingOffline() {
        Fixture().use { fixture ->
            fixture.repository.probe = {
                if (fixture.repository.attempts.size == 1) throw ConnectException("unreachable")
                true
            }
            fixture.assertNotification()
            assertEquals(listOf("192.0.2.1", "2001:db8::1"), fixture.repository.attempts)
        }
    }

    @Test fun ipv4SuccessDoesNotProbeIpv6() = runBlocking {
        Fixture().use { fixture ->
            fixture.repository.probe = { true }
            assertTrue(fixture.round())
            assertEquals(listOf("192.0.2.1"), fixture.repository.attempts)
        }
    }

    @Test fun falseAndTimeoutBothPermitIpv6Fallback() = runBlocking {
        for (timeout in listOf(false, true)) {
            Fixture().use { fixture ->
                fixture.repository.probe = {
                    if (it.contains(':')) true
                    else if (timeout) throw SocketTimeoutException("timeout") else false
                }
                assertTrue(fixture.round())
                assertEquals(listOf("192.0.2.1", "2001:db8::1"), fixture.repository.attempts)
            }
        }
    }

    @Test fun singleFamilyMakesOnlyOneAttempt() = runBlocking {
        for (address in listOf("192.0.2.1", "2001:db8::1")) {
            Fixture(address).use { fixture ->
                fixture.repository.probe = { true }
                assertTrue(fixture.round())
                assertEquals(listOf(address), fixture.repository.attempts)
            }
        }
    }

    @Test fun failedRoundsRotateDistinctCandidatesWithNetworkDnsFirst() = runBlocking {
        Fixture("192.0.2.1, 192.0.2.2, 2001:db8::1, 2001:db8::2").use { fixture ->
            val networkDns = listOf("2001:db8::1", "192.0.2.1", "192.0.2.1")
            repeat(3) { assertFalse(fixture.round(networkDns)) }
            assertEquals(listOf("192.0.2.1", "2001:db8::1", "192.0.2.2", "2001:db8::2",
                "192.0.2.1", "2001:db8::1"), fixture.repository.attempts)
        }
    }

    @Test fun allExceptionsPreserveFailureAndRotateNextRound() = runBlocking {
        Fixture("192.0.2.1, 192.0.2.2, 2001:db8::1, 2001:db8::2").use { fixture ->
            val failure = ConnectException("unreachable")
            fixture.repository.probe = { throw failure }
            repeat(2) {
                try {
                    fixture.round()
                    throw AssertionError("Expected the outer loop's existing error/backoff path")
                } catch (error: IOException) {
                    assertSame(failure, error)
                }
            }
            assertEquals(listOf("192.0.2.1", "2001:db8::1", "192.0.2.2", "2001:db8::2"),
                fixture.repository.attempts)
        }
    }

    @Test fun rootModeRemainsIpv4Only() = runBlocking {
        Fixture().use { fixture ->
            fixture.rootMode()
            assertFalse(fixture.round())
            assertEquals(listOf("192.0.2.1"), fixture.repository.attempts)
        }
    }

    @Test fun cancellationDoesNotStartFallback() = runBlocking {
        Fixture().use { fixture ->
            fixture.repository.probe = { throw CancellationException("cancelled") }
            try {
                fixture.round()
                throw AssertionError("Expected cancellation")
            } catch (_: CancellationException) {
                assertEquals(listOf("192.0.2.1"), fixture.repository.attempts)
            }
        }
    }

    @Test fun externalProxyStillUsesHttpProbeOnly() {
        Fixture().use { fixture ->
            fixture.preferences.edit(commit = true) { putBoolean(USE_PROXY_NON_TOR, true) }
            fixture.assertNotification()
            assertTrue(fixture.repository.attempts.isEmpty())
            assertEquals(1, fixture.repository.httpCalls)
            fixture.assertDnsCalls(0)
        }
    }

    @Test fun torAResponseDoesNotWaitForAaaa() {
        Fixture().use { fixture ->
            fixture.torRunning()
            fixture.assertNotification()
            assertTrue(fixture.repository.attempts.isEmpty())
            assertEquals(0, fixture.repository.httpCalls)
            fixture.assertDnsCalls(1)
            assertEquals(listOf(false), fixture.dnsQueries)
        }
    }

    @Test fun emptyTorAResponseIsUnavailable() {
        Fixture().use { fixture ->
            fixture.torRunning()
            fixture.dnsResult = emptySet()
            fixture.assertNotification(false)
            assertEquals(listOf(false), fixture.dnsQueries)
            assertTrue(fixture.repository.attempts.isEmpty())
            assertEquals(0, fixture.repository.httpCalls)
        }
    }
}
