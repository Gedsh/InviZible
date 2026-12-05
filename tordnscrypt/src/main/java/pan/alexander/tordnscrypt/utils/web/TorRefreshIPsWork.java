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

package pan.alexander.tordnscrypt.utils.web;

import android.content.Context;
import android.content.SharedPreferences;

import android.os.Handler;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dagger.Lazy;
import pan.alexander.tordnscrypt.App;
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsInteractor;
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsResolutionResult;
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository;
import pan.alexander.tordnscrypt.modules.ModulesStatus;
import pan.alexander.tordnscrypt.utils.executors.CoroutineExecutor;

import static pan.alexander.tordnscrypt.di.SharedPreferencesModule.DEFAULT_PREFERENCES_NAME;
import static pan.alexander.tordnscrypt.utils.Constants.IPv4_REGEX;
import static pan.alexander.tordnscrypt.utils.Constants.IPv6_REGEX;
import static pan.alexander.tordnscrypt.utils.enums.OperationMode.ROOT_MODE;
import static pan.alexander.tordnscrypt.utils.logger.Logger.loge;
import static pan.alexander.tordnscrypt.utils.logger.Logger.logi;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.ALL_THROUGH_TOR;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.DNSCRYPT_BLOCK_IPv6;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.IPS_FOR_CLEARNET;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.IPS_FOR_CLEARNET_TETHER;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.IPS_TO_UNLOCK;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.IPS_TO_UNLOCK_TETHER;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.TOR_TETHERING;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.TOR_USE_IPV6;

import androidx.work.ListenableWorker;
import androidx.work.Worker;

import javax.inject.Inject;
import javax.inject.Named;

public class TorRefreshIPsWork {

    @Inject
    public Lazy<PreferenceRepository> preferenceRepository;
    @Inject
    @Named(DEFAULT_PREFERENCES_NAME)
    Lazy<SharedPreferences> defaultPreferences;
    @Inject
    public Lazy<DnsInteractor> dnsInteractor;
    @Inject
    public Lazy<Handler> handler;
    @Inject
    public CoroutineExecutor executor;
    @Inject
    public Context context;

    private final Pattern ipv4Pattern = Pattern.compile(IPv4_REGEX);
    private final Pattern ipv6Pattern = Pattern.compile(IPv6_REGEX);

    private final Worker worker;

    private boolean updateFault = false;

    public TorRefreshIPsWork(Worker worker) {
        App.getInstance().getDaggerComponent().inject(this);
        this.worker = worker;
    }

    public ListenableWorker.Result refreshIPs() {
        logi("TorRefreshIPsWork refreshIPs");

        try {
            updateData();

            if (updateFault) {
                updateFault = false;
                return ListenableWorker.Result.retry();
            } else {
                return ListenableWorker.Result.success();
            }
        } catch (CancellationException e) {
            return ListenableWorker.Result.failure();
        } catch (Exception e) {
            loge("TorRefreshIPsWork performBackgroundWork", e, true);
        }

        return ListenableWorker.Result.failure();
    }

    private void updateData() {
        checkCancellation();

        if (context == null) {
            return;
        }

        SharedPreferences shPref = defaultPreferences.get();
        boolean torTethering = shPref.getBoolean(TOR_TETHERING, false);
        boolean routeAllThroughTorDevice = shPref.getBoolean(ALL_THROUGH_TOR, true);
        boolean routeAllThroughTorTether = shPref.getBoolean("pref_common_tor_route_all", false);

        boolean settingsChanged = false;
        try {
            settingsChanged = updateDeviceData(routeAllThroughTorDevice);
            checkCancellation();

            if (torTethering && updateTetheringData(routeAllThroughTorTether)) {
                settingsChanged = true;
            }
        } finally {
            if (settingsChanged) {
                ModulesStatus.getInstance().setIptablesRulesUpdateRequested(context, true);
            }
        }

    }


    private boolean updateDeviceData(boolean routeAllThroughTorDevice) {
        PreferenceRepository preferences = preferenceRepository.get();
        Set<String> setUnlockHostsDevice;
        Set<String> setUnlockIPsDevice;
        if (!routeAllThroughTorDevice) {
            setUnlockHostsDevice = preferences.getStringSetPreference("unlockHosts");
            setUnlockIPsDevice = preferences.getStringSetPreference("unlockIPs");
        } else {
            setUnlockHostsDevice = preferences.getStringSetPreference("clearnetHosts");
            setUnlockIPsDevice = preferences.getStringSetPreference("clearnetIPs");
        }

        if (setUnlockHostsDevice.isEmpty() && setUnlockIPsDevice.isEmpty()) {
            return false;
        }

        SharedPreferences prefs = defaultPreferences.get();
        boolean blockIPv6DnsCrypt = prefs.getBoolean(DNSCRYPT_BLOCK_IPv6, false);
        boolean useIPv6Tor = prefs.getBoolean(TOR_USE_IPV6, true);
        boolean includeIPv6 = ModulesStatus.getInstance().getMode() != ROOT_MODE
                && (!blockIPv6DnsCrypt || useIPv6Tor);

        boolean settingsChanged;

        Set<String> unlockIPsReadyDevice = universalGetIPs(
                setUnlockHostsDevice,
                setUnlockIPsDevice,
                includeIPv6
        );

        if (unlockIPsReadyDevice.isEmpty()) {
            return false;
        }

        if (!routeAllThroughTorDevice) {
            settingsChanged = saveSettings(unlockIPsReadyDevice, IPS_TO_UNLOCK);
        } else {
            settingsChanged = saveSettings(unlockIPsReadyDevice, IPS_FOR_CLEARNET);
        }

        return settingsChanged;
    }

    private boolean updateTetheringData(boolean routeAllThroughTorTether) {
        PreferenceRepository preferences = preferenceRepository.get();
        Set<String> setUnlockHostsTether;
        Set<String> setUnlockIPsTether;
        if (!routeAllThroughTorTether) {
            setUnlockHostsTether = preferences.getStringSetPreference("unlockHostsTether");
            setUnlockIPsTether = preferences.getStringSetPreference("unlockIPsTether");
        } else {
            setUnlockHostsTether = preferences.getStringSetPreference("clearnetHostsTether");
            setUnlockIPsTether = preferences.getStringSetPreference("clearnetIPsTether");
        }

        if (setUnlockHostsTether.isEmpty() && setUnlockIPsTether.isEmpty()) {
            return false;
        }

        boolean settingsChanged;

        Set<String> unlockIPsReadyTether = universalGetIPs(setUnlockHostsTether, setUnlockIPsTether, false);

        if (unlockIPsReadyTether.isEmpty()) {
            return false;
        }

        if (!routeAllThroughTorTether) {
            settingsChanged = saveSettings(unlockIPsReadyTether, IPS_TO_UNLOCK_TETHER);
        } else {
            settingsChanged = saveSettings(unlockIPsReadyTether, IPS_FOR_CLEARNET_TETHER);
        }

        return settingsChanged;
    }

    private Set<String> universalGetIPs(Set<String> hosts, Set<String> ips, boolean includeIPv6) {


        Set<String> unlockIPsPrepared = new HashSet<>();
        Set<String> ipsReady = new HashSet<>();

        if (hosts != null && !hosts.isEmpty()) {
            for (String host : hosts) {
                checkCancellation();
                if (!host.startsWith("#")) {
                    try {
                        DnsResolutionResult resolution = dnsInteractor.get().resolveDomainWithResult(host, includeIPv6);
                        checkCancellation();
                        if (resolution.getFailure() != null) {
                            rethrowCancellation(resolution.getFailure().getCause());
                            loge("TorRefreshIPsWork get " + host, resolution.getFailure().getCause());
                            updateFault = true;
                            return ipsReady;
                        }
                        unlockIPsPrepared.addAll(resolution.getAddresses());
                    } catch (Exception e) {
                        rethrowCancellation(e);
                        loge("TorRefreshIPsWork get " + host, e);
                        updateFault = true;
                        return ipsReady;
                    }
                }
            }

            for (String unlockIPPrepared : unlockIPsPrepared) {
                checkCancellation();
                Matcher matcher;
                if (includeIPv6 && isIPv6Address(unlockIPPrepared)) {
                    matcher = ipv6Pattern.matcher(unlockIPPrepared);
                } else {
                    matcher = ipv4Pattern.matcher(unlockIPPrepared);
                }

                if (matcher.find()) {
                    ipsReady.add(unlockIPPrepared);
                }
            }

            if (ipsReady.isEmpty()) {
                updateFault = true;
            }
        }

        if (ips != null && !ips.isEmpty()) {
            for (String unlockIP : ips) {
                checkCancellation();
                Matcher matcher;
                if (includeIPv6 && isIPv6Address(unlockIP)) {
                    matcher = ipv6Pattern.matcher(unlockIP);
                } else {
                    matcher = ipv4Pattern.matcher(unlockIP);
                }

                if (matcher.find()) {
                    ipsReady.add(unlockIP);
                }
            }
        }

        return ipsReady;
    }

    private boolean isIPv6Address(String ip) {
        return ip.contains(":");
    }

    private void checkCancellation() {
        if (worker.isStopped() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("IP refresh cancelled");
        }
    }

    private void rethrowCancellation(Throwable failure) {
        if (failure instanceof InterruptedException) {
            Thread.currentThread().interrupt();
        } else if (failure instanceof CancellationException) {
            throw (CancellationException) failure;
        }
        checkCancellation();
    }

    private boolean saveSettings(Set<String> ipsToUnlock, String settingsKey) {
        checkCancellation();
        Set<String> ips = preferenceRepository.get().getStringSetPreference(settingsKey);
        if (ips.size() == ipsToUnlock.size() && ips.containsAll(ipsToUnlock) || worker.isStopped()) {
            return false;
        } else {
            preferenceRepository.get().setStringSetPreference(settingsKey, ipsToUnlock);
            return true;
        }
    }
}
