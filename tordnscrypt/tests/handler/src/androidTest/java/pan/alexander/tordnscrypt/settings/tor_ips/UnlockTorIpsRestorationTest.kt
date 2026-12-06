package pan.alexander.tordnscrypt.settings.tor_ips

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import androidx.lifecycle.ViewModel
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.Lazy
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.App
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.di.ViewModelFactory
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsInteractor
import pan.alexander.tordnscrypt.domain.resources.ResourceRepository
import pan.alexander.tordnscrypt.settings.SettingsActivity
import pan.alexander.tordnscrypt.modules.ModulesStatus
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentLinkedQueue
import javax.inject.Provider
import kotlin.coroutines.CoroutineContext

@RunWith(AndroidJUnit4::class)
class UnlockTorIpsRestorationTest {
    @Test fun deviceEditorRestoresIntoFreshViewModel() = checkRestoration("device")
    @Test fun tetherEditorRestoresIntoFreshViewModel() = checkRestoration("tether")

    private fun checkRestoration(list: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val preferences = SiteTestPreferences()
        for (key in listOf("clearnetIPs", "unlockIPs", "clearnetIPsTether", "unlockIPsTether")) {
            preferences.sets[key] = setOf("192.0.2.10")
        }
        val sites = preferences.interactor()
        val queuedDns = ConcurrentLinkedQueue<Runnable>()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { queuedDns.add(block) }
        }
        val resources = object : ResourceRepository {
            override fun getPleaseWaitString() = "Please wait"
            override fun getWrongIpString() = "Invalid hostname or IP address"
            override fun getNoAddressesString() = "No addresses found"
        }
        val dns = Proxy.newProxyInstance(DnsInteractor::class.java.classLoader, arrayOf(DnsInteractor::class.java)) { _, _, _ ->
            error("No DNS work should execute in the restoration test")
        } as DnsInteractor
        val context = object : ContextWrapper(instrumentation.targetContext) {
            override fun getApplicationContext(): Context = this
            override fun startService(service: Intent) = null
            override fun startForegroundService(service: Intent) = null
        }
        val status = ModulesStatus.getInstance()
        val oldRules = ModulesStatus::class.java.getDeclaredMethod("isIptablesRulesUpdateRequested")
            .apply { isAccessible = true }.invoke(status) as Boolean
        val bootstrap = UnlockTorIpsFragment()
        App.instance.daggerComponent.inject(bootstrap)
        val factory = bootstrap.viewModelFactory as ViewModelFactory
        val providersField = ViewModelFactory::class.java.getDeclaredField("viewModels").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val originalProviders = providersField.get(factory) as Map<Class<out ViewModel>, Provider<ViewModel>>
        val providers = originalProviders.toMutableMap()
        providers[UnlockTorIpsViewModel::class.java] = Provider {
            UnlockTorIpsViewModel(sites, Lazy { dns }, dispatcher,
                CoroutineExceptionHandler { _, error -> throw AssertionError(error) }, Lazy { resources }, context)
        }
        providersField.set(factory, providers)
        try {
            ActivityScenario.launch<SettingsActivity>(Intent(instrumentation.targetContext, SettingsActivity::class.java)).use { scenario ->
                scenario.onActivity { activity ->
                    val manager = activity.supportFragmentManager
                    val arguments = Bundle().apply { putString("deviceOrTether", list) }
                    val original = UnlockTorIpsFragment().apply { this.arguments = arguments }
                    manager.beginTransaction().replace(R.id.fragment_container, original).commitNow()
                    val originalModel = original.viewModel
                    assertNotNull(originalModel.domainIpLiveData.value)
                    val bypass = if (list == "device") originalModel.routeAllThroughTorDevice else originalModel.routeAllThroughTorTether
                    val ipsKey = (if (bypass) "clearnetIPs" else "unlockIPs") + if (list == "tether") "Tether" else ""
                    val state = requireNotNull(manager.saveFragmentInstanceState(original))
                    manager.beginTransaction().remove(original).commitNow()
                    // Saved fragment state with a fresh ViewModel reproduces process restoration,
                    // rather than configuration recreation retaining the previous ViewModel.
                    val restored = UnlockTorIpsFragment().apply {
                        this.arguments = arguments
                        setInitialSavedState(state)
                    }
                    manager.beginTransaction().replace(R.id.fragment_container, restored).commitNow()
                    assertNotSame(originalModel, restored.viewModel)
                    assertNotNull("Restoration must reload the configured list", restored.viewModel.domainIpLiveData.value)
                    assertEquals(list, restored.viewModel.deviceOrTether)
                    assertTrue(restored.viewModel.submitEntry("192.0.2.20", null, true))
                    assertEquals(setOf("192.0.2.10", "192.0.2.20"), preferences.sets[ipsKey])
                }
            }
        } finally {
            providersField.set(factory, originalProviders)
            queuedDns.clear()
            status.setIptablesRulesUpdateRequested(oldRules)
        }
    }
}
