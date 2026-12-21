package pan.alexander.tordnscrypt.connection_logs

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.SystemClock
import android.view.Gravity
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager.widget.ViewPager
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import pan.alexander.tordnscrypt.AcceptedAgreementRule
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.MainActivity
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.TopFragment
import pan.alexander.tordnscrypt.dnscrypt_fragment.DNSCryptFragmentPresenter
import pan.alexander.tordnscrypt.dnscrypt_fragment.DNSCryptFragmentView
import pan.alexander.tordnscrypt.domain.connection_records.ConnectionRecordsInteractorInterface
import pan.alexander.tordnscrypt.domain.log_reader.DNSCryptInteractorInterface
import pan.alexander.tordnscrypt.domain.log_reader.LogDataModel
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import pan.alexander.tordnscrypt.main_fragment.ViewPagerAdapter
import pan.alexander.tordnscrypt.modules.ModulesAux
import pan.alexander.tordnscrypt.utils.enums.ModuleState.RUNNING
import pan.alexander.tordnscrypt.utils.enums.ModuleState.STARTING
import pan.alexander.tordnscrypt.utils.enums.ModuleState.STOPPED
import java.lang.reflect.Proxy

@RunWith(AndroidJUnit4::class)
class DnsVersionLifecycleTest {
    @get:Rule val acceptedAgreement = AcceptedAgreementRule()

    @Test fun startupRenderingWaitsForViewsWithoutChangingRecoveryState() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val modules = ConnectionLogModuleStates(useProxyMode = true)
        val savedRunning = ModulesAux.isDnsCryptSavedStateRunning()
        try {
            ModulesAux.saveDNSCryptStateRunning(false)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
                awaitVersion(scenario)
                scenario.onActivity { it.mainFragment.dnsCryptFragmentPresenter.onStop() }
                for (transition in listOf("unchanged", "starting", "paused", "recovering")) {
                    var viewReady = false
                    var versionRenders = 0
                    lateinit var presenter: DNSCryptFragmentPresenter
                    scenario.onActivity { activity ->
                        modules.status.dnsCryptState = STOPPED
                        ModulesAux.saveDNSCryptStateRunning(false)
                        val view = Proxy.newProxyInstance(DNSCryptFragmentView::class.java.classLoader,
                            arrayOf(DNSCryptFragmentView::class.java)) { _, method, args ->
                            when (method.name) {
                                "getFragmentActivity" -> activity
                                "setDNSCryptLogViewText" -> {
                                    if (viewReady && args.isNullOrEmpty()) {
                                        versionRenders++
                                    }
                                    null
                                }
                                else -> null
                            }
                        } as DNSCryptFragmentView
                        presenter = DNSCryptFragmentPresenter(view)
                        presenter.preferenceRepository = dagger.Lazy {
                            Proxy.newProxyInstance(PreferenceRepository::class.java.classLoader,
                                arrayOf(PreferenceRepository::class.java)) { _, method, args ->
                                check(method.name == "getBoolPreference")
                                args!![0] == "DNSCrypt Installed"
                            } as PreferenceRepository
                        }
                        presenter.dnsCryptInteractor = dagger.Lazy {
                            Proxy.newProxyInstance(DNSCryptInteractorInterface::class.java.classLoader,
                                arrayOf(DNSCryptInteractorInterface::class.java)) { _, _, _ -> null }
                                as DNSCryptInteractorInterface
                        }
                        presenter.connectionRecordsInteractor = dagger.Lazy {
                            Proxy.newProxyInstance(ConnectionRecordsInteractorInterface::class.java.classLoader,
                                arrayOf(ConnectionRecordsInteractorInterface::class.java)) { _, _, _ -> null }
                                as ConnectionRecordsInteractorInterface
                        }
                        presenter.onStart()
                        assertEquals("Startup render must initially miss the unavailable view", 0, versionRenders)
                        viewReady = true
                        when (transition) {
                            "starting" -> modules.status.dnsCryptState = STARTING
                            "paused" -> presenter.onStop()
                            "recovering" -> {
                                ModulesAux.saveDNSCryptStateRunning(true)
                                presenter.onDNSCryptLogUpdated(LogDataModel(lines = ""))
                            }
                        }
                    }
                    instrumentation.waitForIdleSync()
                    scenario.onActivity {
                        assertEquals(transition, if (transition == "unchanged") 1 else 0, versionRenders)
                        assertEquals("$transition must preserve recovery preferences",
                            transition == "recovering", ModulesAux.isDnsCryptSavedStateRunning())
                        presenter.onStop()
                    }
                }
            }
        } finally {
            ModulesAux.saveDNSCryptStateRunning(savedRunning)
            modules.close()
        }
    }

    private fun awaitVersion(scenario: ActivityScenario<MainActivity>) {
        val deadline = SystemClock.uptimeMillis() + 10000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            scenario.onActivity {
                val text = it.findViewById<TextView>(R.id.tvDNSCryptLog)
                ready = it.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
                    && text != null && text.text.toString() ==
                    it.getString(R.string.tvDNSDefaultLog) + " " + TopFragment.DNSCryptVersion
                    && text.gravity == Gravity.CENTER
            }
            if (ready) {
                return
            }
            SystemClock.sleep(25)
        }
        fail("DNS version was not initialized on the portrait page")
    }

    @Test fun reopeningPreservesStoppedDnsVersionAfterRunningOtherTabs() {
        val modules = ConnectionLogModuleStates(useProxyMode = true)
        val savedI2p = modules.status.itpdState
        try {
            modules.status.itpdState = STOPPED
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
                awaitVersion(scenario)
                scenario.onActivity {
                    modules.status.torState = RUNNING
                    modules.status.itpdState = RUNNING
                }
            }
            modules.status.dnsCryptState = STOPPED
            modules.status.torState = RUNNING
            modules.status.itpdState = RUNNING
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity {
                    it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    val pager = it.findViewById<ViewPager>(R.id.viewPager)
                    val adapter = pager.adapter as ViewPagerAdapter
                    pager.setCurrentItem(adapter.getPagePosition(ViewPagerAdapter.PagerTitle.DNS), false)
                }
                awaitVersion(scenario)
                scenario.recreate()
                awaitVersion(scenario)
            }
        } finally {
            modules.status.itpdState = savedI2p
            modules.close()
        }
    }
}
