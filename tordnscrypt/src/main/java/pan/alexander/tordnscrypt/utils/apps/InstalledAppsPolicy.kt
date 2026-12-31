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

package pan.alexander.tordnscrypt.utils.apps

import android.content.Context
import android.content.SharedPreferences
import android.os.Process
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.di.SharedPreferencesModule
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsRepository
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.proxy.CLEARNET_APPS_FOR_PROXY
import pan.alexander.tordnscrypt.settings.tor_apps.ApplicationData
import pan.alexander.tordnscrypt.utils.logger.Logger.loge
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.utils.enums.VPNReason
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.*
import pan.alexander.tordnscrypt.vpn.service.ServiceVPNHelper
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/** Package broadcasts and complete inventory scans share the same membership baseline. */
@Singleton
class InstalledAppsPolicy @Inject constructor(
    private val context: Context,
    private val preferences: PreferenceRepository,
    @param:Named(SharedPreferencesModule.DEFAULT_PREFERENCES_NAME)
    private val defaultPreferences: SharedPreferences,
    private val appsRepository: dagger.Lazy<InstalledAppsRepository>
) {
    private var initialized = false
    private val packages = mutableMapOf<Int, MutableMap<String, Int>>()
    private var visibleProfiles = emptySet<Int>()
    private val scannedProfiles = mutableSetOf<Int>()
    private val firewallKeys = listOf(
        APPS_ALLOW_LAN_PREF,
        APPS_ALLOW_WIFI_PREF,
        APPS_ALLOW_GSM_PREF,
        APPS_ALLOW_ROAMING,
        APPS_ALLOW_VPN
    )
    private val torKeys = listOf(
        UNLOCK_APPS,
        CLEARNET_APPS,
        CLEARNET_APPS_FOR_PROXY,
        APPS_DIRECT_UDP
    )

    @JvmOverloads
    fun reconcile(apps: List<ApplicationData>, scopeChanged: Boolean,
                  removedCachedUids: List<Int> = emptyList()): Boolean {
        synchronized(appsListLock) {
            for (uid in removedCachedUids) {
                removeRules(uid)
                packages[uid / UIDS_PER_USER]?.entries?.removeAll { it.value == uid }
            }
            val current = mutableMapOf<Int, MutableMap<String, Int>>()
            val applications = mutableMapOf<Int, ApplicationData>()
            for (app in apps) {
                if (app.uid >= Process.FIRST_APPLICATION_UID) {
                    val profile = current.getOrPut(app.uid / UIDS_PER_USER) { mutableMapOf() }
                    for (pack in app.packages) {
                        profile[pack] = app.uid
                    }
                    applications[app.uid] = app
                }
            }
            var changed = removedCachedUids.isNotEmpty() || initialized && visibleProfiles != current.keys
            val ownUser = context.applicationInfo.uid / UIDS_PER_USER
            for ((user, observed) in current) {
                val previous = packages[user]
                if (initialized && previous != null) {
                    val oldOwners = previous.entries.groupBy({ it.value }, { it.key })
                    // Missing metadata can hide one sibling without hiding its shared UID.
                    val observedUids = observed.values.toHashSet()
                    for ((uid, oldPackages) in oldOwners) {
                        val uidObserved = uid in observedUids
                        if (oldPackages.any { observed[it] != uid }
                            && (uidObserved || user == ownUser || !scopeChanged)) {
                            val owners = try {
                                context.packageManager.getPackagesForUid(uid)?.toSet() ?: emptySet()
                            } catch (e: Exception) {
                                loge("InstalledAppsPolicy missing owner uid=$uid", e)
                                if (!uidObserved || oldPackages.any { observed[it] == uid }) {
                                    oldPackages.toSet()
                                } else {
                                    emptySet()
                                }
                            }
                            for (pack in oldPackages) {
                                if (pack in owners && pack !in observed) {
                                    observed[pack] = uid
                                }
                            }
                        }
                    }
                    changed = changed || previous != observed
                    val newOwners = observed.entries.groupBy({ it.value }, { it.key })
                    for ((uid, oldPackages) in oldOwners) {
                        val owner = newOwners[uid]
                        if (owner != null && owner.none { it in oldPackages }
                            || owner == null && (user == ownUser || !scopeChanged)) {
                            removeRules(uid)
                        }
                    }
                    for ((uid, newPackages) in newOwners) {
                        val owner = oldOwners[uid]
                        if (owner?.any { it in newPackages } != true
                            && (owner != null || user in scannedProfiles && (user == ownUser || !scopeChanged))) {
                            applyNewApp(requireNotNull(applications[uid]))
                        }
                    }
                    if (scopeChanged && user != ownUser) {
                        // Keep owners whose visibility may have changed; replace confirmed UIDs.
                        val retained = previous.filterValues { it !in newOwners }.toMutableMap()
                        retained.putAll(observed)
                        packages[user] = retained
                    } else {
                        packages[user] = observed
                    }
                } else {
                    packages[user] = observed
                }
                scannedProfiles.add(user)
            }
            visibleProfiles = current.keys.toSet()
            initialized = true
            return changed
        }
    }

    fun hasConfirmedSharedOwner(uid: Int, previous: Set<String>, current: Set<String>): Boolean {
        synchronized(appsListLock) {
            val owners = packages[uid / UIDS_PER_USER] ?: return false
            return previous.any { owners[it] == uid } && current.any { owners[it] == uid }
        }
    }

    fun hasOwnerPackage(uid: Int, displayedPackages: Set<String>, candidates: Set<String>): Boolean {
        synchronized(appsListLock) {
            val owners = packages[uid / UIDS_PER_USER]
            return candidates.any { pack ->
                val owner = owners?.get(pack)
                owner == uid || owner == null && pack in displayedPackages
            }
        }
    }

    fun findOwnerPackages(uid: Int, displayedPackages: Set<String>, candidates: Set<String>): Set<String> {
        synchronized(appsListLock) {
            val owners = packages[uid / UIDS_PER_USER]
            return candidates.filterTo(mutableSetOf()) { pack ->
                val owner = owners?.get(pack)
                owner == uid || owner == null && pack in displayedPackages
            }
        }
    }

    fun packageAdded(app: ApplicationData): Boolean {
        synchronized(appsListLock) {
            val profile = packages.getOrPut(app.uid / UIDS_PER_USER) { mutableMapOf() }
            if (app.packages.all { profile[it] == app.uid }) {
                return false
            }
            appsRepository.get().invalidate()
            var existingUid = profile.containsValue(app.uid)
            if (existingUid && initialized) {
                val current = try {
                    context.packageManager.getPackagesForUid(app.uid)
                } catch (e: Exception) {
                    loge("InstalledAppsPolicy packageAdded", e)
                    null
                }
                if (current != null && profile.none { (pack, uid) -> uid == app.uid && pack in current }) {
                    removeRules(app.uid)
                    profile.entries.removeAll { it.value == app.uid }
                    existingUid = false
                }
            }
            for (pack in app.packages) {
                profile[pack] = app.uid
            }
            if (!existingUid) {
                applyNewApp(app)
            }
            return !existingUid
        }
    }

    fun packageRemoved(pack: String, uid: Int) {
        synchronized(appsListLock) {
            appsRepository.get().invalidate()
            val profile = packages[uid / UIDS_PER_USER]
            if (profile?.get(pack) == uid) {
                profile.remove(pack)
            }
            // Another package can still own this shared UID, even before the first scan.
            if (profile?.containsValue(uid) != true) {
                val stillInstalled = try {
                    !context.packageManager.getPackagesForUid(uid).isNullOrEmpty()
                } catch (e: Exception) {
                    loge("InstalledAppsPolicy packageRemoved", e)
                    true
                }
                if (!stillInstalled) {
                    removeRules(uid)
                }
            }
        }
    }

    private fun applyNewApp(app: ApplicationData) {
        if (!preferences.getBoolPreference(FIREWALL_ENABLED)
            || app.system || !app.hasInternetPermission || app.toString().isBlank()
        ) {
            return
        }
        val uid = app.uid.toString()
        preferences.setStringSetPreference(
            APPS_NEWLY_INSTALLED,
            preferences.getStringSetPreference(APPS_NEWLY_INSTALLED) + uid
        )
        if (defaultPreferences.getBoolean(FIREWALL_NO_BLOCK_NEW_APP, false)) {
            setAllowed(app.uid, true)
        }
        if (app.packages.any { it in context.resources.getStringArray(R.array.contains_own_tor) }) {
            preferences.setStringSetPreference(
                CLEARNET_APPS,
                preferences.getStringSetPreference(CLEARNET_APPS) + uid
            )
        }
    }

    fun setAllowed(uid: Int, allowed: Boolean) {
        synchronized(appsListLock) {
            if (uid <= 0) {
                return
            }
            for (key in firewallKeys) {
                if (key == APPS_ALLOW_VPN && !ModulesStatus.getInstance().isRootAvailable) {
                    continue
                }
                val saved = preferences.getStringSetPreference(key)
                preferences.setStringSetPreference(
                    key,
                    if (allowed) {
                        saved + uid.toString()
                    } else {
                        saved - uid.toString()
                    }
                )
            }
        }
    }

    private fun removeRules(uid: Int) {
        if (uid <= 0) {
            return
        }
        for (key in firewallKeys + torKeys + APPS_NEWLY_INSTALLED) {
            val saved = preferences.getStringSetPreference(key)
            if (uid.toString() in saved) {
                preferences.setStringSetPreference(key, saved - uid.toString())
            }
        }
    }

    fun saveSelections(save: Runnable) {
        synchronized(appsListLock) {
            save.run()
        }
    }

    fun requestRulesUpdate() {
        val status = ModulesStatus.getInstance()
        if (status.mode == OperationMode.VPN_MODE) {
            ServiceVPNHelper.reload(VPNReason.INSTALLED_APPS_CHANGED, context)
        } else if (status.mode == OperationMode.ROOT_MODE) {
            status.setIptablesRulesUpdateRequested(context, true)
        }
    }

    companion object {
        private const val UIDS_PER_USER = 100_000

        // Scan commits, invalidation and policy edits share this monitor.
        @JvmField
        val appsListLock = Any()
    }
}
