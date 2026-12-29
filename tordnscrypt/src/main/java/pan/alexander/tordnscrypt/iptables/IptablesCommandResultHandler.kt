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

package pan.alexander.tordnscrypt.iptables

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.preference.PreferenceManager
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.modules.ModulesAux
import pan.alexander.tordnscrypt.utils.enums.OperationMode.ROOT_MODE
import pan.alexander.tordnscrypt.utils.logger.Logger.logi
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.*
import pan.alexander.tordnscrypt.utils.root.RootCommands
import java.util.*

class IptablesCommandResultHandler {

    @Volatile var lastIptablesCommandsReturnError = false
    private var savedError = ""
    private val retryHandler = Handler(Looper.getMainLooper())
    private var retry: Runnable? = null
    private var request = 0L
    private val pendingRequests = mutableMapOf<Long, Boolean>()
    private var replacementRequest = 0L
    private var failedRequest = 0L
    private var retryVersion = 0L
    private var closed = false

    @Synchronized
    fun beginRequest(replacesRules: Boolean = true): Long {
        if (closed) {
            return -1
        }
        request++
        if (replacesRules) {
            cancelRetry()
            replacementRequest = request
        }
        pendingRequests[request] = replacesRules
        return request
    }

    @Synchronized
    fun completeRequest(id: Long, context: Context, result: RootCommands?) {
        val replacesRules = pendingRequests.remove(id) ?: return
        if (closed || id < replacementRequest) {
            return
        }
        val output = result ?: RootCommands(listOf("Root rules were not executed; try again"))
        processResult(context, output, id, replacesRules)
    }

    @Synchronized
    fun hasPendingWork(): Boolean = pendingRequests.isNotEmpty() || retry != null

    @Synchronized
    fun close() {
        closed = true
        cancelRetry()
        pendingRequests.clear()
    }

    private fun cancelRetry() {
        retryVersion++
        retry?.let { retryHandler.removeCallbacks(it) }
        retry = null
    }

    private fun scheduleRetry(context: Context, delay: Long) {
        cancelRetry()
        val version = retryVersion
        retry = Runnable {
            synchronized(this) {
                if (!closed && version == retryVersion && retry != null) {
                    val status = ModulesStatus.getInstance()
                    if (status.mode == ROOT_MODE) {
                        retry = null
                        status.setIptablesRulesUpdateRequested(context, true)
                    } else {
                        ModulesAux.clearIptablesRules(context)
                    }
                }
            }
        }.also { retryHandler.postDelayed(it, delay) }
    }

    private fun processResult(context: Context, commands: RootCommands, id: Long, replacesRules: Boolean) {
        logi("IptablesCommandResultHandler processResult")

        val result = StringBuilder()
        for (com in commands.commands) {
            logi(com)
            result.append(com).append("\n")
        }

        if (result.isBlank()) {
            if (replacesRules && id >= failedRequest) {
                lastIptablesCommandsReturnError = false
            }
            return
        }

        val resultStr = result.toString().lowercase(Locale.ROOT)

        lastIptablesCommandsReturnError = true
        failedRequest = maxOf(failedRequest, id)

        //Prevent cyclic iptables update
        val removedDigits = resultStr.replace(Regex("\\d+"), "*")
        if (removedDigits == savedError) {
            return
        }

        savedError = removedDigits

        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        val showToastWithCommandsResultError = sharedPreferences.getBoolean(ALWAYS_SHOW_HELP_MESSAGES, false)
        val refreshRules = sharedPreferences.getBoolean(REFRESH_RULES, false)

        if (resultStr.contains("unknown option \"-w\"")) {
            sharedPreferences.edit().putBoolean(WAIT_IPTABLES, false).apply()
            scheduleRetry(context, 1000)
        } else if (refreshRules
            && (resultStr.contains(" -w ")
            || resultStr.contains("exit code=4")
            || resultStr.contains("try again")) ||
            resultStr.matches(Regex(".*tun\\d+.*"))) {
            scheduleRetry(context, 5000)
        }
        if (showToastWithCommandsResultError) {
            retryHandler.post { Toast.makeText(context, result.toString().trim(), Toast.LENGTH_LONG).show() }
        }
    }
}
