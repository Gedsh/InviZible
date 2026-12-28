package pan.alexander.tordnscrypt.domain.connection_checker

import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.net.Network
import android.os.Parcel
import android.os.SystemClock
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsRepository
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.modules.ModulesService
import pan.alexander.tordnscrypt.modules.ModulesReceiver
import pan.alexander.tordnscrypt.modules.ModulesStateLoop
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import pan.alexander.tordnscrypt.settings.PathVars
import pan.alexander.tordnscrypt.tor_fragment.TorFragmentPresenter
import pan.alexander.tordnscrypt.tor_fragment.TorFragmentView
import pan.alexander.tordnscrypt.domain.log_reader.LogDataModel
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.utils.enums.ModuleState
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.DNSCRYPT_BOOTSTRAP_RESOLVERS
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.USE_PROXY_NON_TOR
import java.io.IOException
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsResolutionResult
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsFailure
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import pan.alexander.tordnscrypt.utils.TestCoroutineClock as Clock

/** Exercises real probe selection and listener delivery without external network traffic. */
@RunWith(AndroidJUnit4::class)
class ConnectionCheckerInteractorTest {
    private class Repository : ConnectionCheckerRepository {
        val attempts = mutableListOf<String>()
        var probe: (String) -> Boolean = { false }
        var httpCalls = 0
        var networkAvailable = true
        var networkCheck: (() -> Unit)? = null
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
        override fun checkNetworkAvailable(): Boolean {
            networkCheck?.invoke()
            return networkAvailable
        }
        override fun isCaptivePortalOnWiFiDetected() = false
    }

    private class Fixture(fallbacks: String = "192.0.2.1, 2001:db8::1",
                          private val dispatcher: CoroutineDispatcher = Dispatchers.IO) : AutoCloseable {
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
        private val savedDnsCrypt = status.dnsCryptState
        private val savedItpd = status.itpdState
        private val savedItpdReady = status.isItpdReady
        private val firewallStateField = ModulesStatus::class.java.getDeclaredField("firewallState")
            .apply { isAccessible = true }
        private val savedFirewall = status.firewallState
        private val savedReady = status.isTorReady
        private val savedInteractive = status.isDeviceInteractive
        private val savedSystemDnsAllowed = status.isSystemDNSAllowed
        private val savedRulesUpdateRequested = ModulesStatus::class.java
            .getDeclaredMethod("isIptablesRulesUpdateRequested")
            .apply { isAccessible = true }.invoke(status) as Boolean
        private val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val repository = Repository()
        val dnsQueries = mutableListOf<Boolean>()
        var dnsResult = setOf("192.0.2.99")
        var dnsFailure: DnsFailure? = null
        var dnsProbe: (() -> Unit)? = null
        private val dns = Proxy.newProxyInstance(DnsRepository::class.java.classLoader,
            arrayOf(DnsRepository::class.java)) { _, method, args ->
            assertEquals("resolveDomainUDP", method.name)
            val includeIPv6 = args[1] as Boolean
            dnsQueries.add(includeIPv6)
            dnsProbe?.invoke()
            // Model a valid A response followed by a failed AAAA lookup in the repository.
            if (includeIPv6) throw SocketTimeoutException("AAAA timed out after A succeeded")
            DnsResolutionResult(dnsResult, dnsFailure)
        } as DnsRepository
        val checker: ConnectionCheckerInteractorImpl

        init {
            preferences.edit(commit = true) {
                clear()
                putString(DNSCRYPT_BOOTSTRAP_RESOLVERS, fallbacks)
            }
            status.mode = OperationMode.VPN_MODE
            status.setTorState(ModuleState.STOPPED)
            status.isTorReady = false
            status.isDeviceInteractive = false
            val constructor = PathVars::class.java.getDeclaredConstructor(Context::class.java)
                .apply { isAccessible = true }
            checker = ConnectionCheckerInteractorImpl(repository, constructor.newInstance(context),
                scope, dns, preferences, context)
        }

        fun rootMode() { status.mode = OperationMode.ROOT_MODE }
        fun torRunning() { status.setTorState(ModuleState.RUNNING) }
        fun availableNetwork() {
            val receiver = ModulesReceiver(null, dagger.Lazy { preferences },
                dagger.Lazy { checker }, null, null, null, null, null, null, null, null)
            ModulesReceiver::class.java.getDeclaredField("context").apply {
                isAccessible = true
            }.set(receiver, context)
            val callback = ModulesReceiver::class.java.getDeclaredMethod(
                "createNetworkCallback", ConnectivityManager::class.java, Boolean::class.javaPrimitiveType
            ).apply { isAccessible = true }.invoke(receiver, null, false) as ConnectivityManager.NetworkCallback
            val parcel = Parcel.obtain()
            val network = try {
                parcel.writeInt(60000)
                parcel.writeInt(0)
                parcel.setDataPosition(0)
                Network.CREATOR.createFromParcel(parcel)
            } finally {
                parcel.recycle()
            }
            InstrumentationRegistry.getInstrumentation().runOnMainSync { callback.onAvailable(network) }
        }
        fun screen(on: Boolean) {
            status.isDeviceInteractive = on
            checker.onInteractiveStateChanged()
        }
        fun assertDnsCalls(count: Int) = assertEquals(count, dnsQueries.size)

        private var firewallState = ModuleState.STOPPED
        private val stateLoop by lazy {
            val service = ModulesService().apply {
                android.content.ContextWrapper::class.java.getDeclaredMethod(
                    "attachBaseContext", Context::class.java
                ).apply { isAccessible = true }.invoke(this, context)
                internetCheckerInteractor = dagger.Lazy { checker }
            }
            ModulesStateLoop::class.java.getDeclaredConstructor(ModulesService::class.java)
                .apply { isAccessible = true }.newInstance(service).apply {
                    torInteractor = null
                    itpdInteractor = null
                    handler = null
                    val preferences = Proxy.newProxyInstance(
                        PreferenceRepository::class.java.classLoader,
                        arrayOf(PreferenceRepository::class.java)
                    ) { _, method, _ ->
                        assertTrue(method.name.startsWith("set"))
                        null
                    } as PreferenceRepository
                    preferenceRepository = dagger.Lazy { preferences }
                    for ((name, state) in mapOf(
                        "savedDNSCryptState" to status.dnsCryptState,
                        "savedTorState" to ModuleState.RUNNING,
                        "savedItpdState" to ModuleState.STOPPED,
                        "savedFirewallState" to firewallState
                    )) {
                        ModulesStateLoop::class.java.getDeclaredField(name)
                            .apply { isAccessible = true }.set(this, state)
                    }
                }
        }

        fun updateTorState(state: ModuleState, dnsCryptState: ModuleState = ModuleState.RUNNING,
                           firewallState: ModuleState = ModuleState.STOPPED,
                           itpdState: ModuleState = ModuleState.STOPPED,
                           rulesUpdateBlocked: Boolean = false) {
            this.firewallState = firewallState
            status.setDnsCryptState(dnsCryptState)
            status.setTorState(state)
            status.setItpdState(itpdState)
            firewallStateField.set(status, firewallState)
            status.isSystemDNSAllowed = false
            status.setIptablesRulesUpdateRequested(false)
            ModulesStateLoop::class.java.getDeclaredField("iptablesUpdateTemporaryBlocked")
                .apply { isAccessible = true }.setBoolean(stateLoop, rulesUpdateBlocked)
            ModulesStateLoop::class.java.getDeclaredMethod(
                "updateIptablesRules", ModuleState::class.java, ModuleState::class.java,
                ModuleState::class.java, ModuleState::class.java, OperationMode::class.java,
                Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType
            ).apply { isAccessible = true }.invoke(
                stateLoop, dnsCryptState, state, itpdState, firewallState,
                OperationMode.PROXY_MODE, false, false
            )
        }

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
            if (dispatcher is Clock) {
                scope.coroutineContext.job.cancel()
                dispatcher.runCurrent()
            }
            runBlocking { scope.coroutineContext.job.cancelAndJoin() }
            status.mode = savedMode
            status.setTorState(savedTor)
            status.setDnsCryptState(savedDnsCrypt)
            status.setItpdState(savedItpd)
            status.isItpdReady = savedItpdReady
            firewallStateField.set(status, savedFirewall)
            status.isTorReady = savedReady
            status.isDeviceInteractive = savedInteractive
            status.isSystemDNSAllowed = savedSystemDnsAllowed
            status.setIptablesRulesUpdateRequested(savedRulesUpdateRequested)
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

    @Test fun failedTorResolutionIsUnavailable() {
        Fixture().use { fixture ->
            fixture.torRunning()
            fixture.dnsResult = emptySet()
            fixture.dnsFailure = DnsFailure("DNS server failure", IOException("SERVFAIL"))
            fixture.assertNotification(false)
            assertEquals(listOf(false), fixture.dnsQueries)
        }
    }

    @Test fun partialTorResolutionWithAddressesRemainsAvailable() {
        Fixture().use { fixture ->
            fixture.torRunning()
            fixture.dnsFailure = DnsFailure("CNAME lookup failed", IOException("SERVFAIL"))
            fixture.assertNotification()
            assertEquals(listOf(false), fixture.dnsQueries)
        }
    }

    @Test fun torRecoveryRequiresAFreshFailure() = runBlocking {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.torRunning()
            f.dnsResult = emptySet()
            f.checker.setInternetConnectionResult(true)
            val confirmed = async(clock) { f.checker.confirmTorConnectionFailure() }
            clock.runCurrent()
            assertTrue(confirmed.await())
            f.assertDnsCalls(1)
        }
    }

    @Test fun successfulTorConfirmationPreventsRecovery() = runBlocking {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.torRunning()
            val confirmed = async(clock) { f.checker.confirmTorConnectionFailure() }
            clock.runCurrent()
            assertFalse(confirmed.await())
            f.assertDnsCalls(1)
        }
    }

    @Test fun torConfirmationWakesBackoff() = runBlocking {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.torRunning()
            f.dnsResult = emptySet()
            f.checker.checkInternetConnection()
            clock.runCurrent()
            clock.advanceBy(80_000)
            assertEquals(80_000L, clock.nextDelay())
            val calls = f.dnsQueries.size
            val confirmed = async(clock) { f.checker.confirmTorConnectionFailure() }
            clock.runCurrent()
            assertTrue(confirmed.await())
            f.assertDnsCalls(calls + 1)
        }
    }

    @Test fun networkOrTorChangesInvalidateConfirmation() = runBlocking {
        for (change in 0..2) {
            val clock = Clock()
            Fixture("192.0.2.1", clock).use { f ->
                f.torRunning()
                f.dnsResult = emptySet()
                f.dnsProbe = {
                    f.dnsProbe = null
                    when (change) {
                        0 -> f.checker.onNetworkChanged()
                        1 -> ModulesStatus.getInstance().setTorState(ModuleState.STOPPED)
                        2 -> ModulesStatus.getInstance().isTorReady = true
                    }
                }
                val confirmed = async(clock) { f.checker.confirmTorConnectionFailure() }
                clock.runCurrent()
                assertFalse(confirmed.await())
                assertTrue(f.dnsQueries.isNotEmpty())
            }
        }
    }

    @Test fun networkChangeAfterResultCommitInvalidatesConfirmation() = runBlocking {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.torRunning()
            f.dnsResult = emptySet()
            f.dnsProbe = {
                f.dnsProbe = null
                clock.dispatch(kotlin.coroutines.EmptyCoroutineContext, Runnable { f.checker.onNetworkChanged() })
            }
            val confirmed = async(clock) { f.checker.confirmTorConnectionFailure() }
            clock.runCurrent()
            assertFalse(confirmed.await())
            assertTrue(f.dnsQueries.isNotEmpty())
        }
    }

    @Test fun finalNetworkLookupInvalidatesConfirmation() = runBlocking {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.torRunning()
            f.dnsResult = emptySet()
            var finalLookups = 0
            f.dnsProbe = {
                f.repository.networkCheck = {
                    f.repository.networkCheck = null
                    finalLookups++
                    f.checker.onNetworkChanged()
                }
            }
            val confirmed = async(clock) { f.checker.confirmTorConnectionFailure() }
            clock.runCurrent()
            assertFalse(confirmed.await())
            assertEquals(1, finalLookups)
        }
    }

    @Test fun cancellationDuringFinalNetworkLookupReleasesConfirmation() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.torRunning()
            f.dnsResult = emptySet()
            val scope = CoroutineScope(SupervisorJob() + clock)
            var authorised = false
            val confirmed = scope.async {
                f.checker.confirmTorConnectionFailure().also { authorised = it }
            }
            f.dnsProbe = {
                f.repository.networkCheck = {
                    f.repository.networkCheck = null
                    confirmed.cancel()
                }
            }
            clock.runCurrent()
            try {
                assertTrue(confirmed.isCancelled)
                assertTrue(confirmed.isCompleted)
                assertFalse(authorised)
                for (name in listOf("task", "torConfirmation")) {
                    val field = f.checker.javaClass.getDeclaredField(name).apply { isAccessible = true }
                    assertEquals(null, field.get(f.checker))
                }
            } finally {
                scope.coroutineContext.job.cancel()
                clock.runCurrent()
            }
        }
    }

    @Test fun confirmationWaitsPastAnOldDirectProbe() = runBlocking {
        Fixture("192.0.2.1").use { f ->
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            f.repository.probe = {
                entered.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
                false
            }
            f.checker.checkInternetConnection()
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                f.torRunning()
                f.dnsResult = emptySet()
                val confirmed = async(Dispatchers.IO) { f.checker.confirmTorConnectionFailure() }
                val field = f.checker.javaClass.getDeclaredField("torConfirmation").apply { isAccessible = true }
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                while (synchronized(f.checker) { field.get(f.checker) == null }
                    && System.nanoTime() < deadline) Thread.sleep(1)
                assertTrue(synchronized(f.checker) { field.get(f.checker) != null })
                assertFalse(confirmed.isCompleted)
                release.countDown()
                assertTrue(confirmed.await())
                f.assertDnsCalls(1)
                assertEquals(1, f.repository.attempts.size)
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun torProbeTimeoutConfirmsFailure() = runBlocking {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.torRunning()
            f.dnsProbe = { throw SocketTimeoutException("Tor DNS timeout") }
            val confirmed = async(clock) { f.checker.confirmTorConnectionFailure() }
            clock.runCurrent()
            assertTrue(confirmed.await())
        }
    }

    @Test fun confirmationDoesNotUseDirectSuccess() = runBlocking {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.repository.probe = { true }
            val confirmed = async(clock) { f.checker.confirmTorConnectionFailure() }
            clock.runCurrent()
            assertFalse(confirmed.await())
            assertTrue(f.repository.attempts.isEmpty())
            f.assertDnsCalls(0)
        }
    }

    @Test fun cancelledConfirmationReleasesItsWaiter() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.torRunning()
            f.dnsResult = emptySet()
            val scope = CoroutineScope(SupervisorJob() + clock)
            val confirmed = scope.async { f.checker.confirmTorConnectionFailure() }
            f.dnsProbe = { confirmed.cancel() }
            clock.runCurrent()
            assertTrue(confirmed.isCancelled)
            assertTrue(confirmed.isCompleted)
            val field = f.checker.javaClass.getDeclaredField("torConfirmation").apply { isAccessible = true }
            assertEquals(null, field.get(f.checker))
            val task = f.checker.javaClass.getDeclaredField("task").apply { isAccessible = true }
            assertEquals(null, task.get(f.checker))
            scope.coroutineContext.job.cancel()
            clock.runCurrent()
        }
    }

    @Test fun screenOnFailuresKeepTenSecondRetries() {
        for (networkAvailable in listOf(false, true)) {
            val clock = Clock()
            Fixture("192.0.2.1", clock).use { f ->
                f.screen(true)
                f.repository.networkAvailable = networkAvailable
                var networkChecks = 0
                f.repository.networkCheck = { networkChecks++ }
                f.checker.checkInternetConnection()
                clock.runCurrent()
                repeat(12) {
                    assertEquals(10_000L, clock.nextDelay())
                    f.checker.checkInternetConnection()
                    clock.advanceBy(10_000)
                }
                assertEquals(13, networkChecks)
                assertEquals(if (networkAvailable) 13 else 0, f.repository.attempts.size)
            }
        }
    }

    @Test fun screenOffStartsProgressiveRetriesAfterInteractiveFailures() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.screen(true)
            f.checker.checkInternetConnection()
            clock.runCurrent()
            clock.advanceBy(100_000)
            val attempts = f.repository.attempts.size
            f.screen(false)
            clock.runCurrent()
            assertEquals(attempts, f.repository.attempts.size)
            clock.advanceBy(10_000)
            for (seconds in listOf(10, 10, 20, 40, 80, 120, 120)) {
                assertEquals(seconds * 1000L, clock.nextDelay())
                clock.advanceBy(seconds * 1000L)
            }
        }
    }

    @Test fun screenOnWakesBackoffForDirectAndTorChecks() {
        for (tor in listOf(false, true)) {
            val clock = Clock()
            Fixture("192.0.2.1", clock).use { f ->
                if (tor) f.torRunning()
                f.dnsResult = emptySet()
                f.checker.checkInternetConnection()
                clock.runCurrent()
                clock.advanceBy(81_000)
                assertEquals(79_000L, clock.nextDelay())
                val calls = if (tor) f.dnsQueries.size else f.repository.attempts.size
                f.screen(true)
                clock.runCurrent()
                assertEquals(calls + 1, if (tor) f.dnsQueries.size else f.repository.attempts.size)
                repeat(8) {
                    assertEquals(10_000L, clock.nextDelay())
                    clock.advanceBy(10_000)
                }
            }
        }
    }

    @Test fun screenChangesPreserveSuccessfulResultWithoutStartingProbes() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.repository.probe = { true }
            f.checker.checkInternetConnection()
            clock.runCurrent()
            repeat(3) {
                f.screen(true)
                f.screen(false)
                clock.runCurrent()
            }
            assertTrue(f.checker.getInternetConnectionResult())
            assertEquals(1, f.repository.attempts.size)
        }
    }

    @Test fun screenOnDuringProbeDoesNotDiscardItsSuccessfulResult() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.repository.probe = {
                f.screen(true)
                true
            }
            f.checker.checkInternetConnection()
            clock.runCurrent()
            assertTrue(f.checker.getInternetConnectionResult())
            assertEquals(1, f.repository.attempts.size)
        }
    }

    @Test fun screenOnDuringFailedProbePreservesTenSecondRetryDelay() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.repository.probe = {
                f.repository.probe = { false }
                f.screen(true)
                false
            }
            f.checker.checkInternetConnection()
            clock.runCurrent()
            assertEquals(1, f.repository.attempts.size)
            assertEquals(10_000L, clock.nextDelay())
            clock.advanceBy(9_999)
            assertEquals(1, f.repository.attempts.size)
            clock.advanceBy(1)
            assertEquals(2, f.repository.attempts.size)
        }
    }

    @Test fun screenOnThenOffDuringFailedProbePreservesBackgroundBackoff() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.checker.checkInternetConnection()
            clock.runCurrent()
            clock.advanceBy(80_000)
            f.repository.probe = {
                f.repository.probe = { false }
                f.screen(true)
                f.screen(false)
                false
            }
            clock.advanceBy(80_000)
            assertEquals(6, f.repository.attempts.size)
            assertEquals(120_000L, clock.nextDelay())
            clock.advanceBy(119_999)
            assertEquals(6, f.repository.attempts.size)
            clock.advanceBy(1)
            assertEquals(7, f.repository.attempts.size)
        }
    }

    @Test fun failuresBackOffAndRepeatedRequestsDoNotResetTheWait() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.checker.checkInternetConnection()
            clock.runCurrent()
            var attempts = 1
            for (seconds in listOf(10, 10, 20, 40, 80, 120, 120)) {
                assertEquals(seconds * 1000L, clock.nextDelay())
                repeat(3) { f.checker.checkInternetConnection() }
                clock.runCurrent()
                assertEquals(attempts, f.repository.attempts.size)
                clock.advanceBy(seconds * 1000L)
                assertEquals(++attempts, f.repository.attempts.size)
            }
        }
    }

    @Test fun torRecoveryWakesLongWaitWithoutNetworkChange() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.checker.checkInternetConnection()
            clock.runCurrent()
            clock.advanceBy(80_000)
            assertEquals(80_000L, clock.nextDelay())
            f.torRunning()
            val service = ModulesService().apply { internetCheckerInteractor = dagger.Lazy { f.checker } }
            ModulesService::class.java.getDeclaredMethod("checkInternetConnection").apply {
                isAccessible = true
            }.invoke(service)
            clock.runCurrent()
            f.assertDnsCalls(1)
            assertTrue(f.checker.getInternetConnectionResult())
        }
    }

    @Test fun torStopRechecksDirectDespiteCachedSuccessOnlyOnce() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.torRunning()
            f.checker.checkInternetConnection()
            clock.runCurrent()
            assertTrue(f.checker.getInternetConnectionResult())
            f.assertDnsCalls(1)

            f.repository.probe = { true }
            f.updateTorState(ModuleState.STOPPED)
            assertFalse(f.checker.getInternetConnectionResult())
            clock.runCurrent()
            assertEquals(listOf("192.0.2.1"), f.repository.attempts)
            f.assertDnsCalls(1)
            assertTrue(f.checker.getInternetConnectionResult())
            f.updateTorState(ModuleState.STOPPED)
            clock.runCurrent()
            assertEquals(1, f.repository.attempts.size)
        }
    }

    @Test fun torStopWaitsUntilI2pFinishesStarting() {
        assertTorStopCheckWithRulesGuard(ModuleState.STARTING)
    }

    @Test fun torStopWaitsUntilI2pFinishesRestarting() {
        assertTorStopCheckWithRulesGuard(ModuleState.RESTARTING)
    }

    @Test fun torStopWaitsUntilI2pFinishesStopping() {
        assertTorStopCheckWithRulesGuard(ModuleState.STOPPING)
    }

    @Test fun torStopChecksDirectWhileI2pIsFaulted() {
        assertTorStopCheckWithRulesGuard(ModuleState.FAULT)
    }

    @Test fun torStopWaitsUntilRulesUpdateCooldownEnds() {
        assertTorStopCheckWithRulesGuard(ModuleState.STOPPED, rulesUpdateBlocked = true)
    }

    private fun assertTorStopCheckWithRulesGuard(
        itpdState: ModuleState, rulesUpdateBlocked: Boolean = false
    ) {
        for (firewallOnly in listOf(false, true)) {
            val clock = Clock()
            Fixture("192.0.2.1", clock).use { f ->
                f.torRunning()
                f.checker.checkInternetConnection()
                clock.runCurrent()
                assertTrue(f.checker.getInternetConnectionResult())
                val dnsCrypt = if (firewallOnly) ModuleState.STOPPED else ModuleState.RUNNING
                val firewall = if (firewallOnly) ModuleState.RUNNING else ModuleState.STOPPED
                f.repository.probe = { true }
                f.updateTorState(ModuleState.STOPPED, dnsCrypt, firewall, itpdState, rulesUpdateBlocked)
                if (itpdState != ModuleState.FAULT || rulesUpdateBlocked) {
                    clock.runCurrent()
                    assertTrue(f.checker.getInternetConnectionResult())
                    assertTrue(f.repository.attempts.isEmpty())
                    f.updateTorState(ModuleState.STOPPED, dnsCrypt, firewall, itpdState, rulesUpdateBlocked)
                    clock.runCurrent()
                    assertTrue(f.repository.attempts.isEmpty())
                    f.updateTorState(ModuleState.STOPPED, dnsCrypt, firewall)
                }
                assertFalse(f.checker.getInternetConnectionResult())
                clock.runCurrent()
                assertEquals(listOf("192.0.2.1"), f.repository.attempts)
                assertTrue(f.checker.getInternetConnectionResult())

                f.updateTorState(ModuleState.STOPPED, dnsCrypt, firewall, itpdState, rulesUpdateBlocked)
                clock.runCurrent()
                assertEquals(1, f.repository.attempts.size)
                f.updateTorState(ModuleState.STOPPED, dnsCrypt, firewall)
                clock.runCurrent()
                assertEquals(1, f.repository.attempts.size)
                f.assertDnsCalls(1)
            }
        }
    }

    @Test fun torStopDiscardsInFlightTorSuccessAndChecksDirect() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.torRunning()
            f.dnsProbe = { f.updateTorState(ModuleState.STOPPED) }
            f.checker.checkInternetConnection()
            clock.runCurrent()
            f.assertDnsCalls(1)
            assertEquals(listOf("192.0.2.1"), f.repository.attempts)
            assertFalse(f.checker.getInternetConnectionResult())
            assertEquals(10_000L, clock.nextDelay())
        }
    }

    @Test fun torStopResetsLongProbeBackoff() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.torRunning()
            f.dnsResult = emptySet()
            f.checker.checkInternetConnection()
            clock.runCurrent()
            clock.advanceBy(80_000)
            assertEquals(80_000L, clock.nextDelay())
            val torQueries = f.dnsQueries.size
            f.updateTorState(ModuleState.STOPPED)
            clock.runCurrent()
            f.assertDnsCalls(torQueries)
            assertEquals(listOf("192.0.2.1"), f.repository.attempts)
            assertEquals(10_000L, clock.nextDelay())
        }
    }

    @Test fun torStopWithOnlyFirewallRechecksDespiteCachedSuccess() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.torRunning()
            f.checker.checkInternetConnection()
            clock.runCurrent()
            assertTrue(f.checker.getInternetConnectionResult())
            f.updateTorState(ModuleState.STOPPED, ModuleState.STOPPED, ModuleState.RUNNING)
            assertFalse(f.checker.getInternetConnectionResult())
            clock.runCurrent()
            assertEquals(listOf("192.0.2.1"), f.repository.attempts)
            f.assertDnsCalls(1)
        }
    }

    @Test fun torStopWithoutDnsCryptOrFirewallDoesNotStartDirectCheck() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.torRunning()
            f.checker.checkInternetConnection()
            clock.runCurrent()
            f.updateTorState(ModuleState.STOPPED, ModuleState.STOPPED)
            clock.runCurrent()
            assertTrue(f.checker.getInternetConnectionResult())
            assertTrue(f.repository.attempts.isEmpty())
            f.assertDnsCalls(1)
        }
    }

    @Test fun failedTorRestartRestartsQuickRetriesWithoutDuplicates() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.torRunning()
            f.dnsResult = emptySet()
            f.checker.checkInternetConnection()
            clock.runCurrent()
            clock.advanceBy(80_000)
            assertEquals(80_000L, clock.nextDelay())
            val queries = f.dnsQueries.size
            f.checker.checkInternetConnection(true)
            clock.runCurrent()
            f.assertDnsCalls(queries + 1)
            assertEquals(10_000L, clock.nextDelay())
            repeat(3) { f.checker.checkInternetConnection() }
            clock.runCurrent()
            f.assertDnsCalls(queries + 1)
            clock.advanceBy(10_000)
            f.assertDnsCalls(queries + 2)
            assertEquals(10_000L, clock.nextDelay())
        }
    }

    @Test fun networkChangeWakesLongWaitAndRestartsQuickRetries() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.checker.checkInternetConnection()
            clock.runCurrent()
            clock.advanceBy(80_000)
            assertEquals(80_000L, clock.nextDelay())
            val attempts = f.repository.attempts.size
            f.checker.onNetworkChanged()
            clock.runCurrent()
            assertEquals(attempts + 1, f.repository.attempts.size)
            assertEquals(10_000L, clock.nextDelay())
            clock.advanceBy(10_000)
            assertEquals(10_000L, clock.nextDelay())
        }
    }

    @Test fun automaticChecksReuseRecentConfirmedSuccessWhileScreenOff() {
        for (tor in listOf(false, true)) {
            val clock = Clock()
            Fixture(dispatcher = clock).use { f ->
                if (tor) f.torRunning()
                f.repository.probe = { true }
                f.checker.checkInternetConnection()
                clock.runCurrent()
                repeat(3) {
                    f.checker.checkInternetConnectionIfStale()
                    clock.runCurrent()
                }
                assertTrue(f.checker.getInternetConnectionResult())
                f.assertDnsCalls(if (tor) 1 else 0)
                assertEquals(if (tor) 0 else 1, f.repository.attempts.size)
            }
        }
    }

    @Test fun automaticChecksRefreshRecentSuccessWhileInteractive() {
        for (tor in listOf(false, true)) {
            val clock = Clock()
            Fixture(dispatcher = clock).use { f ->
                if (tor) f.torRunning()
                f.screen(true)
                f.repository.probe = { true }
                f.checker.checkInternetConnection()
                clock.runCurrent()
                repeat(3) {
                    f.checker.checkInternetConnectionIfStale()
                    assertFalse(f.checker.getInternetConnectionResult())
                    clock.runCurrent()
                }
                assertTrue(f.checker.getInternetConnectionResult())
                f.assertDnsCalls(if (tor) 4 else 0)
                assertEquals(if (tor) 0 else 4, f.repository.attempts.size)
            }
        }
    }

    @Test fun interactiveAutomaticCheckDuringCancellationStartsReplacementProbe() {
        for (tor in listOf(false, true)) {
            val clock = Clock()
            Fixture(dispatcher = clock).use { f ->
                if (tor) f.torRunning()
                f.screen(true)
                f.repository.probe = { true }
                var notifications = 0
                val listener = object : OnInternetConnectionCheckedListener {
                    override fun isActive() = true
                    override fun onConnectionChecked(available: Boolean) {
                        notifications++
                        f.checker.removeListener(this)
                        f.checker.checkInternetConnectionIfStale()
                    }
                }
                f.checker.addListener(listener)
                f.checker.checkInternetConnection()
                clock.runCurrent()
                assertEquals(1, notifications)
                assertTrue(f.checker.getInternetConnectionResult())
                f.assertDnsCalls(if (tor) 2 else 0)
                assertEquals(if (tor) 0 else 2, f.repository.attempts.size)
            }
        }
    }

    @Test fun automaticChecksRefreshExpiredSuccess() {
        for (tor in listOf(false, true)) {
            val clock = Clock()
            Fixture(dispatcher = clock).use { f ->
                if (tor) f.torRunning()
                f.repository.probe = { true }
                f.checker.checkInternetConnection()
                clock.runCurrent()
                ConnectionCheckerInteractorImpl::class.java.getDeclaredField(
                    "lastSuccessfulCheckElapsedMs"
                ).apply { isAccessible = true }.setLong(f.checker, SystemClock.elapsedRealtime() - 60_000)
                f.checker.checkInternetConnectionIfStale()
                assertFalse(f.checker.getInternetConnectionResult())
                clock.runCurrent()
                assertTrue(f.checker.getInternetConnectionResult())
                f.assertDnsCalls(if (tor) 2 else 0)
                assertEquals(if (tor) 0 else 2, f.repository.attempts.size)
            }
        }
    }

    @Test fun automaticChecksDoNotReuseSuccessAcrossNetworkOrRouteChanges() {
        for (initialTor in listOf(false, true)) {
            for (networkChange in listOf(false, true)) {
                val clock = Clock()
                Fixture(dispatcher = clock).use { f ->
                    if (initialTor) f.torRunning()
                    f.repository.probe = { true }
                    f.checker.checkInternetConnection()
                    clock.runCurrent()
                    if (networkChange) f.checker.onNetworkChanged()
                    else ModulesStatus.getInstance().setTorState(
                        if (initialTor) ModuleState.STOPPED else ModuleState.RUNNING
                    )
                    f.checker.checkInternetConnectionIfStale()
                    assertFalse(f.checker.getInternetConnectionResult())
                    clock.runCurrent()
                    assertTrue(f.checker.getInternetConnectionResult())
                    f.assertDnsCalls(if (networkChange) { if (initialTor) 2 else 0 } else 1)
                    assertEquals(if (networkChange) { if (initialTor) 0 else 2 } else 1,
                        f.repository.attempts.size)
                }
            }
        }
    }

    @Test fun explicitChecksBypassRecentSuccess() {
        for (tor in listOf(false, true)) {
            val clock = Clock()
            Fixture(dispatcher = clock).use { f ->
                if (tor) f.torRunning()
                f.repository.probe = { true }
                f.checker.checkInternetConnection()
                clock.runCurrent()
                f.checker.checkInternetConnection(true)
                assertFalse(f.checker.getInternetConnectionResult())
                clock.runCurrent()
                f.assertDnsCalls(if (tor) 2 else 0)
                assertEquals(if (tor) 0 else 2, f.repository.attempts.size)
            }
        }
    }

    @Test fun automaticChecksDoNotReuseOptimisticSuccess() {
        val clock = Clock()
        Fixture(dispatcher = clock).use { f ->
            f.repository.probe = { true }
            f.checker.setInternetConnectionResult(true)
            f.checker.checkInternetConnectionIfStale()
            assertFalse(f.checker.getInternetConnectionResult())
            clock.runCurrent()
            assertEquals(1, f.repository.attempts.size)
            assertTrue(f.checker.getInternetConnectionResult())
        }
    }

    @Test fun automaticChecksJoinFailureLoopWithoutResettingBackoff() {
        for (tor in listOf(false, true)) {
            val clock = Clock()
            Fixture("192.0.2.1", clock).use { f ->
                if (tor) f.torRunning()
                f.dnsResult = emptySet()
                f.checker.checkInternetConnection()
                clock.runCurrent()
                clock.advanceBy(20_000)
                repeat(3) {
                    f.checker.checkInternetConnectionIfStale()
                    clock.runCurrent()
                }
                assertEquals(20_000L, clock.nextDelay())
                f.assertDnsCalls(if (tor) 3 else 0)
                assertEquals(if (tor) 0 else 3, f.repository.attempts.size)
                clock.advanceBy(20_000)
                f.assertDnsCalls(if (tor) 4 else 0)
                assertEquals(if (tor) 0 else 4, f.repository.attempts.size)
            }
        }
    }

    @Test fun availabilityCallbackInvalidatesOptimisticSuccessBeforeRecoveryProbe() {
        for (tor in listOf(false, true)) {
            val clock = Clock()
            Fixture(dispatcher = clock).use { f ->
                if (tor) f.torRunning()
                f.repository.probe = { true }
                f.checker.checkInternetConnection()
                clock.runCurrent()
                assertTrue(f.checker.getInternetConnectionResult())
                f.repository.probe = {
                    assertFalse(f.checker.getInternetConnectionResult())
                    true
                }
                f.dnsProbe = { assertFalse(f.checker.getInternetConnectionResult()) }
                f.availableNetwork()
                assertFalse(f.checker.getInternetConnectionResult())
                clock.runCurrent()
                assertTrue(f.checker.getInternetConnectionResult())
                f.assertDnsCalls(if (tor) 2 else 0)
                assertEquals(if (tor) 0 else 2, f.repository.attempts.size)
            }
        }
    }

    @Test fun pendingRecoveryInvalidatesOptimisticSuccessWhileProbeIsRunning() {
        for (tor in listOf(false, true)) {
            val clock = Clock()
            Fixture(dispatcher = clock).use { f ->
                if (tor) f.torRunning()
                val probeResults = mutableListOf<Boolean>()
                val onProbe: () -> Unit = {
                    if (probeResults.isEmpty()) {
                        f.checker.onNetworkChanged()
                        f.checker.setInternetConnectionResult(true)
                        f.checker.checkInternetConnection()
                    }
                    probeResults.add(f.checker.getInternetConnectionResult())
                }
                f.repository.probe = { onProbe(); true }
                f.dnsProbe = onProbe
                f.checker.checkInternetConnection()
                clock.runCurrent()
                assertEquals(listOf(false, false), probeResults)
                assertTrue(f.checker.getInternetConnectionResult())
            }
        }
    }

    @Test fun networkChangeInvalidatesCompletedSuccessBeforeReplacementProbe() {
        for (tor in listOf(false, true)) {
            for (availabilityEvent in listOf(false, true)) {
                val clock = Clock()
                Fixture(dispatcher = clock).use { f ->
                    if (tor) f.torRunning()
                    f.repository.probe = { true }
                    f.checker.checkInternetConnection()
                    clock.runCurrent()
                    assertTrue(f.checker.getInternetConnectionResult())

                    if (availabilityEvent) f.checker.setNetworkConnectionResult(true)
                    else f.checker.onNetworkChanged()
                    assertFalse(f.checker.getInternetConnectionResult())
                    f.repository.probe = {
                        assertFalse(f.checker.getInternetConnectionResult())
                        true
                    }
                    f.dnsProbe = { assertFalse(f.checker.getInternetConnectionResult()) }
                    f.checker.checkInternetConnection()
                    clock.runCurrent()
                    assertTrue(f.checker.getInternetConnectionResult())
                    f.assertDnsCalls(if (tor) 2 else 0)
                    assertEquals(if (tor) 0 else 2, f.repository.attempts.size)
                }
            }
        }
    }

    @Test fun routeChangeInvalidatesCompletedSuccessBeforeReplacementProbe() {
        for (initialTor in listOf(false, true)) {
            val clock = Clock()
            Fixture(dispatcher = clock).use { f ->
                if (initialTor) f.torRunning()
                f.repository.probe = { true }
                f.checker.checkInternetConnection()
                clock.runCurrent()
                assertTrue(f.checker.getInternetConnectionResult())

                ModulesStatus.getInstance().setTorState(
                    if (initialTor) ModuleState.STOPPED else ModuleState.RUNNING
                )
                f.repository.probe = {
                    assertFalse(f.checker.getInternetConnectionResult())
                    true
                }
                f.dnsProbe = { assertFalse(f.checker.getInternetConnectionResult()) }
                f.checker.checkInternetConnection()
                assertFalse(f.checker.getInternetConnectionResult())
                clock.runCurrent()
                f.assertDnsCalls(1)
                assertEquals(1, f.repository.attempts.size)
                assertTrue(f.checker.getInternetConnectionResult())
            }
        }
    }

    @Test fun unchangedRoutePreservesCompletedSuccessWithoutAnotherProbe() {
        for (tor in listOf(false, true)) {
            val clock = Clock()
            Fixture(dispatcher = clock).use { f ->
                if (tor) f.torRunning()
                f.repository.probe = { true }
                f.checker.checkInternetConnection()
                clock.runCurrent()
                f.checker.checkInternetConnection()
                assertTrue(f.checker.getInternetConnectionResult())
                clock.runCurrent()
                f.assertDnsCalls(if (tor) 1 else 0)
                assertEquals(if (tor) 0 else 1, f.repository.attempts.size)
            }
        }
    }

    @Test fun torPresenterBootstrapDoesNotInvalidateOrRepeatSuccessfulCheck() {
        val clock = Clock()
        Fixture(dispatcher = clock).use { f ->
            f.torRunning()
            f.checker.setInternetConnectionResult(true)
            val statuses = mutableListOf<Int>()
            val view = Proxy.newProxyInstance(TorFragmentView::class.java.classLoader,
                arrayOf(TorFragmentView::class.java)) { _, method, args ->
                if (method.name == "setTorStatus") statuses.add(args[0] as Int)
                null
            } as TorFragmentView
            var subscriptions = 0
            val presenter = object : TorFragmentPresenter(view) {
                override fun isActive() = true
                override fun displayLog() {
                    subscriptions++
                    f.checker.addListener(this)
                }
            }
            presenter.checkConnectionInteractor = dagger.Lazy { f.checker }
            val bootstrap = TorFragmentPresenter::class.java.getDeclaredMethod(
                "torStartingSuccessfully", LogDataModel::class.java
            ).apply { isAccessible = true }
            bootstrap.invoke(presenter, LogDataModel(startedSuccessfully = true, percents = 100))
            clock.runCurrent()
            assertEquals(listOf(R.string.tvTorRunning), statuses)
            assertEquals(1, subscriptions)
            assertTrue(f.checker.getInternetConnectionResult())
            f.assertDnsCalls(0)
            assertTrue(f.repository.attempts.isEmpty())
        }
    }

    @Test fun torPresenterRetainsSubscriptionUntilReadyBeforeBootstrapUiCallback() {
        val clock = Clock()
        Fixture(dispatcher = clock).use { f ->
            f.torRunning()
            var activityReads = 0
            val view = Proxy.newProxyInstance(TorFragmentView::class.java.classLoader,
                arrayOf(TorFragmentView::class.java)) { _, method, _ ->
                if (method.name == "getFragmentActivity") activityReads++
                null
            } as TorFragmentView
            val presenter = object : TorFragmentPresenter(view) {
                override fun isActive() = true
                override fun displayLog() { f.checker.addListener(this) }
            }
            presenter.checkConnectionInteractor = dagger.Lazy { f.checker }
            presenter.displayLog()

            f.checker.checkInternetConnection()
            clock.runCurrent()
            assertTrue(f.checker.getInternetConnectionResult())
            assertEquals(0, activityReads)
            f.assertDnsCalls(1)

            ModulesStatus.getInstance().isTorReady = true
            f.checker.checkInternetConnection(true)
            clock.runCurrent()
            assertEquals(1, activityReads)
            f.assertDnsCalls(2)

            TorFragmentPresenter::class.java.getDeclaredMethod(
                "torStartingSuccessfully", LogDataModel::class.java
            ).apply { isAccessible = true }.invoke(
                presenter, LogDataModel(startedSuccessfully = true, percents = 100)
            )
            clock.runCurrent()
            assertTrue(f.checker.getInternetConnectionResult())
            f.assertDnsCalls(2)
        }
    }

    @Test fun torPresenterIgnoresResultsWhenTorIsInactive() {
        for (state in listOf(ModuleState.STOPPED, ModuleState.STOPPING,
                            ModuleState.FAULT, ModuleState.UNDEFINED)) {
            for (available in listOf(false, true)) {
                Fixture().use { f ->
                    ModulesStatus.getInstance().setTorState(state)
                    var activityChecks = 0
                    var checkerAccesses = 0
                    val presenter = object : TorFragmentPresenter(null) {
                        override fun isActive(): Boolean {
                            activityChecks++
                            return false
                        }
                    }
                    presenter.checkConnectionInteractor = dagger.Lazy {
                        checkerAccesses++
                        f.checker
                    }
                    presenter.onConnectionChecked(available)
                    assertEquals(0, activityChecks)
                    assertEquals(0, checkerAccesses)
                }
            }
        }
    }

    @Test fun torPresenterPreservesActiveTorResultHandling() {
        for (state in listOf(ModuleState.STARTING, ModuleState.RESTARTING, ModuleState.RUNNING)) {
            for (available in listOf(false, true)) {
                Fixture().use { f ->
                    ModulesStatus.getInstance().setTorState(state)
                    ModulesStatus.getInstance().isTorReady = true
                    var activityChecks = 0
                    var checkerAccesses = 0
                    val presenter = object : TorFragmentPresenter(null) {
                        override fun isActive(): Boolean {
                            activityChecks++
                            return false
                        }
                    }
                    presenter.checkConnectionInteractor = dagger.Lazy {
                        checkerAccesses++
                        f.checker
                    }
                    presenter.onConnectionChecked(available)
                    assertEquals(if (available) 1 else 0, activityChecks)
                    assertEquals(if (available) 1 else 0, checkerAccesses)
                }
            }
        }
    }

    @Test fun directResultIsDiscardedWhenTorBecomesAvailableWithoutARequest() {
        for (torState in listOf(ModuleState.STARTING, ModuleState.RESTARTING, ModuleState.RUNNING)) {
            for (oldResult in listOf(false, true)) {
                val clock = Clock()
                Fixture("192.0.2.1", clock).use { f ->
                    val results = mutableListOf<Boolean>()
                    val listener = object : OnInternetConnectionCheckedListener {
                        override fun isActive() = true
                        override fun onConnectionChecked(available: Boolean) { results.add(available) }
                    }
                    f.checker.addListener(listener)
                    f.dnsResult = if (oldResult) emptySet() else setOf("192.0.2.99")
                    f.repository.probe = {
                        ModulesStatus.getInstance().setTorState(torState)
                        oldResult
                    }
                    f.checker.checkInternetConnection()
                    clock.runCurrent()
                    assertEquals(1, f.repository.attempts.size)
                    f.assertDnsCalls(1)
                    assertEquals(listOf(!oldResult), results)
                    assertEquals(!oldResult, f.checker.getInternetConnectionResult())
                }
            }
        }
    }

    @Test fun torResultIsDiscardedWhenTorBecomesUnavailableWithoutARequest() {
        for (torState in listOf(ModuleState.STOPPED, ModuleState.STOPPING, ModuleState.FAULT)) {
            for (oldResult in listOf(false, true)) {
                val clock = Clock()
                Fixture("192.0.2.1", clock).use { f ->
                    f.torRunning()
                    val results = mutableListOf<Boolean>()
                    val listener = object : OnInternetConnectionCheckedListener {
                        override fun isActive() = true
                        override fun onConnectionChecked(available: Boolean) { results.add(available) }
                    }
                    f.checker.addListener(listener)
                    f.dnsResult = if (oldResult) setOf("192.0.2.99") else emptySet()
                    f.dnsProbe = { ModulesStatus.getInstance().setTorState(torState) }
                    f.repository.probe = { !oldResult }
                    f.checker.checkInternetConnection()
                    clock.runCurrent()
                    f.assertDnsCalls(1)
                    assertEquals(listOf("192.0.2.1"), f.repository.attempts)
                    assertEquals(listOf(!oldResult), results)
                    assertEquals(!oldResult, f.checker.getInternetConnectionResult())
                }
            }
        }
    }

    @Test fun unchangedTorAvailabilityDoesNotRepeatProbe() {
        for (tor in listOf(false, true)) {
            val clock = Clock()
            Fixture("192.0.2.1", clock).use { f ->
                if (tor) f.torRunning()
                val results = mutableListOf<Boolean>()
                val listener = object : OnInternetConnectionCheckedListener {
                    override fun isActive() = true
                    override fun onConnectionChecked(available: Boolean) { results.add(available) }
                }
                f.checker.addListener(listener)
                f.dnsProbe = { ModulesStatus.getInstance().setTorState(ModuleState.RESTARTING) }
                f.repository.probe = {
                    ModulesStatus.getInstance().setTorState(ModuleState.FAULT)
                    true
                }
                f.checker.checkInternetConnection()
                clock.runCurrent()
                f.assertDnsCalls(if (tor) 1 else 0)
                assertEquals(if (tor) 0 else 1, f.repository.attempts.size)
                assertEquals(listOf(true), results)
                assertTrue(f.checker.getInternetConnectionResult())
            }
        }
    }

    @Test fun torRecoveryDuringSuccessfulDirectProbeDiscardsOldSuccess() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            val results = mutableListOf<Boolean>()
            val listener = object : OnInternetConnectionCheckedListener {
                override fun isActive() = true
                override fun onConnectionChecked(available: Boolean) { results.add(available) }
            }
            f.checker.addListener(listener)
            f.dnsResult = emptySet()
            f.repository.probe = {
                f.torRunning()
                f.checker.setInternetConnectionResult(false)
                f.checker.checkInternetConnection(true)
                true // This success belongs to the old DIRECT probe, not Tor.
            }
            f.checker.checkInternetConnection()
            clock.runCurrent()
            assertEquals(1, f.repository.attempts.size)
            f.assertDnsCalls(1)
            assertEquals(listOf(false), results)
            assertFalse(f.checker.getInternetConnectionResult())
            assertEquals(10_000L, clock.nextDelay())
        }
    }

    @Test fun recoveryAndResultCommitUseTheSameLock() {
        Fixture("192.0.2.1").use { f ->
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val notified = CountDownLatch(1)
            val worker = AtomicReference<Thread>()
            val results = mutableListOf<Boolean>()
            val listener = object : OnInternetConnectionCheckedListener {
                override fun isActive() = true
                override fun onConnectionChecked(available: Boolean) {
                    results.add(available)
                    notified.countDown()
                }
            }
            f.checker.addListener(listener)
            f.repository.probe = {
                if (f.repository.attempts.size == 1) {
                    worker.set(Thread.currentThread())
                    entered.countDown()
                    assertTrue(release.await(5, TimeUnit.SECONDS))
                    true
                } else false
            }
            try {
                f.checker.checkInternetConnection()
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                synchronized(f.checker) {
                    release.countDown()
                    // Pause after socket work, at the result-commit boundary.
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                    while (worker.get().state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                        Thread.sleep(1)
                    }
                    assertEquals(Thread.State.BLOCKED, worker.get().state)
                    f.checker.checkInternetConnection(true)
                }
                assertTrue(notified.await(5, TimeUnit.SECONDS))
                assertEquals(listOf(false), results)
                assertEquals(2, f.repository.attempts.size)
                assertFalse(f.checker.getInternetConnectionResult())
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun recoveryAcceptedWhileNotifyingSuccessIsNotStranded() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            val results = mutableListOf<Boolean>()
            val listener = object : OnInternetConnectionCheckedListener {
                override fun isActive() = true
                override fun onConnectionChecked(available: Boolean) {
                    results.add(available)
                    if (available) f.checker.onNetworkChanged()
                }
            }
            f.checker.addListener(listener)
            f.repository.probe = { f.repository.attempts.size == 1 }
            f.checker.checkInternetConnection()
            clock.runCurrent()
            assertEquals(listOf(true, false), results)
            assertEquals(2, f.repository.attempts.size)
            assertFalse(f.checker.getInternetConnectionResult())
            assertEquals(10_000L, clock.nextDelay())
        }
    }

    @Test fun requestAfterQueuedCancellationRunsAfterTheOldJobCompletes() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            val listener = object : OnInternetConnectionCheckedListener {
                override fun isActive() = true
                override fun onConnectionChecked(available: Boolean) = Unit
            }
            f.repository.probe = { true }
            f.checker.addListener(listener)
            f.checker.checkInternetConnection()
            f.checker.removeListener(listener)
            f.checker.addListener(listener)
            f.checker.checkInternetConnection(true)
            clock.runCurrent()
            assertEquals(1, f.repository.attempts.size)
            assertTrue(f.checker.getInternetConnectionResult())
        }
    }

    @Test fun handoverDuringSuccessfulProbeRechecksBeforePublishing() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            val results = mutableListOf<Boolean>()
            val listener = object : OnInternetConnectionCheckedListener {
                override fun isActive() = true
                override fun onConnectionChecked(available: Boolean) { results.add(available) }
            }
            f.checker.addListener(listener)
            f.repository.probe = {
                when (f.repository.attempts.size) {
                    1 -> {
                        repeat(3) { f.checker.onNetworkChanged() }
                        // Availability callbacks can optimistically mark the new network online.
                        f.checker.setInternetConnectionResult(true)
                        true
                    }
                    2 -> false
                    else -> true
                }
            }
            f.checker.checkInternetConnection()
            clock.runCurrent()
            assertEquals(2, f.repository.attempts.size)
            assertEquals(listOf(false), results)
            assertFalse(f.checker.getInternetConnectionResult())
            assertEquals(10_000L, clock.nextDelay())
            clock.advanceBy(10_000)
            assertEquals(3, f.repository.attempts.size)
            assertEquals(listOf(false, true), results)
            assertTrue(f.checker.getInternetConnectionResult())
        }
    }

    @Test fun networkChangeDuringProbeIsNotLostBeforeTheWait() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.repository.probe = {
                if (f.repository.attempts.size == 1) f.checker.onNetworkChanged()
                false
            }
            f.checker.checkInternetConnection()
            clock.runCurrent()
            assertEquals(2, f.repository.attempts.size)
            assertEquals(10_000L, clock.nextDelay())
        }
    }

    @Test fun unavailableNetworkBacksOffAndAvailabilityWakesIt() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.repository.networkAvailable = false
            f.checker.checkInternetConnection()
            clock.runCurrent()
            clock.advanceBy(80_000)
            assertEquals(80_000L, clock.nextDelay())
            assertTrue(f.repository.attempts.isEmpty())
            f.checker.setNetworkConnectionResult(true)
            clock.runCurrent()
            assertEquals(1, f.repository.attempts.size)
            assertEquals(10_000L, clock.nextDelay())
            f.checker.setNetworkConnectionResult(true)
            clock.runCurrent()
            assertEquals(1, f.repository.attempts.size)
        }
    }

    @Test fun cancellationDuringBackoffDoesNotProbeAgain() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            val listener = object : OnInternetConnectionCheckedListener {
                override fun isActive() = true
                override fun onConnectionChecked(available: Boolean) = Unit
            }
            f.checker.addListener(listener)
            f.checker.checkInternetConnection()
            clock.runCurrent()
            f.checker.removeListener(listener)
            clock.runCurrent()
            clock.advanceBy(120_000)
            assertEquals(1, f.repository.attempts.size)
        }
    }

    @Test fun successStopsRetriesAndFreshCheckStartsQuickly() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.checker.checkInternetConnection()
            clock.runCurrent()
            clock.advanceBy(80_000)
            f.repository.probe = { true }
            f.checker.onNetworkChanged()
            clock.runCurrent()
            assertTrue(f.checker.getInternetConnectionResult())
            val attempts = f.repository.attempts.size
            clock.advanceBy(120_000)
            assertEquals(attempts, f.repository.attempts.size)
            f.repository.probe = { false }
            f.checker.setInternetConnectionResult(false)
            f.checker.checkInternetConnection()
            clock.runCurrent()
            assertEquals(attempts + 1, f.repository.attempts.size)
            assertEquals(10_000L, clock.nextDelay())
        }
    }

    @Test fun failedChecksStillStopAfterTwentyMinutes() {
        val clock = Clock()
        Fixture("192.0.2.1", clock).use { f ->
            f.checker.checkInternetConnection()
            clock.runCurrent()
            clock.advanceBy(1_200_000)
            val attempts = f.repository.attempts.size
            clock.advanceBy(240_000)
            assertEquals(attempts, f.repository.attempts.size)
        }
    }
}
