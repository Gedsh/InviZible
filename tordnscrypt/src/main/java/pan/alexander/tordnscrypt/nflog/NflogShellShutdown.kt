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
    along with InviZible Pro. If not, see <http://www.gnu.org/licenses/>.

    Copyright 2019-2026 by Garmatin Oleksandr invizible.soft@gmail.com
 */

package pan.alexander.tordnscrypt.nflog

import com.jrummyapps.android.shell.Shell
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import pan.alexander.tordnscrypt.utils.logger.Logger.loge
import kotlin.time.Duration.Companion.milliseconds

private const val TIMEOUT_TO_CLOSE_NFLOG_MS = 10_000L

internal suspend fun shutdownNflogShell(shell: Shell.Interactive, stopNflog: suspend () -> Unit) {
    var idle = false
    try {
        idle = withTimeoutOrNull(TIMEOUT_TO_CLOSE_NFLOG_MS.milliseconds) {
            while (shell.isRunning && !shell.isIdle) {
                delay(100.milliseconds)
                stopNflog()
            }
            shell.isIdle
        } == true
        if (!idle) loge("NflogManager timed out closing shell")
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        loge("NflogManager closeNflogShell", e)
    } finally {
        // These calls do not suspend, so cancellation cannot skip releasing the shell.
        if (!idle) {
            runCatching { shell.kill() }
                .onFailure { loge("NflogManager force shell termination", it) }
        }
        try {
            shell.close()
        } catch (e: Exception) {
            loge("NflogManager close shell", e)
            runCatching { shell.kill() }
                .onFailure { loge("NflogManager force shell termination", it) }
        }
    }
}
