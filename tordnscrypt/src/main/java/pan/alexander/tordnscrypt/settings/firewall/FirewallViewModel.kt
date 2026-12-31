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
import kotlinx.coroutines.runInterruptible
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
import pan.alexander.tordnscrypt.utils.apps.AndroidInstalledAppsDataSource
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
    private var inventoryRevision = -1L
    private var screenActive = false
    private var completeInventory = false
    private var inventoryScanFinished = false
    val isInventoryComplete: Boolean get() = completeInventory
    var itemsVersion = 0L
        private set
    private val iconsVersionMutableLiveData = MutableLiveData(0L)
    val iconsVersionLiveData: LiveData<Long> get() = iconsVersionMutableLiveData
    private val broadcasts = LocalBroadcastManager.getInstance(App.instance)
    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AndroidInstalledAppsDataSource.INVENTORY_PUBLISHED) {
                if (screenActive) {
                    refreshPublishedInventory()
                }
            } else {
                getDeviceApps(initialLoading = false)
            }
        }
    }

    init {
        broadcasts.registerReceiver(permissionReceiver, IntentFilter(CrossUserPermission.APPS_CHANGED).apply {
            addAction(AndroidInstalledAppsDataSource.INVENTORY_PUBLISHED)
        })
    }

    fun getDeviceApps() = getDeviceApps(initialLoading = true)

    fun getDeviceApps(initialLoading: Boolean) {
        screenActive = true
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
        screenActive = true
        refreshPublishedInventory()
        if (refreshOnNextEntry) {
            getDeviceApps(appsCompleteSet.isEmpty())
        }
    }

    fun screenStopped(changingConfiguration: Boolean) {
        screenActive = false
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
                        Triple(InstalledAppMapper.fromInstalledApp(it.apps), it.complete, it.revision)
                    }
                }
                if (cached != null && cached.third >= inventoryRevision) {
                    val (cachedApps, cachedComplete, cachedRevision) = cached
                    applyInstalledApps(cachedApps, cachedComplete)
                    inventoryRevision = cachedRevision
                    completeInventory = cachedComplete
                    firewallStateMutableLiveData.value = FirewallState.Ready
                }
            }
            inventoryScanFinished = false
            val scanStartRevision = inventoryRevision
            val scan = runInterruptible(dispatcherComputation) {
                appsRepository.get().refreshApplications(
                    if (loadingInitially && !completeInventory) {
                        InstalledAppsRepository.Listener { onAppAdded(InstalledAppMapper.fromInstalledApp(it)) }
                    } else {
                        null
                    })
            }
            inventoryScanFinished = true
            if (scan.complete || !completeInventory || scan.apps.isEmpty()) {
                val refreshedApps = withContext(dispatcherComputation) {
                    InstalledAppMapper.fromInstalledApp(scan.apps)
                }
                if (scan.revision in 0..<inventoryRevision
                    || scan.revision < 0 && inventoryRevision > scanStartRevision) {
                    return
                }
                applyInstalledApps(refreshedApps, scan.complete)
                inventoryRevision = maxOf(inventoryRevision, scan.revision)
                completeInventory = scan.complete
                iconsVersionMutableLiveData.value = (iconsVersionMutableLiveData.value ?: 0) + 1
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loge("FirewallViewModel getDeviceApps exception", e)
        } finally {
            inventoryScanFinished = true
            firewallStateMutableLiveData.value = FirewallState.Ready
        }
    }

    private fun applyInstalledApps(installed: List<ApplicationData>, complete: Boolean) {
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

        val applications = if (installed.isEmpty() && !complete) {
            emptyList()
        } else {
            installed + InstalledApplicationsManager.getFirewallApplications(App.instance)
        }
        val currentByUid = applications.associateBy { it.uid }
        val discardEdits = previous.values.any { row ->
            val uid = row.applicationData.uid
            val edited = row.allowLan != (uid in appsAllowLan)
                || row.allowWifi != (uid in appsAllowWifi)
                || row.allowGsm != (uid in appsAllowGsm)
                || row.allowRoaming != (uid in appsAllowRoaming)
                || row.allowVPN != (uid in appsAllowVpn)
            val current = currentByUid[uid]
            edited && (current == null || !row.applicationData.hasSameOwner(current)
                && !installedAppsPolicy.get().hasConfirmedSharedOwner(
                    uid, row.applicationData.packages, current.packages))
        }
        var changed = previous.size != applications.size
        val replacement = applications.map { data ->
                val uid = data.uid
                val existing = previous[uid]?.takeIf {
                    !discardEdits && (it.applicationData.hasSameOwner(data)
                        || installedAppsPolicy.get().hasConfirmedSharedOwner(
                            uid, it.applicationData.packages, data.packages))
                }
                val allowLan = selection(uid, existing?.allowLan, appsAllowLan, lan)
                val allowWifi = selection(uid, existing?.allowWifi, appsAllowWifi, wifi)
                val allowGsm = selection(uid, existing?.allowGsm, appsAllowGsm, gsm)
                val allowRoaming = selection(uid, existing?.allowRoaming, appsAllowRoaming, roaming)
                val allowVPN = selection(uid, existing?.allowVPN, appsAllowVpn, vpn)
                val bypassVPN = installedAppsPolicy.get().hasOwnerPackage(uid, data.packages, appsBypassVpn)
                val rowChanged = existing == null || !existing.applicationData.hasSameMetadata(data)
                    || existing.allowLan != allowLan || existing.allowWifi != allowWifi
                    || existing.allowGsm != allowGsm || existing.allowRoaming != allowRoaming
                    || existing.allowVPN != allowVPN || existing.bypassVPN != bypassVPN
                if (rowChanged) {
                    changed = true
                    FirewallAppModel(data, allowLan, allowWifi, allowGsm, allowRoaming, allowVPN, bypassVPN)
                } else {
                    existing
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
            if (!completeInventory && !inventoryScanFinished) {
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
            installedAppsPolicy.get().hasOwnerPackage(uid, application.packages, appsBypassVpn)
        )
    }

    private fun refreshPublishedInventory() {
        installedAppsPolicy.get().saveSelections {
            val cached = appsRepository.get().getCachedApplications()
            if (cached != null && cached.revision > inventoryRevision) {
                applyInstalledApps(InstalledAppMapper.fromInstalledApp(cached.apps), cached.complete)
                inventoryRevision = cached.revision
                completeInventory = cached.complete
                firewallStateMutableLiveData.value = FirewallState.Ready
            }
        }
    }

    fun isFirewallChangesSavingRequired(): Boolean {
        refreshPublishedInventory()
        return !(!completeInventory || firewallStateLiveData.value is FirewallState.Preparing)
                && appsCompleteSet.any { app ->
            val uid = app.applicationData.uid
            app.allowLan != (uid in appsAllowLan)
                    || app.allowWifi != (uid in appsAllowWifi)
                    || app.allowGsm != (uid in appsAllowGsm)
                    || app.allowRoaming != (uid in appsAllowRoaming)
                    || app.allowVPN != (uid in appsAllowVpn)
        }
    }

    fun saveFirewallChanges() {
        installedAppsPolicy.get().saveSelections {
            refreshPublishedInventory()
            if (!completeInventory) {
                return@saveSelections
            }
            val editable = appsCompleteSet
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
