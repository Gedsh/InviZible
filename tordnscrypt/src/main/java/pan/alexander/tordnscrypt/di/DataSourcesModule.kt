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

package pan.alexander.tordnscrypt.di

import pan.alexander.tordnscrypt.utils.apps.AndroidInstalledAppsDataSource
import pan.alexander.tordnscrypt.data.apps.InstalledAppsDataSource
import dagger.Binds
import dagger.Module
import pan.alexander.tordnscrypt.data.bridges.*
import pan.alexander.tordnscrypt.data.connection_checker.ConnectionCheckerDataSource
import pan.alexander.tordnscrypt.data.connection_checker.ConnectionCheckerDataSourceImpl
import pan.alexander.tordnscrypt.data.dns_resolver.DnsDataSource
import pan.alexander.tordnscrypt.data.dns_resolver.DnsDataSourceImpl
import pan.alexander.tordnscrypt.data.dns_rules.DnsRulesDataSource
import pan.alexander.tordnscrypt.data.dns_rules.DnsRulesDataSourceImpl
import pan.alexander.tordnscrypt.data.dnscrypt_relays.RelaysPingDataSource
import pan.alexander.tordnscrypt.data.dnscrypt_relays.RelaysPingDataSourceImpl
import pan.alexander.tordnscrypt.data.dnscrypt_servers.ServersPingDataSource
import pan.alexander.tordnscrypt.data.dnscrypt_servers.ServersPingDataSourceImpl
import pan.alexander.tordnscrypt.data.preferences.PreferenceDataSource
import pan.alexander.tordnscrypt.data.preferences.PreferenceDataSourceImpl

import pan.alexander.tordnscrypt.data.internet_sharing.InternetSharingDataSource
import pan.alexander.tordnscrypt.data.internet_sharing.HotspotControlDataSource
import pan.alexander.tordnscrypt.utils.ap.AndroidInternetSharingDataSource
import pan.alexander.tordnscrypt.utils.ap.ApManager

@Module
abstract class DataSourcesModule {
    @Binds
    abstract fun providePreferencesDataSource(
        preferenceDataSource: PreferenceDataSourceImpl
    ): PreferenceDataSource

    @Binds
    abstract fun provideDnsDataSource(
        dnsDataSource: DnsDataSourceImpl
    ): DnsDataSource

    @Binds
    abstract fun provideInternetCheckerDataSource(
        internetCheckerDataSource: ConnectionCheckerDataSourceImpl
    ): ConnectionCheckerDataSource

    @Binds
    abstract fun provideDefaultVanillaBridgeDataSource(
        bridgeDataSource: DefaultVanillaBridgeDataSourceImpl
    ): DefaultVanillaBridgeDataSource

    @Binds
    abstract fun provideRequestBridgesDataSource(
        bridgesDataSource: RequestBridgesDataSourceImpl
    ): RequestBridgesDataSource

    @Binds
    abstract fun provideBridgesCountriesDataSource(
        bridgesCountriesDataSource: BridgesCountriesDataSourceImpl
    ): BridgesCountriesDataSource

    @Binds
    abstract fun provideDnsRulesDataSource(
        dnsDataSource: DnsRulesDataSourceImpl
    ): DnsRulesDataSource

    @Binds
    abstract fun provideDnsCryptServersPingDataSource(
        dnsCryptServersPingDataSource: ServersPingDataSourceImpl
    ): ServersPingDataSource

    @Binds
    abstract fun provideDnsCryptRelaysPingDataSource(
        dnsCryptRelaysPingDataSource: RelaysPingDataSourceImpl
    ): RelaysPingDataSource

    @Binds
    abstract fun provideInternetSharingDataSource(
        source: AndroidInternetSharingDataSource
    ): InternetSharingDataSource

    @Binds
    abstract fun provideHotspotControlDataSource(
        source: ApManager
    ): HotspotControlDataSource

    @Binds
    abstract fun provideInstalledAppsDataSource(
        source: AndroidInstalledAppsDataSource
    ): InstalledAppsDataSource
}
