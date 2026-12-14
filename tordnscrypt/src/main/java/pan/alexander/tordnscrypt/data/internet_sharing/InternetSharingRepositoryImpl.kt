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

import pan.alexander.tordnscrypt.domain.internet_sharing.InternetSharingRepository
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class InternetSharingRepositoryImpl @Inject constructor(
    private val source: InternetSharingDataSource,
    private val hotspotControl: HotspotControlDataSource
) : InternetSharingRepository {
    override fun getLocalNetworkState() = source.getLocalNetworkState()
    override fun getTetheringState() = source.getTetheringState()
    override fun addListener(listener: Runnable) = source.addListener(listener)
    override fun removeListener(listener: Runnable) = source.removeListener(listener)
    override fun setTetherInterfaceNames(names: List<String>?) = source.setTetherInterfaceNames(names)
    override fun resetTetherInterfaceNames() = source.resetTetherInterfaceNames()
    override fun toggleHotspot() = hotspotControl.toggleHotspot()
}
