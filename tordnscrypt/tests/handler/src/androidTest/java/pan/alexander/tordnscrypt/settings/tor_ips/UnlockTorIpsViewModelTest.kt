package pan.alexander.tordnscrypt.settings.tor_ips

import android.content.ContextWrapper
import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.Lazy
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsFailure
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsInteractor
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsResolutionResult
import pan.alexander.tordnscrypt.domain.resources.ResourceRepository
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.IPS_FOR_CLEARNET
import java.io.IOException
import java.lang.reflect.Proxy

@RunWith(AndroidJUnit4::class)
class UnlockTorIpsViewModelTest {
    private class Editor : AutoCloseable {
        val preferences = SiteTestPreferences()
        val sites = preferences.interactor()
        val answers = mutableMapOf<String, Set<String>>()
        val failures = mutableSetOf<String>()
        val lookups = mutableListOf<String>()
        var onLookup: (String) -> Unit = {}
        private val store = ViewModelStore()
        private val status = ModulesStatus.getInstance()
        private val oldRulesRequested = ModulesStatus::class.java.getDeclaredMethod("isIptablesRulesUpdateRequested")
            .apply { isAccessible = true }.invoke(status) as Boolean
        private val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun getApplicationContext(): Context = this
            override fun startService(service: Intent) = null
            override fun startForegroundService(service: Intent) = null
        }
        private val dns = Proxy.newProxyInstance(DnsInteractor::class.java.classLoader,
            arrayOf(DnsInteractor::class.java)) { _, method, args ->
            val host = args!![0] as String
            lookups.add(host)
            onLookup(host)
            when (method.name) {
                "resolveDomainWithResult" -> DnsResolutionResult(answers[host].orEmpty(),
                    if (host in failures) DnsFailure("Timeout", IOException("Timeout")) else null)
                "reverseResolve" -> throw IOException("No PTR record")
                else -> error("Unexpected DNS call ${method.name}")
            }
        } as DnsInteractor
        private val resources = object : ResourceRepository {
            override fun getPleaseWaitString() = "Please wait"
            override fun getWrongIpString() = "Invalid hostname or IP address"
            override fun getNoAddressesString() = "No addresses found"
        }
        val model = UnlockTorIpsViewModel(sites, Lazy { dns }, Dispatchers.Unconfined,
            CoroutineExceptionHandler { _, error -> throw AssertionError(error) }, Lazy { resources }, context)
            .apply { defineAppropriatePreferenceKeys("device", true, false) }

        init {
            ViewModelProvider(store, object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T = requireNotNull(modelClass.cast(model))
            })[UnlockTorIpsViewModel::class.java]
        }

        fun open() = model.getDomainIps(true)
        fun entry(host: String): DomainEntity = model.domainIpLiveData.value!!.filterIsInstance<DomainEntity>()
            .single { it.domain == host }
        fun resolved(host: String, addresses: Set<String>) {
            sites.addDomainToPreferences(host, "clearnetHosts")
            sites.saveResolvedAddresses("clearnetHosts", host, addresses)
            sites.saveRoutingAddresses("clearnetHosts", "clearnetIPs", true)
        }
        override fun close() {
            store.clear()
            status.setIptablesRulesUpdateRequested(oldRulesRequested)
        }
    }

    private fun withEditor(check: (Editor) -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { Editor().use(check) }
    }

    @Test fun newHostnameIsResolvingBeforeLookupAndNeverShowsPrematureFailure(): Unit = withEditor { e ->
        e.open()
        val host = "https://example.com"
        e.answers[host] = setOf("192.0.2.1")
        val states = mutableListOf<Pair<Boolean, Set<String>>>()
        val observer = androidx.lifecycle.Observer<Set<DomainIpEntity>> { entries ->
            entries.filterIsInstance<DomainEntity>().firstOrNull { it.domain == host }?.let {
                states.add(it.isResolving to it.ips)
            }
        }
        e.model.domainIpLiveData.observeForever(observer)
        try {
            e.onLookup = {
                assertTrue(e.entry(host).isResolving)
                assertTrue(e.entry(host).ips.isEmpty())
            }
            assertTrue(e.model.submitEntry(host, null, true))
            assertEquals(listOf(true to emptySet<String>(), false to setOf("192.0.2.1")), states)
        } finally {
            e.model.domainIpLiveData.removeObserver(observer)
        }
    }

    @Test fun failedLookupEndsLoadingAndReenablingRetriesWithoutKeepingDisplayText(): Unit = withEditor { e ->
        e.open()
        val host = "https://failed.example"
        e.failures.add(host)
        e.onLookup = {
            assertTrue(e.entry(host).isResolving)
            assertTrue(e.entry(host).ips.isEmpty())
        }
        e.model.submitEntry(host, null, true)
        assertFalse(e.entry(host).isResolving)
        assertEquals(setOf("No addresses found"), e.entry(host).ips)
        e.model.saveDomainActiveInPreferences(host, false)
        e.model.addDomainIp(e.entry(host).copy(isActive = false), true)
        assertFalse(e.entry(host).isResolving)
        assertEquals(1, e.lookups.size)
        e.model.saveDomainActiveInPreferences(host, true)
        e.model.addDomainIp(e.entry(host).copy(isActive = true), true)
        assertEquals(2, e.lookups.size)
        assertFalse(e.entry(host).isResolving)
    }

    @Test fun queuedHostnamesAreMarkedResolvingBeforeTheFirstLookup(): Unit = withEditor { e ->
        e.preferences.sets["clearnetHosts"] = linkedSetOf("https://a.example", "https://b.example")
        e.onLookup = {
            if (e.lookups.size == 1) {
                val entries = e.model.domainIpLiveData.value!!.filterIsInstance<DomainEntity>()
                assertEquals(2, entries.size)
                assertTrue(entries.all { it.isResolving && it.ips.isEmpty() })
            }
        }
        e.open()
        assertEquals(2, e.lookups.size)
        assertTrue(e.model.domainIpLiveData.value!!.filterIsInstance<DomainEntity>().none { it.isResolving })
    }

    @Test fun refreshKeepsCachedAddressesVisibleWhileResolving(): Unit = withEditor { e ->
        val host = "https://cached.example"
        e.resolved(host, setOf("192.0.2.1"))
        e.failures.add(host)
        e.onLookup = {
            assertTrue(e.entry(host).isResolving)
            assertEquals(setOf("192.0.2.1"), e.entry(host).ips)
        }
        e.open()
        assertFalse(e.entry(host).isResolving)
        assertEquals(setOf("192.0.2.1"), e.entry(host).ips)
    }

    @Test fun failedNewHostnameDoesNotPreventManualIpFromSaving(): Unit = withEditor { e ->
        e.open()
        assertTrue(e.model.submitEntry("failed.example", null, true))
        assertEquals(setOf("No addresses found"), e.entry("https://failed.example").ips)
        assertTrue(e.model.submitEntry("198.51.100.1", null, true))
        assertEquals(setOf("198.51.100.1"), e.preferences.sets[IPS_FOR_CLEARNET])
        assertEquals(1, e.lookups.count { it == "https://failed.example" })
    }

    @Test fun failedAndEmptyRefreshKeepExistingAddresses(): Unit = withEditor { e ->
        val host = "https://old.example"
        e.resolved(host, setOf("192.0.2.1", "2001:db8::1"))
        e.failures.add(host)
        e.open()
        assertEquals(setOf("192.0.2.1", "2001:db8::1"), e.entry(host).ips)
        e.failures.clear()
        e.open()
        assertEquals(setOf("192.0.2.1", "2001:db8::1"), e.preferences.sets[IPS_FOR_CLEARNET])
        assertFalse(e.entry(host).ips.contains("No addresses found"))
    }

    @Test fun malformedInputNeverReachesResolverOrPreferences(): Unit = withEditor { e ->
        e.open()
        for (input in listOf("bad name", "999.1.1.1", "2001:db8::xyz", "https://", "-bad.example")) {
            assertFalse(e.model.submitEntry(input, null, true))
        }
        assertTrue(e.lookups.isEmpty())
        assertTrue(e.preferences.sets["clearnetHosts"].orEmpty().isEmpty())
        assertTrue(e.preferences.sets["clearnetIPs"].orEmpty().isEmpty())
    }

    @Test fun malformedStoredHostnameIsShownButNeverResolved(): Unit = withEditor { e ->
        e.preferences.sets["clearnetHosts"] = setOf("https://bad name")
        e.open()
        assertTrue(e.lookups.isEmpty())
        assertEquals(setOf("Invalid hostname or IP address"), e.entry("https://bad name").ips)
    }

    @Test fun reopeningRetriesAndSuccessfulResultSavesWithoutLeavingEditor(): Unit = withEditor { e ->
        e.open()
        e.model.submitEntry("example.com", null, true)
        e.answers["https://example.com"] = setOf("192.0.2.1")
        e.open()
        assertEquals(setOf("192.0.2.1"), e.entry("https://example.com").ips)
        assertEquals(setOf("192.0.2.1"), e.preferences.sets[IPS_FOR_CLEARNET])
        assertEquals(2, e.lookups.size)
    }

    @Test fun partialFamilyFailureDoesNotReplaceSavedAddresses(): Unit = withEditor { e ->
        val host = "https://example.com"
        e.resolved(host, setOf("192.0.2.1", "2001:db8::1"))
        e.answers[host] = setOf("192.0.2.2")
        e.failures.add(host)
        e.open()
        assertEquals(setOf("192.0.2.1", "2001:db8::1"), e.preferences.sets[IPS_FOR_CLEARNET])
    }

    @Test fun deleteDuringLookupCannotRestoreEntry(): Unit = withEditor { e ->
        e.open()
        e.answers["https://example.com"] = setOf("192.0.2.1")
        e.onLookup = {
            val entry = e.entry(it)
            e.model.deleteDomainIpFromPreferences(entry)
            e.model.removeDomainIp(entry, true)
        }
        e.model.submitEntry("example.com", null, true)
        assertTrue(e.model.domainIpLiveData.value!!.isEmpty())
        assertTrue(e.preferences.sets[IPS_FOR_CLEARNET].orEmpty().isEmpty())
    }

    @Test fun editingHostnameToIpRemovesOldHostnameAndDoesNotNeedReverseDns(): Unit = withEditor { e ->
        e.resolved("https://example.com", setOf("192.0.2.1"))
        e.open()
        assertTrue(e.model.submitEntry("198.51.100.1", e.entry("https://example.com"), true))
        assertTrue(e.preferences.sets["clearnetHosts"]!!.isEmpty())
        assertEquals(setOf("198.51.100.1"), e.preferences.sets[IPS_FOR_CLEARNET])
    }

    @Test fun editingIpToHostnameRemovesOldIp(): Unit = withEditor { e ->
        e.open()
        e.model.submitEntry("198.51.100.1", null, true)
        e.answers["https://example.com"] = setOf("192.0.2.1")
        val old = e.model.domainIpLiveData.value!!.single()
        assertTrue(e.model.submitEntry("example.com", old, true))
        assertTrue(e.preferences.sets["clearnetIPs"]!!.isEmpty())
        assertEquals(setOf("192.0.2.1"), e.preferences.sets[IPS_FOR_CLEARNET])
    }

    @Test fun unchangedLegacyUrlEditKeepsSavedAddresses(): Unit = withEditor { e ->
        val host = "http://Example.com/path"
        e.resolved(host, setOf("192.0.2.1"))
        e.open()
        assertTrue(e.model.submitEntry(host, e.entry(host), true))
        assertEquals(setOf("192.0.2.1"), e.preferences.sets[IPS_FOR_CLEARNET])
        assertEquals(setOf(host), e.preferences.sets["clearnetHosts"])
    }

    @Test fun failedEditorRefreshCannotOverwriteNewerWorkerAddresses(): Unit = withEditor { e ->
        val host = "https://example.com"
        e.resolved(host, setOf("192.0.2.1"))
        e.onLookup = { e.sites.saveResolvedAddresses("clearnetHosts", it, setOf("192.0.2.2")) }
        e.open()
        assertEquals(setOf("192.0.2.2"), e.preferences.sets[IPS_FOR_CLEARNET])
        assertEquals(setOf("192.0.2.2"), e.entry(host).ips)
    }
}
