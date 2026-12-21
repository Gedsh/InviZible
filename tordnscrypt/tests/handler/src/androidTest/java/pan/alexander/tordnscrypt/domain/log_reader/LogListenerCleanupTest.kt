package pan.alexander.tordnscrypt.domain.log_reader

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.Before
import org.junit.After
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.domain.connection_records.ConnectionRecordsInteractor
import pan.alexander.tordnscrypt.domain.connection_records.ConnectionRecordsRepository
import pan.alexander.tordnscrypt.domain.connection_records.OnConnectionLogRecordsUpdatedListener
import pan.alexander.tordnscrypt.domain.connection_records.entities.ConnectionData
import pan.alexander.tordnscrypt.domain.log_reader.dnscrypt.DNSCryptInteractor
import pan.alexander.tordnscrypt.domain.log_reader.dnscrypt.OnDNSCryptLogUpdatedListener
import pan.alexander.tordnscrypt.domain.log_reader.itpd.ITPDHtmlInteractor
import pan.alexander.tordnscrypt.domain.log_reader.itpd.ITPDInteractor
import pan.alexander.tordnscrypt.domain.log_reader.itpd.OnITPDHtmlUpdatedListener
import pan.alexander.tordnscrypt.domain.log_reader.itpd.OnITPDLogUpdatedListener
import pan.alexander.tordnscrypt.domain.log_reader.tor.OnTorLogUpdatedListener
import pan.alexander.tordnscrypt.domain.log_reader.tor.TorInteractor
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.utils.enums.ModuleState

@RunWith(AndroidJUnit4::class)
class LogListenerCleanupTest {
    private val status = ModulesStatus.getInstance()
    private val savedMode = status.mode
    private val savedDns = status.dnsCryptState
    private val savedTor = status.torState
    private val savedItpd = status.itpdState

    private fun setStates(state: ModuleState) {
        status.setDnsCryptState(state)
        status.setTorState(state)
        status.setItpdState(state)
    }

    @Before fun runningModules() {
        status.mode = OperationMode.VPN_MODE
        setStates(ModuleState.RUNNING)
    }

    @After fun restoreStates() {
        status.mode = savedMode
        status.setDnsCryptState(savedDns)
        status.setTorState(savedTor)
        status.setItpdState(savedItpd)
    }

    private class Repository : ModulesLogRepository, ConnectionRecordsRepository {
        var reads = 0
        private fun lines(): List<String> { reads++; return emptyList() }
        override fun getDNSCryptLog() = lines()
        override fun getTorLog() = lines()
        override fun getITPDLog() = lines()
        override fun getITPDHtmlData() = lines()
        override fun getRawConnectionRecords(): List<ConnectionData> { reads++; return emptyList() }
        override fun clearConnectionRawRecords() = Unit
        override fun connectionRawRecordsNoMoreRequired() = Unit
    }

    private class Fixture(val kind: Int) {
        val repository = Repository()
        private val context = InstrumentationRegistry.getInstrumentation().targetContext
        private val preferences = context.getSharedPreferences("listener-cleanup-test", Context.MODE_PRIVATE)
        val interactor: Any = when (kind) {
            0 -> DNSCryptInteractor(repository)
            1 -> TorInteractor(repository)
            2 -> ITPDInteractor(repository)
            3 -> ITPDHtmlInteractor(repository)
            else -> ConnectionRecordsInteractor(repository,
                { error("Empty records must not invoke the converter") },
                { preferences })
        }
        private val listenerType = when (kind) {
            0 -> OnDNSCryptLogUpdatedListener::class.java
            1 -> OnTorLogUpdatedListener::class.java
            2 -> OnITPDLogUpdatedListener::class.java
            3 -> OnITPDHtmlUpdatedListener::class.java
            else -> OnConnectionLogRecordsUpdatedListener::class.java
        }
        @Suppress("UNCHECKED_CAST")
        val listeners = interactor.javaClass.getDeclaredField(if (kind == 4) "recordListeners" else "listeners").let {
            it.isAccessible = true
            it.get(interactor) as ConcurrentHashMap<Class<*>, WeakReference<Any>>
        }
        fun listener(distinct: Boolean = false, active: () -> Boolean = { true },
                     updated: () -> Unit = {}): Any {
            val interfaces = if (distinct) arrayOf(listenerType, Runnable::class.java) else arrayOf(listenerType)
            return Proxy.newProxyInstance(listenerType.classLoader, interfaces) { _, method, _ ->
                when (method.name) {
                    "isActive" -> active()
                    else -> { updated(); null }
                }
            }
        }
        fun add(listener: Any) {
            interactor.javaClass.getMethod(if (kind == 4) "addRecordListener" else "addListener", listenerType).invoke(interactor, listener)
        }
        fun available() = interactor.javaClass.getMethod("hasAnyListener").invoke(interactor) as Boolean
        fun parse() {
            val method = listOf("parseDNSCryptLog", "parseTorLog", "parseITPDLog", "parseITPDHTML", "convertRecords")[kind]
            interactor.javaClass.getMethod(method).invoke(interactor)
        }
    }

    @Test fun clearedReferencesDoNotKeepTheLoopAlive() {
        for (kind in 0..4) {
            val f = Fixture(kind)
            val listener = f.listener()
            f.add(listener)
            // Clear deterministically instead of depending on garbage collection timing.
            f.listeners.getValue(listener.javaClass).clear()
            assertFalse("Interactor $kind still reports a listener", f.available())
            assertTrue(f.listeners.isEmpty())
            f.parse()
            assertEquals(0, f.repository.reads)
        }
    }

    @Test fun directParsingPrunesClearedReferencesBeforeReadingEvenEmptyLogs() {
        for (kind in 0..4) {
            val f = Fixture(kind)
            val listener = f.listener()
            f.add(listener)
            f.listeners.getValue(listener.javaClass).clear()
            f.parse()
            assertTrue("Interactor $kind retained a dead entry", f.listeners.isEmpty())
            assertEquals(0, f.repository.reads)
        }
    }

    @Test fun pruningPreservesLiveListenersAndTheirDelivery() {
        for (kind in 0..4) {
            val f = Fixture(kind)
            val dead = f.listener()
            var updates = 0
            val live = f.listener(distinct = true, updated = { updates++ })
            f.add(dead)
            f.add(live)
            f.listeners.getValue(dead.javaClass).clear()
            assertTrue(f.available())
            assertEquals(1, f.listeners.size)
            assertSame(live, f.listeners.getValue(live.javaClass).get())
            f.parse()
            assertEquals(1, f.repository.reads)
            assertEquals(1, updates)
        }
    }

    @Test fun inactiveLogListenersAreRemovedAndNotNotified() {
        for (kind in 0..3) {
            val f = Fixture(kind)
            val listener = f.listener(active = { false }, updated = { fail("Inactive listener notified") })
            f.add(listener)
            f.parse()
            assertTrue(f.listeners.isEmpty())
            assertFalse(f.available())
        }
    }

    @Test fun cleanupCannotRemoveAReplacementRegisteredDuringActivityCheck() {
        for (kind in 0..3) {
            val f = Fixture(kind)
            var updates = 0
            val replacement = f.listener(updated = { updates++ })
            val old = f.listener(active = { f.add(replacement); false })
            assertEquals(old.javaClass, replacement.javaClass)
            f.add(old)
            f.parse()
            assertTrue(f.available())
            assertSame(replacement, f.listeners.getValue(replacement.javaClass).get())
            f.parse()
            assertEquals(1, updates)
        }
    }

    @Test fun stoppedModulesKeepListenersWithoutReadingFilesOrHttp() {
        for (kind in 0..3) {
            val f = Fixture(kind)
            var updates = 0
            val listener = f.listener(updated = { updates++ })
            f.add(listener)
            for (state in listOf(ModuleState.STOPPED, ModuleState.FAULT, ModuleState.UNDEFINED)) {
                setStates(state)
                repeat(3) { f.parse() }
                assertEquals(0, f.repository.reads)
                assertNull(f.interactor.javaClass.getDeclaredField("parser").apply {
                    isAccessible = true
                }.get(f.interactor))
                assertTrue(f.available())
            }
            assertEquals(9, updates)
            setStates(ModuleState.RUNNING)
            f.parse()
            assertEquals(1, f.repository.reads)
            assertEquals(10, updates)
            setStates(ModuleState.STOPPED)
            f.parse()
            assertEquals(1, f.repository.reads)
            assertTrue(f.available())
        }
    }

    @Test fun inactiveListenersArePrunedEvenWhileModulesAreStopped() {
        setStates(ModuleState.STOPPED)
        for (kind in 0..3) {
            val f = Fixture(kind)
            f.add(f.listener(active = { false }, updated = { fail("Inactive listener notified") }))
            f.parse()
            assertFalse(f.available())
            assertEquals(0, f.repository.reads)
        }
    }
}
