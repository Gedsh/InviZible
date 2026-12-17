package pan.alexander.tordnscrypt.connection_logs

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.domain.connection_records.ConnectionRecordsInteractorInterface
import pan.alexander.tordnscrypt.domain.connection_records.OnConnectionRecordsUpdatedListener
import pan.alexander.tordnscrypt.utils.enums.ModuleState.RUNNING
import pan.alexander.tordnscrypt.utils.enums.ModuleState.STOPPING

@RunWith(AndroidJUnit4::class)
class ConnectionLogsPresenterTest {
    @Test fun disabledLoggingShowsIdleWithoutSubscribing() {
        val presenter = ConnectionLogsPresenter { error("Disabled logging must not initialize the interactor") }
        val display = Display()
        presenter.onResume(display, loggingEnabled = false)
        presenter.onConnectionRecordsUpdated("retained records")
        assertEquals(listOf(""), display.records)
        assertFalse(presenter.isLoggingActive())
        presenter.onPause()
    }

    @Test fun changingLoggingSettingClearsTextAndBalancesSubscriptions() {
        ConnectionLogModuleStates().use { modules ->
            modules.status.dnsCryptState = RUNNING
            val records = Records()
            val presenter = ConnectionLogsPresenter { records }
            val display = Display()
            presenter.onResume(display)
            presenter.onConnectionRecordsUpdated("previous")
            assertTrue(presenter.isLoggingActive())
            presenter.setLoggingEnabled(false)
            presenter.onConnectionRecordsUpdated("late records")
            presenter.setLoggingEnabled(false)
            assertEquals(listOf("previous", ""), display.records)
            assertEquals(1, records.removals)
            assertNull(records.listener)
            assertFalse(presenter.isLoggingActive())
            presenter.setLoggingEnabled(true)
            assertEquals(2, records.additions)
            assertTrue(presenter.isLoggingActive())
            presenter.onConnectionRecordsUpdated("current")
            assertEquals(listOf("previous", "", "", "current"), display.records)
            presenter.onPause()
            assertEquals(2, records.removals)
        }
    }

    private class Records : ConnectionRecordsInteractorInterface {
        var listener: OnConnectionRecordsUpdatedListener? = null
        var additions = 0
        var removals = 0
        var clears = 0
        override fun <T : OnConnectionRecordsUpdatedListener> addOnConnectionRecordsUpdatedListener(onConnectionRecordsUpdatedListener: T) {
            listener = onConnectionRecordsUpdatedListener
            additions++
        }
        override fun <T : OnConnectionRecordsUpdatedListener> removeOnConnectionRecordsUpdatedListener(onConnectionRecordsUpdatedListener: T) {
            assertSame(listener, onConnectionRecordsUpdatedListener)
            listener = null
            removals++
        }
        override fun clearConnectionRecords() { clears++ }
    }

    private class Display(private val acknowledge: Boolean = true) : ConnectionLogsPresenter.View {
        val records = mutableListOf<String>()
        val acknowledgements = mutableListOf<() -> Unit>()
        override fun showConnectionRecords(html: String, onDisplayed: () -> Unit) {
            records.add(html)
            acknowledgements.add(onDisplayed)
            if (acknowledge) {
                onDisplayed()
            }
        }
    }

    @Test fun visibilityOwnsExactlyOneListenerAndNeverClearsHistory() {
        val records = Records()
        val presenter = ConnectionLogsPresenter { records }
        val display = Display()
        assertFalse(presenter.isActive())
        presenter.onResume(display)
        presenter.onResume(display)
        assertTrue(presenter.isActive())
        assertEquals(1, records.additions)
        presenter.onConnectionRecordsUpdated("<br />Chrome → example.com → direct")
        assertEquals(listOf("Chrome → example.com → direct"), display.records)
        presenter.onPause()
        presenter.onPause()
        assertFalse(presenter.isActive())
        assertNull(records.listener)
        assertEquals(1, records.removals)
        assertEquals(0, records.clears)
    }

    @Test fun unchangedRecordsAreSkippedButReenteringReplaysTheSnapshot() {
        val records = Records()
        val presenter = ConnectionLogsPresenter { records }
        val display = Display()
        presenter.onResume(display)
        repeat(3) { presenter.onConnectionRecordsUpdated("<br />example.com") }
        assertEquals(listOf("example.com"), display.records)
        presenter.onPause()
        val restored = Display()
        presenter.onResume(restored)
        presenter.onConnectionRecordsUpdated("<br />example.com")
        assertEquals(listOf("example.com"), restored.records)
        presenter.onPause()
    }

    @Test fun scrollingPausesDisplayButDoesNotLoseTheNextSnapshot() {
        val records = Records()
        val presenter = ConnectionLogsPresenter { records }
        val display = Display()
        presenter.onResume(display)
        presenter.setAutoScroll(false)
        presenter.onConnectionRecordsUpdated("<br />older")
        presenter.onConnectionRecordsUpdated("<br />latest")
        assertTrue(display.records.isEmpty())
        assertTrue(presenter.isActive())
        presenter.setAutoScroll(true)
        presenter.onConnectionRecordsUpdated("<br />latest")
        assertEquals(listOf("latest"), display.records)
        presenter.onPause()
    }

    @Test fun lateCallbacksCannotReachPausedOrDestroyedViews() {
        val records = Records()
        val presenter = ConnectionLogsPresenter { records }
        val oldView = Display()
        presenter.onResume(oldView)
        val callback = records.listener!!
        presenter.onPause()
        callback.onConnectionRecordsUpdated("stale")
        assertTrue(oldView.records.isEmpty())
        val newView = Display()
        presenter.onResume(newView)
        presenter.onConnectionRecordsUpdated("new snapshot")
        assertTrue(oldView.records.isEmpty())
        assertEquals(listOf("new snapshot"), newView.records)
        presenter.onPause()
    }

    @Test fun pausedQueuedSnapshotCanBeDeliveredAgainAfterResumingScroll() {
        val records = Records()
        val presenter = ConnectionLogsPresenter { records }
        val display = Display(acknowledge = false)
        presenter.onResume(display)
        presenter.onConnectionRecordsUpdated("snapshot")
        presenter.onConnectionRecordsUpdated("snapshot")
        assertEquals(listOf("snapshot"), display.records)
        presenter.setAutoScroll(false)
        assertFalse(presenter.isAutoScrollAllowed())
        presenter.setAutoScroll(true)
        presenter.onConnectionRecordsUpdated("snapshot")
        assertEquals(listOf("snapshot", "snapshot"), display.records)
        presenter.onPause()
    }

    @Test fun smoothScrollingDoesNotInvalidateRenderedContent() {
        val records = Records()
        val presenter = ConnectionLogsPresenter { records }
        val display = Display()
        presenter.onResume(display)
        presenter.onConnectionRecordsUpdated("snapshot")
        repeat(10) { presenter.setAutoScroll(false) }
        presenter.setAutoScroll(true)
        presenter.onConnectionRecordsUpdated("snapshot")
        assertEquals(listOf("snapshot"), display.records)
        presenter.onConnectionRecordsUpdated("new snapshot")
        assertEquals(listOf("snapshot", "new snapshot"), display.records)
        presenter.onPause()
    }

    @Test fun lateDisplayAcknowledgementCannotSuppressNewViewSnapshot() {
        val records = Records()
        val presenter = ConnectionLogsPresenter { records }
        val oldView = Display(acknowledge = false)
        presenter.onResume(oldView)
        presenter.onConnectionRecordsUpdated("snapshot")
        presenter.onPause()
        val newView = Display(acknowledge = false)
        presenter.onResume(newView)
        oldView.acknowledgements.single().invoke()
        presenter.onConnectionRecordsUpdated("snapshot")
        assertEquals(listOf("snapshot"), newView.records)
        presenter.onPause()
    }

    @Test fun emptyRecordsClearPausedLogsAndAreDeduplicated() {
        val records = Records()
        val presenter = ConnectionLogsPresenter { records }
        val display = Display()
        presenter.onResume(display)
        presenter.onConnectionRecordsUpdated("previous")
        presenter.setAutoScroll(false)
        presenter.onConnectionRecordsUpdated("")
        presenter.onConnectionRecordsUpdated("")
        assertEquals(listOf("previous", ""), display.records)
        presenter.setAutoScroll(true)
        presenter.onConnectionRecordsUpdated("previous")
        assertEquals(listOf("previous", "", "previous"), display.records)
        presenter.onPause()
    }

    @Test fun emptyUpdateSupersedesPendingTextEvenIfEmptyWasPreviouslyDisplayed() {
        val records = Records()
        val presenter = ConnectionLogsPresenter { records }
        val display = Display(acknowledge = false)
        presenter.onResume(display)
        presenter.onConnectionRecordsUpdated("")
        display.acknowledgements.last().invoke()
        presenter.onConnectionRecordsUpdated("pending")
        presenter.onConnectionRecordsUpdated("")
        assertEquals(listOf("", "pending", ""), display.records)
        display.acknowledgements[1].invoke()
        display.acknowledgements.last().invoke()
        presenter.onConnectionRecordsUpdated("")
        assertEquals(3, display.records.size)
        presenter.onPause()
    }

    @Test fun moduleTransitionsRefreshIdenticalEmptySnapshots() {
        ConnectionLogModuleStates().use { modules ->
            val records = Records()
            val presenter = ConnectionLogsPresenter { records }
            val display = Display()
            presenter.onResume(display)
            presenter.onConnectionRecordsUpdated("")
            presenter.onConnectionRecordsUpdated("")
            assertEquals(1, display.records.size)
            modules.status.dnsCryptState = RUNNING
            presenter.onConnectionRecordsUpdated("")
            presenter.onConnectionRecordsUpdated("")
            assertEquals(2, display.records.size)
            modules.status.dnsCryptState = STOPPING
            presenter.onConnectionRecordsUpdated("")
            presenter.onConnectionRecordsUpdated("")
            assertEquals(listOf("", "", ""), display.records)
            presenter.onPause()
        }
    }

    @Test fun observedStopBetweenRecordUpdatesDoesNotSuppressRestartedWave() {
        ConnectionLogModuleStates().use { modules ->
            val records = Records()
            val presenter = ConnectionLogsPresenter { records }
            val display = Display()
            presenter.onResume(display)
            modules.status.dnsCryptState = RUNNING
            presenter.onConnectionRecordsUpdated("")
            modules.status.dnsCryptState = STOPPING
            presenter.onLoggingStateChanged(false)
            modules.status.dnsCryptState = RUNNING
            presenter.onConnectionRecordsUpdated("")
            presenter.onConnectionRecordsUpdated("")
            assertEquals(listOf("", ""), display.records)
            presenter.onPause()
        }
    }
}
