package pan.alexander.tordnscrypt.settings.firewall

import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.App
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.settings.SettingsActivity
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.FIREWALL_ENABLED
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.FIREWALL_WAS_STARTED

@RunWith(AndroidJUnit4::class)
class FirewallIconsTest {
    @Test fun visibleFirewallIconsLoadAfterScrollingAndRecreation() {
        val app = App.instance
        val preferences = app.daggerComponent.getPreferenceRepository().get()
        val enabled = preferences.getBoolPreference(FIREWALL_ENABLED)
        val started = preferences.getBoolPreference(FIREWALL_WAS_STARTED)
        preferences.setBoolPreference(FIREWALL_ENABLED, true)
        // Display the existing-firewall UI without starting the firewall or requesting VPN consent.
        preferences.setBoolPreference(FIREWALL_WAS_STARTED, true)
        try {
            ActivityScenario.launch<SettingsActivity>(Intent(app, SettingsActivity::class.java)
                .setAction("firewall")).use { scenario ->
                awaitIcons(scenario)
                scenario.onActivity { activity ->
                    val list = activity.findViewById<RecyclerView>(R.id.rvFirewallApps)
                    list.scrollToPosition(requireNotNull(list.adapter).itemCount - 1)
                }
                awaitIcons(scenario)
                scenario.recreate()
                awaitIcons(scenario)
            }
        } finally {
            preferences.setBoolPreference(FIREWALL_ENABLED, enabled)
            preferences.setBoolPreference(FIREWALL_WAS_STARTED, started)
        }
    }

    private fun awaitIcons(scenario: ActivityScenario<SettingsActivity>) {
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            scenario.onActivity { activity ->
                val list = activity.findViewById<RecyclerView>(R.id.rvFirewallApps)
                val size = activity.resources.getDimensionPixelSize(R.dimen.firewall_app_icon_size)
                ready = (list.adapter?.itemCount ?: 0) > 0 && list.childCount > 0
                    && (0 until list.childCount).all { index ->
                        val image = list.getChildAt(index).findViewById<ImageView>(R.id.imgAppIconFirewall)
                        val bitmap = (image.drawable as? BitmapDrawable)?.bitmap
                        image.tag == null && bitmap != null && bitmap.width == size && bitmap.height == size
                    }
            }
            if (ready) {
                return
            }
            SystemClock.sleep(20)
        }
        fail("The firewall did not display completed visible-row icons")
    }
}
