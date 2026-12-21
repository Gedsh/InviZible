package pan.alexander.tordnscrypt

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.ExternalResource
import pan.alexander.tordnscrypt.di.SharedPreferencesModule.Companion.APP_PREFERENCES_NAME
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.AGREEMENT_ACCEPTED

class AcceptedAgreementRule : ExternalResource() {
    private val preferences by lazy {
        InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences(APP_PREFERENCES_NAME, Context.MODE_PRIVATE)
    }
    private var previousValue: Boolean? = null

    override fun before() {
        previousValue = if (preferences.contains(AGREEMENT_ACCEPTED)) {
            preferences.getBoolean(AGREEMENT_ACCEPTED, false)
        } else {
            null
        }
        check(preferences.edit().putBoolean(AGREEMENT_ACCEPTED, true).commit())
    }

    override fun after() {
        val editor = preferences.edit()
        val saved = previousValue
        if (saved == null) {
            editor.remove(AGREEMENT_ACCEPTED)
        } else {
            editor.putBoolean(AGREEMENT_ACCEPTED, saved)
        }
        check(editor.commit())
    }
}
