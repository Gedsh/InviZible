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

package pan.alexander.tordnscrypt.data.connection_records

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Build
import pan.alexander.tordnscrypt.domain.connection_records.entities.ConnectionData
import pan.alexander.tordnscrypt.utils.logger.Logger.logi
import pan.alexander.tordnscrypt.utils.logger.Logger.logw
import pan.alexander.tordnscrypt.vpn.service.ServiceVPN
import pan.alexander.tordnscrypt.vpn.service.ServiceVPN.VPNBinder
import java.lang.ref.WeakReference
import javax.inject.Inject

class ConnectionRecordsGetter @Inject constructor(
    private val context: Context
) {

    private var serviceConnection: RecordsServiceConnection? = null
    private var serviceVPN: WeakReference<ServiceVPN>? = null

    private inner class RecordsServiceConnection : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            synchronized(this@ConnectionRecordsGetter) {
                if (serviceConnection !== this) {
                    return
                }
                if (service is VPNBinder) {
                    serviceVPN = WeakReference(service.service)
                } else {
                    unbindVPNService()
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            synchronized(this@ConnectionRecordsGetter) {
                if (serviceConnection === this) {
                    serviceVPN = null
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                        unbindVPNService()
                    }
                }
            }
        }

        override fun onBindingDied(name: ComponentName) {
            releaseIfCurrent()
        }

        override fun onNullBinding(name: ComponentName) {
            releaseIfCurrent()
        }

        private fun releaseIfCurrent() {
            synchronized(this@ConnectionRecordsGetter) {
                if (serviceConnection === this) {
                    unbindVPNService()
                }
            }
        }
    }

    @Synchronized
    fun getConnectionRawRecords(): Map<ConnectionData, Long> {
        if (serviceConnection == null) {
            bindToVPNService()
        }

        val rawRecords = try {
            serviceVPN?.get()?.dnsQueryRawRecords ?: emptyMap<ConnectionData, Long>()
        } catch (e: Exception) {
            logw("ConnectionRecordsGetter getConnectionRawRecords", e)
            emptyMap<ConnectionData, Long>()
        }

        return rawRecords
    }

    @Synchronized
    fun clearConnectionRawRecords() {
        try {
            serviceVPN?.get()?.clearDnsQueryRawRecords()
        } catch (e: java.lang.Exception) {
            logw("ConnectionRecordsGetter clearConnectionRawRecords", e)
        }
    }

    fun connectionRawRecordsNoMoreRequired() {
        unbindVPNService()
    }

    private fun bindToVPNService() {
        val connection = RecordsServiceConnection()
        serviceConnection = connection
        logi("ConnectionRecordsGetter bind to VPN service")
        try {
            val intent = Intent(context, ServiceVPN::class.java)
            if (!context.bindService(intent, connection, Context.BIND_IMPORTANT)) {
                unbindVPNService()
            }
        } catch (e: Exception) {
            logw("ConnectionRecordsGetter bindToVPNService", e)
            unbindVPNService()
        }
    }

    @Synchronized
    private fun unbindVPNService() {
        val connection = serviceConnection ?: return
        serviceConnection = null
        serviceVPN = null
        logi("ConnectionRecordsGetter unbind VPN service")
        try {
            context.unbindService(connection)
        } catch (e: Exception) {
            logw("ConnectionRecordsGetter unbindVPNService", e)
        }
    }
}
