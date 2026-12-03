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

@file:JvmName("UsageStatistics")

package pan.alexander.tordnscrypt.modules

import android.content.Context
import android.net.TrafficStats
import android.os.PowerManager
import android.os.Process
import pan.alexander.tordnscrypt.App
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.domain.connection_checker.ConnectionCheckerInteractor
import pan.alexander.tordnscrypt.settings.PathVars
import pan.alexander.tordnscrypt.utils.enums.ModuleState
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.utils.logger.Logger.loge
import java.text.CharacterIterator
import java.text.StringCharacterIterator
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToInt

@Volatile var savedTitle = ""
@Volatile var savedMessage = ""
@Volatile var startTime = 0L

private const val NOTIFICATION_UPDATE_SHORT_PERIOD_SEC = 3
private const val NOTIFICATION_UPDATE_LONG_PERIOD_SEC = 5

class UsageStatistic(private val context: Context) {

    @Inject
    lateinit var connectionCheckerInteractor: dagger.Lazy<ConnectionCheckerInteractor>
    @Inject
    lateinit var pathVars: PathVars

    @Volatile var serviceNotification: ModulesServiceNotificationManager? = null

    @Volatile private var timer: ScheduledExecutorService? = null
    private val modulesStatus = ModulesStatus.getInstance()
    private var enabled = false
    private var scheduleVersion = 0L

    @Volatile private var task: ScheduledFuture<*>? = null
    @Volatile private var updatePeriod = 0
    @Volatile private var counter = 0

    @Volatile private var savedMode = OperationMode.UNDEFINED
    @Volatile private var startRX = 0L
    @Volatile private var startTX = 0L
    @Volatile private var savedTime = 0L
    @Volatile private var savedRX = 0L
    @Volatile private var savedTX = 0L

    init {
        startTime = System.currentTimeMillis()
        App.instance.daggerComponent.inject(this)
    }

    private val uid = pathVars.appUid

    @JvmOverloads
    fun startUpdate(period: Int = NOTIFICATION_UPDATE_SHORT_PERIOD_SEC) {
        tryStartUpdate(period)
    }

    @Synchronized
    private fun tryStartUpdate(period: Int) {
        try {
            require(period > 0)
            if (!enabled) {
                (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.let {
                    modulesStatus.isDeviceInteractive = it.isInteractive
                }
                enabled = true
            }
            if (period == updatePeriod && task?.isDone == false) {
                return
            }

            updatePeriod = period
            if (modulesStatus.isDeviceInteractive) scheduleUpdate(1)
        } catch (e: Exception) {
            loge("UsageStatistic tryStartUpdate", e)
        }
    }

    @Synchronized
    fun onInteractiveStateChanged() {
        if (!enabled) return
        try {
            if (!modulesStatus.isDeviceInteractive) {
                cancelTask()
            } else if (task?.isDone != false) {
                scheduleUpdate(0)
            }
        } catch (e: Exception) {
            loge("UsageStatistic onInteractiveStateChanged", e)
        }
    }

    private fun cancelTask() {
        scheduleVersion++
        task?.cancel(false)
        task = null
    }

    private fun scheduleUpdate(initialDelay: Long) {
        cancelTask()
        initModulesLogsTimer()
        val version = scheduleVersion
        task = timer?.scheduleWithFixedDelay({
            synchronized(this) {
                if (enabled && modulesStatus.isDeviceInteractive && version == scheduleVersion) {
                    tryUpdate()
                }
            }
        }, initialDelay, updatePeriod.toLong(), TimeUnit.SECONDS)
    }

    private fun tryUpdate() {
        try {

            val currentTime = System.currentTimeMillis()

            val title = getTitle()

            val message = getMessage(currentTime)

            if (modulesStatus.isDeviceInteractive
                && (title != savedTitle || message != savedMessage)) {
                serviceNotification?.updateNotification(context, title, message, startTime)
                savedTitle = title
                savedMessage = message
            }

            if (counter > 100) {
                updatePeriod = NOTIFICATION_UPDATE_LONG_PERIOD_SEC
                scheduleUpdate(1)
                counter = -1
            } else if (counter >= 0) {
                counter++
            }
        } catch (exception: Exception) {
            loge("UsageStatistics", exception)
        }
    }

    fun stopUpdate() {
        tryStopUpdate()
    }

    @Synchronized
    private fun tryStopUpdate() {
        try {
            enabled = false
            cancelTask()
            if (timer != null && timer?.isShutdown == false) {
                timer?.shutdown()
            }
            timer = null

            startRX = 0
            startTX = 0

            savedTitle = ""
            savedMessage = ""
        } catch (e: Exception) {
            loge("UsageStatistic tryStopUpdate", e)
        }
    }

    @Synchronized
    fun getTitle(): String {
        var title = ""

        if (modulesStatus.torState == ModuleState.RUNNING
            || modulesStatus.torState == ModuleState.RESTARTING) {
            title += "TOR"
        }

        if (modulesStatus.dnsCryptState == ModuleState.RUNNING
            || modulesStatus.dnsCryptState == ModuleState.RESTARTING) {
            title += " & DNSCRYPT"
        }

        if (modulesStatus.itpdState == ModuleState.RUNNING
            || modulesStatus.itpdState == ModuleState.RESTARTING) {
            title += " & I2P"
        }

        if (title.isEmpty()) {
            title = context.getString(R.string.app_name)
        }

        return title.removePrefix(" & ")
    }

    @Synchronized
    fun getMessage(currentTime: Long): String =
        tryGetMessage(currentTime)

    private fun tryGetMessage(currentTime: Long): String {
        return try {
            if (uid == Process.INVALID_UID) {
                return context.getString(R.string.notification_text)
            }

            val mode = modulesStatus.mode ?: return context.getString(R.string.notification_text)

            if (savedMode != mode) {
                savedMode = mode

                startRX = TrafficStats.getTotalRxBytes() - TrafficStats.getUidRxBytes(uid)
                startTX = TrafficStats.getTotalTxBytes() - TrafficStats.getUidTxBytes(uid)
            }

            val timePeriod = (currentTime - savedTime) / 1000L
            val currentRX =
                TrafficStats.getTotalRxBytes() - TrafficStats.getUidRxBytes(uid) - startRX
            val currentTX =
                TrafficStats.getTotalTxBytes() - TrafficStats.getUidTxBytes(uid) - startTX

            val connectionChecker = connectionCheckerInteractor.get()
            val message = if ((mode == OperationMode.VPN_MODE
                        || mode == OperationMode.ROOT_MODE && !modulesStatus.isUseModulesWithRoot)
                && !connectionChecker.getInternetConnectionResult()
            ) {
                if (connectionChecker.getNetworkConnectionResult()) {
                    context.getString(R.string.notification_connecting)
                } else {
                    context.getString(R.string.notification_waiting_network)
                }
            } else {
                "▼ ${
                    getReadableSpeedString(
                        currentRX - savedRX,
                        timePeriod
                    )
                } ${humanReadableByteCountBin(currentRX)}  " +
                        "▲ ${
                            getReadableSpeedString(
                                currentTX - savedTX,
                                timePeriod
                            )
                        } ${humanReadableByteCountBin(currentTX)}"
            }

            savedRX = currentRX
            savedTX = currentTX
            savedTime = currentTime

            message

        } catch (e: Exception) {
            loge("UsageStatistic tryGetMessage", e)
            ""
        }
    }

    fun isStatisticAllowed(): Boolean =
        try {
            TrafficStats.getTotalRxBytes() != TrafficStats.UNSUPPORTED.toLong()
                    && TrafficStats.getTotalTxBytes() != TrafficStats.UNSUPPORTED.toLong()
        } catch (e: Exception) {
            loge("UsageStatistic isStatisticAllowed", e)
            false
        }


    private fun initModulesLogsTimer() {
        if (timer == null || timer?.isShutdown == true) {
            timer = Executors.newSingleThreadScheduledExecutor()
        }
    }

    private fun getReadableSpeedString(fileSizeInBytes: Long, timePeriod: Long): String {

        var i = 0
        val byteUnits = arrayListOf("b/s", " kb/s", " Mb/s", " Tb/s", " Pb/s", " Eb/s", " Zb/s", " Yb/s")

        if (timePeriod == 0L || fileSizeInBytes < 0) {
            return "0 ${byteUnits[i]}"
        }

        var fileSize = fileSizeInBytes.toDouble() * 8.0

        while (fileSize / timePeriod > 1000.0) {
            fileSize /= 1000.0
            i++
        }

        return "${(fileSize / timePeriod).roundToInt()} ${byteUnits[i]}"
    }

    private fun humanReadableByteCountBin(bytes: Long): String {
        val absB = if (bytes == Long.MIN_VALUE) Long.MAX_VALUE else abs(bytes)
        if (absB < 1024) {
            return "$bytes B"
        }
        var value = absB
        val ci: CharacterIterator = StringCharacterIterator("KMGTPE")
        var i = 40
        while (i >= 0 && absB > 0xfffccccccccccccL shr i) {
            value = value shr 10
            ci.next()
            i -= 10
        }
        value *= java.lang.Long.signum(bytes).toLong()
        return String.format(Locale.ROOT, "%.1f %ciB", value / 1024.0, ci.current())
    }

}
