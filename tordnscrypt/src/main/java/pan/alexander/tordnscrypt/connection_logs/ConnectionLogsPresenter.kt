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
import pan.alexander.tordnscrypt.domain.connection_records.ConnectionRecordsInteractorInterface
import pan.alexander.tordnscrypt.domain.connection_records.OnConnectionRecordsUpdatedListener
import pan.alexander.tordnscrypt.modules.ModulesStatus
import javax.inject.Inject

class ConnectionLogsPresenter @Inject constructor(
    private val interactor: Lazy<ConnectionRecordsInteractorInterface>
) : OnConnectionRecordsUpdatedListener {
    interface View {
        fun showConnectionRecords(html: String, onDisplayed: () -> Unit)
    }

    private var view: View? = null
    private var autoScroll = true
    private var displayedRecords: String? = null
    private var pendingRecords: String? = null
    private var logsActive: Boolean? = null
    private var loggingEnabled = true

    @Synchronized
    fun onResume(view: View, loggingEnabled: Boolean = true) {
        if (this.view != null) {
            return
        }
        this.view = view
        displayedRecords = null
        pendingRecords = null
        logsActive = null
        this.loggingEnabled = loggingEnabled
        if (loggingEnabled) {
            interactor.get().addOnConnectionRecordsUpdatedListener(this)
        } else {
            onConnectionRecordsUpdated("")
        }
    }

    @Synchronized
    fun onPause() {
        if (view == null) {
            return
        }
        view = null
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
        onConnectionRecordsUpdated("")
    }

    @Synchronized
    fun isLoggingActive() = loggingEnabled && ModulesStatus.getInstance().isConnectionLogActive

    @Synchronized
    fun setAutoScroll(allowed: Boolean) {
        autoScroll = allowed
        if (!allowed) {
            pendingRecords = null
        }
    }

    @Synchronized
    fun isAutoScrollAllowed() = autoScroll

    @Synchronized
    fun onLoggingStateChanged(active: Boolean) {
        if (logsActive != active) {
            logsActive = active
            displayedRecords = null
            pendingRecords = null
        }
    }

    @Synchronized
    override fun onConnectionRecordsUpdated(connectionRecords: String) {
        val target = view ?: return
        onLoggingStateChanged(isLoggingActive())
        val records = if (loggingEnabled) connectionRecords else ""
        val html = records.removePrefix("<br />")
        if ((!autoScroll && html.isNotBlank())
            || records == displayedRecords && pendingRecords == null
            || records == pendingRecords) {
            return
        }
        pendingRecords = records
        target.showConnectionRecords(html) {
            recordsDisplayed(target, records)
        }
    }

    @Synchronized
    private fun recordsDisplayed(target: View, records: String) {
        if (view === target && pendingRecords == records) {
            displayedRecords = records
            pendingRecords = null
        }
    }

    @Synchronized
    override fun isActive() = view != null
}
