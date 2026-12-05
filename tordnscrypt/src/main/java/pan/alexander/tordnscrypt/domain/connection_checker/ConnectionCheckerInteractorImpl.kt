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

package pan.alexander.tordnscrypt.domain.connection_checker

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.select
import pan.alexander.tordnscrypt.di.CoroutinesModule.Companion.SUPERVISOR_JOB_IO_DISPATCHER_SCOPE
import pan.alexander.tordnscrypt.di.SharedPreferencesModule
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsRepository
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.settings.PathVars
import pan.alexander.tordnscrypt.utils.Constants.*
import pan.alexander.tordnscrypt.utils.enums.ModuleState
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.utils.logger.Logger.loge
import pan.alexander.tordnscrypt.utils.logger.Logger.logi
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.*
import pan.alexander.tordnscrypt.vpn.VpnUtils
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val CHECK_INTERVAL_SEC = 10
private const val MAX_CHECK_INTERVAL_SEC = 120
private const val CHECK_SOCKET_TIMEOUT_SEC = 20
private const val CHECKING_LOOP_TIMEOUT_MINT = 20
private const val CHECKING_TIMEOUT_SEC = 120
private const val SUCCESS_REUSE_MS = 60_000L

@Singleton
class ConnectionCheckerInteractorImpl @Inject constructor(
    private val checkerRepository: ConnectionCheckerRepository,
    private val pathVars: PathVars,
    @Named(SUPERVISOR_JOB_IO_DISPATCHER_SCOPE)
    private val baseCoroutineScope: CoroutineScope,
    private val dnsRepository: DnsRepository,
    @Named(SharedPreferencesModule.DEFAULT_PREFERENCES_NAME)
    private val defaultPreferences: SharedPreferences,
    private val context: Context
) : ConnectionCheckerInteractor {

    private val coroutineScope = baseCoroutineScope + CoroutineName("ConnectionCheckerInteractor")

    private val listenersMap =
        ConcurrentHashMap<String, WeakReference<OnInternetConnectionCheckedListener>>()
    private val modulesStatus = ModulesStatus.getInstance()

    @Volatile
    private var internetAvailable = false

    @Volatile
    private var networkAvailable = false

    @Volatile
    private var networkAvailableViaNetworkCallback = false

    private var task: Job? = null
    private var resultVia = Via.DIRECT
    private var lastSuccessfulCheckElapsedMs = -1L

    private var directCheckRound = 0
    private val networkChanges = Channel<Unit>(Channel.CONFLATED)
    private val screenOnEvents = Channel<Unit>(Channel.CONFLATED)
    private var waitingForRetry = false
    private var recoveryPending = false
    private var restartAfterCancellation = false
    private class TorConfirmation(
        val state: ModuleState,
        val ready: Boolean,
        val failureConfirmed: CompletableDeferred<Boolean> = CompletableDeferred()
    )
    private var torConfirmation: TorConfirmation? = null

    @Synchronized
    override fun <T : OnInternetConnectionCheckedListener> addListener(listener: T) {
        listenersMap[listener.javaClass.name] = WeakReference(listener)
    }

    @Synchronized
    override fun <T : OnInternetConnectionCheckedListener> removeListener(listener: T) {

        listenersMap.remove(listener.javaClass.name)
        if (listenersMap.isEmpty() && torConfirmation == null) {
            restartAfterCancellation = false
            task?.cancel()
        }
    }

    override fun getInternetConnectionResult(): Boolean = internetAvailable

    @Synchronized
    override fun setInternetConnectionResult(internetIsAvailable: Boolean) {
        this.internetAvailable = internetIsAvailable
        lastSuccessfulCheckElapsedMs = -1L
        if (internetIsAvailable) {
            resultVia = if (isTorAvailable()) Via.TOR else Via.DIRECT
        }
    }

    override fun checkNetworkConnection() {
        networkAvailable =
            networkAvailableViaNetworkCallback || checkerRepository.checkNetworkAvailable()
    }

    override fun getNetworkConnectionResult(): Boolean =
        networkAvailableViaNetworkCallback || networkAvailable

    @Synchronized
    override fun setNetworkConnectionResult(networkIsAvailable: Boolean) {
        val changed = networkAvailableViaNetworkCallback != networkIsAvailable
        networkAvailableViaNetworkCallback = networkIsAvailable
        if (changed) onNetworkChanged()
    }

    @Synchronized
    override fun onNetworkChanged() {
        torConfirmation?.failureConfirmed?.complete(false)
        torConfirmation = null
        recoveryPending = true
        internetAvailable = false
        lastSuccessfulCheckElapsedMs = -1L
        networkChanges.trySend(Unit)
    }

    @Synchronized
    override fun onInteractiveStateChanged() {
        if (modulesStatus.isDeviceInteractive && waitingForRetry) {
            screenOnEvents.trySend(Unit)
        }
    }

    override fun isFreeWiFiAccessPointDetected(): Boolean {
        return checkerRepository.isCaptivePortalOnWiFiDetected()
    }

    override fun checkInternetConnection() {
        checkInternetConnection(false)
    }

    override suspend fun confirmTorConnectionFailure(): Boolean {
        checkNetworkConnection()
        val confirmation = synchronized(this) {
            if (!isTorAvailable() || !getNetworkConnectionResult()) return false
            torConfirmation ?: run {
                checkInternetConnection(true)
                TorConfirmation(modulesStatus.torState, modulesStatus.isTorReady).also {
                    torConfirmation = it
                }
            }
        }
        return try {
            // Allow an old in-flight probe to finish and then run the fresh probe.
            val failed = withTimeoutOrNull((CHECKING_TIMEOUT_SEC * 2).seconds) {
                confirmation.failureConfirmed.await()
            } == true
            if (failed) checkNetworkConnection()
            val confirmationContext = currentCoroutineContext()
            synchronized(this) {
                confirmationContext.ensureActive()
                failed && torConfirmation === confirmation && !recoveryPending
                        && !internetAvailable && getNetworkConnectionResult()
                        && modulesStatus.torState == confirmation.state
                        && modulesStatus.isTorReady == confirmation.ready
            }
        } finally {
            synchronized(this) {
                if (torConfirmation === confirmation) {
                    confirmation.failureConfirmed.complete(false)
                    torConfirmation = null
                }
                if (torConfirmation == null && listenersMap.isEmpty()) {
                    restartAfterCancellation = false
                    task?.cancel()
                }
            }
        }
    }

    @Synchronized
    override fun checkInternetConnection(retryImmediately: Boolean) {
        if (retryImmediately || internetAvailable && ((resultVia == Via.TOR) != isTorAvailable())) {
            onNetworkChanged()
        }
        if (recoveryPending) internetAvailable = false
        val running = task
        if (running?.isCompleted == false) {
            if (running.isCancelled) restartAfterCancellation = true
            return
        }

        restartAfterCancellation = false
        var completedNormally = false
        val next = coroutineScope.launch(start = CoroutineStart.LAZY) {
            directCheckRound = 0
            completedNormally = tryCheckConnection()
        }
        task = next
        next.invokeOnCompletion {
            synchronized(this) {
                if (task === next) {
                    task = null
                    torConfirmation?.failureConfirmed?.complete(false)
                    val retry = restartAfterCancellation || completedNormally && recoveryPending
                    restartAfterCancellation = false
                    if (retry && coroutineScope.isActive) checkInternetConnection()
                }
            }
        }
        next.start()
    }

    @Synchronized
    override fun checkInternetConnectionIfStale() {
        if (task?.isActive == true) {
            checkInternetConnection()
            return
        }
        if (!modulesStatus.isDeviceInteractive && internetAvailable && !recoveryPending
            && (resultVia == Via.TOR) == isTorAvailable()
            && lastSuccessfulCheckElapsedMs >= 0) {
            val ageMs = SystemClock.elapsedRealtime() - lastSuccessfulCheckElapsedMs
            if (ageMs in 0 until SUCCESS_REUSE_MS) return
        }
        checkInternetConnection(true)
    }

    @Synchronized
    private fun needsCheck() = !internetAvailable || recoveryPending

    @Synchronized
    private fun publishResult(available: Boolean, via: Via): Boolean {
        if (networkChanges.tryReceive().isSuccess || (via == Via.TOR) != isTorAvailable()) {
            internetAvailable = false
            return false
        }
        recoveryPending = false
        resultVia = via
        lastSuccessfulCheckElapsedMs = if (available) SystemClock.elapsedRealtime() else -1L
        internetAvailable = available
        torConfirmation?.failureConfirmed?.complete(via == Via.TOR && !available)
        return true
    }

    private suspend fun tryCheckConnection(): Boolean {
        return try {
            withTimeout(CHECKING_LOOP_TIMEOUT_MINT.minutes) {
                var failures = 0
                var retryDelaySec = CHECK_INTERVAL_SEC
                while (isActive && needsCheck()) {
                    if (networkChanges.tryReceive().isSuccess) {
                        failures = 0
                        retryDelaySec = CHECK_INTERVAL_SEC
                    }

                    checkNetworkConnection()
                    if (getNetworkConnectionResult()) {
                        val via = if (isTorAvailable()) Via.TOR else Via.DIRECT
                        val available = try {
                            withTimeout(CHECKING_TIMEOUT_SEC.seconds) {
                                check(via)
                            }
                        } catch (e: Exception) {
                            logException(via, e)
                            false
                        }

                        ensureActive()

                        if (!publishResult(available, via)) {
                            failures = 0
                            retryDelaySec = CHECK_INTERVAL_SEC
                            continue
                        }

                        logi("Internet via $via is ${if (available) "available" else "not available"}")

                        informListeners(available)
                    }

                    if (needsCheck()) {
                        if (modulesStatus.isDeviceInteractive) {
                            failures = 0
                            retryDelaySec = CHECK_INTERVAL_SEC
                        } else {
                            if (failures < 3) failures++
                            if (failures > 2) {
                                retryDelaySec = (retryDelaySec * 2).coerceAtMost(MAX_CHECK_INTERVAL_SEC)
                            }
                        }
                        if (waitForRetry(retryDelaySec)) {
                            failures = 0
                            retryDelaySec = CHECK_INTERVAL_SEC
                        }
                    }
                }

            }
            true
        } catch (e: Exception) {
            if (e !is CancellationException) {
                loge("ConnectionCheckerInteractor tryCheckConnection", e)
            }
            false
        }
    }

    private fun isTorAvailable() = when (modulesStatus.torState) {
        ModuleState.RUNNING, ModuleState.STARTING, ModuleState.RESTARTING -> true
        else -> false
    }

    private fun informListeners(available: Boolean) {
        val iterator = listenersMap.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.get()?.isActive() == true) {
                entry.value.get()?.onConnectionChecked(available)
            } else {
                iterator.remove()
            }
        }
    }

    private suspend fun waitForRetry(delaySec: Int): Boolean {
        val timeoutSec = synchronized(this) {
            waitingForRetry = true
            if (modulesStatus.isDeviceInteractive) CHECK_INTERVAL_SEC else delaySec
        }
        return try {
            withTimeoutOrNull(timeoutSec.seconds) {
                select {
                    networkChanges.onReceive { }
                    screenOnEvents.onReceive { }
                }
                true
            } ?: false
        } finally {
            synchronized(this) {
                waitingForRetry = false
                screenOnEvents.tryReceive()
            }
        }
    }

    private fun logException(via: Via, e: Exception) {
        loge("CheckConnectionInteractor checkConnection via $via", e)
    }

    private suspend fun check(via: Via): Boolean = coroutineScope {
        when (via) {
            Via.TOR -> {
                logi("Checking connection via Tor")
                val result = dnsRepository.resolveDomainUDP(
                    domain = TOR_SITE_ADDRESS,
                    includeIPv6 = false,
                    port = pathVars.torDNSPort.toInt(),
                    timeout = CHECK_SOCKET_TIMEOUT_SEC
                )
                if (result.addresses.isEmpty()) {
                    result.failure?.let { throw IOException(it.message, it.cause) }
                }
                result.addresses.isNotEmpty()
            }

            Via.DIRECT -> {
                val proxyAddress =
                    defaultPreferences.getString(PROXY_ADDRESS, LOOPBACK_ADDRESS)
                        ?: LOOPBACK_ADDRESS
                val proxyPort = defaultPreferences.getString(PROXY_PORT, DEFAULT_PROXY_PORT).let {
                    if (it?.matches(Regex(NUMBER_REGEX)) == true && it.toLong() <= MAX_PORT_NUMBER) {
                        it.toInt()
                    } else {
                        DEFAULT_PROXY_PORT.toInt()
                    }
                }
                val proxyUser = defaultPreferences.getString(PROXY_USER, "") ?: ""
                val proxyPass = defaultPreferences.getString(PROXY_PASS, "") ?: ""
                val useProxy = defaultPreferences.getBoolean(USE_PROXY_NON_TOR, false)
                        && proxyAddress.isNotBlank()
                        && proxyPort != 0

                if (useProxy && modulesStatus.mode == OperationMode.VPN_MODE) {
                    val site = sequenceOf(DNS_GOOGLE, DNS_QUAD9, DNS_MOZILLA).shuffled().first()

                    logi("Checking connection via Socks Proxy $proxyAddress:$proxyPort $site")

                    checkerRepository.checkInternetAvailableOverHttp(
                        site,
                        proxyAddress,
                        proxyPort,
                        proxyUser,
                        proxyPass
                    )
                } else {
                    checkDirectConnection(getNetworkDns())
                }

            }
        }

    }

    private suspend fun checkDirectConnection(networkDns: List<String>): Boolean {
        val candidates = (networkDns + pathVars.dnsCryptFallbackRes.split(Regex(", ?")))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        val (ipv6, ipv4) = candidates.partition { it.isIPv6() }
        val addresses = listOfNotNull(
            ipv4.takeIf { it.isNotEmpty() }?.let { it[directCheckRound % it.size] },
            ipv6.takeIf { it.isNotEmpty() && modulesStatus.mode != OperationMode.ROOT_MODE }
                ?.let { it[directCheckRound % it.size] }
        )
        var failure: IOException? = null
        for (address in addresses) {
            currentCoroutineContext().ensureActive()
            logi("Checking connection directly using $address")
            try {
                if (checkerRepository.checkInternetAvailableOverSocks(
                        address, PLAINTEXT_DNS_PORT, "", 0, "", ""
                    )) return true
            } catch (e: IOException) {
                failure = e
            }
        }
        currentCoroutineContext().ensureActive()
        directCheckRound = if (directCheckRound == Int.MAX_VALUE) 0 else directCheckRound + 1
        failure?.let { throw it }
        return false
    }

    private fun getNetworkDns(): List<String> = try {
        //Don't get network DNS if SDK_INT < O because jni_getprop("net.dns1") doesn't work well on all phones
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            VpnUtils.getDefaultDNS(context)
                .filter {
                    val dns = InetAddress.getByName(it)
                    !dns.isLoopbackAddress && !dns.isAnyLocalAddress
                }
        } else {
            emptyList()
        }
    } catch (_: Exception) {
        pathVars.dnsCryptFallbackRes.split(Regex(", ?"))
    }

    private fun String.isIPv6() = contains(":")

    private enum class Via {
        TOR,
        DIRECT
    }
}
