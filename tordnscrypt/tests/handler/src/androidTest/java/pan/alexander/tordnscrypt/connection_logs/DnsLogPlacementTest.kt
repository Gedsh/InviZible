package pan.alexander.tordnscrypt.connection_logs

import android.app.Activity
import android.content.res.Configuration
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.dnscrypt_fragment.DNSCryptFragmentPresenter
import pan.alexander.tordnscrypt.dnscrypt_fragment.DNSCryptFragmentView
import pan.alexander.tordnscrypt.domain.connection_records.ConnectionRecordsInteractorInterface
import pan.alexander.tordnscrypt.domain.connection_records.OnConnectionRecordsUpdatedListener
import pan.alexander.tordnscrypt.domain.log_reader.DNSCryptInteractorInterface
import pan.alexander.tordnscrypt.domain.log_reader.LogDataModel
import pan.alexander.tordnscrypt.domain.log_reader.dnscrypt.OnDNSCryptLogUpdatedListener
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.modules.ModulesAux
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.utils.enums.ModuleState.RUNNING
import pan.alexander.tordnscrypt.utils.enums.ModuleState.STOPPED
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.CONNECTION_LOGS
import java.lang.reflect.Proxy

@RunWith(AndroidJUnit4::class)
class DnsLogPlacementTest {
    @Test fun stoppedDnsRetainsVersionWhileOtherModulesKeepParsing() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val modules = ConnectionLogModuleStates()
        val mode = modules.status.mode
        val savedDnsRunning = ModulesAux.isDnsCryptSavedStateRunning()
        val firewall = ModulesStatus::class.java.getDeclaredField("firewallState").apply {
            isAccessible = true
        }
        val preferences = context.getSharedPreferences("dns-stopped-display-test", 0)
        preferences.edit().putBoolean(CONNECTION_LOGS, true).commit()
        try {
            ModulesAux.saveDNSCryptStateRunning(false)
            modules.status.mode = OperationMode.VPN_MODE
            for (orientation in listOf(Configuration.ORIENTATION_PORTRAIT, Configuration.ORIENTATION_LANDSCAPE)) {
                for (runningModule in listOf("tor", "firewall")) {
                    lateinit var presenter: DNSCryptFragmentPresenter
                    var displayed = ""
                    var versionRenders = 0
                    instrumentation.runOnMainSync {
                        modules.status.torState = if (runningModule == "tor") RUNNING else STOPPED
                        firewall.set(modules.status, if (runningModule == "firewall") RUNNING else STOPPED)
                        val activity = Activity()
                        val view = Proxy.newProxyInstance(DNSCryptFragmentView::class.java.classLoader,
                            arrayOf(DNSCryptFragmentView::class.java)) { _, method, args ->
                            when (method.name) {
                                "getFragmentActivity" -> activity
                                "setDNSCryptLogViewText" -> {
                                    if (args.isNullOrEmpty()) {
                                        versionRenders++
                                    }
                                    displayed = if (args.isNullOrEmpty()) "version" else args[0].toString()
                                    null
                                }
                                else -> null
                            }
                        } as DNSCryptFragmentView
                        presenter = DNSCryptFragmentPresenter(view)
                        val configuration = Configuration(context.resources.configuration).apply {
                            this.orientation = orientation
                        }
                        DNSCryptFragmentPresenter::class.java.getDeclaredField("context").apply {
                            isAccessible = true
                            set(presenter, context.createConfigurationContext(configuration))
                        }
                        presenter.defaultPreferences = dagger.Lazy { preferences }
                        presenter.setDnsCryptStopped()
                        if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
                            presenter.onConnectionRecordsUpdated("<br />Chrome → example.com")
                        }
                    }
                    for (lines in listOf("", "old DNSCrypt output", "later shutdown output")) {
                        instrumentation.runOnMainSync {
                            presenter.onDNSCryptLogUpdated(LogDataModel(lines = lines))
                        }
                        instrumentation.waitForIdleSync()
                        assertEquals("$runningModule, orientation=$orientation",
                            if (orientation == Configuration.ORIENTATION_PORTRAIT) "version" else "Chrome → example.com",
                            displayed)
                        assertEquals("Repeated stopped callbacks must preserve the initial label",
                            if (orientation == Configuration.ORIENTATION_PORTRAIT) 1 else 0, versionRenders)
                    }
                }
            }
        } finally {
            ModulesAux.saveDNSCryptStateRunning(savedDnsRunning)
            modules.close()
            modules.status.mode = mode
            preferences.edit().clear().commit()
        }
    }

    @Test fun dnsPresenterSubscribesToConnectionRecordsOnlyInLandscape() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val status = ModulesStatus.getInstance()
            val mode = status.mode
            try {
                status.mode = OperationMode.VPN_MODE
                for (orientation in listOf(Configuration.ORIENTATION_PORTRAIT, Configuration.ORIENTATION_LANDSCAPE)) {
                    var connectionAdds = 0
                    var dnsAdds = 0
                    val view = Proxy.newProxyInstance(DNSCryptFragmentView::class.java.classLoader,
                        arrayOf(DNSCryptFragmentView::class.java)) { _, _, _ -> null } as DNSCryptFragmentView
                    val presenter = DNSCryptFragmentPresenter(view)
                    val configuration = Configuration(context.resources.configuration).apply { this.orientation = orientation }
                    DNSCryptFragmentPresenter::class.java.getDeclaredField("context").apply {
                        isAccessible = true
                        set(presenter, context.createConfigurationContext(configuration))
                    }
                    val preferences = context.getSharedPreferences("dns-log-placement-test", 0)
                    preferences.edit().putBoolean(CONNECTION_LOGS, true).commit()
                    presenter.defaultPreferences = dagger.Lazy { preferences }
                    presenter.dnsCryptInteractor = dagger.Lazy {
                        object : DNSCryptInteractorInterface {
                            override fun <T : OnDNSCryptLogUpdatedListener> addOnDNSCryptLogUpdatedListener(onDNSCryptLogUpdatedListener: T) { dnsAdds++ }
                            override fun <T : OnDNSCryptLogUpdatedListener> removeOnDNSCryptLogUpdatedListener(onDNSCryptLogUpdatedListener: T) {}
                        }
                    }
                    presenter.connectionRecordsInteractor = dagger.Lazy {
                        object : ConnectionRecordsInteractorInterface {
                            override fun <T : OnConnectionRecordsUpdatedListener> addOnConnectionRecordsUpdatedListener(onConnectionRecordsUpdatedListener: T) { connectionAdds++ }
                            override fun <T : OnConnectionRecordsUpdatedListener> removeOnConnectionRecordsUpdatedListener(onConnectionRecordsUpdatedListener: T) {}
                            override fun clearConnectionRecords() { fail("Changing display must not clear history") }
                        }
                    }
                    presenter.displayLog()
                    assertEquals(1, dnsAdds)
                    assertEquals(if (orientation == Configuration.ORIENTATION_LANDSCAPE) 1 else 0, connectionAdds)
                    presenter.stopDisplayLog()
                    preferences.edit().clear().commit()
                }
            } finally {
                status.mode = mode
            }
        }
    }
}
