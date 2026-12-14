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

package pan.alexander.tordnscrypt.data.internet_sharing

import pan.alexander.tordnscrypt.domain.internet_sharing.LocalNetworkState
import pan.alexander.tordnscrypt.domain.internet_sharing.TetheringState

/** Platform adapters publish plain snapshots and signal changes through listeners. */
interface InternetSharingDataSource {
    fun getLocalNetworkState(): LocalNetworkState
    fun getTetheringState(): TetheringState
    fun addListener(listener: Runnable)
    fun removeListener(listener: Runnable)
    fun setTetherInterfaceNames(names: List<String>?)
    fun resetTetherInterfaceNames()
}
