package pan.alexander.tordnscrypt.utils.apps

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import pan.alexander.tordnscrypt.proxy.CLEARNET_APPS_FOR_PROXY
import pan.alexander.tordnscrypt.settings.tor_apps.ApplicationData
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.*
import java.lang.reflect.Proxy

@RunWith(AndroidJUnit4::class)
class InstalledAppsPolicyTest {
    // MockPackageManager supplies an API 23-compatible package-service fault fixture.
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private class Fixture : AutoCloseable {
        val owners = mutableMapOf<Int, Array<String>>()
        var rejectOwners = false
        val context = object : android.content.ContextWrapper(
            InstrumentationRegistry.getInstrumentation().targetContext
        ) {
            override fun getPackageManager(): android.content.pm.PackageManager =
                object : android.test.mock.MockPackageManager() {
                    override fun getPackagesForUid(uid: Int): Array<String>? {
                        if (rejectOwners) {
                            throw SecurityException("Injected owner denial")
                        }
                        return owners[uid]
                    }
                }
        }
        val defaults = context.getSharedPreferences("inventory-policy-test", 0)
        val sets = mutableMapOf<String, Set<String>>()
        var firewall = true
        val repository = Proxy.newProxyInstance(PreferenceRepository::class.java.classLoader,
            arrayOf(PreferenceRepository::class.java)) { _, method, args ->
            when (method.name) {
                "getBoolPreference" -> firewall
                "getStringSetPreference" -> sets[args[0]]?.toMutableSet() ?: mutableSetOf<String>()
                "setStringSetPreference" -> {
                    @Suppress("UNCHECKED_CAST")
                    sets[args[0] as String] = (args[1] as Set<String>).toSet()
                    null
                }
                else -> error("Unexpected preference call: ${method.name}")
            }
        } as PreferenceRepository
        val policy = InstalledAppsPolicy(context, repository, defaults,
            InstalledAppsTestDependencies.inventory(context))

        init {
            assertTrue(defaults.edit().clear().commit())
        }

        override fun close() {
            assertTrue(defaults.edit().clear().commit())
        }
    }

    private fun app(pack: String, uid: Int = 10001) =
        ApplicationData(pack, pack, uid, hasInternetPermission = true)

    @Test fun alternatingSharedUidMetadataFailuresPreserveSelections() {
        for (rejectOwners in listOf(false, true)) {
            Fixture().use { f ->
                val shared = app("first").apply { packages.add("second") }
                f.policy.reconcile(listOf(shared), false)
                val keys = listOf(APPS_ALLOW_WIFI_PREF, APPS_ALLOW_VPN, UNLOCK_APPS,
                    CLEARNET_APPS, CLEARNET_APPS_FOR_PROXY, APPS_DIRECT_UDP)
                for (key in keys) {
                    f.sets[key] = setOf("10001")
                }
                f.owners[10001] = arrayOf("first", "second")
                f.rejectOwners = rejectOwners
                for (pack in listOf("second", "first", "second")) {
                    assertFalse("A missing sibling must not change UID ownership",
                        f.policy.reconcile(listOf(app(pack)), false))
                    for (key in keys) {
                        assertEquals("Shared UID policy lost from $key", setOf("10001"), f.sets[key])
                    }
                    assertTrue(f.sets[APPS_NEWLY_INSTALLED].isNullOrEmpty())
                }
            }
        }
    }

    @Test fun confirmedSharedUidSiblingDoesNotCountAsAReplacement() {
        Fixture().use { f ->
            f.policy.reconcile(listOf(app("first")), false)
            f.sets[UNLOCK_APPS] = setOf("10001")
            f.owners[10001] = arrayOf("first", "second")
            f.policy.reconcile(listOf(app("second")), false)
            assertTrue(f.policy.hasConfirmedSharedOwner(10001, setOf("first"), setOf("second")))
            assertEquals(setOf("10001"), f.sets[UNLOCK_APPS])
            assertTrue(f.sets[APPS_NEWLY_INSTALLED].isNullOrEmpty())
        }
    }

    @Test fun ownerPackageSelectionIncludesConfirmedSiblingsButExcludesMovedPackages() {
        Fixture().use { f ->
            val candidates = setOf("first", "second", "unrelated")
            assertEquals(setOf("first"), f.policy.findOwnerPackages(10001, setOf("first"), candidates))
            assertTrue(f.policy.hasOwnerPackage(10001, setOf("first"), candidates))
            assertFalse(f.policy.hasOwnerPackage(10001, setOf("first"), emptySet()))
            f.policy.reconcile(listOf(app("first")), false)
            f.owners[10001] = arrayOf("first", "second")
            f.policy.reconcile(listOf(app("second")), false)
            assertEquals(setOf("first", "second"),
                f.policy.findOwnerPackages(10001, setOf("second"), candidates))
            assertTrue(f.policy.hasOwnerPackage(10001, setOf("second"), setOf("first")))
            assertFalse(f.policy.hasOwnerPackage(10001, setOf("second"), setOf("unrelated")))
            f.owners[10001] = arrayOf("second")
            f.policy.reconcile(listOf(app("first", 10002), app("second")), false)
            assertEquals(setOf("second"),
                f.policy.findOwnerPackages(10001, setOf("first", "second"), candidates))
            assertFalse(f.policy.hasOwnerPackage(10001, setOf("first", "second"), setOf("first")))
        }
    }

    @Test fun failedOwnerVerificationDoesNotLetAReplacementInheritSelections() {
        Fixture().use { f ->
            f.policy.reconcile(listOf(app("old")), false)
            f.sets[UNLOCK_APPS] = setOf("10001")
            f.sets[APPS_ALLOW_WIFI_PREF] = setOf("10001")
            f.rejectOwners = true
            assertTrue(f.policy.reconcile(listOf(app("replacement")), false))
            assertFalse(f.policy.hasConfirmedSharedOwner(10001, setOf("old"), setOf("replacement")))
            assertTrue(f.sets[UNLOCK_APPS].isNullOrEmpty())
            assertTrue(f.sets[APPS_ALLOW_WIFI_PREF].isNullOrEmpty())
        }
    }

    @Test fun failedVerificationCannotOverwriteAPackageObservedAtANewUid() {
        Fixture().use { f ->
            f.policy.reconcile(listOf(app("moved")), false)
            f.sets[UNLOCK_APPS] = setOf("10001")
            f.sets[APPS_ALLOW_WIFI_PREF] = setOf("10001")
            f.defaults.edit().putBoolean(FIREWALL_NO_BLOCK_NEW_APP, true).commit()
            f.rejectOwners = true
            val current = listOf(app("moved", 10002))
            assertTrue(f.policy.reconcile(current, false))
            assertTrue(f.sets[UNLOCK_APPS].isNullOrEmpty())
            assertEquals(setOf("10002"), f.sets[APPS_ALLOW_WIFI_PREF])
            assertEquals(setOf("10002"), f.sets[APPS_NEWLY_INSTALLED])
            assertFalse(f.policy.reconcile(current, false))
        }
    }

    @Test fun missingMetadataPreservesSelectionsAndOwnershipUntilRemovalIsConfirmed() {
        Fixture().use { f ->
            val current = listOf(app("visible", 10002), app("restricted"))
            f.policy.reconcile(current, false)
            f.sets[UNLOCK_APPS] = setOf("10001")
            f.sets[APPS_ALLOW_WIFI_PREF] = setOf("10001")
            f.owners[10001] = arrayOf("restricted")
            assertFalse(f.policy.reconcile(listOf(current.first()), false))
            assertEquals(setOf("10001"), f.sets[UNLOCK_APPS])
            f.rejectOwners = true
            assertFalse(f.policy.reconcile(listOf(current.first()), false))
            assertEquals(setOf("10001"), f.sets[APPS_ALLOW_WIFI_PREF])
            f.rejectOwners = false
            f.owners.clear()
            assertTrue(f.policy.reconcile(listOf(current.first()), false))
            assertTrue(f.sets[UNLOCK_APPS].isNullOrEmpty())
            assertTrue(f.sets[APPS_ALLOW_WIFI_PREF].isNullOrEmpty())
        }
    }

    @Test fun firstScanDoesNotTreatExistingAppsAsNew() {
        Fixture().use { f ->
            f.defaults.edit().putBoolean(FIREWALL_NO_BLOCK_NEW_APP, true).commit()
            assertFalse(f.policy.reconcile(listOf(app("existing")), false))
            assertTrue(f.sets.isEmpty())
        }
    }

    @Test fun missedInstallUsesTheConfiguredNewAppDefaultOnce() {
        Fixture().use { f ->
            f.policy.reconcile(listOf(app("existing")), false)
            f.defaults.edit().putBoolean(FIREWALL_NO_BLOCK_NEW_APP, true).commit()
            val current = listOf(app("existing"), app("new", 10002))
            assertTrue(f.policy.reconcile(current, false))
            assertEquals(setOf("10002"), f.sets[APPS_ALLOW_WIFI_PREF])
            assertEquals(setOf("10002"), f.sets[APPS_NEWLY_INSTALLED])
            f.policy.setAllowed(10002, false)
            assertFalse(f.policy.reconcile(current, false))
            assertTrue(f.sets[APPS_ALLOW_WIFI_PREF].isNullOrEmpty())
        }
    }

    @Test fun missedInstallRemainsBlockedWhenNewAppsAreNotAllowed() {
        Fixture().use { f ->
            f.policy.reconcile(listOf(app("existing")), false)
            assertTrue(f.policy.reconcile(listOf(app("existing"), app("new", 10002)), false))
            assertTrue(f.sets[APPS_ALLOW_WIFI_PREF].isNullOrEmpty())
            assertEquals(setOf("10002"), f.sets[APPS_NEWLY_INSTALLED])
        }
    }

    @Test fun scanDoesNotReapplyBroadcastDefaultsAfterTheUserDeniesAnApp() {
        Fixture().use { f ->
            val existing = app("existing")
            val added = app("new", 10002)
            f.policy.reconcile(listOf(existing), false)
            f.defaults.edit().putBoolean(FIREWALL_NO_BLOCK_NEW_APP, true).commit()
            assertTrue(f.policy.packageAdded(added))
            f.policy.setAllowed(added.uid, false)
            assertFalse(f.policy.reconcile(listOf(existing, added), false))
            assertTrue(f.sets[APPS_ALLOW_WIFI_PREF].isNullOrEmpty())
            assertFalse(f.policy.packageAdded(added))
        }
    }

    @Test fun metadataChangesDoNotRequestMembershipUpdates() {
        Fixture().use { f ->
            f.policy.reconcile(listOf(app("existing")), false)
            val renamed = app("existing").copy(disabled = true)
            renamed.addName("Renamed")
            assertFalse(f.policy.reconcile(listOf(renamed), false))
            assertTrue(f.sets.isEmpty())
        }
    }

    @Test fun removingOneSharedUidPackagePreservesPermissions() {
        Fixture().use { f ->
            val shared = app("first").apply { packages.add("second") }
            f.policy.reconcile(listOf(shared), false)
            f.sets[APPS_ALLOW_WIFI_PREF] = setOf("10001")
            assertTrue(f.policy.reconcile(listOf(app("second")), false))
            assertEquals(setOf("10001"), f.sets[APPS_ALLOW_WIFI_PREF])
        }
    }

    @Test fun reusedUidDoesNotInheritRemovedAppsPermissionsOrRoutes() {
        Fixture().use { f ->
            f.policy.reconcile(listOf(app("old")), false)
            for (key in listOf(APPS_ALLOW_WIFI_PREF, APPS_ALLOW_VPN, UNLOCK_APPS,
                    CLEARNET_APPS, CLEARNET_APPS_FOR_PROXY, APPS_DIRECT_UDP)) {
                f.sets[key] = setOf("10001")
            }
            assertTrue(f.policy.reconcile(listOf(app("different")), false))
            for (key in listOf(APPS_ALLOW_WIFI_PREF, APPS_ALLOW_VPN, UNLOCK_APPS,
                    CLEARNET_APPS, CLEARNET_APPS_FOR_PROXY, APPS_DIRECT_UDP)) {
                assertTrue("Old UID policy remains in $key", f.sets[key].isNullOrEmpty())
            }
        }
    }

    @Test fun scopeChangesDoNotTurnHiddenProfileAppsIntoUninstalls() {
        Fixture().use { f ->
            f.policy.reconcile(listOf(app("local"), app("work", 1010001)), false)
            f.sets[APPS_ALLOW_WIFI_PREF] = setOf("1010001")
            assertTrue(f.policy.reconcile(listOf(app("local")), true))
            assertEquals(setOf("1010001"), f.sets[APPS_ALLOW_WIFI_PREF])
        }
    }
    @Test fun losingAllVisibleAppsFromAProfilePreservesItsSavedRules() {
        Fixture().use { f ->
            val local = app("local")
            val work = app("work", 1010001)
            f.policy.reconcile(listOf(local, work), false)
            f.sets[APPS_ALLOW_WIFI_PREF] = setOf(work.uid.toString())
            assertTrue(f.policy.reconcile(listOf(local), false))
            assertEquals(setOf(work.uid.toString()), f.sets[APPS_ALLOW_WIFI_PREF])
            assertFalse(f.policy.reconcile(listOf(local), false))
        }
    }

    @Test fun losingWorkVisibilityStillReconcilesMainProfileChanges() {
        Fixture().use { f ->
            f.defaults.edit().putBoolean(FIREWALL_NO_BLOCK_NEW_APP, true).commit()
            f.policy.reconcile(listOf(app("old"), app("work", 1010001)), false)
            f.sets[UNLOCK_APPS] = setOf("10001")
            f.sets[APPS_ALLOW_WIFI_PREF] = setOf("10001", "1010001")
            assertTrue(f.policy.reconcile(listOf(app("replacement"), app("added", 10002)), false))
            assertTrue(f.sets[UNLOCK_APPS].isNullOrEmpty())
            assertEquals(setOf("10001", "10002", "1010001"), f.sets[APPS_ALLOW_WIFI_PREF])
            assertEquals(setOf("10001", "10002"), f.sets[APPS_NEWLY_INSTALLED])
        }
    }

    @Test fun scopeChangeStillReconcilesMainProfileRemovalsAndDefaults() {
        Fixture().use { f ->
            f.defaults.edit().putBoolean(FIREWALL_NO_BLOCK_NEW_APP, true).commit()
            f.policy.reconcile(listOf(app("removed"), app("work", 1010001)), false)
            f.sets[APPS_ALLOW_WIFI_PREF] = setOf("10001", "1010001")
            assertTrue(f.policy.reconcile(listOf(app("added", 10002)), true))
            assertEquals(setOf("10002", "1010001"), f.sets[APPS_ALLOW_WIFI_PREF])
            assertFalse(f.policy.reconcile(listOf(app("added", 10002)), false))
        }
    }

    @Test fun hiddenProfileOwnershipSurvivesUntilItsReplacementIsVisible() {
        Fixture().use { f ->
            val local = app("local")
            f.policy.reconcile(listOf(local, app("work-old", 1010001)), false)
            f.sets[APPS_ALLOW_WIFI_PREF] = setOf("1010001")
            f.sets[UNLOCK_APPS] = setOf("1010001")
            assertTrue(f.policy.reconcile(listOf(local), false))
            assertEquals(setOf("1010001"), f.sets[APPS_ALLOW_WIFI_PREF])
            assertTrue(f.policy.reconcile(listOf(local, app("work-new", 1010001)), false))
            assertTrue(f.sets[APPS_ALLOW_WIFI_PREF].isNullOrEmpty())
            assertTrue(f.sets[UNLOCK_APPS].isNullOrEmpty())
        }
    }

    @Test fun theSamePackageInTwoProfilesHasIndependentOwnership() {
        Fixture().use { f ->
            f.policy.reconcile(listOf(app("shared-name"), app("shared-name", 1010001)), false)
            f.sets[APPS_ALLOW_WIFI_PREF] = setOf("10001", "1010001")
            assertTrue(f.policy.reconcile(listOf(app("replacement"), app("shared-name", 1010001)), false))
            assertEquals(setOf("1010001"), f.sets[APPS_ALLOW_WIFI_PREF])
        }
    }

    @Test fun firstProfileScanDoesNotTreatItsExistingAppsAsNewAfterABroadcast() {
        Fixture().use { f ->
            val local = app("local")
            val added = app("work-added", 1010002)
            f.policy.reconcile(listOf(local), false)
            f.defaults.edit().putBoolean(FIREWALL_NO_BLOCK_NEW_APP, true).commit()
            assertTrue(f.policy.packageAdded(added))
            assertTrue(f.policy.reconcile(listOf(local, app("work-existing", 1010001), added), false))
            assertEquals(setOf("1010002"), f.sets[APPS_ALLOW_WIFI_PREF])
            assertEquals(setOf("1010002"), f.sets[APPS_NEWLY_INSTALLED])
        }
    }

}
