package pan.alexander.tordnscrypt.connection_logs

import pan.alexander.tordnscrypt.domain.connection_records.ConnectionRecordsInteractorInterface
import pan.alexander.tordnscrypt.domain.connection_records.OnConnectionRecordsUpdatedListener

// UI fixtures supply snapshots directly, independently of the app's empty repository.
internal fun ConnectionLogsFragment.useSyntheticRecords() {
    presenter.onPause()
    presenter = ConnectionLogsPresenter {
        object : ConnectionRecordsInteractorInterface {
            override fun <T : OnConnectionRecordsUpdatedListener> addOnConnectionRecordsUpdatedListener(
                onConnectionRecordsUpdatedListener: T
            ) = Unit
            override fun <T : OnConnectionRecordsUpdatedListener> removeOnConnectionRecordsUpdatedListener(
                onConnectionRecordsUpdatedListener: T
            ) = Unit
            override fun clearConnectionRecords() = Unit
        }
    }
    presenter.onResume(this)
}
