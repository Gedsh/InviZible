package pan.alexander.tordnscrypt.utils.apps

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsRepository
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsSnapshot
import pan.alexander.tordnscrypt.settings.tor_apps.ApplicationData

@RunWith(AndroidJUnit4::class)
class InstalledAppNamesStorageTest {
    private class Inventory : InstalledAppsRepository {
        var loads = 0
        var snapshot = InstalledAppsSnapshot(InstalledAppMapper.fromApplicationData(listOf(
            ApplicationData("Injected app", "example.injected", 10001)
        )), true)

        override fun getApplications(listener: InstalledAppsRepository.Listener?): InstalledAppsSnapshot {
            loads++
            return snapshot
        }
        override fun getApplicationsForRules(): InstalledAppsSnapshot = error("Unexpected rule lookup")
        override fun invalidate() = error("Unexpected invalidation")
        override fun getVersion(): Long = error("Unexpected version lookup")
        override fun getCachedApplications(): InstalledAppsSnapshot = error("Unexpected cached lookup")
        override fun refreshApplications(listener: InstalledAppsRepository.Listener?): InstalledAppsSnapshot =
            error("Unexpected refresh")
    }

    @Test fun lookupUsesInjectedInventoryAndReusesStoredNames() {
        val inventory = Inventory()
        var initializations = 0
        val storage = InstalledAppNamesStorage(Dispatchers.Unconfined, dagger.Lazy {
            initializations++
            inventory
        })
        assertEquals(0, initializations)
        assertEquals("Injected app", storage.getAppNameByUid(10001))
        assertEquals("Injected app", storage.getAppNameByUid(10001))
        assertEquals(1, initializations)
        assertEquals(1, inventory.loads)
    }

    @Test fun incompleteInventoryKeepsExistingNamesAndAllowsRetry() {
        val inventory = Inventory()
        val storage = InstalledAppNamesStorage(Dispatchers.Unconfined, dagger.Lazy { inventory })
        storage.updateAppUidToNames()
        inventory.snapshot = InstalledAppsSnapshot(InstalledAppMapper.fromApplicationData(listOf(
            ApplicationData("Partial name", "example.injected", 10001)
        )), false)
        storage.updateAppUidToNames()
        assertEquals("Injected app", storage.getAppNameByUid(10001))
        inventory.snapshot = InstalledAppsSnapshot(inventory.snapshot.apps, true)
        storage.updateAppUidToNames()
        assertEquals("Partial name", storage.getAppNameByUid(10001))
        assertEquals(3, inventory.loads)
    }
}
