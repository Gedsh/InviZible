package pan.alexander.tordnscrypt.utils.apps

import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.platform.app.InstrumentationRegistry
import dagger.Lazy
import pan.alexander.tordnscrypt.App
import pan.alexander.tordnscrypt.data.apps.InstalledAppsRepositoryImpl
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsRepository

/** Explicit test dependency with the production invalidation counter and no eager scan. */
object InstalledAppsTestDependencies {
    @JvmStatic
    @JvmOverloads
    fun inventory(context: Context = InstrumentationRegistry.getInstrumentation().targetContext):
        Lazy<InstalledAppsRepository> {
        lateinit var inventory: InstalledAppsRepository
        val policy by lazy {
            InstalledAppsPolicy(context, App.instance.daggerComponent.getPreferenceRepository().get(),
                PreferenceManager.getDefaultSharedPreferences(context), Lazy { inventory })
        }
        val repository by lazy {
            InstalledAppsRepositoryImpl(AndroidInstalledAppsDataSource(context, Lazy { policy }))
                .also { inventory = it }
        }
        return Lazy { repository }
    }
}
