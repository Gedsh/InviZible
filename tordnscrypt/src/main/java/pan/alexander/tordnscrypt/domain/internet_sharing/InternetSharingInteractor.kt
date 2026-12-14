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

package pan.alexander.tordnscrypt.domain.internet_sharing

import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class InternetSharingInteractor @Inject constructor(
    private val repository: InternetSharingRepository
) {
    fun getSharingAddress(): String? = selectSharingAddress(repository.getLocalNetworkState())

    private fun selectSharingAddress(state: LocalNetworkState): String? =
        state.hotspot?.address ?: state.wifi?.address ?: state.ethernet?.address

    fun getHotspotState(): HotspotState = repository.getLocalNetworkState().hotspotState
    fun getTetheringState(): TetheringState = repository.getTetheringState()
    fun getTetheredIpv4Interfaces(): List<LocalIpv4Interface> =
        repository.getLocalNetworkState().tetheredIpv4Interfaces
    fun addListener(listener: Runnable) = repository.addListener(listener)
    fun removeListener(listener: Runnable) = repository.removeListener(listener)
    fun setTetherInterfaceNames(names: List<String>?) = repository.setTetherInterfaceNames(names)
    fun resetTetherInterfaceNames() = repository.resetTetherInterfaceNames()
    fun toggleHotspot(): Boolean = repository.toggleHotspot()
}
