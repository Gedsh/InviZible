package pan.alexander.tordnscrypt.settings.tor_apps

import android.content.Intent
import android.graphics.Bitmap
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
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.settings.SettingsActivity
import java.io.File

@RunWith(AndroidJUnit4::class)
class TorAppsIconsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun torListLoadsVisibleIconsAfterScrollingAndRecreation() = checkScreen(false)

    @Test fun proxyListLoadsVisibleIconsAfterScrollingAndRecreation() = checkScreen(true)

    private fun checkScreen(proxy: Boolean) {
        val intent = Intent(context, SettingsActivity::class.java).apply {
            action = if (proxy) "proxy_apps_exclude" else "tor_apps_unlock"
        }
        ActivityScenario.launch<SettingsActivity>(intent).use { scenario ->
            awaitVisibleIcons(scenario)
            scenario.onActivity { activity ->
                val list = activity.findViewById<RecyclerView>(R.id.rvTorApps)
                list.scrollToPosition(requireNotNull(list.adapter).itemCount - 1)
            }
            awaitVisibleIcons(scenario)
            scenario.recreate()
            awaitVisibleIcons(scenario)
            if (InstrumentationRegistry.getArguments().getString("captureAppIcons") == "true") {
                instrumentation.waitForIdleSync()
                SystemClock.sleep(100)
                val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                try {
                    File(context.cacheDir, "app-icons-$proxy.png").outputStream().use {
                        assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                } finally {
                    screenshot.recycle()
                }
            }
        }
    }

    private fun awaitVisibleIcons(scenario: ActivityScenario<SettingsActivity>) {
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            scenario.onActivity { activity ->
                val list = activity.findViewById<RecyclerView>(R.id.rvTorApps)
                val fragment = activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
                    as UnlockTorAppsFragment
                val complete = UnlockTorAppsFragment::class.java.getDeclaredField("appsListComplete")
                    .apply { isAccessible = true }.getBoolean(fragment)
                val size = (60 * activity.resources.displayMetrics.density).toInt()
                ready = complete && (list.adapter?.itemCount ?: 0) > 0 && list.childCount > 0
                    && (0 until list.childCount).all { index ->
                        val image = list.getChildAt(index).findViewById<ImageView>(R.id.imgTorApp)
                        val bitmap = (image?.drawable as? BitmapDrawable)?.bitmap
                        image?.tag == null && bitmap != null
                            && kotlin.math.abs(bitmap.width - size) <= 1
                            && bitmap.width == bitmap.height
                    }
            }
            if (ready) {
                return
            }
            SystemClock.sleep(20)
        }
        fail("The app list did not display a completed visible-row thumbnail")
    }
}
