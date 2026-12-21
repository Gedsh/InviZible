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

package pan.alexander.tordnscrypt.domain.connection_records

import android.content.SharedPreferences
import pan.alexander.tordnscrypt.App
import pan.alexander.tordnscrypt.di.SharedPreferencesModule
import pan.alexander.tordnscrypt.di.logreader.LogReaderScope
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.domain.connection_records.entities.ConnectionLogRecord
import pan.alexander.tordnscrypt.utils.logger.Logger.loge
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.CONNECTION_LOGS
import java.lang.Exception
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Named

@LogReaderScope
class ConnectionRecordsInteractor @Inject constructor(
    private val connectionRecordsRepository: ConnectionRecordsRepository,
    private val converter: dagger.Lazy<ConnectionRecordsConverter>,
    @param:Named(SharedPreferencesModule.DEFAULT_PREFERENCES_NAME)
    private val defaultPreferences: dagger.Lazy<SharedPreferences>
) {
    private val applicationContext = App.instance.applicationContext
    private val recordListeners =
        ConcurrentHashMap<Class<*>, WeakReference<OnConnectionLogRecordsUpdatedListener>>()

    fun addRecordListener(listener: OnConnectionLogRecordsUpdatedListener) {
        recordListeners[listener.javaClass] = WeakReference(listener)
    }

    fun removeRecordListener(listener: OnConnectionLogRecordsUpdatedListener) {
        recordListeners.remove(listener.javaClass)
    }

    fun hasAnyListener(): Boolean {
        recordListeners.forEach { (key, reference) ->
            if (reference.get() == null) {
                recordListeners.remove(key, reference)
            }
        }
        return recordListeners.isNotEmpty()
    }

    fun convertRecords() {
        try {
            convert()
        } catch (e: Exception) {
            loge("ConnectionRecordsInteractor", e, true)
        }
    }

    fun clearConnectionRecords() {
        connectionRecordsRepository.clearConnectionRawRecords()
    }

    fun stopConverter(forceStop: Boolean = false) {
        if (!hasAnyListener() || forceStop) {
            connectionRecordsRepository.connectionRawRecordsNoMoreRequired()
            converter.get().onStop()
        }
    }

    private fun convert() {
        val context = applicationContext

        if (context == null || !hasAnyListener() || isRealTimeLogsDisabled()) {
            return
        }

        val status = ModulesStatus.getInstance()
        if (!status.isConnectionLogActive) {
            notifyEmptyRecords()
            return
        }

        val rawConnections = try {
            connectionRecordsRepository.getRawConnectionRecords()
        } catch (e: Exception) {
            loge("ConnectionRecordsInteractor getRawConnectionRecords", e, true)
            return
        }

        if (rawConnections.isEmpty()) {
            notifyEmptyRecords()
            return
        }

        val connectionRecords = try {
            converter.get().convertRecords(rawConnections)
                .sortedBy { it.time }
        } catch (e: Exception) {
            loge("ConnectionRecordsInteractor convertRecords", e, true)
            return
        }

        if (connectionRecords.isEmpty()) {
            notifyEmptyRecords()
            return
        }

        if (recordListeners.isNotEmpty()) {
            notifyRecordListeners(ConnectionLogRecord.snapshot(connectionRecords))
        }
    }

    private fun notifyEmptyRecords() {
        notifyRecordListeners(emptyList())
    }

    private fun notifyRecordListeners(records: List<ConnectionLogRecord>) {
        recordListeners.forEach { (key, reference) ->
            val target = reference.get()
            if (target?.isActive() == true) {
                target.onConnectionRecordsUpdated(records)
            } else {
                recordListeners.remove(key, reference)
            }
        }
    }

    private fun isRealTimeLogsDisabled() =
        !defaultPreferences.get().getBoolean(CONNECTION_LOGS, true)
}
