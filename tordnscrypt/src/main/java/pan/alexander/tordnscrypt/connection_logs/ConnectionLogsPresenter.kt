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

package pan.alexander.tordnscrypt.connection_logs

import dagger.Lazy
import pan.alexander.tordnscrypt.domain.connection_records.ConnectionLogRecordsInteractor
import pan.alexander.tordnscrypt.domain.connection_records.OnConnectionLogRecordsUpdatedListener
import pan.alexander.tordnscrypt.domain.connection_records.entities.ConnectionLogRecord
import pan.alexander.tordnscrypt.modules.ModulesStatus
import javax.inject.Inject

class ConnectionLogsPresenter @Inject constructor(
    private val interactor: Lazy<ConnectionLogRecordsInteractor>,
    private val mapper: ConnectionLogRowMapper
) : OnConnectionLogRecordsUpdatedListener {
    interface View {
        fun showConnectionRecords(records: List<ConnectionLogRow>, onDisplayed: () -> Unit)
    }

    private var view: View? = null
    private var autoScroll = true
    private var displayedRecords: List<ConnectionLogRow>? = null
    private var pendingRecords: List<ConnectionLogRow>? = null
    private var displayVersion = 0L
    private var logsActive: Boolean? = null
    private var loggingEnabled = true

    @Synchronized
    fun onResume(view: View, loggingEnabled: Boolean = true) {
        if (this.view != null) {
            return
        }
        this.view = view
        displayVersion++
        displayedRecords = null
        pendingRecords = null
        logsActive = null
        this.loggingEnabled = loggingEnabled
        if (loggingEnabled) {
            interactor.get().addOnConnectionRecordsUpdatedListener(this)
        } else {
            onConnectionRecordsUpdated(emptyList())
        }
    }

    @Synchronized
    fun onPause() {
        if (view == null) {
            return
        }
        view = null
        displayVersion++
        pendingRecords = null
        if (loggingEnabled) {
            interactor.get().removeOnConnectionRecordsUpdatedListener(this)
        }
    }

    @Synchronized
    fun setLoggingEnabled(enabled: Boolean) {
        if (loggingEnabled == enabled) {
            return
        }
        loggingEnabled = enabled
        displayVersion++
        if (view == null) {
            return
        }
        if (enabled) {
            interactor.get().addOnConnectionRecordsUpdatedListener(this)
        } else {
            interactor.get().removeOnConnectionRecordsUpdatedListener(this)
        }
        displayedRecords = null
        pendingRecords = null
        onConnectionRecordsUpdated(emptyList())
    }

    @Synchronized
    fun isLoggingActive() = loggingEnabled && ModulesStatus.getInstance().isConnectionLogActive

    @Synchronized
    fun setAutoScroll(allowed: Boolean) {
        autoScroll = allowed
        if (!allowed) {
            displayVersion++
            pendingRecords = null
        }
    }

    @Synchronized
    fun isAutoScrollAllowed() = autoScroll

    @Synchronized
    fun onLoggingStateChanged(active: Boolean) {
        if (logsActive != active) {
            displayVersion++
            logsActive = active
            displayedRecords = null
            pendingRecords = null
        }
    }

    override fun onConnectionRecordsUpdated(records: List<ConnectionLogRecord>) {
        val target: View
        val version: Long
        val entries: List<ConnectionLogRecord>
        synchronized(this) {
            target = view ?: return
            onLoggingStateChanged(isLoggingActive())
            entries = if (loggingEnabled) records else emptyList()
            if (!autoScroll && entries.isNotEmpty()) {
                return
            }
            version = displayVersion
        }
        val rows = mapper.map(entries)
        synchronized(this) {
            if (view !== target
                || version != displayVersion
                || rows == displayedRecords && pendingRecords == null
                || rows == pendingRecords
            ) {
                return
            }
            pendingRecords = rows
            target.showConnectionRecords(rows) {
                recordsDisplayed(target, version, rows)
            }
        }
    }

    @Synchronized
    private fun recordsDisplayed(target: View, version: Long, records: List<ConnectionLogRow>) {
        if (view === target && version == displayVersion && pendingRecords == records) {
            displayedRecords = records
            pendingRecords = null
        }
    }

    @Synchronized
    override fun isActive() = view != null
}
