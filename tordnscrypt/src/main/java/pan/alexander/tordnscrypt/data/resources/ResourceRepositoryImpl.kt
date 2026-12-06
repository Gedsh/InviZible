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

package pan.alexander.tordnscrypt.data.resources

import pan.alexander.tordnscrypt.domain.resources.ResourceRepository
import pan.alexander.tordnscrypt.utils.resources.ResourceManager
import javax.inject.Inject

class ResourceRepositoryImpl @Inject constructor(
    private val resourceManager: ResourceManager
): ResourceRepository {
    override fun getPleaseWaitString(): String = resourceManager.getPleaseWaitString()

    override fun getWrongIpString(): String = resourceManager.getWrongIpString()

    override fun getNoAddressesString(): String = resourceManager.getNoAddressesString()
}
