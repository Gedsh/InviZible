package pan.alexander.tordnscrypt.modules

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.Lazy
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsRepository
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsSnapshot
import pan.alexander.tordnscrypt.utils.enums.OperationMode

@RunWith(AndroidJUnit4::class)
class ModulesReceiverInventoryTest {
    private class Inventory : InstalledAppsRepository {
        private var generation = 0L
        override fun invalidate() { generation++ }
        override fun getVersion() = generation
        override fun getApplications(listener: InstalledAppsRepository.Listener?): InstalledAppsSnapshot =
            error("Unexpected scan")
        override fun getApplicationsForRules(): InstalledAppsSnapshot = error("Unexpected rule lookup")
        override fun getCachedApplications(): InstalledAppsSnapshot = error("Unexpected cached lookup")
        override fun refreshApplications(listener: InstalledAppsRepository.Listener?): InstalledAppsSnapshot =
            error("Unexpected refresh")
    }

    private class RecordingContext : ContextWrapper(
        InstrumentationRegistry.getInstrumentation().targetContext
    ) {
        val filters = mutableListOf<IntentFilter>()
        val unregistered = mutableListOf<BroadcastReceiver>()
        val services = mutableListOf<Intent>()
        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter?): Intent? {
            filters.add(IntentFilter(requireNotNull(filter)))
            return null
        }
        override fun unregisterReceiver(receiver: BroadcastReceiver) {
            unregistered.add(receiver)
        }
        override fun startService(service: Intent): ComponentName? {
            services.add(Intent(service))
            return service.component
        }
        override fun startForegroundService(service: Intent): ComponentName? = startService(service)
    }

    private class Fixture : AutoCloseable {
        private val status = ModulesStatus.getInstance()
        private val savedMode = status.mode
        private val savedRulesUpdate = status.isIptablesRulesUpdateRequested
        val context = RecordingContext()
        val inventory = Inventory()
        val receiver = ModulesReceiver(null, null, null, null, null, null, null, null, null, null,
            Lazy { inventory })

        init {
            ModulesReceiver::class.java.getDeclaredField("context").apply {
                isAccessible = true
                set(receiver, context)
            }
            setMode(OperationMode.PROXY_MODE)
            status.setIptablesRulesUpdateRequested(false)
        }

        fun setMode(mode: OperationMode) {
            status.mode = mode
            ModulesReceiver::class.java.getDeclaredField("savedOperationMode").apply {
                isAccessible = true
                set(receiver, mode)
            }
        }

        fun register() {
            for (method in listOf("registerPackageChanged", "registerUserProfilesChanged")) {
                ModulesReceiver::class.java.getDeclaredMethod(method).apply {
                    isAccessible = true
                    invoke(receiver)
                }
            }
            ModulesReceiver::class.java.getDeclaredField("commonReceiversRegistered").apply {
                isAccessible = true
                setBoolean(receiver, true)
            }
        }

        fun deliver(action: String) {
            ModulesReceiver::class.java.getDeclaredMethod(
                "intentOnReceive", Intent::class.java, String::class.java
            ).apply {
                isAccessible = true
                invoke(receiver, Intent(action), action)
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            assertTrue(context.services.isEmpty())
            assertFalse(status.isIptablesRulesUpdateRequested)
        }

        override fun close() {
            try {
                receiver.unregisterReceivers()
            } finally {
                status.mode = savedMode
                status.setIptablesRulesUpdateRequested(savedRulesUpdate)
            }
        }
    }

    @Test fun registrationCoversPackageProfileAndExternalAppChanges() {
        Fixture().use { f ->
            f.register()
            assertEquals(2, f.context.filters.size)
            val packages = f.context.filters[0]
            assertEquals(4, packages.countActions())
            for (action in listOf(Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REMOVED,
                Intent.ACTION_PACKAGE_REPLACED, Intent.ACTION_PACKAGE_CHANGED)) {
                assertTrue(packages.hasAction(action))
            }
            assertEquals(1, packages.countDataSchemes())
            assertEquals("package", packages.getDataScheme(0))
            val profiles = f.context.filters[1]
            for (action in listOf(Intent.ACTION_MANAGED_PROFILE_ADDED, Intent.ACTION_MANAGED_PROFILE_REMOVED,
                Intent.ACTION_EXTERNAL_APPLICATIONS_AVAILABLE, Intent.ACTION_EXTERNAL_APPLICATIONS_UNAVAILABLE)) {
                assertTrue(profiles.hasAction(action))
            }
            assertEquals(0, profiles.countDataSchemes())
            val unlockActions = listOf("android.intent.action.MANAGED_PROFILE_AVAILABLE",
                "android.intent.action.MANAGED_PROFILE_UNAVAILABLE",
                "android.intent.action.MANAGED_PROFILE_UNLOCKED", "android.intent.action.USER_UNLOCKED")
            for (action in unlockActions) {
                assertEquals(Build.VERSION.SDK_INT >= Build.VERSION_CODES.N, profiles.hasAction(action))
            }
        }
    }

    @Test fun registrationInvalidatesMissedEventsAndUnregistrationReleasesReceiver() {
        Fixture().use { f ->
            assertEquals(0L, f.inventory.version)
            f.register()
            assertEquals(1L, f.inventory.version)
            f.receiver.unregisterReceivers()
            assertEquals(listOf(f.receiver), f.context.unregistered)
            f.register()
            assertEquals(2L, f.inventory.version)
            assertEquals(4, f.context.filters.size)
        }
    }

    @Test fun metadataChangesOnlyInvalidateInEveryOperationMode() {
        Fixture().use { f ->
            for (mode in listOf(OperationMode.VPN_MODE, OperationMode.ROOT_MODE, OperationMode.PROXY_MODE)) {
                f.setMode(mode)
                for (action in listOf(Intent.ACTION_PACKAGE_CHANGED, Intent.ACTION_PACKAGE_REPLACED,
                    Intent.ACTION_MANAGED_PROFILE_ADDED, Intent.ACTION_MANAGED_PROFILE_REMOVED,
                    Intent.ACTION_EXTERNAL_APPLICATIONS_AVAILABLE, Intent.ACTION_EXTERNAL_APPLICATIONS_UNAVAILABLE)) {
                    val version = f.inventory.version
                    f.deliver(action)
                    assertEquals(version + 1, f.inventory.version)
                    assertTrue(f.context.filters.isEmpty())
                }
            }
        }
    }
}
