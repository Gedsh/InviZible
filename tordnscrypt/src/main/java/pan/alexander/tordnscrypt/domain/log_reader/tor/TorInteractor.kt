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

package pan.alexander.tordnscrypt.domain.log_reader.tor

import pan.alexander.tordnscrypt.domain.log_reader.ModulesLogRepository
import pan.alexander.tordnscrypt.domain.log_reader.EMPTY_LOG_DATA
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.utils.enums.ModuleState
import pan.alexander.tordnscrypt.utils.logger.Logger.loge
import java.lang.Exception
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

class TorInteractor(private val modulesLogRepository: ModulesLogRepository) {
    private val listeners = ConcurrentHashMap<Class<*>, WeakReference<OnTorLogUpdatedListener>>()
    private var parser: TorLogParser? = null
    private val modulesStatus = ModulesStatus.getInstance()

    fun <T : OnTorLogUpdatedListener> addListener(listener: T?) {
        listener?.let { listeners[listener.javaClass] = WeakReference(it) }
    }

    fun <T : OnTorLogUpdatedListener> removeListener(listener: T?) {

        listener?.let { listeners.remove(it.javaClass) }

        if (listeners.isEmpty()) {
            resetParserState()
        }
    }

    fun hasAnyListener(): Boolean {
        listeners.forEach { (key, reference) ->
            if (reference.get() == null) {
                listeners.remove(key, reference)
            }
        }
        return listeners.isNotEmpty()
    }

    fun parseTorLog() {
        try {
            parseLog()
        } catch (e: Exception) {
            loge("TorInteractor parseTorLog", e, true)
        }
    }

    fun resetParserState() {
        if (modulesStatus.torState != ModuleState.RUNNING) {
            parser = null
        }
    }

    private fun parseLog() {
        if (!hasAnyListener()) {
            return
        }

        resetParserState()

        val torLogData = when (modulesStatus.torState) {
            ModuleState.STOPPED, ModuleState.FAULT, ModuleState.UNDEFINED -> EMPTY_LOG_DATA
            else -> {
                parser = parser ?: TorLogParser(modulesLogRepository)
                parser?.parseLog()
            }
        }

        listeners.forEach { listener ->
            val target = listener.value.get()
            if (target?.isActive() == true) {
                torLogData?.let { target.onTorLogUpdated(it) }
            } else {
                listeners.remove(listener.key, listener.value)
                if (listeners.isEmpty()) {
                    resetParserState()
                }
            }
        }
    }
}
