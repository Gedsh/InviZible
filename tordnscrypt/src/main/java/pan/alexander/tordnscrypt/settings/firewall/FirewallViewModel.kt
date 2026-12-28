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

package pan.alexander.tordnscrypt.settings.firewall

import pan.alexander.tordnscrypt.utils.apps.InstalledAppMapper
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsRepository
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import pan.alexander.tordnscrypt.App
import pan.alexander.tordnscrypt.di.CoroutinesModule.Companion.DISPATCHER_COMPUTATION
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.settings.PathVars
import pan.alexander.tordnscrypt.settings.tor_apps.ApplicationData
import pan.alexander.tordnscrypt.utils.Utils
import pan.alexander.tordnscrypt.utils.apps.InstalledApplicationsManager
import pan.alexander.tordnscrypt.utils.apps.CrossUserPermission
import pan.alexander.tordnscrypt.utils.apps.InstalledAppsPolicy
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.utils.logger.Logger.loge
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.*
import java.util.concurrent.ConcurrentSkipListSet
import javax.inject.Inject
import javax.inject.Named

class FirewallViewModel @Inject constructor(
    private val preferenceRepository: dagger.Lazy<PreferenceRepository>,
    @param:Named(DISPATCHER_COMPUTATION)
    private val dispatcherComputation: CoroutineDispatcher,
    private val pathVars: dagger.Lazy<PathVars>,
    private val appsRepository: dagger.Lazy<InstalledAppsRepository>,
    private val installedAppsPolicy: dagger.Lazy<InstalledAppsPolicy>
) : ViewModel() {

    private val firewallStateMutableLiveData = MutableLiveData<FirewallState>()
    val firewallStateLiveData: LiveData<FirewallState> get() = firewallStateMutableLiveData

    val appsCompleteSet = ConcurrentSkipListSet<FirewallAppModel>()

    val modulesStatus = ModulesStatus.getInstance()

    var appsAllowLan = mutableSetOf<Int>()
    var appsAllowWifi = mutableSetOf<Int>()
    var appsAllowGsm = mutableSetOf<Int>()
    var appsAllowRoaming = mutableSetOf<Int>()
    var appsAllowVpn = mutableSetOf<Int>()
    private val appsBypassVpn = mutableSetOf<String>()

    val criticalSystemUids = hashSetOf<Int>()
    private val appsLock = Mutex()
    private var loadTask: Job? = null
    private var refreshPending = false
    private var refreshOnNextEntry = true
    private var completeInventory = false
    val isInventoryComplete: Boolean get() = completeInventory
    var itemsVersion = 0L
        private set
    private val iconsVersionMutableLiveData = MutableLiveData(0L)
    val iconsVersionLiveData: LiveData<Long> get() = iconsVersionMutableLiveData
    private val broadcasts = LocalBroadcastManager.getInstance(App.instance)
    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) =
            getDeviceApps(initialLoading = false)
    }

    init {
        broadcasts.registerReceiver(permissionReceiver, IntentFilter(CrossUserPermission.APPS_CHANGED))
    }

    fun getDeviceApps() = getDeviceApps(initialLoading = true)

    fun getDeviceApps(initialLoading: Boolean) {
        refreshOnNextEntry = false
        if (loadTask?.isActive == true) {
            refreshPending = true
            return
        }
        loadTask = viewModelScope.launch {
            do {
                refreshPending = false
                appsLock.withLock { tryGetDeviceApps(initialLoading && appsCompleteSet.isEmpty()) }
            } while (refreshPending)
        }
    }

    fun refreshOnEntry() {
        if (refreshOnNextEntry) {
            getDeviceApps(appsCompleteSet.isEmpty())
        }
    }

    fun screenStopped(changingConfiguration: Boolean) {
        if (!changingConfiguration) {
            refreshOnNextEntry = true
        }
    }

    override fun onCleared() {
        broadcasts.unregisterReceiver(permissionReceiver)
    }

    private suspend fun tryGetDeviceApps(initialLoading: Boolean) {
        try {
            val loadingInitially = initialLoading && appsCompleteSet.isEmpty()
            if (loadingInitially) {
                appsCompleteSet.clear()
                appsAllowLan.clear()
                appsAllowWifi.clear()
                appsAllowGsm.clear()
                appsAllowRoaming.clear()
                appsAllowVpn.clear()
                appsBypassVpn.clear()

                firewallStateMutableLiveData.value = FirewallState.Preparing

                // The saved baseline is UI-owned. Refresh must retain edits/saves made since loading.
                val preferences = preferenceRepository.get()
                appsAllowLan.addAll(
                    preferences.getStringSetPreference(APPS_ALLOW_LAN_PREF).toIntSet()
                )
                appsAllowWifi.addAll(
                    preferences.getStringSetPreference(APPS_ALLOW_WIFI_PREF).toIntSet()
                )
                appsAllowGsm.addAll(
                    preferences.getStringSetPreference(APPS_ALLOW_GSM_PREF).toIntSet()
                )
                appsAllowRoaming.addAll(
                    preferences.getStringSetPreference(APPS_ALLOW_ROAMING).toIntSet()
                )
                appsAllowVpn.addAll(
                    preferences.getStringSetPreference(APPS_ALLOW_VPN).toIntSet()
                )
                if (modulesStatus.mode == OperationMode.VPN_MODE) {
                    appsBypassVpn.addAll(
                        preferences.getStringSetPreference(APPS_BYPASS_VPN)
                    )
                }
            } else if (modulesStatus.mode == OperationMode.VPN_MODE) {
                //Update excluded apps when returning from UnlockTorAppsFragment
                val preferences = preferenceRepository.get()
                val appsBypassVpnSaved = preferences.getStringSetPreference(APPS_BYPASS_VPN)
                if (appsBypassVpnSaved != appsBypassVpn) {
                    appsBypassVpn.clear()
                    appsBypassVpn.addAll(appsBypassVpnSaved)
                }
            }

            if (loadingInitially) {
                val cached = withContext(dispatcherComputation) {
                    appsRepository.get().getCachedApplications()?.let {
                        InstalledAppMapper.fromInstalledApp(it.apps)
                    }
                }
                if (cached != null) {
                    applyInstalledApps(cached)
                    completeInventory = true
                    firewallStateMutableLiveData.value = FirewallState.Ready
                }
            }
            val refreshedApps = withContext(dispatcherComputation) {
                val scan = appsRepository.get().refreshApplications(
                    if (loadingInitially && !completeInventory) {
                        InstalledAppsRepository.Listener { onAppAdded(InstalledAppMapper.fromInstalledApp(it)) }
                    } else {
                        null
                    })
                if (scan.complete) {
                    InstalledAppMapper.fromInstalledApp(scan.apps)
                } else {
                    null
                }
            }
            if (refreshedApps != null) {
                applyInstalledApps(refreshedApps)
                completeInventory = true
                iconsVersionMutableLiveData.value = (iconsVersionMutableLiveData.value ?: 0) + 1
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loge("FirewallViewModel getDeviceApps exception", e)
        } finally {
            firewallStateMutableLiveData.value = FirewallState.Ready
        }
    }

    private fun applyInstalledApps(installed: List<ApplicationData>) {
        val previous = appsCompleteSet.associateBy { it.applicationData.uid }
        val preferences = preferenceRepository.get()
        val lan = preferences.getStringSetPreference(APPS_ALLOW_LAN_PREF).toIntSet()
        val wifi = preferences.getStringSetPreference(APPS_ALLOW_WIFI_PREF).toIntSet()
        val gsm = preferences.getStringSetPreference(APPS_ALLOW_GSM_PREF).toIntSet()
        val roaming = preferences.getStringSetPreference(APPS_ALLOW_ROAMING).toIntSet()
        val vpn = preferences.getStringSetPreference(APPS_ALLOW_VPN).toIntSet()
        if (modulesStatus.mode == OperationMode.VPN_MODE) {
            appsBypassVpn.clear()
            appsBypassVpn.addAll(preferences.getStringSetPreference(APPS_BYPASS_VPN))
        }
        fun selection(uid: Int, edited: Boolean?, oldSaved: Set<Int>, saved: Set<Int>): Boolean =
            if (edited != null && edited != oldSaved.contains(uid)) {
                edited
            } else {
                saved.contains(uid)
            }

        val applications = installed + InstalledApplicationsManager.getFirewallApplications(App.instance)
        var changed = previous.size != applications.size
        val replacement = applications.map { data ->
                val uid = data.uid
                val existing = previous[uid]?.takeIf { it.applicationData.hasSameOwner(data) }
                val row = FirewallAppModel(data,
                    selection(uid, existing?.allowLan, appsAllowLan, lan),
                    selection(uid, existing?.allowWifi, appsAllowWifi, wifi),
                    selection(uid, existing?.allowGsm, appsAllowGsm, gsm),
                    selection(uid, existing?.allowRoaming, appsAllowRoaming, roaming),
                    selection(uid, existing?.allowVPN, appsAllowVpn, vpn),
                    appsBypassVpn.contains(data.pack))
                val rowChanged = existing == null || !existing.applicationData.hasSameMetadata(data)
                    || existing.allowLan != row.allowLan || existing.allowWifi != row.allowWifi
                    || existing.allowGsm != row.allowGsm || existing.allowRoaming != row.allowRoaming
                    || existing.allowVPN != row.allowVPN || existing.bypassVPN != row.bypassVPN
                if (rowChanged) {
                    changed = true
                }
                if (rowChanged) {
                    row
                } else {
                    requireNotNull(existing)
                }
            }
        if (changed) {
            appsCompleteSet.clear()
            appsCompleteSet.addAll(replacement)
            itemsVersion++
        }
        appsAllowLan.clear()
        appsAllowLan.addAll(lan)
        appsAllowWifi.clear()
        appsAllowWifi.addAll(wifi)
        appsAllowGsm.clear()
        appsAllowGsm.addAll(gsm)
        appsAllowRoaming.clear()
        appsAllowRoaming.addAll(roaming)
        appsAllowVpn.clear()
        appsAllowVpn.addAll(vpn)
        criticalSystemUids.addAll(Utils.getCriticalSystemUids(pathVars.get().appUid))
    }

    fun onAppAdded(application: ApplicationData) {
        viewModelScope.launch {
            if (!completeInventory) {
                appsCompleteSet.add(createFirewallAppModel(application))
                firewallStateMutableLiveData.value = FirewallState.Preparing
            }
        }
    }

    private fun createFirewallAppModel(application: ApplicationData): FirewallAppModel {
        val uid = application.uid
        return FirewallAppModel(
            application,
            appsAllowLan.contains(uid),
            appsAllowWifi.contains(uid),
            appsAllowGsm.contains(uid),
            appsAllowRoaming.contains(uid),
            appsAllowVpn.contains(uid),
            appsBypassVpn.contains(application.pack)
        )
    }

    fun isFirewallChangesSavingRequired(): Boolean {
        if (!completeInventory || firewallStateLiveData.value is FirewallState.Preparing) {
            return false
        }

        return appsCompleteSet.any { app ->
            val uid = app.applicationData.uid
            app.allowLan != (uid in appsAllowLan)
                    || app.allowWifi != (uid in appsAllowWifi)
                    || app.allowGsm != (uid in appsAllowGsm)
                    || app.allowRoaming != (uid in appsAllowRoaming)
                    || app.allowVPN != (uid in appsAllowVpn)
        }
    }

    fun saveFirewallChanges() {
        if (!completeInventory) {
            return
        }
        installedAppsPolicy.get().saveSelections {
            val owners = appsRepository.get().getCachedApplications()?.apps?.associateBy { it.uid }
            val editable = appsCompleteSet.filter { app ->
                app.applicationData.uid < 0 || owners == null
                        || owners[app.applicationData.uid]?.packages?.any { it in app.applicationData.packages } == true
            }
            var changed = false
            fun save(key: String, baseline: Set<Int>, selected: (FirewallAppModel) -> Boolean): MutableSet<Int> {
                val preferences = preferenceRepository.get()
                val saved = preferences.getStringSetPreference(key)
                val updated = saved.toMutableSet()
                for (app in editable) {
                    val uid = app.applicationData.uid
                    if (selected(app) != (uid in baseline)) {
                        if (selected(app)) {
                            updated.add(uid.toString())
                        } else {
                            updated.remove(uid.toString())
                        }
                    }
                }
                if (updated != saved) {
                    preferences.setStringSetPreference(key, updated)
                    changed = true
                }
                return updated.mapNotNull { it.toIntOrNull() }.toMutableSet()
            }
            appsAllowLan = save(APPS_ALLOW_LAN_PREF, appsAllowLan) { it.allowLan }
            appsAllowWifi = save(APPS_ALLOW_WIFI_PREF, appsAllowWifi) { it.allowWifi }
            appsAllowGsm = save(APPS_ALLOW_GSM_PREF, appsAllowGsm) { it.allowGsm }
            appsAllowRoaming = save(APPS_ALLOW_ROAMING, appsAllowRoaming) { it.allowRoaming }
            appsAllowVpn = save(APPS_ALLOW_VPN, appsAllowVpn) { it.allowVPN }
            for (app in editable) {
                val uid = app.applicationData.uid
                app.allowLan = uid in appsAllowLan
                app.allowWifi = uid in appsAllowWifi
                app.allowGsm = uid in appsAllowGsm
                app.allowRoaming = uid in appsAllowRoaming
                app.allowVPN = uid in appsAllowVpn
            }
            if (changed && (modulesStatus.mode == OperationMode.ROOT_MODE
                        || modulesStatus.mode == OperationMode.VPN_MODE)) {
                modulesStatus.setIptablesRulesUpdateRequested(App.instance.applicationContext, true)
            }
        }
    }

    fun activateAllFirsStart() {

        for (firewallAppModel: FirewallAppModel in appsCompleteSet) {
            val uid = firewallAppModel.applicationData.uid
            appsAllowLan.add(uid)
            appsAllowWifi.add(uid)
            appsAllowGsm.add(uid)
            appsAllowRoaming.add(uid)
            appsAllowVpn.add(uid)
        }

        val preferences = preferenceRepository.get()

        preferences.setStringSetPreference(APPS_ALLOW_LAN_PREF, appsAllowLan.toStringSet())

        preferences.setStringSetPreference(APPS_ALLOW_WIFI_PREF, appsAllowWifi.toStringSet())

        preferences.setStringSetPreference(APPS_ALLOW_GSM_PREF, appsAllowGsm.toStringSet())

        preferences.setStringSetPreference(APPS_ALLOW_ROAMING, appsAllowRoaming.toStringSet())

        if (modulesStatus.isRootAvailable) {
            preferences.setStringSetPreference(APPS_ALLOW_VPN, appsAllowVpn.toStringSet())
        }
    }
}
