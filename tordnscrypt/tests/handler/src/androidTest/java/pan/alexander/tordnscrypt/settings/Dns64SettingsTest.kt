package pan.alexander.tordnscrypt.settings

import android.content.Intent
import android.os.Bundle
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.settings.dnscrypt_settings.PreferencesDNSFragment
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.DNSCRYPT_DNS64
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.DNSCRYPT_DNS64_PREFIX

@RunWith(AndroidJUnit4::class)
class Dns64SettingsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun prefixEditorRejectsAnInvalidListWithoutChangingConfig() {
        ActivityScenario.launch<SettingsActivity>(Intent(context, SettingsActivity::class.java)).use { scenario ->
            scenario.onActivity { activity ->
                val original = "['64:ff9b::/96']"
                val values = arrayListOf("", original)
                val fragment = PreferencesDNSFragment().apply {
                    arguments = Bundle().apply {
                        putStringArrayList("key_toml", arrayListOf("[dns64]", "prefix"))
                        putStringArrayList("val_toml", values)
                    }
                }
                activity.supportFragmentManager.beginTransaction()
                    .replace(R.id.fragment_container, fragment).commitNow()
                val preference = requireNotNull(fragment.findPreference<Preference>(DNSCRYPT_DNS64_PREFIX))
                try {
                    for (value in listOf("2001:db8::/80", "192.0.2.0/32", "2001:db8::",
                        "64:ff9b::/96, 2001:db8::/128", "64:ff9b::/96,", "")) {
                        assertFalse(value, fragment.onPreferenceChange(preference, value))
                        assertEquals(original, values[1])
                    }
                    assertTrue(fragment.onPreferenceChange(preference, " 64:ff9b::/96,  2001:db8::/48 "))
                    assertEquals("['64:ff9b::/96', '2001:db8::/48']", values[1])
                } finally {
                    // Prevent the fixture from writing a module configuration when it closes.
                    values[1] = original
                }
            }
        }
    }

    @Test fun settingsParserUsesTheSameSupportedPrefixRules() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val savedPrefix = preferences.getString(DNSCRYPT_DNS64_PREFIX, null)
        val savedEnabled = if (preferences.contains(DNSCRYPT_DNS64)) {
            preferences.getBoolean(DNSCRYPT_DNS64, false)
        } else {
            null
        }
        preferences.edit().putString(DNSCRYPT_DNS64_PREFIX, "64:ff9b::/96").commit()
        try {
            ActivityScenario.launch<SettingsActivity>(Intent(context, SettingsActivity::class.java)).use { scenario ->
                scenario.onActivity { activity ->
                    val read = SettingsParser::class.java.getDeclaredMethod("readDnscryptProxyToml", List::class.java)
                        .apply { isAccessible = true }
                    read.invoke(SettingsParser(activity, context.filesDir.absolutePath), listOf(
                        "[dns64]", "prefix = ['2001:db8::/48', '2001:db8::/80', '2001:db8::']"))
                    activity.supportFragmentManager.executePendingTransactions()
                    assertEquals("2001:db8::/48", preferences.getString(DNSCRYPT_DNS64_PREFIX, ""))
                    assertTrue(preferences.getBoolean(DNSCRYPT_DNS64, false))
                }
            }
        } finally {
            val editor = preferences.edit()
            if (savedPrefix == null) {
                editor.remove(DNSCRYPT_DNS64_PREFIX)
            } else {
                editor.putString(DNSCRYPT_DNS64_PREFIX, savedPrefix)
            }
            if (savedEnabled == null) {
                editor.remove(DNSCRYPT_DNS64)
            } else {
                editor.putBoolean(DNSCRYPT_DNS64, savedEnabled)
            }
            editor.commit()
        }
    }
}
