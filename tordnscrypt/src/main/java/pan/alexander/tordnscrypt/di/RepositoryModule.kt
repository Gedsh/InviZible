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

import pan.alexander.tordnscrypt.data.apps.InstalledAppsRepositoryImpl
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsRepository
import dagger.Binds
import dagger.Module
import pan.alexander.tordnscrypt.data.bridges.BridgesCountriesRepositoryImpl
import pan.alexander.tordnscrypt.data.bridges.DefaultVanillaBridgeRepositoryImpl
import pan.alexander.tordnscrypt.data.bridges.RequestBridgesRepositoryImpl
import pan.alexander.tordnscrypt.data.connection_checker.ConnectionCheckerRepositoryImpl
import pan.alexander.tordnscrypt.data.dns_resolver.DnsRepositoryImpl
import pan.alexander.tordnscrypt.data.dns_rules.DnsRulesRepositoryImpl
import pan.alexander.tordnscrypt.data.dnscrypt_relays.RelaysPingRepositoryImpl
import pan.alexander.tordnscrypt.data.dnscrypt_servers.ServersPingRepositoryImpl
import pan.alexander.tordnscrypt.data.preferences.PreferenceRepositoryImpl
import pan.alexander.tordnscrypt.data.resources.ResourceRepositoryImpl
import pan.alexander.tordnscrypt.data.tor_ips.SiteAddressesRepositoryImpl
import pan.alexander.tordnscrypt.domain.bridges.BridgesCountriesRepository
import pan.alexander.tordnscrypt.domain.bridges.DefaultVanillaBridgeRepository
import pan.alexander.tordnscrypt.domain.bridges.RequestBridgesRepository
import pan.alexander.tordnscrypt.domain.connection_checker.ConnectionCheckerRepository
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsRepository
import pan.alexander.tordnscrypt.domain.dns_rules.DnsRulesRepository
import pan.alexander.tordnscrypt.domain.dnscrypt_relays.RelaysPingRepository
import pan.alexander.tordnscrypt.domain.dnscrypt_servers.ServersPingRepository
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import pan.alexander.tordnscrypt.domain.resources.ResourceRepository
import pan.alexander.tordnscrypt.domain.tor_ips.SiteAddressesRepository

import pan.alexander.tordnscrypt.data.internet_sharing.InternetSharingRepositoryImpl
import pan.alexander.tordnscrypt.domain.internet_sharing.InternetSharingRepository

@Module
abstract class RepositoryModule {

    @Binds
    abstract fun providePreferenceRepository(repository: PreferenceRepositoryImpl): PreferenceRepository

    @Binds
    abstract fun provideDnsRepository(repository: DnsRepositoryImpl): DnsRepository

    @Binds
    abstract fun provideInternetCheckingRepository(
        repository: ConnectionCheckerRepositoryImpl
    ): ConnectionCheckerRepository

    @Binds
    abstract fun provideResourceRepository(
        resourcesRepository: ResourceRepositoryImpl
    ): ResourceRepository

    @Binds
    abstract fun provideDefaultVanillaBridgeRepository(
        bridgeRepository: DefaultVanillaBridgeRepositoryImpl
    ): DefaultVanillaBridgeRepository

    @Binds
    abstract fun provideRequestBridgesRepository(
        bridgesRepository: RequestBridgesRepositoryImpl
    ): RequestBridgesRepository

    @Binds
    abstract fun provideBridgesCountriesRepository(
        bridgesCountriesRepository: BridgesCountriesRepositoryImpl
    ): BridgesCountriesRepository

    @Binds
    abstract fun provideDnsRulesRepository(
        dnsRulesRepository: DnsRulesRepositoryImpl
    ): DnsRulesRepository

    @Binds
    abstract fun provideDnsCryptServersPingRepository(
        dnsCryptServersPingRepository: ServersPingRepositoryImpl
    ): ServersPingRepository

    @Binds
    abstract fun provideDnsCryptRelaysPingRepository(
        dnsCryptRelaysPingRepository: RelaysPingRepositoryImpl
    ): RelaysPingRepository

    @Binds
    abstract fun provideSiteAddressesRepository(
        repository: SiteAddressesRepositoryImpl
    ): SiteAddressesRepository

    @Binds
    abstract fun provideInternetSharingRepository(
        repository: InternetSharingRepositoryImpl
    ): InternetSharingRepository

    @Binds
    abstract fun provideInstalledAppsRepository(
        repository: InstalledAppsRepositoryImpl
    ): InstalledAppsRepository
}
