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
import pan.alexander.tordnscrypt.domain.connection_records.ConnectionLogRecordsInteractor
import pan.alexander.tordnscrypt.domain.connection_records.OnConnectionLogRecordsUpdatedListener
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
    @Test fun moduleOutputRefreshesWhenDifferentLinesHaveTheSameLength() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ConnectionLogModuleStates().use { modules ->
            val rendered = ArrayList<String>()
            lateinit var presenter: DNSCryptFragmentPresenter
            instrumentation.runOnMainSync {
                modules.status.dnsCryptState = RUNNING
                val activity = Activity()
                val view = Proxy.newProxyInstance(DNSCryptFragmentView::class.java.classLoader,
                    arrayOf(DNSCryptFragmentView::class.java)) { _, method, args ->
                    when (method.name) {
                        "getFragmentActivity" -> activity
                        "setDNSCryptLogViewText" -> {
                            if (!args.isNullOrEmpty()) {
                                rendered.add(args[0].toString())
                            }
                            null
                        }
                        else -> null
                    }
                } as DNSCryptFragmentView
                presenter = DNSCryptFragmentPresenter(view)
                DNSCryptFragmentPresenter::class.java.getDeclaredField("fixedModuleState").apply {
                    isAccessible = true
                    set(presenter, RUNNING)
                }
                presenter.onDNSCryptLogUpdated(LogDataModel(lines = "first"))
                presenter.onDNSCryptLogUpdated(LogDataModel(lines = "other"))
                presenter.onDNSCryptLogUpdated(LogDataModel(lines = "other"))
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                try {
                    assertEquals(listOf("first", "other"), rendered)
                } finally {
                    presenter.onStop()
                }
            }
        }
    }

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
                    }
                    for (lines in listOf("", "old DNSCrypt output", "later shutdown output")) {
                        instrumentation.runOnMainSync {
                            presenter.onDNSCryptLogUpdated(LogDataModel(lines = lines))
                        }
                        instrumentation.waitForIdleSync()
                        assertEquals("$runningModule, orientation=$orientation",
                            "version",
                            displayed)
                        assertEquals("Repeated stopped callbacks must preserve the initial label",
                            1, versionRenders)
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

    @Test fun dnsPresenterOnlySubscribesToModuleOutput() {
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
                        object : ConnectionLogRecordsInteractor {
                            override fun addOnConnectionRecordsUpdatedListener(listener: OnConnectionLogRecordsUpdatedListener) { connectionAdds++ }
                            override fun removeOnConnectionRecordsUpdatedListener(listener: OnConnectionLogRecordsUpdatedListener) {}
                            override fun clearConnectionRecords() { fail("Changing display must not clear history") }
                        }
                    }
                    presenter.displayLog()
                    assertEquals(1, dnsAdds)
                    assertEquals(0, connectionAdds)
                    presenter.stopDisplayLog()
                    preferences.edit().clear().commit()
                }
            } finally {
                status.mode = mode
            }
        }
    }
}
