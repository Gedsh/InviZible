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

    Copyright 2019-2025 by Garmatin Oleksandr invizible.soft@gmail.com
 */

package pan.alexander.tordnscrypt.di.logreader

import dagger.Binds
import dagger.Module
import pan.alexander.tordnscrypt.domain.connection_records.ConnectionRecordsInteractorInterface
import pan.alexander.tordnscrypt.domain.connection_records.ConnectionLogRecordsInteractor
import pan.alexander.tordnscrypt.domain.log_reader.DNSCryptInteractorInterface
import pan.alexander.tordnscrypt.domain.log_reader.ITPDInteractorInterface
import pan.alexander.tordnscrypt.domain.log_reader.LogReaderInteractors
import pan.alexander.tordnscrypt.domain.log_reader.TorInteractorInterface

@Module
abstract class LogReaderInteractorsModule {
    @Binds
    abstract fun provideDnsCryptInteractor(
        logReaderInteractors: LogReaderInteractors
    ): DNSCryptInteractorInterface

    @Binds
    abstract fun provideTorInteractor(
        logReaderInteractors: LogReaderInteractors
    ): TorInteractorInterface

    @Binds
    abstract fun provideITPDInteractor(
        logReaderInteractors: LogReaderInteractors
    ): ITPDInteractorInterface

    @Binds
    abstract fun provideConnectionRecordsInteractor(
        logReaderInteractors: LogReaderInteractors
    ): ConnectionRecordsInteractorInterface

    @Binds
    abstract fun provideConnectionLogRecordsInteractor(
        logReaderInteractors: LogReaderInteractors
    ): ConnectionLogRecordsInteractor
}
