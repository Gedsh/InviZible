package pan.alexander.tordnscrypt.main_fragment

import android.view.Menu
import android.view.MenuItem
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.Lazy
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.MainActivity
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.domain.internet_sharing.HotspotState
import pan.alexander.tordnscrypt.domain.internet_sharing.InternetSharingInteractor
import pan.alexander.tordnscrypt.domain.internet_sharing.InternetSharingRepository
import pan.alexander.tordnscrypt.domain.internet_sharing.LocalNetworkState
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys
import java.lang.reflect.Proxy

@RunWith(AndroidJUnit4::class)
class HotspotMenuTest {
    @Test fun visibilityIsAppliedOnceForEveryModeAndState() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            for (root in listOf(false, true)) {
                for (mode in listOf(OperationMode.ROOT_MODE, OperationMode.VPN_MODE, OperationMode.PROXY_MODE)) {
                    for (state in HotspotState.entries) {
                        checkMenu(root, mode, listOf(state))
                    }
                }
            }
        }
    }

    @Test fun unknownToActiveTransitionDoesNotTemporarilyShowUnknownItem() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val visibility = checkMenu(true, OperationMode.ROOT_MODE,
                listOf(HotspotState.UNKNOWN, HotspotState.UNKNOWN, HotspotState.ON, HotspotState.OFF))
            assertEquals(listOf(false, false, true, true), visibility)
        }
    }

    private fun checkMenu(root: Boolean, mode: OperationMode, states: List<HotspotState>): List<Boolean> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences("hotspot-menu-test", 0)
        var state = HotspotState.UNKNOWN
        val activity = MainActivity()
        activity.defaultPreferences = Lazy { preferences }
        val repository = Proxy.newProxyInstance(PreferenceRepository::class.java.classLoader,
            arrayOf(PreferenceRepository::class.java)) { _, method, args ->
            when (method.name) {
                "getStringPreference" -> mode.name
                "setStringPreference" -> null
                "getBoolPreference" -> args[0] == PreferenceKeys.WIFI_ACCESS_POINT_IS_ON && state == HotspotState.ON
                else -> error("Unexpected preference call: ${method.name}")
            }
        } as PreferenceRepository
        activity.preferenceRepository = Lazy { repository }
        val sharing = Proxy.newProxyInstance(InternetSharingRepository::class.java.classLoader,
            arrayOf(InternetSharingRepository::class.java)) { _, method, _ ->
            check(root && method.name == "getLocalNetworkState")
            LocalNetworkState(hotspotState = state)
        } as InternetSharingRepository
        activity.internetSharing = InternetSharingInteractor(sharing)

        val visibility = mutableListOf<Boolean>()
        val enabled = mutableListOf<Boolean>()
        val icons = mutableListOf<Int>()
        val items = mutableMapOf<Int, MenuItem>()
        val menu = Proxy.newProxyInstance(Menu::class.java.classLoader, arrayOf(Menu::class.java)) { _, method, args ->
            check(method.name == "findItem")
            val id = args[0] as Int
            items.getOrPut(id) {
                Proxy.newProxyInstance(MenuItem::class.java.classLoader, arrayOf(MenuItem::class.java)) { proxy, call, values ->
                    if (id == R.id.item_hotspot) {
                        when (call.name) {
                            "setVisible" -> visibility += values[0] as Boolean
                            "setEnabled" -> enabled += values[0] as Boolean
                            "setIcon" -> icons += values[0] as Int
                            else -> error("Unexpected hotspot call: ${call.name}")
                        }
                    }
                    proxy
                } as MenuItem
            }
        } as Menu

        val modes = MainActivity::class.java.getDeclaredMethod("switchIconsDependingOnMode", Menu::class.java,
            Boolean::class.javaPrimitiveType).apply { isAccessible = true }
        val hotspot = MainActivity::class.java.getDeclaredMethod("switchApIcon", Menu::class.java,
            Boolean::class.javaPrimitiveType, OperationMode::class.java).apply { isAccessible = true }
        val allVisibility = mutableListOf<Boolean>()
        for (nextState in states) {
            state = nextState
            visibility.clear()
            enabled.clear()
            icons.clear()
            val status = ModulesStatus.getInstance()
            val previousMode = status.mode
            try {
                val resolvedMode = modes.invoke(activity, menu, root)
                hotspot.invoke(activity, menu, root, resolvedMode)
            } finally {
                status.setMode(previousMode)
            }

            val expectedVisible = root && mode == OperationMode.ROOT_MODE && state != HotspotState.UNKNOWN
            assertEquals(listOf(expectedVisible), visibility)
            assertEquals(listOf(expectedVisible), enabled)
            val expectedIcon = when {
                !root || state == HotspotState.UNKNOWN -> emptyList()
                state == HotspotState.ON -> listOf(R.drawable.ic_wifi_tethering_green_24dp)
                else -> listOf(R.drawable.ic_portable_wifi_off_white_24dp)
            }
            assertEquals(expectedIcon, icons)
            allVisibility += visibility
        }
        return allVisibility
    }
}
