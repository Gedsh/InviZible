package pan.alexander.tordnscrypt.settings.tor_ips

import android.content.Context
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.data.tor_ips.SiteAddressesRepositoryImpl
import pan.alexander.tordnscrypt.domain.tor_ips.TorIpsInteractorImpl
import pan.alexander.tordnscrypt.utils.preferences.AppPreferenceHelperImpl
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.IPS_FOR_CLEARNET
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.CoroutineContext

@RunWith(AndroidJUnit4::class)
class SitePreferencesConsistencyTest {
    private class PausedMain : CoroutineDispatcher() {
        val tasks = ConcurrentLinkedQueue<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { tasks.add(block) }
        fun drain() { while (true) (tasks.poll() ?: return).run() }
    }

    private class Fixture : AutoCloseable {
        val preferences = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("site-consistency-test", Context.MODE_PRIVATE)
        val dispatcher = PausedMain()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val helper = AppPreferenceHelperImpl(preferences, scope)
        val sites = TorIpsInteractorImpl(SiteAddressesRepositoryImpl(preferences))
        init {
            preferences.edit { clear() }
            helper.setPreference("unrelated", true)
            assertFalse(preferences.getBoolean("unrelated", false))
        }
        fun drainMain() = InstrumentationRegistry.getInstrumentation().runOnMainSync { dispatcher.drain() }
        override fun close() {
            scope.cancel()
            drainMain()
            preferences.edit { clear() }
        }
    }

    @Test fun fastWorkerResultsAndRoutingAreVisibleBeforeMainQueueRuns(): Unit = Fixture().use { f ->
        f.preferences.edit { putStringSet("clearnetHosts", setOf("https://a.example", "https://b.example")) }
        f.sites.getDomainIpsFromPreferences("clearnetHosts", "clearnetIPs", "")
        f.sites.saveResolvedAddresses("clearnetHosts", "https://a.example", setOf("192.0.2.1"))
        f.sites.saveResolvedAddresses("clearnetHosts", "https://b.example", setOf("192.0.2.2"))
        f.sites.saveRoutingAddresses("clearnetHosts", "clearnetIPs", true)
        val entries = f.sites.getDomainIpsFromPreferences("clearnetHosts", "clearnetIPs", "")
            .filterIsInstance<DomainEntity>().associate { it.domain to it.ips }
        assertEquals(setOf("192.0.2.1"), entries["https://a.example"])
        assertEquals(setOf("192.0.2.2"), entries["https://b.example"])
        assertEquals(setOf("192.0.2.1", "192.0.2.2"), f.preferences.getStringSet(IPS_FOR_CLEARNET, emptySet()))
        assertFalse("The unrelated preference helper must remain asynchronous", f.preferences.getBoolean("unrelated", false))
    }

    @Test fun workerWritesCannotRestoreAnEntryDeletedBeforeMainQueueDrains(): Unit = Fixture().use { f ->
        f.sites.addDomainToPreferences("https://a.example", "clearnetHosts")
        f.sites.saveResolvedAddresses("clearnetHosts", "https://a.example", setOf("192.0.2.1"))
        f.sites.saveRoutingAddresses("clearnetHosts", "clearnetIPs", true)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            f.sites.deleteDomainIpFromPreferences(DomainEntity("https://a.example", emptySet(), true), "clearnetHosts", "clearnetIPs")
            f.sites.saveRoutingAddresses("clearnetHosts", "clearnetIPs", true)
        }
        f.drainMain()
        assertTrue(f.preferences.getStringSet("clearnetHosts", emptySet())!!.isEmpty())
        assertTrue(f.preferences.getStringSet(IPS_FOR_CLEARNET, emptySet())!!.isEmpty())
        assertTrue(f.sites.getDomainIpsFromPreferences("clearnetHosts", "clearnetIPs", "").isEmpty())
    }
}
