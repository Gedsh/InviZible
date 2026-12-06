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
import androidx.work.ListenableWorker;
import androidx.work.Worker;
import java.util.Set;
import java.util.concurrent.CancellationException;
import dagger.Lazy;
import javax.inject.Inject;
import javax.inject.Named;
import pan.alexander.tordnscrypt.App;
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsInteractor;
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsResolutionResult;
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository;
import pan.alexander.tordnscrypt.domain.tor_ips.SiteInput;
import pan.alexander.tordnscrypt.domain.tor_ips.TorIpsInteractor;
import pan.alexander.tordnscrypt.settings.tor_ips.DomainEntity;
import pan.alexander.tordnscrypt.settings.tor_ips.DomainIpEntity;
import pan.alexander.tordnscrypt.modules.ModulesStatus;
import pan.alexander.tordnscrypt.utils.executors.CoroutineExecutor;
import static pan.alexander.tordnscrypt.di.SharedPreferencesModule.DEFAULT_PREFERENCES_NAME;
import static pan.alexander.tordnscrypt.utils.enums.OperationMode.ROOT_MODE;
import static pan.alexander.tordnscrypt.utils.logger.Logger.loge;
import static pan.alexander.tordnscrypt.utils.logger.Logger.logi;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.*;

public class TorRefreshIPsWork {
    @Inject public Lazy<PreferenceRepository> preferenceRepository;
    @Inject @Named(DEFAULT_PREFERENCES_NAME) Lazy<SharedPreferences> defaultPreferences;
    @Inject public Lazy<DnsInteractor> dnsInteractor;
    @Inject public Lazy<TorIpsInteractor> torIpsInteractor;
    @Inject public Lazy<Handler> handler;
    @Inject public CoroutineExecutor executor;
    @Inject public Context context;
    private final Worker worker;
    private boolean updateFault;

    public TorRefreshIPsWork(Worker worker) {
        App.getInstance().getDaggerComponent().inject(this);
        this.worker = worker;
    }

    public ListenableWorker.Result refreshIPs() {
        logi("TorRefreshIPsWork refreshIPs");
        updateFault = false;
        try {
            updateData();
            return updateFault ? ListenableWorker.Result.retry() : ListenableWorker.Result.success();
        } catch (CancellationException e) {
            return ListenableWorker.Result.failure();
        } catch (Exception e) {
            loge("TorRefreshIPsWork performBackgroundWork", e, true);
            return ListenableWorker.Result.failure();
        }
    }

    private void updateData() {
        checkCancellation();
        if (context == null) return;
        SharedPreferences prefs = defaultPreferences.get();
        boolean includeIPv6 = ModulesStatus.getInstance().getMode() != ROOT_MODE
                && (!prefs.getBoolean(DNSCRYPT_BLOCK_IPv6, false) || prefs.getBoolean(TOR_USE_IPV6, true));
        boolean changed = false;
        try {
            changed = updateList(prefs.getBoolean(ALL_THROUGH_TOR, true), false, includeIPv6);
            checkCancellation();
            if (prefs.getBoolean(TOR_TETHERING, false)) {
                changed |= updateList(prefs.getBoolean("pref_common_tor_route_all", false), true, false);
            }
        } finally {
            if (changed) ModulesStatus.getInstance().setIptablesRulesUpdateRequested(context, true);
        }
    }

    private boolean updateList(boolean bypass, boolean tether, boolean includeIPv6) {
        String prefix = bypass ? "clearnet" : "unlock";
        String suffix = tether ? "Tether" : "";
        String hostsKey = prefix + "Hosts" + suffix;
        String ipsKey = prefix + "IPs" + suffix;
        TorIpsInteractor sites = torIpsInteractor.get();
        Set<DomainIpEntity> entries = sites.getDomainIpsFromPreferences(hostsKey, ipsKey, "");
        for (DomainIpEntity entry : entries) {
            checkCancellation();
            if (!(entry instanceof DomainEntity) || !entry.isActive()) continue;
            String host = ((DomainEntity) entry).getDomain();
            String hostname = SiteInput.normalize(host);
            if (hostname == null || SiteInput.isIp(hostname)) continue;
            try {
                DnsResolutionResult result = dnsInteractor.get().resolveDomainWithResult(hostname, includeIPv6);
                checkCancellation();
                if (result.getFailure() != null) {
                    rethrowCancellation(result.getFailure().getCause());
                    loge("TorRefreshIPsWork get " + host, result.getFailure().getCause());
                    updateFault = true;
                } else if (result.getAddresses().isEmpty()) {
                    updateFault = true;
                } else {
                    sites.saveResolvedAddresses(hostsKey, host, result.getAddresses());
                }
            } catch (Exception e) {
                rethrowCancellation(e);
                loge("TorRefreshIPsWork get " + host, e);
                updateFault = true;
            }
        }
        checkCancellation();
        return sites.saveRoutingAddresses(hostsKey, ipsKey, includeIPv6);
    }

    private void checkCancellation() {
        if (worker.isStopped() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("IP refresh cancelled");
        }
    }

    private void rethrowCancellation(Throwable failure) {
        if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
        else if (failure instanceof CancellationException) throw (CancellationException) failure;
        checkCancellation();
    }
}
