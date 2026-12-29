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

package pan.alexander.tordnscrypt.utils.root

import android.content.SharedPreferences
import android.os.ResultReceiver
import android.os.Bundle
import com.jrummyapps.android.shell.Shell
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import pan.alexander.tordnscrypt.di.CoroutinesModule
import pan.alexander.tordnscrypt.di.SharedPreferencesModule
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import pan.alexander.tordnscrypt.settings.PathVars
import pan.alexander.tordnscrypt.utils.logger.Logger.loge
import pan.alexander.tordnscrypt.utils.logger.Logger.logw
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.AUTO_START_DELAY
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.ROOT_IS_AVAILABLE
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.SAVE_ROOT_LOGS
import pan.alexander.tordnscrypt.utils.root.RootCommandsMark.BOOT_BROADCAST_MARK
import pan.alexander.tordnscrypt.utils.root.RootCommandsMark.IPTABLES_MARK
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.lang.Exception
import javax.inject.Inject
import javax.inject.Named
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

private const val ATTEMPTS_TO_OPEN_ROOT_CONSOLE = 5
private const val ATTEMPTS_TO_EXECUTE_COMMAND = 3
private const val NOTIFICATION_UPDATE_INTERVAL_MSEC = 200L
private const val MAX_EXECUTION_TIME_SEC = 300

@ExperimentalCoroutinesApi
class RootExecutor @Inject constructor(
    private val pathVars: dagger.Lazy<PathVars>,
    private val preferenceRepository: dagger.Lazy<PreferenceRepository>,
    @param:Named(SharedPreferencesModule.DEFAULT_PREFERENCES_NAME)
    private val defaultPreferences: dagger.Lazy<SharedPreferences>,
    private val dispatcherMain: MainCoroutineDispatcher,
    @Named(CoroutinesModule.DISPATCHER_IO)
    dispatcherIo: CoroutineDispatcher,
    private val consoleFactory: RootConsoleFactory,
) {

    var onCommandsProgressListener: OnCommandsProgressListener? = null
    var onCommandsDoneListener: OnCommandsDoneListener? = null

    private val wordRegex by lazy { Regex("\\w+") }

    private val coroutineScope = CoroutineScope(
        SupervisorJob() +
                dispatcherIo.limitedParallelism(1) +
                CoroutineName("RootExecutor") +
                CoroutineExceptionHandler {
                _, throwable ->
            loge("RootExecutor uncaught exception", throwable, true)
        }
    )

    @Volatile
    private var console: Shell.Console? = null

    private val commandsInProgress = Channel<CommandsWithMark>(
        capacity = 10,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
        onUndeliveredElement = { it.receiver?.send(1, null) }
    )

    init {
        commandsInProgress.receiveAsFlow().onEach {
            var results: List<String>? = null
            try {
                withTimeout((MAX_EXECUTION_TIME_SEC * 1000L).milliseconds) {
                    results = executeCommands(it.commands, it.mark)
                    commandsDone(results.orEmpty(), it.mark)
                }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                loge("RootExecutor commands take too long", e)
                val failure = listOf("Commands take too long, more than $MAX_EXECUTION_TIME_SEC seconds")
                results = failure
                commandsDone(failure, it.mark)
            } catch (e: CancellationException) {
                results = listOf("Root command execution was cancelled")
                throw e
            } catch (e: Exception) {
                loge("RootExecutor execute", e)
                val failure = listOf(e.message ?: "")
                results = failure
                commandsDone(failure, it.mark)
                if (e is RootExecService.RootConsoleClosedException) {
                    preferenceRepository.get().setBoolPreference(ROOT_IS_AVAILABLE, false)
                }
            } finally {
                it.receiver?.send(0, results?.let { output ->
                    Bundle().apply { putSerializable("CommandsResult", RootCommands(output)) }
                })
            }
        }.catch {
            if (it is CancellationException) {
                throw it
            }
            loge("RootExecutor collect exception", it, true)
        }.launchIn(coroutineScope)
    }

    fun execute(
        commands: List<String>,
        @RootCommandsMark mark: Int,
        receiver: ResultReceiver?
    ) {
        if (commandsInProgress.trySend(CommandsWithMark(commands, mark, receiver)).isFailure) {
            receiver?.send(1, null)
        }
    }

    fun stopExecutor() {
        // Cancellation releases queued receivers as well as the in-progress receiver's finally block.
        commandsInProgress.cancel()
        coroutineScope.launch {
            closeRootCommandShell()
            coroutineScope.cancel()
        }
    }

    private suspend fun executeCommands(
        commands: List<String>,
        @RootCommandsMark mark: Int
    ): List<String> {

        var startTime = System.currentTimeMillis()

        if (mark == BOOT_BROADCAST_MARK) {
            makeAutostartDelayIfRequired()
        }

        val commandsFiltered = commands.filter {
            it.contains(wordRegex)
        }

        val results = commandsFiltered.mapIndexed { index, command ->
            var result: String
            var attempts = 0
            do {

                if (!currentCoroutineContext().isActive) {
                    throw CancellationException("Commands take too long. Next command $command")
                }

                if (attempts > 0) {
                    delay((attempts * 100L).milliseconds)
                }

                result = executeCommand(command)?.let {
                    getResult(command, it)
                } ?: "Root console error"

                attempts++
            } while (
                result.isNotBlank()
                && attempts < ATTEMPTS_TO_EXECUTE_COMMAND
                && mark == IPTABLES_MARK
            )


            val currentTime = System.currentTimeMillis()
            if (currentTime - startTime > NOTIFICATION_UPDATE_INTERVAL_MSEC) {
                startTime = currentTime
                updateNotificationProgress(
                    ((index + 1) / commandsFiltered.size.toFloat() * 100).roundToInt()
                )
            }

            return@mapIndexed result
        }.filter {
            it.contains(wordRegex)
        }

        updateNotificationProgress(100)

        delay(NOTIFICATION_UPDATE_INTERVAL_MSEC.milliseconds)

        if (preferenceRepository.get().getBoolPreference(SAVE_ROOT_LOGS)) {
            saveToFile(commandsFiltered, results)
        }

        return results

    }

    private suspend fun updateNotificationProgress(progress: Int) = withContext(dispatcherMain) {
        onCommandsProgressListener?.onCommandsProgress(progress)
    }

    private suspend fun commandsDone(results: List<String>, mark: Int) =
        withContext(dispatcherMain) {
            onCommandsDoneListener?.onCommandsDone(results, mark)
        }

    private suspend fun makeAutostartDelayIfRequired() {
        try {
            val delay = defaultPreferences.get().getString(AUTO_START_DELAY, "0")
            delay?.let {
                if (it != "0") {
                    delay((it.toLong() * 1000).milliseconds)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loge("RootExecutor makeAutostartDelay", e)
        }
    }

    private suspend fun executeCommand(command: String): ExecutionResult? {

        if (console?.isClosed != false) {
            openCommandShell()
        }

        val console = console
        if (console?.isClosed != false) {
            throw RootExecService.RootConsoleClosedException()
        }

        return try {
            currentCoroutineContext().ensureActive()
            val commandResult = console.run(command)

            ExecutionResult(
                commandResult.exitCode,
                commandResult.stdout,
                commandResult.stderr
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loge("RootExecutor executeCommand", e)
            null
        }
    }

    private suspend fun openCommandShell() {
        closeRootCommandShell()

        var attempts = 0

        do {
            currentCoroutineContext().ensureActive()
            if (attempts > 0) {
                delay((attempts * 1000L).milliseconds)
            }
            attempts++
            try {
                console = consoleFactory.open()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loge("RootExecutor openCommandShell", e)
            }
        } while (console?.isClosed != false && attempts < ATTEMPTS_TO_OPEN_ROOT_CONSOLE)

        if (console?.isClosed != false) {
            loge("RootExecutor cannot openCommandShell")
        }

    }

    private fun closeRootCommandShell() {
        try {
            console?.let { console ->
                if (!console.isClosed) {
                    console.close()
                }
            }
            console = null
        } catch (e: Exception) {
            loge("RootExecutor closeRootCommandShell", e)
        }
    }

    private fun getResult(command: String, commandResult: ExecutionResult): String {

        val results = mutableListOf<String>()

        if (commandResult.exitCode !in 0..2) {
            results.add("Exit code=${commandResult.exitCode}")
        }

        val out = commandResult.stdOut.filter {
            it.contains(wordRegex)
        }
        if (out.isNotEmpty()) {
            results.add("STDOUT=${out.joinToString("; ")}")
        }

        val err = commandResult.stdErr.filter {
            it.contains(wordRegex)
        }.map {
            it.replace(
                ", Try `iptables -h' or 'iptables --help' for more information.",
                ""
            )
        }
        if (err.isNotEmpty()) {
            results.add("STDERR=${err.joinToString("; ")}")
        }

        val result = if (results.isNotEmpty()) {
            results.joinToString(", ")
        } else {
            ""
        }

        if (result.isNotEmpty()) {
            logw("Warning executing root command. Result: $result Command: $command")
        }

        return result

    }

    private fun saveToFile(commands: List<String>, commandResults: List<String>) {
        try {
            var logsDir = File(pathVars.get().appDataDir, "logs")

            if (!logsDir.isDirectory) {
                logsDir.mkdirs()
                logsDir = File(pathVars.get().appDataDir, "logs")
            }

            if (!logsDir.isDirectory) {
                throw IOException("Unable to create logs dir")
            }

            FileOutputStream(File(logsDir, "RootExec.log"), true)
                .bufferedWriter().use { writer ->

                    writer.appendLine("********************")

                    writer.appendLine("COMMANDS")
                    commands.forEach { command ->
                        command.split("; ").forEach {
                            writer.appendLine(it)
                        }
                    }
                    writer.appendLine("--------------------")

                    writer.appendLine("RESULT")
                    commandResults.forEach {
                        writer.appendLine(it)
                    }

                    writer.appendLine("********************")
                }
        } catch (e: Exception) {
            loge("RootExecutor saveToFile", e)
        }
    }

    data class CommandsWithMark(
        val commands: List<String>,
        val mark: Int,
        val receiver: ResultReceiver?
    )

    data class ExecutionResult(
        val exitCode: Int,
        val stdOut: List<String>,
        val stdErr: List<String>
    )

    interface OnCommandsDoneListener {
        fun onCommandsDone(results: List<String>, mark: Int)
    }

    interface OnCommandsProgressListener {
        fun onCommandsProgress(progress: Int)
    }
}
