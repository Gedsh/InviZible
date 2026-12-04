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

interface ConnectionCheckerInteractor {
    fun <T : OnInternetConnectionCheckedListener> addListener(listener: T)
    fun checkInternetConnection()
    fun checkInternetConnection(retryImmediately: Boolean)
    fun checkInternetConnectionIfStale()
    suspend fun confirmTorConnectionFailure(): Boolean
    fun <T : OnInternetConnectionCheckedListener> removeListener(listener: T)
    fun getInternetConnectionResult(): Boolean
    fun setInternetConnectionResult(internetIsAvailable: Boolean)
    fun checkNetworkConnection()
    fun getNetworkConnectionResult(): Boolean
    fun setNetworkConnectionResult(networkIsAvailable: Boolean)
    fun onNetworkChanged()
    fun onInteractiveStateChanged()
    fun isFreeWiFiAccessPointDetected(): Boolean
}
