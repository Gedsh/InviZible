package pan.alexander.tordnscrypt.settings

import android.content.Intent
import androidx.appcompat.widget.PopupMenu
import android.view.View
import androidx.fragment.app.Fragment
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.settings.tor_apps.UnlockTorAppsFragment

@RunWith(AndroidJUnit4::class)
class SettingsMenuTest {
    @Test fun appSearchDisappearsAfterReturning() = checkMenuAfterReturn(false)

    @Test fun appSearchDisappearsAfterRecreationAndReturning() = checkMenuAfterReturn(true)

    private fun checkMenuAfterReturn(recreate: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // No settings action: use a neutral screen without changing module configuration.
        ActivityScenario.launch<SettingsActivity>(Intent(context, SettingsActivity::class.java)).use { scenario ->
            scenario.onActivity { activity ->
                val manager = activity.supportFragmentManager
                manager.beginTransaction().replace(R.id.fragment_container, Fragment()).commitNow()
                manager.beginTransaction()
                    .replace(R.id.fragment_container, UnlockTorAppsFragment())
                    .addToBackStack(null).commit()
                manager.executePendingTransactions()
                assertAppSearch(activity, true)
                activity.onPrepareOptionsMenu(PopupMenu(activity, View(activity)).menu)
            }
            if (recreate) scenario.recreate()
            scenario.onActivity { activity ->
                assertAppSearch(activity, true)
                assertTrue(activity.supportFragmentManager.popBackStackImmediate())
                assertAppSearch(activity, false)
                // Preparing a menu without the app-search item must also be safe.
                activity.onPrepareOptionsMenu(PopupMenu(activity, View(activity)).menu)
            }
        }
    }

    private fun assertAppSearch(activity: SettingsActivity, expected: Boolean) {
        val menu = PopupMenu(activity, View(activity)).menu
        activity.onCreateOptionsMenu(menu)
        assertEquals("Only the displayed app list should contribute app search",
            expected, menu.findItem(R.id.menu_search) != null)
        activity.onPrepareOptionsMenu(menu)
    }
}
