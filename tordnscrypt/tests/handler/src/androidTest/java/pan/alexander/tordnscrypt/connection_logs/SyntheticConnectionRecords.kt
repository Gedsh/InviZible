package pan.alexander.tordnscrypt.connection_logs

import pan.alexander.tordnscrypt.domain.connection_records.ConnectionLogRecordsInteractor
import pan.alexander.tordnscrypt.domain.connection_records.OnConnectionLogRecordsUpdatedListener
import pan.alexander.tordnscrypt.domain.connection_records.entities.ConnectionLogRecord
import androidx.test.platform.app.InstrumentationRegistry
import android.content.Context
import dagger.Lazy
import kotlinx.coroutines.Dispatchers
import pan.alexander.tordnscrypt.settings.tor_apps.ApplicationData
import pan.alexander.tordnscrypt.utils.apps.InstalledAppNamesStorage

internal fun newLogPresenter(interactor: Lazy<ConnectionLogRecordsInteractor>): ConnectionLogsPresenter {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val names by lazy {
        InstalledAppNamesStorage(Dispatchers.Unconfined, dagger.Lazy { error("Unexpected app discovery") }).apply {
            updateAppUidToNames(listOf(ApplicationData(name = "Test app", uid = android.os.Process.myUid())))
        }
    }
    return ConnectionLogsPresenter(interactor, ConnectionLogRowMapper(context,
        { names },
        context.getSharedPreferences("synthetic-log-rows", Context.MODE_PRIVATE)))
}

internal fun syntheticRecords(text: String): List<ConnectionLogRecord> =
    text.removePrefix("<br />").split("<br />").filter { it.isNotEmpty() }
        .mapIndexed { index, value -> ConnectionLogRecord(index.toLong(), listOf(value)) }

// Older synthetic sequences use readable labels; production LOG never parses HTML.
internal fun OnConnectionLogRecordsUpdatedListener.onConnectionRecordsUpdated(text: String) {
    onConnectionRecordsUpdated(syntheticRecords(text))
}

internal fun ConnectionLogsFragment.useSyntheticRecords() {
    presenter.onPause()
    presenter = newLogPresenter {
        object : ConnectionLogRecordsInteractor {
            override fun addOnConnectionRecordsUpdatedListener(listener: OnConnectionLogRecordsUpdatedListener) = Unit
            override fun removeOnConnectionRecordsUpdatedListener(listener: OnConnectionLogRecordsUpdatedListener) = Unit
            override fun clearConnectionRecords() = Unit
        }
    }
    presenter.onResume(this)
}
