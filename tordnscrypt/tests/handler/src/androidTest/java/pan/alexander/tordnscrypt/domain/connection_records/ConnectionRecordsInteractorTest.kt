package pan.alexander.tordnscrypt.domain.connection_records

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.domain.connection_records.entities.ConnectionData
import pan.alexander.tordnscrypt.domain.connection_records.entities.DnsRecord
import pan.alexander.tordnscrypt.domain.connection_records.entities.ConnectionLogRecord
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.utils.enums.ModuleState
import pan.alexander.tordnscrypt.utils.enums.ModuleState.*
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.CONNECTION_LOGS

@RunWith(AndroidJUnit4::class)
class ConnectionRecordsInteractorTest {
    private class Fixture : AutoCloseable {
        val status = ModulesStatus.getInstance()
        private val savedMode = status.mode
        private val savedDns = status.dnsCryptState
        private val savedTor = status.torState
        private val savedI2p = status.itpdState
        private val firewall = ModulesStatus::class.java.getDeclaredField("firewallState").apply {
            isAccessible = true
        }
        private val savedFirewall = status.firewallState
        private val context = InstrumentationRegistry.getInstrumentation().targetContext
        private val preferences = context.getSharedPreferences("records-interactor-test", Context.MODE_PRIVATE)
        var reads = 0
        var failRead = false
        var raw: List<ConnectionData> = emptyList()
        val recordUpdates = mutableListOf<List<ConnectionLogRecord>>()
        private val recordListener = object : OnConnectionLogRecordsUpdatedListener {
            override fun isActive() = true
            override fun onConnectionRecordsUpdated(records: List<ConnectionLogRecord>) {
                recordUpdates.add(records)
            }
        }
        private val repository = object : ConnectionRecordsRepository {
            override fun getRawConnectionRecords(): List<ConnectionData> {
                reads++
                check(!failRead) { "Synthetic repository failure" }
                return raw
            }
            override fun clearConnectionRawRecords() { raw = emptyList() }
            override fun connectionRawRecordsNoMoreRequired() = Unit
        }
        val interactor = ConnectionRecordsInteractor(repository,
            { error("Empty or suppressed records must not initialize the converter") },
            { preferences })

        init {
            status.mode = OperationMode.VPN_MODE
            preferences.edit().putBoolean(CONNECTION_LOGS, true).commit()
            status.dnsCryptState = STOPPED
            status.torState = STOPPED
            status.itpdState = STOPPED
            firewall.set(status, STOPPED)
            interactor.addRecordListener(recordListener)
        }

        fun setFirewall(state: ModuleState) { firewall.set(status, state) }

        override fun close() {
            status.mode = savedMode
            interactor.removeRecordListener(recordListener)
            assertFalse(interactor.hasAnyListener())
            status.dnsCryptState = savedDns
            status.torState = savedTor
            status.itpdState = savedI2p
            firewall.set(status, savedFirewall)
            preferences.edit().clear().commit()
        }
    }

    @Test fun proxyModeHidesRecordsWithoutReadingSource() {
        Fixture().use { fixture ->
            fixture.status.mode = OperationMode.PROXY_MODE
            fixture.status.dnsCryptState = RUNNING
            fixture.status.torState = RUNNING
            fixture.interactor.convertRecords()
            assertEquals(0, fixture.reads)
            assertEquals(listOf(emptyList<ConnectionLogRecord>()), fixture.recordUpdates)
        }
    }

    @Test fun emptySourcePublishesClearWhileAnyRelevantModuleIsActive() {
        Fixture().use { fixture ->
            fixture.status.dnsCryptState = RUNNING
            fixture.interactor.convertRecords()
            fixture.status.dnsCryptState = STOPPED
            fixture.status.torState = STARTING
            fixture.interactor.convertRecords()
            fixture.status.torState = STOPPED
            fixture.setFirewall(RUNNING)
            fixture.interactor.convertRecords()
            assertEquals(3, fixture.reads)
            assertEquals(3, fixture.recordUpdates.size)
            assertTrue(fixture.recordUpdates.all { it.isEmpty() })
        }
    }

    @Test fun stoppedOrStoppingModulesHideRetainedRecordsWithoutReadingSource() {
        Fixture().use { fixture ->
            fixture.raw = listOf(DnsRecord(1L, "example.com", "example.com", "", "", 0, "192.0.2.1"))
            fixture.interactor.convertRecords()
            fixture.status.dnsCryptState = STOPPING
            fixture.status.torState = STOPPING
            fixture.setFirewall(STOPPING)
            fixture.interactor.convertRecords()
            fixture.status.itpdState = RUNNING
            fixture.interactor.convertRecords()
            assertEquals(0, fixture.reads)
            assertEquals(3, fixture.recordUpdates.size)
            assertTrue(fixture.recordUpdates.all { it.isEmpty() })
            assertEquals(1, fixture.raw.size)
        }
    }

    @Test fun clearingHistoryKeepsStructuredListenerAttached() {
        Fixture().use { fixture ->
            fixture.status.dnsCryptState = RUNNING
            fixture.raw = listOf(DnsRecord(1L, "example.com", "example.com", "", "", 0, "192.0.2.1"))
            fixture.interactor.clearConnectionRecords()
            assertTrue(fixture.raw.isEmpty())
            assertTrue(fixture.interactor.hasAnyListener())
            fixture.interactor.convertRecords()
            assertEquals(listOf(emptyList<ConnectionLogRecord>()), fixture.recordUpdates)
        }
    }

    @Test fun repositoryFailureDoesNotPublishAnEmptySnapshot() {
        Fixture().use { fixture ->
            fixture.status.torState = RUNNING
            fixture.failRead = true
            fixture.interactor.convertRecords()
            assertEquals(1, fixture.reads)
            assertTrue(fixture.recordUpdates.isEmpty())
        }
    }
}
