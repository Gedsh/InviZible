package pan.alexander.tordnscrypt.modules

import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.App
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import pan.alexander.tordnscrypt.settings.firewall.ALLOW_ACTION
import pan.alexander.tordnscrypt.settings.firewall.DENY_ACTION
import pan.alexander.tordnscrypt.settings.firewall.FirewallNotification
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.FIREWALL_ENABLED
import java.lang.reflect.Proxy
import javax.inject.Provider

@RunWith(AndroidJUnit4::class)
class ModulesReceiverFirewallNotificationTest {
    private class RecordingContext : ContextWrapper(
        InstrumentationRegistry.getInstrumentation().targetContext
    ) {
        val registered = mutableListOf<BroadcastReceiver>()
        val unregistered = mutableListOf<BroadcastReceiver>()
        var failRegistration = false
        var flags: Int? = null
        lateinit var filter: IntentFilter

        private fun recordRegistration(receiver: BroadcastReceiver?, filter: IntentFilter?): Intent? {
            check(!failRegistration) { "Injected registration failure" }
            registered.add(requireNotNull(receiver))
            this.filter = requireNotNull(filter)
            return null
        }

        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter?): Intent? =
            recordRegistration(receiver, filter)

        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter?, flags: Int): Intent? {
            this.flags = flags
            return recordRegistration(receiver, filter)
        }

        override fun unregisterReceiver(receiver: BroadcastReceiver) {
            unregistered.add(receiver)
        }
    }

    private fun receiver(context: Context, factory: Provider<FirewallNotification>): ModulesReceiver =
        ModulesReceiver(null, null, null, null, null, null, null, null, null, factory, null).also {
            ModulesReceiver::class.java.getDeclaredField("context").apply {
                isAccessible = true
                set(it, context)
            }
        }

    private fun invoke(receiver: ModulesReceiver, method: String) {
        ModulesReceiver::class.java.getDeclaredMethod(method).apply { isAccessible = true }.invoke(receiver)
    }

    @Test fun eachRegistrationUsesAFreshInjectedReceiverAndCleanupClosesThatInstance() {
        val context = RecordingContext()
        var creations = 0
        val receiver = receiver(context, Provider {
            creations++
            FirewallNotification().apply {
                preferenceRepository = dagger.Lazy { error("Unexpected preference access") }
                appsPolicy = dagger.Lazy { error("Unexpected policy access") }
            }
        })
        assertEquals(0, creations)
        repeat(2) {
            invoke(receiver, "registerFirewallReceiver")
            invoke(receiver, "unregisterFirewallReceiver")
        }
        assertEquals(2, creations)
        assertNotSame(context.registered[0], context.registered[1])
        assertEquals(context.registered, context.unregistered)
        assertTrue(context.filter.hasAction(Intent.ACTION_PACKAGE_ADDED))
        assertTrue(context.filter.hasAction(Intent.ACTION_PACKAGE_REMOVED))
        assertTrue(context.filter.hasAction(ALLOW_ACTION))
        assertTrue(context.filter.hasAction(DENY_ACTION))
        assertTrue(context.filter.hasDataScheme("package"))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            assertEquals(Context.RECEIVER_NOT_EXPORTED, context.flags)
        } else {
            assertNull(context.flags)
        }
    }

    @Test fun failedRegistrationDoesNotRetainAnUnregisteredReceiver() {
        val context = RecordingContext()
        val receiver = receiver(context, Provider {
            FirewallNotification().apply {
                preferenceRepository = dagger.Lazy { error("Unexpected preference access") }
                appsPolicy = dagger.Lazy { error("Unexpected policy access") }
            }
        })
        context.failRegistration = true
        try {
            invoke(receiver, "registerFirewallReceiver")
            fail("Registration must fail")
        } catch (expected: java.lang.reflect.InvocationTargetException) {
            assertTrue(expected.cause is IllegalStateException)
        }
        val field = ModulesReceiver::class.java.getDeclaredField("firewallNotificationReceiver")
            .apply { isAccessible = true }
        assertNull(field.get(receiver))
        context.failRegistration = false
        invoke(receiver, "registerFirewallReceiver")
        invoke(receiver, "unregisterFirewallReceiver")
        assertEquals(context.registered, context.unregistered)
        assertNull(field.get(receiver))
    }

    @Test fun disabledFirewallUsesInjectedPreferencesWithoutInitializingPolicy() {
        var reads = 0
        val preferences = Proxy.newProxyInstance(PreferenceRepository::class.java.classLoader,
            arrayOf(PreferenceRepository::class.java)) { _, method, args ->
            check(method.name == "getBoolPreference" && args[0] == FIREWALL_ENABLED)
            reads++
            false
        } as PreferenceRepository
        val receiver = FirewallNotification().apply {
            preferenceRepository = dagger.Lazy { preferences }
            appsPolicy = dagger.Lazy { error("Disabled firewall must not access policy") }
        }
        receiver.onReceive(RecordingContext(), Intent(ALLOW_ACTION))
        assertEquals(1, reads)
    }

    @Test fun manifestReceiverRetainsNoArgumentConstructionAndInjectsBeforeHandling() {
        val receiver = FirewallNotification::class.java.getConstructor().newInstance()
        val app = App.instance
        val preferences = app.daggerComponent.getPreferenceRepository().get()
        val enabled = preferences.getBoolPreference(FIREWALL_ENABLED)
        try {
            preferences.setBoolPreference(FIREWALL_ENABLED, false)
            receiver.onReceive(RecordingContext(), Intent(ALLOW_ACTION))
            assertSame(preferences, receiver.preferenceRepository.get())
            val first = receiver.appsPolicy.get()
            val second = FirewallNotification()
            app.daggerComponent.inject(second)
            assertSame(first, second.appsPolicy.get())
        } finally {
            preferences.setBoolPreference(FIREWALL_ENABLED, enabled)
        }
    }
}
